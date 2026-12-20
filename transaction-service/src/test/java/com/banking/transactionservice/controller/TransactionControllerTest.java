package com.banking.transactionservice.controller;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.util.List;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest;
import org.springframework.http.MediaType;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;

import com.banking.transactionservice.dto.TransactionResponse;
import com.banking.transactionservice.entity.TransactionStatus;
import com.banking.transactionservice.service.TransactionService;

@WebMvcTest(TransactionController.class)
class TransactionControllerTest {

    @Autowired
    private MockMvc mockMvc;

    @MockitoBean
    private TransactionService transactionService;

    @Test
    void getTransactionReturnsJson() throws Exception {
        when(transactionService.getTransaction("tx-1")).thenReturn(response("tx-1"));

        mockMvc.perform(get("/api/v1/transactions/tx-1"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.id").value("tx-1"))
                .andExpect(jsonPath("$.status").value("PROCESSING"));
    }

    @Test
    void historyReturnsList() throws Exception {
        when(transactionService.getTransactionHistory("111"))
                .thenReturn(List.of(response("tx-2"), response("tx-1")));

        mockMvc.perform(get("/api/v1/transactions/account/111"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.length()").value(2))
                .andExpect(jsonPath("$[0].id").value("tx-2"));
    }

    @Test
    void transferIsAPostEndpoint() throws Exception {
        when(transactionService.transfer(any())).thenReturn(response("tx-1"));

        mockMvc.perform(post("/api/v1/transactions/transfer").contentType(MediaType.APPLICATION_JSON)
                .content("{\"senderAccountNumber\":\"111\",\"receiverAccountNumber\":\"222\",\"amount\":10}"))
                .andExpect(status().isCreated());
    }

    @Test
    void verifyOtpEndpointExists() throws Exception {
        mockMvc.perform(post("/api/v1/transactions/tx-1/verify").param("otp", "123456"))
                .andExpect(status().isOk());

        verify(transactionService).verifyOTP("tx-1", "123456");
    }

    private static TransactionResponse response(String id) {
        TransactionResponse response = new TransactionResponse();
        response.setId(id);
        response.setStatus(TransactionStatus.PROCESSING);
        return response;
    }
}
