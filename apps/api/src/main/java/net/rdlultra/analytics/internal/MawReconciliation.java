package net.rdlultra.analytics.internal;

import net.javacrumbs.shedlock.spring.annotation.SchedulerLock;
import net.rdlultra.audit.AuditEntry;
import net.rdlultra.audit.AuditLog;
import net.rdlultra.shared.domain.Ids;
import net.rdlultra.shared.json.Json;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.core.type.TypeReference;

import java.sql.Timestamp;
import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * MAW reconciliation (istatistik.md §6.3), nightly and without any MAW call: per researcher connected to MAW,
 * Ultra's confirmed active works are compared with {@code overview.publications.total} stored at the last
 * harvest. The difference must be explained by the buckets pending inbox, rejected, manual-only (Ultra only),
 * excluded by rule (no title, Scholar-only, ORCID-only without DOI — recorded at harvest) and awaiting merge
 * (MAW {@code overview.merge_candidates_pending}). An unexplained difference is a data-quality warning
 * (audited alert + {@code dq.mawReconciliation}).
 *
 * <pre>
 * difference  = maw_total − (ultra_total − manual_only)
 * explained   = pending_inbox + rejected + excluded_by_rule + merge_pending
 * unexplained = difference − explained
 * </pre>
 */
@Service
class MawReconciliation {

    private static final Logger log = LoggerFactory.getLogger(MawReconciliation.class);
    private static final TypeReference<LinkedHashMap<String, Object>> MAP = new TypeReference<>() {
    };

    /** Outcome of one run. */
    record Run(UUID id, int persons, int unexplained) {
    }

    private final JdbcTemplate jdbc;
    private final DataVersions versions;
    private final AuditLog audit;
    private final Clock clock;

    MawReconciliation(JdbcTemplate jdbc, DataVersions versions, AuditLog audit, Clock clock) {
        this.jdbc = jdbc;
        this.versions = versions;
        this.audit = audit;
        this.clock = clock;
    }

    @Scheduled(cron = "${app.analytics.maw-reconcile-cron:0 45 3 * * *}")
    @SchedulerLock(name = "analytics-maw-reconcile", lockAtMostFor = "PT1H")
    public void nightly() {
        Run r = run();
        if (r.unexplained() > 0) {
            log.warn("MAW reconciliation: {} of {} researchers have an unexplained difference", r.unexplained(), r.persons());
        }
    }

