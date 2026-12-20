package com.banking.notificationservice;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import java.time.Duration;
import java.util.Map;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.SpringBootTest.WebEnvironment;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.kafka.test.context.EmbeddedKafka;
import org.springframework.test.annotation.DirtiesContext;

/** Sends a real message through an in-memory Kafka, using the settings of application.yaml. */
@SpringBootTest(webEnvironment = WebEnvironment.NONE)
@EmbeddedKafka(partitions = 1, bootstrapServersProperty = "spring.kafka.bootstrap-servers")
@DirtiesContext
@ExtendWith(OutputCaptureExtension.class)
class KafkaListenersTest {

    @Autowired
    private KafkaTemplate<String, Object> kafkaTemplate;

    @Test
    void generatedOtpTriggersAnAlert(CapturedOutput output) {
        kafkaTemplate.send("transaction.otp.generated", "tx-1",
                Map.of("transactionId", "tx-1", "otp", "654321", "amount", 900, "reason", "too large"));

        await().atMost(Duration.ofSeconds(30)).untilAsserted(() -> assertThat(output)
                .contains("Transaction verification required").contains("654321"));
    }
}
