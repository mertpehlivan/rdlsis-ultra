package net.rdlultra.ops.internal;

import net.rdlultra.access.AccessService;
import net.rdlultra.access.Permission;
import net.rdlultra.audit.AuditEntry;
import net.rdlultra.audit.AuditLog;
import net.rdlultra.ops.OpsEvents;
import net.rdlultra.people.ErasureLedger;
import net.rdlultra.shared.domain.DomainException;
import net.rdlultra.shared.domain.Ids;
import net.rdlultra.shared.json.Json;
import net.rdlultra.shared.security.CurrentUser;
import net.rdlultra.shared.security.UltraPrincipal;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.JsonNode;

import java.sql.Timestamp;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/**
 * Hardening audit (O7, kurulum-yonetimi §5.5 / §8): the agent job {@code hardening.audit} checks what the agent sees
 * (files, ports, containers, images, TLS, backups, keys, leftovers, clock, disk, version, host facts of
 * {@code ultra audit}); this service adds the checks over the API's own data (MFA of operators, MFA policy, setup token,
 * offsite copy, the administrator's acknowledgement that the KEK and its history are kept off the server, erasure
 * ledger copies, four-eyes policy), stores every run, and notifies operators of checks that newly fail.
 * <p>
 * Runs daily (scheduler, origin schedule), on demand from Sistem → Sertleştirme (origin user), and whenever the root
 * CLI ran {@code ultra audit} (origin cli; picked up from the agent's latest result). Results hold no secret values
 * and no personal data: counts, key ids, paths and durations only.
 */
@Service
class HardeningService {

    private static final Logger log = LoggerFactory.getLogger(HardeningService.class);
    static final String STATUS_PASS = "pass";
    static final String STATUS_WARN = "warn";
    static final String STATUS_FAIL = "fail";
    static final String STATUS_SKIP = "skip";
    /** Checks an administrator acknowledges (the system cannot verify them itself). */
    static final String KEK_OFFSITE = "kek_offsite";
    /** Erasure-ledger copies older than this are reported (they are pruned after 30 days). */
    static final Duration LEDGER_COPY_AGE = Duration.ofDays(30);
    /** Stored runs older than this are deleted. */
    static final Duration RUN_RETENTION = Duration.ofDays(400);

    private final AgentClient agent;
    private final OpsService ops;
    private final OpsStore jobs;
    private final BackupStore backups;
    private final JdbcTemplate jdbc;
    private final AccessService access;
    private final ErasureLedger ledger;
    private final AuditLog audit;
    private final ApplicationEventPublisher events;
    private final TransactionTemplate tx;
    private final Clock clock;
    private final boolean mfaRequired;

    HardeningService(AgentClient agent, OpsService ops, OpsStore jobs, BackupStore backups, JdbcTemplate jdbc,
                     AccessService access, ErasureLedger ledger, AuditLog audit, ApplicationEventPublisher events,
                     TransactionTemplate tx, Clock clock,
                     @Value("${app.security.require-mfa-for-privileged:true}") boolean mfaRequired) {
        this.agent = agent;
        this.ops = ops;
        this.jobs = jobs;
        this.backups = backups;
        this.jdbc = jdbc;
        this.access = access;
        this.ledger = ledger;
        this.audit = audit;
        this.events = events;
        this.tx = tx;
        this.clock = clock;
        this.mfaRequired = mfaRequired;
    }

    // ================================================================== panel

