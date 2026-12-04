package net.rdlultra.audit.internal;

import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.time.Instant;
import java.util.UUID;

interface AuditEventRepository extends JpaRepository<AuditEvent, UUID> {

    @Query("""
            select e from AuditEvent e
            where (:entityType is null or e.entityType = :entityType)
              and (:entityId is null or e.entityId = :entityId)
              and (:actor is null or e.actorUserId = :actor)
              and (:action is null or e.action = :action)
              and e.occurredAt >= :from and e.occurredAt < :to
            order by e.occurredAt desc
            """)
    Page<AuditEvent> search(@Param("entityType") String entityType, @Param("entityId") String entityId,
                            @Param("actor") UUID actor, @Param("action") String action,
                            @Param("from") Instant from, @Param("to") Instant to, Pageable pageable);
}

interface PersonDataKeyRepository extends JpaRepository<PersonDataKey, UUID> {
}
