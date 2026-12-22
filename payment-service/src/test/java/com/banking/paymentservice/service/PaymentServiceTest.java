package com.banking.paymentservice.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import java.math.BigDecimal;
import java.util.Map;
import java.util.Optional;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.security.access.AccessDeniedException;

import com.banking.paymentservice.audit.AuditPublisher;
import com.banking.paymentservice.client.AccountClient;
import com.banking.paymentservice.dto.CreatePaymentRequest;
import com.banking.paymentservice.entity.Payment;
import com.banking.paymentservice.entity.PaymentStatus;
import com.banking.paymentservice.repository.PaymentRepository;

@ExtendWith(MockitoExtension.class)
class PaymentServiceTest {

    @Mock
    private PaymentRepository paymentRepository;
    @Mock
    private KafkaTemplate<String, Object> kafkaTemplate;
    @Mock
    private AccountClient accountClient;
    @Mock
    private AuditPublisher auditPublisher;

    @InjectMocks
    private PaymentService paymentService;

    @Test
    void orderForSomeoneElsesAccountIsRefusedBeforeCallingRazorpay() {
        when(accountClient.ownerOf("111")).thenReturn("mallory-id");

        assertThatThrownBy(() -> paymentService.createPaymentOrder(
                new CreatePaymentRequest("111", BigDecimal.TEN, null), "alice-id"))
                .isInstanceOf(AccessDeniedException.class);
        verifyNoInteractions(paymentRepository, kafkaTemplate);
        verify(auditPublisher).publish(eq("alice-id"), eq("PAYMENT_ORDER_CREATED"), eq("ACCOUNT"), eq("111"),
                eq("DENIED"), any());
    }

    @Test
    void capturedPaymentIsCompleted() {
        Payment payment = existingPayment();

        paymentService.handleWebhook(webhook("payment.captured"));

        assertThat(payment.getStatus()).isEqualTo(PaymentStatus.COMPLETED);
        assertThat(payment.getRazorpayPaymentId()).isEqualTo("pay_1");
        verify(paymentRepository).save(payment);
        verify(kafkaTemplate).send(eq("payment.completed"), eq("p-1"), any());
    }

    @Test
    void failedPaymentIsMarkedAsFailed() {
        Payment payment = existingPayment();

        paymentService.handleWebhook(webhook("payment.failed"));

        assertThat(payment.getStatus()).isEqualTo(PaymentStatus.FAILED);
        assertThat(payment.getFailureReason()).isNotBlank();
        verify(paymentRepository).save(payment);
        verify(kafkaTemplate).send(eq("payment.failed"), eq("p-1"), any());
    }

    @Test
    void completedEventCarriesWhatTheAccountServiceNeedsToCredit() {
        existingPayment();

        paymentService.handleWebhook(webhook("payment.captured"));

        verify(kafkaTemplate).send(eq("payment.completed"), eq("p-1"), argThat(event -> event instanceof Map<?, ?> m
                && "p-1".equals(m.get("paymentId"))
                && "111".equals(m.get("accountNumber"))
                && BigDecimal.TEN.equals(m.get("amount"))));
    }

    @Test
    void repeatedCapturedWebhookIsNotCompletedTwice() {
        Payment payment = existingPayment();
        payment.setStatus(PaymentStatus.COMPLETED);

        paymentService.handleWebhook(webhook("payment.captured"));

        verify(paymentRepository, never()).save(any());
        verifyNoInteractions(kafkaTemplate);
    }

    @Test
    void lateFailedWebhookDoesNotUndoACompletedPayment() {
        Payment payment = existingPayment();
        payment.setStatus(PaymentStatus.COMPLETED);

        paymentService.handleWebhook(webhook("payment.failed"));

        assertThat(payment.getStatus()).isEqualTo(PaymentStatus.COMPLETED);
        verify(paymentRepository, never()).save(any());
        verifyNoInteractions(kafkaTemplate);
    }

    @Test
    void otherEventsAreIgnored() {
        paymentService.handleWebhook(webhook("order.paid"));

        verifyNoInteractions(paymentRepository, kafkaTemplate);
    }

    @Test
    void unknownOrderPublishesNothing() {
        when(paymentRepository.findByRazorpayOrderId("order_1")).thenReturn(Optional.empty());

        assertThatCode(() -> paymentService.handleWebhook(webhook("payment.captured"))).doesNotThrowAnyException();
        verifyNoInteractions(kafkaTemplate);
    }

    private Payment existingPayment() {
        Payment payment = new Payment();
        payment.setId("p-1");
        payment.setAccountNumber("111");
        payment.setAmount(BigDecimal.TEN);
        payment.setStatus(PaymentStatus.CREATED);
        when(paymentRepository.findByRazorpayOrderId("order_1")).thenReturn(Optional.of(payment));
        return payment;
    }

    private static Map<String, Object> webhook(String event) {
        return Map.of("event", event, "payload",
                Map.of("payment", Map.of("entity", Map.of("id", "pay_1", "order_id", "order_1"))));
    }
}
