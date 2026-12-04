package net.rdlultra.communication.internal;

import jakarta.persistence.Column;
import jakarta.persistence.Convert;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Table;
import net.rdlultra.shared.domain.BaseEntity;
import net.rdlultra.shared.domain.DomainException;
import net.rdlultra.shared.domain.LocalizedText;
import net.rdlultra.shared.json.LocalizedTextConverter;
import org.hibernate.annotations.ColumnTransformer;

import java.time.Instant;

/** Bulk e-mail campaign: localised template + audience definition, throttled through the outbox. */
@Entity
@Table(name = "email_campaign")
class EmailCampaign extends BaseEntity {

    enum Status { DRAFT, SCHEDULED, SENDING, SENT, CANCELLED }

    @Column(nullable = false)
    String name;

    @Column(nullable = false)
    String category;

    @ColumnTransformer(write = "?::jsonb")
    @Column(nullable = false, columnDefinition = "jsonb")
    @Convert(converter = LocalizedTextConverter.class)
    LocalizedText subject;

    @ColumnTransformer(write = "?::jsonb")
    @Column(name = "body_text", nullable = false, columnDefinition = "jsonb")
    @Convert(converter = LocalizedTextConverter.class)
    LocalizedText bodyText;

    @ColumnTransformer(write = "?::jsonb")
    @Column(name = "body_html", columnDefinition = "jsonb")
    @Convert(converter = LocalizedTextConverter.class)
    LocalizedText bodyHtml;

    /** Audience definition as JSON (AudienceService.Audience). */
    @ColumnTransformer(write = "?::jsonb")
    @Column(nullable = false, columnDefinition = "jsonb")
    String audience;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false)
    Status status = Status.DRAFT;

    @Column(name = "rate_per_minute")
    Integer ratePerMinute;

    @Column(name = "scheduled_at")
    Instant scheduledAt;

    @Column(name = "started_at")
    Instant startedAt;

    @Column(name = "finished_at")
    Instant finishedAt;

    @Column(name = "recipients_total")
    Integer recipientsTotal;

    protected EmailCampaign() {
    }

    EmailCampaign(String name, String category) {
        this.name = name;
        this.category = category;
    }

    void requireDraft() {
        if (status != Status.DRAFT) {
            throw new DomainException.Conflict("campaign_not_draft", "Only draft campaigns can be changed");
        }
    }
}
