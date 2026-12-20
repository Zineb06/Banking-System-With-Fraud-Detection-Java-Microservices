package com.banking.accountservice.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.math.BigDecimal;
import java.util.Optional;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.EnumSource;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import com.banking.accountservice.dto.AccountResponse;
import com.banking.accountservice.dto.CreateAccountRequest;
import com.banking.accountservice.entity.Account;
import com.banking.accountservice.entity.AccountStatus;
import com.banking.accountservice.entity.AccountType;
import com.banking.accountservice.repository.AccountRepository;

@ExtendWith(MockitoExtension.class)
class AccountServiceTest {

    private static final String NUMBER = "000000000001";

    @Mock
    private AccountRepository accountRepository;

    @InjectMocks
    private AccountService accountService;

    @ParameterizedTest
    @CsvSource({ "SAVINGS,100000", "CURRENT,500000", "FIXED_DEPOSIT,500000" })
    void createAccountSetsDefaultsAndDailyLimit(AccountType type, BigDecimal expectedLimit) {
        when(accountRepository.save(any(Account.class))).thenAnswer(call -> call.getArgument(0));

        AccountResponse response = accountService.createAccount(request(type));

        assertThat(response.getStatus()).isEqualTo(AccountStatus.ACTIVE);
        assertThat(response.getBalance()).isEqualByComparingTo("1000");
        assertThat(response.getDailyTransactionLimit()).isEqualByComparingTo(expectedLimit);
        assertThat(response.getAccountNumber()).matches("\\d{12}");
    }

    @Test
    void createAccountRejectsDuplicateEmail() {
        when(accountRepository.existsByEmail("alice@example.com")).thenReturn(true);

        assertThatThrownBy(() -> accountService.createAccount(request(AccountType.SAVINGS)))
                .hasMessageContaining("already exists");
        verify(accountRepository, never()).save(any());
    }

    @Test
    void createAccountRetriesWhenAccountNumberIsTaken() {
        when(accountRepository.existsByAccountNumber(anyString())).thenReturn(true, false);
        when(accountRepository.save(any(Account.class))).thenAnswer(call -> call.getArgument(0));

        accountService.createAccount(request(AccountType.SAVINGS));

        verify(accountRepository, times(2)).existsByAccountNumber(anyString());
    }

    @Test
    void getBalanceFailsForUnknownAccount() {
        when(accountRepository.findByAccountNumber(NUMBER)).thenReturn(Optional.empty());

        assertThatThrownBy(() -> accountService.getBalance(NUMBER)).hasMessageContaining("not found");
    }

    @Test
    void blockAccountSetsStatusToBlocked() {
        Account account = existingAccount("100", AccountStatus.ACTIVE);

        accountService.blockAccount(NUMBER);

        assertThat(account.getStatus()).isEqualTo(AccountStatus.BLOCKED);
        verify(accountRepository).save(account);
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
        when(accountRepository.findByAccountNumber(NUMBER)).thenReturn(Optional.of(account));
        return account;
    }

    private static CreateAccountRequest request(AccountType type) {
        return new CreateAccountRequest("Alice", "alice@example.com", "0600000001", type, new BigDecimal("1000"));
    }
}
