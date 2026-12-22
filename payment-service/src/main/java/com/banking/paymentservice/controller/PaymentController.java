package com.banking.paymentservice.controller;

import java.util.Map;

import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import com.banking.paymentservice.audit.AuditPublisher;
import com.banking.paymentservice.dto.CreatePaymentRequest;
import com.banking.paymentservice.dto.PaymentOrderResponse;
import com.banking.paymentservice.service.PaymentService;
import com.banking.paymentservice.service.WebhookSignatureVerifier;

import com.razorpay.RazorpayException;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.json.JsonMapper;

@RestController
@RequestMapping("/api/v1/payments")
@Slf4j
@RequiredArgsConstructor
public class PaymentController {

    private final PaymentService paymentService;
    private final WebhookSignatureVerifier signatureVerifier;
    private final JsonMapper jsonMapper;
    private final AuditPublisher auditPublisher;

    @PostMapping("/create-order")
    public ResponseEntity<PaymentOrderResponse> createPaymentOrder(
            @Valid @RequestBody CreatePaymentRequest request, Authentication authentication)
            throws RazorpayException {
        return ResponseEntity.status(HttpStatus.CREATED)
                .body(paymentService.createPaymentOrder(request, authentication.getName()));
    }

    // Razorpay webhook endpoint to handle payment status updates
    // no Keycloak token here (Razorpay has none) : the HMAC signature proves it comes from Razorpay
    @PostMapping("/webhook")
    public ResponseEntity<String> handleWebhook(
            @RequestBody byte[] body, // raw body : the signature covers the exact bytes
            @RequestHeader(name = "X-Razorpay-Signature", required = false) String signature) {
        if (!signatureVerifier.isValid(body, signature)) {
            log.warn("webhook rejected : missing or invalid signature");
            auditPublisher.publish("unknown", "PAYMENT_WEBHOOK", "PAYMENT", null, "DENIED",
                    Map.of("reason", "missing or invalid signature"));
            return ResponseEntity.status(HttpStatus.UNAUTHORIZED).body("invalid signature");
        }

        paymentService.handleWebhook(jsonMapper.readValue(body, new TypeReference<Map<String, Object>>() {
        }));
        return ResponseEntity.ok("webhook processed");
    }

}
