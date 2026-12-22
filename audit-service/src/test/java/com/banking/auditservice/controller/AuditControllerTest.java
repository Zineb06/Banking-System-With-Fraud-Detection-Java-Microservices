package com.banking.auditservice.controller;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.jwt;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.time.Instant;
import java.util.List;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest;
import org.springframework.context.annotation.Import;
import org.springframework.data.domain.PageRequest;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;

import com.banking.auditservice.entity.AuditEvent;
import com.banking.auditservice.repository.AuditEventRepository;
import com.banking.auditservice.security.SecurityConfig;

@WebMvcTest(AuditController.class)
@Import(SecurityConfig.class)
class AuditControllerTest {

    @Autowired
    private MockMvc mockMvc;

    @MockitoBean
    private AuditEventRepository repository;

    @Test
    void withoutTokenIs401() throws Exception {
        mockMvc.perform(get("/api/v1/audit/events")).andExpect(status().isUnauthorized());
        verifyNoInteractions(repository);
    }

    @Test
    void customerIs403() throws Exception {
        mockMvc.perform(get("/api/v1/audit/events").with(jwt().authorities(new SimpleGrantedAuthority("ROLE_CUSTOMER"))))
                .andExpect(status().isForbidden());
        verifyNoInteractions(repository);
    }

    @Test
    void adminSearchesWithFilters() throws Exception {
        when(repository.search(eq("alice-id"), isNull(), isNull(), eq("DENIED"), any())).thenReturn(List.of(
                new AuditEvent("e-1", Instant.parse("2026-12-20T10:00:00Z"), null, "account-service", "alice-id",
                        "ACCOUNT_READ", "ACCOUNT", "111", "DENIED", null, null)));

        mockMvc.perform(get("/api/v1/audit/events").param("actor", "alice-id").param("outcome", "DENIED")
                .with(jwt().authorities(new SimpleGrantedAuthority("ROLE_ADMIN"))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$[0].action").value("ACCOUNT_READ"));
    }

    @Test
    void pageSizeIsCapped() throws Exception {
        mockMvc.perform(get("/api/v1/audit/events").param("size", "100000")
                .with(jwt().authorities(new SimpleGrantedAuthority("ROLE_ADMIN"))))
                .andExpect(status().isOk());

        verify(repository).search(null, null, null, null, PageRequest.of(0, 200));
    }

    @Test
    void nothingCanBeDeletedEvenByAnAdmin() throws Exception {
        mockMvc.perform(delete("/api/v1/audit/events").with(jwt().authorities(new SimpleGrantedAuthority("ROLE_ADMIN"))))
                .andExpect(status().isMethodNotAllowed());
    }
}
