package com.banking.accountservice.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.math.BigDecimal;
import java.util.List;
import java.util.Optional;
import java.util.Set;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.EnumSource;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.security.access.AccessDeniedException;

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

@ExtendWith(MockitoExtension.class)
class AccountServiceTest {

    private static final String NUMBER = "000000000001";
    private static final Caller OWNER = new Caller("owner-1", Set.of("CUSTOMER"));

    @Mock
    private AccountRepository accountRepository;

    @Mock
    private AuditPublisher auditPublisher;

    @Mock
    private ProcessedPaymentRepository processedPaymentRepository;

    @InjectMocks
    private AccountService accountService;

    @ParameterizedTest
    @CsvSource({ "SAVINGS,100000", "CURRENT,500000", "FIXED_DEPOSIT,500000" })
    void createAccountSetsDefaultsAndDailyLimit(AccountType type, BigDecimal expectedLimit) {
        when(accountRepository.save(any(Account.class))).thenAnswer(call -> call.getArgument(0));

        AccountResponse response = accountService.createAccount(request(type), "owner-1");

        assertThat(response.getStatus()).isEqualTo(AccountStatus.ACTIVE);
        assertThat(response.getBalance()).isEqualByComparingTo("1000");
        assertThat(response.getDailyTransactionLimit()).isEqualByComparingTo(expectedLimit);
        assertThat(response.getAccountNumber()).matches("\\d{12}");
        assertThat(response.getOwnerId()).isEqualTo("owner-1");
        verify(auditPublisher).publish(eq("owner-1"), eq("ACCOUNT_CREATED"), eq("ACCOUNT"),
                eq(response.getAccountNumber()), eq("SUCCESS"), any());
    }

    @Test
    void createAccountRejectsDuplicateEmail() {
        when(accountRepository.existsByEmail("alice@example.com")).thenReturn(true);

        assertThatThrownBy(() -> accountService.createAccount(request(AccountType.SAVINGS), "owner-1"))
                .hasMessageContaining("already exists");
        verify(accountRepository, never()).save(any());
    }

    @Test
    void createAccountRetriesWhenAccountNumberIsTaken() {
        when(accountRepository.existsByAccountNumber(anyString())).thenReturn(true, false);
        when(accountRepository.save(any(Account.class))).thenAnswer(call -> call.getArgument(0));

        accountService.createAccount(request(AccountType.SAVINGS), "owner-1");

        verify(accountRepository, times(2)).existsByAccountNumber(anyString());
    }

    @Test
    void getBalanceFailsForUnknownAccount() {
        when(accountRepository.findByAccountNumber(NUMBER)).thenReturn(Optional.empty());

        assertThatThrownBy(() -> accountService.getBalance(NUMBER, OWNER)).hasMessageContaining("not found");
    }

    @Test
    void ownerCanReadTheBalance() {
        existingAccount("100", AccountStatus.ACTIVE);

        assertThat(accountService.getBalance(NUMBER, OWNER)).isEqualByComparingTo("100");
    }

    @Test
    void anotherCustomerCannotReadTheAccountAndIsAudited() {
        existingAccount("100", AccountStatus.ACTIVE);
        Caller stranger = new Caller("someone-else", Set.of("CUSTOMER"));

        assertThatThrownBy(() -> accountService.getBalance(NUMBER, stranger))
                .isInstanceOf(AccessDeniedException.class);
        assertThatThrownBy(() -> accountService.getAccount(NUMBER, stranger))
                .isInstanceOf(AccessDeniedException.class);
        verify(auditPublisher, times(2)).publish("someone-else", "ACCOUNT_READ", "ACCOUNT", NUMBER, "DENIED", null);
    }

    @Test
    void adminsAndServicesCanReadAnyAccount() {
        existingAccount("100", AccountStatus.ACTIVE);

        assertThat(accountService.getBalance(NUMBER, new Caller("admin-1", Set.of("ADMIN"))))
                .isEqualByComparingTo("100");
        assertThat(accountService.getAccount(NUMBER, new Caller("fraud-service", Set.of("SERVICE"))).getAccountNumber())
                .isEqualTo(NUMBER);
    }

    @Test
    void myAccountsAreTheOnesIOwn() {
        Account mine = new Account();
        mine.setAccountNumber(NUMBER);
        mine.setOwnerId("owner-1");
        when(accountRepository.findByOwnerIdOrderByCreatedAtAsc("owner-1")).thenReturn(List.of(mine));

        assertThat(accountService.getMyAccounts("owner-1")).extracting(AccountResponse::getAccountNumber)
                .containsExactly(NUMBER);
    }

