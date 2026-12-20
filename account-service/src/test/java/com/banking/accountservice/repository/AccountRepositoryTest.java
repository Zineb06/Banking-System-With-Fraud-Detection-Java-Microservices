package com.banking.accountservice.repository;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.math.BigDecimal;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.data.jpa.test.autoconfigure.DataJpaTest;
import org.springframework.dao.DataIntegrityViolationException;

import com.banking.accountservice.entity.Account;
import com.banking.accountservice.entity.AccountStatus;
import com.banking.accountservice.entity.AccountType;

@DataJpaTest
class AccountRepositoryTest {

    @Autowired
    private AccountRepository accountRepository;

    @Test
    void findsSavedAccountByNumberAndEmail() {
        Account saved = accountRepository.saveAndFlush(account("000000000001", "alice@example.com"));

        assertThat(saved.getId()).isNotBlank();
        assertThat(accountRepository.findByAccountNumber("000000000001")).isPresent();
        assertThat(accountRepository.existsByEmail("alice@example.com")).isTrue();
        assertThat(accountRepository.existsByEmail("bob@example.com")).isFalse();
    }

    @Test
    void accountNumberMustBeUnique() {
        accountRepository.saveAndFlush(account("000000000001", "alice@example.com"));

        assertThatThrownBy(() -> accountRepository.saveAndFlush(account("000000000001", "bob@example.com")))
                .isInstanceOf(DataIntegrityViolationException.class);
    }

    private static Account account(String number, String email) {
        Account account = new Account();
        account.setAccountNumber(number);
        account.setAccountHolderName("Test");
        account.setEmail(email);
        account.setPhone("0600000001");
        account.setAccountType(AccountType.SAVINGS);
        account.setStatus(AccountStatus.ACTIVE);
        account.setBalance(new BigDecimal("100.00"));
        account.setDailyTransactionLimit(new BigDecimal("100000"));
        return account;
    }
}
