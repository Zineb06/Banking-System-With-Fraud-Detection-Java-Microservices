package com.banking.accountservice;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import java.math.BigDecimal;
import java.time.Duration;
import java.util.Map;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.SpringBootTest.WebEnvironment;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.kafka.test.context.EmbeddedKafka;
import org.springframework.test.annotation.DirtiesContext;

import com.banking.accountservice.entity.Account;
import com.banking.accountservice.entity.AccountStatus;
import com.banking.accountservice.entity.AccountType;
import com.banking.accountservice.repository.AccountRepository;
import com.banking.accountservice.repository.ProcessedPaymentRepository;

/**
 * a successful Razorpay payment, end to end inside account-service: the payment.completed event goes
 * through a real (in-memory) Kafka and a real database, and the account is credited exactly once,
 * even when the same event arrives twice.
 */
@SpringBootTest(webEnvironment = WebEnvironment.NONE, properties = {
        "spring.datasource.url=jdbc:h2:mem:paymentflow",
        "spring.datasource.driver-class-name=org.h2.Driver" })
@EmbeddedKafka(partitions = 1, bootstrapServersProperty = "spring.kafka.bootstrap-servers")
@DirtiesContext
class PaymentCreditFlowTest {

    @Autowired
    private KafkaTemplate<String, Object> kafkaTemplate;

    @Autowired
    private AccountRepository accountRepository;

    @Autowired
    private ProcessedPaymentRepository processedPaymentRepository;

    @Test
    void successfulPaymentIsCreditedOnceEvenIfDeliveredTwice() {
        accountRepository.saveAndFlush(account("300000000001"));
        Map<String, Object> event = Map.of("paymentId", "pay-flow-1", "accountNumber", "300000000001",
                "amount", new BigDecimal("250.00"), "razorpayPaymentId", "pay_razorpay_1");

        kafkaTemplate.send("payment.completed", "pay-flow-1", event);
        kafkaTemplate.send("payment.completed", "pay-flow-1", event); // Kafka redelivery / repeated webhook
        // a later, different payment: proves the duplicate was handled before this one, not skipped by chance
        kafkaTemplate.send("payment.completed", "pay-flow-2", Map.of("paymentId", "pay-flow-2",
                "accountNumber", "300000000001", "amount", new BigDecimal("10.00")));

        await().atMost(Duration.ofSeconds(90))
                .until(() -> processedPaymentRepository.existsById("pay-flow-2"));
        assertThat(balanceOf("300000000001")).isEqualByComparingTo("1260.00"); // 1000 + 250 once + 10
        assertThat(processedPaymentRepository.findById("pay-flow-1")).get()
                .satisfies(p -> assertThat(p.getAmount()).isEqualByComparingTo("250.00"));
    }

    @Test
    void paymentToAnUnknownAccountCreditsNothingAndIsNotRecorded() {
        kafkaTemplate.send("payment.completed", "pay-flow-3", Map.of("paymentId", "pay-flow-3",
                "accountNumber", "399999999999", "amount", new BigDecimal("50.00")));
        // a valid payment sent after it: once it is processed, the first one has been handled too
        accountRepository.saveAndFlush(account("300000000002"));
        kafkaTemplate.send("payment.completed", "pay-flow-4", Map.of("paymentId", "pay-flow-4",
                "accountNumber", "300000000002", "amount", new BigDecimal("5.00")));

        await().atMost(Duration.ofSeconds(90))
                .until(() -> processedPaymentRepository.existsById("pay-flow-4"));
        // the failed credit was rolled back with its record, so a redelivery could still credit it
        assertThat(processedPaymentRepository.existsById("pay-flow-3")).isFalse();
    }

    private BigDecimal balanceOf(String accountNumber) {
        return accountRepository.findByAccountNumber(accountNumber).orElseThrow().getBalance();
    }

    private static Account account(String number) {
        Account account = new Account();
        account.setAccountNumber(number);
        account.setAccountHolderName("Payment Flow");
        account.setEmail(number + "@example.com");
        account.setPhone("0600000001");
        account.setAccountType(AccountType.SAVINGS);
        account.setStatus(AccountStatus.ACTIVE);
        account.setBalance(new BigDecimal("1000.00"));
        account.setDailyTransactionLimit(new BigDecimal("100000"));
        return account;
    }
}
