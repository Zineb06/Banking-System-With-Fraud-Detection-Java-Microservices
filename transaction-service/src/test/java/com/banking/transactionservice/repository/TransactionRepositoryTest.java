package com.banking.transactionservice.repository;

import static org.assertj.core.api.Assertions.assertThat;

import java.math.BigDecimal;
import java.time.LocalDateTime;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.data.jpa.test.autoconfigure.DataJpaTest;
import org.springframework.jdbc.core.JdbcTemplate;

import com.banking.transactionservice.entity.Transaction;
import com.banking.transactionservice.entity.TransactionStatus;
import com.banking.transactionservice.entity.TransactionType;

@DataJpaTest
class TransactionRepositoryTest {

    @Autowired
    private TransactionRepository transactionRepository;

    @Autowired
    private JdbcTemplate jdbcTemplate;

    @Test
    void historyContainsOnlyTheSendersTransactionsNewestFirst() {
        LocalDateTime now = LocalDateTime.of(2026, 1, 10, 12, 0);
        String oldest = save("111", now.minusDays(2));
        String newest = save("111", now);
        String middle = save("111", now.minusDays(1));
        save("999", now);

        assertThat(transactionRepository.findBySenderAccountNumberOrderByCreatedAtDesc("111"))
                .extracting(Transaction::getId).containsExactly(newest, middle, oldest);
    }

    private String save(String sender, LocalDateTime createdAt) {
        Transaction transaction = new Transaction();
        transaction.setSenderAccountNumber(sender);
        transaction.setReceiverAccountNumber("222");
        transaction.setAmount(new BigDecimal("10.00"));
        transaction.setType(TransactionType.TRANSFER);
        transaction.setStatus(TransactionStatus.PROCESSING);
        String id = transactionRepository.saveAndFlush(transaction).getId();
        // @CreationTimestamp always writes "now", so set the date directly to control the order
        jdbcTemplate.update("update transactions set created_at = ? where id = ?", createdAt, id);
        return id;
    }
}
