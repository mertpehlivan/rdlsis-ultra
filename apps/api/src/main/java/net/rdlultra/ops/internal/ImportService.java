package net.rdlultra.ops.internal;

import net.rdlultra.audit.AuditEntry;
import net.rdlultra.audit.AuditLog;
import net.rdlultra.platform.AppSettingsAdmin;
import net.rdlultra.platform.InstitutionInfo;
import net.rdlultra.shared.domain.DomainException;
import net.rdlultra.shared.domain.Ids;
import net.rdlultra.shared.json.Json;
import net.rdlultra.shared.json.Rows;
import net.rdlultra.shared.security.CurrentUser;
import net.rdlultra.shared.security.RateLimiter;
import net.rdlultra.shared.security.UltraPrincipal;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.JsonNode;

import javax.crypto.Cipher;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.SecretKeySpec;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.sql.Timestamp;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Base64;
import java.util.Collections;
import java.util.HashSet;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.regex.Pattern;

/**
 * rdl-sis import wizard (O9, kurulum-yonetimi §11, goc.md §9): source → snapshot → plan (dry run) → code-mapping
 * decisions → four-eyes approval (K30, MFA, typed "İÇE AKTAR &lt;short name&gt;") → migrate (pre-migration backup,
 * maintenance mode, resumable) → report → rollback (backup.restore of the pre-migration backup, four-eyes) → close.
 *
 * <p>The migration tool runs in the agent's one-off job containers ({@code import.*}). The rdl-sis credentials are
 * sealed in the session (purpose {@value ImportJobs#PURPOSE}) and handed to the agent only inside the signed job
 * submission; the source container reads rdl-sis once into a snapshot encrypted with the session key, and the
 * containers that write Ultra read only that snapshot. The password is wiped after a successful snapshot, the key
 * when the session is closed (the snapshot left on the host is then unreadable and is deleted by import.cleanup).
 */
@Service
class ImportService {

    private static final Logger log = LoggerFactory.getLogger(ImportService.class);
    static final Pattern HOST = Pattern.compile("^[A-Za-z0-9]([A-Za-z0-9.-]{0,251}[A-Za-z0-9])?$");
    static final Pattern IDENT = Pattern.compile("^[A-Za-z0-9_.$-]{1,63}$");
    static final Pattern DOMAIN = Pattern.compile("^[a-z][a-z0-9_]{1,63}$");
    static final Pattern CODE = Pattern.compile("^[a-z]+:[a-z0-9_.-]{1,120}$");
    static final List<String> TLS = List.of("disable", "prefer", "require", "verify-full");
    // HashSet-backed (null-tolerant contains): a job view without a state must not throw
    static final Set<String> SETTLED = Collections.unmodifiableSet(new HashSet<>(List.of("REJECTED", "EXPIRED", "WITHDRAWN")));
    static final Set<String> RUNNING = Collections.unmodifiableSet(new HashSet<>(List.of("SUBMITTING", "QUEUED", "RUNNING")));
    /** Automatic continuations of a migration interrupted by an agent restart. */
    static final int MAX_AUTO_RESUMES = 3;
    static final int CHUNK = 786432;
    static final String SMTP_AAD = "rdlultra-import-smtp";

    private final OpsService ops;
    private final OpsStore jobs;
    private final ImportStore store;
    private final ImportJobs importJobs;
    private final AgentClient agent;
    private final AuditLog audit;
    private final TransactionTemplate tx;
    private final Clock clock;
    private final InstitutionInfo institution;
    private final AppSettingsAdmin settings;
    private final RateLimiter rateLimiter;
    private final boolean mfaRequired;
    private final long maxUploadBytes;
    private final SecureRandom random = new SecureRandom();

    ImportService(OpsService ops, OpsStore jobs, ImportStore store, ImportJobs importJobs, AgentClient agent, AuditLog audit,
                  TransactionTemplate tx, Clock clock, InstitutionInfo institution, AppSettingsAdmin settings,
                  RateLimiter rateLimiter,
                  @Value("${app.security.require-mfa-for-privileged:true}") boolean mfaRequired,
                  @Value("${app.ops.import.max-upload-bytes:8589934592}") long maxUploadBytes) {
        this.ops = ops;
        this.jobs = jobs;
        this.store = store;
        this.importJobs = importJobs;
        this.agent = agent;
        this.audit = audit;
        this.tx = tx;
        this.clock = clock;
        this.institution = institution;
        this.settings = settings;
        this.rateLimiter = rateLimiter;
        this.mfaRequired = mfaRequired;
        this.maxUploadBytes = maxUploadBytes;
    }

    record SourceInput(String kind, String host, Integer port, String database, String username, String password, String tls,
                       String caPem) {
        @Override
        public String toString() {
            return "SourceInput[kind=" + kind + ", host=" + host + ", port=" + port + ", database=" + database + ", username="
                    + username + ", password=" + (password == null ? "keep" : "[REDACTED]") + ", tls=" + tls + "]";
        }
    }

    record OptionsInput(String locale, String passwords, String migrationDate, Boolean maintenance, Boolean importSmtp) {
    }

    record DecisionInput(String domain, String value, String code, Boolean skip) {
    }

    record MawInput(String baseUrl, String apiKey) {
        @Override
        public String toString() {
            return "MawInput[baseUrl=" + baseUrl + ", apiKey=" + (apiKey == null ? "keep" : "[REDACTED]") + "]";
        }
    }

    // ================================================================== overview / session view

    Map<String, Object> overview() {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("agentConfigured", agent.configured());
        if (!agent.configured()) {
            m.put("agentConfigProblem", agent.configurationProblem());
        }
        m.put("session", store.open().map(this::view).orElse(null));
        m.put("preflight", preflight());
        m.put("history", store.history(10).stream().map(r -> {
            Map<String, Object> h = new LinkedHashMap<>(Rows.camel(r));
            h.replaceAll((k, v) -> v instanceof Timestamp t ? t.toInstant() : v);
            h.put("state", "CLOSED");
            return h;
        }).toList());
        m.put("confirmation", OpsRules.IMPORT_WORDS);
        m.put("shortName", shortName());
        m.put("maxUploadBytes", maxUploadBytes);
        return m;
    }

    Map<String, Object> session(UUID id) {
        return view(store.requireRow(id));
    }

