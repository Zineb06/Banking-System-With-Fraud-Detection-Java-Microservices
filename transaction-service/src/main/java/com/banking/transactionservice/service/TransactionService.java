package com.banking.transactionservice.service;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.LocalDateTime;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import java.util.stream.Collectors;

import org.springframework.data.redis.core.RedisTemplate;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.stereotype.Service;

import com.banking.transactionservice.audit.AuditPublisher;
import com.banking.transactionservice.client.AccountServiceClient;
import com.banking.transactionservice.dto.AccountInfo;
import com.banking.transactionservice.dto.TransactionResponse;
import com.banking.transactionservice.dto.TransferRequest;
import com.banking.transactionservice.entity.Transaction;
import com.banking.transactionservice.entity.TransactionStatus;
import com.banking.transactionservice.entity.TransactionType;
import com.banking.transactionservice.event.TransactionCompletedEvent;
import com.banking.transactionservice.event.TransactionInitiatedEvent;
import com.banking.transactionservice.repository.TransactionRepository;
import com.banking.transactionservice.security.Caller;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;

@Service
@Slf4j
@RequiredArgsConstructor
public class TransactionService {

    private final TransactionRepository transactionRepository;
    private final AccountServiceClient accountServiceClient;

    private final KafkaTemplate<String, Object> kafkaTemplate;
    private final RedisTemplate<String, String> redisTemplate;
    private final AuditPublisher auditPublisher;

    private static final String TRANSACTION_INITATED_TOPIC = "transaction.initiated";
    private static final String TRANSACTION_COMPLETED_TOPIC = "transaction.completed";
    private static final String TRANSACTION_REFUNDED_TOPIC = "transaction.refunded";
    private static final String FRAUD_DETECTED_TOPIC = "fraud.detected";

    static final String OTP_KEY_PREFIX = "verification otp : ";
    static final String OTP_ATTEMPTS_KEY_PREFIX = "verification otp attempts : ";
    // after this many wrong OTPs the transfer is cancelled and the account blocked
    static final int MAX_OTP_ATTEMPTS = 3;

    /*
     * SAGA STEP 1 : initiate transfer
     * checks that the sender account belongs to the logged-in user
     * deducts from sender fia feign
     * saves trans as "processng"
     * publish event to kafka for fraud check
     * returns
     *
     * @param request
     * @param userId Keycloak user id of the logged-in customer
     *
     * @return
     *
     */
    public TransactionResponse transfer(TransferRequest request, String userId) {
        log.info("SAGA START - Transfer : {} -> {} amount: {}",
                request.getSenderAccountNumber(),
                request.getReceiverAccountNumber(),
                request.getAmount());

        // you can only send money from your own account
        AccountInfo sender = accountServiceClient.getAccount(request.getSenderAccountNumber());
        if (userId == null || !userId.equals(sender.getOwnerId())) {
            auditPublisher.publish(userId, "TRANSFER_INITIATED", "ACCOUNT", request.getSenderAccountNumber(),
                    "DENIED", Map.of("reason", "sender account is not owned by the caller"));
            throw new AccessDeniedException("you can only transfer from your own account");
        }

        // deduct from sender (sga1)
        accountServiceClient.deductBalance(request.getSenderAccountNumber(), request.getAmount());

        Transaction transaction = new Transaction();
        transaction.setSenderAccountNumber(request.getSenderAccountNumber());
        transaction.setReceiverAccountNumber(request.getReceiverAccountNumber());
        transaction.setAmount(request.getAmount());
        transaction.setType(TransactionType.TRANSFER);
        transaction.setStatus(TransactionStatus.PROCESSING);
        transaction.setDescription(request.getDescription());
        transaction.setReferenceNumber(UUID.randomUUID().toString());
        transaction.setInitiatedBy(userId);

        Transaction savedTransaction = transactionRepository.save(transaction);
        log.info("Transaction saved as PROCESSING : {}", savedTransaction.getId());
        auditPublisher.publish(userId, "TRANSFER_INITIATED", "TRANSACTION", savedTransaction.getId(), "SUCCESS",
                Map.of("from", savedTransaction.getSenderAccountNumber(),
                        "to", savedTransaction.getReceiverAccountNumber(),
                        "amount", savedTransaction.getAmount().toPlainString()));

        // publish to kafka(saga step2)

        TransactionInitiatedEvent event = new TransactionInitiatedEvent(
                savedTransaction.getId(),
                savedTransaction.getSenderAccountNumber(),
                savedTransaction.getReceiverAccountNumber(),
                savedTransaction.getAmount(),
                savedTransaction.getDescription());

        kafkaTemplate.send(TRANSACTION_INITATED_TOPIC, savedTransaction.getId(), event);
        log.info("SAGA step 2 : TransactionInitiatedEvent published : {}", savedTransaction.getId());
        return mapToResponse(savedTransaction);

    }

