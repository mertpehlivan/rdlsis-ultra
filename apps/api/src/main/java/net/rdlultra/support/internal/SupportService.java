package net.rdlultra.support.internal;

import net.javacrumbs.shedlock.spring.annotation.SchedulerLock;
import net.rdlultra.access.AccessService;
import net.rdlultra.access.Permission;
import net.rdlultra.audit.AuditEntry;
import net.rdlultra.audit.AuditLog;
import net.rdlultra.communication.Mailer;
import net.rdlultra.reference.ReferenceData;
import net.rdlultra.shared.crypto.Hashing;
import net.rdlultra.shared.crypto.MasterKey;
import net.rdlultra.shared.domain.DomainException;
import net.rdlultra.shared.domain.Ids;
import net.rdlultra.shared.domain.Locales;
import net.rdlultra.shared.json.Rows;
import net.rdlultra.shared.security.UltraPrincipal;
import net.rdlultra.support.SupportEvents;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.sql.Timestamp;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * Support tickets (PLAN §5 support): signed-in requesters, verified contact-form submitters and staff
 * (support.manage). Internal notes never leave staff views; every write is audited without the message
 * text (personal data stays in the ticket, which can be deleted).
 */
@Service
@Transactional(readOnly = true)
class SupportService {

    static final String TRACKING_PURPOSE = "support-tracking-token";
    private static final DateTimeFormatter EXPIRES = DateTimeFormatter.ofPattern("dd.MM.yyyy HH:mm 'UTC'").withZone(ZoneOffset.UTC);

    private final SupportTicketRepository tickets;
    private final SupportMessageRepository messages;
    private final ReferenceData reference;
    private final AccessService access;
    private final Mailer mailer;
    private final MasterKey masterKey;
    private final AuditLog audit;
    private final ApplicationEventPublisher events;
    private final JdbcTemplate jdbc;
    private final Clock clock;
    /** Public base URL: database setting (AppSettings), read at use — environment value only as a first-boot seed. */
    private final net.rdlultra.platform.AppSettings appSettings;
    private final Map<SupportTicket.Priority, Duration> sla;

    SupportService(SupportTicketRepository tickets, SupportMessageRepository messages, ReferenceData reference,
                   AccessService access, Mailer mailer, MasterKey masterKey, AuditLog audit,
                   ApplicationEventPublisher events, JdbcTemplate jdbc, Clock clock,
                   net.rdlultra.platform.AppSettings appSettings,
                   @Value("${app.support.sla.urgent:PT4H}") Duration slaUrgent,
                   @Value("${app.support.sla.high:PT24H}") Duration slaHigh,
                   @Value("${app.support.sla.normal:PT72H}") Duration slaNormal,
                   @Value("${app.support.sla.low:PT168H}") Duration slaLow) {
        this.tickets = tickets;
        this.messages = messages;
        this.reference = reference;
        this.access = access;
        this.mailer = mailer;
        this.masterKey = masterKey;
        this.audit = audit;
        this.events = events;
        this.jdbc = jdbc;
        this.clock = clock;
        this.appSettings = appSettings;
        this.sla = Map.of(SupportTicket.Priority.URGENT, slaUrgent, SupportTicket.Priority.HIGH, slaHigh,
                SupportTicket.Priority.NORMAL, slaNormal, SupportTicket.Priority.LOW, slaLow);
    }

    Instant slaDue(Instant from, SupportTicket.Priority p) {
        return from.plus(sla.get(p));
    }

    // ------------------------------------------------------------ views

    record MessageView(UUID id, Instant createdAt, String authorKind, UUID authorUserId, boolean internal, String body) {
    }

    record TicketView(UUID id, String reference, String channel, String status, String priority, String categoryCode,
                      String subject, String body, String requesterName, String requesterEmail, UUID requesterUserId,
                      UUID assigneeUserId, String assigneeName, Instant createdAt, Instant updatedAt, Instant slaDueAt,
                      boolean overdue, Instant firstResponseAt, Instant resolvedAt, Instant closedAt, List<MessageView> messages) {
    }

