package net.rdlultra.ops.internal;

import net.rdlultra.shared.domain.DomainException;
import net.rdlultra.shared.json.Json;
import net.rdlultra.shared.json.Rows;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

import java.sql.Timestamp;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

/** JDBC access to {@code ops_job} and {@code ops_policy} (V24). */
@Repository
class OpsStore {

    /** Agent job states (agent-protocol §4). */
    static final Set<String> AGENT_STATES = Set.of("QUEUED", "RUNNING", "SUCCEEDED", "FAILED", "CANCELLED", "ROLLED_BACK");
    static final Set<String> TERMINAL = Set.of("SUCCEEDED", "FAILED", "CANCELLED", "ROLLED_BACK", "REJECTED", "EXPIRED",
            "WITHDRAWN", "SUBMIT_FAILED");

    private static final String VIEW = """
            select j.id, j.op_type as type, j.params::text as params_json, j.reason, j.state, j.four_eyes, j.approval_mode,
                   j.requested_by, ru.display_name as requested_by_name, j.requested_at,
                   j.approved_by, au.display_name as approved_by_name,
                   j.decided_by, du.display_name as decided_by_name, j.decided_at, j.decision_note, j.expires_at,
                   j.agent_job_id, j.error_code, j.error_detail, j.phase, j.result::text as result_json, j.artifact::text as artifact_json,
                   j.cancel_requested_by, j.cancel_requested_at, j.submitted_at, j.started_at, j.finished_at, j.updated_at,
                   j.origin
            from ops_job j
            left join user_account ru on ru.id = j.requested_by
            left join user_account au on au.id = j.approved_by
            left join user_account du on du.id = j.decided_by
            """;

    private final JdbcTemplate jdbc;