    /** The session as the wizard shows it; the step state is derived from its jobs. Never contains a secret. */
    @SuppressWarnings("unchecked")
    Map<String, Object> view(Map<String, Object> row) {
        UUID id = (UUID) row.get("id");
        Map<String, Object> source = Json.read(String.valueOf(row.get("source")), Map.class);
        Map<String, Object> options = Json.read(String.valueOf(row.get("options")), Map.class);
        Steps st = steps(row);
        Map<String, Object> v = new LinkedHashMap<>();
        v.put("id", id);
        v.put("state", st.state);
        v.put("createdAt", instant(row.get("created_at")));
        v.put("createdByName", store.displayName((UUID) row.get("created_by")));
        Map<String, Object> src = new LinkedHashMap<>();
        src.put("kind", source.get("kind"));
        for (String k : List.of("host", "port", "database", "username", "tls")) {
            src.put(k, source.get(k));
        }
        src.put("hasCa", source.get("caPem") != null);
        src.put("upload", source.get("upload"));
        v.put("source", src);
        Map<String, Object> secrets = row.get("closed_at") == null ? safeSecrets(id) : Map.of();
        v.put("passwordStored", secrets.get("password") != null);
        v.put("options", options);
        v.put("test", st.test);
        v.put("snapshot", st.snapshot);
        v.put("plan", st.plan);
        v.put("migrate", st.migrate);
        v.put("cleanup", job((UUID) row.get("cleanup_job"), false));
        v.put("approval", st.approval == null ? null : approvalBrief(st.approval));
        v.put("planStale", st.planStale);
        v.put("codeMapVersion", row.get("code_map_version"));
        List<Map<String, Object>> codeMap = codeMapView(id, st.plan);
        v.put("codeMap", codeMap);
        v.put("unresolvedGaps", codeMap.stream().filter(g -> g.get("occurrences") != null && g.get("code") == null
                && !Boolean.TRUE.equals(g.get("skip"))).count());
        Map<String, Object> applied = new LinkedHashMap<>();
        applied.put("smtpAt", instant(row.get("smtp_applied_at")));
        applied.put("mawAt", instant(row.get("maw_applied_at")));
        v.put("settingsApplied", applied);
        v.put("migrateAttempts", row.get("migrate_attempts"));
        v.put("backupId", st.backupId);
        v.put("rollback", st.rollback == null ? null : Map.of("id", st.rollback.get("id"), "state", st.rollback.get("state")));
        v.put("canPlan", st.canPlan);
        v.put("canApprove", st.blockers.isEmpty());
        v.put("blockers", st.blockers);
        v.put("closedAt", instant(row.get("closed_at")));
        v.put("updatedAt", instant(row.get("updated_at")));
        return v;
    }

    /** Derived step state of a session. */
    static final class Steps {
        String state;
        Map<String, Object> test;
        Map<String, Object> snapshot;
        Map<String, Object> plan;
        Map<String, Object> approval;
        Map<String, Object> migrate;
        Map<String, Object> rollback;
        String backupId;
        boolean planStale;
        boolean canPlan;
        List<String> blockers = new ArrayList<>();
    }

    @SuppressWarnings("unchecked")
    Steps steps(Map<String, Object> row) {
        Steps s = new Steps();
        boolean open = row.get("closed_at") == null;
        s.test = job((UUID) row.get("test_job"), open);
        s.snapshot = job((UUID) row.get("snapshot_job"), open);
        s.plan = job((UUID) row.get("plan_job"), open);
        UUID approvalId = uuid(row.get("approval_job"));
        Map<String, Object> approval = approvalId == null ? null : jobs.view(approvalId).orElse(null);
        s.approval = approval;
        Map<String, Object> migrate = job((UUID) row.get("migrate_job"), open);
        if (approval != null && !"PENDING_APPROVAL".equals(approval.get("state")) && !SETTLED.contains(approval.get("state"))
                && (migrate == null || after(approval.get("requestedAt"), migrate.get("requestedAt")))) {
            migrate = job((UUID) approval.get("id"), open); // the approved request is the migration job
        }
        s.migrate = migrate;
        if (migrate != null && migrate.get("result") instanceof Map<?, ?> r && r.get("backupId") instanceof String b) {
            s.backupId = b;
        }
        if (s.backupId != null) {
            s.rollback = jobs.list(null, "backup.restore", false, 0, 50).stream()
                    .filter(j -> j.get("params") instanceof Map<?, ?> p && s.backupId.equals(p.get("backup"))).findFirst().orElse(null);
        } else if (approval != null && !SETTLED.contains(approval.get("state")) && !"PENDING_APPROVAL".equals(approval.get("state"))) {
            // a rolled-back migration that had been interrupted and continued: the restored rows end with the first,
            // interrupted run (no result, so no backup id); a restore requested after the approval replaced its data
            s.rollback = jobs.list(null, "backup.restore", false, 0, 50).stream()
                    .filter(j -> after(j.get("requestedAt"), approval.get("requestedAt"))).findFirst().orElse(null);
        }
        String snapState = state(s.snapshot);
        String planState = state(s.plan);
        boolean approvalPending = approval != null && "PENDING_APPROVAL".equals(approval.get("state"));
        boolean migrating = migrate != null && RUNNING.contains(state(migrate));
        if (s.plan != null && s.snapshot != null && after(s.snapshot.get("requestedAt"), s.plan.get("requestedAt"))) {
            s.planStale = true;
        }
        Object pv = row.get("plan_code_map_version");
        if (s.plan != null && (pv == null || ((Number) pv).intValue() != ((Number) row.get("code_map_version")).intValue())) {
            s.planStale = true;
        }
        if (!open) {
            s.state = "CLOSED";
        } else if (s.rollback != null && "SUCCEEDED".equals(s.rollback.get("state"))) {
            s.state = "ROLLED_BACK";
        } else if (approvalPending) {
            s.state = "APPROVAL_PENDING";
        } else if (migrate != null && (s.plan == null || !after(s.plan.get("requestedAt"), migrate.get("requestedAt")))) {
            String ms = state(migrate);
            s.state = RUNNING.contains(ms) ? "MIGRATING" : "SUCCEEDED".equals(ms) ? "MIGRATED" : "MIGRATE_FAILED";
        } else if ("SUCCEEDED".equals(planState)) {
            s.state = "PLANNED";
        } else if ("SUCCEEDED".equals(snapState)) {
            s.state = "SNAPSHOT_READY";
        } else {
            s.state = "DRAFT";
        }
        s.canPlan = open && "SUCCEEDED".equals(snapState) && !approvalPending && !migrating && !RUNNING.contains(planState)
                && !"ROLLED_BACK".equals(s.state);
        // approval blockers (goc.md §9: nothing unexplained, every code gap decided, a current plan)
        List<String> b = s.blockers;
        if (!open || "ROLLED_BACK".equals(s.state)) {
            b.add("session_closed");
            return s;
        }
        if (!"SUCCEEDED".equals(snapState)) {
            b.add(RUNNING.contains(snapState) || snapState == null ? "no_snapshot" : "snapshot_failed");
        }
        if (s.plan == null || RUNNING.contains(planState)) {
            b.add("plan_missing");
        } else if (!"SUCCEEDED".equals(planState)) {
            b.add("plan_failed");
        } else {
            if (s.planStale) {
                b.add("plan_stale");
            }
            Map<String, Object> res = s.plan.get("result") instanceof Map<?, ?> m ? (Map<String, Object>) m : Map.of();
            if (res.get("blocking") instanceof List<?> l && !l.isEmpty()) {
                b.add("preflight_failed");
            }
            if (res.get("diff") instanceof Map<?, ?> d && d.get("unexplained") instanceof Number n && n.longValue() > 0) {
                b.add("unexplained_differences");
            }
            if (res.get("codeGaps") instanceof List<?> gaps && gaps.stream().anyMatch(g -> g instanceof Map<?, ?> gm
                    && !Boolean.TRUE.equals(gm.get("decided")))) {
                b.add("unresolved_code_gaps");
            }
        }
        if (approvalPending) {
            b.add("approval_open");
        }
        if (migrating) {
            b.add("migrate_running");
        }
        return s;
    }

