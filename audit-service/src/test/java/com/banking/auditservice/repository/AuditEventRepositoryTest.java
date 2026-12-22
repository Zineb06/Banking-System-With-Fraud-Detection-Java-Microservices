package com.banking.auditservice.repository;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Instant;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.data.jpa.test.autoconfigure.DataJpaTest;
import org.springframework.data.domain.PageRequest;

import com.banking.auditservice.entity.AuditEvent;

@DataJpaTest(properties = {
        "spring.datasource.url=jdbc:h2:mem:repotest",
        "spring.datasource.driver-class-name=org.h2.Driver" })
class AuditEventRepositoryTest {

    @Autowired
    private AuditEventRepository repository;

    @Test
    void searchFiltersAndReturnsNewestFirst() {
        repository.save(event("e-1", "2026-12-20T10:00:00Z", "alice-id", "TRANSFER_INITIATED", "SUCCESS"));
        repository.save(event("e-2", "2026-12-20T11:00:00Z", "alice-id", "OTP_VERIFICATION", "FAILURE"));
        repository.save(event("e-3", "2026-12-20T12:00:00Z", "bob-id", "ACCOUNT_READ", "DENIED"));

        assertThat(repository.search(null, null, null, null, PageRequest.of(0, 10)))
                .extracting(AuditEvent::getEventId).containsExactly("e-3", "e-2", "e-1");
        assertThat(repository.search("alice-id", null, null, null, PageRequest.of(0, 10)))
                .extracting(AuditEvent::getEventId).containsExactly("e-2", "e-1");
        assertThat(repository.search(null, null, null, "DENIED", PageRequest.of(0, 10)))
                .extracting(AuditEvent::getEventId).containsExactly("e-3");
        assertThat(repository.search("alice-id", "TRANSFER_INITIATED", "tx-1", null, PageRequest.of(0, 10)))
                .extracting(AuditEvent::getEventId).containsExactly("e-1");
        assertThat(repository.search(null, null, null, null, PageRequest.of(0, 2))).hasSize(2);
    }

    @Test
    void repositoryHasNoWayToChangeOrDeleteEvents() {
        assertThat(AuditEventRepository.class.getMethods())
                .extracting(method -> method.getName())
                .noneMatch(name -> name.startsWith("delete") || name.startsWith("update"));
    }

    private static AuditEvent event(String id, String at, String actor, String action, String outcome) {
        return new AuditEvent(id, Instant.parse(at), null, "transaction-service", actor, action, "TRANSACTION",
                "tx-1", outcome, null, null);
    }
}
