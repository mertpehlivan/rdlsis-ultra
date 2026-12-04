package net.rdlultra.audit.internal;

import net.rdlultra.shared.web.PageResponse;
import org.springframework.data.domain.PageRequest;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.time.Instant;
import java.util.Map;
import java.util.UUID;

/** M2: the audit log is not unit-scoped — audit.view institution-wide only. L12: reads are audited. */
@RestController
@RequestMapping("/api/v1/admin/audit")
class AuditController {

    private final AuditEventRepository events;
    private final AuditLogService service;

    AuditController(AuditEventRepository events, AuditLogService service) {
        this.events = events;
        this.service = service;
    }

    record AuditEventView(UUID id, Instant occurredAt, UUID actorUserId, UUID onBehalfOfUser, String action,
                          String entityType, String entityId, UUID subjectPersonId, Map<String, Object> changes,
                          boolean changesErased, String reason) {
    }

    @GetMapping
    @PreAuthorize("hasPermission('institution', 'audit.view')")
    PageResponse<AuditEventView> search(@RequestParam(required = false) String entityType,
                                        @RequestParam(required = false) String entityId,
                                        @RequestParam(required = false) UUID actor,
                                        @RequestParam(required = false) String action,
                                        @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE_TIME) Instant from,
                                        @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE_TIME) Instant to,
                                        @RequestParam(defaultValue = "0") int page,
                                        @RequestParam(defaultValue = "50") int size) {
        // L12: reading the audit log is itself audited (who looked for what)
        Map<String, Object> filter = new java.util.LinkedHashMap<>();
        filter.put("entityType", entityType);
        filter.put("entityId", entityId);
        filter.put("actor", actor == null ? null : actor.toString());
        filter.put("action", action);
        filter.put("from", from == null ? null : from.toString());
        filter.put("to", to == null ? null : to.toString());
        filter.put("page", page);
        filter.values().removeIf(java.util.Objects::isNull);
        service.record(net.rdlultra.audit.AuditEntry.of("audit.read", "AuditLog", null).withChanges(filter));
        Instant f = from == null ? Instant.EPOCH : from;
        Instant t = to == null ? Instant.now().plusSeconds(60) : to;
        var result = events.search(entityType, entityId, actor, action, f, t, PageRequest.of(page, Math.min(size, 200)));
        return PageResponse.of(result, e -> {
            var opened = service.openChanges(e);
            boolean erased = e.getChangesSealed() != null && opened.isEmpty();
            return new AuditEventView(e.getId(), e.getOccurredAt(), e.getActorUserId(), e.getOnBehalfOfUser(),
                    e.getAction(), e.getEntityType(), e.getEntityId(), e.getSubjectPersonId(),
                    opened.orElse(null), erased, e.getReason());
        });
    }
}
