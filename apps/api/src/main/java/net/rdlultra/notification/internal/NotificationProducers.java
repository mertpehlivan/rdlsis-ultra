package net.rdlultra.notification.internal;

import net.rdlultra.access.AccessService;
import net.rdlultra.access.Permission;
import net.rdlultra.activities.ActivityEvents;
import net.rdlultra.analytics.AnalyticsEvents;
import net.rdlultra.people.PeopleEvents;
import net.rdlultra.ingestion.IngestionEvents;
import net.rdlultra.ops.OpsEvents;
import net.rdlultra.scholarly.ScholarlyEvents;
import net.rdlultra.support.SupportEvents;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.modulith.events.ApplicationModuleListener;
import org.springframework.stereotype.Component;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * Domain events → notifications (asynchronous, after commit, at-least-once). State-based like every other
 * consumer: the handler re-reads the current state, and dedupe keys make re-delivery harmless.
 */
@Component
class NotificationProducers {

    private final NotificationService notifications;
    private final JdbcTemplate jdbc;
    private final AccessService access;

    NotificationProducers(NotificationService notifications, JdbcTemplate jdbc, AccessService access) {
        this.notifications = notifications;
        this.jdbc = jdbc;
        this.access = access;
    }

    // ------------------------------------------------------------ MAW inbox and harvests

    @ApplicationModuleListener
    void on(IngestionEvents.InboxChanged e) {
        inbox(e.personId());
    }

    @ApplicationModuleListener
    void on(IngestionEvents.ResearcherWorksSynced e) {
        inbox(e.personId());
    }

    private void inbox(UUID personId) {
        Integer pending = jdbc.queryForObject("select count(*) from ingestion_candidate where person_id = ? and status = 'PENDING'",
                Integer.class, personId);
        if (pending != null && pending > 0) {
            notifications.notifyPerson(personId, NotificationType.INBOX_PENDING, Map.of("count", pending), "/panel/cv/inbox",
                    "inbox", NotificationService.Mode.LATEST);
        } else {
            jdbc.queryForList("select id from user_account where person_id = ? and deleted_at is null", UUID.class, personId)
                    .forEach(uid -> notifications.resolve(uid, NotificationType.INBOX_PENDING, "inbox"));
        }
    }

    @ApplicationModuleListener
    void on(IngestionEvents.HarvestCompleted e) {
        if (!e.success()) {
            notifications.notifyPerson(e.personId(), NotificationType.HARVEST_FAILED, Map.of("requestId", e.requestId().toString()),
                    "/panel/cv", "harvest:" + e.requestId(), NotificationService.Mode.ONCE);
        } else if (e.autoApplied() + e.pending() > 0) {
            notifications.notifyPerson(e.personId(), NotificationType.HARVEST_FINISHED,
                    Map.of("count", e.autoApplied(), "pending", e.pending(), "requestId", e.requestId().toString()),
                    e.pending() > 0 ? "/panel/cv/inbox" : "/panel/cv", "harvest:" + e.requestId(), NotificationService.Mode.ONCE);
        }
    }

    // ------------------------------------------------------------ join requests (H1)

    @ApplicationModuleListener
    void on(ScholarlyEvents.JoinRequested e) {
        joinRequest(e.requestId(), e.requesterPersonId(), """
                select distinct c.person_id,
                  left(coalesce(p.title ->> (p.title ->> 'lang'), p.title ->> 'tr', p.title ->> 'en', p.title ->> 'az'), 300) as title
                from publication_contributor c join publication p on p.id = c.publication_id and p.deleted_at is null
                where c.publication_id = ? and c.confirmed and c.person_id is not null""", e.publicationId());
    }

    @ApplicationModuleListener
    void on(ActivityEvents.JoinRequested e) {
        joinRequest(e.requestId(), e.requesterPersonId(), """
                select distinct c.person_id,
                  left(coalesce(r.title ->> (r.title ->> 'lang'), r.title ->> 'tr', r.title ->> 'en', r.title ->> 'az'), 300) as title
                from record_participant c join cv_record r on r.id = c.record_id and r.deleted_at is null
                where c.record_id = ? and c.confirmed and c.person_id is not null""", e.recordId());
    }