    OpsStore(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    /** {@code origin}: user, schedule (system job of the API's scheduler, no requester) or adopted (V27). */
    record NewJob(UUID id, String type, Map<String, Object> params, String reason, UUID requestedBy, Instant requestedAt,
                  String state, boolean fourEyes, String approvalMode, UUID approvedBy, Instant expiresAt, String origin) {
        NewJob(UUID id, String type, Map<String, Object> params, String reason, UUID requestedBy, Instant requestedAt,
               String state, boolean fourEyes, String approvalMode, UUID approvedBy, Instant expiresAt) {
            this(id, type, params, reason, requestedBy, requestedAt, state, fourEyes, approvalMode, approvedBy, expiresAt, "user");
        }
    }

    void insert(NewJob j) {
        jdbc.update("""
                        insert into ops_job (id, op_type, params, reason, requested_by, requested_at, state, four_eyes,
                                             approval_mode, approved_by, decided_by, decided_at, expires_at, updated_at, origin)
                        values (?, ?, ?::jsonb, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)""",
                j.id(), j.type(), Json.write(j.params()), j.reason(), j.requestedBy(), ts(j.requestedAt()), j.state(),
                j.fourEyes(), j.approvalMode(), j.approvedBy(), "single".equals(j.approvalMode()) ? j.approvedBy() : null,
                "single".equals(j.approvalMode()) ? ts(j.requestedAt()) : null, ts(j.expiresAt()), ts(j.requestedAt()),
                j.origin());
    }

    /**
     * A job the agent ran that this database has no record of (a restore replaced the database it was recorded in):
     * re-recorded with its agent state; users that no longer exist in the restored database stay null.
     */
    boolean insertAdopted(UUID id, String type, String paramsJson, String reason, UUID requestedBy, UUID approvedBy,
                          String approvalMode, Instant requestedAt, String agentJobId, String state, Instant now) {
        return jdbc.update("""
                        insert into ops_job (id, op_type, params, reason, requested_by, requested_at, state, four_eyes,
                                             approval_mode, approved_by, agent_job_id, submitted_at, updated_at, origin)
                        select ?, ?, ?::jsonb, ?, (select id from user_account where id = ?), ?, ?, ?,
                               case when (select id from user_account where id = ?) is null then null else ? end,
                               (select id from user_account where id = ?), ?, ?, ?, 'adopted'
                        where not exists (select 1 from ops_job where id = ? or agent_job_id = ?)""",
                id, type, paramsJson, reason, requestedBy, ts(requestedAt), "QUEUED", OpsRules.FOUR_EYES_TYPES.contains(type),
                approvedBy, approvalMode, approvedBy, agentJobId, ts(requestedAt), ts(now), id, agentJobId) == 1;
    }

    boolean exists(UUID id) {
        Long n = jdbc.queryForObject("select count(*) from ops_job where id = ?", Long.class, id);
        return n != null && n > 0;
    }

    /** Raw row (snake_case columns) for service logic. */
    Optional<Map<String, Object>> row(UUID id) {
        return jdbc.queryForList("select * from ops_job where id = ?", id).stream().findFirst();
    }

    /** Jobs of a type whose top-level parameter has the given value, newest first (config.apply by settingsVersion). */
    List<UUID> idsByParam(String type, String param, String value) {
        return jdbc.queryForList("select id from ops_job where op_type = ? and params->>? = ? order by requested_at desc",
                UUID.class, type, param, value);
    }

    Map<String, Object> requireRow(UUID id) {
        return row(id).orElseThrow(() -> new DomainException.NotFound("OpsJob", id));
    }

    /** API view (camelCase, ISO instants, parsed JSON). */
    Optional<Map<String, Object>> view(UUID id) {
        return jdbc.queryForList(VIEW + " where j.id = ?", id).stream().map(OpsStore::shape).findFirst();
    }

    Map<String, Object> requireView(UUID id) {
        return view(id).orElseThrow(() -> new DomainException.NotFound("OpsJob", id));
    }

    List<Map<String, Object>> list(String state, String type, boolean approvalsOnly, int page, int size) {
        StringBuilder where = new StringBuilder(" where true");
        List<Object> args = new ArrayList<>();
        if (state != null && !state.isBlank()) {
            where.append(" and j.state = ?");
            args.add(state);
        }
        if (type != null && !type.isBlank()) {
            where.append(" and j.op_type = ?");
            args.add(type);
        }
        if (approvalsOnly) {
            where.append(" and j.four_eyes");
        }
        args.add(size);
        args.add(page * size);
        return jdbc.queryForList(VIEW + where + " order by j.requested_at desc, j.id desc limit ? offset ?", args.toArray())
                .stream().map(OpsStore::shape).toList();
    }

    long count(String state, String type, boolean approvalsOnly) {
        StringBuilder where = new StringBuilder(" where true");
        List<Object> args = new ArrayList<>();
        if (state != null && !state.isBlank()) {
            where.append(" and state = ?");
            args.add(state);
        }
        if (type != null && !type.isBlank()) {
            where.append(" and op_type = ?");
            args.add(type);
        }
        if (approvalsOnly) {
            where.append(" and four_eyes");
        }
        Long n = jdbc.queryForObject("select count(*) from ops_job" + where, Long.class, args.toArray());
        return n == null ? 0 : n;
    }

    long countState(String state) {
        Long n = jdbc.queryForObject("select count(*) from ops_job where state = ?", Long.class, state);
        return n == null ? 0 : n;
    }

    // ------------------------------------------------------------------ transitions

    void markSubmitted(UUID id, String agentJobId, String state, Instant now) {
        jdbc.update("""
                update ops_job set agent_job_id = ?, state = ?, submitted_at = ?, updated_at = ?
                where id = ? and state = 'SUBMITTING'""", agentJobId, AGENT_STATES.contains(state) ? state : "QUEUED",
                ts(now), ts(now), id);
    }

    /** {@code phase}: plan phase of a not-implemented operation (null otherwise). */
    void markSubmitFailed(UUID id, String code, String detail, String phase, Instant now) {
        jdbc.update("""
                update ops_job set state = 'SUBMIT_FAILED', error_code = ?, error_detail = ?, phase = ?, finished_at = ?,
                                   updated_at = ?
                where id = ? and state = 'SUBMITTING'""", code, cap(detail), phase, ts(now), ts(now), id);
    }

    /**
     * Display names of the user accounts behind opaque actor references ({@code user:<uuid>}, agent-protocol §4).
     * Other references (break-glass {@code cli:<user>}, malformed values) are not in the result.
     */
    Map<String, String> displayNames(java.util.Collection<String> actorRefs) {
        Map<UUID, String> ids = new LinkedHashMap<>();
        for (String ref : actorRefs) {
            UUID u = userOf(ref);
            if (u != null) {
                ids.put(u, ref);
            }
        }
        Map<String, String> out = new LinkedHashMap<>();
        if (ids.isEmpty()) {
            return out;
        }
        String in = String.join(",", java.util.Collections.nCopies(ids.size(), "?"));
        jdbc.query("select id, display_name from user_account where id in (" + in + ")",
                rs -> {
                    out.put(ids.get(rs.getObject(1, UUID.class)), rs.getString(2));
                }, ids.keySet().toArray());
        return out;
    }

    static UUID userOf(String actorRef) {
        if (actorRef == null || !actorRef.startsWith("user:")) {
            return null;
        }
        try {
            return UUID.fromString(actorRef.substring(5));
        } catch (IllegalArgumentException e) {
            return null;
        }
    }

    /** Mirrors the agent's job (state, timestamps, error, result, artifact). Returns rows changed (0 once terminal). */
    int mirror(UUID id, String state, Instant startedAt, Instant finishedAt, String errorCode, String errorDetail,
               String resultJson, String artifactJson, Instant now) {
        return jdbc.update("""
                        update ops_job set state = ?, started_at = coalesce(?, started_at), finished_at = ?, error_code = ?,
                               error_detail = ?, result = ?::jsonb, artifact = ?::jsonb, updated_at = ?
                        where id = ? and state in ('SUBMITTING', 'QUEUED', 'RUNNING')
                          and (state <> ? or finished_at is distinct from ? or started_at is null)""",
                state, ts(startedAt), ts(finishedAt), errorCode, cap(errorDetail), resultJson, artifactJson, ts(now), id,
                state, ts(finishedAt));
    }

    /** Marks the finished notification as published; true exactly once per job. */
    boolean claimNotification(UUID id, Instant now) {
        return jdbc.update("update ops_job set notified_at = ? where id = ? and notified_at is null", ts(now), id) == 1;
    }

    void markCancelRequested(UUID id, UUID by, Instant now) {
        jdbc.update("update ops_job set cancel_requested_by = ?, cancel_requested_at = ?, updated_at = ? where id = ?",
                by, ts(now), ts(now), id);
    }

    /** PENDING_APPROVAL → APPROVED (state SUBMITTING); false when somebody else decided first or it expired. */
    boolean approve(UUID id, UUID approver, String note, Instant now) {
        return jdbc.update("""
                update ops_job set state = 'SUBMITTING', approval_mode = 'four-eyes', approved_by = ?, decided_by = ?,
                       decided_at = ?, decision_note = ?, updated_at = ?
                where id = ? and state = 'PENDING_APPROVAL' and expires_at > ? and requested_by <> ?""",
                approver, approver, ts(now), note, ts(now), id, ts(now), approver) == 1;
    }

    /** PENDING_APPROVAL → REJECTED / WITHDRAWN / EXPIRED. */
    boolean close(UUID id, String state, UUID by, String note, Instant now) {
        return jdbc.update("""
                update ops_job set state = ?, decided_by = ?, decided_at = ?, decision_note = ?, finished_at = ?, updated_at = ?,
                       secret_sealed = null
                where id = ? and state = 'PENDING_APPROVAL'""", state, by, ts(now), note, ts(now), ts(now), id) == 1;
    }

    /** Id of an open job of the type (pending, submitting, queued or running), else null. */
    UUID openOfType(String type) {
        return jdbc.queryForList("""
                select id from ops_job where op_type = ? and state in ('PENDING_APPROVAL', 'SUBMITTING', 'QUEUED', 'RUNNING')
                order by requested_at desc limit 1""", UUID.class, type).stream().findFirst().orElse(null);
    }

    /** id, origin and requested_by of the job the agent knows by this id, else null. */
    Map<String, Object> byAgentJobId(String agentJobId) {
        return jdbc.queryForList("select id, origin, requested_by from ops_job where agent_job_id = ?", agentJobId).stream()
                .findFirst().orElse(null);
    }

    /** The sealed secret of a four-eyes request (migration.export passphrase) until it is submitted. */
    void setSecret(UUID id, byte[] sealed) {
        jdbc.update("update ops_job set secret_sealed = ? where id = ?", sealed, id);
    }

    byte[] secret(UUID id) {
        return jdbc.queryForList("select secret_sealed from ops_job where id = ?", byte[].class, id).stream()
                .filter(java.util.Objects::nonNull).findFirst().orElse(null);
    }

    void clearSecret(UUID id) {
        jdbc.update("update ops_job set secret_sealed = null where id = ? and secret_sealed is not null", id);
    }

    List<UUID> dueForExpiry(Instant now) {
        return jdbc.queryForList("select id from ops_job where state = 'PENDING_APPROVAL' and expires_at <= ?", UUID.class,
                ts(now));
    }

    /** Jobs whose agent state may still change (and submissions interrupted before the agent answered). */
    List<Map<String, Object>> open() {
        return jdbc.queryForList("""
                select id, agent_job_id, state, submitted_at, updated_at from ops_job
                where state in ('SUBMITTING', 'QUEUED', 'RUNNING') order by requested_at limit 200""");
    }

    // ------------------------------------------------------------------ policy

    record Policy(boolean fourEyes, boolean heartbeatEnabled, Instant updatedAt, UUID updatedBy) {
    }

    Policy policy() {
        return jdbc.query("select four_eyes, heartbeat_enabled, updated_at, updated_by from ops_policy where id = 1",
                        (rs, i) -> new Policy(rs.getBoolean(1), rs.getBoolean(2), rs.getTimestamp(3).toInstant(),
                                rs.getObject(4, UUID.class)))
                .stream().findFirst().orElse(new Policy(true, true, Instant.EPOCH, null));
    }

    void savePolicy(boolean fourEyes, boolean heartbeat, UUID by, Instant now) {
        jdbc.update("""
                insert into ops_policy (id, four_eyes, heartbeat_enabled, updated_at, updated_by) values (1, ?, ?, ?, ?)
                on conflict (id) do update set four_eyes = excluded.four_eyes, heartbeat_enabled = excluded.heartbeat_enabled,
                  updated_at = excluded.updated_at, updated_by = excluded.updated_by""", fourEyes, heartbeat, ts(now), by);
    }

    // ------------------------------------------------------------------ helpers

    static Map<String, Object> shape(Map<String, Object> raw) {
        Map<String, Object> m = new LinkedHashMap<>();
        Rows.camel(raw).forEach((k, v) -> m.put(k, v instanceof Timestamp t ? t.toInstant() : v));
        return m;
    }

    static Timestamp ts(Instant i) {
        return i == null ? null : Timestamp.from(i);
    }

    static String cap(String s) {
        return s == null || s.length() <= 2000 ? s : s.substring(0, 2000);
    }
}
