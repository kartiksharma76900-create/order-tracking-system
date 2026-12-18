package com.kartik.ordertracking.event;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.kafka.annotation.KafkaListener;
import org.springframework.stereotype.Component;

/**
 * Consumes order events. In a real system this is where notifications
 * (email, SMS, push) would be sent when an order changes status.
 */
@Component
public class OrderEventConsumer {

    private static final Logger log = LoggerFactory.getLogger(OrderEventConsumer.class);

    @KafkaListener(topics = "${app.kafka.order-events-topic}", groupId = "${spring.kafka.consumer.group-id}")
    public void consume(String payload) {
        log.info("Received order event: {}", payload);
    }
}
