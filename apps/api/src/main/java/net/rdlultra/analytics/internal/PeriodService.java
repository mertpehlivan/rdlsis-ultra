package net.rdlultra.analytics.internal;

import net.rdlultra.audit.AuditEntry;
import net.rdlultra.audit.AuditLog;
import net.rdlultra.shared.domain.DomainException;
import net.rdlultra.shared.domain.Ids;
import net.rdlultra.shared.domain.LocalizedText;
import net.rdlultra.shared.json.Json;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.sql.Timestamp;
import java.time.Clock;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * Period freezing (istatistik.md §3.4): the current fact rows are copied under a snapshot id;
 * official reports read the snapshot, so later corrections never change frozen numbers.
 * Unfreezing requires a reason and is audited.
 */
@Service
class PeriodService {

    private static final List<String> TABLES = List.of("work", "work_author", "work_citation", "work_citation_year",
            "work_quartile", "work_index", "person_period", "record", "record_member", "data_quality");
    private static final long LOCK_KEY = 0x5244_4c55_4146_4331L;

    private final JdbcTemplate jdbc;
    private final DataVersions versions;
    private final AuditLog audit;
    private final Clock clock;

    PeriodService(JdbcTemplate jdbc, DataVersions versions, AuditLog audit, Clock clock) {
        this.jdbc = jdbc;
        this.versions = versions;
        this.audit = audit;
        this.clock = clock;
    }

    @Transactional
    Map<String, Object> freeze(String code, LocalizedText name, Integer yearFrom, Integer yearTo, String reason, UUID actor) {
        if (!Sql.isCode(code)) {
            throw new DomainException.Invalid("invalid_code", "code");
        }
        if (name == null || name.isEmpty()) {
            throw new DomainException.Invalid("name_required", "name");
        }
        if (reason == null || reason.isBlank()) {
            throw new DomainException.Invalid("reason_required", "reason");
        }
        jdbc.queryForObject("SELECT pg_advisory_xact_lock(?)", Object.class, LOCK_KEY);
        List<Map<String, Object>> existing = jdbc.queryForList("SELECT id, status FROM analytics_period WHERE code = ?", code);
        UUID id;
        if (!existing.isEmpty()) {
            if ("FROZEN".equals(existing.getFirst().get("status"))) {
                throw new DomainException.Conflict("period_already_frozen", code);
            }
            id = (UUID) existing.getFirst().get("id");
            jdbc.update("""
                    UPDATE analytics_period SET status = 'FROZEN', name = ?::jsonb, year_from = ?, year_to = ?, freeze_reason = ?,
                      frozen_at = ?, frozen_by = ?, data_versions = ?::jsonb, unfreeze_reason = NULL, unfrozen_at = NULL,
                      unfrozen_by = NULL WHERE id = ?""", Json.write(name.toMap()), yearFrom, yearTo, reason,
                    Timestamp.from(Instant.now(clock)), actor, Json.write(versions.current()), id);
        } else {
            id = Ids.newId();
            jdbc.update("""
                    INSERT INTO analytics_period (id, code, name, year_from, year_to, status, data_versions, freeze_reason,
                      frozen_at, frozen_by) VALUES (?, ?, ?::jsonb, ?, ?, 'FROZEN', ?::jsonb, ?, ?, ?)""",
                    id, code, Json.write(name.toMap()), yearFrom, yearTo, Json.write(versions.current()), reason,
                    Timestamp.from(Instant.now(clock)), actor);
        }
        long rows = 0;
        for (String t : TABLES) {
            jdbc.update("DELETE FROM s_" + t + " WHERE snapshot_id = ?", id);
            rows += jdbc.update("INSERT INTO s_" + t + " SELECT ?, f.* FROM f_" + t + " f", id);
        }
        audit.record(AuditEntry.of("stats.period.freeze", "AnalyticsPeriod", id)
                .withChanges(Map.of("code", code, "rows", rows)).withReason(reason));
        return Map.of("id", id, "code", code, "status", "FROZEN", "rows", rows);
    }

    @Transactional
    Map<String, Object> unfreeze(String code, String reason, UUID actor) {
        if (reason == null || reason.isBlank()) {
            throw new DomainException.Invalid("reason_required", "reason");
        }
        List<UUID> ids = jdbc.queryForList("SELECT id FROM analytics_period WHERE code = ? AND status = 'FROZEN'", UUID.class, code);
        if (ids.isEmpty()) {
            throw new DomainException.Conflict("period_not_frozen", code);
        }
        UUID id = ids.getFirst();
        jdbc.update("UPDATE analytics_period SET status = 'UNFROZEN', unfreeze_reason = ?, unfrozen_at = ?, unfrozen_by = ? WHERE id = ?",
                reason, Timestamp.from(Instant.now(clock)), actor, id);
        for (String t : TABLES) {
            jdbc.update("DELETE FROM s_" + t + " WHERE snapshot_id = ?", id);
        }
        audit.record(AuditEntry.of("stats.period.unfreeze", "AnalyticsPeriod", id).withChanges(Map.of("code", code))
                .withReason(reason));
        return Map.of("id", id, "code", code, "status", "UNFROZEN");
    }

    List<Map<String, Object>> list() {
        return jdbc.queryForList("""
                SELECT id, code, name::text AS name, year_from AS "yearFrom", year_to AS "yearTo", status, frozen_at AS "frozenAt",
                  freeze_reason AS "freezeReason", unfrozen_at AS "unfrozenAt", unfreeze_reason AS "unfreezeReason"
                FROM analytics_period ORDER BY frozen_at DESC""").stream().map(r -> {
            Map<String, Object> m = new java.util.LinkedHashMap<>(r);
            m.put("name", Json.read(String.valueOf(r.get("name")), Map.class));
            return m;
        }).toList();
    }
}