    TicketView view(SupportTicket t, boolean staff) {
        List<MessageView> ms = messages.findByTicket(t.getId()).stream()
                .filter(m -> staff || !m.internal)
                .map(m -> new MessageView(m.id, m.createdAt, m.authorKind.name(), staff ? m.authorUserId : null, m.internal, m.body))
                .toList();
        return new TicketView(t.getId(), t.reference, t.channel.name(), t.status.name(), t.priority.name(), t.categoryCode,
                t.subject, t.body, t.requesterName, staff ? t.requesterEmail : null, staff ? t.requesterUserId : null,
                staff ? t.assigneeUserId : null, staff ? displayName(t.assigneeUserId) : null, t.getCreatedAt(), t.getUpdatedAt(),
                t.slaDueAt,
                staff && t.overdue(Instant.now(clock)), t.firstResponseAt, t.resolvedAt, t.closedAt, ms);
    }

    private String displayName(UUID userId) {
        if (userId == null) {
            return null;
        }
        return jdbc.queryForList("select display_name from user_account where id = ?", String.class, userId).stream().findFirst()
                .orElse(null);
    }

    /** Colleagues who can work on tickets (support.manage today), for assignment pickers. */
    List<Map<String, Object>> staff() {
        java.util.Set<UUID> ids = access.usersWith(Permission.SUPPORT_MANAGE);
        if (ids.isEmpty()) {
            return List.of();
        }
        return Rows.camel(jdbc.queryForList("select id, display_name from user_account where id = any(?::uuid[]) and status = 'ACTIVE' "
                + "order by display_name", "{" + String.join(",", ids.stream().map(UUID::toString).toList()) + "}"));
    }

    /** Active categories of the contact form, labelled in the requested locale. */
    List<Map<String, Object>> categories(String locale) {
        String loc = Locales.normalize(locale);
        return reference.items("support_category").stream().filter(i -> i.active())
                .sorted(java.util.Comparator.comparingInt(i -> i.sortOrder()))
                .map(i -> Map.<String, Object>of("code", i.code(), "label", i.labels().resolve(loc))).toList();
    }

    SupportTicket load(UUID id) {
        return tickets.findById(id).filter(t -> !t.isDeleted())
                .orElseThrow(() -> new DomainException.NotFound("SupportTicket", id));
    }

    /** Staff see verified tickets only (unverified contact-form submissions do not exist for them). */
    SupportTicket loadForStaff(UUID id) {
        SupportTicket t = load(id);
        if (t.verifiedAt == null) {
            throw new DomainException.NotFound("SupportTicket", id);
        }
        return t;
    }

    SupportTicket loadForRequester(UUID id, UUID userId) {
        SupportTicket t = load(id);
        if (!userId.equals(t.requesterUserId)) {
            throw new DomainException.NotFound("SupportTicket", id);
        }
        return t;
    }

    // ------------------------------------------------------------ requester (signed in)

    @Transactional
    SupportTicket createPortal(UltraPrincipal me, String category, String subject, String body) {
        reference.requireActive("support_category", category);
        Instant now = Instant.now(clock);
        SupportTicket t = new SupportTicket(SupportTicket.Channel.PORTAL, me.email(), me.displayName(),
                Locales.normalize(me.locale()), category, subject, body);
        t.requesterUserId = me.userId();
        t.requesterPersonId = me.personId();
        t.verifiedAt = now;
        t.slaDueAt = slaDue(now, t.priority);
        tickets.save(t);
        audit.record(subject(AuditEntry.of("support.ticket.create", "SupportTicket", t.getId()), t)
                .withChanges(Map.of("channel", t.channel.name(), "category", category)));
        mailer.send("support.ticket_received", t.locale, t.requesterEmail, Map.of("name", nameOf(t),
                "reference", t.reference, "link", portalLink(t)));
        events.publishEvent(new SupportEvents.TicketCreated(t.getId(), t.reference, t.requesterUserId));
        return t;
    }

    Page<SupportTicket> mine(UUID userId, Pageable pageable) {
        return tickets.findByRequester(userId, pageable);
    }

