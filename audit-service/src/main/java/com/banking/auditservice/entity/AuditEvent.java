package com.banking.auditservice.entity;

import java.time.Instant;

import org.hibernate.annotations.CreationTimestamp;
import org.hibernate.annotations.Immutable;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Index;
import jakarta.persistence.Table;
import lombok.AllArgsConstructor;
import lombok.Getter;
import lombok.NoArgsConstructor;

/**
 * One line of the audit trail. @Immutable : Hibernate never updates a row once written,
 * and the repository has no delete method, so the trail is append-only.
 */
@Entity
@Immutable
@Table(name = "audit_events", indexes = {
        @Index(name = "idx_audit_actor", columnList = "actor"),
        @Index(name = "idx_audit_resource", columnList = "resourceId"),
        @Index(name = "idx_audit_occurred", columnList = "occurredAt") })
@Getter
@NoArgsConstructor
@AllArgsConstructor
public class AuditEvent {

    // id chosen by the service that sent the event: a message delivered twice is stored once
    @Id
    @Column(length = 36)
    private String eventId;

    @Column(nullable = false)
    private Instant occurredAt;

    @CreationTimestamp
    private Instant receivedAt;

    // which service reported it
    @Column(nullable = false, length = 64)
    private String service;

    // Keycloak user id, "system:...", "razorpay" or "anonymous"
    @Column(nullable = false, length = 64)
    private String actor;

    // e.g. TRANSFER_INITIATED, OTP_VERIFICATION, ACCOUNT_BLOCKED
    @Column(nullable = false, length = 64)
    private String action;

    @Column(length = 32)
    private String resourceType;

    @Column(length = 64)
    private String resourceId;

    // SUCCESS, FAILURE or DENIED
    @Column(nullable = false, length = 16)
    private String outcome;

    @Column(length = 64)
    private String ip;

    // extra facts as JSON, never secrets
    @Column(length = 2000)
    private String details;
}
