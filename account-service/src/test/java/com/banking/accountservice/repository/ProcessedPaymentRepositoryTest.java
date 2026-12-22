package com.banking.accountservice.repository;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.math.BigDecimal;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.data.jpa.test.autoconfigure.DataJpaTest;
import org.springframework.boot.jpa.test.autoconfigure.TestEntityManager;

import com.banking.accountservice.entity.ProcessedPayment;

@DataJpaTest
class ProcessedPaymentRepositoryTest {

    @Autowired
    private ProcessedPaymentRepository repository;

    @Autowired
    private TestEntityManager entityManager;

    @Test
    void recordsAPaymentWithItsTime() {
        repository.saveAndFlush(new ProcessedPayment("pay-1", "111", new BigDecimal("250.00")));

        assertThat(repository.existsById("pay-1")).isTrue();
        assertThat(repository.existsById("pay-2")).isFalse();
        assertThat(repository.findById("pay-1")).get()
                .satisfies(p -> assertThat(p.getProcessedAt()).isNotNull());
    }

    @Test
    void theSamePaymentCannotBeRecordedTwice() {
        repository.saveAndFlush(new ProcessedPayment("pay-1", "111", new BigDecimal("250.00")));
        entityManager.clear(); // a second, separate copy: like a duplicate arriving in another transaction

        assertThatThrownBy(() -> {
            entityManager.persist(new ProcessedPayment("pay-1", "111", new BigDecimal("250.00")));
            entityManager.flush();
        }).isNotNull();
    }
}
