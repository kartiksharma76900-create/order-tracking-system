package com.kartik.ordertracking.service;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.kartik.ordertracking.dto.CreateOrderRequest;
import com.kartik.ordertracking.dto.OrderResponse;
import com.kartik.ordertracking.event.OrderEvent;
import com.kartik.ordertracking.event.OrderEventProducer;
import com.kartik.ordertracking.exception.OrderNotFoundException;
import com.kartik.ordertracking.model.Order;
import com.kartik.ordertracking.model.OrderStatus;
import com.kartik.ordertracking.repository.OrderRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Service;
import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;
import org.springframework.transaction.annotation.Transactional;

import java.time.Duration;
import java.time.Instant;
import java.util.List;

@Service
public class OrderService {
    @org.springframework.beans.factory.annotation.Value("${app.database-only:false}")
    private boolean databaseOnly;
    @org.springframework.beans.factory.annotation.Autowired
    private org.springframework.context.ApplicationEventPublisher alerts;
    @org.springframework.beans.factory.annotation.Value("${CACHE_ENABLED:true}")
    private boolean cacheEnabled = true;

    @jakarta.persistence.PersistenceContext
    private jakarta.persistence.EntityManager em;

    private String actor() {
        var auth = org.springframework.security.core.context.SecurityContextHolder.getContext().getAuthentication();
        return auth == null ? null : auth.getName();
    }

    private boolean staff() {
        var auth = org.springframework.security.core.context.SecurityContextHolder.getContext().getAuthentication();
        return auth != null && auth.getAuthorities().stream().anyMatch(a -> a.getAuthority().equals("SCOPE_admin"));
    }

    private void checkOwner(Order order) {
        if (em != null && !staff() && (actor() == null || !actor().equals(order.getOwnerLogin())))
            throw new OrderNotFoundException(order.getId());
    }

    private static final Logger log = LoggerFactory.getLogger(OrderService.class);
    private static final String CACHE_PREFIX = "order:";
    private static final Duration CACHE_TTL = Duration.ofMinutes(10);

    private final OrderRepository orderRepository;
    private final StringRedisTemplate redisTemplate;
    private final ObjectMapper objectMapper;
    private final OrderEventProducer eventProducer;

    public OrderService(OrderRepository orderRepository,
                        StringRedisTemplate redisTemplate,
                        ObjectMapper objectMapper,
                        OrderEventProducer eventProducer) {
        this.orderRepository = orderRepository;
        this.redisTemplate = redisTemplate;
        this.objectMapper = objectMapper;
        this.eventProducer = eventProducer;
    }

    @Transactional
    public OrderResponse createOrder(CreateOrderRequest request) {
        Order order = new Order(
                request.customerName(),
                request.productName(),
                request.quantity(),
                request.totalAmount()
        );
        order.assignOwner(actor());
        Order saved = orderRepository.save(order);
        OrderResponse response = OrderResponse.from(saved);
        notifyChange(response, "ORDER_PLACED");
        return response;
    }

    public OrderResponse getOrder(Long id) {
        OrderResponse cached = (em == null || staff()) ? readFromCache(id) : null;
        if (cached != null) {
            log.debug("Cache hit for order {}", id);
            return cached;
        }
        Order order = orderRepository.findById(id)
                .orElseThrow(() -> new OrderNotFoundException(id));
        checkOwner(order);
        OrderResponse response = OrderResponse.from(order);
        cache(response);
        return response;
    }

    public List<OrderResponse> listOrders(OrderStatus status) {
        if (actor() == null) throw new ResponseStatusException(HttpStatus.UNAUTHORIZED);
        String where = staff() ? " where 1=1" : " where o.ownerLogin = :login";
        if (status != null) where += " and o.status = :status";
        var query = em.createQuery("select o from Order o" + where + " order by o.id desc", Order.class);
        if (!staff()) query.setParameter("login", actor());
        if (status != null) query.setParameter("status", status);
        return query.getResultList().stream().map(OrderResponse::from).toList();
    }

    @Transactional
    public OrderResponse updateStatus(Long id, OrderStatus status) {
        Order order = orderRepository.findById(id)
                .orElseThrow(() -> new OrderNotFoundException(id));
        if (em != null) {
            checkOwner(order);
            em.refresh(order, jakarta.persistence.LockModeType.PESSIMISTIC_WRITE);
            if (!staff() && (status != OrderStatus.CANCELLED ||
                    (order.getStatus() != OrderStatus.PLACED && order.getStatus() != OrderStatus.CANCELLED)))
                throw new ResponseStatusException(HttpStatus.FORBIDDEN);
        }
        if (order.getStatus() == status) return OrderResponse.from(order);
        if (!canMove(order.getStatus(), status)) {
            throw new ResponseStatusException(HttpStatus.CONFLICT,
                    "Cannot move from " + order.getStatus() + " to " + status);
        }
        order.changeStatus(status);
        Order saved = orderRepository.saveAndFlush(order);
        OrderResponse response = OrderResponse.from(saved);
        notifyChange(response, "ORDER_STATUS_CHANGED");
        return response;
    }

    private void notifyChange(OrderResponse response, String type) {
        var event = new OrderEvent(response.id(), type, response.status(), Instant.now());
        if (alerts != null) alerts.publishEvent(event);
        Runnable send = () -> {
            cache(response);
            if (!databaseOnly) {
                try { eventProducer.publish(event); }
                catch (RuntimeException failure) { log.warn("Event not sent for order {}", response.id()); }
            }
        };
        if (org.springframework.transaction.support.TransactionSynchronizationManager.isSynchronizationActive()) {
            org.springframework.transaction.support.TransactionSynchronizationManager.registerSynchronization(
                new org.springframework.transaction.support.TransactionSynchronization() {
                    @Override public void afterCommit() { send.run(); }
                });
        } else send.run();
    }

    static boolean canMove(OrderStatus from, OrderStatus to) {
        return switch (from) {
            case PLACED -> to == OrderStatus.CONFIRMED || to == OrderStatus.CANCELLED;
            case CONFIRMED -> to == OrderStatus.SHIPPED || to == OrderStatus.CANCELLED;
            case SHIPPED -> to == OrderStatus.OUT_FOR_DELIVERY || to == OrderStatus.CANCELLED;
            case OUT_FOR_DELIVERY -> to == OrderStatus.DELIVERED || to == OrderStatus.CANCELLED;
            case DELIVERED, CANCELLED -> false;
        };
    }

    private void cache(OrderResponse response) {
        if (!cacheEnabled) return;
        try {
            String json = objectMapper.writeValueAsString(response);
            redisTemplate.opsForValue().set(CACHE_PREFIX + response.id(), json, CACHE_TTL);
        } catch (JsonProcessingException | RuntimeException e) {
            // Caching is an optimisation: the database remains the source of truth.
            log.warn("Could not cache order {}: {}", response.id(), e.getMessage());
        }
    }

    private OrderResponse readFromCache(Long id) {
        if (!cacheEnabled) return null;
        try {
            String json = redisTemplate.opsForValue().get(CACHE_PREFIX + id);
            if (json == null) {
                return null;
            }
            return objectMapper.readValue(json, OrderResponse.class);
        } catch (JsonProcessingException | RuntimeException e) {
            log.warn("Could not read order {} from cache: {}", id, e.getMessage());
            return null;
        }
    }
}
