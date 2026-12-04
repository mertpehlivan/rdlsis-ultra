package net.rdlultra.audit.internal;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import net.rdlultra.shared.domain.Ids;
import org.hibernate.annotations.ColumnTransformer;

import java.time.Instant;
import java.util.UUID;

@Entity
@Table(name = "audit_event")
class AuditEvent {

    @Id
    private UUID id = Ids.newId();

    @Column(name = "occurred_at", nullable = false)
    private Instant occurredAt;

    @Column(name = "actor_user_id")
    private UUID actorUserId;

    @Column(name = "on_behalf_of_user")
    private UUID onBehalfOfUser;

    @Column(nullable = false)
    private String action;

    @Column(name = "entity_type", nullable = false)
    private String entityType;

    @Column(name = "entity_id")
    private String entityId;

    @Column(name = "subject_person_id")
    private UUID subjectPersonId;

    @ColumnTransformer(write = "?::jsonb")
    @Column(columnDefinition = "jsonb")
    private String changes;

    @Column(name = "changes_sealed")
    private byte[] changesSealed;

    private String reason;

    @Column(name = "client_ip")
    private String clientIp;

    protected AuditEvent() {
    }

    AuditEvent(Instant occurredAt, UUID actorUserId, UUID onBehalfOfUser, String action, String entityType,
               String entityId, UUID subjectPersonId, String changes, byte[] changesSealed, String reason,
               String clientIp) {
        this.occurredAt = occurredAt;
        this.actorUserId = actorUserId;
        this.onBehalfOfUser = onBehalfOfUser;
        this.action = action;
        this.entityType = entityType;
        this.entityId = entityId;
        this.subjectPersonId = subjectPersonId;
        this.changes = changes;
        this.changesSealed = changesSealed;
        this.reason = reason;
        this.clientIp = clientIp;
    }

    UUID getId() {
        return id;
    }

    Instant getOccurredAt() {
        return occurredAt;
    }

    UUID getActorUserId() {
        return actorUserId;
    }

    UUID getOnBehalfOfUser() {
        return onBehalfOfUser;
    }

    String getAction() {
        return action;
    }

    String getEntityType() {
        return entityType;
    }

    String getEntityId() {
        return entityId;
    }

    UUID getSubjectPersonId() {
        return subjectPersonId;
    }

    String getChanges() {
        return changes;
    }

    byte[] getChangesSealed() {
        return changesSealed;
    }

    String getReason() {
        return reason;
    }

    String getClientIp() {
        return clientIp;
    }
}