    /** Job brief {id, agentJobId, state, errorCode, errorDetail, requestedAt, startedAt, finishedAt, result}. */
    @SuppressWarnings("unchecked")
    Map<String, Object> job(UUID id, boolean refresh) {
        if (id == null) {
            return null;
        }
        Optional<Map<String, Object>> v = jobs.view(id);
        if (v.isEmpty()) {
            return null;
        }
        if (refresh && RUNNING.contains(v.get().get("state")) && agent.configured()) {
            try {
                ops.refresh(id);
                v = jobs.view(id);
            } catch (RuntimeException e) {
                log.debug("import: job {} not refreshed ({})", id, e.toString());
            }
        }
        Map<String, Object> j = v.orElseThrow();
        Map<String, Object> out = new LinkedHashMap<>();
        for (String k : List.of("id", "type", "agentJobId", "state", "errorCode", "errorDetail", "requestedAt", "startedAt",
                "finishedAt")) {
            out.put(k, j.get(k));
        }
        Object result = j.get("result");
        if (result instanceof Map<?, ?> r && r.get("smtp") instanceof Map<?, ?> smtp) {
            // the sealed SMTP password stays inside the API
            Map<String, Object> copy = new LinkedHashMap<>((Map<String, Object>) r);
            Map<String, Object> sm = new LinkedHashMap<>((Map<String, Object>) smtp);
            sm.remove("passwordSealed");
            copy.put("smtp", sm);
            result = copy;
        }
        out.put("result", result);
        return out;
    }

    private Map<String, Object> approvalBrief(Map<String, Object> a) {
        Map<String, Object> m = new LinkedHashMap<>();
        for (String k : List.of("id", "state", "requestedByName", "approvedByName", "decidedByName", "expiresAt", "requestedAt",
                "decisionNote")) {
            m.put(k, a.get(k));
        }
        return m;
    }

    /** Gaps of the current plan merged with the decisions: [{domain, value, occurrences, issueCode, code, skip}]. */
    @SuppressWarnings("unchecked")
    List<Map<String, Object>> codeMapView(UUID id, Map<String, Object> plan) {
        Map<String, Map<String, Object>> out = new LinkedHashMap<>();
        if (plan != null && plan.get("result") instanceof Map<?, ?> r && r.get("codeGaps") instanceof List<?> gaps) {
            for (Object o : gaps) {
                if (o instanceof Map<?, ?> g) {
                    Map<String, Object> m = new LinkedHashMap<>();
                    m.put("domain", g.get("domain"));
                    m.put("value", g.get("value"));
                    m.put("occurrences", g.get("occurrences"));
                    m.put("issueCode", g.get("issueCode"));
                    m.put("code", null);
                    m.put("skip", false);
                    out.put(g.get("domain") + "\u0000" + g.get("value"), m);
                }
            }
        }
        for (Map<String, Object> d : store.codeMap(id)) {
            Map<String, Object> m = out.computeIfAbsent(d.get("domain") + "\u0000" + d.get("value"), k -> {
                Map<String, Object> x = new LinkedHashMap<>();
                x.put("domain", d.get("domain"));
                x.put("value", d.get("value"));
                x.put("occurrences", null);
                x.put("issueCode", null);
                return x;
            });
            m.put("code", d.get("code"));
            m.put("skip", Boolean.TRUE.equals(d.get("skip")));
        }
        return new ArrayList<>(out.values());
    }

    // ================================================================== preflight

    /** Ultra side: migrations applied, catalogue installed, already contains data, earlier tool runs. */
    Map<String, Object> preflight() {
        Map<String, Object> m = new LinkedHashMap<>();
        List<String> warnings = new ArrayList<>();
        String flyway = store.rows("select version from flyway_schema_history where success and version is not null "
                + "order by installed_rank desc limit 1").stream().map(r -> String.valueOf(r.get("version"))).findFirst().orElse(null);
        m.put("flywayVersion", flyway);
        long forms = store.count("select count(*) from form_definition where status = 'PUBLISHED'");
        m.put("catalogueInstalled", forms > 0);
        m.put("publishedForms", forms);
        Map<String, Object> target = new LinkedHashMap<>();
        target.put("people", store.count("select count(*) from person where deleted_at is null"));
        target.put("publications", store.count("select count(*) from publication where deleted_at is null"));
        target.put("records", store.count("select count(*) from cv_record where deleted_at is null"));
        target.put("units", store.count("select count(*) from org_unit"));
        target.put("accounts", store.count("select count(*) from user_account where deleted_at is null"));
        m.put("target", target);
        boolean empty = ((Long) target.get("people")) == 0 && ((Long) target.get("publications")) == 0
                && ((Long) target.get("records")) == 0;
        m.put("targetEmpty", empty);
        List<Map<String, Object>> runs = new ArrayList<>();
        boolean resumable = false;
        if (store.toolSchema()) {
            for (Map<String, Object> r : store.rows("""
                    select run_id, command, status, started_at, finished_at from migrate_rdlsis.run
                    where command = 'migrate' order by started_at desc limit 10""")) {
                Map<String, Object> x = new LinkedHashMap<>();
                x.put("runId", r.get("run_id"));
                x.put("command", r.get("command"));
                x.put("status", r.get("status"));
                x.put("startedAt", instant(r.get("started_at")));
                x.put("finishedAt", instant(r.get("finished_at")));
                runs.add(x);
            }
            resumable = !runs.isEmpty() && !"DONE".equals(runs.getFirst().get("status"));
            if (resumable) {
                warnings.add("previous_run_failed");
            }
        }
        m.put("previousRuns", runs);
        m.put("resumable", resumable);
        if (!empty && runs.isEmpty()) {
            warnings.add("target_not_empty");
        }
        if (forms == 0) {
            warnings.add("catalogue_missing");
        }
        if (flyway == null) {
            warnings.add("flyway_unknown");
        }
        m.put("ok", forms > 0 && flyway != null);
        m.put("warnings", warnings);
        return m;
    }

    // ================================================================== session lifecycle

    Map<String, Object> create(SourceInput sourceIn, OptionsInput optionsIn, String reason) {
        UltraPrincipal me = actor();
        String r = OpsRules.reason(reason, false);
        ops.requireAgent();
        Map<String, Object> source = source(sourceIn, null);
        Map<String, Object> options = options(optionsIn);
        Map<String, Object> secrets = new LinkedHashMap<>();
        byte[] key = new byte[32];
        random.nextBytes(key);
        secrets.put("sessionKey", Base64.getEncoder().encodeToString(key));
        Arrays.fill(key, (byte) 0);
        if ("connection".equals(source.get("kind")) && sourceIn.password() != null && !sourceIn.password().isEmpty()) {
            secrets.put("password", password(sourceIn.password()));
        }
        UUID id = Ids.newId();
        Instant now = clock.instant();
        try {
            tx.executeWithoutResult(s -> {
                if (store.open().isPresent()) {
                    throw new DomainException.Conflict("import_session_open", "An import session is already open; close it first");
                }
                store.insert(id, me.userId(), source, options, importJobs.seal(secrets), now);
                Map<String, Object> d = new LinkedHashMap<>(ImportJobs.agentSource(source));
                d.remove("caPem");
                d.put("options", options);
                audit.record(AuditEntry.of("ops.import.session.created", "ImportSession", id).withChanges(d).withReason(r));
            });
        } catch (org.springframework.dao.DuplicateKeyException e) {
            throw new DomainException.Conflict("import_session_open", "An import session is already open; close it first");
        }
        return session(id);
    }