    private void joinRequest(UUID requestId, UUID requester, String sql, UUID recordId) {
        for (Map<String, Object> row : jdbc.queryForList(sql, recordId)) {
            UUID person = (UUID) row.get("person_id");
            if (person.equals(requester)) {
                continue;
            }
            Map<String, Object> payload = new LinkedHashMap<>();
            payload.put("title", row.get("title") == null ? "" : row.get("title"));
            payload.put("requestId", requestId.toString());
            notifications.notifyPerson(person, NotificationType.JOIN_REQUEST, payload, "/panel/cv/join-requests",
                    "join:" + requestId, NotificationService.Mode.ONCE);
        }
    }

    // ------------------------------------------------------------ co-author / participant confirmations

    @ApplicationModuleListener
    void on(ScholarlyEvents.PublicationChanged e) {
        List<Map<String, Object>> rows = jdbc.queryForList("""
                select distinct c.person_id, p.public_id,
                  left(coalesce(p.title ->> (p.title ->> 'lang'), p.title ->> 'tr', p.title ->> 'en', p.title ->> 'az'), 300) as title
                from publication_contributor c join publication p on p.id = c.publication_id and p.deleted_at is null
                where c.publication_id = ? and c.person_id is not null and not c.confirmed""", e.publicationId());
        for (Map<String, Object> r : rows) {
            notifications.notifyPerson((UUID) r.get("person_id"), NotificationType.COAUTHOR_CONFIRMATION,
                    payload(e.publicationId(), r), "/panel/cv?confirm=" + r.get("public_id"),
                    "publication:" + e.publicationId(), NotificationService.Mode.ONCE);
        }
    }

    @ApplicationModuleListener
    void on(ActivityEvents.RecordChanged e) {
        List<Map<String, Object>> rows = jdbc.queryForList("""
                select distinct rp.person_id, r.public_id,
                  left(coalesce(r.title ->> (r.title ->> 'lang'), r.title ->> 'tr', r.title ->> 'en', r.title ->> 'az'), 300) as title
                from record_participant rp join cv_record r on r.id = rp.record_id and r.deleted_at is null
                where rp.record_id = ? and rp.person_id is not null and not rp.confirmed""", e.recordId());
        for (Map<String, Object> r : rows) {
            notifications.notifyPerson((UUID) r.get("person_id"), NotificationType.PARTICIPANT_CONFIRMATION,
                    payload(e.recordId(), r), "/panel/cv?confirm=" + r.get("public_id"),
                    "record:" + e.recordId(), NotificationService.Mode.ONCE);
        }
    }

    private static Map<String, Object> payload(UUID id, Map<String, Object> r) {
        Map<String, Object> p = new LinkedHashMap<>();
        p.put("id", id.toString());
        p.put("publicId", r.get("public_id"));
        p.put("title", r.get("title") == null ? "" : r.get("title"));
        return p;
    }

    // ------------------------------------------------------------ support

    @ApplicationModuleListener
    void on(SupportEvents.TicketReplied e) {
        notifications.notifyUser(e.requesterUserId(), NotificationType.SUPPORT_REPLY,
                Map.of("reference", e.reference(), "ticketId", e.ticketId().toString()), "/panel/support/" + e.ticketId(),
                "ticket:" + e.ticketId(), NotificationService.Mode.LATEST);
    }

    @ApplicationModuleListener
    void on(SupportEvents.TicketAssigned e) {
        notifications.notifyUser(e.assigneeUserId(), NotificationType.SUPPORT_ASSIGNED,
                Map.of("reference", e.reference(), "ticketId", e.ticketId().toString()), "/panel/admin/support/" + e.ticketId(),
                "ticket:" + e.ticketId(), NotificationService.Mode.LATEST);
    }

