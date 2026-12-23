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
    void historyContainsSentAndCompletedReceivedTransfersNewestFirst() {
        LocalDateTime now = LocalDateTime.of(2026, 1, 10, 12, 0);
        String sentOldest = save("111", "222", TransactionStatus.COMPLETED, now.minusDays(3));
        String receivedCompleted = save("333", "111", TransactionStatus.COMPLETED, now.minusDays(2));
        String sentFlagged = save("111", "222", TransactionStatus.FLAGGED, now.minusDays(1));
        String sentNewest = save("111", "444", TransactionStatus.PROCESSING, now);

        assertThat(transactionRepository.findHistory("111")).extracting(Transaction::getId)
                .containsExactly(sentNewest, sentFlagged, receivedCompleted, sentOldest);
    }

    @Test
    void incomingTransfersThatDidNotCompleteAreNotShownToTheReceiver() {
        LocalDateTime now = LocalDateTime.of(2026, 1, 10, 12, 0);
        save("333", "111", TransactionStatus.PROCESSING, now);
        save("333", "111", TransactionStatus.PENDING_VERIFICATION, now);
        save("333", "111", TransactionStatus.FLAGGED, now); // refunded to the sender
        save("333", "111", TransactionStatus.FAILED, now);

        assertThat(transactionRepository.findHistory("111")).isEmpty();
        assertThat(transactionRepository.findHistory("333")).hasSize(4); // the sender sees them all
    }

    @Test
    void otherAccountsTransfersAreNotInTheHistory() {
        save("999", "888", TransactionStatus.COMPLETED, LocalDateTime.of(2026, 1, 10, 12, 0));

        assertThat(transactionRepository.findHistory("111")).isEmpty();
    }

    private String save(String sender, String receiver, TransactionStatus status, LocalDateTime createdAt) {
        Transaction transaction = new Transaction();
        transaction.setSenderAccountNumber(sender);
        transaction.setReceiverAccountNumber(receiver);
        transaction.setAmount(new BigDecimal("10.00"));
        transaction.setType(TransactionType.TRANSFER);
        transaction.setStatus(status);
        String id = transactionRepository.saveAndFlush(transaction).getId();
        // @CreationTimestamp always writes "now", so set the date directly to control the order
        jdbcTemplate.update("update transactions set created_at = ? where id = ?", createdAt, id);
        return id;
    }
}
