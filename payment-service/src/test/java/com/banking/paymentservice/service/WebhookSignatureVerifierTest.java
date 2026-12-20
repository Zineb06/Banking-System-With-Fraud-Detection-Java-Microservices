package com.banking.paymentservice.service;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

class WebhookSignatureVerifierTest {

    @Test
    void everythingIsRejectedWhenNoSecretIsConfigured() {
        WebhookSignatureVerifier verifier = new WebhookSignatureVerifier("");

        assertThat(verifier.isValid("{}".getBytes(), "anything")).isFalse();
        assertThat(verifier.isValid("{}".getBytes(), null)).isFalse();
    }
}
