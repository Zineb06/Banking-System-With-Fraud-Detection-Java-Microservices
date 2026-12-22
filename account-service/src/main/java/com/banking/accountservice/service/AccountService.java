package com.banking.accountservice.service;

import java.math.BigDecimal;
import java.security.SecureRandom;
import java.util.List;
import java.util.Map;

import org.springframework.security.access.AccessDeniedException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import com.banking.accountservice.audit.AuditPublisher;
import com.banking.accountservice.dto.AccountResponse;
import com.banking.accountservice.dto.CreateAccountRequest;
import com.banking.accountservice.entity.Account;
import com.banking.accountservice.entity.AccountStatus;
import com.banking.accountservice.entity.AccountType;
import com.banking.accountservice.entity.ProcessedPayment;
import com.banking.accountservice.repository.AccountRepository;
import com.banking.accountservice.repository.ProcessedPaymentRepository;
import com.banking.accountservice.security.Caller;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;

@Service
@Slf4j
@RequiredArgsConstructor
public class AccountService {
    private final AccountRepository accountRepository;
    private final AuditPublisher auditPublisher;
    private final ProcessedPaymentRepository processedPaymentRepository;
    private static SecureRandom secureRandom = new SecureRandom();

    /**
     * @param ownerId Keycloak user id of the customer creating the account
     */
    public AccountResponse createAccount(CreateAccountRequest request, String ownerId) {
        log.info("creating account for : {}", request.getEmail());

        if (accountRepository.existsByEmail(request.getEmail())) {
            throw new RuntimeException("account already exists for this email : " + request.getEmail());
        }

        Account account = new Account();
        account.setAccountHolderName(request.getAccountHolderName());
        account.setOwnerId(ownerId);
        account.setEmail(request.getEmail());
        account.setPhone(request.getPhone());
        account.setAccountType(request.getAccountType());
        account.setStatus(AccountStatus.ACTIVE);
        account.setBalance(request.getInitialDeposit());
        account.setAccountNumber(generateAccountNumber());// gonna generate a unique 12 digits account number
        account.setDailyTransactionLimit(
                request.getAccountType() == AccountType.SAVINGS // if account type is savings then :
                        ? new BigDecimal("100000") // daily transaction limit is 100000
                        : new BigDecimal("500000")); // else if acc is current then daily trans limit is 500000

        Account savedAccount = accountRepository.save(account);
        log.info("account created successfully for : {}", savedAccount.getAccountNumber());
        auditPublisher.publish(ownerId, "ACCOUNT_CREATED", "ACCOUNT", savedAccount.getAccountNumber(), "SUCCESS",
                Map.of("accountType", String.valueOf(savedAccount.getAccountType())));
        return mapToResponse(savedAccount);
    }

    /** the accounts of the logged-in customer */
    public List<AccountResponse> getMyAccounts(String ownerId) {
        return accountRepository.findByOwnerIdOrderByCreatedAtAsc(ownerId).stream()
                .map(this::mapToResponse)
                .toList();
    }

    public AccountResponse getAccount(String accountNumber, Caller caller) {
        return mapToResponse(findReadableAccount(accountNumber, caller));
    }

    public BigDecimal getBalance(String accountNumber, Caller caller) {
        return findReadableAccount(accountNumber, caller).getBalance();
    }

    /**
     * block account : called by fraud detection via kafka (system) or by an admin
     * 
     * @param accountNumber
     */
    public void blockAccount(String accountNumber) {
        blockAccount(accountNumber, "system:fraud-detection");
    }

    public void blockAccount(String accountNumber, String actor) {
        log.info("blocking account : {}", accountNumber);
        Account account = accountRepository.findByAccountNumber(accountNumber)
                .orElseThrow(() -> new RuntimeException("Account not found"));
        account.setStatus(AccountStatus.BLOCKED);
        accountRepository.save(account);
        log.info("account blocked successfully: {}", accountNumber);
        auditPublisher.publish(actor, "ACCOUNT_BLOCKED", "ACCOUNT", accountNumber, "SUCCESS", null);
    }

