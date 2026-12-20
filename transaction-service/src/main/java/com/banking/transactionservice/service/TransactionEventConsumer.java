package com.banking.transactionservice.service;

import java.util.HashMap;
import java.util.Map;
import java.util.concurrent.TimeUnit;

import org.springframework.data.redis.core.RedisTemplate;
import org.springframework.kafka.annotation.KafkaListener;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.messaging.handler.annotation.Payload;
import org.springframework.stereotype.Service;

import com.banking.transactionservice.entity.Transaction;
import com.banking.transactionservice.entity.TransactionStatus;
import com.banking.transactionservice.repository.TransactionRepository;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;

@Service
@RequiredArgsConstructor
@Slf4j
public class TransactionEventConsumer {

    private final TransactionRepository transactionRepository;
    private final RedisTemplate<String, String> redisTemplate;
    private static final long OTP_EXPIRATION_TIME = 5;

    private final KafkaTemplate<String, Object> kafkaTemplate;

    private final TransactionService transactionService;

    private static final String TRANSACTION_OTP_GENERATED_TOPIC = "transaction.otp.generated";

    /**
     * consume verfication required event from fraud detectn service
     * generate OTP and ask user to verify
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

            // generate 6 digit otp
            String otp = String.format("%06d", (int) ((Math.random() * 900000) + 100000));

            // Store otp in redis - expires in 5 min
            String otpKey = "verification otp : " + transactionId;
            redisTemplate.opsForValue().set(otpKey, otp, OTP_EXPIRATION_TIME, TimeUnit.MINUTES);

            // update status as pending
            transaction.setStatus(TransactionStatus.PENDING_VERIFICATION);
            transactionRepository.save(transaction);
            log.info("OTP generated for transaction: {} ... expires in {} minutes",
                    transactionId, OTP_EXPIRATION_TIME);

            // notify user to verify otp (publish event via kafka)
            Map<String, Object> otpEvent = new HashMap<>();
            otpEvent.put("transactionId", transactionId);
            otpEvent.put("accountNumber", accountNumber);
            otpEvent.put("otp", otp);
            otpEvent.put("reason", reason);
            otpEvent.put("amount", payload.get("amount"));

            kafkaTemplate.send(TRANSACTION_OTP_GENERATED_TOPIC, transactionId, otpEvent);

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
