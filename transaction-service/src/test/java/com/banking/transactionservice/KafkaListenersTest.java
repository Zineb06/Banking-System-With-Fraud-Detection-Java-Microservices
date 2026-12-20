package com.banking.transactionservice;

import static org.mockito.Mockito.timeout;
import static org.mockito.Mockito.verify;

import java.util.Map;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.SpringBootTest.WebEnvironment;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.kafka.test.context.EmbeddedKafka;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.bean.override.mockito.MockitoBean;

import com.banking.transactionservice.service.TransactionService;

/** Sends real messages through an in-memory Kafka, using the settings of application.yaml. */
@SpringBootTest(webEnvironment = WebEnvironment.NONE, properties = {
        "spring.datasource.url=jdbc:h2:mem:kafkatest",
        "spring.datasource.driver-class-name=org.h2.Driver" })
@EmbeddedKafka(partitions = 1, bootstrapServersProperty = "spring.kafka.bootstrap-servers")
@DirtiesContext
class KafkaListenersTest {

    @Autowired
    private KafkaTemplate<String, Object> kafkaTemplate;

    @MockitoBean
    private TransactionService transactionService;

    @Test
    void cleanFraudCheckReachesTheService() {
        kafkaTemplate.send("fraud.check.clean", "tx-1", Map.of("transactionId", "tx-1", "isFraud", false));

        verify(transactionService, timeout(30_000)).processCleanResult("tx-1");
    }
}
