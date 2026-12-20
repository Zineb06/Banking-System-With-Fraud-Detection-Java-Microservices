package com.banking.paymentservice.controller;

import static org.mockito.Mockito.verify;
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
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;

import com.banking.paymentservice.service.PaymentService;
import com.banking.paymentservice.service.WebhookSignatureVerifier;

@WebMvcTest(controllers = PaymentController.class, properties = "razorpay.webhook-secret=test-secret")
@Import(WebhookSignatureVerifier.class)
class PaymentWebhookTest {

    private static final String BODY = "{\"event\":\"payment.captured\",\"note\":\"re\u00e7u\"}";
    // HMAC-SHA256 of BODY with the key "test-secret", computed outside of the application
    private static final String SIGNATURE = "23fb6be182c5574224b24ec8a427319cb45d87dfe64dbfecf71149d4e5ddbc3b";

    @Autowired
    private MockMvc mockMvc;

    @MockitoBean
    private PaymentService paymentService;

    @Test
    void signedWebhookIsProcessed() throws Exception {
        mockMvc.perform(webhook(BODY).header("X-Razorpay-Signature", SIGNATURE)).andExpect(status().isOk());

        verify(paymentService).handleWebhook(Map.of("event", "payment.captured", "note", "re\u00e7u"));
    }

    @Test
    void webhookWithoutSignatureIsRejected() throws Exception {
        mockMvc.perform(webhook(BODY)).andExpect(status().isUnauthorized());

        verifyNoInteractions(paymentService);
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
