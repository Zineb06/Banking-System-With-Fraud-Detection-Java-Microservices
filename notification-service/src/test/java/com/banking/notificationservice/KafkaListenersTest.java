package com.banking.notificationservice;

import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.Mockito.timeout;
import static org.mockito.Mockito.verify;

import java.util.Arrays;
import java.util.Map;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.SpringBootTest.WebEnvironment;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.kafka.test.context.EmbeddedKafka;
import org.springframework.mail.SimpleMailMessage;
import org.springframework.mail.javamail.JavaMailSender;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.bean.override.mockito.MockitoBean;

/** Sends a real message through an in-memory Kafka, using the settings of application.yaml. */
// the mail health check needs the real mail sender, which is replaced by a mock here
@SpringBootTest(webEnvironment = WebEnvironment.NONE, properties = "management.health.mail.enabled=false")
@EmbeddedKafka(partitions = 1, bootstrapServersProperty = "spring.kafka.bootstrap-servers")
@DirtiesContext
class KafkaListenersTest {

    @Autowired
    private KafkaTemplate<String, Object> kafkaTemplate;

    @MockitoBean
    private JavaMailSender mailSender;

    @Test
    void generatedOtpIsEmailed() {
        kafkaTemplate.send("transaction.otp.generated", "tx-1", Map.of("transactionId", "tx-1",
                "email", "alice@example.com", "otp", "654321", "amount", 900, "reason", "too large"));

        verify(mailSender, timeout(30_000)).send(argThat((SimpleMailMessage message) ->
                Arrays.asList(message.getTo()).contains("alice@example.com") && message.getText().contains("654321")));
    }
}