    /**
     * GET hardening: the latest run (agent checks as stored, API checks evaluated now), the last 30 runs' counts, the
     * retention leftovers the agent sees and the acknowledgement the KEK check asks for.
     */
    Map<String, Object> overview() {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("agentConfigured", agent.configured());
        JsonNode agentLatest = null;
        if (agent.configured()) {
            try {
                agentLatest = agent.get("/v1/hardening", Map.of());
                ingest(agentLatest);
            } catch (AgentException e) {
                m.put("agentError", Map.of("code", e.apiCode(), "message", String.valueOf(e.getMessage())));
            }
        }
        Map<String, Object> latest = latestRun();
        if (latest != null) {
            @SuppressWarnings("unchecked")
            List<Map<String, Object>> checks = (List<Map<String, Object>>) latest.get("checks");
            List<Map<String, Object>> merged = new ArrayList<>();
            for (Map<String, Object> c : checks) {
                if (!"api".equals(c.get("source"))) {
                    merged.add(c);
                }
            }
            merged.addAll(apiChecks(kekFacts(checks)));
            latest.put("checks", merged);
            latest.put("counts", counts(merged));
        }
        m.put("latest", latest);
        m.put("history", jdbc.queryForList("""
                select id, ran_at as "ranAt", origin, counts::text as counts_json, new_failures::text as new_failures_json
                from ops_hardening_run order by ran_at desc limit 30""").stream().map(r -> {
            Map<String, Object> h = new LinkedHashMap<>();
            h.put("id", r.get("id"));
            h.put("ranAt", instant(r.get("ranAt")));
            h.put("origin", r.get("origin"));
            h.put("counts", Json.read(String.valueOf(r.get("counts_json")), Map.class));
            h.put("newFailures", Json.read(String.valueOf(r.get("new_failures_json")), List.class));
            return h;
        }).toList());
        if (agentLatest != null) {
            m.put("leftovers", Json.read(Json.write(agentLatest.path("leftovers")), Object.class));
            m.put("prune", agentLatest.path("result").isObject()
                    ? Json.read(Json.write(agentLatest.path("result").path("prune")), Object.class) : null);
            m.put("hostFactsAt", agentLatest.path("result").path("hostFactsAt").isString()
                    ? agentLatest.path("result").path("hostFactsAt").asString() : null);
        }
        m.put("running", jobs.openOfType("hardening.audit"));
        m.put("acknowledgements", jdbc.queryForList("""
                select a.check_id as "checkId", a.subject, a.acknowledged_at as "acknowledgedAt", a.note,
                       u.display_name as "acknowledgedByName"
                from ops_hardening_ack a left join user_account u on u.id = a.acknowledged_by
                order by a.acknowledged_at desc limit 20""").stream().map(r -> {
            Map<String, Object> a = new LinkedHashMap<>(r);
            a.put("acknowledgedAt", instant(r.get("acknowledgedAt")));
            return a;
        }).toList());
        return m;
    }

    /** POST hardening/run: starts the agent job (results are stored when GET hardening or the scheduler sees them). */
    Map<String, Object> run(String reason) {
        String r = OpsRules.reason(reason, false);
        return ops.submitNew("hardening.audit", Map.of(), r, "ops.hardening.requested");
    }

    /**
     * POST hardening/acknowledge {check: kek_offsite}: the administrator confirms that the current KEK and its history
     * are kept off the server (password manager / safe). Pinned to the current kid and history digest, so a rotation
     * asks again. MFA-verified session.
     */
    Map<String, Object> acknowledge(String check, String note) {
        UltraPrincipal me = CurrentUser.require();
        if (mfaRequired && !me.mfaVerified()) {
            throw new DomainException.Forbidden("mfa_required", "The acknowledgement needs an MFA-verified session");
        }
        if (!KEK_OFFSITE.equals(check)) {
            throw new DomainException.Invalid("not_acknowledgeable", "Only kek_offsite is acknowledged by an administrator");
        }
        String n = note == null || note.isBlank() ? null : note.strip();
        if (n != null && n.length() > 1000) {
            throw new DomainException.Invalid("note_too_long", "The note is longer than 1000 characters");
        }
        Map<String, Object> latest = latestRun();
        @SuppressWarnings("unchecked")
        String subject = kekSubject(kekFacts(latest == null ? List.of() : (List<Map<String, Object>>) latest.get("checks")));
        if (subject == null) {
            throw new DomainException.Conflict("hardening_not_run",
                    "Run the hardening audit first: the acknowledgement is tied to the current KEK it reports");
        }
        Instant now = clock.instant();
        tx.executeWithoutResult(s -> {
            jdbc.update("""
                    insert into ops_hardening_ack (check_id, subject, acknowledged_by, acknowledged_at, note)
                    values (?, ?, ?, ?, ?)
                    on conflict (check_id, subject) do update set acknowledged_by = excluded.acknowledged_by,
                        acknowledged_at = excluded.acknowledged_at, note = excluded.note""",
                    check, subject, me.userId(), Timestamp.from(now), n);
            audit.record(AuditEntry.of("ops.hardening.acknowledged", "HardeningCheck", check)
                    .withChanges(Map.of("check", check, "subject", subject)).withReason(n));
        });
        return overview();
    }

