package com.banking.auditservice.service;

import java.time.Instant;
import java.util.Map;

import org.springframework.kafka.annotation.KafkaListener;
import org.springframework.messaging.handler.annotation.Payload;
import org.springframework.stereotype.Service;

import com.banking.auditservice.entity.AuditEvent;
import com.banking.auditservice.repository.AuditEventRepository;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import tools.jackson.databind.json.JsonMapper;

/** stores every event that the other services send to the audit.events topic */
@Service
@Slf4j
@RequiredArgsConstructor
public class AuditEventConsumer {

    private final AuditEventRepository repository;
    private final JsonMapper jsonMapper;

    @KafkaListener(topics = "audit.events")
    public void consume(@Payload Map<String, Object> payload) {
        try {
            String eventId = text(payload, "eventId");
            if (eventId == null) {
                log.error("audit event without eventId ignored : {}", payload.get("action"));
                return;
            }
            if (repository.existsById(eventId)) {
                log.info("audit event {} already stored", eventId);
                return;
            }
            Object details = payload.get("details");
            repository.save(new AuditEvent(
                    eventId,
                    Instant.parse(text(payload, "occurredAt")),
                    null,
                    text(payload, "service"),
                    text(payload, "actor"),
                    text(payload, "action"),
                    text(payload, "resourceType"),
                    text(payload, "resourceId"),
                    text(payload, "outcome"),
                    text(payload, "ip"),
                    details == null ? null : jsonMapper.writeValueAsString(details)));
        } catch (Exception e) {
            log.error("AUDIT EVENT NOT STORED : {} : {}", payload.get("eventId"), e.getMessage());
        }
    }

    private static String text(Map<String, Object> payload, String key) {
        Object value = payload.get(key);
        return value == null ? null : value.toString();
    }
}