    /** Replaces the source description (before the migration); a stored password is kept when none is given. */
    Map<String, Object> updateSource(UUID id, SourceInput in, String reason) {
        UltraPrincipal me = actor();
        Map<String, Object> row = openRow(id);
        Steps st = steps(row);
        requireState(st, Set.of("DRAFT", "SNAPSHOT_READY", "PLANNED", "MIGRATE_FAILED", "MIGRATED"));
        if (RUNNING.contains(state(st.snapshot)) || RUNNING.contains(state(st.test))) {
            throw new DomainException.Conflict("import_job_running", "Wait until the running source job has finished");
        }
        @SuppressWarnings("unchecked")
        Map<String, Object> old = Json.read(String.valueOf(row.get("source")), Map.class);
        Map<String, Object> source = source(in, old);
        Map<String, Object> secrets = new LinkedHashMap<>(importJobs.secrets(id));
        if ("connection".equals(source.get("kind"))) {
            if (in.password() != null && !in.password().isEmpty()) {
                secrets.put("password", password(in.password()));
            }
        } else {
            secrets.remove("password");
        }
        Instant now = clock.instant();
        tx.executeWithoutResult(s -> {
            store.updateSource(id, source, importJobs.seal(secrets), now);
            Map<String, Object> d = new LinkedHashMap<>(ImportJobs.agentSource(source));
            d.remove("caPem");
            d.put("passwordChanged", in.password() != null && !in.password().isEmpty());
            audit.record(AuditEntry.of("ops.import.source.updated", "ImportSession", id).withChanges(d)
                    .withReason(OpsRules.reason(reason, false)));
        });
        log.debug("import session {} source updated by {}", id, me.userId());
        return session(id);
    }

    /**
     * Streams an uploaded pg_dump to the agent in signed chunks (≤ 768 KiB, the agent's request limit) while hashing
     * it; nothing is buffered on the API side. The source becomes {kind: upload}.
     */
    Map<String, Object> upload(UUID id, InputStream in, long size, String name) {
        actor();
        Map<String, Object> row = openRow(id);
        Steps st = steps(row);
        requireState(st, Set.of("DRAFT", "SNAPSHOT_READY", "PLANNED", "MIGRATE_FAILED", "MIGRATED"));
        if (RUNNING.contains(state(st.snapshot))) {
            throw new DomainException.Conflict("import_job_running", "Wait until the running snapshot has finished");
        }
        if (size <= 0) {
            throw new DomainException.Invalid("upload_size_required", "The upload needs a Content-Length");
        }
        if (size > maxUploadBytes) {
            throw new DomainException.Invalid("upload_too_large", "The dump is larger than " + maxUploadBytes + " bytes");
        }
        ops.requireAgent();
        String session = id.toString();
        agent.post("/v1/import/uploads", Map.of("session", session, "size", size), null);
        MessageDigest sha;
        try {
            sha = MessageDigest.getInstance("SHA-256");
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException(e);
        }
        byte[] buf = new byte[CHUNK];
        long off = 0;
        try {
            while (off < size) {
                int n = in.readNBytes(buf, 0, (int) Math.min(buf.length, size - off));
                if (n <= 0) {
                    break;
                }
                sha.update(buf, 0, n);
                agent.send("PUT", "/v1/import/uploads/" + session, Map.of("offset", Long.toString(off)), Arrays.copyOf(buf, n),
                        "application/octet-stream", Duration.ofSeconds(120));
                off += n;
            }
            if (off != size || in.read() != -1) {
                throw new DomainException.Invalid("upload_incomplete", "The upload ended after " + off + " of " + size + " bytes");
            }
        } catch (IOException | RuntimeException e) {
            try {
                agent.send("DELETE", "/v1/import/uploads/" + session, Map.of(), null, null, Duration.ofSeconds(30));
            } catch (RuntimeException ignored) {
                // the next upload restarts from zero anyway
            }
            if (e instanceof RuntimeException re) {
                throw re;
            }
            throw new DomainException.Invalid("upload_incomplete", "The upload was interrupted");
        }
        String hex = HexFormat.of().formatHex(sha.digest());
        JsonNode done = agent.post("/v1/import/uploads/" + session + "/complete", Map.of("sha256", hex), null).body();
        Map<String, Object> upload = new LinkedHashMap<>();
        upload.put("name", fileName(name));
        upload.put("size", size);
        upload.put("format", OpsService.text(done, "format"));
        upload.put("sha256", hex);
        upload.put("uploadedAt", clock.instant().toString());
        Map<String, Object> source = new LinkedHashMap<>();
        source.put("kind", "upload");
        source.put("upload", upload);
        Map<String, Object> secrets = new LinkedHashMap<>(importJobs.secrets(id));
        secrets.remove("password");
        Instant now = clock.instant();
        tx.executeWithoutResult(s -> {
            store.updateSource(id, source, importJobs.seal(secrets), now);
            audit.record(AuditEntry.of("ops.import.upload", "ImportSession", id).withChanges(upload));
        });
        return session(id);
    }

    Map<String, Object> test(UUID id, String reason) {
        Map<String, Object> row = openRow(id);
        Steps st = steps(row);
        requireState(st, Set.of("DRAFT", "SNAPSHOT_READY", "PLANNED", "MIGRATE_FAILED", "MIGRATED"));
        if (!"connection".equals(sourceKind(row))) {
            throw new DomainException.Invalid("import_test_needs_connection",
                    "An uploaded dump is checked when the snapshot is taken");
        }
        Map<String, Object> job = ops.submitNew("import.source", Map.of("session", id.toString(), "mode", "test"),
                OpsRules.reason(reason, false), "ops.import.test");
        tx.executeWithoutResult(s -> store.setJob(id, "test_job", (UUID) job.get("id"), clock.instant()));
        return session(id);
    }

    Map<String, Object> snapshot(UUID id, String reason) {
        Map<String, Object> row = openRow(id);
        Steps st = steps(row);
        requireState(st, Set.of("DRAFT", "SNAPSHOT_READY", "PLANNED", "MIGRATE_FAILED", "MIGRATED"));
        if (RUNNING.contains(state(st.snapshot)) || RUNNING.contains(state(st.plan))) {
            throw new DomainException.Conflict("import_job_running", "Wait until the running import job has finished");
        }
        @SuppressWarnings("unchecked")
        Map<String, Object> source = Json.read(String.valueOf(row.get("source")), Map.class);
        if (!"connection".equals(source.get("kind")) && source.get("upload") == null) {
            throw new DomainException.Invalid("no_upload", "Upload the rdl-sis dump first");
        }
        if ("connection".equals(source.get("kind")) && safeSecrets(id).get("password") == null) {
            throw new DomainException.Invalid("password_required", "Enter the rdl-sis database password again");
        }
        Map<String, Object> job = ops.submitNew("import.source", Map.of("session", id.toString(), "mode", "snapshot"),
                OpsRules.reason(reason, false), "ops.import.snapshot");
        tx.executeWithoutResult(s -> store.setJob(id, "snapshot_job", (UUID) job.get("id"), clock.instant()));
        return session(id);
    }

