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
import java.util.Set;
import java.util.UUID;

/** JDBC access to {@code ops_import_session} and {@code ops_import_code_map} (V32, O9). */
@Repository
class ImportStore {

    /** Job columns a session points to. */
    static final Set<String> JOB_COLUMNS = Set.of("test_job", "snapshot_job", "plan_job", "approval_job", "migrate_job",
            "cleanup_job");

    record Decision(String domain, String value, String code, boolean skip) {
    }

    private final JdbcTemplate jdbc;

    ImportStore(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    void insert(UUID id, UUID by, Map<String, Object> source, Map<String, Object> options, byte[] sealed, Instant now) {
        jdbc.update("""
                insert into ops_import_session (id, created_at, created_by, updated_at, source, options, secret_sealed)
                values (?, ?, ?, ?, ?::jsonb, ?::jsonb, ?)""", id, ts(now), by, ts(now), Json.write(source), Json.write(options), sealed);
    }

    Optional<Map<String, Object>> open() {
        return jdbc.queryForList("select * from ops_import_session where closed_at is null").stream().findFirst();
    }

    Optional<Map<String, Object>> row(UUID id) {
        return jdbc.queryForList("select * from ops_import_session where id = ?", id).stream().findFirst();
    }

    Map<String, Object> requireRow(UUID id) {
        return row(id).orElseThrow(() -> new DomainException.NotFound("ImportSession", id));
    }

    /** Closed sessions, newest first (id, state CLOSED, created, closed, who). */
    List<Map<String, Object>> history(int limit) {
        return jdbc.queryForList("""
                select s.id, s.created_at, u.display_name as created_by_name, s.closed_at, s.close_reason
                from ops_import_session s left join user_account u on u.id = s.created_by
                where s.closed_at is not null order by s.created_at desc limit ?""", limit);
    }

    String displayName(UUID user) {
        return user == null ? null : jdbc.queryForList("select display_name from user_account where id = ?", String.class, user)
                .stream().findFirst().orElse(null);
    }

    void setJob(UUID id, String column, UUID job, Instant now) {
        if (!JOB_COLUMNS.contains(column)) {
            throw new IllegalArgumentException(column);
        }
        jdbc.update("update ops_import_session set " + column + " = ?, updated_at = ? where id = ?", job, ts(now), id);
    }

    void setPlan(UUID id, UUID job, int codeMapVersion, Instant now) {
        jdbc.update("update ops_import_session set plan_job = ?, plan_code_map_version = ?, updated_at = ? where id = ?",
                job, codeMapVersion, ts(now), id);
    }

    void setMigrate(UUID id, UUID job, boolean attempt, Instant now) {
        jdbc.update("""
                update ops_import_session set migrate_job = ?, migrate_attempts = migrate_attempts + ?, updated_at = ?
                where id = ?""", job, attempt ? 1 : 0, ts(now), id);
    }

    void updateSource(UUID id, Map<String, Object> source, byte[] sealed, Instant now) {
        jdbc.update("update ops_import_session set source = ?::jsonb, secret_sealed = ?, updated_at = ? where id = ?",
                Json.write(source), sealed, ts(now), id);
    }

    void setSecret(UUID id, byte[] sealed, Instant now) {
        jdbc.update("update ops_import_session set secret_sealed = ?, updated_at = ? where id = ?", sealed, ts(now), id);
    }

    byte[] secret(UUID id) {
        return jdbc.queryForList("select secret_sealed from ops_import_session where id = ?", byte[].class, id).stream()
                .filter(java.util.Objects::nonNull).findFirst().orElse(null);
    }

    void markSettings(UUID id, boolean smtp, boolean maw, Instant now) {
        jdbc.update("""
                update ops_import_session set smtp_applied_at = case when ? then ? else smtp_applied_at end,
                  maw_applied_at = case when ? then ? else maw_applied_at end, updated_at = ? where id = ?""",
                smtp, ts(now), maw, ts(now), ts(now), id);
    }

    /** Ends the session and crypto-shreds its snapshot (the key goes with secret_sealed). */
    boolean close(UUID id, UUID by, String reason, Instant now) {
        return jdbc.update("""
                update ops_import_session set closed_at = ?, closed_by = ?, close_reason = ?, secret_sealed = null, updated_at = ?
                where id = ? and closed_at is null""", ts(now), by, reason, ts(now), id) == 1;
    }

    // ------------------------------------------------------------------ code map

    List<Map<String, Object>> codeMap(UUID session) {
        return jdbc.queryForList("""
                select domain, value, code, skip, decided_at from ops_import_code_map where session_id = ? order by domain, value""",
                session);
    }

    /** Agent/tool shape: [{domain, value, code|null, skip}]. */
    List<Map<String, Object>> codeMapForTool(UUID session) {
        return codeMap(session).stream().map(r -> {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("domain", r.get("domain"));
            m.put("value", r.get("value"));
            m.put("code", r.get("code"));
            m.put("skip", Boolean.TRUE.equals(r.get("skip")));
            return m;
        }).toList();
    }

    /** Upserts decisions (a decision without code and without skip removes it) and bumps the code map version. */
    int saveDecisions(UUID session, List<Decision> decisions, UUID by, Instant now) {
        int changed = 0;
        for (Decision d : decisions) {
            if (d.code() == null && !d.skip()) {
                changed += jdbc.update("delete from ops_import_code_map where session_id = ? and domain = ? and value = ?",
                        session, d.domain(), d.value());
                continue;
            }
            changed += jdbc.update("""
                    insert into ops_import_code_map (session_id, domain, value, code, skip, decided_by, decided_at)
                    values (?, ?, ?, ?, ?, ?, ?)
                    on conflict (session_id, domain, value) do update set code = excluded.code, skip = excluded.skip,
                      decided_by = excluded.decided_by, decided_at = excluded.decided_at
                    where ops_import_code_map.code is distinct from excluded.code or ops_import_code_map.skip <> excluded.skip""",
                    session, d.domain(), d.value(), d.code(), d.skip(), by, ts(now));
        }
        if (changed > 0) {
            jdbc.update("update ops_import_session set code_map_version = code_map_version + 1, updated_at = ? where id = ?",
                    ts(now), session);
        }
        return changed;
    }

    // ------------------------------------------------------------------ Ultra target state (preflight, report)

    Long count(String sql, Object... args) {
        return jdbc.queryForObject(sql, Long.class, args);
    }

    List<Map<String, Object>> rows(String sql, Object... args) {
        return jdbc.queryForList(sql, args);
    }

    boolean toolSchema() {
        Long n = jdbc.queryForObject("select count(*) from information_schema.tables where table_schema = 'migrate_rdlsis' "
                + "and table_name in ('run', 'issue', 'migration_map')", Long.class);
        return n != null && n == 3;
    }

    static Timestamp ts(Instant i) {
        return i == null ? null : Timestamp.from(i);
    }
}