    @Transactional
    void requesterReply(SupportTicket t, UUID authorUserId, String body) {
        if (t.status == SupportTicket.Status.CLOSED) {
            throw new DomainException.Conflict("ticket_closed", t.reference);
        }
        Instant now = Instant.now(clock);
        messages.save(new SupportMessage(t.getId(), now, authorUserId, SupportMessage.AuthorKind.REQUESTER, false, body));
        if (t.status == SupportTicket.Status.WAITING_USER || t.status == SupportTicket.Status.RESOLVED) {
            t.moveTo(SupportTicket.Status.OPEN, now);
        }
        touch(t);
        audit.record(subject(AuditEntry.of("support.ticket.requester_reply", "SupportTicket", t.getId()), t));
        if (t.assigneeUserId != null) {
            events.publishEvent(new SupportEvents.RequesterReplied(t.getId(), t.reference, t.assigneeUserId));
        }
    }

    @Transactional
    void requesterClose(SupportTicket t) {
        t.moveTo(SupportTicket.Status.CLOSED, Instant.now(clock));
        touch(t);
        audit.record(subject(AuditEntry.of("support.ticket.close", "SupportTicket", t.getId()), t)
                .withChanges(Map.of("by", "requester")));
    }

    // ------------------------------------------------------------ anonymous contact form

    /** Stores an unverified ticket and mails ONLY the fixed verification template to the submitter. */
    @Transactional
    SupportTicket createFromContactForm(String email, String name, String locale, String category, String subject,
                                        String body, Duration verificationValidity) {
        String cat = category == null || category.isBlank() ? "core:other" : category;
        reference.requireActive("support_category", cat);
        Instant now = Instant.now(clock);
        SupportTicket t = new SupportTicket(SupportTicket.Channel.CONTACT_FORM, email, name, Locales.normalize(locale), cat,
                subject, body);
        String token = Ids.newSecretToken();
        t.verificationHash = Hashing.sha256Hex(token);
        t.verificationExpiresAt = now.plus(verificationValidity);
        t.slaDueAt = slaDue(now, t.priority);
        tickets.save(t);
        audit.record(AuditEntry.of("support.contact.submit", "SupportTicket", t.getId())
                .withChanges(Map.of("channel", t.channel.name(), "category", cat)));
        mailer.send("support.contact_verify", t.locale, t.requesterEmail, Map.of(
                "link", appSettings.publicBaseUrl() + "/" + t.locale + "/contact/verify/" + token,
                "expires", EXPIRES.format(t.verificationExpiresAt)));
        return t;
    }

    /** Verification makes the ticket visible to staff and issues the tracking link. */
    @Transactional
    SupportTicket verify(String token) {
        SupportTicket t = tickets.findByVerificationHash(Hashing.sha256Hex(token))
                .orElseThrow(() -> new DomainException.Invalid("invalid_verification_token", "token"));
        Instant now = Instant.now(clock);
        if (t.verificationExpiresAt == null || now.isAfter(t.verificationExpiresAt)) {
            throw new DomainException.Invalid("verification_expired", t.reference);
        }
        String tracking = Ids.newSecretToken();
        t.verifiedAt = now;
        t.verificationHash = null;
        t.verificationExpiresAt = null;
        t.trackingHash = Hashing.sha256Hex(tracking);
        t.trackingTokenSealed = masterKey.sealString(tracking, TRACKING_PURPOSE);
        t.slaDueAt = slaDue(now, t.priority); // the SLA clock starts when staff can see the ticket
        audit.record(AuditEntry.of("support.contact.verify", "SupportTicket", t.getId()));
        mailer.send("support.ticket_received", t.locale, t.requesterEmail, Map.of("name", nameOf(t),
                "reference", t.reference, "link", trackingLink(t.locale, tracking)));
        events.publishEvent(new SupportEvents.TicketCreated(t.getId(), t.reference, null));
        return t;
    }

    SupportTicket byTrackingToken(String token) {
        return tickets.findByTrackingHash(Hashing.sha256Hex(token))
                .orElseThrow(() -> new DomainException.NotFound("SupportTicket", "tracking"));
    }

