package com.banking.auditservice.repository;

import java.util.List;

import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.Repository;
import org.springframework.data.repository.query.Param;

import com.banking.auditservice.entity.AuditEvent;

/**
 * Extends the bare Repository on purpose: only save, find and search exist, no update and no delete.
 */
public interface AuditEventRepository extends Repository<AuditEvent, String> {

    AuditEvent save(AuditEvent event);

    boolean existsById(String eventId);

    /** newest first; a null filter matches everything */
    @Query("""
            select e from AuditEvent e
            where (:actor is null or e.actor = :actor)
              and (:action is null or e.action = :action)
              and (:resourceId is null or e.resourceId = :resourceId)
              and (:outcome is null or e.outcome = :outcome)
            order by e.occurredAt desc""")
    List<AuditEvent> search(@Param("actor") String actor, @Param("action") String action,
            @Param("resourceId") String resourceId, @Param("outcome") String outcome, Pageable page);
}
