package com.kartik.ordertracking.service;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.kartik.ordertracking.event.OrderEvent;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;
import org.springframework.transaction.event.TransactionalEventListener;

import java.net.URI;
import java.net.http.*;
import java.time.Duration;
import java.util.Map;
import java.util.concurrent.Semaphore;

@Component
class OrderAlerts {
    private final ObjectMapper json;
    private final String key, from, recipient;
    private final HttpClient client;
    private final Semaphore pending = new Semaphore(4);
    private static final org.slf4j.Logger log = LoggerFactory.getLogger(OrderAlerts.class);

    OrderAlerts(ObjectMapper json, @Value("${RESEND_API_KEY:}") String key,
                @Value("${ALERT_FROM:}") String from, @Value("${ALERT_TO:}") String recipient) {
        this.json = json;
        this.key = key;
        this.from = from;
        this.recipient = recipient;
        client = key.isBlank() || from.isBlank() || recipient.isBlank() ? null :
                HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(5)).build();
    }

    // Only a deployment owner can set the recipient. No customer data in email.
    @TransactionalEventListener
    public void afterCommit(OrderEvent event) {
        if (client == null) return;
        if (!pending.tryAcquire()) {
            log.warn("Order alert queue full");
            return;
        }
        try {
            String subject = "Parcel order #" + event.orderId() + " · " + event.status();
            var body = json.writeValueAsString(Map.of("from",from, "to", java.util.List.of(recipient),
                    "subject",subject,"text",subject+" at "+event.occurredAt()));
            var request = HttpRequest.newBuilder(URI.create("https://api.resend.com/emails"))
                    .timeout(Duration.ofSeconds(10))
                    .header("Content-Type","application/json")
                    .header("Authorization","Bearer "+key)
                    .header("Idempotency-Key",event.orderId()+"-"+event.status())
                    .POST(HttpRequest.BodyPublishers.ofString(body)).build();
            client.sendAsync(request,HttpResponse.BodyHandlers.discarding()).whenComplete((result,error)->{
                pending.release();
                if (error != null || result.statusCode() >= 300)
                    log.warn("Email alert was not accepted for order {}",event.orderId());
            });
        } catch (Exception error) {
            pending.release();
            log.warn("Unable to prepare alert for order {}",event.orderId());
        }
    }
}
