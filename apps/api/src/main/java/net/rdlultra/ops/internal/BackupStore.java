package net.rdlultra.ops.internal;

import net.rdlultra.shared.json.Json;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

import java.sql.Timestamp;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/** JDBC access to {@code ops_backup_settings} and the backup-related views of {@code ops_job} (V27). */
@Repository
class BackupStore {

    private final JdbcTemplate jdbc;

    BackupStore(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    /** The settings row; {@code offsiteSecret} is KEK-sealed and never leaves the ops module unsealed except to the agent. */
    record Settings(boolean drillEnabled, int drillIntervalDays, boolean offsiteEnabled, String offsiteKind,
                    String offsiteConfigJson, byte[] offsiteSecret, int offsiteRetentionDays, Instant updatedAt,
                    UUID updatedBy, String updatedByName) {
    }

    Settings settings() {
        return jdbc.query("""
                        select s.drill_enabled, s.drill_interval_days, s.offsite_enabled, s.offsite_kind, s.offsite_config::text,
                               s.offsite_secret, s.offsite_retention_days, s.updated_at, s.updated_by, u.display_name
                        from ops_backup_settings s left join user_account u on u.id = s.updated_by where s.id = 1""",
                (rs, i) -> new Settings(rs.getBoolean(1), rs.getInt(2), rs.getBoolean(3), rs.getString(4), rs.getString(5),
                        rs.getBytes(6), rs.getInt(7), rs.getTimestamp(8).toInstant(), rs.getObject(9, UUID.class),
                        rs.getString(10)))
                .stream().findFirst()
                .orElse(new Settings(true, 91, false, null, null, null, 90, Instant.EPOCH, null, null));
    }

    void saveDrill(boolean enabled, int intervalDays, UUID by, Instant now) {
        jdbc.update("""
                update ops_backup_settings set drill_enabled = ?, drill_interval_days = ?, updated_by = ?, updated_at = ?
                where id = 1""", enabled, intervalDays, by, ts(now));
    }

    void saveOffsite(boolean enabled, String kind, String configJson, byte[] sealedSecret, int retentionDays, UUID by,
                     Instant now) {
        jdbc.update("""
                        update ops_backup_settings set offsite_enabled = ?, offsite_kind = ?, offsite_config = ?::jsonb,
                               offsite_secret = ?, offsite_retention_days = ?, updated_by = ?, updated_at = ?
                        where id = 1""", enabled, kind, configJson, sealedSecret, retentionDays, by, ts(now));
    }

    // ------------------------------------------------------------------ drills (backup.verify with drill: true)

    private static final String DRILLS = """
            select j.id, j.params->>'backup' as backup, j.state, j.origin, j.requested_at, j.finished_at,
                   u.display_name as requested_by_name, j.error_code, (j.result->'drill')::text as drill_json
            from ops_job j left join user_account u on u.id = j.requested_by
            where j.op_type = 'backup.verify' and j.params->>'drill' = 'true'
            """;

    List<Map<String, Object>> drills(int limit) {
        return jdbc.queryForList(DRILLS + " order by j.requested_at desc limit ?", limit).stream().map(r -> {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("id", r.get("id"));
            m.put("backup", r.get("backup"));
            m.put("state", r.get("state"));
            m.put("trigger", r.get("origin"));
            m.put("requestedAt", instant(r.get("requested_at")));
            m.put("finishedAt", instant(r.get("finished_at")));
            m.put("requestedByName", r.get("requested_by_name"));
            m.put("errorCode", r.get("error_code"));
            m.put("drill", r.get("drill_json") == null ? null : Json.read(r.get("drill_json").toString(), Map.class));
            return m;
        }).toList();
    }

    /** Latest drill attempt that reached the agent (time, state); null when none. */
    Map<String, Object> lastDrill() {
        return jdbc.queryForList(DRILLS + " and j.state not in ('SUBMIT_FAILED') order by j.requested_at desc limit 1")
                .stream().findFirst().orElse(null);
    }

    // ------------------------------------------------------------------ offsite (backup.offsite)

    /** Latest copy job per backup id to the given target (the job's "target" parameter equals the current one). */
    Map<String, Map<String, Object>> offsiteCopies(String targetJson) {
        Map<String, Map<String, Object>> out = new LinkedHashMap<>();
        if (targetJson == null) {
            return out;
        }
        jdbc.queryForList("""
                        select distinct on (j.params->>'backup') j.params->>'backup' as backup, j.id, j.state, j.finished_at,
                               j.error_code, j.requested_at
                        from ops_job j
                        where j.op_type = 'backup.offsite' and j.params->>'mode' = 'copy' and j.params->'target' = ?::jsonb
                        order by j.params->>'backup', j.requested_at desc""", targetJson)
                .forEach(r -> out.put((String) r.get("backup"), run(r)));
        return out;
    }

    /** Latest write-read test of the given target; null when none. */
    Map<String, Object> lastTest(String targetJson) {
        if (targetJson == null) {
            return null;
        }
        return jdbc.queryForList("""
                        select j.id, j.state, j.finished_at, j.error_code, j.requested_at from ops_job j
                        where j.op_type = 'backup.offsite' and j.params->>'mode' = 'test' and j.params->'target' = ?::jsonb
                        order by j.requested_at desc limit 1""", targetJson)
                .stream().findFirst().map(BackupStore::run).orElse(null);
    }

    /** True while a job of the type (optionally with params->>key = value) is waiting for or held by the agent. */
    boolean open(String type, String key, String value) {
        Long n = key == null
                ? jdbc.queryForObject("""
                select count(*) from ops_job where op_type = ? and state in ('SUBMITTING', 'QUEUED', 'RUNNING')""",
                Long.class, type)
                : jdbc.queryForObject("""
                select count(*) from ops_job where op_type = ? and params->>? = ?
                  and state in ('SUBMITTING', 'QUEUED', 'RUNNING')""", Long.class, type, key, value);
        return n != null && n > 0;
    }

    private static Map<String, Object> run(Map<String, Object> r) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("state", r.get("state"));
        m.put("jobId", r.get("id"));
        m.put("requestedAt", instant(r.get("requested_at")));
        m.put("finishedAt", instant(r.get("finished_at")));
        m.put("errorCode", r.get("error_code"));
        return m;
    }

    static Instant instant(Object v) {
        if (v instanceof Timestamp t) {
            return t.toInstant();
        }
        if (v instanceof java.time.OffsetDateTime o) {
            return o.toInstant();
        }
        return v instanceof Instant i ? i : null;
    }

    private static Timestamp ts(Instant i) {
        return i == null ? null : Timestamp.from(i);
    }
}