    /**
     * deduct balance from sender account, called by transaction serv when transfer
     * initiated via kafka
     * 
     * @param accountNumber
     * @param amount
     */
    public void deductBalance(String accountNumber, BigDecimal amount) {
        log.info("deducting balance {} from account : {}", amount, accountNumber);
        Account account = accountRepository.findByAccountNumber(accountNumber)
                .orElseThrow(() -> new RuntimeException("Account not found"));

        if (account.getStatus() != AccountStatus.ACTIVE) {
            throw new RuntimeException("Account not active" + accountNumber);
        }

        if (account.getBalance().compareTo(amount) < 0) {
            throw new RuntimeException("Insufficient balance in account : " + accountNumber);
        }

        account.setBalance(account.getBalance().subtract(amount));
        accountRepository.save(account);
        log.info("balance deducted successfully from account :  {}", accountNumber);

    }

    /**
     * credit balance to receiver account, called by transaction serv when transfer
     * completed via kafka
     * 
     * @param accountNumber
     * @param amount
     */
    public void creditBalance(String accountNumber, BigDecimal amount) {
        log.info("crediting balance {} from account : {}", amount, accountNumber);
        Account account = accountRepository.findByAccountNumber(accountNumber)
                .orElseThrow(() -> new RuntimeException("Account not found"));

        if (account.getStatus() != AccountStatus.ACTIVE) {
            throw new RuntimeException("Account not active" + accountNumber);
        }

        account.setBalance(account.getBalance().add(amount));
        accountRepository.save(account);
        log.info("balance credited successfully, new balance :  {}", account.getBalance());

    }

    /**
     * credits the money of a successful Razorpay payment, once per payment.
     * Recording the payment and crediting the account are one database transaction: if the
     * credit fails (unknown or blocked account) the payment is not recorded and a redelivery
     * of the event tries again. A second delivery of a payment already credited changes nothing.
     *
     * @return true if the account was credited, false if this payment was already credited
     */
    @Transactional
    public boolean creditFromPayment(String paymentId, String accountNumber, BigDecimal amount) {
        if (paymentId == null || paymentId.isBlank()) {
            throw new IllegalArgumentException("payment id missing");
        }
        if (amount == null || amount.signum() <= 0) {
            throw new IllegalArgumentException("payment amount must be positive");
        }
        if (processedPaymentRepository.existsById(paymentId)) {
            log.info("payment {} already credited, ignoring the duplicate", paymentId);
            return false;
        }
        // saveAndFlush: a concurrent duplicate fails here on the primary key, and its credit is rolled back
        processedPaymentRepository.saveAndFlush(new ProcessedPayment(paymentId, accountNumber, amount));
        creditBalance(accountNumber, amount);
        auditPublisher.publish("system:payment-service", "ACCOUNT_CREDITED_BY_PAYMENT", "ACCOUNT", accountNumber,
                "SUCCESS", Map.of("paymentId", paymentId, "amount", amount.toPlainString()));
        return true;
    }

    /**
     * the owner, an admin or another service may read an account; anybody else gets 403
     */
    private Account findReadableAccount(String accountNumber, Caller caller) {
        Account account = accountRepository.findByAccountNumber(accountNumber)
                .orElseThrow(() -> new RuntimeException("Account not found "));
        boolean owner = caller.id() != null && caller.id().equals(account.getOwnerId());
        if (!owner && !caller.isAdmin() && !caller.isService()) {
            auditPublisher.publish(caller.id(), "ACCOUNT_READ", "ACCOUNT", accountNumber, "DENIED", null);
            throw new AccessDeniedException("not your account");
        }
        return account;
    }

    private String generateAccountNumber() {
        String accountNumber;
        /**
         * This method generates a unique 12 digit acc num
         * 1_000_000_000_000L is the upper limit for generating a random number,
         * ensuring that the generated number is always 12 digits long
         * the do while loop enusres that the generated acc num is unique and not
         * already present in the db
         */
        do {
            long number = secureRandom.nextLong(1_000_000_000_000L);
            accountNumber = String.format("%012d", number);

        } while (accountRepository.existsByAccountNumber(accountNumber));
        return accountNumber;
    }

    private AccountResponse mapToResponse(Account account) {
        AccountResponse response = new AccountResponse();
        response.setId(account.getId());
        response.setAccountNumber(account.getAccountNumber());
        response.setAccountHolderName(account.getAccountHolderName());
        response.setOwnerId(account.getOwnerId());
        response.setEmail(account.getEmail());
        response.setPhone(account.getPhone());
        response.setAccountType(account.getAccountType());
        response.setStatus(account.getStatus());
        response.setBalance(account.getBalance());
        response.setDailyTransactionLimit(account.getDailyTransactionLimit());
        response.setCreatedAt(account.getCreatedAt());

        return response;

    }

}