    /** New tickets reach every support agent (support.manage) through their own notification preferences. */
    @ApplicationModuleListener
    void on(SupportEvents.TicketCreated e) {
        for (UUID staff : access.usersWith(Permission.SUPPORT_MANAGE)) {
            if (staff.equals(e.requesterUserId())) {
                continue;
            }
            notifications.notifyUser(staff, NotificationType.SUPPORT_NEW_TICKET,
                    Map.of("reference", e.reference(), "ticketId", e.ticketId().toString()), "/panel/admin/support/" + e.ticketId(),
                    "ticket-new:" + e.ticketId(), NotificationService.Mode.ONCE);
        }
    }

    /** A finished background report (analytics report centre). */
    @ApplicationModuleListener
    void on(AnalyticsEvents.ReportReady e) {
        notifications.notifyUser(e.userId(), NotificationType.REPORT_READY,
                Map.of("title", e.reportTitle(), "count", e.validDays(), "jobId", e.jobId().toString(), "report", e.reportCode()),
                "/panel/reports?job=" + e.jobId(), "report:" + e.jobId(), NotificationService.Mode.ONCE);
    }

    /** KVKK erasure: notifications (payloads carry titles and references) of the person's accounts are removed. */
    @ApplicationModuleListener
    void on(PeopleEvents.PersonErased e) {
        jdbc.update("delete from notification where user_id in (select id from user_account where person_id = ?)", e.personId());
    }

    @ApplicationModuleListener
    void on(SupportEvents.RequesterReplied e) {
        notifications.notifyUser(e.assigneeUserId(), NotificationType.SUPPORT_REQUESTER_REPLIED,
                Map.of("reference", e.reference(), "ticketId", e.ticketId().toString()), "/panel/admin/support/" + e.ticketId(),
                "ticket:" + e.ticketId(), NotificationService.Mode.LATEST);
    }

    // ------------------------------------------------------------ system operations (kurulum-yonetimi.md §5.7, K30)

    /** A four-eyes request reaches every other operator (platform.ops.manage); the requester cannot approve it. */
    @ApplicationModuleListener
    void on(OpsEvents.ApprovalRequested e) {
        for (UUID operator : access.usersWith(Permission.PLATFORM_OPS_MANAGE)) {
            if (operator.equals(e.requestedBy())) {
                continue;
            }
            notifications.notifyUser(operator, NotificationType.OPS_APPROVAL_REQUESTED,
                    Map.of("title", e.operation(), "operation", e.operation(), "requestId", e.requestId().toString()),
                    "/panel/admin/system/approvals", "ops-approval:" + e.requestId(), NotificationService.Mode.ONCE);
        }
    }

    /** The daily check found an installable release (O5): every operator, once per version. */
    @ApplicationModuleListener
    void on(OpsEvents.UpdateAvailable e) {
        for (UUID operator : access.usersWith(Permission.PLATFORM_OPS_MANAGE)) {
            notifications.notifyUser(operator, NotificationType.OPS_UPDATE_AVAILABLE,
                    Map.of("title", e.version(), "version", e.version(), "patch", e.patch()),
                    "/panel/admin/system/updates", "ops-update:" + e.version(), NotificationService.Mode.ONCE);
        }
    }

    /** A served certificate crossed an expiry threshold (30/14/7/1 days): every operator, once per certificate and threshold. */
    @ApplicationModuleListener
    void on(OpsEvents.CertExpiring e) {
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("title", e.domain());
        payload.put("domain", e.domain());
        payload.put("count", e.daysLeft());
        payload.put("daysLeft", e.daysLeft());
        payload.put("threshold", e.threshold());
        payload.put("notAfter", e.notAfter().toString());
        payload.put("sha256", e.sha256());
        for (UUID operator : access.usersWith(Permission.PLATFORM_OPS_MANAGE)) {
            notifications.notifyUser(operator, NotificationType.OPS_CERT_EXPIRING, payload, "/panel/admin/system/certificates",
                    "ops-cert:" + e.sha256() + ":" + e.threshold(), NotificationService.Mode.ONCE);
        }
    }

