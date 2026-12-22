package com.banking.accountservice.repository;

import org.springframework.data.jpa.repository.JpaRepository;

import com.banking.accountservice.entity.ProcessedPayment;

public interface ProcessedPaymentRepository extends JpaRepository<ProcessedPayment, String> {
}