    // ================================================================== scheduler

    /** Daily audit (system job); skipped while another audit is open. */
    void scheduledRun() {
        if (!agent.configured() || jobs.openOfType("hardening.audit") != null) {
            return;
        }
        ops.submitSystem("hardening.audit", Map.of(), "daily hardening audit", "ops.hardening.scheduled");
    }

    /** Picks up a finished audit of the agent (panel, schedule or `ultra audit`) that is not stored yet. */
    void poll() {
        if (!agent.configured()) {
            return;
        }
        try {
            ingest(agent.get("/v1/hardening", Map.of()));
        } catch (AgentException e) {
            log.debug("hardening poll: agent unavailable ({})", e.apiCode());
        }
        jdbc.update("delete from ops_hardening_run where ran_at < ?", Timestamp.from(clock.instant().minus(RUN_RETENTION)));
    }

    /**
     * Stores the agent's latest result once (keyed by its job id) together with the API checks, and notifies the
     * checks that fail now but did not fail in the previous stored run.
     *
     * @return true when a new run was stored
     */
    @SuppressWarnings("unchecked")
    synchronized boolean ingest(JsonNode latest) {
        JsonNode res = latest == null ? null : latest.path("result");
        if (res == null || !res.isObject()) {
            return false;
        }
        String agentJobId = OpsService.text(res, "jobId");
        if (agentJobId == null || agentJobId.isBlank()) {
            return false;
        }
        Integer seen = jdbc.queryForObject("select count(*) from ops_hardening_run where agent_job_id = ?", Integer.class,
                agentJobId);
        if (seen != null && seen > 0) {
            return false;
        }
        List<Map<String, Object>> checks = new ArrayList<>();
        for (JsonNode c : res.path("checks")) {
            Map<String, Object> m = Json.read(Json.write(c), Map.class);
            m.put("source", "agent");
            checks.add(m);
        }
        checks.addAll(apiChecks(kekFacts(checks)));
        Map<String, Object> job = jobs.byAgentJobId(agentJobId);
        String origin = job == null ? "cli" : "schedule".equals(job.get("origin")) ? "schedule" : "user";
        Instant ranAt = OpsService.time(res, "at");
        Set<String> previous = previousFailures();
        List<String> fresh = new ArrayList<>();
        for (Map<String, Object> c : checks) {
            if (STATUS_FAIL.equals(c.get("status")) && !previous.contains(String.valueOf(c.get("id")))) {
                fresh.add(String.valueOf(c.get("id")));
            }
        }
        UUID id = Ids.newId();
        Boolean stored = tx.execute(s -> {
            int n = jdbc.update("""
                            insert into ops_hardening_run (id, ran_at, origin, job_id, agent_job_id, counts, checks, new_failures,
                                                           requested_by)
                            values (?, ?, ?, ?, ?, ?::jsonb, ?::jsonb, ?::jsonb, ?)
                            on conflict (agent_job_id) where agent_job_id is not null do nothing""",
                    id, Timestamp.from(ranAt == null ? clock.instant() : ranAt), origin,
                    job == null ? null : job.get("id"), agentJobId, Json.write(counts(checks)), Json.write(checks),
                    Json.write(fresh), job == null ? null : job.get("requested_by"));
            if (n == 0) {
                return false;
            }
            audit.record(AuditEntry.of("ops.hardening.recorded", "HardeningRun", id)
                    .withChanges(Map.of("origin", origin, "agentJobId", agentJobId, "counts", counts(checks),
                            "newFailures", fresh)));
            if (!fresh.isEmpty()) {
                events.publishEvent(new OpsEvents.HardeningFailed(id, List.copyOf(fresh)));
            }
            return true;
        });
        return Boolean.TRUE.equals(stored);
    }

