package net.rdlultra.notification.internal;

import net.javacrumbs.shedlock.spring.annotation.SchedulerLock;
import net.rdlultra.analytics.StatisticsDigest;
import net.rdlultra.communication.Mailer;
import net.rdlultra.shared.domain.Locales;
import net.rdlultra.shared.json.Json;
import net.rdlultra.shared.security.UltraPrincipal;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionTemplate;

import java.math.BigDecimal;
import java.sql.Timestamp;
import java.time.Clock;
import java.time.DayOfWeek;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * Periodic e-mails (ShedLock: one replica):
 * <ul>
 *   <li>notification digest — unread, not yet e-mailed notifications; daily or weekly (Mondays) per user;</li>
 *   <li>statistics bulletin for managers (istatistik-roller-panolar.md §6) — monthly, computed by the analytics
 *       module with the recipient's own grants and scope.</li>
 * </ul>
 * Both are non-essential categories (digest / statistics) and honour unsubscribe.
 */
@Component
class DigestJobs {

    private static final Logger log = LoggerFactory.getLogger(DigestJobs.class);
    static final ZoneId ZONE = ZoneId.of("Europe/Istanbul");
    private static final int MAX_ITEMS = 20;

    private final JdbcTemplate jdbc;
    private final Mailer mailer;
    private final NotificationService notifications;
    private final StatisticsDigest statistics;
    private final TransactionTemplate tx;
    private final Clock clock;

    DigestJobs(JdbcTemplate jdbc, Mailer mailer, NotificationService notifications, StatisticsDigest statistics,
               TransactionTemplate tx, Clock clock) {
        this.jdbc = jdbc;
        this.mailer = mailer;
        this.notifications = notifications;
        this.statistics = statistics;
        this.tx = tx;
        this.clock = clock;
    }

    @Scheduled(cron = "${app.notifications.digest-cron:0 0 7 * * *}", zone = "Europe/Istanbul")
    @SchedulerLock(name = "notification-digest", lockAtMostFor = "PT30M")
    public void scheduledDigest() {
        int n = runDigests(LocalDate.now(clock.withZone(ZONE)));
        if (n > 0) {
            log.info("Notification digests sent: {}", n);
        }
    }

    @Scheduled(cron = "${app.notifications.stats-digest-cron:0 0 8 1 * *}", zone = "Europe/Istanbul")
    @SchedulerLock(name = "statistics-digest", lockAtMostFor = "PT2H")
    public void scheduledStatsDigest() {
        int n = runStatsDigests(LocalDate.now(clock.withZone(ZONE)));
        if (n > 0) {
            log.info("Statistics bulletins sent: {}", n);
        }
    }

    /** Daily digest for DAILY users; on Mondays also WEEKLY users (default). Returns the number of e-mails queued. */
    int runDigests(LocalDate today) {
        boolean monday = today.getDayOfWeek() == DayOfWeek.MONDAY;
        List<Map<String, Object>> due = jdbc.queryForList("""
                select u.id, u.email, u.display_name, u.locale from user_account u
                left join notification_preference np on np.user_id = u.id
                where u.deleted_at is null and u.status = 'ACTIVE'
                  and (coalesce(np.digest, 'WEEKLY') = 'DAILY' or (? and coalesce(np.digest, 'WEEKLY') = 'WEEKLY'))
                  and exists (select 1 from notification n where n.user_id = u.id and n.in_app and n.read_at is null
                              and n.emailed_at is null)""", monday);
        int sent = 0;
        for (Map<String, Object> u : due) {
            try {
                Boolean ok = tx.execute(s -> digest(u));
                sent += Boolean.TRUE.equals(ok) ? 1 : 0;
            } catch (RuntimeException e) {
                log.warn("Digest failed for {}: {}", u.get("id"), e.getMessage());
            }
        }
        return sent;
    }

