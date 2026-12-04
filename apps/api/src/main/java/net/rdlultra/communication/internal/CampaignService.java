package net.rdlultra.communication.internal;

import net.javacrumbs.shedlock.spring.annotation.SchedulerLock;
import net.rdlultra.audit.AuditEntry;
import net.rdlultra.audit.AuditLog;
import net.rdlultra.communication.Mailer;
import net.rdlultra.platform.InstitutionInfo;
import net.rdlultra.shared.domain.DomainException;
import net.rdlultra.shared.domain.Locales;
import net.rdlultra.shared.domain.LocalizedText;
import net.rdlultra.shared.json.Json;
import net.rdlultra.shared.json.Rows;
import net.rdlultra.shared.security.UltraPrincipal;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.util.HtmlUtils;

import java.sql.Timestamp;
import java.time.Clock;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * Bulk e-mail (PLAN §8.2 İletişim): draft → test to self → schedule → throttled hand-off to the outbox at
 * most {@code rate} recipients per minute → SENT. The audience is snapshotted when sending starts.
 * Unsubscribed addresses are skipped; every step is audited with the audience definition.
 */
@Service
class CampaignService {

    private static final Logger log = LoggerFactory.getLogger(CampaignService.class);

    private final EmailCampaignRepository campaigns;
    private final AudienceService audiences;
    private final EmailPreferences preferences;
    private final MailService mail;
    private final InstitutionInfo institution;
    private final AuditLog audit;
    private final JdbcTemplate jdbc;
    private final TransactionTemplate tx;
    private final Clock clock;
    private final int globalRate;

    CampaignService(EmailCampaignRepository campaigns, AudienceService audiences, EmailPreferences preferences,
                    MailService mail, InstitutionInfo institution, AuditLog audit, JdbcTemplate jdbc, TransactionTemplate tx,
                    Clock clock, @Value("${app.communication.bulk-rate-per-minute:60}") int globalRate) {
        this.campaigns = campaigns;
        this.audiences = audiences;
        this.preferences = preferences;
        this.mail = mail;
        this.institution = institution;
        this.audit = audit;
        this.jdbc = jdbc;
        this.tx = tx;
        this.clock = clock;
        this.globalRate = Math.max(1, globalRate);
    }

    record Content(String name, LocalizedText subject, LocalizedText bodyText, LocalizedText bodyHtml,
                   AudienceService.Audience audience, Integer ratePerMinute) {
    }

    String defaultLocale() {
        return institution.current().map(InstitutionInfo.Institution::defaultLocale).orElse(Locales.TR);
    }

    // ------------------------------------------------------------ drafts

    Map<String, Object> preview(AudienceService.Audience a) {
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("count", audiences.count(a, defaultLocale()));
        out.put("sample", audiences.sample(a, defaultLocale(), 10));
        return out;
    }

    EmailCampaign create(Content c) {
        return tx.execute(s -> {
            validate(c);
            EmailCampaign e = new EmailCampaign(c.name().strip(), Mailer.CATEGORY_ANNOUNCEMENTS);
            apply(e, c);
            campaigns.save(e);
            audit.record(AuditEntry.of("campaign.create", "EmailCampaign", e.getId())
                    .withChanges(Map.of("name", e.name, "audience", Json.read(e.audience, Map.class))));
            return e;
        });
    }

    EmailCampaign update(UUID id, long version, Content c) {
        return tx.execute(s -> {
            EmailCampaign e = load(id);
            if (e.getVersion() != version) {
                throw new DomainException.Conflict("stale_version", "The campaign was changed by someone else");
            }
            e.requireDraft();
            validate(c);
            apply(e, c);
            audit.record(AuditEntry.of("campaign.update", "EmailCampaign", id)
                    .withChanges(Map.of("name", e.name, "audience", Json.read(e.audience, Map.class))));
            return e;
        });
    }

    private void validate(Content c) {
        if (c.subject() == null || c.subject().isEmpty() || c.bodyText() == null || c.bodyText().isEmpty()) {
            throw new DomainException.Invalid("campaign_content_required", "subject and bodyText are required");
        }
        if (c.audience() == null) {
            throw new DomainException.Invalid("campaign_audience_required", "audience");
        }
    }

    private void apply(EmailCampaign e, Content c) {
        e.name = c.name().strip();
        e.subject = c.subject();
        e.bodyText = c.bodyText();
        e.bodyHtml = c.bodyHtml() == null || c.bodyHtml().isEmpty() ? null : sanitize(c.bodyHtml());
        e.audience = Json.write(c.audience());
        e.ratePerMinute = c.ratePerMinute();
    }

