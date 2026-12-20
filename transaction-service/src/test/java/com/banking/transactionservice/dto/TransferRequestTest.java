package com.banking.transactionservice.dto;

import static org.assertj.core.api.Assertions.assertThat;

import java.math.BigDecimal;

import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import jakarta.validation.Validation;
import jakarta.validation.Validator;
import jakarta.validation.ValidatorFactory;

class TransferRequestTest {

    private static ValidatorFactory factory;
    private static Validator validator;

    @BeforeAll
    static void openValidator() {
        factory = Validation.buildDefaultValidatorFactory();
        validator = factory.getValidator();
    }

    @AfterAll
    static void closeValidator() {
        factory.close();
    }

    @Test
    void validRequestHasNoViolations() {
        assertThat(validator.validate(new TransferRequest("111", "222", BigDecimal.ONE, null))).isEmpty();
    }

    @ParameterizedTest
    @CsvSource({
            "'',  222, 10, senderAccountNumber",
            "111, '',  10, receiverAccountNumber",
            "111, 222, ,   amount",
            "111, 222, 0,  amount",
            "111, 222, -5, amount"
    })
    void invalidFieldIsReported(String sender, String receiver, BigDecimal amount, String invalidField) {
        assertThat(validator.validate(new TransferRequest(sender, receiver, amount, null)))
                .singleElement()
                .satisfies(violation -> assertThat(violation.getPropertyPath()).hasToString(invalidField));
    }
}
