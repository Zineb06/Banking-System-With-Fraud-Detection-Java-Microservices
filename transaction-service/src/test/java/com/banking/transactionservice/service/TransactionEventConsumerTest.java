package com.banking.transactionservice.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import java.util.Map;
import java.util.Optional;
import java.util.concurrent.TimeUnit;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.data.redis.core.RedisTemplate;
import org.springframework.data.redis.core.ValueOperations;
import org.springframework.kafka.annotation.KafkaListener;
import org.springframework.kafka.core.KafkaTemplate;

import com.banking.transactionservice.audit.AuditPublisher;
import com.banking.transactionservice.client.AccountServiceClient;
import com.banking.transactionservice.dto.AccountInfo;
import com.banking.transactionservice.entity.Transaction;
import com.banking.transactionservice.entity.TransactionStatus;
import com.banking.transactionservice.repository.TransactionRepository;

@ExtendWith(MockitoExtension.class)
class TransactionEventConsumerTest {

    private static final Map<String, Object> PAYLOAD = Map.of(
            "transactionId", "tx-1", "accountNumber", "111", "amount", 900, "reason", "too large");

    @Mock
    private TransactionRepository transactionRepository;
    @Mock
    private RedisTemplate<String, String> redisTemplate;
    @Mock
    private ValueOperations<String, String> valueOperations;
    @Mock
    private KafkaTemplate<String, Object> kafkaTemplate;
    @Mock
    private TransactionService transactionService;
    @Mock
    private AccountServiceClient accountServiceClient;
    @Mock
    private AuditPublisher auditPublisher;

    @InjectMocks
    private TransactionEventConsumer consumer;

    @Test
    void suspiciousTransactionGetsSixDigitOtpForFiveMinutesSentToTheAccountEmail() {
        Transaction transaction = existingTransaction(TransactionStatus.PROCESSING);
        when(redisTemplate.opsForValue()).thenReturn(valueOperations);
        when(accountServiceClient.getAccount("111")).thenReturn(new AccountInfo("111", "alice-id", "Alice", "alice@example.com"));

        consumer.consumeVerificationRequiredEvent(PAYLOAD);

        ArgumentCaptor<String> otp = ArgumentCaptor.forClass(String.class);
        verify(valueOperations).set(eq("verification otp : tx-1"), otp.capture(), eq(5L), eq(TimeUnit.MINUTES));
        assertThat(otp.getValue()).matches("\\d{6}");
        assertThat(transaction.getStatus()).isEqualTo(TransactionStatus.PENDING_VERIFICATION);
        verify(transactionRepository).save(transaction);
        verify(kafkaTemplate).send("transaction.otp.generated", "tx-1", Map.of(
                "transactionId", "tx-1", "accountNumber", "111", "amount", 900,
                "reason", "too large", "otp", otp.getValue(),
                "email", "alice@example.com", "accountHolderName", "Alice"));
    }

    @Test
    void transactionThatIsNotProcessingIsIgnored() {
        existingTransaction(TransactionStatus.COMPLETED);

        consumer.consumeVerificationRequiredEvent(PAYLOAD);

        verifyNoInteractions(redisTemplate, kafkaTemplate);
    }

    @Test
    void noOtpIsCreatedWhenTheEmailCannotBeFound() {
        Transaction transaction = existingTransaction(TransactionStatus.PROCESSING);
        when(accountServiceClient.getAccount("111")).thenThrow(new RuntimeException("account-service down"));

        assertThatCode(() -> consumer.consumeVerificationRequiredEvent(PAYLOAD)).doesNotThrowAnyException();
        assertThat(transaction.getStatus()).isEqualTo(TransactionStatus.PROCESSING);
        verifyNoInteractions(redisTemplate, kafkaTemplate);
    }

    @Test
    void unknownTransactionDoesNotCrashTheListener() {
        when(transactionRepository.findById("tx-1")).thenReturn(Optional.empty());

        assertThatCode(() -> consumer.consumeVerificationRequiredEvent(PAYLOAD)).doesNotThrowAnyException();
        verifyNoInteractions(redisTemplate, kafkaTemplate);
    }

    @Test
    void cleanResultIsForwardedToTheService() throws Exception {
        KafkaListener listener = TransactionEventConsumer.class
                .getMethod("consumeFraudCheckCleanResult", Map.class).getAnnotation(KafkaListener.class);
        assertThat(listener).isNotNull();
        assertThat(listener.topics()).contains("fraud.check.clean");

        consumer.consumeFraudCheckCleanResult(Map.of("transactionId", "tx-1"));

        verify(transactionService).processCleanResult("tx-1");
    }

    private Transaction existingTransaction(TransactionStatus status) {
        Transaction transaction = new Transaction();
        transaction.setId("tx-1");
        transaction.setStatus(status);
        when(transactionRepository.findById("tx-1")).thenReturn(Optional.of(transaction));
        return transaction;
    }
}
