package com.banking.accountservice.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.verify;

import java.math.BigDecimal;
import java.util.Map;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.kafka.annotation.KafkaListener;

@ExtendWith(MockitoExtension.class)
class AccountEventConsumerTest {

    @Mock
    private AccountService accountService;

    @InjectMocks
    private AccountEventConsumer consumer;

    @Test
    void completedTransactionCreditsReceiver() {
        consumer.consumeTransactionCompleted(Map.of("receiverAccountNumber", "222", "amount", 75.5));

        verify(accountService).creditBalance("222", new BigDecimal("75.5"));
    }

    @Test
    void fraudEventBlocksAccount() {
        consumer.consumeFraudDetected(Map.of("accountNumber", "111"));

        verify(accountService).blockAccount("111");
    }

    @Test
    void serviceFailureDoesNotEscapeTheListener() {
        doThrow(new RuntimeException("boom")).when(accountService).creditBalance(any(), any());

        assertThatCode(() -> consumer.consumeTransactionCompleted(
                Map.of("receiverAccountNumber", "222", "amount", 10))).doesNotThrowAnyException();
    }

    @Test
    void completedPaymentCreditsTheAccount() {
        consumer.consumePaymentCompleted(Map.of("paymentId", "pay-1", "accountNumber", "111", "amount", 250));

        verify(accountService).creditFromPayment("pay-1", "111", new BigDecimal("250"));
    }

    @Test
    void paymentCreditFailureDoesNotEscapeTheListener() {
        doThrow(new RuntimeException("account not active")).when(accountService)
                .creditFromPayment(any(), any(), any());

        assertThatCode(() -> consumer.consumePaymentCompleted(
                Map.of("paymentId", "pay-1", "accountNumber", "111", "amount", 250))).doesNotThrowAnyException();
    }

    @Test
    void listensToThePaymentCompletedTopic() throws Exception {
        assertThat(listenerOf("consumePaymentCompleted").topics()).contains("payment.completed");
    }

    @Test
    void listensToTheCompletedTopic() throws Exception {
        assertThat(listenerOf("consumeTransactionCompleted").topics()).contains("transaction.completed");
    }

    @Test
    void listensToTheFraudTopic() throws Exception {
        KafkaListener listener = listenerOf("consumeFraudDetected");

        assertThat(listener).isNotNull();
        assertThat(listener.topics()).contains("fraud.detected");
    }

    private static KafkaListener listenerOf(String method) throws NoSuchMethodException {
        return AccountEventConsumer.class.getMethod(method, Map.class).getAnnotation(KafkaListener.class);
    }
}
