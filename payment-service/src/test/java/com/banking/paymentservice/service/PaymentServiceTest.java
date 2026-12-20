package com.banking.paymentservice.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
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

import com.banking.paymentservice.entity.Payment;
import com.banking.paymentservice.entity.PaymentStatus;
import com.banking.paymentservice.repository.PaymentRepository;

@ExtendWith(MockitoExtension.class)
class PaymentServiceTest {

    @Mock
    private PaymentRepository paymentRepository;
    @Mock
    private KafkaTemplate<String, Object> kafkaTemplate;

    @InjectMocks
    private PaymentService paymentService;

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
