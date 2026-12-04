package net.rdlultra.communication.internal;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import net.rdlultra.shared.domain.Ids;

import java.time.Duration;
import java.time.Instant;
import java.util.UUID;

@Entity
@Table(name = "email_message")
class EmailMessage {

    static final int MAX_ATTEMPTS = 8;

    enum Status { PENDING, SENT, FAILED }

    @Id
    private UUID id = Ids.newId();

    @Column(name = "created_at", nullable = false)
    private Instant createdAt;

    @Column(name = "to_address", nullable = false)
    private String toAddress;

    @Column(nullable = false)
    private String subject;

    @Column(name = "body_html", nullable = false)
    private String bodyHtml;

    @Column(name = "body_text", nullable = false)
    private String bodyText;

    @Column(name = "template_code")
    private String templateCode;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false)
    private Status status = Status.PENDING;

    @Column(nullable = false)
    private int attempts;

    @Column(name = "next_attempt_at", nullable = false)
    private Instant nextAttemptAt;

    @Column(name = "sent_at")
    private Instant sentAt;

    @Column(name = "last_error")
    private String lastError;

    /** Non-essential category (null = service mail). */
    private String category;

    @Column(name = "campaign_id")
    private UUID campaignId;

    @Column(name = "list_unsubscribe")
    private String listUnsubscribe;

    protected EmailMessage() {
    }

    EmailMessage(String toAddress, String subject, String bodyHtml, String bodyText, String templateCode, Instant now) {
        this.createdAt = now;
        this.toAddress = toAddress;
        this.subject = subject;
        this.bodyHtml = bodyHtml;
        this.bodyText = bodyText;
        this.templateCode = templateCode;
        this.nextAttemptAt = now;
    }

    EmailMessage nonEssential(String category, UUID campaignId, String unsubscribeUrl) {
        this.category = category;
        this.campaignId = campaignId;
        this.listUnsubscribe = unsubscribeUrl == null ? null : "<" + unsubscribeUrl + ">";
        return this;
    }

    String getListUnsubscribe() {
        return listUnsubscribe;
    }

    void markSent(Instant now) {
        this.status = Status.SENT;
        this.sentAt = now;
        this.lastError = null;
    }

    /** Exponential backoff: 1, 2, 4 … minutes; gives up after MAX_ATTEMPTS. */
    void markFailed(String error, Instant now) {
        this.attempts++;
        this.lastError = error == null ? null : error.substring(0, Math.min(error.length(), 1000));
        if (attempts >= MAX_ATTEMPTS) {
            this.status = Status.FAILED;
        } else {
            this.nextAttemptAt = now.plus(Duration.ofMinutes(1L << (attempts - 1)));
        }
    }

    UUID getId() {
        return id;
    }

    String getToAddress() {
        return toAddress;
    }

    String getSubject() {
        return subject;
    }

    String getBodyHtml() {
        return bodyHtml;
    }

    String getBodyText() {
        return bodyText;
    }

    Status getStatus() {
        return status;
    }

    int getAttempts() {
        return attempts;
    }
}
