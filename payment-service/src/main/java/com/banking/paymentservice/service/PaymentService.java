package com.banking.paymentservice.service;

import java.math.BigDecimal;
import java.util.HashMap;
import java.util.Map;
import java.util.UUID;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.stereotype.Service;

import com.banking.paymentservice.audit.AuditPublisher;
import com.banking.paymentservice.client.AccountClient;
import com.banking.paymentservice.dto.CreatePaymentRequest;
import com.banking.paymentservice.dto.PaymentOrderResponse;
import com.banking.paymentservice.repository.PaymentRepository;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;

import org.json.JSONObject;

import com.banking.paymentservice.entity.Payment;
import com.banking.paymentservice.entity.PaymentStatus;
import com.razorpay.Order;
import com.razorpay.RazorpayClient;
import com.razorpay.RazorpayException;

@Service
@Slf4j
@RequiredArgsConstructor
public class PaymentService {

    private final PaymentRepository paymentRepository;
    private final AccountClient accountClient;
    private final AuditPublisher auditPublisher;

    @Value("${razorpay.key-id}")
    private String keyId;

    @Value("${razorpay.key-secret}")
    private String keySecret;

    private static final String PAYMENT_COMPLETED_TOPIC = "payment.completed";
    private static final String PAYMENT_FAILED_TOPIC = "payment.failed";

    private final KafkaTemplate<String, Object> kafkaTemplate;

    /**
     * create razorpay payment org.w3c.dom.traversal
     * 
     * Flow :
     * 1 create order in razorpay
     * 2 save order payment record in db
     * 3 return order details to frontend
     * 4 frontend show Razorpay Checkout
     * 5 user pays
     * 6 razorpay calls webhook endpoint with payment status
     * 
     * @param request
     * @param userId Keycloak user id of the logged-in customer: must own the account
     * @return
     * @throws RazorpayException
     */

    public PaymentOrderResponse createPaymentOrder(CreatePaymentRequest request, String userId)
            throws RazorpayException {
        // Implement the logic to create a payment order using Razorpay API
        // Save the order details in the database
        // Return the order details to the frontend

        log.info("creating payment order for account: {} amount : {}",
                request.getAccountNumber(), request.getAmount());

        // you can only pay into your own account
        String ownerId = accountClient.ownerOf(request.getAccountNumber());
        if (userId == null || !userId.equals(ownerId)) {
            auditPublisher.publish(userId, "PAYMENT_ORDER_CREATED", "ACCOUNT", request.getAccountNumber(), "DENIED",
                    Map.of("reason", "account is not owned by the caller"));
            throw new AccessDeniedException("you can only pay into your own account");
        }

        RazorpayClient razorpayClient = new RazorpayClient(keyId, keySecret);

        // convert amount so that it is paid in cents
        int convertedAmount = request.getAmount()
                .multiply(new BigDecimal(100)).intValue();

        JSONObject orderRequest = new JSONObject();
        orderRequest.put("amount", convertedAmount);
        orderRequest.put("currency", "EUR");
        orderRequest.put("receipt", "rcpt_" + UUID.randomUUID().toString()
                .replace("-", "").substring(0, 10));

        Order razorpayOrder = razorpayClient.orders.create(orderRequest);

        log.info("razorpay order created : {}", razorpayOrder.get("id").toString());

        // save payment details ind db
        Payment payment = new Payment();
        payment.setRazorpayOrderId(razorpayOrder.get("id").toString());
        payment.setAccountNumber(request.getAccountNumber());
        payment.setInitiatedBy(userId);
        payment.setAmount(request.getAmount());
        payment.setCurrency("EUR");
        payment.setStatus(PaymentStatus.CREATED);
        payment.setDescription(request.getDescription());

        Payment savedPayment = paymentRepository.save(payment);
        auditPublisher.publish(userId, "PAYMENT_ORDER_CREATED", "PAYMENT", savedPayment.getId(), "SUCCESS",
                Map.of("accountNumber", request.getAccountNumber(), "amount", request.getAmount().toPlainString()));

        return new PaymentOrderResponse(
                savedPayment.getId(),
                razorpayOrder.get("id").toString(),
                request.getAmount(),
                "EUR",
                keyId,
                "CREATED");

    }