    /** The ACME renewal looks stuck: every operator, once per certificate (a renewed certificate has a new key). */
    @ApplicationModuleListener
    void on(OpsEvents.CertRenewalStuck e) {
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("title", e.domain());
        payload.put("domain", e.domain());
        payload.put("daysLeft", e.daysLeft());
        payload.put("notAfter", e.notAfter() == null ? null : e.notAfter().toString());
        payload.put("detail", e.detail());
        for (UUID operator : access.usersWith(Permission.PLATFORM_OPS_MANAGE)) {
            notifications.notifyUser(operator, NotificationType.OPS_CERT_RENEWAL_STUCK, payload, "/panel/admin/system/certificates",
                    "ops-cert-stuck:" + e.domain() + ":" + e.key(), NotificationService.Mode.ONCE);
        }
    }

    /** New hardening failures (O7 daily audit): every operator, once per audit run. */
    @ApplicationModuleListener
    void on(OpsEvents.HardeningFailed e) {
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("title", String.join(", ", e.checkIds()));
        payload.put("count", e.checkIds().size());
        payload.put("checks", e.checkIds());
        for (UUID operator : access.usersWith(Permission.PLATFORM_OPS_MANAGE)) {
            notifications.notifyUser(operator, NotificationType.OPS_HARDENING_FAILED, payload, "/panel/admin/system/hardening",
                    "ops-hardening:" + e.runId(), NotificationService.Mode.ONCE);
        }
    }

    /** Break-glass action on the host (O7): every other operator, once per action; the target is not told here. */
    @ApplicationModuleListener
    void on(OpsEvents.BreakGlass e) {
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("title", e.kind());
        payload.put("kind", e.kind());
        payload.put("occurredAt", e.occurredAt().toString());
        for (UUID operator : access.usersWith(Permission.PLATFORM_OPS_MANAGE)) {
            if (operator.equals(e.targetUserId())) {
                continue;
            }
            notifications.notifyUser(operator, NotificationType.OPS_BREAK_GLASS, payload, "/panel/admin/system/hardening",
                    "ops-break-glass:" + e.id(), NotificationService.Mode.ONCE);
        }
    }

    /**
     * Job finished / failed: the requester and, for four-eyes jobs, the approver; for updates and rollbacks every
     * operator (a failed update carries its diagnostic bundle on the job page).
     */
    @ApplicationModuleListener
    void on(OpsEvents.JobFinished e) {
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("title", e.operation());
        payload.put("operation", e.operation());
        payload.put("jobId", e.jobId().toString());
        payload.put("state", e.state());
        if (e.errorCode() != null) {
            payload.put("errorCode", e.errorCode());
        }
        NotificationType type = e.success() ? NotificationType.OPS_JOB_DONE : NotificationType.OPS_JOB_FAILED;
        java.util.Set<UUID> to = new java.util.LinkedHashSet<>();
        // updates and rollbacks (O5) change the whole installation: every operator learns the outcome
        boolean update = e.operation() != null && e.operation().startsWith("update.");
        if (e.requestedBy() == null && !update) {
            // system job (scheduled drill / offsite copy, O4): only failures, to every operator
            if (e.success()) {
                return;
            }
            to.addAll(access.usersWith(Permission.PLATFORM_OPS_MANAGE));
        } else {
            if (e.requestedBy() != null) {
                to.add(e.requestedBy());
            }
            if (update) {
                to.addAll(access.usersWith(Permission.PLATFORM_OPS_MANAGE));
            }
        }
        if (e.approvedBy() != null) {
            to.add(e.approvedBy());
        }
        for (UUID u : to) {
            notifications.notifyUser(u, type, payload, "/panel/admin/system/jobs/" + e.jobId(), "ops-job:" + e.jobId(),
                    NotificationService.Mode.ONCE);
        }
    }
}
