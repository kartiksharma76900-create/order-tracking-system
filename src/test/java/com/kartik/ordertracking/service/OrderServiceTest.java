package com.kartik.ordertracking.service;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.datatype.jsr310.JavaTimeModule;
import com.kartik.ordertracking.dto.CreateOrderRequest;
import com.kartik.ordertracking.dto.OrderResponse;
import com.kartik.ordertracking.event.OrderEventProducer;
import com.kartik.ordertracking.exception.OrderNotFoundException;
import com.kartik.ordertracking.model.Order;
import com.kartik.ordertracking.model.OrderStatus;
import com.kartik.ordertracking.repository.OrderRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.ValueOperations;

import java.math.BigDecimal;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class OrderServiceTest {

    @Mock
    private OrderRepository orderRepository;

    @Mock
    private StringRedisTemplate redisTemplate;

    @Mock
    private ValueOperations<String, String> valueOperations;

    @Mock
    private OrderEventProducer eventProducer;

    private OrderService orderService;

    @BeforeEach
    void setUp() {
        ObjectMapper objectMapper = new ObjectMapper().registerModule(new JavaTimeModule());
        orderService = new OrderService(orderRepository, redisTemplate, objectMapper, eventProducer);
    }

    @Test
    void createOrderSavesPublishesEventAndReturnsPlacedStatus() {
        when(redisTemplate.opsForValue()).thenReturn(valueOperations);
        when(orderRepository.save(any(Order.class))).thenAnswer(invocation -> invocation.getArgument(0));

        OrderResponse response = orderService.createOrder(
                new CreateOrderRequest("Kartik", "Headphones", 1, new BigDecimal("2999.00")));

        assertEquals("Kartik", response.customerName());
        assertEquals(OrderStatus.PLACED, response.status());
        verify(eventProducer).publish(any());
    }

    @Test
    void getOrderThrowsWhenOrderDoesNotExist() {
        when(redisTemplate.opsForValue()).thenReturn(valueOperations);
        when(valueOperations.get(anyString())).thenReturn(null);
        when(orderRepository.findById(eq(99L))).thenReturn(Optional.empty());

        assertThrows(OrderNotFoundException.class, () -> orderService.getOrder(99L));
    }
}