    @SuppressWarnings("unchecked")
    private Set<String> previousFailures() {
        List<String> rows = jdbc.queryForList("select checks::text from ops_hardening_run order by ran_at desc limit 1",
                String.class);
        Set<String> out = new LinkedHashSet<>();
        if (!rows.isEmpty()) {
            for (Object o : Json.read(rows.getFirst(), List.class)) {
                Map<String, Object> c = (Map<String, Object>) o;
                if (STATUS_FAIL.equals(c.get("status"))) {
                    out.add(String.valueOf(c.get("id")));
                }
            }
        }
        return out;
    }

    @SuppressWarnings("unchecked")
    private Map<String, Object> latestRun() {
        List<Map<String, Object>> rows = jdbc.queryForList("""
                select id, ran_at, origin, job_id, agent_job_id, checks::text as checks_json, new_failures::text as nf
                from ops_hardening_run order by ran_at desc limit 1""");
        if (rows.isEmpty()) {
            return null;
        }
        Map<String, Object> r = rows.getFirst();
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("id", r.get("id"));
        m.put("ranAt", instant(r.get("ran_at")));
        m.put("origin", r.get("origin"));
        m.put("jobId", r.get("job_id"));
        m.put("agentJobId", r.get("agent_job_id"));
        m.put("checks", new ArrayList<>((List<Map<String, Object>>) Json.read(String.valueOf(r.get("checks_json")), List.class)));
        m.put("newFailures", Json.read(String.valueOf(r.get("nf")), List.class));
        return m;
    }

    // ================================================================== API checks

