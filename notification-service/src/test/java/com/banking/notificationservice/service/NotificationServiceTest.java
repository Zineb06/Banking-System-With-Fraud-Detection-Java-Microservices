package com.banking.notificationservice.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;

import java.util.Map;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.mail.MailSendException;
import org.springframework.mail.SimpleMailMessage;
import org.springframework.mail.javamail.JavaMailSender;

@ExtendWith(OutputCaptureExtension.class)
class NotificationServiceTest {

    private static final Map<String, Object> OTP_EVENT = Map.of(
            "transactionId", "tx-1", "accountNumber", "111", "email", "alice@example.com",
            "accountHolderName", "Alice", "otp", "123456", "amount", 900.5, "reason", "velocity limit exceeded");

    private final JavaMailSender mailSender = mock(JavaMailSender.class);
    private final NotificationService notificationService = new NotificationService(mailSender, "bank@example.com");

    @Test
    void otpIsEmailedToTheAccountHolder() {
        notificationService.consumeOtpGenerated(OTP_EVENT);

        ArgumentCaptor<SimpleMailMessage> message = ArgumentCaptor.forClass(SimpleMailMessage.class);
        verify(mailSender).send(message.capture());
        assertThat(message.getValue().getTo()).containsExactly("alice@example.com");
        assertThat(message.getValue().getFrom()).isEqualTo("bank@example.com");
        assertThat(message.getValue().getSubject()).isEqualTo("Transaction verification required");
        // amount is a number here because that is what the transaction service sends
        assertThat(message.getValue().getText()).contains("Alice").contains("velocity limit exceeded")
                .contains("900.5").contains("123456");
    }

    @Test
    void theOtpNeverAppearsInTheLogs(CapturedOutput output) {
        notificationService.consumeOtpGenerated(OTP_EVENT);

        assertThat(output).contains("OTP email sent for transaction tx-1 to a***@example.com")
                .doesNotContain("123456").doesNotContain("alice@example.com");
    }

    @Test
    void eventWithoutEmailSendsNothing(CapturedOutput output) {
        notificationService.consumeOtpGenerated(Map.of("transactionId", "tx-1", "otp", "123456"));

        verifyNoInteractions(mailSender);
        assertThat(output).contains("not sent").doesNotContain("123456");
    }

    @Test
    void mailServerFailureDoesNotCrashTheListener(CapturedOutput output) {
        doThrow(new MailSendException("connection refused")).when(mailSender).send(any(SimpleMailMessage.class));

        assertThatCode(() -> notificationService.consumeOtpGenerated(OTP_EVENT)).doesNotThrowAnyException();
        assertThat(output).contains("Error while sending OTP notification for transaction tx-1")
                .doesNotContain("123456");
    }

    @Test
    void malformedEventDoesNotCrashTheListener(CapturedOutput output) {
        assertThatCode(() -> notificationService.consumeOtpGenerated(Map.of("email", "a@b.com", "otp", 123456)))
                .doesNotThrowAnyException();
        assertThat(output).contains("Error while sending OTP notification");
    }

    @Test
    void emailIsMaskedInLogs() {
        assertThat(NotificationService.mask("alice@example.com")).isEqualTo("a***@example.com");
        assertThat(NotificationService.mask("a@example.com")).isEqualTo("***@example.com");
    }
}
