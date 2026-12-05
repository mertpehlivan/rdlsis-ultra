package net.rdlultra.ops.internal;

import net.rdlultra.shared.json.Json;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

import java.sql.Time;
import java.sql.Timestamp;
import java.time.Instant;
import java.time.LocalTime;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

/** JDBC access to {@code ops_update_settings}, {@code ops_update_schedule} and the update views of {@code ops_job} (V28). */
@Repository
class UpdateStore {

    private final JdbcTemplate jdbc;

    UpdateStore(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    record Settings(String channel, boolean autoUpdate, int windowDay, LocalTime windowStart, int windowMinutes,
                    String timeZone, Instant lastCheckAt, String lastCheckError, String latestVersion,
                    Boolean latestEligible, String notifiedVersion, Instant updatedAt, String updatedByName) {
    }

    Settings settings() {
        return jdbc.query("""
                        select s.channel, s.auto_update, s.window_day, s.window_start, s.window_minutes, s.time_zone,
                               s.last_check_at, s.last_check_error, s.latest_version, s.latest_eligible, s.notified_version,
                               s.updated_at, u.display_name
                        from ops_update_settings s left join user_account u on u.id = s.updated_by where s.id = 1""",
                (rs, i) -> new Settings(rs.getString(1), rs.getBoolean(2), rs.getInt(3), rs.getTime(4).toLocalTime(),
                        rs.getInt(5), rs.getString(6), instant(rs.getTimestamp(7)), rs.getString(8), rs.getString(9),
                        (Boolean) rs.getObject(10), rs.getString(11), instant(rs.getTimestamp(12)), rs.getString(13)))
                .stream().findFirst()
                .orElse(new Settings("stable", false, 7, LocalTime.of(3, 0), 120, "Europe/Istanbul", null, null, null,
                        null, null, Instant.EPOCH, null));
    }

    void saveSettings(String channel, boolean autoUpdate, int windowDay, LocalTime windowStart, int windowMinutes,
                      String timeZone, UUID by, Instant now) {
        jdbc.update("""
                        update ops_update_settings set channel = ?, auto_update = ?, window_day = ?, window_start = ?,
                               window_minutes = ?, time_zone = ?, updated_by = ?, updated_at = ?
                        where id = 1""", channel, autoUpdate, windowDay, Time.valueOf(windowStart), windowMinutes,
                timeZone, by, ts(now));
    }

    void saveCheck(Instant at, String error, String latestVersion, Boolean latestEligible) {
        jdbc.update("""
                update ops_update_settings set last_check_at = ?, last_check_error = ?, latest_version = ?, latest_eligible = ?
                where id = 1""", ts(at), error, latestVersion, latestEligible);
    }

    /** The latest installable release as seen now (after an update or rollback changed the installed version). */
    void saveLatest(String latestVersion, Boolean latestEligible) {
        jdbc.update("update ops_update_settings set latest_version = ?, latest_eligible = ? where id = 1", latestVersion, latestEligible);
    }

    /** Claims the "update available" notification for a release once; false when it was already sent. */
    boolean claimNotified(String version) {
        return jdbc.update("""
                update ops_update_settings set notified_version = ? where id = 1 and notified_version is distinct from ?""",
                version, version) == 1;
    }

    // ------------------------------------------------------------------ schedule

    void insertSchedule(UUID id, String version, Instant start, Instant end, String reason, UUID by, Instant now) {
        jdbc.update("""
                        insert into ops_update_schedule (id, version, window_start, window_end, state, reason, requested_by,
                                                         requested_at, updated_at)
                        values (?, ?, ?, ?, 'SCHEDULED', ?, ?, ?, ?)""",
                id, version, ts(start), ts(end), reason, by, ts(now), ts(now));
    }

    private static final String SCHEDULE = """
            select s.id, s.version, s.window_start, s.window_end, s.state, s.reason, s.requested_by, u.display_name as requested_by_name,
                   s.requested_at, s.cancelled_by, c.display_name as cancelled_by_name, s.cancelled_at, s.cancel_reason, s.job_id
            from ops_update_schedule s
            left join user_account u on u.id = s.requested_by
            left join user_account c on c.id = s.cancelled_by
            """;

    Optional<Map<String, Object>> pending() {
        return jdbc.queryForList(SCHEDULE + " where s.state = 'SCHEDULED'").stream().findFirst().map(UpdateStore::shape);
    }

    Optional<Map<String, Object>> schedule(UUID id) {
        return jdbc.queryForList(SCHEDULE + " where s.id = ?", id).stream().findFirst().map(UpdateStore::shape);
    }

    List<Map<String, Object>> schedules(int limit) {
        return jdbc.queryForList(SCHEDULE + " order by s.requested_at desc limit ?", limit).stream().map(UpdateStore::shape).toList();
    }

    /** SCHEDULED → CANCELLED; false when it is no longer waiting. */
    boolean cancel(UUID id, UUID by, String reason, Instant now) {
        return jdbc.update("""
                update ops_update_schedule set state = 'CANCELLED', cancelled_by = ?, cancelled_at = ?, cancel_reason = ?,
                       updated_at = ?
                where id = ? and state = 'SCHEDULED'""", by, ts(now), reason, ts(now), id) == 1;
    }

    /** SCHEDULED → STARTED (with the ops job) or MISSED; false when another replica got there first. */
    boolean close(UUID id, String state, UUID jobId, Instant now) {
        return jdbc.update("""
                update ops_update_schedule set state = ?, job_id = ?, updated_at = ? where id = ? and state = 'SCHEDULED'""",
                state, jobId, ts(now), id) == 1;
    }

    // ------------------------------------------------------------------ ops_job views

    /** update.run / update.rollback records, newest first. */
    List<Map<String, Object>> history(int limit) {
        return jdbc.queryForList("""
                        select j.id, j.op_type, j.params::text as params_json, j.state, j.origin, j.reason, j.requested_at,
                               j.started_at, j.finished_at, j.error_code, j.result::text as result_json, j.artifact is not null as has_artifact,
                               u.display_name as requested_by_name, a.display_name as approved_by_name, j.approval_mode
                        from ops_job j
                        left join user_account u on u.id = j.requested_by
                        left join user_account a on a.id = j.approved_by
                        where j.op_type in ('update.run', 'update.rollback')
                        order by j.requested_at desc limit ?""", limit).stream().map(r -> {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("id", r.get("id"));
            m.put("type", r.get("op_type"));
            m.put("params", r.get("params_json") == null ? Map.of() : Json.read(r.get("params_json").toString(), Map.class));
            m.put("state", r.get("state"));
            m.put("origin", r.get("origin"));
            m.put("reason", r.get("reason"));
            m.put("requestedAt", BackupStore.instant(r.get("requested_at")));
            m.put("startedAt", BackupStore.instant(r.get("started_at")));
            m.put("finishedAt", BackupStore.instant(r.get("finished_at")));
            m.put("errorCode", r.get("error_code"));
            m.put("result", r.get("result_json") == null ? null : Json.read(r.get("result_json").toString(), Map.class));
            m.put("hasArtifact", r.get("has_artifact"));
            m.put("requestedByName", r.get("requested_by_name"));
            m.put("approvedByName", r.get("approved_by_name"));
            m.put("approvalMode", r.get("approval_mode"));
            return m;
        }).toList();
    }

    /** True while an update or rollback is waiting for approval, being submitted or held by the agent. */
    boolean updateOpen() {
        Long n = jdbc.queryForObject("""
                select count(*) from ops_job where op_type in ('update.run', 'update.rollback')
                  and state in ('PENDING_APPROVAL', 'SUBMITTING', 'QUEUED', 'RUNNING')""", Long.class);
        return n != null && n > 0;
    }

    /** True when an automatic (system) update to this version was already attempted: never retried automatically. */
    boolean autoAttempted(String version) {
        Long n = jdbc.queryForObject("""
                select count(*) from ops_job where op_type = 'update.run' and origin = 'schedule' and requested_by is null
                  and params->>'version' = ?""", Long.class, version);
        return n != null && n > 0;
    }

    private static Map<String, Object> shape(Map<String, Object> r) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("id", r.get("id"));
        m.put("version", r.get("version"));
        m.put("windowStart", BackupStore.instant(r.get("window_start")));
        m.put("windowEnd", BackupStore.instant(r.get("window_end")));
        m.put("state", r.get("state"));
        m.put("reason", r.get("reason"));
        m.put("requestedBy", r.get("requested_by"));
        m.put("requestedByName", r.get("requested_by_name"));
        m.put("requestedAt", BackupStore.instant(r.get("requested_at")));
        m.put("cancelledByName", r.get("cancelled_by_name"));
        m.put("cancelledAt", BackupStore.instant(r.get("cancelled_at")));
        m.put("cancelReason", r.get("cancel_reason"));
        m.put("jobId", r.get("job_id"));
        return m;
    }

    private static Instant instant(Timestamp t) {
        return t == null ? null : t.toInstant();
    }

    private static Timestamp ts(Instant i) {
        return i == null ? null : Timestamp.from(i);
    }
}