    /** the customer who started the transfer, or an admin */
    public TransactionResponse getTransaction(String transactionId, Caller caller) {
        Transaction transaction = findTransaction(transactionId);
        if (!caller.isAdmin() && !isInitiator(transaction, caller.id())) {
            auditPublisher.publish(caller.id(), "TRANSACTION_READ", "TRANSACTION", transactionId, "DENIED", null);
            throw new AccessDeniedException("not your transaction");
        }
        return mapToResponse(transaction);
    }

    /** the owner of the account, or an admin */
    public List<TransactionResponse> getTransactionHistory(String accountNumber, Caller caller) {
        if (!caller.isAdmin()) {
            AccountInfo account = accountServiceClient.getAccount(accountNumber);
            if (caller.id() == null || !caller.id().equals(account.getOwnerId())) {
                auditPublisher.publish(caller.id(), "TRANSACTION_HISTORY_READ", "ACCOUNT", accountNumber, "DENIED",
                        null);
                throw new AccessDeniedException("not your account");
            }
        }
        // transfers sent from the account and completed transfers received by it
        return transactionRepository
                .findHistory(accountNumber)
                .stream()
                .map(this::mapToResponse)
                .collect(Collectors.toList());
    }

    /**
     * only the customer who started the transfer can confirm it.
     * a wrong OTP leaves the transfer pending until MAX_OTP_ATTEMPTS is reached;
     * then the transfer is refunded and the account blocked.
     */
    public TransactionResponse verifyOTP(String transactionId, String otp, String userId) {
        log.info("OTP verification requested for trnasaction : {}", transactionId);

        Transaction transaction = findTransaction(transactionId);

        if (!isInitiator(transaction, userId)) {
            auditPublisher.publish(userId, "OTP_VERIFICATION", "TRANSACTION", transactionId, "DENIED", null);
            throw new AccessDeniedException("not your transaction");
        }

        // without this check, verifying a completed transaction would refund it
        if (transaction.getStatus() != TransactionStatus.PENDING_VERIFICATION) {
            throw new RuntimeException("Transaction is not waiting for verification : " + transactionId);
        }

        String otpKey = OTP_KEY_PREFIX + transactionId;
        String attemptsKey = OTP_ATTEMPTS_KEY_PREFIX + transactionId;
        String storedOtp = redisTemplate.opsForValue().get(otpKey);

        if (storedOtp == null) {
            // otp expired
            log.warn("otp expired for transaction : {}", transactionId);
            compensateTransaction(transaction, "otp expired.. transaction cancelled.. amount refunded");
            auditPublisher.publish(userId, "OTP_VERIFICATION", "TRANSACTION", transactionId, "FAILURE",
                    Map.of("reason", "otp expired"));
            return mapToResponse(transaction);
        }

        if (!sameOtp(storedOtp, otp)) {
            Long counted = redisTemplate.opsForValue().increment(attemptsKey);
            long attempts = counted == null ? MAX_OTP_ATTEMPTS : counted;
            if (attempts == 1) {
                redisTemplate.expire(attemptsKey, 5, TimeUnit.MINUTES);
            }

            if (attempts < MAX_OTP_ATTEMPTS) {
                long attemptsLeft = MAX_OTP_ATTEMPTS - attempts;
                log.warn("wrong otp for transaction : {} .. {} attempt(s) left", transactionId, attemptsLeft);
                auditPublisher.publish(userId, "OTP_VERIFICATION", "TRANSACTION", transactionId, "FAILURE",
                        Map.of("reason", "wrong otp", "attemptsLeft", attemptsLeft));
                throw new InvalidOtpException(attemptsLeft);
            }

            // block acc and refund
            log.warn("wrong otp {} times .. blocking account and refunding: {}", MAX_OTP_ATTEMPTS, transactionId);
            redisTemplate.delete(otpKey);
            redisTemplate.delete(attemptsKey);
            blockAccountAndCompensate(transaction,
                    "wrong otp entered " + MAX_OTP_ATTEMPTS + " times.. transaction cancelled and account blocked");
            auditPublisher.publish(userId, "OTP_VERIFICATION", "TRANSACTION", transactionId, "FAILURE",
                    Map.of("reason", "too many wrong otps, account blocked"));
            return mapToResponse(transaction);
        }

        // otp correct - complete transaction
        log.info("OTP verified ... completing transaction {} ..", transactionId);
        redisTemplate.delete(otpKey);
        redisTemplate.delete(attemptsKey);
        auditPublisher.publish(userId, "OTP_VERIFICATION", "TRANSACTION", transactionId, "SUCCESS", null);
        completeTransaction(transaction, userId);
        return mapToResponse(transaction);
    }

