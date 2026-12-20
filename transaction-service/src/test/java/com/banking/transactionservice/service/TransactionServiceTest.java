package com.banking.transactionservice.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import java.math.BigDecimal;
import java.util.List;
import java.util.Optional;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.mockito.ArgumentCaptor;
import org.mockito.InOrder;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.data.redis.core.RedisTemplate;
import org.springframework.data.redis.core.ValueOperations;
import org.springframework.kafka.core.KafkaTemplate;

import com.banking.transactionservice.client.AccountServiceClient;
import com.banking.transactionservice.dto.TransactionResponse;
import com.banking.transactionservice.dto.TransferRequest;
import com.banking.transactionservice.entity.Transaction;
import com.banking.transactionservice.entity.TransactionStatus;
import com.banking.transactionservice.event.TransactionCompletedEvent;
import com.banking.transactionservice.event.TransactionInitiatedEvent;
import com.banking.transactionservice.repository.TransactionRepository;

@ExtendWith(MockitoExtension.class)
class TransactionServiceTest {

    private static final BigDecimal AMOUNT = new BigDecimal("250.00");
    private static final String OTP_KEY = "verification otp : tx-1";

    @Mock
    private TransactionRepository transactionRepository;
    @Mock
    private AccountServiceClient accountServiceClient;
    @Mock
    private KafkaTemplate<String, Object> kafkaTemplate;
    @Mock
    private RedisTemplate<String, String> redisTemplate;
    @Mock
    private ValueOperations<String, String> valueOperations;

    @InjectMocks
    private TransactionService transactionService;

    @BeforeEach
    void setUp() {
        lenient().when(redisTemplate.opsForValue()).thenReturn(valueOperations);
    }

    @Test
    void transferDebitsSenderSavesAndPublishes() {
        when(transactionRepository.save(any(Transaction.class))).thenAnswer(call -> {
            Transaction transaction = call.getArgument(0);
            transaction.setId("tx-1");
            return transaction;
        });

        TransactionResponse response = transactionService.transfer(new TransferRequest("111", "222", AMOUNT, "rent"));

        assertThat(response.getStatus()).isEqualTo(TransactionStatus.PROCESSING);
        assertThat(response.getReferenceNumber()).isNotBlank();
        verify(accountServiceClient).deductBalance("111", AMOUNT);
        verify(kafkaTemplate).send("transaction.initiated", "tx-1",
                new TransactionInitiatedEvent("tx-1", "111", "222", AMOUNT, "rent"));
    }

    @Test
    void transferStopsWhenDebitFails() {
        when(accountServiceClient.deductBalance("111", AMOUNT)).thenThrow(new RuntimeException("Insufficient balance"));

        assertThatThrownBy(() -> transactionService.transfer(new TransferRequest("111", "222", AMOUNT, null)))
                .hasMessageContaining("Insufficient balance");
        verifyNoInteractions(transactionRepository, kafkaTemplate);
    }

    @Test
    void getTransactionFailsWhenUnknown() {
        when(transactionRepository.findById("nope")).thenReturn(Optional.empty());

        assertThatThrownBy(() -> transactionService.getTransaction("nope")).hasMessageContaining("not found");
    }

    @Test
    void historyIsMappedInRepositoryOrder() {
        when(transactionRepository.findBySenderAccountNumberOrderByCreatedAtDesc("111"))
                .thenReturn(List.of(transaction("tx-2"), transaction("tx-1")));

        assertThat(transactionService.getTransactionHistory("111"))
                .extracting(TransactionResponse::getId).containsExactly("tx-2", "tx-1");
    }

    @Test
    void correctOtpCompletesTransaction() {
        pendingTransactionWithStoredOtp("123456");

        TransactionResponse response = transactionService.verifyOTP("tx-1", "123456");

        assertThat(response.getStatus()).isEqualTo(TransactionStatus.COMPLETED);
        verify(redisTemplate).delete(OTP_KEY);
        verify(kafkaTemplate).send("transaction.completed", "tx-1",
                new TransactionCompletedEvent("tx-1", "111", "222", AMOUNT, null));
        verify(accountServiceClient, never()).creditBalance(any(), any());
    }

