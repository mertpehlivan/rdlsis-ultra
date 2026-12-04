package net.rdlultra.audit;

import java.util.Map;
import java.util.Objects;
import java.util.UUID;

/**
 * One audited action.
 *
 * @param action          stable verb, e.g. {@code user.create}, {@code unit.move}
 * @param entityType      aggregate type, e.g. {@code UserAccount}
 * @param entityId        aggregate id (string form)
 * @param subjectPersonId person the change is about (enables crypto-shredding); may be null
 * @param changes         field → [before, after] or any JSON-serialisable detail; may be null
 * @param reason          free-text justification (required for impersonation, freezes, deletes)
 */
public record AuditEntry(String action, String entityType, String entityId, UUID subjectPersonId,
                         Map<String, Object> changes, String reason) {

    public AuditEntry {
        Objects.requireNonNull(action, "action");
        Objects.requireNonNull(entityType, "entityType");
    }

    public static AuditEntry of(String action, String entityType, Object entityId) {
        return new AuditEntry(action, entityType, entityId == null ? null : entityId.toString(), null, null, null);
    }

    public AuditEntry withSubject(UUID personId) {
        return new AuditEntry(action, entityType, entityId, personId, changes, reason);
    }

    public AuditEntry withChanges(Map<String, Object> c) {
        return new AuditEntry(action, entityType, entityId, subjectPersonId, c, reason);
    }

    public AuditEntry withReason(String r) {
        return new AuditEntry(action, entityType, entityId, subjectPersonId, changes, r);
    }
}