    /**
     * Security review (campaign HTML): administrator-authored HTML goes to thousands of mailboxes under the
     * institution's name — it is reduced to an allow-list (text formatting, lists, tables, links and images over
     * http(s)/mailto only; no script, style, event handlers, forms or iframes). {@code {{var}}} placeholders survive.
     */
    static String sanitizeHtml(String html) {
        if (html == null) {
            return null;
        }
        org.jsoup.safety.Safelist list = org.jsoup.safety.Safelist.relaxed()
                .removeProtocols("img", "src", "http")
                .addProtocols("a", "href", "https", "http", "mailto")
                .addEnforcedAttribute("a", "rel", "noopener noreferrer");
        org.jsoup.nodes.Document.OutputSettings out = new org.jsoup.nodes.Document.OutputSettings().prettyPrint(false);
        return org.jsoup.Jsoup.clean(html, "", list, out);
    }

    private static net.rdlultra.shared.domain.LocalizedText sanitize(net.rdlultra.shared.domain.LocalizedText t) {
        return net.rdlultra.shared.domain.LocalizedText.of(sanitizeHtml(t.tr()), sanitizeHtml(t.en()), sanitizeHtml(t.az()));
    }

    EmailCampaign load(UUID id) {
        return campaigns.findById(id).filter(c -> !c.isDeleted())
                .orElseThrow(() -> new DomainException.NotFound("EmailCampaign", id));
    }

    Page<EmailCampaign> list(Pageable p) {
        return campaigns.findActive(p);
    }

    AudienceService.Audience audienceOf(EmailCampaign e) {
        return Json.read(e.audience, AudienceService.Audience.class);
    }

    /** Test send: only ever to the signed-in manager's own address. */
    void testToSelf(UUID id, UltraPrincipal me) {
        tx.executeWithoutResult(s -> {
            EmailCampaign e = load(id);
            String loc = Locales.normalize(me.locale());
            String[] parts = me.displayName().split(" ", 2);
            mail.queueTest(me.email(), loc, text(e.subject, loc), html(e, loc), text(e.bodyText, loc),
                    vars(me.displayName(), parts[0], parts.length > 1 ? parts[1] : ""));
            audit.record(AuditEntry.of("campaign.test", "EmailCampaign", id));
        });
    }

    void schedule(UUID id, Instant at) {
        tx.executeWithoutResult(s -> {
            EmailCampaign e = load(id);
            e.requireDraft();
            Instant when = at == null ? Instant.now(clock) : at;
            e.status = EmailCampaign.Status.SCHEDULED;
            e.scheduledAt = when;
            long count = audiences.count(audienceOf(e), defaultLocale());
            audit.record(AuditEntry.of("campaign.schedule", "EmailCampaign", id)
                    .withChanges(Map.of("at", when.toString(), "audience", Json.read(e.audience, Map.class),
                            "estimatedRecipients", count)));
        });
    }

    void cancel(UUID id) {
        tx.executeWithoutResult(s -> {
            EmailCampaign e = load(id);
            if (e.status == EmailCampaign.Status.SENT || e.status == EmailCampaign.Status.CANCELLED) {
                throw new DomainException.Conflict("campaign_finished", e.status.name());
            }
            e.status = EmailCampaign.Status.CANCELLED;
            e.finishedAt = Instant.now(clock);
            int n = jdbc.update("update email_campaign_recipient set status = 'CANCELLED' where campaign_id = ? and status = 'PENDING'", id);
            audit.record(AuditEntry.of("campaign.cancel", "EmailCampaign", id).withChanges(Map.of("cancelledRecipients", n)));
        });
    }

    // ------------------------------------------------------------ throttled dispatch

    /** Every tick: start due campaigns, then hand at most {@code rate} recipients per minute to the outbox. */
    @Scheduled(fixedDelayString = "${app.communication.dispatch-interval:PT20S}",
            initialDelayString = "${app.communication.dispatch-interval:PT20S}")
    @SchedulerLock(name = "campaign-dispatch", lockAtMostFor = "PT5M")
    public void scheduledDispatch() {
        dispatchTick();
    }

    void dispatchTick() {
        for (UUID id : campaigns.findDue(Instant.now(clock))) {
            try {
                tx.executeWithoutResult(s -> dispatch(id));
            } catch (RuntimeException e) {
                log.warn("Campaign {} dispatch failed: {}", id, e.getMessage());
            }
        }
    }

    int effectiveRate(EmailCampaign e) {
        return e.ratePerMinute == null ? globalRate : Math.min(e.ratePerMinute, globalRate);
    }

