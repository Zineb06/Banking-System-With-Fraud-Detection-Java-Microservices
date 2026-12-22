package com.banking.auditservice.controller;

import java.util.List;

import org.springframework.data.domain.PageRequest;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import com.banking.auditservice.entity.AuditEvent;
import com.banking.auditservice.repository.AuditEventRepository;

import lombok.RequiredArgsConstructor;

/** read-only search in the audit trail, for admins (see SecurityConfig) */
@RestController
@RequestMapping("/api/v1/audit")
@RequiredArgsConstructor
public class AuditController {

    private static final int MAX_PAGE_SIZE = 200;

    private final AuditEventRepository repository;

    // e.g. GET /api/v1/audit/events?actor=<user id>&outcome=DENIED
    @GetMapping("/events")
    public ResponseEntity<List<AuditEvent>> search(
            @RequestParam(required = false) String actor,
            @RequestParam(required = false) String action,
            @RequestParam(required = false) String resourceId,
            @RequestParam(required = false) String outcome,
            @RequestParam(defaultValue = "0") int page,
            @RequestParam(defaultValue = "50") int size) {
        PageRequest pageRequest = PageRequest.of(Math.max(page, 0), Math.min(Math.max(size, 1), MAX_PAGE_SIZE));
        return ResponseEntity.ok(repository.search(actor, action, resourceId, outcome, pageRequest));
    }
}
