package com.banking.notificationservice.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;

import java.util.Map;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;

@ExtendWith(OutputCaptureExtension.class)
class NotificationServiceTest {

    private final NotificationService notificationService = new NotificationService();

    @Test
    void otpAlertContainsReasonAmountAndOtp(CapturedOutput output) {
        // amount is a number here because that is what the transaction service sends
        notificationService.consumeOtpGenerated(Map.of(
                "transactionId", "tx-1", "accountNumber", "111",
                "otp", "123456", "amount", 900.5, "reason", "velocity limit exceeded"));

        assertThat(output).contains("Transaction verification required")
                .contains("velocity limit exceeded").contains("900.5").contains("123456");
    }

    @Test
    void malformedEventDoesNotCrashTheListener(CapturedOutput output) {
        assertThatCode(() -> notificationService.consumeOtpGenerated(Map.of("otp", 123456)))
                .doesNotThrowAnyException();
        assertThat(output).contains("Error while sending OTP notification");
    }
}
