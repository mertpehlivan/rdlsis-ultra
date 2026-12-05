package net.rdlultra.ops.internal;

import net.rdlultra.shared.domain.DomainException;
import net.rdlultra.shared.json.Json;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

import java.sql.Timestamp;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

/**
 * JDBC access to {@code ops_setting} (V29): the versioned infrastructure settings (agent-protocol §5.5, §9.7). A
 * version's document is never changed; only its state moves (APPLYING → APPLIED / ROLLED_BACK / FAILED, APPLIED or
 * INSTALLED → SUPERSEDED).
 */
@Repository
class ConfigStore {

    static final String INSTALLED = "INSTALLED";
    static final String APPLYING = "APPLYING";
    static final String APPLIED = "APPLIED";
    static final String SUPERSEDED = "SUPERSEDED";
    static final String ROLLED_BACK = "ROLLED_BACK";
    static final String FAILED = "FAILED";

    private static final String VIEW = """
            select s.version, s.settings::text as settings, s.state, s.source, s.reason, s.revert_of, s.job_id,
                   s.error_code, s.created_at, s.created_by, u.display_name as created_by_name, s.applied_at,
                   j.state as job_state
            from ops_setting s
            left join user_account u on u.id = s.created_by
            left join ops_job j on j.id = s.job_id
            """;

    private final JdbcTemplate jdbc;

    ConfigStore(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    record Version(int version, Map<String, Object> settings, String state, String source, String reason,
                   Integer revertOf, UUID jobId, String errorCode, Instant createdAt, UUID createdBy,
                   String createdByName, Instant appliedAt, String jobState) {

        /** API view (§9.7 "Version"); {@code withSettings} adds the document. */
        Map<String, Object> view(boolean withSettings) {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("version", version);
            m.put("state", state);
            m.put("source", source);
            m.put("reason", reason);
            m.put("createdAt", createdAt);
            m.put("createdByName", createdByName);
            m.put("appliedAt", appliedAt);
            m.put("jobId", jobId);
            m.put("jobState", jobState);
            m.put("errorCode", errorCode);
            m.put("revertOf", revertOf);
            m.put("summary", summary(settings));
            if (withSettings) {
                m.put("settings", settings);
            }
            return m;
        }
    }

    @SuppressWarnings("unchecked")
    static Map<String, Object> summary(Map<String, Object> settings) {
        Map<String, Object> site = settings.get("site") instanceof Map<?, ?> s ? (Map<String, Object>) s : Map.of();
        Map<String, Object> tls = settings.get("tls") instanceof Map<?, ?> t ? (Map<String, Object>) t : Map.of();
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("domain", site.get("domain"));
        m.put("tlsMode", tls.get("mode"));
        m.put("ipAccess", Boolean.TRUE.equals(site.get("ipAccess")));
        return m;
    }

    @SuppressWarnings("unchecked")
    private List<Version> query(String sql, Object... args) {
        return jdbc.query(sql, (rs, i) -> new Version(rs.getInt("version"),
                Json.read(rs.getString("settings"), Map.class), rs.getString("state"), rs.getString("source"),
                rs.getString("reason"), (Integer) rs.getObject("revert_of"), rs.getObject("job_id", UUID.class),
                rs.getString("error_code"), instant(rs.getTimestamp("created_at")), rs.getObject("created_by", UUID.class),
                rs.getString("created_by_name"), instant(rs.getTimestamp("applied_at")), rs.getString("job_state")), args);
    }

    /** The settings in force: the newest APPLIED or INSTALLED version. */
    Optional<Version> active() {
        return query(VIEW + " where s.state in ('APPLIED', 'INSTALLED') order by s.version desc limit 1").stream().findFirst();
    }

    Optional<Version> applying() {
        return query(VIEW + " where s.state = 'APPLYING'").stream().findFirst();
    }

    Optional<Version> find(int version) {
        return query(VIEW + " where s.version = ?", version).stream().findFirst();
    }

    Version require(int version) {
        return find(version).orElseThrow(() -> new DomainException.NotFound("OpsSetting", version));
    }

    Optional<Version> byJob(UUID jobId) {
        return query(VIEW + " where s.job_id = ?", jobId).stream().findFirst();
    }

    List<Version> page(int page, int size) {
        return query(VIEW + " order by s.version desc limit ? offset ?", size, (long) page * size);
    }

    long count() {
        Long n = jdbc.queryForObject("select count(*) from ops_setting", Long.class);
        return n == null ? 0 : n;
    }

    int nextVersion() {
        Integer n = jdbc.queryForObject("select coalesce(max(version), 0) + 1 from ops_setting", Integer.class);
        return n == null ? 1 : n;
    }

    /** Local backup retention of the active version (BackupOpsService, setup wizard). */
    Optional<Integer> activeRetentionDays() {
        return active().map(v -> v.settings().get("backup") instanceof Map<?, ?> b && b.get("retentionDays") instanceof Number n
                ? n.intValue() : null);
    }

    /** Inserts a version; false when the version number was taken concurrently. */
    boolean insert(int version, Map<String, Object> settings, String state, String source, String reason, Integer revertOf,
                   UUID createdBy, Instant now, Instant appliedAt) {
        return jdbc.update("""
                        insert into ops_setting (version, settings, state, source, reason, revert_of, created_at, created_by, applied_at)
                        values (?, ?::jsonb, ?, ?, ?, ?, ?, ?, ?) on conflict (version) do nothing""",
                version, Json.write(settings), state, source, reason, revertOf, ts(now), createdBy, ts(appliedAt)) == 1;
    }

    /** Every APPLIED/INSTALLED version older than {@code version} becomes SUPERSEDED (adopted migration settings). */
    void supersedeBefore(int version) {
        jdbc.update("update ops_setting set state = 'SUPERSEDED' where version < ? and state in ('APPLIED', 'INSTALLED')", version);
    }

    void linkJob(int version, UUID jobId) {
        jdbc.update("update ops_setting set job_id = ? where version = ?", jobId, version);
    }

    /** Ends an APPLYING version; for APPLIED every older APPLIED/INSTALLED version becomes SUPERSEDED. */
    boolean finish(int version, String state, String errorCode, Instant now) {
        int n = jdbc.update("""
                update ops_setting set state = ?, error_code = ?, applied_at = case when ? = 'APPLIED' then ? else applied_at end
                where version = ? and state = 'APPLYING'""", state, errorCode, state, ts(now), version);
        if (n == 1 && APPLIED.equals(state)) {
            jdbc.update("update ops_setting set state = 'SUPERSEDED' where version < ? and state in ('APPLIED', 'INSTALLED')",
                    version);
        }
        return n == 1;
    }

    private static Instant instant(Timestamp t) {
        return t == null ? null : t.toInstant();
    }

    private static Timestamp ts(Instant i) {
        return i == null ? null : Timestamp.from(i);
    }
}
