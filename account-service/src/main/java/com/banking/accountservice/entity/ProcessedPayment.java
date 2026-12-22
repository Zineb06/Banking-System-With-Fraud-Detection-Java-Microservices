package com.banking.accountservice.entity;

import java.math.BigDecimal;
import java.time.LocalDateTime;

import org.hibernate.annotations.CreationTimestamp;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import lombok.AllArgsConstructor;
import lombok.Data;
import lombok.NoArgsConstructor;

/**
 * a payment that has already been credited to an account.
 * Kafka and Razorpay may deliver the same payment more than once: its id is the primary key,
 * so a second credit for the same payment is impossible.
 */
@Entity
@Table(name = "processed_payments")
@Data
@AllArgsConstructor
@NoArgsConstructor
public class ProcessedPayment {

    // id of the payment in payment-service
    @Id
    @Column(length = 64)
    private String paymentId;

    @Column(nullable = false)
    private String accountNumber;

    @Column(nullable = false, precision = 19, scale = 2)
    private BigDecimal amount;

    @CreationTimestamp
    private LocalDateTime processedAt;

    public ProcessedPayment(String paymentId, String accountNumber, BigDecimal amount) {
        this.paymentId = paymentId;
        this.accountNumber = accountNumber;
        this.amount = amount;
    }
}
