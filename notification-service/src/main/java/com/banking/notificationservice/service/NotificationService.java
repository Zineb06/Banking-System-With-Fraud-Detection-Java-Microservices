package com.banking.notificationservice.service;

import java.util.Map;

import org.springframework.kafka.annotation.KafkaListener;
import org.springframework.messaging.handler.annotation.Payload;
import org.springframework.stereotype.Service;

import lombok.extern.slf4j.Slf4j;

@Slf4j
@Service
public class NotificationService {

    @KafkaListener(topics = "transaction.otp.generated")
    public void consumeOtpGenerated(@Payload Map<String, Object> payload){
        try{
            String transactionId = (String) payload.get("transactionId");
            String accountNumber = (String) payload.get("accountNumber");
            String otp = (String) payload.get("otp");
            String amount = String.valueOf(payload.get("amount"));
            String reason = (String) payload.get("reason");
    
            sendAlert(
                "Transaction verification required",
                String.format("Suspicious activity detected on your account. "+
                              "reason : %s. " + 
                              "a transaction of %s amount is pending for verification. " + 
                              "your OTP is : %s .. it is valid for 5 minutes. " + 
                              "If this wasnt you, ignore this message",
                              reason, amount, otp
                            )
            );

        } 
        catch(Exception e){
            log.error("Error while sending OTP notification : {}", e.getMessage());
        }
        
    }

    private void sendAlert(String title, String message){
        // send alert to user via email or sms
        log.info("{} - {}", title, message);
    }

}