    private boolean digest(Map<String, Object> u) {
        UUID userId = (UUID) u.get("id");
        String loc = Locales.normalize((String) u.get("locale"));
        List<Map<String, Object>> items = jdbc.queryForList("""
                select id, type, payload::text as payload from notification
                where user_id = ? and in_app and read_at is null and emailed_at is null order by created_at desc""", userId);
        StringBuilder lines = new StringBuilder();
        int shown = 0;
        for (Map<String, Object> n : items) {
            if (shown++ >= MAX_ITEMS) {
                lines.append("…\n");
                break;
            }
            try {
                @SuppressWarnings("unchecked")
                Map<String, Object> payload = Json.read((String) n.get("payload"), Map.class);
                lines.append("• ").append(NotificationType.valueOf((String) n.get("type")).sentence(loc, payload)).append('\n');
            } catch (IllegalArgumentException ignored) {
                // unknown legacy type
            }
        }
        boolean queued = mailer.sendNonEssential(Mailer.CATEGORY_DIGEST, "notification.digest", loc, (String) u.get("email"),
                Map.of("name", (String) u.get("display_name"), "count", String.valueOf(items.size()),
                        "items", lines.toString().strip(), "link", notifications.absolute(loc, "/panel/notifications")));
        Timestamp now = Timestamp.from(Instant.now(clock));
        // also when unsubscribed: mark as handled so the same items are not re-evaluated every run
        jdbc.update("update notification set emailed_at = ? where user_id = ? and in_app and read_at is null and emailed_at is null",
                now, userId);
        jdbc.update("""
                insert into notification_preference (user_id, updated_at, last_digest_at) values (?, ?, ?)
                on conflict (user_id) do update set last_digest_at = excluded.last_digest_at""", userId, now, now);
        return queued;
    }

    /** Monthly bulletin to every active user holding stats.view (once per calendar month). */
    int runStatsDigests(LocalDate today) {
        Timestamp monthStart = Timestamp.from(today.withDayOfMonth(1).atStartOfDay(ZONE).toInstant());
        List<Map<String, Object>> due = jdbc.queryForList("""
                select distinct u.id, u.email, u.display_name, u.locale, u.person_id from user_account u
                join role_assignment ra on ra.user_id = u.id and ra.deleted_at is null and ra.valid_from <= current_date
                  and (ra.valid_to is null or ra.valid_to >= current_date)
                join role r on r.code = ra.role_code and r.deleted_at is null and 'stats.view' = any(r.permissions)
                left join notification_preference np on np.user_id = u.id
                where u.deleted_at is null and u.status = 'ACTIVE' and coalesce(np.stats_digest, 'MONTHLY') = 'MONTHLY'
                  and (np.last_stats_digest_at is null or np.last_stats_digest_at < ?)""", monthStart);
        int sent = 0;
        for (Map<String, Object> u : due) {
            try {
                Boolean ok = tx.execute(s -> statsDigest(u, today));
                sent += Boolean.TRUE.equals(ok) ? 1 : 0;
            } catch (RuntimeException e) {
                log.warn("Statistics bulletin failed for {}: {}", u.get("id"), e.getMessage());
            }
        }
        return sent;
    }

    private boolean statsDigest(Map<String, Object> u, LocalDate today) {
        UUID userId = (UUID) u.get("id");
        String loc = Locales.normalize((String) u.get("locale"));
        // a mailing principal is never MFA-verified: privileged statistics atoms (S2) are excluded by construction
        UltraPrincipal principal = new UltraPrincipal(userId, (String) u.get("email"), (String) u.get("display_name"), loc,
                (UUID) u.get("person_id"), false);
        var digest = statistics.digestFor(principal, today);
        boolean queued = false;
        if (digest.isPresent()) {
            StringBuilder lines = new StringBuilder();
            for (StatisticsDigest.Kpi k : digest.get().kpis()) {
                lines.append("• ").append(k.label()).append(": ").append(fmt(k.current()));
                if (k.previous() != null) {
                    lines.append(" (").append(today.getYear() - 1).append(": ").append(fmt(k.previous())).append(')');
                }
                lines.append('\n');
            }
            queued = mailer.sendNonEssential(Mailer.CATEGORY_STATISTICS, "notification.stats_digest", loc, (String) u.get("email"),
                    Map.of("name", (String) u.get("display_name"), "scope", digest.get().scopeLabel(),
                            "period", digest.get().period(), "items", lines.toString().strip(),
                            "link", notifications.absolute(loc, "/panel/stats")));
        }
        Timestamp now = Timestamp.from(Instant.now(clock));
        jdbc.update("""
                insert into notification_preference (user_id, updated_at, last_stats_digest_at) values (?, ?, ?)
                on conflict (user_id) do update set last_stats_digest_at = excluded.last_stats_digest_at""", userId, now, now);
        return queued;
    }

    private static String fmt(BigDecimal v) {
        return v == null ? "—" : v.stripTrailingZeros().toPlainString();
    }
}
