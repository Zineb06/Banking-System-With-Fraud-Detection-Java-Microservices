package com.banking.frauddetectionservice.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.math.BigDecimal;
import java.util.Map;
import java.util.concurrent.TimeUnit;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.data.redis.core.RedisTemplate;
import org.springframework.data.redis.core.ValueOperations;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.test.util.ReflectionTestUtils;

import com.banking.frauddetectionservice.client.AccountServiceClient;

@ExtendWith(MockitoExtension.class)
class FraudDetectionServiceTest {

    private static final String VELOCITY_KEY = "fraud:velocity111";
    private static final String AVERAGE_KEY = "fraud:avg_amount111";

    @Mock
    private AccountServiceClient accountServiceClient;
    @Mock
    private KafkaTemplate<String, Object> kafkaTemplate;
    @Mock
    private RedisTemplate<String, String> redisTemplate;
    @Mock
    private ValueOperations<String, String> valueOperations;

    @InjectMocks
    private FraudDetectionService fraudDetectionService;

    @BeforeEach
    void setUp() {
        // same values as application.yaml
        ReflectionTestUtils.setField(fraudDetectionService, "maxTransactionsPerMinute", 5);
        ReflectionTestUtils.setField(fraudDetectionService, "suspiciousAmountMultiplier", 5.0);
        when(redisTemplate.opsForValue()).thenReturn(valueOperations);
    }

    @Test
    void fifthTransactionInAMinuteIsAllowed() {
        given(5, null, "10000");

        check("100");

        assertNotFlagged();
    }

    @Test
    void sixthTransactionInAMinuteIsFlagged() {
        given(6, null, "10000");

        check("100");

        assertFlagged("velocity limit exceeded");
    }

    @Test
    void firstTransactionStartsTheSixtySecondWindow() {
        given(1, null, "10000");

        check("100");

        verify(redisTemplate).expire(VELOCITY_KEY, 60, TimeUnit.SECONDS);
    }

    @Test
    void laterTransactionsDoNotExtendTheWindow() {
        given(2, null, "10000");

        check("100");

        verify(redisTemplate, never()).expire(any(), anyLong(), any());
    }

    @Test
    void amountOfExactlyFiveTimesTheAverageIsAllowed() {
        given(1, "100", "10000");

        check("500");

        assertNotFlagged();
    }

    @Test
    void amountAboveFiveTimesTheAverageIsFlagged() {
        given(1, "100", "10000");

        check("500.01");

        assertFlagged("suspicious transaction amount");
    }

    @Test
    void firstAmountBecomesTheAverage() {
        given(1, null, "10000");

        check("100");

        verify(valueOperations).set(AVERAGE_KEY, "100");
    }

    @Test
    void averageIsUpdatedAfterEachTransaction() {
        given(1, "100", "10000");

        check("200");

        verify(valueOperations).set(AVERAGE_KEY, "150.00");
    }

    @Test
    void exactlyNinetyPercentOfBalanceIsAllowed() {
        given(1, null, "100"); // 1000 before the transfer

        check("900");

        assertNotFlagged();
    }

    @Test
    void moreThanNinetyPercentOfBalanceIsFlagged() {
        given(1, null, "99.99"); // 1000 before the transfer

        check("900.01");

        assertFlagged("90% of account balance");
    }

    @Test
    void emptyingTheAccountIsFlagged() {
        given(1, null, "0");

        check("1000");

        assertFlagged("90% of account balance");
    }

    @Test
    void halfOfTheBalanceIsAllowed() {
        given(1, null, "500");

        check("500");

        assertNotFlagged();
    }

    @Test
    void cleanTransactionPublishesCleanResult() {
        given(1, null, "10000");

        check("100");

        verify(kafkaTemplate).send(eq("fraud.check.clean"), eq("tx-1"), any());
    }

    @Test
    void suspiciousTransactionDoesNotPublishCleanResult() {
        given(6, null, "10000");

        check("100");

        verify(kafkaTemplate, never()).send(eq("fraud.check.clean"), any(), any());
    }

    private void given(long transactionsThisMinute, String averageAmount, String balanceAfterDebit) {
        when(valueOperations.increment(VELOCITY_KEY)).thenReturn(transactionsThisMinute);
        // lenient: the average is not read when the velocity rule already flagged the transaction
        lenient().when(valueOperations.get(AVERAGE_KEY)).thenReturn(averageAmount);
        when(accountServiceClient.getBalance("111")).thenReturn(new BigDecimal(balanceAfterDebit));
    }

    private void check(String amount) {
        fraudDetectionService.checkTransaction(
                Map.of("transactionId", "tx-1", "senderAccountNumber", "111", "amount", amount));
    }

    private void assertNotFlagged() {
        verify(kafkaTemplate, never()).send(eq("verification.required"), any(), any());
    }

    private void assertFlagged(String reason) {
        ArgumentCaptor<Object> event = ArgumentCaptor.forClass(Object.class);
        verify(kafkaTemplate).send(eq("verification.required"), eq("tx-1"), event.capture());
        assertThat(event.getValue()).extracting("accountNumber").isEqualTo("111");
        assertThat(event.getValue()).extracting("reason").asString().contains(reason);
    }
}
