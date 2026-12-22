package com.banking.transactionservice.controller;

import java.util.List;
import java.util.Map;

import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import com.banking.transactionservice.dto.TransactionResponse;
import com.banking.transactionservice.dto.TransferRequest;
import com.banking.transactionservice.security.Caller;
import com.banking.transactionservice.service.InvalidOtpException;
import com.banking.transactionservice.service.TransactionService;

import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;

/**
 * "authentication" is the checked JWT: its name is the Keycloak user id.
 */
@RestController
@RequestMapping("/api/v1/transactions")
@Slf4j
@RequiredArgsConstructor
public class TransactionController {

    private final TransactionService transactionService;

    @PostMapping("/transfer")
    public ResponseEntity<TransactionResponse> transfer(@Valid @RequestBody TransferRequest request,
            Authentication authentication) {
        return ResponseEntity.status(HttpStatus.CREATED)
                .body(transactionService.transfer(request, authentication.getName()));
    }

    @GetMapping("/{transactionId}")
    public ResponseEntity<TransactionResponse> getTransaction(@PathVariable String transactionId,
            Authentication authentication) {
        return ResponseEntity.ok(transactionService.getTransaction(transactionId, Caller.from(authentication)));
    }

    @GetMapping("/account/{accountNumber}")
    public ResponseEntity<List<TransactionResponse>> getTransactionHistory(@PathVariable String accountNumber,
            Authentication authentication) {
        return ResponseEntity.ok(transactionService.getTransactionHistory(accountNumber, Caller.from(authentication)));
    }

    @PostMapping("/{transactionId}/verify")
    public ResponseEntity<TransactionResponse> verifyOTP(@PathVariable String transactionId, @RequestParam String otp,
            Authentication authentication) {
        return ResponseEntity.ok(transactionService.verifyOTP(transactionId, otp, authentication.getName()));
    }

    // wrong OTP with attempts left : 400, the transfer stays pending
    @ExceptionHandler(InvalidOtpException.class)
    public ResponseEntity<Map<String, Object>> wrongOtp(InvalidOtpException e) {
        return ResponseEntity.badRequest().body(Map.of("error", "wrong otp", "attemptsLeft", e.getAttemptsLeft()));
    }

}
