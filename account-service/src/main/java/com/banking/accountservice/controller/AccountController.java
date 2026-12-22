package com.banking.accountservice.controller;

import java.math.BigDecimal;
import java.util.List;

import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import com.banking.accountservice.dto.AccountResponse;
import com.banking.accountservice.dto.CreateAccountRequest;
import com.banking.accountservice.security.Caller;
import com.banking.accountservice.service.AccountService;

import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;

/**
 * Who may call what is set in SecurityConfig (roles) and AccountService (ownership).
 * "authentication" is the checked JWT: its name is the Keycloak user id.
 */
@RestController
@RequestMapping("/api/v1/accounts")
@Slf4j
@RequiredArgsConstructor
public class AccountController {
    private final AccountService accountService;

    // method to create new acc : the logged-in customer becomes its owner
    @PostMapping
    public ResponseEntity<AccountResponse> createAccount(@Valid @RequestBody CreateAccountRequest request,
            Authentication authentication) {
        return ResponseEntity.status(HttpStatus.CREATED)
                .body(accountService.createAccount(request, authentication.getName()));
    }

    // the accounts of the logged-in customer
    @GetMapping("/mine")
    public ResponseEntity<List<AccountResponse>> getMyAccounts(Authentication authentication) {
        return ResponseEntity.ok(accountService.getMyAccounts(authentication.getName()));
    }

    // method to get an account
    @GetMapping("/{accountNumber}")
    public ResponseEntity<AccountResponse> getAccount(@PathVariable String accountNumber,
            Authentication authentication) {
        return ResponseEntity.ok(accountService.getAccount(accountNumber, Caller.from(authentication)));
    }

    // method to get account balance
    @GetMapping("/{accountNumber}/balance")
    public ResponseEntity<BigDecimal> getBalance(@PathVariable String accountNumber,
            Authentication authentication) {
        return ResponseEntity.ok(accountService.getBalance(accountNumber, Caller.from(authentication)));
    }

    // admins and services only (SecurityConfig)
    @PutMapping("/{accountNumber}/block")
    public ResponseEntity<String> blockAccount(@PathVariable String accountNumber, Authentication authentication) {
        accountService.blockAccount(accountNumber, authentication.getName());
        return ResponseEntity.ok("account blocked successfully");
    }

    /**
     * saga setp 1 : deduct balance
     * called by transaction service when transfer is initiated (services only)
     **/

    @PutMapping("/{accountNumber}/deduct")
    public ResponseEntity<String> deductBalance(@PathVariable String accountNumber, @RequestParam BigDecimal amount) {
        accountService.deductBalance(accountNumber, amount);
        return ResponseEntity.ok("balance deducted successfully");
    }

    /**
     * saga step 4 : compensating transaction endpoint (services only)
     * callded by transaction service in two scenarios :
     * 1. fraud detected => rollback and refund sender (undo step 1)
     * 2. transaction completed => credit the receiver
     */

    @PutMapping("/{accountNumber}/credit")
    public ResponseEntity<String> creditBalance(@PathVariable String accountNumber, @RequestParam BigDecimal amount) {
        accountService.creditBalance(accountNumber, amount);
        return ResponseEntity.ok("balance credited successfully");
    }

}
