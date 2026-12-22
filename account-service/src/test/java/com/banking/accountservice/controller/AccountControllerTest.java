package com.banking.accountservice.controller;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.jwt;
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
import org.mockito.ArgumentCaptor;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.JwtRequestPostProcessor;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;

import com.banking.accountservice.dto.AccountResponse;
import com.banking.accountservice.security.Caller;
import com.banking.accountservice.security.SecurityConfig;
import com.banking.accountservice.service.AccountService;

@WebMvcTest(AccountController.class)
@Import(SecurityConfig.class)
class AccountControllerTest {

    private static final String VALID_ACCOUNT = """
            {"accountHolderName":"Alice","email":"alice@example.com","phone":"0600000001",
             "accountType":"SAVINGS","initialDeposit":1000}""";

    @Autowired
    private MockMvc mockMvc;

    @MockitoBean
    private AccountService accountService;

    /** a request carrying a valid JWT for user "alice" with the given Keycloak roles */
    private static JwtRequestPostProcessor user(String... roles) {
        SimpleGrantedAuthority[] authorities = new SimpleGrantedAuthority[roles.length];
        for (int i = 0; i < roles.length; i++) {
            authorities[i] = new SimpleGrantedAuthority("ROLE_" + roles[i]);
        }
        return jwt().jwt(token -> token.subject("alice")).authorities(authorities);
    }

    @Test
    void requestWithoutTokenIsRejectedWith401() throws Exception {
        mockMvc.perform(get("/api/v1/accounts/111/balance")).andExpect(status().isUnauthorized());
        verifyNoInteractions(accountService);
    }

    @Test
    void customerCreatesAccountAndBecomesItsOwner() throws Exception {
        AccountResponse response = new AccountResponse();
        response.setAccountNumber("000000000001");
        when(accountService.createAccount(any(), eq("alice"))).thenReturn(response);

        mockMvc.perform(post("/api/v1/accounts").with(user("CUSTOMER"))
                .contentType(MediaType.APPLICATION_JSON).content(VALID_ACCOUNT))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.accountNumber").value("000000000001"));
    }

    @Test
    void onlyCustomersCanCreateAccounts() throws Exception {
        mockMvc.perform(post("/api/v1/accounts").with(user("ADMIN"))
                .contentType(MediaType.APPLICATION_JSON).content(VALID_ACCOUNT))
                .andExpect(status().isForbidden());
        verifyNoInteractions(accountService);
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
        mockMvc.perform(post("/api/v1/accounts").with(user("CUSTOMER"))
                .contentType(MediaType.APPLICATION_JSON).content(body))
                .andExpect(status().isBadRequest());
        verifyNoInteractions(accountService);
    }

    @Test
    void getBalancePassesTheCallerToTheService() throws Exception {
        when(accountService.getBalance(eq("111"), any())).thenReturn(new BigDecimal("250.75"));

        mockMvc.perform(get("/api/v1/accounts/111/balance").with(user("CUSTOMER")))
                .andExpect(status().isOk())
                .andExpect(content().string("250.75"));

        ArgumentCaptor<Caller> caller = ArgumentCaptor.forClass(Caller.class);
        verify(accountService).getBalance(eq("111"), caller.capture());
        assertThat(caller.getValue().id()).isEqualTo("alice");
        assertThat(caller.getValue().roles()).containsExactly("CUSTOMER");
    }

    @Test
    void someoneElsesAccountGives403() throws Exception {
        when(accountService.getBalance(eq("111"), any())).thenThrow(new AccessDeniedException("not your account"));

        mockMvc.perform(get("/api/v1/accounts/111/balance").with(user("CUSTOMER")))
                .andExpect(status().isForbidden());
    }

    @Test
    void myAccountsUsesTheUserIdFromTheToken() throws Exception {
        mockMvc.perform(get("/api/v1/accounts/mine").with(user("CUSTOMER"))).andExpect(status().isOk());

        verify(accountService).getMyAccounts("alice");
    }

    @Test
    void customersCannotDeductOrCredit() throws Exception {
        mockMvc.perform(put("/api/v1/accounts/111/deduct").param("amount", "40.25").with(user("CUSTOMER", "ADMIN")))
                .andExpect(status().isForbidden());
        mockMvc.perform(put("/api/v1/accounts/111/credit").param("amount", "40.25").with(user("CUSTOMER", "ADMIN")))
                .andExpect(status().isForbidden());
        verifyNoInteractions(accountService);
    }

    @Test
    void serviceCanDeduct() throws Exception {
        mockMvc.perform(put("/api/v1/accounts/111/deduct").param("amount", "40.25").with(user("SERVICE")))
                .andExpect(status().isOk());

        verify(accountService).deductBalance("111", new BigDecimal("40.25"));
    }

    @Test
    void serviceCanCredit() throws Exception {
        mockMvc.perform(put("/api/v1/accounts/111/credit").param("amount", "40.25").with(user("SERVICE")))
                .andExpect(status().isOk());

        verify(accountService).creditBalance("111", new BigDecimal("40.25"));
    }

    @Test
    void customerCannotBlock() throws Exception {
        mockMvc.perform(put("/api/v1/accounts/111/block").with(user("CUSTOMER"))).andExpect(status().isForbidden());
        verifyNoInteractions(accountService);
    }

    @Test
    void adminCanBlock() throws Exception {
        mockMvc.perform(put("/api/v1/accounts/111/block").with(user("ADMIN"))).andExpect(status().isOk());

        verify(accountService).blockAccount("111", "alice");
    }
}