    /** Unverified submissions are deleted after 48 h; resolved tickets close after 14 days without reaction. */
    @Scheduled(cron = "${app.support.housekeeping-cron:0 15 * * * *}")
    @SchedulerLock(name = "support-housekeeping", lockAtMostFor = "PT10M")
    @Transactional
    public void housekeeping() {
        Timestamp cutoff = Timestamp.from(Instant.now(clock).minus(Duration.ofHours(48)));
        jdbc.update("delete from support_message where ticket_id in (select id from support_ticket where verified_at is null and created_at < ?)",
                cutoff);
        jdbc.update("delete from support_ticket where verified_at is null and created_at < ?", cutoff);
        jdbc.update("update support_ticket set status = 'CLOSED', closed_at = now() where status = 'RESOLVED' and resolved_at < ?",
                Timestamp.from(Instant.now(clock).minus(Duration.ofDays(14))));
    }

    // ------------------------------------------------------------ staff

    record StaffFilter(String status, String assignee, String category, Boolean overdue, String q) {
    }

    Map<String, Object> staffList(StaffFilter f, UUID me, int page, int size) {
        List<Object> args = new ArrayList<>();
        StringBuilder where = new StringBuilder("t.deleted_at is null and t.verified_at is not null");
        if (f.status() != null) {
            where.append(" and t.status = ?");
            args.add(f.status());
        } else {
            where.append(" and t.status <> 'CLOSED'");
        }
        if ("me".equals(f.assignee())) {
            where.append(" and t.assignee_user_id = ?");
            args.add(me);
        } else if ("none".equals(f.assignee())) {
            where.append(" and t.assignee_user_id is null");
        } else if (f.assignee() != null) {
            where.append(" and t.assignee_user_id = ?");
            try {
                args.add(UUID.fromString(f.assignee()));
            } catch (IllegalArgumentException e) {
                throw new DomainException.Invalid("malformed_request", "assignee");
            }
        }
        if (f.category() != null) {
            where.append(" and t.category_code = ?");
            args.add(f.category());
        }
        if (Boolean.TRUE.equals(f.overdue())) {
            where.append(" and t.first_response_at is null and t.status not in ('RESOLVED','CLOSED') and t.sla_due_at < now()");
        }
        if (f.q() != null && !f.q().isBlank()) {
            where.append(" and (t.reference = upper(?) or t.subject ilike ? or t.requester_email ilike ?)");
            String like = "%" + f.q().strip().replace("%", "") + "%";
            args.add(f.q().strip());
            args.add(like);
            args.add(like);
        }
        Long total = jdbc.queryForObject("select count(*) from support_ticket t where " + where, Long.class, args.toArray());
        List<Object> pageArgs = new ArrayList<>(args);
        pageArgs.add(size);
        pageArgs.add((long) page * size);
        List<Map<String, Object>> rows = Rows.camel(jdbc.queryForList("""
                select t.id, t.reference, t.channel, t.status, t.priority, t.category_code, t.subject, t.requester_name,
                  t.requester_email, t.assignee_user_id, (select u.display_name from user_account u where u.id = t.assignee_user_id)
                  as assignee_name, t.created_at, t.updated_at, t.sla_due_at, t.first_response_at,
                  (t.first_response_at is null and t.status not in ('RESOLVED','CLOSED') and t.sla_due_at < now()) as overdue
                from support_ticket t where %s
                order by case t.priority when 'URGENT' then 0 when 'HIGH' then 1 when 'NORMAL' then 2 else 3 end, t.sla_due_at
                limit ? offset ?""".formatted(where), pageArgs.toArray()));
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("items", rows);
        out.put("page", page);
        out.put("size", size);
        out.put("total", total == null ? 0 : total);
        return out;
    }

