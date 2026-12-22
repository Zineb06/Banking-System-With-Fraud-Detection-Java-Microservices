package com.banking.transactionservice.audit;

import java.time.Instant;
import java.util.HashMap;
import java.util.Map;
import java.util.UUID;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.stereotype.Component;
import org.springframework.web.context.request.RequestContextHolder;
import org.springframework.web.context.request.ServletRequestAttributes;

import jakarta.servlet.http.HttpServletRequest;
import lombok.extern.slf4j.Slf4j;

/**
 * Sends "who did what" events to the audit.events Kafka topic; audit-service stores them.
 * Never put passwords, tokens or OTPs in the details.
 */
@Component
@Slf4j
public class AuditPublisher {

    public static final String TOPIC = "audit.events";

    private final KafkaTemplate<String, Object> kafkaTemplate;
    private final String serviceName;

    public AuditPublisher(KafkaTemplate<String, Object> kafkaTemplate,
            @Value("${spring.application.name}") String serviceName) {
        this.kafkaTemplate = kafkaTemplate;
        this.serviceName = serviceName;
    }

    public void publish(String actor, String action, String resourceType, String resourceId,
            String outcome, Map<String, Object> details) {
        Map<String, Object> event = new HashMap<>();
        event.put("eventId", UUID.randomUUID().toString());
        event.put("occurredAt", Instant.now().toString());
        event.put("service", serviceName);
        event.put("actor", actor == null ? "anonymous" : actor);
        event.put("action", action);
        event.put("resourceType", resourceType);
        event.put("resourceId", resourceId);
        event.put("outcome", outcome);
        event.put("ip", clientIp());
        event.put("details", details == null ? Map.of() : details);
        try {
            kafkaTemplate.send(TOPIC, resourceId, event);
        } catch (Exception e) {
            // the action itself already happened: report the lost audit event loudly
            log.error("AUDIT EVENT NOT SENT : {} {} {} : {}", action, resourceType, resourceId, e.getMessage());
        }
    }

    /** IP of the user, as forwarded by the gateway; null outside an HTTP request (Kafka listeners). */
    private static String clientIp() {
        if (!(RequestContextHolder.getRequestAttributes() instanceof ServletRequestAttributes attributes)) {
            return null;
        }
        HttpServletRequest request = attributes.getRequest();
        String forwarded = request.getHeader("X-Forwarded-For");
        if (forwarded != null && !forwarded.isBlank()) {
            return forwarded.split(",")[0].trim();
        }
        return request.getRemoteAddr();
    }
}
