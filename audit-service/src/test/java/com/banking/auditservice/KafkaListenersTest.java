package com.banking.auditservice;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import java.time.Duration;
import java.util.Map;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.SpringBootTest.WebEnvironment;
import org.springframework.data.domain.PageRequest;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.kafka.test.context.EmbeddedKafka;
import org.springframework.test.annotation.DirtiesContext;

import com.banking.auditservice.entity.AuditEvent;
import com.banking.auditservice.repository.AuditEventRepository;

/** An event sent to the real topic, in the format the other services use, ends up in the database. */
@SpringBootTest(webEnvironment = WebEnvironment.NONE, properties = {
        "spring.datasource.url=jdbc:h2:mem:kafkatest",
        "spring.datasource.driver-class-name=org.h2.Driver" })
@EmbeddedKafka(partitions = 1, bootstrapServersProperty = "spring.kafka.bootstrap-servers")
@DirtiesContext
class KafkaListenersTest {

    @Autowired
    private KafkaTemplate<String, Object> kafkaTemplate;

    @Autowired
    private AuditEventRepository repository;

    @Test
    void auditEventIsStoredOnceEvenIfDeliveredTwice() {
        Map<String, Object> event = Map.of(
                "eventId", "6f1c2b0e-0000-4000-8000-000000000001",
                "occurredAt", "2026-12-20T10:15:30Z",
                "service", "transaction-service",
                "actor", "alice-id",
                "action", "TRANSFER_INITIATED",
                "resourceType", "TRANSACTION",
                "resourceId", "tx-1",
                "outcome", "SUCCESS",
                "ip", "203.0.113.7",
                "details", Map.of("amount", "250.00"));
        kafkaTemplate.send("audit.events", "tx-1", event);
        kafkaTemplate.send("audit.events", "tx-1", event);

        await().atMost(Duration.ofSeconds(30)).untilAsserted(() ->
                assertThat(repository.search("alice-id", null, null, null, PageRequest.of(0, 10))).hasSize(1));
        AuditEvent stored = repository.search("alice-id", null, null, null, PageRequest.of(0, 10)).get(0);
        assertThat(stored.getAction()).isEqualTo("TRANSFER_INITIATED");
        assertThat(stored.getIp()).isEqualTo("203.0.113.7");
        assertThat(stored.getDetails()).isEqualTo("{\"amount\":\"250.00\"}");
        assertThat(stored.getReceivedAt()).isNotNull();
    }
}