    @Test
    void expiredOtpRefundsSenderWithoutBlocking() {
        pendingTransactionWithStoredOtp(null);

        TransactionResponse response = transactionService.verifyOTP("tx-1", "123456");

        assertThat(response.getStatus()).isEqualTo(TransactionStatus.FLAGGED);
        assertThat(response.getFailureReason()).contains("otp expired");
        verify(accountServiceClient).creditBalance("111", AMOUNT);
        verify(kafkaTemplate).send(eq("transaction.refunded"), eq("tx-1"), any());
        verify(kafkaTemplate, never()).send(eq("fraud.detected"), any(), any());
    }

    @Test
    void wrongOtpRefundsSenderAndReportsFraud() {
        pendingTransactionWithStoredOtp("123456");

        TransactionResponse response = transactionService.verifyOTP("tx-1", "000000");

        assertThat(response.getStatus()).isEqualTo(TransactionStatus.FLAGGED);
        verify(redisTemplate).delete(OTP_KEY);
        verify(accountServiceClient).creditBalance("111", AMOUNT);
        verify(kafkaTemplate).send(eq("fraud.detected"), eq("111"), any());
        verify(kafkaTemplate).send(eq("transaction.refunded"), eq("tx-1"), any());
        verify(kafkaTemplate, never()).send(eq("transaction.completed"), any(), any());
    }

    @Test
    void senderIsRefundedBeforeTheAccountIsBlocked() {
        pendingTransactionWithStoredOtp("123456");

        transactionService.verifyOTP("tx-1", "000000");

        // a blocked account can't be credited, so the order matters
        InOrder order = inOrder(accountServiceClient, kafkaTemplate);
        order.verify(accountServiceClient).creditBalance("111", AMOUNT);
        order.verify(kafkaTemplate).send(eq("fraud.detected"), eq("111"), any());
    }

    @ParameterizedTest
    @EnumSource(value = TransactionStatus.class, names = "PENDING_VERIFICATION", mode = EnumSource.Mode.EXCLUDE)
    void onlyPendingTransactionsCanBeVerified(TransactionStatus status) {
        Transaction transaction = transaction("tx-1");
        transaction.setStatus(status);
        when(transactionRepository.findById("tx-1")).thenReturn(Optional.of(transaction));

        assertThatThrownBy(() -> transactionService.verifyOTP("tx-1", "123456"))
                .hasMessageContaining("not waiting for verification");
        verifyNoInteractions(accountServiceClient, kafkaTemplate);
    }

    @Test
    void fraudEventCarriesTheSenderAccountNumber() {
        pendingTransactionWithStoredOtp("123456");

        transactionService.verifyOTP("tx-1", "000000");

        ArgumentCaptor<Object> event = ArgumentCaptor.forClass(Object.class);
        verify(kafkaTemplate).send(eq("fraud.detected"), eq("111"), event.capture());
        assertThat(event.getValue()).extracting("accountNumber").isEqualTo("111");
    }

    @Test
    void cleanFraudCheckCompletesTransaction() {
        Transaction transaction = transaction("tx-1");
        transaction.setStatus(TransactionStatus.PROCESSING);
        when(transactionRepository.findById("tx-1")).thenReturn(Optional.of(transaction));

        transactionService.processCleanResult("tx-1");

        assertThat(transaction.getStatus()).isEqualTo(TransactionStatus.COMPLETED);
        verify(kafkaTemplate).send(eq("transaction.completed"), eq("tx-1"), any());
    }

    private void pendingTransactionWithStoredOtp(String otp) {
        when(transactionRepository.findById("tx-1")).thenReturn(Optional.of(transaction("tx-1")));
        when(valueOperations.get(OTP_KEY)).thenReturn(otp);
    }

    private static Transaction transaction(String id) {
        Transaction transaction = new Transaction();
        transaction.setId(id);
        transaction.setSenderAccountNumber("111");
        transaction.setReceiverAccountNumber("222");
        transaction.setAmount(AMOUNT);
        transaction.setStatus(TransactionStatus.PENDING_VERIFICATION);
        return transaction;
    }
}
