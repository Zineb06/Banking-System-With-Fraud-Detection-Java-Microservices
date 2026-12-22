package com.banking.auditservice.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.time.Instant;
import java.util.HashMap;
import java.util.Map;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import com.banking.auditservice.entity.AuditEvent;
import com.banking.auditservice.repository.AuditEventRepository;

import tools.jackson.databind.json.JsonMapper;

@ExtendWith(MockitoExtension.class)
class AuditEventConsumerTest {

    @Mock
    private AuditEventRepository repository;

    private AuditEventConsumer consumer() {
        return new AuditEventConsumer(repository, JsonMapper.builder().build());
    }

    private static Map<String, Object> event() {
        Map<String, Object> event = new HashMap<>();
        event.put("eventId", "e-1");
        event.put("occurredAt", "2026-12-20T10:15:30Z");
        event.put("service", "account-service");
        event.put("actor", "admin-1");
        event.put("action", "ACCOUNT_BLOCKED");
        event.put("resourceType", "ACCOUNT");
        event.put("resourceId", "111");
        event.put("outcome", "SUCCESS");
        event.put("ip", null);
        event.put("details", Map.of());
        return event;
    }

    @Test
    void eventIsStoredWithAllItsFields() {
        consumer().consume(event());

        ArgumentCaptor<AuditEvent> saved = ArgumentCaptor.forClass(AuditEvent.class);
        verify(repository).save(saved.capture());
        AuditEvent stored = saved.getValue();
        assertThat(stored.getEventId()).isEqualTo("e-1");
        assertThat(stored.getOccurredAt()).isEqualTo(Instant.parse("2026-12-20T10:15:30Z"));
        assertThat(stored.getService()).isEqualTo("account-service");
        assertThat(stored.getActor()).isEqualTo("admin-1");
        assertThat(stored.getAction()).isEqualTo("ACCOUNT_BLOCKED");
        assertThat(stored.getResourceId()).isEqualTo("111");
        assertThat(stored.getOutcome()).isEqualTo("SUCCESS");
        assertThat(stored.getIp()).isNull();
        assertThat(stored.getDetails()).isEqualTo("{}");
    }

    @Test
    void duplicateEventIsNotStoredTwice() {
        when(repository.existsById("e-1")).thenReturn(true);

        consumer().consume(event());

        verify(repository, never()).save(any());
    }

    @Test
    void eventWithoutIdIsIgnored() {
        Map<String, Object> event = event();
        event.remove("eventId");

        consumer().consume(event);

        verify(repository, never()).save(any());
    }

    @Test
    void brokenEventDoesNotCrashTheListener() {
        Map<String, Object> event = event();
        event.put("occurredAt", "yesterday");

        assertThatCode(() -> consumer().consume(event)).doesNotThrowAnyException();
        verify(repository, never()).save(any());
    }
}