    /** Checks over the API's own data; ids are stable (panel texts in packages/i18n under system.hardening.check.*). */
    List<Map<String, Object>> apiChecks(Map<String, Object> kekFacts) {
        List<Map<String, Object>> out = new ArrayList<>();
        Set<UUID> operators = access.usersWith(Permission.PLATFORM_OPS_MANAGE);
        long withoutMfa = 0;
        if (!operators.isEmpty()) {
            Long n = jdbc.queryForObject("select count(*) from user_account where status = 'ACTIVE' and not mfa_enabled and id = any(?)",
                    Long.class, (Object) operators.toArray(new UUID[0]));
            withoutMfa = n == null ? 0 : n;
        }
        out.add(withoutMfa > 0
                ? check("admins_without_mfa", "access", STATUS_FAIL, withoutMfa + " operator account(s) without a second factor",
                "ask them to enrol MFA (Hesap → Güvenlik) or remove platform.ops.manage", Map.of("operators", operators.size(),
                        "withoutMfa", withoutMfa))
                : check("admins_without_mfa", "access", STATUS_PASS, "every operator account has a second factor", null,
                Map.of("operators", operators.size())));
        out.add(mfaRequired
                ? check("mfa_policy", "access", STATUS_PASS, "MFA is required for privileged permissions", null, null)
                : check("mfa_policy", "access", STATUS_FAIL, "MFA is not required for privileged permissions",
                "set app.security.require-mfa-for-privileged=true (default) and restart the API", null));
        List<Map<String, Object>> setup = jdbc.queryForList("select token_hash is not null as pending, completed_at from setup_state where id = 1");
        if (setup.isEmpty() || setup.getFirst().get("completed_at") == null) {
            out.add(check("setup_token", "access", STATUS_WARN, "setup is not complete; the setup token is still valid",
                    "complete the setup wizard", null));
        } else if (Boolean.TRUE.equals(setup.getFirst().get("pending"))) {
            out.add(check("setup_token", "access", STATUS_FAIL, "the setup token was not invalidated after setup",
                    "restart the API (it clears the token of a completed setup) and report the problem", null));
        } else {
            out.add(check("setup_token", "access", STATUS_PASS, "the setup token was spent", null, null));
        }
        OpsStore.Policy policy = jobs.policy();
        if (policy.fourEyes()) {
            out.add(check("four_eyes", "access", STATUS_PASS, "restore, rollback, KEK rotation and migration export need a second administrator",
                    null, Map.of("operators", operators.size())));
        } else {
            out.add(check("four_eyes", "access", operators.size() > 1 ? STATUS_WARN : STATUS_PASS,
                    "four-eyes approval is off" + (operators.size() > 1 ? " although there are several operators" : " (single operator)"),
                    operators.size() > 1 ? "turn four-eyes approval on (Sistem → İşler → Politika)" : null,
                    Map.of("operators", operators.size())));
        }
        BackupStore.Settings st = backups.settings();
        if (!st.offsiteEnabled()) {
            out.add(check("offsite_backup", "backup", STATUS_WARN, "no offsite copy is configured",
                    "configure an S3 or SFTP target (Sistem → Yedekler → Sunucu dışı kopya)", null));
        } else {
            List<Map<String, Object>> last = jdbc.queryForList("""
                    select state, finished_at from ops_job where op_type = 'backup.offsite'
                    and state in ('SUCCEEDED', 'FAILED', 'SUBMIT_FAILED') order by requested_at desc limit 1""");
            Map<String, Object> facts = new LinkedHashMap<>();
            facts.put("kind", st.offsiteKind());
            if (!last.isEmpty()) {
                facts.put("lastState", last.getFirst().get("state"));
                facts.put("lastAt", instant(last.getFirst().get("finished_at")));
            }
            Instant lastAt = last.isEmpty() ? null : instant(last.getFirst().get("finished_at"));
            if (!last.isEmpty() && !"SUCCEEDED".equals(last.getFirst().get("state"))) {
                out.add(check("offsite_backup", "backup", STATUS_FAIL, "the last offsite copy failed",
                        "open the failed backup.offsite job, fix the target and run the copy again", facts));
            } else if (lastAt == null || lastAt.isBefore(clock.instant().minus(Duration.ofHours(48)))) {
                out.add(check("offsite_backup", "backup", STATUS_WARN, "no offsite copy within 48 hours",
                        "run an offsite copy (Sistem → Yedekler) and check the nightly schedule", facts));
            } else {
                out.add(check("offsite_backup", "backup", STATUS_PASS, "offsite copy current", null, facts));
            }
        }
        String subject = kekSubject(kekFacts);
        if (subject == null) {
            out.add(check(KEK_OFFSITE, "keys", STATUS_SKIP, "KEK facts not reported by the agent", null, null));
        } else {
            List<Map<String, Object>> ack = jdbc.queryForList(
                    "select acknowledged_at from ops_hardening_ack where check_id = ? and subject = ?", KEK_OFFSITE, subject);
            Map<String, Object> facts = new LinkedHashMap<>();
            facts.put("currentKid", kekFacts.get("currentKid"));
            facts.put("acknowledgeable", true);
            if (ack.isEmpty()) {
                out.add(check(KEK_OFFSITE, "keys", STATUS_WARN,
                        "no administrator has confirmed an off-server copy of the current KEK and its history",
                        "copy secrets/kek.b64 and secrets/kek_history.json off the server (`ultra backup keys`), then acknowledge",
                        facts));
            } else {
                facts.put("acknowledgedAt", instant(ack.getFirst().get("acknowledged_at")));
                out.add(check(KEK_OFFSITE, "keys", STATUS_PASS, "off-server copy of the current KEK acknowledged", null, facts));
            }
        }
        ErasureLedger.Status ls = ledger.status();
        out.add(ls.available() && ls.verified()
                ? check("erasure_ledger", "keys", STATUS_PASS, "erasure ledger verified (" + ls.entries() + " entries)", null,
                Map.of("entries", ls.entries()))
                : check("erasure_ledger", "keys", STATUS_FAIL, "erasure ledger " + (ls.available() ? "does not verify" : "unavailable"),
                "see Sistem → Yedekler → Silme defteri; restore the ledger file from the backup", null));
        List<ErasureLedger.PreCopy> copies = ledger.preCopies();
        Instant cutoff = clock.instant().minus(LEDGER_COPY_AGE);
        long old = copies.stream().limit(Math.max(0, copies.size() - 1L)).filter(c -> c.modifiedAt().isBefore(cutoff)).count();
        out.add(old > 0
                ? check("ledger_copies", "leftovers", STATUS_WARN, old + " erasure ledger copies from KEK rotations are older than 30 days",
                "they are deleted by the daily retention job; check the API log if they remain", Map.of("copies", copies.size(), "old", old))
                : check("ledger_copies", "leftovers", STATUS_PASS, "erasure ledger copies within retention", null,
                Map.of("copies", copies.size())));
        return out;
    }