    @Test
    void blockAccountSetsStatusToBlocked() {
        Account account = existingAccount("100", AccountStatus.ACTIVE);

        accountService.blockAccount(NUMBER, "admin-1");

        assertThat(account.getStatus()).isEqualTo(AccountStatus.BLOCKED);
        verify(accountRepository).save(account);
        verify(auditPublisher).publish(eq("admin-1"), eq("ACCOUNT_BLOCKED"), eq("ACCOUNT"), eq(NUMBER),
                eq("SUCCESS"), isNull());
    }

    @ParameterizedTest
    @CsvSource({ "40.25,59.75", "100,0" })
    void deductBalanceSubtractsAmount(BigDecimal amount, BigDecimal expectedBalance) {
        Account account = existingAccount("100", AccountStatus.ACTIVE);

        accountService.deductBalance(NUMBER, amount);

        assertThat(account.getBalance()).isEqualByComparingTo(expectedBalance);
        verify(accountRepository).save(account);
    }

    @Test
    void deductBalanceRejectsInsufficientFunds() {
        Account account = existingAccount("100", AccountStatus.ACTIVE);

        assertThatThrownBy(() -> accountService.deductBalance(NUMBER, new BigDecimal("100.01")))
                .hasMessageContaining("Insufficient balance");
        assertThat(account.getBalance()).isEqualByComparingTo("100");
        verify(accountRepository, never()).save(any());
    }

    @ParameterizedTest
    @EnumSource(value = AccountStatus.class, names = { "BLOCKED", "CLOSED" })
    void inactiveAccountCannotBeDebitedOrCredited(AccountStatus status) {
        existingAccount("100", status);

        assertThatThrownBy(() -> accountService.deductBalance(NUMBER, BigDecimal.TEN))
                .hasMessageContaining("not active");
        assertThatThrownBy(() -> accountService.creditBalance(NUMBER, BigDecimal.TEN))
                .hasMessageContaining("not active");
        verify(accountRepository, never()).save(any());
    }

    @Test
    void creditBalanceAddsAmount() {
        Account account = existingAccount("100", AccountStatus.ACTIVE);

        accountService.creditBalance(NUMBER, new BigDecimal("50.50"));

        assertThat(account.getBalance()).isEqualByComparingTo("150.50");
        verify(accountRepository).save(account);
    }

    private Account existingAccount(String balance, AccountStatus status) {
        Account account = new Account();
        account.setAccountNumber(NUMBER);
        account.setBalance(new BigDecimal(balance));
        account.setStatus(status);
        account.setOwnerId("owner-1");
        when(accountRepository.findByAccountNumber(NUMBER)).thenReturn(Optional.of(account));
        return account;
    }

    private static CreateAccountRequest request(AccountType type) {
        return new CreateAccountRequest("Alice", "alice@example.com", "0600000001", type, new BigDecimal("1000"));
    }

    // --- money of a successful Razorpay payment ------------------------------------------

    @Test
    void paymentCreditsTheAccountAndIsRecorded() {
        Account account = existingAccount("100.00", AccountStatus.ACTIVE);

        boolean credited = accountService.creditFromPayment("pay-1", NUMBER, new BigDecimal("250.00"));

        assertThat(credited).isTrue();
        assertThat(account.getBalance()).isEqualByComparingTo("350.00");
        verify(processedPaymentRepository).saveAndFlush(any(ProcessedPayment.class));
        verify(auditPublisher).publish(eq("system:payment-service"), eq("ACCOUNT_CREDITED_BY_PAYMENT"),
                eq("ACCOUNT"), eq(NUMBER), eq("SUCCESS"), any());
    }

    @Test
    void paymentAlreadyCreditedIsIgnored() {
        when(processedPaymentRepository.existsById("pay-1")).thenReturn(true);

        boolean credited = accountService.creditFromPayment("pay-1", NUMBER, new BigDecimal("250.00"));

        assertThat(credited).isFalse();
        verify(processedPaymentRepository, never()).saveAndFlush(any());
        verify(accountRepository, never()).save(any());
    }

    @Test
    void paymentToABlockedAccountIsRefused() {
        existingAccount("100.00", AccountStatus.BLOCKED);

        assertThatThrownBy(() -> accountService.creditFromPayment("pay-1", NUMBER, BigDecimal.TEN))
                .hasMessageContaining("not active");
        verify(accountRepository, never()).save(any());
    }

    @ParameterizedTest
    @CsvSource(value = { "NULL,10", "'',10", "pay-1,0", "pay-1,-5", "pay-1,NULL" }, nullValues = "NULL")
    void invalidPaymentIsRefusedBeforeAnything(String paymentId, BigDecimal amount) {
        assertThatThrownBy(() -> accountService.creditFromPayment(paymentId, NUMBER, amount))
                .isInstanceOf(IllegalArgumentException.class);
        verify(processedPaymentRepository, never()).saveAndFlush(any());
        verify(accountRepository, never()).save(any());
    }
}
