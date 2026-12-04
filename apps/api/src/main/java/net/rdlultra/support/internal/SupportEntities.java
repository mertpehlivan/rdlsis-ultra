package net.rdlultra.support.internal;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import net.rdlultra.shared.domain.BaseEntity;
import net.rdlultra.shared.domain.DomainException;
import net.rdlultra.shared.domain.Ids;

import java.time.Instant;
import java.util.EnumSet;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

@Entity
@Table(name = "support_ticket")
class SupportTicket extends BaseEntity {

    enum Channel { PORTAL, CONTACT_FORM }

    enum Status { OPEN, IN_PROGRESS, WAITING_USER, RESOLVED, CLOSED }

    enum Priority { LOW, NORMAL, HIGH, URGENT }

    /** Allowed staff transitions; CLOSED can only be reopened by staff. */
    static final Map<Status, Set<Status>> TRANSITIONS = Map.of(
            Status.OPEN, EnumSet.of(Status.IN_PROGRESS, Status.WAITING_USER, Status.RESOLVED, Status.CLOSED),
            Status.IN_PROGRESS, EnumSet.of(Status.OPEN, Status.WAITING_USER, Status.RESOLVED, Status.CLOSED),
            Status.WAITING_USER, EnumSet.of(Status.OPEN, Status.IN_PROGRESS, Status.RESOLVED, Status.CLOSED),
            Status.RESOLVED, EnumSet.of(Status.OPEN, Status.CLOSED),
            Status.CLOSED, EnumSet.of(Status.OPEN));

    @Column(nullable = false, updatable = false)
    String reference;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, updatable = false)
    Channel channel;

    @Column(name = "requester_user_id")
    UUID requesterUserId;

    @Column(name = "requester_person_id")
    UUID requesterPersonId;

    @Column(name = "requester_email", nullable = false)
    String requesterEmail;

    @Column(name = "requester_name")
    String requesterName;

    @Column(nullable = false)
    String locale;

    @Column(name = "category_code", nullable = false)
    String categoryCode;

    @Column(nullable = false)
    String subject;

    @Column(nullable = false)
    String body;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false)
    Status status = Status.OPEN;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false)
    Priority priority = Priority.NORMAL;

    @Column(name = "assignee_user_id")
    UUID assigneeUserId;

    @Column(name = "sla_due_at", nullable = false)
    Instant slaDueAt;

    @Column(name = "first_response_at")
    Instant firstResponseAt;

    @Column(name = "resolved_at")
    Instant resolvedAt;

    @Column(name = "closed_at")
    Instant closedAt;

    @Column(name = "verified_at")
    Instant verifiedAt;

    @Column(name = "verification_hash")
    String verificationHash;

    @Column(name = "verification_expires_at")
    Instant verificationExpiresAt;

    @Column(name = "tracking_hash")
    String trackingHash;

    @Column(name = "tracking_token_sealed")
    byte[] trackingTokenSealed;

    protected SupportTicket() {
    }

    SupportTicket(Channel channel, String email, String name, String locale, String category, String subject, String body) {
        this.reference = Ids.newPublicId().toUpperCase(java.util.Locale.ROOT);
        this.channel = channel;
        this.requesterEmail = email.strip().toLowerCase(java.util.Locale.ROOT);
        this.requesterName = name == null || name.isBlank() ? null : name.strip();
        this.locale = locale;
        this.categoryCode = category;
        this.subject = subject.strip();
        this.body = body.strip();
    }

    void moveTo(Status target, Instant now) {
        if (target == status) {
            return;
        }
        if (!TRANSITIONS.get(status).contains(target)) {
            throw new DomainException.Conflict("invalid_status_transition", status + " → " + target);
        }
        status = target;
        switch (target) {
            case RESOLVED -> resolvedAt = now;
            case CLOSED -> closedAt = now;
            case OPEN -> {
                resolvedAt = null;
                closedAt = null;
            }
            default -> {
            }
        }
    }

    boolean overdue(Instant now) {
        return firstResponseAt == null && status != Status.RESOLVED && status != Status.CLOSED && now.isAfter(slaDueAt);
    }
}

@Entity
@Table(name = "support_message")
class SupportMessage {

    enum AuthorKind { REQUESTER, STAFF, SYSTEM }

    @Id
    UUID id = Ids.newId();

    @Column(name = "ticket_id", nullable = false, updatable = false)
    UUID ticketId;

    @Column(name = "created_at", nullable = false, updatable = false)
    Instant createdAt;

    @Column(name = "author_user_id")
    UUID authorUserId;

    @Enumerated(EnumType.STRING)
    @Column(name = "author_kind", nullable = false)
    AuthorKind authorKind;

    @Column(nullable = false)
    boolean internal;

    @Column(nullable = false)
    String body;

    protected SupportMessage() {
    }

    SupportMessage(UUID ticketId, Instant at, UUID author, AuthorKind kind, boolean internal, String body) {
        this.ticketId = ticketId;
        this.createdAt = at;
        this.authorUserId = author;
        this.authorKind = kind;
        this.internal = internal;
        this.body = body.strip();
    }
}