    @Transactional
    Run run() {
        UUID runId = Ids.newId();
        Instant started = Instant.now(clock);
        List<Map<String, Object>> rows = jdbc.queryForList("""
                SELECT s.person_id, s.last_overview::text AS overview, s.updated_at,
                  (SELECT count(DISTINCT p.id) FROM publication_contributor c JOIN publication p ON p.id = c.publication_id
                     AND p.deleted_at IS NULL WHERE c.person_id = s.person_id AND c.confirmed AND NOT """ + ProjectionSql.REMOVED_AT_SOURCE + """
                  ) AS ultra_total,
                  (SELECT count(DISTINCT p.id) FROM publication_contributor c JOIN publication p ON p.id = c.publication_id
                     AND p.deleted_at IS NULL WHERE c.person_id = s.person_id AND c.confirmed AND p.maw_publication_id IS NULL) AS manual_only,
                  (SELECT count(*) FROM ingestion_candidate ic WHERE ic.person_id = s.person_id AND ic.status = 'PENDING') AS pending,
                  (SELECT count(*) FROM rejected_match rm WHERE rm.person_id = s.person_id) AS rejected,
                  (SELECT count(*) FROM maw_excluded_work e WHERE e.person_id = s.person_id) AS excluded
                FROM maw_sync_state s JOIN person pe ON pe.id = s.person_id AND pe.deleted_at IS NULL""");
        Timestamp now = Timestamp.from(Instant.now(clock));
        List<Object[]> batch = new ArrayList<>();
        List<UUID> seen = new ArrayList<>();
        int unexplainedPeople = 0;
        for (Map<String, Object> r : rows) {
            UUID person = (UUID) r.get("person_id");
            seen.add(person);
            Map<String, Object> overview = r.get("overview") == null ? Map.of() : Json.read((String) r.get("overview"), MAP);
            Integer mawTotal = total(overview.get("publications"));
            int merge = count(overview.get("merge_candidates_pending"));
            int ultra = (int) Defs.lng(r.get("ultra_total"));
            int manual = (int) Defs.lng(r.get("manual_only"));
            int pending = (int) Defs.lng(r.get("pending"));
            int rejected = (int) Defs.lng(r.get("rejected"));
            int excluded = (int) Defs.lng(r.get("excluded"));
            Integer difference = null;
            Integer explained = null;
            Integer unexplained = null;
            String status;
            if (mawTotal == null) {
                status = "NO_OVERVIEW";
            } else {
                difference = mawTotal - (ultra - manual);
                explained = pending + rejected + excluded + merge;
                unexplained = difference - explained;
                status = unexplained != 0 ? "UNEXPLAINED" : difference == 0 && explained == 0 ? "MATCH" : "EXPLAINED";
            }
            if ("UNEXPLAINED".equals(status)) {
                unexplainedPeople++;
            }
            batch.add(new Object[]{person, runId, now, r.get("updated_at"), mawTotal, ultra, manual, pending, rejected, excluded, merge,
                    difference, explained, unexplained, status});
        }
        jdbc.batchUpdate("""
                INSERT INTO analytics_maw_reconciliation (person_id, run_id, computed_at, overview_at, maw_total, ultra_total, manual_only,
                  pending_inbox, rejected, excluded_by_rule, merge_pending, difference, explained, unexplained, status)
                VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                ON CONFLICT (person_id) DO UPDATE SET run_id = excluded.run_id, computed_at = excluded.computed_at,
                  overview_at = excluded.overview_at, maw_total = excluded.maw_total, ultra_total = excluded.ultra_total,
                  manual_only = excluded.manual_only, pending_inbox = excluded.pending_inbox, rejected = excluded.rejected,
                  excluded_by_rule = excluded.excluded_by_rule, merge_pending = excluded.merge_pending,
                  difference = excluded.difference, explained = excluded.explained, unexplained = excluded.unexplained,
                  status = excluded.status""", batch);
        jdbc.update("DELETE FROM analytics_maw_reconciliation WHERE run_id <> ?", runId);
        jdbc.update("""
                INSERT INTO analytics_maw_reconciliation_run (id, started_at, finished_at, persons, unexplained, status)
                VALUES (?, ?, ?, ?, ?, ?)""", runId, Timestamp.from(started), Timestamp.from(Instant.now(clock)), rows.size(),
                unexplainedPeople, unexplainedPeople == 0 ? "CLEAN" : "WARNING");
        if (unexplainedPeople > 0) {
            audit.record(AuditEntry.of("analytics.maw_reconciliation.unexplained", "MawReconciliation", runId)
                    .withChanges(Map.of("persons", rows.size(), "unexplained", unexplainedPeople)));
        }
        versions.bump("maw");
        return new Run(runId, rows.size(), unexplainedPeople);
    }

    /** overview.publications.total (MAW sends an object; a bare number is accepted too). */
    static Integer total(Object publications) {
        if (publications instanceof Number n) {
            return n.intValue();
        }
        if (publications instanceof Map<?, ?> m && m.get("total") instanceof Number n) {
            return n.intValue();
        }
        return null;
    }

    /** overview.merge_candidates_pending: a number, a list of candidates or an object with a count. */
    static int count(Object v) {
        if (v instanceof Number n) {
            return n.intValue();
        }
        if (v instanceof List<?> l) {
            return l.size();
        }
        if (v instanceof Map<?, ?> m) {
            Object c = m.containsKey("count") ? m.get("count") : m.get("total");
            return c instanceof Number n ? n.intValue() : 0;
        }
        return 0;
    }

    List<Map<String, Object>> runs(int limit) {
        return jdbc.queryForList("SELECT id, started_at AS \"startedAt\", finished_at AS \"finishedAt\", persons, unexplained, status "
                + "FROM analytics_maw_reconciliation_run ORDER BY started_at DESC LIMIT ?", limit);
    }
}
