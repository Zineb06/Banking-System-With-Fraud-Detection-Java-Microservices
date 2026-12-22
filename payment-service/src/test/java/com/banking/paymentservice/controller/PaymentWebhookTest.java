package com.banking.paymentservice.controller;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.jwt;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.nio.charset.StandardCharsets;
import java.util.Map;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;

import com.banking.paymentservice.audit.AuditPublisher;
import com.banking.paymentservice.dto.PaymentOrderResponse;
import com.banking.paymentservice.security.SecurityConfig;
import com.banking.paymentservice.service.PaymentService;
import com.banking.paymentservice.service.WebhookSignatureVerifier;

@WebMvcTest(controllers = PaymentController.class, properties = "razorpay.webhook-secret=test-secret")
@Import({ WebhookSignatureVerifier.class, SecurityConfig.class })
class PaymentWebhookTest {

    private static final String BODY = "{\"event\":\"payment.captured\",\"note\":\"re\u00e7u\"}";
    // HMAC-SHA256 of BODY with the key "test-secret", computed outside of the application
    private static final String SIGNATURE = "23fb6be182c5574224b24ec8a427319cb45d87dfe64dbfecf71149d4e5ddbc3b";

    @Autowired
    private MockMvc mockMvc;

    @MockitoBean
    private PaymentService paymentService;

    @MockitoBean
    private AuditPublisher auditPublisher;

    @Test
    void webhookNeedsNoKeycloakTokenOnlyTheSignature() throws Exception {
        // the requests below carry no JWT at all
        mockMvc.perform(webhook(BODY).header("X-Razorpay-Signature", SIGNATURE)).andExpect(status().isOk());
    }

    @Test
    void createOrderNeedsAToken() throws Exception {
        mockMvc.perform(post("/api/v1/payments/create-order").contentType(MediaType.APPLICATION_JSON)
                .content("{\"accountNumber\":\"111\",\"amount\":10}"))
                .andExpect(status().isUnauthorized());
        verifyNoInteractions(paymentService);
    }

    @Test
    void customerCreatesOrderWithTheirUserId() throws Exception {
        when(paymentService.createPaymentOrder(any(), eq("alice-id")))
                .thenReturn(new PaymentOrderResponse("p-1", "order_1", null, "EUR", "key", "CREATED"));

        mockMvc.perform(post("/api/v1/payments/create-order")
                .with(jwt().jwt(token -> token.subject("alice-id"))
                        .authorities(new SimpleGrantedAuthority("ROLE_CUSTOMER")))
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"accountNumber\":\"111\",\"amount\":10}"))
                .andExpect(status().isCreated());
    }

    @Test
    void signedWebhookIsProcessed() throws Exception {
        mockMvc.perform(webhook(BODY).header("X-Razorpay-Signature", SIGNATURE)).andExpect(status().isOk());

        verify(paymentService).handleWebhook(Map.of("event", "payment.captured", "note", "re\u00e7u"));
    }

    @Test
    void webhookWithoutSignatureIsRejected() throws Exception {
        mockMvc.perform(webhook(BODY)).andExpect(status().isUnauthorized());

        verifyNoInteractions(paymentService);
        verify(auditPublisher).publish(eq("unknown"), eq("PAYMENT_WEBHOOK"), eq("PAYMENT"), eq(null), eq("DENIED"),
                any());
    }

    @Test
    void webhookWithWrongSignatureIsRejected() throws Exception {
        mockMvc.perform(webhook(BODY).header("X-Razorpay-Signature", "0".repeat(64)))
                .andExpect(status().isUnauthorized());

        verifyNoInteractions(paymentService);
    }

    @Test
    void modifiedBodyIsRejected() throws Exception {
        mockMvc.perform(webhook(BODY.replace("captured", "failed")).header("X-Razorpay-Signature", SIGNATURE))
                .andExpect(status().isUnauthorized());

        verifyNoInteractions(paymentService);
    }

    private static MockHttpServletRequestBuilder webhook(String body) {
        return post("/api/v1/payments/webhook").contentType(MediaType.APPLICATION_JSON)
                .content(body.getBytes(StandardCharsets.UTF_8));
    }
}