    Map<String, Object> plan(UUID id, String reason) {
        Map<String, Object> row = openRow(id);
        Steps st = steps(row);
        if (!st.canPlan) {
            throw new DomainException.Conflict("import_invalid_state", "A plan needs a snapshot and no open approval or "
                    + "running migration (state " + st.state + ")");
        }
        int version = ((Number) row.get("code_map_version")).intValue();
        Map<String, Object> job = ops.submitNew("import.plan", Map.of("session", id.toString()), OpsRules.reason(reason, false),
                "ops.import.plan");
        tx.executeWithoutResult(s -> store.setPlan(id, (UUID) job.get("id"), version, clock.instant()));
        return session(id);
    }

    Map<String, Object> saveCodeMap(UUID id, List<DecisionInput> in, String reason) {
        UltraPrincipal me = actor();
        Map<String, Object> row = openRow(id);
        Steps st = steps(row);
        if (Set.of("APPROVAL_PENDING", "MIGRATING", "ROLLED_BACK").contains(st.state)) {
            throw new DomainException.Conflict("import_invalid_state", "Code-mapping decisions are frozen while an approval is "
                    + "open or the migration runs");
        }
        if (in == null || in.size() > 5000) {
            throw new DomainException.Invalid("invalid_params", "1–5000 decisions");
        }
        List<ImportStore.Decision> ds = new ArrayList<>();
        Set<String> seen = new LinkedHashSet<>();
        for (DecisionInput d : in) {
            if (d == null || d.domain() == null || !DOMAIN.matcher(d.domain()).matches()) {
                throw new DomainException.Invalid("invalid_params", "Invalid domain");
            }
            if (d.value() == null || d.value().isBlank() || d.value().length() > 500) {
                throw new DomainException.Invalid("invalid_params", "Each decision needs a value of at most 500 characters");
            }
            String code = d.code() == null || d.code().isBlank() ? null : d.code().strip();
            boolean skip = code == null && Boolean.TRUE.equals(d.skip());
            if (code != null) {
                if (!CODE.matcher(code).matches() || store.count("""
                        select count(*) from ref_item where list_code = ? and code = ? and active and deleted_at is null""",
                        d.domain(), code) == 0) {
                    throw new DomainException.Invalid("unknown_ref_code", "No active reference item " + code + " in " + d.domain());
                }
            }
            if (!seen.add(d.domain() + "\u0000" + d.value())) {
                throw new DomainException.Invalid("invalid_params", "Duplicate decision for " + d.domain() + " / " + d.value());
            }
            ds.add(new ImportStore.Decision(d.domain(), d.value(), code, skip));
        }
        String r = OpsRules.reason(reason, false);
        tx.executeWithoutResult(s -> {
            int changed = store.saveDecisions(id, ds, me.userId(), clock.instant());
            if (changed > 0) {
                audit.record(AuditEntry.of("ops.import.code_map", "ImportSession", id).withChanges(Map.of(
                        "decisions", ds.size(), "changed", changed,
                        "mapped", ds.stream().filter(x -> x.code() != null).count(),
                        "leftUnmapped", ds.stream().filter(ImportStore.Decision::skip).count())).withReason(r));
            }
        });
        return session(id);
    }

    /** Active reference items of a list (code-gap resolution): {list, items:[{code, labels}]}. */
    Map<String, Object> refOptions(String list) {
        if (list == null || !DOMAIN.matcher(list).matches()) {
            throw new DomainException.Invalid("invalid_params", "Invalid list code");
        }
        List<Map<String, Object>> items = store.rows("""
                select code, labels::text as labels from ref_item where list_code = ? and active and deleted_at is null
                order by sort_order nulls last, code limit 2000""", list).stream().map(r -> {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("code", r.get("code"));
            m.put("labels", Json.read(String.valueOf(r.get("labels")), Map.class));
            return m;
        }).toList();
        return Map.of("list", list, "items", items);
    }

    /**
     * Applies rdl-sis' SMTP settings (from the latest source check; the password arrives sealed with the session key)
     * and/or a MAW address and key typed by the administrator (rdl-sis keeps MAW only in its environment), through
     * the application settings with source "import" (versioned, audited without secret values).
     */
    @SuppressWarnings("unchecked")
    Map<String, Object> applySettings(UUID id, boolean smtp, String smtpFrom, MawInput maw, String reason) {
        UltraPrincipal me = actor();
        String r = OpsRules.reason(reason, true);
        Map<String, Object> row = openRow(id);
        Steps st = steps(row);
        boolean didSmtp = false;
        boolean didMaw = false;
        if (smtp) {
            Map<String, Object> found = null;
            for (Map<String, Object> j : java.util.Arrays.asList(st.snapshot, st.test)) {
                Map<String, Object> raw = j == null ? null : jobs.view((UUID) j.get("id")).orElse(null);
                if (raw != null && raw.get("result") instanceof Map<?, ?> res && res.get("smtp") instanceof Map<?, ?> sm
                        && Boolean.TRUE.equals(sm.get("present"))) {
                    found = (Map<String, Object>) sm;
                    break;
                }
            }
            if (found == null) {
                throw new DomainException.Invalid("smtp_not_found", "No rdl-sis SMTP settings were found by the source check");
            }
            String password = null;
            if (found.get("passwordSealed") instanceof String sealed) {
                password = unsealSmtp(sealed, (String) safeSecrets(id).get("sessionKey"));
            }
            Integer port = found.get("port") instanceof Number n ? n.intValue() : null;
            String security = Boolean.TRUE.equals(found.get("startTls")) ? "starttls" : port != null && port == 465 ? "tls" : "none";
            String username = found.get("username") == null ? null : found.get("username").toString();
            // sender: typed by the administrator, else rdl-sis' user name when it is an address, else the current one
            // (rdl-sis kept no separate sender; its SMTP user is often not an e-mail address)
            String from = smtpFrom != null && !smtpFrom.isBlank() ? smtpFrom.strip()
                    : username != null && username.contains("@") ? username : currentMailFrom();
            if (from == null) {
                throw new DomainException.Invalid("smtp_from_required",
                        "rdl-sis has no sender address and none is configured yet: enter the sender address");
            }
            settings.saveMail(new AppSettingsAdmin.MailInput(String.valueOf(found.get("host")), port, security,
                    Boolean.TRUE.equals(found.get("auth")) ? username : "", password, from), me.userId(), AppSettingsAdmin.IMPORT, r);
            didSmtp = true;
        }
        if (maw != null && maw.baseUrl() != null && !maw.baseUrl().isBlank()) {
            settings.saveMaw(new AppSettingsAdmin.MawInput(maw.baseUrl().strip(), maw.apiKey()), me.userId(), AppSettingsAdmin.IMPORT, r);
            didMaw = true;
        }
        if (!didSmtp && !didMaw) {
            throw new DomainException.Invalid("nothing_to_apply", "Choose the SMTP settings or enter a MAW address");
        }
        boolean fs = didSmtp;
        boolean fm = didMaw;
        tx.executeWithoutResult(s -> {
            store.markSettings(id, fs, fm, clock.instant());
            audit.record(AuditEntry.of("ops.import.settings", "ImportSession", id).withChanges(Map.of("smtp", fs, "maw", fm))
                    .withReason(r));
        });
        return session(id);
    }

