package com.banking.transactionservice.controller;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.jwt;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.util.List;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.JwtRequestPostProcessor;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;

import com.banking.transactionservice.dto.TransactionResponse;
import com.banking.transactionservice.entity.TransactionStatus;
import com.banking.transactionservice.security.SecurityConfig;
import com.banking.transactionservice.service.InvalidOtpException;
import com.banking.transactionservice.service.TransactionService;

@WebMvcTest(TransactionController.class)
@Import(SecurityConfig.class)
class TransactionControllerTest {

    private static final String TRANSFER = "{\"senderAccountNumber\":\"111\",\"receiverAccountNumber\":\"222\",\"amount\":10}";

    @Autowired
    private MockMvc mockMvc;

    @MockitoBean
    private TransactionService transactionService;

    private static JwtRequestPostProcessor user(String role) {
        return jwt().jwt(token -> token.subject("alice-id")).authorities(new SimpleGrantedAuthority("ROLE_" + role));
    }

    @Test
    void requestWithoutTokenIsRejectedWith401() throws Exception {
        mockMvc.perform(post("/api/v1/transactions/transfer").contentType(MediaType.APPLICATION_JSON).content(TRANSFER))
                .andExpect(status().isUnauthorized());
        verifyNoInteractions(transactionService);
    }

    @Test
    void getTransactionReturnsJson() throws Exception {
        when(transactionService.getTransaction(eq("tx-1"), any())).thenReturn(response("tx-1"));

        mockMvc.perform(get("/api/v1/transactions/tx-1").with(user("CUSTOMER")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.id").value("tx-1"))
                .andExpect(jsonPath("$.status").value("PROCESSING"));
    }

    @Test
    void historyReturnsList() throws Exception {
        when(transactionService.getTransactionHistory(eq("111"), any()))
                .thenReturn(List.of(response("tx-2"), response("tx-1")));

        mockMvc.perform(get("/api/v1/transactions/account/111").with(user("CUSTOMER")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.length()").value(2))
                .andExpect(jsonPath("$[0].id").value("tx-2"));
    }

    @Test
    void someoneElsesHistoryGives403() throws Exception {
        when(transactionService.getTransactionHistory(eq("111"), any())).thenThrow(new AccessDeniedException("no"));

        mockMvc.perform(get("/api/v1/transactions/account/111").with(user("CUSTOMER")))
                .andExpect(status().isForbidden());
    }

    @Test
    void customerTransfersWithTheirUserId() throws Exception {
        when(transactionService.transfer(any(), eq("alice-id"))).thenReturn(response("tx-1"));

        mockMvc.perform(post("/api/v1/transactions/transfer").with(user("CUSTOMER"))
                .contentType(MediaType.APPLICATION_JSON).content(TRANSFER))
                .andExpect(status().isCreated());
    }

    @Test
    void adminCannotMoveMoney() throws Exception {
        mockMvc.perform(post("/api/v1/transactions/transfer").with(user("ADMIN"))
                .contentType(MediaType.APPLICATION_JSON).content(TRANSFER))
                .andExpect(status().isForbidden());
        verifyNoInteractions(transactionService);
    }

    @Test
    void verifyOtpUsesTheUserIdFromTheToken() throws Exception {
        mockMvc.perform(post("/api/v1/transactions/tx-1/verify").param("otp", "123456").with(user("CUSTOMER")))
                .andExpect(status().isOk());

        verify(transactionService).verifyOTP("tx-1", "123456", "alice-id");
    }

    @Test
    void wrongOtpWithAttemptsLeftGives400() throws Exception {
        when(transactionService.verifyOTP("tx-1", "000000", "alice-id")).thenThrow(new InvalidOtpException(2));

        mockMvc.perform(post("/api/v1/transactions/tx-1/verify").param("otp", "000000").with(user("CUSTOMER")))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.attemptsLeft").value(2));
    }

    private static TransactionResponse response(String id) {
        TransactionResponse response = new TransactionResponse();
        response.setId(id);
        response.setStatus(TransactionStatus.PROCESSING);
        return response;
    }
}
