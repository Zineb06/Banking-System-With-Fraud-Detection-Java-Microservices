package com.banking.frauddetectionservice;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.timeout;
import static org.mockito.Mockito.verify;

import java.math.BigDecimal;
import java.util.Map;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.SpringBootTest.WebEnvironment;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.kafka.test.context.EmbeddedKafka;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.bean.override.mockito.MockitoBean;

import com.banking.frauddetectionservice.service.FraudDetectionService;

/** Sends real messages through an in-memory Kafka, using the settings of application.yaml. */
@SpringBootTest(webEnvironment = WebEnvironment.NONE)
@EmbeddedKafka(partitions = 1, bootstrapServersProperty = "spring.kafka.bootstrap-servers")
@DirtiesContext
class KafkaListenersTest {

    @Autowired
    private KafkaTemplate<String, Object> kafkaTemplate;

    @MockitoBean
    private FraudDetectionService fraudDetectionService;

    @Test
    void initiatedTransactionIsChecked() {
        kafkaTemplate.send("transaction.initiated", "tx-1",
                Map.of("transactionId", "tx-1", "senderAccountNumber", "111", "amount", new BigDecimal("75.50")));

        verify(fraudDetectionService, timeout(30_000)).checkTransaction(any());
    }
}