    @Transactional
    void staffMessage(UUID id, UUID staffUserId, String body, boolean internal, SupportTicket.Status after) {
        SupportTicket t = loadForStaff(id);
        Instant now = Instant.now(clock);
        messages.save(new SupportMessage(id, now, staffUserId, SupportMessage.AuthorKind.STAFF, internal, body));
        if (internal) {
            audit.record(subject(AuditEntry.of("support.ticket.note", "SupportTicket", id), t));
            touch(t);
            return;
        }
        if (t.firstResponseAt == null) {
            t.firstResponseAt = now;
        }
        SupportTicket.Status target = after != null ? after
                : (t.status == SupportTicket.Status.OPEN || t.status == SupportTicket.Status.IN_PROGRESS
                ? SupportTicket.Status.WAITING_USER : t.status);
        t.moveTo(target, now);
        touch(t);
        audit.record(subject(AuditEntry.of("support.ticket.reply", "SupportTicket", id), t)
                .withChanges(Map.of("status", t.status.name())));
        Map<String, String> vars = new HashMap<>();
        vars.put("name", nameOf(t));
        vars.put("reference", t.reference);
        vars.put("reply", body.strip());
        vars.put("link", t.requesterUserId != null ? portalLink(t)
                : trackingLink(t.locale, masterKey.openString(t.trackingTokenSealed, TRACKING_PURPOSE)));
        mailer.send("support.reply", t.locale, t.requesterEmail, vars);
        if (t.requesterUserId != null) {
            events.publishEvent(new SupportEvents.TicketReplied(id, t.reference, t.requesterUserId));
        }
    }

    @Transactional
    void assign(UUID id, UUID assignee) {
        SupportTicket t = loadForStaff(id);
        if (assignee != null && !access.hasAnywhere(assignee, Permission.SUPPORT_MANAGE)) {
            throw new DomainException.Invalid("assignee_not_support_staff", assignee.toString());
        }
        t.assigneeUserId = assignee;
        if (assignee != null && t.status == SupportTicket.Status.OPEN) {
            t.moveTo(SupportTicket.Status.IN_PROGRESS, Instant.now(clock));
        }
        touch(t);
        audit.record(subject(AuditEntry.of("support.ticket.assign", "SupportTicket", id), t)
                .withChanges(Map.of("assignee", String.valueOf(assignee))));
        if (assignee != null) {
            events.publishEvent(new SupportEvents.TicketAssigned(id, t.reference, assignee));
        }
    }

    @Transactional
    void setStatus(UUID id, SupportTicket.Status status, String note, UUID staffUserId) {
        SupportTicket t = loadForStaff(id);
        String before = t.status.name();
        t.moveTo(status, Instant.now(clock));
        if (note != null && !note.isBlank()) {
            messages.save(new SupportMessage(id, Instant.now(clock), staffUserId, SupportMessage.AuthorKind.STAFF, true, note));
        }
        touch(t);
        audit.record(subject(AuditEntry.of("support.ticket.status", "SupportTicket", id), t)
                .withChanges(Map.of("from", before, "to", status.name())));
    }

    @Transactional
    void setPriority(UUID id, SupportTicket.Priority priority) {
        SupportTicket t = loadForStaff(id);
        String before = t.priority.name();
        t.priority = priority;
        t.slaDueAt = slaDue(t.verifiedAt, priority);
        touch(t);
        audit.record(subject(AuditEntry.of("support.ticket.priority", "SupportTicket", id), t)
                .withChanges(Map.of("from", before, "to", priority.name(), "slaDueAt", t.slaDueAt.toString())));
    }

    // ------------------------------------------------------------ helpers

    private void touch(SupportTicket t) {
        tickets.save(t);
    }

    private static AuditEntry subject(AuditEntry e, SupportTicket t) {
        return t.requesterPersonId == null ? e : e.withSubject(t.requesterPersonId);
    }

    private static String nameOf(SupportTicket t) {
        return t.requesterName == null ? "" : t.requesterName;
    }

    private String portalLink(SupportTicket t) {
        return appSettings.publicBaseUrl() + "/" + t.locale + "/panel/support/" + t.getId();
    }

    private String trackingLink(String locale, String token) {
        return appSettings.publicBaseUrl() + "/" + locale + "/support/track/" + token;
    }
}