    // constant-time comparison : the time taken does not reveal how many digits were right
    private static boolean sameOtp(String expected, String given) {
        return given != null && MessageDigest.isEqual(
                expected.getBytes(StandardCharsets.UTF_8), given.getBytes(StandardCharsets.UTF_8));
    }

    private static boolean isInitiator(Transaction transaction, String userId) {
        return userId != null && userId.equals(transaction.getInitiatedBy());
    }

    private Transaction findTransaction(String transactionId) {
        return transactionRepository.findById(transactionId)
                .orElseThrow(() -> new RuntimeException(
                        "Transaction not found : " + transactionId));
    }

    private void compensateTransaction(Transaction transaction, String reason) {
        log.warn("SAGA COMPENSATION .. refunding : {} amount : {}",
                transaction.getSenderAccountNumber(),
                transaction.getAmount());

        // credit money back to sender (synchronously via feign to complete sage)
        accountServiceClient.creditBalance(
                transaction.getSenderAccountNumber(),
                transaction.getAmount());

        transaction.setStatus(TransactionStatus.FLAGGED);
        transaction.setFailureReason(reason +
                " saga compensation completed.. amount refunded at : " + LocalDateTime.now());

        transactionRepository.save(transaction);

        // publish refund event to kafka - notification service will alert user
        Map<String, Object> refundEvent = new HashMap<>();
        refundEvent.put("transactionId", transaction.getId());
        refundEvent.put("senderAccountNumber", transaction.getSenderAccountNumber());
        refundEvent.put("amount", transaction.getAmount());
        refundEvent.put("reason", reason);

        kafkaTemplate.send(TRANSACTION_REFUNDED_TOPIC, transaction.getId(), refundEvent);
        auditPublisher.publish("system:transaction-service", "TRANSFER_REFUNDED", "TRANSACTION", transaction.getId(),
                "SUCCESS", Map.of("reason", reason));
        log.info("SAGA COMPENSATION complete ... {} refunded to : {}",
                transaction.getAmount(), transaction.getSenderAccountNumber());

    }

    private void blockAccountAndCompensate(Transaction transaction, String reason) {
        // refund first : a blocked account can't be credited
        compensateTransaction(transaction, reason);

        // publish fraud.detected => acount service will block account
        Map<String, Object> fraudEvent = new HashMap<>();
        fraudEvent.put("accountNumber", transaction.getSenderAccountNumber());
        fraudEvent.put("reason", reason);
        fraudEvent.put("transactionId", transaction.getId());

        kafkaTemplate.send(FRAUD_DETECTED_TOPIC, transaction.getSenderAccountNumber(), fraudEvent);
        log.warn("fraud.detected published .. acount : {} will be blocked, please contact your bank",
                transaction.getSenderAccountNumber());
    }

    private void completeTransaction(Transaction transaction, String actor) {
        transaction.setStatus(TransactionStatus.COMPLETED);
        transaction.setCompletedAt(LocalDateTime.now());
        transactionRepository.save(transaction);

        TransactionCompletedEvent event = new TransactionCompletedEvent(
                transaction.getId(),
                transaction.getSenderAccountNumber(),
                transaction.getReceiverAccountNumber(),
                transaction.getAmount(),
                transaction.getDescription());

        kafkaTemplate.send(TRANSACTION_COMPLETED_TOPIC, transaction.getId(), event);
        auditPublisher.publish(actor, "TRANSFER_COMPLETED", "TRANSACTION", transaction.getId(), "SUCCESS", null);

        log.info("SAGA COMPLETE - transaction {} completed successfully..", transaction.getId());
    }

    public void processCleanResult(String transactionId) {
        Transaction transaction = findTransaction(transactionId);
        if (transaction.getStatus() != TransactionStatus.PROCESSING) {
            log.warn("transaction : {} is not in processing state -- ignoring..", transactionId);
            return;
        }

        completeTransaction(transaction, "system:fraud-detection");
    }

    private TransactionResponse mapToResponse(Transaction transaction) {
        TransactionResponse response = new TransactionResponse();
        response.setId(transaction.getId());
        response.setSenderAccountNumber(transaction.getSenderAccountNumber());
        response.setReceiverAccountNumber(transaction.getReceiverAccountNumber());
        response.setAmount(transaction.getAmount());
        response.setType(transaction.getType());
        response.setStatus(transaction.getStatus());
        response.setDescription(transaction.getDescription());
        response.setReferenceNumber(transaction.getReferenceNumber());
        response.setFailureReason(transaction.getFailureReason());
        response.setCreatedAt(transaction.getCreatedAt());
        response.setCompletedAt(transaction.getCompletedAt());

        return response;
    }
}