    public void handleWebhook(Map<String, Object> payload) {
        log.info("Received Razorpay webhook event: {}", payload.get("event"));

        String event = (String) payload.get("event");

        if ("payment.captured".equals(event)) {
            handlePaymentSuccess(payload);
        } else if ("payment.failed".equals(event)) {
            handlePaymentFailure(payload);
        }

    }

    private void handlePaymentSuccess(Map<String, Object> payload) {
        try {
            Map<String, Object> paymentData = extractPaymentData(payload);
            String orderId = (String) paymentData.get("order_id");
            String paymentId = (String) paymentData.get("id");

            Payment payment = paymentRepository.findByRazorpayOrderId(orderId)
                    .orElseThrow(() -> new RuntimeException("Payment not found for orderId: " + orderId));

            // Razorpay retries webhooks: a payment already completed is not completed (and credited) twice
            if (payment.getStatus() == PaymentStatus.COMPLETED) {
                log.info("payment {} already completed, ignoring the repeated webhook", payment.getId());
                return;
            }

            payment.setRazorpayPaymentId(paymentId);
            payment.setStatus(PaymentStatus.COMPLETED);
            paymentRepository.save(payment);

            // publish paiement completed event to kfka
            Map<String, Object> event = new HashMap<>();
            event.put("paymentId", payment.getId());
            event.put("accountNumber", payment.getAccountNumber());
            event.put("amount", payment.getAmount());
            event.put("razorpayPaymentId", paymentId);

            kafkaTemplate.send(PAYMENT_COMPLETED_TOPIC, payment.getId(), event);
            auditPublisher.publish("razorpay", "PAYMENT_COMPLETED", "PAYMENT", payment.getId(), "SUCCESS",
                    Map.of("razorpayPaymentId", String.valueOf(paymentId)));
            log.info("payment completed : {} ", payment.getId());

        } catch (Exception e) {
            log.error("Error processing payment webhook: {}", e.getMessage());
        }
    }

    private void handlePaymentFailure(Map<String, Object> payload) {
        try {
            Map<String, Object> paymentData = extractPaymentData(payload);
            String orderId = (String) paymentData.get("order_id");

            Payment payment = paymentRepository.findByRazorpayOrderId(orderId)
                    .orElseThrow(() -> new RuntimeException("Payment not found for orderId: " + orderId));

            // a late "failed" webhook must not undo a payment that already succeeded
            if (payment.getStatus() == PaymentStatus.COMPLETED || payment.getStatus() == PaymentStatus.FAILED) {
                log.info("payment {} already {}, ignoring the failed webhook", payment.getId(), payment.getStatus());
                return;
            }

            payment.setStatus(PaymentStatus.FAILED);
            payment.setFailureReason("payment failed via Razorpay");
            paymentRepository.save(payment);

            // publish paiement failed event to kfka
            Map<String, Object> event = new HashMap<>();
            event.put("paymentId", payment.getId());
            event.put("accountNumber", payment.getAccountNumber());
            event.put("amount", payment.getAmount());
            event.put("reason", "payment failed via Razorpay");

            kafkaTemplate.send(PAYMENT_FAILED_TOPIC, payment.getId(), event);
            auditPublisher.publish("razorpay", "PAYMENT_FAILED", "PAYMENT", payment.getId(), "FAILURE", null);
            log.info("payment failed : {} ", payment.getId());

        } catch (Exception e) {
            log.error("Error processing payment webhook: {}", e.getMessage());
        }
    }

    private Map<String, Object> extractPaymentData(Map<String, Object> payload) {
        Map<String, Object> entity = (Map<String, Object>) payload.get("payload");
        Map<String, Object> paymentWrapper = (Map<String, Object>) entity.get("payment");
        return (Map<String, Object>) paymentWrapper.get("entity");
    }

}
