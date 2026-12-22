package com.banking.transactionservice.service;

import lombok.Getter;

/** wrong OTP, but the user still has attempts left: the transfer stays pending */
@Getter
public class InvalidOtpException extends RuntimeException {

    private final long attemptsLeft;

    public InvalidOtpException(long attemptsLeft) {
        super("wrong otp, " + attemptsLeft + " attempt(s) left");
        this.attemptsLeft = attemptsLeft;
    }
}
