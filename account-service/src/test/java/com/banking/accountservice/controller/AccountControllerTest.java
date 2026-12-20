package com.banking.accountservice.controller;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.math.BigDecimal;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest;
import org.springframework.http.MediaType;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;

import com.banking.accountservice.dto.AccountResponse;
import com.banking.accountservice.service.AccountService;

@WebMvcTest(AccountController.class)
class AccountControllerTest {

    @Autowired
    private MockMvc mockMvc;

    @MockitoBean
    private AccountService accountService;

    @Test
    void createAccountReturns201() throws Exception {
        AccountResponse response = new AccountResponse();
        response.setAccountNumber("000000000001");
        when(accountService.createAccount(any())).thenReturn(response);

        mockMvc.perform(post("/api/v1/accounts").contentType(MediaType.APPLICATION_JSON).content("""
                {"accountHolderName":"Alice","email":"alice@example.com","phone":"0600000001",
                 "accountType":"SAVINGS","initialDeposit":1000}"""))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.accountNumber").value("000000000001"));
    }

    @ParameterizedTest
    @ValueSource(strings = {
            // blank name
            "{\"accountHolderName\":\"\",\"email\":\"a@b.com\",\"phone\":\"06\",\"accountType\":\"SAVINGS\",\"initialDeposit\":1}",
            // invalid email
            "{\"accountHolderName\":\"A\",\"email\":\"nope\",\"phone\":\"06\",\"accountType\":\"SAVINGS\",\"initialDeposit\":1}",
            // missing account type
            "{\"accountHolderName\":\"A\",\"email\":\"a@b.com\",\"phone\":\"06\",\"initialDeposit\":1}",
            // negative deposit
            "{\"accountHolderName\":\"A\",\"email\":\"a@b.com\",\"phone\":\"06\",\"accountType\":\"SAVINGS\",\"initialDeposit\":-1}"
    })
    void createAccountRejectsInvalidInput(String body) throws Exception {
        mockMvc.perform(post("/api/v1/accounts").contentType(MediaType.APPLICATION_JSON).content(body))
                .andExpect(status().isBadRequest());
        verifyNoInteractions(accountService);
    }

    @Test
    void getBalanceReturnsAmount() throws Exception {
        when(accountService.getBalance("111")).thenReturn(new BigDecimal("250.75"));

        mockMvc.perform(get("/api/v1/accounts/111/balance"))
                .andExpect(status().isOk())
                .andExpect(content().string("250.75"));
    }

    @Test
    void deductCallsServiceWithAmount() throws Exception {
        mockMvc.perform(put("/api/v1/accounts/111/deduct").param("amount", "40.25"))
                .andExpect(status().isOk());

        verify(accountService).deductBalance("111", new BigDecimal("40.25"));
    }

    @Test
    void blockCallsService() throws Exception {
        mockMvc.perform(put("/api/v1/accounts/111/block")).andExpect(status().isOk());

        verify(accountService).blockAccount("111");
    }

    @Test
    void creditCallsServiceWithAmount() throws Exception {
        mockMvc.perform(put("/api/v1/accounts/111/credit").param("amount", "40.25"))
                .andExpect(status().isOk());

        verify(accountService).creditBalance("111", new BigDecimal("40.25"));
    }
}
