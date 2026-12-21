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
import org.springframework.transaction.annotation.Transactional;

import java.time.Duration;
import java.time.Instant;
import java.util.List;

@Service
public class OrderService {
    @org.springframework.beans.factory.annotation.Value("${app.database-only:false}")
    private boolean databaseOnly;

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
        Order saved = orderRepository.save(order);
        OrderResponse response = OrderResponse.from(saved);
        cache(response);
        if (!databaseOnly) eventProducer.publish(new OrderEvent(saved.getId(), "ORDER_PLACED", saved.getStatus(), Instant.now()));
        return response;
    }

    public OrderResponse getOrder(Long id) {
        OrderResponse cached = readFromCache(id);
        if (cached != null) {
            log.debug("Cache hit for order {}", id);
            return cached;
        }
        Order order = orderRepository.findById(id)
                .orElseThrow(() -> new OrderNotFoundException(id));
        OrderResponse response = OrderResponse.from(order);
        cache(response);
        return response;
    }

    public List<OrderResponse> listOrders(OrderStatus status) {
        List<Order> orders = (status == null)
                ? orderRepository.findAll()
                : orderRepository.findByStatus(status);
        return orders.stream().map(OrderResponse::from).toList();
    }

    @Transactional
    public OrderResponse updateStatus(Long id, OrderStatus status) {
        Order order = orderRepository.findById(id)
                .orElseThrow(() -> new OrderNotFoundException(id));
        order.changeStatus(status);
        Order saved = orderRepository.save(order);
        OrderResponse response = OrderResponse.from(saved);
        cache(response);
        if (!databaseOnly) eventProducer.publish(new OrderEvent(saved.getId(), "ORDER_STATUS_CHANGED", saved.getStatus(), Instant.now()));
        return response;
    }

    private void cache(OrderResponse response) {
        if (databaseOnly) return;
        try {
            String json = objectMapper.writeValueAsString(response);
            redisTemplate.opsForValue().set(CACHE_PREFIX + response.id(), json, CACHE_TTL);
        } catch (JsonProcessingException | RuntimeException e) {
            // Caching is an optimisation: the database remains the source of truth.
            log.warn("Could not cache order {}: {}", response.id(), e.getMessage());
        }
    }

    private OrderResponse readFromCache(Long id) {
        if (databaseOnly) return null;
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
