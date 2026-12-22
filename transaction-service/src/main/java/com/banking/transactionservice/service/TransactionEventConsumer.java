package com.banking.transactionservice.service;

import java.security.SecureRandom;
import java.util.HashMap;
import java.util.Map;
import java.util.concurrent.TimeUnit;

import org.springframework.data.redis.core.RedisTemplate;
import org.springframework.kafka.annotation.KafkaListener;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.messaging.handler.annotation.Payload;
import org.springframework.stereotype.Service;

import com.banking.transactionservice.audit.AuditPublisher;
import com.banking.transactionservice.client.AccountServiceClient;
import com.banking.transactionservice.dto.AccountInfo;
import com.banking.transactionservice.entity.Transaction;
import com.banking.transactionservice.entity.TransactionStatus;
import com.banking.transactionservice.repository.TransactionRepository;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;

@Service
@RequiredArgsConstructor
@Slf4j
public class TransactionEventConsumer {

    // unpredictable, unlike Math.random()
    private static final SecureRandom SECURE_RANDOM = new SecureRandom();

    private final TransactionRepository transactionRepository;
    private final RedisTemplate<String, String> redisTemplate;
    private static final long OTP_EXPIRATION_TIME = 5;

    private final KafkaTemplate<String, Object> kafkaTemplate;

    private final TransactionService transactionService;
    private final AccountServiceClient accountServiceClient;
    private final AuditPublisher auditPublisher;

    private static final String TRANSACTION_OTP_GENERATED_TOPIC = "transaction.otp.generated";

    /**
     * consume verfication required event from fraud detectn service
     * generate OTP and ask user to verify (notification-service emails it)
     * 
     * @param payload
     * 
     */

    @KafkaListener(topics = "verification.required") // because we consumed this event from another service
    public void consumeVerificationRequiredEvent(@Payload Map<String, Object> payload) {
        try {
            String transactionId = (String) payload.get("transactionId");
            String accountNumber = (String) payload.get("accountNumber");
            String reason = (String) payload.get("reason");

            log.info("verfication required - transaction : {} resaon : {}", transactionId, reason);

            Transaction transaction = transactionRepository.findById(transactionId)
                    .orElseThrow(() -> new RuntimeException(
                            "Transaction not found" + transactionId));
            if (transaction.getStatus() != TransactionStatus.PROCESSING) {
                log.warn("transaction : {} is not in processing state -- ignoring..", transactionId);
                return;
            }

            // where to send the OTP
            AccountInfo account = accountServiceClient.getAccount(accountNumber);

            // generate 6 digit otp (000000 - 999999)
            String otp = String.format("%06d", SECURE_RANDOM.nextInt(1_000_000));

            // Store otp in redis - expires in 5 min
            String otpKey = TransactionService.OTP_KEY_PREFIX + transactionId;
            redisTemplate.opsForValue().set(otpKey, otp, OTP_EXPIRATION_TIME, TimeUnit.MINUTES);

            // update status as pending
            transaction.setStatus(TransactionStatus.PENDING_VERIFICATION);
            transactionRepository.save(transaction);
            // never log the OTP itself
            log.info("OTP generated for transaction: {} ... expires in {} minutes",
                    transactionId, OTP_EXPIRATION_TIME);

            // notify user to verify otp (publish event via kafka)
            Map<String, Object> otpEvent = new HashMap<>();
            otpEvent.put("transactionId", transactionId);
            otpEvent.put("accountNumber", accountNumber);
            otpEvent.put("email", account.getEmail());
            otpEvent.put("accountHolderName", account.getAccountHolderName());
            otpEvent.put("otp", otp);
            otpEvent.put("reason", reason);
            otpEvent.put("amount", payload.get("amount"));

            kafkaTemplate.send(TRANSACTION_OTP_GENERATED_TOPIC, transactionId, otpEvent);
            auditPublisher.publish("system:transaction-service", "OTP_GENERATED", "TRANSACTION", transactionId,
                    "SUCCESS", Map.of("reason", String.valueOf(reason)));

        } catch (Exception e) {
            log.error("Error processing ... a verification is required : {}", e.getMessage());
        }

    }

    @KafkaListener(topics = "fraud.check.clean")
    public void consumeFraudCheckCleanResult(@Payload Map<String, Object> payload) {
        try {
            transactionService.processCleanResult((String) payload.get("transactionId"));
        } catch (Exception e) {
            log.error("Error processing fraud check result : {}", e.getMessage());
        }
    }

}
