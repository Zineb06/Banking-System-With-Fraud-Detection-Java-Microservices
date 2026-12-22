package com.banking.notificationservice.service;

import java.util.Map;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.kafka.annotation.KafkaListener;
import org.springframework.mail.SimpleMailMessage;
import org.springframework.mail.javamail.JavaMailSender;
import org.springframework.messaging.handler.annotation.Payload;
import org.springframework.stereotype.Service;

import lombok.extern.slf4j.Slf4j;

/**
 * Emails the OTP to the account holder. Locally the emails go to Mailpit (http://localhost:8025),
 * which catches them instead of delivering them; set MAIL_* in .env to send real emails.
 * The OTP is never written to the logs.
 */
@Slf4j
@Service
public class NotificationService {

    private final JavaMailSender mailSender;
    private final String from;

    public NotificationService(JavaMailSender mailSender, @Value("${notification.mail.from}") String from) {
        this.mailSender = mailSender;
        this.from = from;
    }

    @KafkaListener(topics = "transaction.otp.generated")
    public void consumeOtpGenerated(@Payload Map<String, Object> payload) {
        String transactionId = String.valueOf(payload.get("transactionId"));
        try {
            String email = (String) payload.get("email");
            String name = (String) payload.get("accountHolderName");
            String otp = (String) payload.get("otp");
            String amount = String.valueOf(payload.get("amount"));
            String reason = (String) payload.get("reason");

            if (email == null || email.isBlank() || otp == null) {
                log.error("OTP for transaction {} not sent : no email address or no OTP in the event", transactionId);
                return;
            }

            SimpleMailMessage message = new SimpleMailMessage();
            message.setFrom(from);
            message.setTo(email);
            message.setSubject("Transaction verification required");
            message.setText(String.format(
                    "Hello %s,%n%n"
                            + "Suspicious activity detected on your account. reason : %s.%n"
                            + "A transaction of %s is pending for verification.%n%n"
                            + "Your OTP is : %s%n"
                            + "It is valid for 5 minutes. After 3 wrong attempts the transaction is cancelled "
                            + "and the account is blocked.%n%n"
                            + "If this wasn't you, do not share this code and contact your bank.",
                    name == null ? "customer" : name, reason, amount, otp));

            mailSender.send(message);
            log.info("OTP email sent for transaction {} to {}", transactionId, mask(email));

        } catch (Exception e) {
            log.error("Error while sending OTP notification for transaction {} : {}", transactionId, e.getMessage());
        }

    }

    // a***@example.com : enough to recognise the address in the logs, without the full address
    static String mask(String email) {
        int at = email.indexOf('@');
        return at <= 1 ? "***" + email.substring(Math.max(at, 0)) : email.charAt(0) + "***" + email.substring(at);
    }

}
