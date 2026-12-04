package net.rdlultra.analytics.internal;

import net.rdlultra.access.Permission;
import net.rdlultra.audit.AuditEntry;
import net.rdlultra.audit.AuditLog;
import net.rdlultra.shared.domain.DomainException;
import net.rdlultra.shared.domain.Ids;
import net.rdlultra.shared.security.UltraPrincipal;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.sql.Timestamp;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * Target tracking (P20): a target is (unit or institution, metric, year, value). Progress is computed
 * by the query engine with the caller's own session, so a target never reveals more than the caller
 * could query. Changes are audited.
 */
@Service
class TargetService {

    private final JdbcTemplate jdbc;
    private final QueryEngine engine;
    private final StatsAccess access;
    private final AuditLog audit;
    private final Clock clock;

    TargetService(JdbcTemplate jdbc, QueryEngine engine, StatsAccess access, AuditLog audit, Clock clock) {
        this.jdbc = jdbc;
        this.engine = engine;
        this.access = access;
        this.audit = audit;
        this.clock = clock;
    }

    private void requireManage(UltraPrincipal p, UUID unitId) {
        StatsAccess.Caller c = access.resolve(p);
        boolean ok = unitId == null ? c.institutionWide(Permission.STATS_TARGETS_MANAGE)
                : c.covers(Permission.STATS_TARGETS_MANAGE, access.requirePath(unitId));
        if (!ok) {
            throw new DomainException.Forbidden("targets_manage_required", "stats.targets.manage required for the unit");
        }
    }

    @Transactional
    Map<String, Object> create(UltraPrincipal p, UUID unitId, String metric, int year, BigDecimal value, String note) {
        requireManage(p, unitId);
        engine.registry().require(metric);
        UUID id = Ids.newId();
        Timestamp now = Timestamp.from(Instant.now(clock));
        try {
            jdbc.update("""
                    INSERT INTO analytics_target (id, unit_id, metric_code, year, target_value, note, created_at, created_by, updated_at, updated_by)
                    VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?)""", id, unitId, metric, year, value, note, now, p.userId(), now, p.userId());
        } catch (org.springframework.dao.DuplicateKeyException e) {
            throw new DomainException.Conflict("target_exists", metric + "/" + year);
        }
        audit.record(AuditEntry.of("stats.target.create", "AnalyticsTarget", id)
                .withChanges(Map.of("metric", metric, "year", year, "value", value, "unit", String.valueOf(unitId))));
        return Map.of("id", id);
    }

    @Transactional
    void update(UltraPrincipal p, UUID id, long version, BigDecimal value, String note) {
        Map<String, Object> t = load(id);
        requireManage(p, (UUID) t.get("unit_id"));
        int n = jdbc.update("UPDATE analytics_target SET target_value = ?, note = ?, version = version + 1, updated_at = ?, updated_by = ? "
                + "WHERE id = ? AND version = ? AND deleted_at IS NULL", value, note, Timestamp.from(Instant.now(clock)), p.userId(), id, version);
        if (n == 0) {
            throw new DomainException.Conflict("stale_version", "The target was changed by someone else");
        }
        audit.record(AuditEntry.of("stats.target.update", "AnalyticsTarget", id)
                .withChanges(Map.of("from", t.get("target_value"), "to", value)));
    }

    @Transactional
    void delete(UltraPrincipal p, UUID id) {
        Map<String, Object> t = load(id);
        requireManage(p, (UUID) t.get("unit_id"));
        jdbc.update("UPDATE analytics_target SET deleted_at = ? WHERE id = ?", Timestamp.from(Instant.now(clock)), id);
        audit.record(AuditEntry.of("stats.target.delete", "AnalyticsTarget", id));
    }

    private Map<String, Object> load(UUID id) {
        List<Map<String, Object>> r = jdbc.queryForList("SELECT * FROM analytics_target WHERE id = ? AND deleted_at IS NULL", id);
        if (r.isEmpty()) {
            throw new DomainException.NotFound("AnalyticsTarget", id);
        }
        return r.getFirst();
    }

    /** Targets inside the caller's view scope with actual value, achievement and a linear forecast. */
    List<Map<String, Object>> list(UltraPrincipal p, Integer year) {
        StatsAccess.Caller c = access.resolve(p);
        if (!c.has(Permission.STATS_VIEW)) {
            throw new DomainException.Forbidden("stats_not_permitted", "No statistics permission");
        }
        String sql = """
                SELECT t.id, t.version, t.unit_id, t.metric_code, t.year, t.target_value, t.note, u.path::text AS path
                FROM analytics_target t LEFT JOIN org_unit u ON u.id = t.unit_id WHERE t.deleted_at IS NULL""";
        List<Map<String, Object>> rows = year == null
                ? jdbc.queryForList(sql + " ORDER BY t.year, t.metric_code")
                : jdbc.queryForList(sql + " AND t.year = ? ORDER BY t.year, t.metric_code", year);
        List<Map<String, Object>> out = new ArrayList<>();
        LocalDate today = LocalDate.now(clock);
        for (Map<String, Object> r : rows) {
            String path = (String) r.get("path");
            boolean visible = path == null || c.covers(Permission.STATS_VIEW, path);
            if (!visible) {
                continue;
            }
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("id", r.get("id"));
            m.put("version", r.get("version"));
            m.put("unitId", r.get("unit_id"));
            m.put("metric", r.get("metric_code"));
            m.put("year", r.get("year"));
            m.put("target", r.get("target_value"));
            m.put("note", r.get("note"));
            try {
                Map<String, Object> filters = new LinkedHashMap<>();
                filters.put("year", ((Number) r.get("year")).intValue());
                if (r.get("unit_id") != null) {
                    filters.put("unit", r.get("unit_id").toString());
                }
                Map<String, Object> res = engine.query(p, new QueryEngine.Request((String) r.get("metric_code"), filters, List.of(),
                        Map.of(), 0, 1));
                @SuppressWarnings("unchecked")
                List<Map<String, Object>> rs = (List<Map<String, Object>>) res.get("rows");
                Object actual = rs.size() == 1 ? rs.getFirst().get("value") : null;
                m.put("actual", actual);
                BigDecimal target = Defs.dec(r.get("target_value"));
                if (actual instanceof Number) {
                    m.put("achievement", Defs.ratio(actual, target));
                    int y = ((Number) r.get("year")).intValue();
                    if (y == today.getYear()) {
                        BigDecimal f = Defs.dec(actual).multiply(BigDecimal.valueOf(today.lengthOfYear()))
                                .divide(BigDecimal.valueOf(today.getDayOfYear()), 4, java.math.RoundingMode.HALF_UP);
                        m.put("forecast", f);
                        m.put("forecastMethod", "linear");
                    }
                }
            } catch (DomainException e) {
                m.put("actual", null);
                m.put("unavailable", e.getCode());
            }
            out.add(m);
        }
        return out;
    }
}