    @SuppressWarnings("unchecked")
    private String currentMailFrom() {
        Object mail = settings.view().get("mail");
        Object from = mail instanceof Map<?, ?> m ? m.get("from") : null;
        return from instanceof String f && !f.isBlank() ? f : null;
    }

    static String unsealSmtp(String sealed, String sessionKey) {
        if (sessionKey == null) {
            throw new DomainException.Conflict("import_key_gone", "The session key is no longer available");
        }
        try {
            byte[] in = Base64.getDecoder().decode(sealed);
            Cipher c = Cipher.getInstance("AES/GCM/NoPadding");
            c.init(Cipher.DECRYPT_MODE, new SecretKeySpec(Base64.getDecoder().decode(sessionKey), "AES"),
                    new GCMParameterSpec(128, in, 0, 12));
            c.updateAAD(SMTP_AAD.getBytes(StandardCharsets.US_ASCII));
            return new String(c.doFinal(in, 12, in.length - 12), StandardCharsets.UTF_8);
        } catch (GeneralSecurityException | IllegalArgumentException e) {
            throw new DomainException.Invalid("smtp_password_unreadable", "The SMTP password could not be read; run the check again");
        }
    }

    /** POST approvals {type: import.migrate, params: {session}, reason, confirmation}: four-eyes (K30), MFA. */
    Map<String, Object> requestMigrate(Map<String, Object> params, String reason, String confirmation) {
        UltraPrincipal me = CurrentUser.require();
        if (mfaRequired && !me.mfaVerified()) {
            throw new DomainException.Forbidden("mfa_required", "An import needs an MFA-verified session");
        }
        Map<String, Object> p = OpsRules.fourEyesParams("import.migrate", params);
        String shortName = shortName();
        if (!OpsRules.importConfirmed(confirmation, shortName)) {
            throw new DomainException.Invalid("confirmation_mismatch", "Type the confirmation exactly: İÇE AKTAR"
                    + (shortName == null || shortName.isBlank() ? "" : " " + shortName.strip()));
        }
        UUID id = UUID.fromString(p.get("session").toString());
        Map<String, Object> row = openRow(id);
        Steps st = steps(row);
        if (!st.blockers.isEmpty()) {
            throw new DomainException.Conflict("import_not_ready", "The import cannot be approved yet: " + String.join(", ", st.blockers));
        }
        ops.requireAgent();
        Map<String, Object> view = ops.requestApproval("import.migrate", p, reason, confirmation);
        tx.executeWithoutResult(s -> {
            store.setJob(id, "approval_job", (UUID) view.get("id"), clock.instant());
            audit.record(AuditEntry.of("ops.import.migrate.requested", "ImportSession", id)
                    .withChanges(Map.of("opsJob", view.get("id").toString(), "codeMapVersion", row.get("code_map_version"))));
        });
        return view;
    }

    /** MIGRATE_FAILED → continuation of the approved migration (same approval; the backup is not taken twice). */
    Map<String, Object> resume(UUID id, String reason) {
        UltraPrincipal me = actor();
        if (mfaRequired && !me.mfaVerified()) {
            throw new DomainException.Forbidden("mfa_required", "Resuming the import needs an MFA-verified session");
        }
        String r = OpsRules.reason(reason, true);
        Map<String, Object> row = openRow(id);
        Steps st = steps(row);
        requireState(st, Set.of("MIGRATE_FAILED"));
        if (dataReplacedSince(st.migrate)) {
            throw new DomainException.Conflict("import_restored_since",
                    "The database was restored after this migration started; continuing it would re-apply the import");
        }
        continueMigration(id, st.migrate, r, me.userId(), "ops.import.resume");
        return session(id);
    }

    private void continueMigration(UUID id, Map<String, Object> last, String reason, UUID by, String action) {
        Map<String, Object> params = new LinkedHashMap<>();
        params.put("session", id.toString());
        if (last.get("agentJobId") != null) {
            params.put("resumeOf", last.get("agentJobId"));
        }
        UUID job = ops.submitContinuation("import.migrate", params, reason, action, by, (UUID) last.get("id"));
        tx.executeWithoutResult(s -> store.setMigrate(id, job, true, clock.instant()));
    }

    Map<String, Object> close(UUID id, String reason) {
        UltraPrincipal me = actor();
        String r = OpsRules.reason(reason, true);
        Map<String, Object> row = openRow(id);
        Steps st = steps(row);
        if (Set.of("APPROVAL_PENDING", "MIGRATING").contains(st.state)) {
            throw new DomainException.Conflict("import_invalid_state", "Withdraw the approval or wait for the migration first");
        }
        for (Map<String, Object> j : java.util.Arrays.asList(st.test, st.snapshot, st.plan)) {
            if (j != null && RUNNING.contains(j.get("state"))) {
                throw new DomainException.Conflict("import_job_running", "Wait until the running import job has finished");
            }
        }
        Instant now = clock.instant();
        boolean closed = Boolean.TRUE.equals(tx.execute(s -> {
            if (!store.close(id, me.userId(), r, now)) {
                return false;
            }
            audit.record(AuditEntry.of("ops.import.closed", "ImportSession", id).withChanges(Map.of("state", st.state)).withReason(r));
            return true;
        }));
        if (!closed) {
            throw new DomainException.Conflict("import_invalid_state", "The session is already closed");
        }
        if (agent.configured()) {
            try {
                UUID cleanup = ops.submitAs("import.cleanup", Map.of("session", id.toString()), r, "ops.import.cleanup",
                        me.userId(), "user", false);
                tx.executeWithoutResult(s -> store.setJob(id, "cleanup_job", cleanup, clock.instant()));
            } catch (RuntimeException e) {
                log.warn("import: cleanup of session {} not submitted: {}", id, e.toString());
            }
        }
        return session(id);
    }

    // ================================================================== report

    Map<String, Object> issues(UUID id, String severity, String code, int page, int size) {
        store.requireRow(id);
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("page", page);
        out.put("size", size);
        if (!store.toolSchema()) {
            out.put("items", List.of());
            out.put("total", 0);
            return out;
        }
        StringBuilder where = new StringBuilder(" where true");
        List<Object> args = new ArrayList<>();
        if (severity != null && !severity.isBlank()) {
            where.append(" and i.severity = ?");
            args.add(severity.strip().toUpperCase(java.util.Locale.ROOT));
        }
        if (code != null && !code.isBlank()) {
            where.append(" and i.code = ?");
            args.add(code.strip());
        }
        long total = store.count("select count(*) from migrate_rdlsis.issue i" + where, args.toArray());
        List<Object> pageArgs = new ArrayList<>(args);
        pageArgs.add(size);
        pageArgs.add((long) page * size);
        List<Map<String, Object>> items = new ArrayList<>();
        for (Map<String, Object> r : store.rows("""
                select i.phase, i.severity, i.entity, i.old_id, i.field, i.code, i.raw_value, i.detail
                from migrate_rdlsis.issue i""" + where + " order by i.phase, i.severity, i.entity, i.old_id limit ? offset ?",
                pageArgs.toArray())) {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("phase", r.get("phase"));
            m.put("severity", r.get("severity"));
            m.put("entity", r.get("entity"));
            m.put("oldId", r.get("old_id"));
            m.put("field", r.get("field"));
            m.put("code", r.get("code"));
            m.put("raw", r.get("raw_value"));
            m.put("detail", r.get("detail"));
            m.put("link", link((String) r.get("entity"), (String) r.get("old_id")));
            items.add(m);
        }
        out.put("items", items);
        out.put("total", total);
        return out;
    }

