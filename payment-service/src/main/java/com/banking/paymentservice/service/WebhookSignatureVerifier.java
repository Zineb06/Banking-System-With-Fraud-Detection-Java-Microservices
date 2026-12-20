package com.banking.paymentservice.service;

import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.util.HexFormat;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import lombok.extern.slf4j.Slf4j;

/**
 * checks that a webhook really comes from razorpay :
 * razorpay signs the request body with a secret that only razorpay and we know
 */
@Component
@Slf4j
public class WebhookSignatureVerifier {

    private static final String ALGORITHM = "HmacSHA256";

    private final String webhookSecret;

    public WebhookSignatureVerifier(@Value("${razorpay.webhook-secret:}") String webhookSecret) {
        this.webhookSecret = webhookSecret;
    }

    public boolean isValid(byte[] body, String signature) {
        if (webhookSecret.isBlank()) {
            log.error("razorpay.webhook-secret is not configured .. rejecting webhook");
            return false;
        }
        if (signature == null) {
            return false;
        }

        // isEqual takes the same time wherever the first difference is, so the signature can't be guessed
        return MessageDigest.isEqual(
                sign(body).getBytes(StandardCharsets.UTF_8),
                signature.getBytes(StandardCharsets.UTF_8));
    }

    private String sign(byte[] body) {
        try {
            Mac mac = Mac.getInstance(ALGORITHM);
            mac.init(new SecretKeySpec(webhookSecret.getBytes(StandardCharsets.UTF_8), ALGORITHM));
            return HexFormat.of().formatHex(mac.doFinal(body));
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException("can't compute the webhook signature", e);
        }
    }
}