    private void dispatch(UUID id) {
        EmailCampaign e = load(id);
        Instant now = Instant.now(clock);
        if (e.status == EmailCampaign.Status.SCHEDULED) {
            int n = audiences.materialize(id, audienceOf(e), defaultLocale(), now);
            e.status = EmailCampaign.Status.SENDING;
            e.startedAt = now;
            e.recipientsTotal = n;
            audit.record(AuditEntry.of("campaign.start", "EmailCampaign", id)
                    .withChanges(Map.of("recipients", n, "audience", Json.read(e.audience, Map.class))));
        }
        if (e.status != EmailCampaign.Status.SENDING) {
            return;
        }
        Integer recent = jdbc.queryForObject("""
                select count(*) from email_campaign_recipient where campaign_id = ? and queued_at > ?""",
                Integer.class, id, Timestamp.from(now.minusSeconds(60)));
        int quota = effectiveRate(e) - (recent == null ? 0 : recent);
        if (quota > 0) {
            List<Map<String, Object>> batch = jdbc.queryForList("""
                    select id, email, locale, given_name, family_name from email_campaign_recipient
                    where campaign_id = ? and status = 'PENDING' order by family_name, given_name, id limit ? for update skip locked""",
                    id, quota);
            for (Map<String, Object> r : batch) {
                String email = (String) r.get("email");
                if (preferences.isUnsubscribed(email, e.category)) {
                    jdbc.update("update email_campaign_recipient set status = 'SKIPPED' where id = ?", r.get("id"));
                    continue;
                }
                String loc = Locales.normalize((String) r.get("locale"));
                String given = r.get("given_name") == null ? "" : (String) r.get("given_name");
                String family = r.get("family_name") == null ? "" : (String) r.get("family_name");
                UUID messageId = mail.queue(email, loc, e.category, id, text(e.subject, loc), html(e, loc), text(e.bodyText, loc),
                        vars((given + " " + family).strip(), given, family), "campaign");
                jdbc.update("update email_campaign_recipient set status = 'QUEUED', message_id = ?, queued_at = ? where id = ?",
                        messageId, Timestamp.from(now), r.get("id"));
            }
        }
        Integer pending = jdbc.queryForObject("select count(*) from email_campaign_recipient where campaign_id = ? and status = 'PENDING'",
                Integer.class, id);
        if (pending != null && pending == 0) {
            e.status = EmailCampaign.Status.SENT;
            e.finishedAt = now;
            audit.record(AuditEntry.of("campaign.finish", "EmailCampaign", id).withChanges(metricsOf(id)));
        }
    }

    // ------------------------------------------------------------ metrics

    /** pending (not yet handed over), queued (in the outbox), sent, failed, skipped (unsubscribed), cancelled. */
    Map<String, Object> metricsOf(UUID id) {
        Map<String, Object> m = new LinkedHashMap<>();
        for (String k : List.of("total", "pending", "queued", "sent", "failed", "skipped", "cancelled")) {
            m.put(k, 0L);
        }
        jdbc.query("""
                select case when r.status = 'QUEUED' then
                         case em.status when 'SENT' then 'sent' when 'FAILED' then 'failed' else 'queued' end
                       else lower(r.status) end as s,
                  count(*) as n
                from email_campaign_recipient r left join email_message em on em.id = r.message_id
                where r.campaign_id = ? group by 1""", rs -> {
            m.merge(rs.getString(1), rs.getLong(2), (a, b) -> (Long) a + (Long) b);
            m.merge("total", rs.getLong(2), (a, b) -> (Long) a + (Long) b);
        }, id);
        return m;
    }

    List<Map<String, Object>> recipients(UUID id, String status, int page, int size) {
        return Rows.camel(jdbc.queryForList("""
                select r.id, r.email, r.locale, r.given_name, r.family_name, r.status, em.status as delivery, em.attempts,
                  em.sent_at, r.queued_at
                from email_campaign_recipient r left join email_message em on em.id = r.message_id
                where r.campaign_id = ? and (cast(? as varchar) is null or r.status = ?)
                order by r.family_name, r.given_name limit ? offset ?""", id, status, status, size, (long) page * size));
    }

    // ------------------------------------------------------------ rendering

    private static Map<String, String> vars(String name, String given, String family) {
        Map<String, String> v = new java.util.HashMap<>();
        v.put("name", name);
        v.put("givenName", given);
        v.put("familyName", family);
        return v;
    }

    private String text(LocalizedText t, String loc) {
        return t.resolve(loc, institution.current().map(InstitutionInfo.Institution::fallbackChain).orElse(Locales.DEFAULT_FALLBACK));
    }

    /** Admin-authored HTML when given, else the text body as paragraphs (escaped; variables rendered later). */
    private String html(EmailCampaign e, String loc) {
        if (e.bodyHtml != null && !e.bodyHtml.isEmpty()) {
            return text(e.bodyHtml, loc);
        }
        String escaped = HtmlUtils.htmlEscape(text(e.bodyText, loc));
        return "<p>" + escaped.replace("\r\n", "\n").replace("\n\n", "</p><p>").replace("\n", "<br>") + "</p>";
    }
}
