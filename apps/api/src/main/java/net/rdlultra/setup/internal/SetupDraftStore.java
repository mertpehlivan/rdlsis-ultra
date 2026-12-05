package net.rdlultra.setup.internal;

import net.rdlultra.shared.json.Json;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

import java.sql.Timestamp;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

/**
 * JDBC access to {@code setup_draft} (V29, one row while the wizard runs) and the post-completion columns of
 * {@code setup_state} (finish ticket hash, summary, first backup / config job).
 */
@Repository
class SetupDraftStore {

    private final JdbcTemplate jdbc;

    SetupDraftStore(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    /** {@code secrets} = KEK-sealed JSON (purpose setup-draft), never returned. */
    record Draft(int step, Map<String, Object> data, byte[] secrets, List<String> skipped, Map<String, Object> checks) {
        static Draft empty() {
            return new Draft(0, new LinkedHashMap<>(), null, new ArrayList<>(), new LinkedHashMap<>());
        }
    }

    @SuppressWarnings("unchecked")
    Draft load() {
        return jdbc.query("select step, data::text, secrets, skipped::text, checks::text from setup_draft where id = 1",
                        (rs, i) -> new Draft(rs.getInt(1), new LinkedHashMap<>(Json.read(rs.getString(2), Map.class)),
                                rs.getBytes(3), new ArrayList<>(Json.read(rs.getString(4), List.class)),
                                new LinkedHashMap<>(Json.read(rs.getString(5), Map.class))))
                .stream().findFirst().orElseGet(Draft::empty);
    }

    void save(Draft d, Instant now) {
        jdbc.update("""
                        insert into setup_draft (id, step, data, secrets, skipped, checks, updated_at)
                        values (1, ?, ?::jsonb, ?, ?::jsonb, ?::jsonb, ?)
                        on conflict (id) do update set step = excluded.step, data = excluded.data, secrets = excluded.secrets,
                          skipped = excluded.skipped, checks = excluded.checks, updated_at = excluded.updated_at""",
                d.step(), Json.write(d.data()), d.secrets(), Json.write(d.skipped()), Json.write(d.checks()), Timestamp.from(now));
    }

    void delete() {
        jdbc.update("delete from setup_draft");
    }

    // ------------------------------------------------------------------ after completion (setup_state)

    void saveFinish(String ticketHash, Instant expiresAt, Map<String, Object> summary, UUID configJob) {
        jdbc.update("""
                        update setup_state set finish_ticket_hash = ?, finish_ticket_expires_at = ?, summary = ?::jsonb,
                               config_job = ? where id = 1""",
                ticketHash, Timestamp.from(expiresAt), Json.write(summary), configJob);
    }

    record Finish(String ticketHash, Instant expiresAt, Map<String, Object> summary, UUID firstBackupJob, UUID configJob) {
    }

    @SuppressWarnings("unchecked")
    Optional<Finish> finish() {
        return jdbc.query("""
                        select finish_ticket_hash, finish_ticket_expires_at, summary::text, first_backup_job, config_job
                        from setup_state where id = 1 and completed_at is not null""",
                (rs, i) -> new Finish(rs.getString(1),
                        rs.getTimestamp(2) == null ? null : rs.getTimestamp(2).toInstant(),
                        rs.getString(3) == null ? new LinkedHashMap<>() : new LinkedHashMap<>(Json.read(rs.getString(3), Map.class)),
                        rs.getObject(4, UUID.class), rs.getObject(5, UUID.class))).stream().findFirst();
    }

    void saveSummary(Map<String, Object> summary) {
        jdbc.update("update setup_state set summary = ?::jsonb where id = 1", Json.write(summary));
    }

    /** Locks the state row and tells whether the first backup was not started yet. */
    boolean lockFirstBackupFree() {
        List<Boolean> r = jdbc.query("select first_backup_job is null from setup_state where id = 1 for update",
                (rs, i) -> rs.getBoolean(1));
        return !r.isEmpty() && r.getFirst();
    }

    void setFirstBackup(UUID job) {
        jdbc.update("update setup_state set first_backup_job = ? where id = 1", job);
    }
}
