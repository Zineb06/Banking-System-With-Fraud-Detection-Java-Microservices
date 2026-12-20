package com.banking.accountservice;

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

import com.banking.accountservice.service.AccountService;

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
    private AccountService accountService;

    @Test
    void completedTransactionCreditsTheReceiver() {
        kafkaTemplate.send("transaction.completed", "tx-1",
                Map.of("receiverAccountNumber", "222", "amount", new BigDecimal("75.50")));

        verify(accountService, timeout(30_000)).creditBalance(any(), any());
    }

    @Test
    void detectedFraudBlocksTheAccount() {
        kafkaTemplate.send("fraud.detected", "111", Map.of("accountNumber", "111"));

        verify(accountService, timeout(30_000)).blockAccount("111");
    }
}