    /** Ultra record an issue is about: person (UUIDs kept), unit, publication or record (with the owner's person id). */
    Map<String, Object> link(String entity, String oldId) {
        if (oldId == null || entity == null) {
            return null;
        }
        List<Map<String, Object>> mapped = store.rows("""
                select entity, new_id from migrate_rdlsis.migration_map where old_id = ?
                  and entity in ('person', 'unit', 'publication', 'cv_record')
                order by case entity when 'publication' then 0 when 'cv_record' then 1 when 'person' then 2 else 3 end limit 1""", oldId);
        if (mapped.isEmpty()) {
            if (Set.of("user", "profile").contains(entity)) {
                List<Map<String, Object>> p = store.rows("select id from person where id::text = ?", oldId);
                return p.isEmpty() ? null : Map.of("kind", "person", "id", p.getFirst().get("id"));
            }
            return null;
        }
        String kind = (String) mapped.getFirst().get("entity");
        Object newId = mapped.getFirst().get("new_id");
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("kind", "cv_record".equals(kind) ? "record" : kind);
        m.put("id", newId);
        if ("publication".equals(kind)) {
            store.rows("""
                    select person_id from publication_contributor where publication_id = ? and person_id is not null
                    order by position limit 1""", newId).stream().findFirst().ifPresent(r -> m.put("personId", r.get("person_id")));
        } else if ("cv_record".equals(kind)) {
            store.rows("""
                    select person_id from record_participant where record_id = ? and person_id is not null
                    order by position limit 1""", newId).stream().findFirst().ifPresent(r -> m.put("personId", r.get("person_id")));
        }
        return m;
    }

    @SuppressWarnings("unchecked")
    Map<String, Object> report(UUID id) {
        Map<String, Object> row = store.requireRow(id);
        Steps st = steps(row);
        Map<String, Object> res = st.migrate != null && st.migrate.get("result") instanceof Map<?, ?> m
                ? (Map<String, Object>) m : Map.of();
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("migrated", "MIGRATED".equals(st.state) || "ROLLED_BACK".equals(st.state)
                || (st.migrate != null && "SUCCEEDED".equals(st.migrate.get("state"))));
        out.put("job", st.migrate == null ? null : Map.of("id", st.migrate.get("id"), "state", st.migrate.get("state")));
        out.put("counts", res.get("counts"));
        out.put("issues", res.get("issues"));
        out.put("diff", res.get("diff"));
        boolean tool = store.toolSchema();
        Map<String, Object> redirects = new LinkedHashMap<>();
        redirects.put("count", store.count("select count(*) from url_redirect where reason = 'LEGACY_RDLSIS'"));
        redirects.put("sample", store.rows("""
                select from_path as "from", to_path as "to" from url_redirect where reason = 'LEGACY_RDLSIS'
                order by from_path limit 10"""));
        out.put("redirects", redirects);
        Map<String, Object> baseline = new LinkedHashMap<>();
        baseline.put("seeded", store.count("select count(*) from maw_sync_state where baseline_seeded"));
        baseline.put("people", tool ? store.count("select count(*) from migrate_rdlsis.migration_map where entity = 'person'") : 0L);
        out.put("baseline", baseline);
        Map<String, Object> accounts = new LinkedHashMap<>();
        if (tool) {
            String base = """
                    from user_account a join migrate_rdlsis.migration_map m on m.entity = 'user' and m.new_id = a.id
                    where a.deleted_at is null""";
            accounts.put("invited", store.count("select count(*) " + base + " and a.status = 'INVITED'"));
            accounts.put("active", store.count("select count(*) " + base + " and a.status = 'ACTIVE'"));
            accounts.put("disabled", store.count("select count(*) " + base + " and a.status = 'DISABLED'"));
            accounts.put("passwordsKept", store.count("select count(*) " + base + " and a.password_hash is not null"));
        }
        out.put("accounts", accounts);
        out.put("backupId", st.backupId);
        Map<String, Object> rollback = new LinkedHashMap<>();
        Instant target = "MIGRATED".equals(st.state) ? backupEnd(st.backupId) : null;
        rollback.put("available", st.backupId != null && "MIGRATED".equals(st.state) && target != null);
        rollback.put("backup", st.backupId);
        rollback.put("targetTime", target == null ? null : target.toString());
        rollback.put("approval", st.rollback == null ? null : Map.of("id", st.rollback.get("id"), "state", st.rollback.get("state")));
        out.put("rollback", rollback);
        return out;
    }

    /**
     * The point a rollback restores to: the end of the pre-migration backup (the agent's completedAt). Without a
     * target time a restore replays every archived WAL segment, which would re-apply the migration; null when the
     * agent cannot be asked or no longer lists the backup as valid (the rollback is then not offered).
     */
    private Instant backupEnd(String backupId) {
        if (backupId == null) {
            return null;
        }
        try {
            for (JsonNode b : agent.get("/v1/backups", Map.of()).path("backups")) {
                if (backupId.equals(OpsService.text(b, "id")) && "valid".equals(OpsService.text(b, "status"))) {
                    return OpsService.time(b, "completedAt");
                }
            }
        } catch (RuntimeException e) {
            log.warn("import report: backup list unavailable: {}", e.toString());
        }
        return null;
    }

    // ================================================================== scheduler

    /**
     * Every open session: wipe the rdl-sis password once a snapshot exists, adopt an approved request as the
     * migration job, and continue a migration interrupted by an agent restart (same approval, at most
     * {@value #MAX_AUTO_RESUMES} times).
     */
    void advance() {
        Optional<Map<String, Object>> open = store.open();
        if (open.isEmpty() || !agent.configured()) {
            return;
        }
        Map<String, Object> row = open.get();
        UUID id = (UUID) row.get("id");
        Steps st = steps(row);
        if ("SUCCEEDED".equals(state(st.snapshot))) {
            Map<String, Object> secrets = safeSecrets(id);
            if (secrets.get("password") != null) {
                Map<String, Object> keep = new LinkedHashMap<>(secrets);
                keep.remove("password");
                tx.executeWithoutResult(s -> {
                    store.setSecret(id, importJobs.seal(keep), clock.instant());
                    audit.record(AuditEntry.of("ops.import.source_password_wiped", "ImportSession", id)
                            .withReason("snapshot taken; the rdl-sis password is no longer needed"));
                });
            }
        }
        if (st.migrate != null && !st.migrate.get("id").equals(row.get("migrate_job"))) {
            tx.executeWithoutResult(s -> store.setMigrate(id, (UUID) st.migrate.get("id"), true, clock.instant()));
        }
        if ("MIGRATE_FAILED".equals(st.state) && "interrupted".equals(st.migrate.get("errorCode"))
                && ((Number) row.get("migrate_attempts")).intValue() <= MAX_AUTO_RESUMES) {
            if (dataReplacedSince(st.migrate)) {
                log.debug("import: session {} not continued: the database was restored after the interrupted run", id);
                return;
            }
            log.info("import: migration of session {} was interrupted by an agent restart; continuing", id);
            continueMigration(id, st.migrate, "automatic continuation after an agent restart (O9)", null, "ops.import.auto_resume");
        }
    }

