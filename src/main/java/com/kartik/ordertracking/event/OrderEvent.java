package com.kartik.ordertracking.event;

import com.kartik.ordertracking.model.OrderStatus;

import java.time.Instant;

public record OrderEvent(
        Long orderId,
        String eventType,
        OrderStatus status,
        Instant occurredAt
) {
}