    @SuppressWarnings("unchecked")
    static Map<String, Object> kekFacts(List<Map<String, Object>> checks) {
        for (Map<String, Object> c : checks) {
            if ("kek_history".equals(c.get("id")) && c.get("facts") instanceof Map<?, ?> f) {
                return (Map<String, Object>) f;
            }
        }
        return Map.of();
    }

    static String kekSubject(Map<String, Object> facts) {
        Object kid = facts.get("currentKid");
        Object digest = facts.get("historySha256");
        if (kid == null || String.valueOf(kid).isBlank()) {
            return null;
        }
        return kid + ":" + (digest == null ? "-" : digest);
    }

    static Map<String, Object> check(String id, String category, String status, String summary, String remediation,
                                     Map<String, Object> facts) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("id", id);
        m.put("category", category);
        m.put("status", status);
        m.put("summary", summary);
        if (facts != null && !facts.isEmpty()) {
            m.put("facts", facts);
        }
        if (remediation != null) {
            m.put("remediation", remediation);
        }
        m.put("source", "api");
        return m;
    }

    static Map<String, Integer> counts(List<Map<String, Object>> checks) {
        Map<String, Integer> c = new LinkedHashMap<>();
        for (String s : List.of(STATUS_PASS, STATUS_WARN, STATUS_FAIL, STATUS_SKIP)) {
            c.put(s, 0);
        }
        for (Map<String, Object> m : checks) {
            c.merge(String.valueOf(m.get("status")), 1, Integer::sum);
        }
        return c;
    }

    // ================================================================== break-glass

    /**
     * Break-glass entries the agent wrote (root CLI on the host, possibly while the API was down): every other
     * operator is notified once.
     */
    int notifyBreakGlass() {
        List<Map<String, Object>> rows = jdbc.queryForList("""
                select id, kind, target_user_id, occurred_at from ops_break_glass where notified_at is null
                order by occurred_at limit 50""");
        int n = 0;
        for (Map<String, Object> r : rows) {
            UUID id = (UUID) r.get("id");
            Boolean claimed = tx.execute(s -> {
                if (jdbc.update("update ops_break_glass set notified_at = ? where id = ? and notified_at is null",
                        Timestamp.from(clock.instant()), id) != 1) {
                    return false;
                }
                events.publishEvent(new OpsEvents.BreakGlass(id, String.valueOf(r.get("kind")),
                        (UUID) r.get("target_user_id"), instant(r.get("occurred_at"))));
                return true;
            });
            if (Boolean.TRUE.equals(claimed)) {
                n++;
            }
        }
        return n;
    }

    /** Recent break-glass actions (panel evidence): kind, time, actor ref, job id; no personal data beyond the account id. */
    List<Map<String, Object>> breakGlass() {
        return jdbc.queryForList("""
                select b.id, b.kind, b.occurred_at as "occurredAt", b.actor, b.job_id as "jobId", b.reason,
                       b.notified_at as "notifiedAt", u.display_name as "targetName"
                from ops_break_glass b left join user_account u on u.id = b.target_user_id
                order by b.occurred_at desc limit 20""").stream().map(r -> {
            Map<String, Object> m = new LinkedHashMap<>(r);
            m.put("occurredAt", instant(r.get("occurredAt")));
            m.put("notifiedAt", instant(r.get("notifiedAt")));
            return m;
        }).toList();
    }

    private static Instant instant(Object v) {
        return switch (v) {
            case null -> null;
            case Timestamp t -> t.toInstant();
            case java.time.OffsetDateTime o -> o.toInstant();
            case Instant i -> i;
            default -> Instant.parse(v.toString());
        };
    }
}