    /**
     * True when a restore (or another job that replaces the database) was submitted to the agent after the given
     * migration job: the rows of a restored database show that job as interrupted, but continuing it would re-apply
     * the import over the rollback (found in the O9 lab: the scheduler resumed before the restore job was adopted).
     * The agent's job list survives the restore, so it is asked rather than this database. Unknown → true.
     */
    private boolean dataReplacedSince(Map<String, Object> job) {
        Instant since = instant(job.get("requestedAt"));
        try {
            for (String type : OpsService.DATA_REPLACING) {
                for (JsonNode j : agent.get("/v1/jobs", Map.of("type", type, "limit", "20")).path("jobs")) {
                    Instant created = OpsService.time(j, "createdAt");
                    if (type.equals(OpsService.text(j, "type")) && (since == null || created == null || created.isAfter(since))) {
                        return true;
                    }
                }
            }
            return false;
        } catch (RuntimeException e) {
            log.debug("import: agent job list unavailable ({})", e.toString());
            return true;
        }
    }

    // ================================================================== helpers

    private Map<String, Object> openRow(UUID id) {
        Map<String, Object> row = store.requireRow(id);
        if (row.get("closed_at") != null) {
            throw new DomainException.Conflict("import_invalid_state", "The import session is closed");
        }
        return row;
    }

    private static void requireState(Steps st, Set<String> allowed) {
        if (!allowed.contains(st.state)) {
            throw new DomainException.Conflict("import_invalid_state", "Not possible in state " + st.state);
        }
    }

    private Map<String, Object> safeSecrets(UUID id) {
        try {
            return importJobs.secrets(id);
        } catch (RuntimeException e) {
            log.warn("import: session {} secrets unreadable ({})", id, e.getClass().getSimpleName());
            return Map.of();
        }
    }

    @SuppressWarnings("unchecked")
    private static String sourceKind(Map<String, Object> row) {
        return String.valueOf(Json.read(String.valueOf(row.get("source")), Map.class).get("kind"));
    }

    static Map<String, Object> source(SourceInput in, Map<String, Object> old) {
        if (in == null || in.kind() == null) {
            throw new DomainException.Invalid("invalid_source", "source.kind must be connection or upload");
        }
        Map<String, Object> s = new LinkedHashMap<>();
        switch (in.kind()) {
            case "connection" -> {
                if (in.host() == null || !HOST.matcher(in.host().strip()).matches()) {
                    throw new DomainException.Invalid("invalid_source", "Invalid host name");
                }
                int port = in.port() == null ? 5432 : in.port();
                if (port < 1 || port > 65535) {
                    throw new DomainException.Invalid("invalid_source", "Port must be 1–65535");
                }
                if (in.database() == null || !IDENT.matcher(in.database()).matches()) {
                    throw new DomainException.Invalid("invalid_source", "Invalid database name");
                }
                if (in.username() == null || !IDENT.matcher(in.username()).matches()) {
                    throw new DomainException.Invalid("invalid_source", "Invalid user name");
                }
                String tls = in.tls() == null ? "prefer" : in.tls();
                if (!TLS.contains(tls)) {
                    throw new DomainException.Invalid("invalid_source", "tls must be one of " + TLS);
                }
                s.put("kind", "connection");
                s.put("host", in.host().strip());
                s.put("port", port);
                s.put("database", in.database());
                s.put("username", in.username());
                s.put("tls", tls);
                if (in.caPem() != null && !in.caPem().isBlank()) {
                    String pem = in.caPem().strip();
                    if (pem.length() > 16384 || !pem.startsWith("-----BEGIN CERTIFICATE-----") || !pem.contains("-----END CERTIFICATE-----")) {
                        throw new DomainException.Invalid("invalid_source", "The CA must be PEM certificates (at most 16 KiB)");
                    }
                    s.put("caPem", pem + "\n");
                } else if (in.caPem() == null && old != null && "connection".equals(old.get("kind")) && old.get("caPem") != null) {
                    s.put("caPem", old.get("caPem"));
                }
            }
            case "upload" -> {
                s.put("kind", "upload");
                if (old != null && old.get("upload") != null) {
                    s.put("upload", old.get("upload"));
                }
            }
            default -> throw new DomainException.Invalid("invalid_source", "source.kind must be connection or upload");
        }
        return s;
    }

    static Map<String, Object> options(OptionsInput in) {
        OptionsInput o = in == null ? new OptionsInput(null, null, null, null, null) : in;
        String locale = o.locale() == null ? "tr" : o.locale();
        if (!List.of("tr", "en", "az").contains(locale)) {
            throw new DomainException.Invalid("invalid_options", "locale must be tr, en or az");
        }
        String passwords = o.passwords() == null ? "keep" : o.passwords();
        if (!List.of("keep", "invite").contains(passwords)) {
            throw new DomainException.Invalid("invalid_options", "passwords must be keep or invite");
        }
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("locale", locale);
        m.put("passwords", passwords);
        if (o.migrationDate() != null && !o.migrationDate().isBlank()) {
            try {
                m.put("migrationDate", LocalDate.parse(o.migrationDate().strip()).toString());
            } catch (DateTimeParseException e) {
                throw new DomainException.Invalid("invalid_options", "migrationDate must be YYYY-MM-DD");
            }
        } else {
            m.put("migrationDate", null);
        }
        m.put("maintenance", !Boolean.FALSE.equals(o.maintenance()));
        m.put("importSmtp", Boolean.TRUE.equals(o.importSmtp()));
        return m;
    }

    static String password(String p) {
        if (p.getBytes(StandardCharsets.UTF_8).length > 1024) {
            throw new DomainException.Invalid("invalid_source", "The password is longer than 1024 bytes");
        }
        return p;
    }

    static String fileName(String name) {
        if (name == null || name.isBlank()) {
            return "rdl-sis.dump";
        }
        String n = name.replace('\\', '/');
        n = n.substring(n.lastIndexOf('/') + 1).replaceAll("[^\\p{L}\\p{N}._ -]", "_");
        return n.length() > 200 ? n.substring(0, 200) : n;
    }

    private String shortName() {
        return institution.current().map(InstitutionInfo.Institution::shortName).orElse(null);
    }

    private UltraPrincipal actor() {
        UltraPrincipal me = CurrentUser.require();
        rateLimiter.hit("ops-action", me.userId().toString(), 30, Duration.ofMinutes(1));
        return me;
    }

    private static String state(Map<String, Object> job) {
        return job == null ? null : (String) job.get("state");
    }

    private static UUID uuid(Object o) {
        return o instanceof UUID u ? u : null;
    }

    /** a strictly after b (instants or ISO strings); a null b counts as earlier. */
    private static boolean after(Object a, Object b) {
        Instant ia = instant(a);
        Instant ib = instant(b);
        return ia != null && (ib == null || ia.isAfter(ib));
    }

    static Instant instant(Object v) {
        if (v instanceof Timestamp t) {
            return t.toInstant();
        }
        if (v instanceof java.time.OffsetDateTime o) {
            return o.toInstant();
        }
        if (v instanceof Instant i) {
            return i;
        }
        if (v instanceof String s) {
            try {
                return Instant.parse(s);
            } catch (DateTimeParseException e) {
                return null;
            }
        }
        return null;
    }
}
