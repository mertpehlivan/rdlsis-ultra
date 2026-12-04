package net.rdlultra.ops.internal;

import net.rdlultra.access.AccessService;
import net.rdlultra.access.Permission;
import net.rdlultra.audit.AuditEntry;
import net.rdlultra.audit.AuditLog;
import net.rdlultra.ops.OpsEvents;
import net.rdlultra.shared.domain.DomainException;
import net.rdlultra.shared.domain.Ids;
import net.rdlultra.shared.json.Json;
import net.rdlultra.shared.security.CurrentUser;
import net.rdlultra.shared.security.RateLimiter;
import net.rdlultra.shared.security.UltraPrincipal;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.JsonNode;

import java.sql.Timestamp;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.format.DateTimeParseException;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * Operations through the host agent (docs/spec/agent-protocol.md "API side"). The agent executes and owns job state;
 * this service decides who may do what (platform.ops.manage + MFA at the controller, four-eyes here), records every
 * request in {@code ops_job}, mirrors the agent's state, audits every action and publishes notification events.
 */
@Service
class OpsService {

    private static final Logger log = LoggerFactory.getLogger(OpsService.class);
    /** A submission the agent never confirmed (API crash mid-call) is resolved after this long. */
    static final Duration SUBMIT_GRACE = Duration.ofMinutes(2);

    private final AgentClient agent;
    private final OpsStore store;
    private final BackupFilesView files;
    private final AuditLog audit;
    private final AccessService access;
    private final ApplicationEventPublisher events;
    private final TransactionTemplate tx;
    private final RateLimiter rateLimiter;
    private final Clock clock;
    private final boolean mfaRequired;
    private final int actionsPerMinute;

    OpsService(AgentClient agent, OpsStore store, BackupFilesView files, AuditLog audit, AccessService access,
               ApplicationEventPublisher events, TransactionTemplate tx, RateLimiter rateLimiter, Clock clock,
               @Value("${app.security.require-mfa-for-privileged:true}") boolean mfaRequired,
               @Value("${app.ops.actions-per-minute:30}") int actionsPerMinute) {
        this.agent = agent;
        this.store = store;
        this.files = files;
        this.audit = audit;
        this.access = access;
        this.events = events;
        this.tx = tx;
        this.rateLimiter = rateLimiter;
        this.clock = clock;
        this.mfaRequired = mfaRequired;
        this.actionsPerMinute = actionsPerMinute;
    }

    boolean agentConfigured() {
        return agent.configured();
    }

    // ================================================================== queries

    Map<String, Object> status() {
        Map<String, Object> m = base();
        JsonNode st = null;
        if (agent.configured()) {
            try {
                st = agent.get("/v1/status", Map.of());
            } catch (AgentException e) {
                m.put("agentError", e.apiCode());
            }
        }
        m.put("agentReachable", st != null);
        m.put("agent", st);
        BackupFilesView.Status f = files.status();
        Map<String, Object> bf = new LinkedHashMap<>();
        bf.put("configured", f.configured());
        bf.put("latest", f.latest());
        bf.put("latestAgeSeconds", f.latestAgeSeconds());
        bf.put("walAgeSeconds", f.wal() == null ? null : f.wal().newestAgeSeconds());
        bf.put("warnings", f.warnings());
        m.put("backupFiles", bf);
        m.put("pendingApprovals", store.countState("PENDING_APPROVAL"));
        m.put("activeJobs", store.countState("QUEUED") + store.countState("RUNNING"));
        m.put("policy", policy());
        return m;
    }

    /** Which operations the agent implements (UI: "coming in phase Ox"); static closed list when it cannot be asked. */
    Map<String, Object> capabilities() {
        Map<String, Object> m = base();
        if (agent.configured()) {
            try {
                JsonNode ops = agent.get("/v1/ops", Map.of());
                m.put("source", "agent");
                m.put("operations", ops.path("operations"));
                return m;
            } catch (AgentException e) {
                m.put("agentError", e.apiCode());
            }
        }
        m.put("source", "static");
        m.put("operations", OpsRules.CATALOGUE.stream().map(o -> {
            Map<String, Object> r = new LinkedHashMap<>();
            r.put("type", o.type());
            r.put("kind", o.kind());
            r.put("destructive", o.destructive());
            r.put("fourEyes", o.fourEyes());
            if (o.fourEyesWhen() != null) {
                r.put("fourEyesWhen", o.fourEyesWhen());
            }
            r.put("implemented", "O1".equals(o.phase()));
            r.put("phase", o.phase());
            return r;
        }).toList());
        return m;
    }

    Map<String, Object> services(boolean stats) {
        Map<String, Object> m = base();
        Object list = List.of();
        if (agent.configured()) {
            try {
                list = agent.get("/v1/services", stats ? Map.of("stats", "1") : Map.of()).path("services");
            } catch (AgentException e) {
                m.put("agentError", e.apiCode());
            }
        }
        m.put("restartable", OpsRules.RESTARTABLE);
        m.put("services", list);
        return m;
    }

    /** One-shot tail of a service's (redacted) log lines. */
    JsonNode serviceLogTail(String service, int tail, Long since) {
        requireAgent();
        String name = service(service);
        Map<String, String> q = new LinkedHashMap<>();
        q.put("tail", Integer.toString(Math.clamp(tail, 1, 5000)));
        if (since != null && since > 0) {
            q.put("since", Long.toString(since));
        }
        audit.record(AuditEntry.of("ops.logs.view", "Service", name).withChanges(Map.of("tail", tail)));
        return agent.get("/v1/services/" + name + "/logs", q);
    }

    void auditLogStream(String service) {
        audit.record(AuditEntry.of("ops.logs.stream", "Service", service));
    }

    static String service(String s) {
        if (s == null || !OpsRules.SERVICE.matcher(s).matches()) {
            throw new DomainException.Invalid("invalid_service", "Invalid service name");
        }
        return s;
    }

    /**
     * Backup list: the read-only backup directory view (fields unchanged since F8, K33 fallback) plus the agent's
     * authoritative list (status, manifest authentication, verification) under {@code agent}.
     */
    @SuppressWarnings("unchecked")
    Map<String, Object> backups() {
        Map<String, Object> m = new LinkedHashMap<>(Json.MAPPER.convertValue(files.status(), Map.class));
        m.putAll(base());
        JsonNode list = null;
        if (agent.configured()) {
            try {
                list = agent.get("/v1/backups", Map.of());
            } catch (AgentException e) {
                m.put("agentError", e.apiCode());
            }
        }
        m.put("agent", list);
        return m;
    }

    Map<String, Object> heartbeatPreview() {
        Map<String, Object> m = base();
        OpsStore.Policy p = store.policy();
        m.put("enabled", p.heartbeatEnabled());
        JsonNode preview = null;
        if (agent.configured()) {
            try {
                preview = agent.get("/v1/heartbeat/preview", Map.of());
            } catch (AgentException e) {
                m.put("agentError", e.apiCode());
            }
        }
        if (preview == null) {
            m.put("agentEnabled", null);
            m.put("endpoint", null);
            m.put("payload", null);
            m.put("schemaValid", null);
            m.put("violations", List.of());
            return m;
        }
        JsonNode payload = preview.get("payload");
        List<String> violations = HeartbeatSchema.violations(payload);
        if (!violations.isEmpty()) {
            log.warn("Heartbeat preview violates {}: {}", HeartbeatSchema.SCHEMA, violations);
        }
        m.put("agentEnabled", preview.path("enabled").asBoolean(true));
        m.put("endpoint", HeartbeatSchema.text(preview.get("endpoint")));
        m.put("payload", payload);
        m.put("schemaValid", violations.isEmpty());
        m.put("violations", violations);
        return m;
    }

    // ================================================================== jobs

    Map<String, Object> jobs(String state, String type, int page, int size) {
        Map<String, Object> m = base();
        m.put("items", store.list(state, type, false, page, size));
        m.put("page", page);
        m.put("size", size);
        m.put("total", store.count(state, type, false));
        return m;
    }

    /** Job record with the live agent job (steps, lastSeq) when the agent can be asked. */
    Map<String, Object> job(UUID id) {
        store.requireRow(id);
        JsonNode live = null;
        String error = null;
        try {
            live = refresh(id);
        } catch (AgentException e) {
            error = e.apiCode();
        }
        Map<String, Object> v = new LinkedHashMap<>(store.requireView(id));
        v.put("agentConfigured", agent.configured());
        v.put("agentError", error);
        v.put("agentJob", live);
        return v;
    }

    JsonNode jobLogs(UUID id, long after, int wait, int limit) {
        String agentId = agentJobId(id);
        Map<String, String> q = new LinkedHashMap<>();
        q.put("after", Long.toString(Math.max(0, after)));
        q.put("limit", Integer.toString(Math.clamp(limit, 1, 5000)));
        int w = Math.clamp(wait, 0, 30);
        q.put("wait", Integer.toString(w));
        JsonNode r = agent.get("/v1/jobs/" + AgentClient.segment(agentId) + "/logs", q, Duration.ofSeconds(w + 10L), 0);
        if (r.path("terminal").asBoolean(false)) {
            try {
                refresh(id);
            } catch (AgentException e) {
                log.debug("mirror refresh after terminal log page failed: {}", e.apiCode());
            }
        }
        return r;
    }

    String agentJobId(UUID id) {
        Map<String, Object> row = store.requireRow(id);
        Object a = row.get("agent_job_id");
        if (a == null) {
            throw new DomainException.Conflict("job_not_submitted", "The job has not reached the agent");
        }
        requireAgent();
        return a.toString();
    }

    Map<String, Object> cancel(UUID id, String reason) {
        UltraPrincipal me = actor();
        String r = OpsRules.reason(reason, true);
        Map<String, Object> row = store.requireRow(id);
        String state = (String) row.get("state");
        Instant now = clock.instant();
        if ("PENDING_APPROVAL".equals(state)) {
            boolean done = Boolean.TRUE.equals(tx.execute(s -> {
                if (!store.close(id, "WITHDRAWN", me.userId(), r, now)) {
                    return false;
                }
                audit.record(AuditEntry.of("ops.approval.withdrawn", "OpsJob", id)
                        .withChanges(Map.of("operation", row.get("op_type"))).withReason(r));
                return true;
            }));
            if (!done) {
                throw new DomainException.Conflict("approval_not_pending", "The request is no longer pending");
            }
            return store.requireView(id);
        }
        if (!"QUEUED".equals(state) && !"RUNNING".equals(state)) {
            throw new DomainException.Conflict("job_terminal", "The job has already finished");
        }
        String agentId = agentJobId(id);
        JsonNode job = agent.post("/v1/jobs/" + AgentClient.segment(agentId) + "/cancel",
                Map.of("requestedBy", actorRef(me.userId()), "reason", r), Ids.newId().toString()).body();
        tx.executeWithoutResult(s -> {
            store.markCancelRequested(id, me.userId(), now);
            audit.record(AuditEntry.of("ops.job.cancel", "OpsJob", id)
                    .withChanges(Map.of("operation", row.get("op_type"), "agentJobId", agentId)).withReason(r));
        });
        apply(id, job);
        return store.requireView(id);
    }

    /**
     * Agent jobs as the agent lists them (includes break-glass CLI jobs that have no API record), with
     * {@code requestedByName} / {@code approvedByName} for {@code user:<uuid>} actors.
     */
    @SuppressWarnings("unchecked")
    Map<String, Object> agentJobs(String type, String state, int limit, String before) {
        requireAgent();
        Map<String, String> q = new LinkedHashMap<>();
        if (type != null && !type.isBlank()) {
            q.put("type", AgentClient.segment(type));
        }
        if (state != null && !state.isBlank()) {
            q.put("state", AgentClient.segment(state));
        }
        q.put("limit", Integer.toString(Math.clamp(limit, 1, 200)));
        if (before != null && !before.isBlank()) {
            q.put("before", AgentClient.segment(before));
        }
        Map<String, Object> res = Json.MAPPER.convertValue(agent.get("/v1/jobs", q), Map.class);
        if (res != null && res.get("jobs") instanceof List<?> jobs) {
            List<String> refs = new java.util.ArrayList<>();
            for (Object j : jobs) {
                if (j instanceof Map<?, ?> m) {
                    refs.add(String.valueOf(m.get("requestedBy")));
                    refs.add(String.valueOf(m.get("approvedBy")));
                }
            }
            Map<String, String> names = store.displayNames(refs);
            for (Object j : jobs) {
                if (j instanceof Map<?, ?> m) {
                    Map<String, Object> job = (Map<String, Object>) m;
                    job.put("requestedByName", names.get(String.valueOf(job.get("requestedBy"))));
                    job.put("approvedByName", names.get(String.valueOf(job.get("approvedBy"))));
                }
            }
        }
        return res;
    }

    /** Display name of an opaque actor reference ({@code user:<uuid>}); null for CLI and unknown actors. */
    String actorName(Object actorRef) {
        return actorRef instanceof String s ? store.displayNames(List.of(s)).get(s) : null;
    }

    void auditArtifactDownload(UUID id, String agentJobId) {
        audit.record(AuditEntry.of("ops.artifact.download", "OpsJob", id).withChanges(Map.of("agentJobId", agentJobId)));
    }

    // ================================================================== actions (submit a job)

    Map<String, Object> restart(String service, String reason) {
        String name = OpsRules.restartable(service);
        String r = OpsRules.reason(reason, true);
        return submitNew("service.restart", Map.of("service", name), r, "ops.service.restart");
    }

    Map<String, Object> maintenance(boolean on, String reason, String message) {
        String r = OpsRules.reason(reason, true);
        Map<String, Object> params = new LinkedHashMap<>();
        if (on && message != null && !message.isBlank()) {
            if (message.strip().codePointCount(0, message.strip().length()) > 500) {
                throw new DomainException.Invalid("message_too_long", "The maintenance message is longer than 500 characters");
            }
            params.put("message", message.strip());
        }
        return submitNew(on ? "maintenance.on" : "maintenance.off", params, r, on ? "ops.maintenance.on" : "ops.maintenance.off");
    }

    Map<String, Object> runBackup(String reason) {
        return submitNew("backup.run", Map.of(), OpsRules.reason(reason, true), "ops.backup.run");
    }

    Map<String, Object> verifyBackup(String backupId, String reason) {
        String id = OpsRules.backupId(backupId);
        return submitNew("backup.verify", Map.of("backup", id), OpsRules.reason(reason, false), "ops.backup.verify");
    }

    Map<String, Object> diagBundle(String reason, Integer logLines) {
        Map<String, Object> params = new LinkedHashMap<>();
        if (logLines != null) {
            if (logLines < 1 || logLines > 5000) {
                throw new DomainException.Invalid("invalid_params", "logLines must be between 1 and 5000");
            }
            params.put("logLines", logLines);
        }
        return submitNew("diag.bundle", params, OpsRules.reason(reason, false), "ops.diag.bundle");
    }

    Map<String, Object> breakLock(String reason) {
        UltraPrincipal me = actor();
        String r = OpsRules.reason(reason, true);
        requireAgent();
        JsonNode res = agent.post("/v1/lock/break", Map.of("requestedBy", actorRef(me.userId()), "reason", r),
                Ids.newId().toString()).body();
        audit.record(AuditEntry.of("ops.lock.break", "OpsLock", "agent").withChanges(Map.of("broken", res.path("broken")
                .toString())).withReason(r));
        Map<String, Object> m = base();
        m.put("broken", res.get("broken"));
        return m;
    }

    /** Records the request (who, why), then submits it with Idempotency-Key = ops job id; agent problems are rethrown. */
    private Map<String, Object> submitNew(String type, Map<String, Object> params, String reason, String auditAction) {
        requireAgent(); // nothing is recorded for an installation without an agent
        UltraPrincipal me = actor();
        UUID id = Ids.newId();
        Instant now = clock.instant();
        tx.executeWithoutResult(s -> {
            store.insert(new OpsStore.NewJob(id, type, params, reason, me.userId(), now, "SUBMITTING", false, null, null, null));
            Map<String, Object> details = new LinkedHashMap<>(params);
            details.put("operation", type);
            audit.record(AuditEntry.of(auditAction, "OpsJob", id).withChanges(details).withReason(reason));
        });
        submit(id, true);
        return store.requireView(id);
    }

    /** Sends a recorded job (state SUBMITTING) to the agent. */
    @SuppressWarnings("unchecked")
    private void submit(UUID id, boolean rethrow) {
        Map<String, Object> row = store.requireRow(id);
        String type = (String) row.get("op_type");
        Map<String, Object> params = Json.read(String.valueOf(row.get("params")), Map.class);
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("type", type);
        body.put("params", params);
        body.put("requestedBy", actorRef((UUID) row.get("requested_by")));
        body.put("reason", row.get("reason") == null ? "" : row.get("reason"));
        if (row.get("approval_mode") != null) {
            body.put("approvedBy", actorRef((UUID) row.get("approved_by")));
            body.put("approvalMode", row.get("approval_mode"));
        }
        try {
            AgentClient.Posted p = agent.post("/v1/jobs", body, id.toString());
            store.markSubmitted(id, text(p.body(), "id"), text(p.body(), "state"), clock.instant());
            apply(id, p.body());
        } catch (AgentException e) {
            Instant now = clock.instant();
            tx.executeWithoutResult(s -> {
                store.markSubmitFailed(id, e.apiCode(), e.getMessage(), phaseOf(type, e), now);
                audit.record(AuditEntry.of("ops.job.submit_failed", "OpsJob", id)
                        .withChanges(Map.of("operation", type, "code", e.apiCode())));
                if (row.get("approval_mode") != null && store.claimNotification(id, now)) {
                    // the approval happened; requester and approver learn that it could not run
                    events.publishEvent(new OpsEvents.JobFinished(id, type, "SUBMIT_FAILED", false, e.apiCode(),
                            (UUID) row.get("requested_by"), (UUID) row.get("approved_by")));
                }
            });
            if (rethrow) {
                throw e;
            }
        }
    }

    // ================================================================== four-eyes (K30)

    Map<String, Object> approvals(String state, int page, int size) {
        Map<String, Object> m = base();
        m.put("items", store.list(state, null, true, page, size));
        m.put("page", page);
        m.put("size", size);
        m.put("total", store.count(state, null, true));
        m.put("policy", policy());
        return m;
    }

    /**
     * Records a four-eyes operation. Policy four-eyes on (default): PENDING_APPROVAL for 24 h and every other operator
     * is notified. Policy off (single-admin institution, K30): submitted at once with approvalMode "single", audited as
     * a single approval. Operations the agent does not implement yet end as SUBMIT_FAILED / not_implemented.
     */
    Map<String, Object> requestApproval(String type, Map<String, Object> params, String reason) {
        UltraPrincipal me = actor();
        String t = type == null ? "" : type.strip();
        Map<String, Object> p = OpsRules.fourEyesParams(t, params);
        String r = OpsRules.reason(reason, true);
        UUID id = Ids.newId();
        Instant now = clock.instant();
        boolean fourEyes = store.policy().fourEyes();
        tx.executeWithoutResult(s -> {
            if (fourEyes) {
                store.insert(new OpsStore.NewJob(id, t, p, r, me.userId(), now, "PENDING_APPROVAL", true, null, null,
                        OpsRules.expiresAt(now)));
                Map<String, Object> d = new LinkedHashMap<>(p);
                d.put("operation", t);
                d.put("expiresAt", OpsRules.expiresAt(now).toString());
                audit.record(AuditEntry.of("ops.approval.requested", "OpsJob", id).withChanges(d).withReason(r));
                events.publishEvent(new OpsEvents.ApprovalRequested(id, t, me.userId()));
            } else {
                store.insert(new OpsStore.NewJob(id, t, p, r, me.userId(), now, "SUBMITTING", true, "single", me.userId(), null));
                Map<String, Object> d = new LinkedHashMap<>(p);
                d.put("operation", t);
                d.put("approvalMode", "single");
                audit.record(AuditEntry.of("ops.approval.single", "OpsJob", id).withChanges(d)
                        .withReason(limit("single approval (four-eyes disabled by policy): " + r, 1000)));
            }
        });
        if (!fourEyes) {
            submit(id, false);
        }
        return store.requireView(id);
    }

    Map<String, Object> decide(UUID id, String decision, String note) {
        UltraPrincipal me = actor();
        if (mfaRequired && !me.mfaVerified()) {
            throw new DomainException.Forbidden("mfa_required", "Approvals need an MFA-verified session");
        }
        String d = decision == null ? "" : decision.strip().toUpperCase(java.util.Locale.ROOT);
        if (!d.equals("APPROVE") && !d.equals("REJECT")) {
            throw new DomainException.Invalid("invalid_decision", "decision must be APPROVE or REJECT");
        }
        String n = note == null || note.isBlank() ? null : note.strip();
        if (n != null && n.length() > 1000) {
            throw new DomainException.Invalid("note_too_long", "The note is longer than 1000 characters");
        }
        Map<String, Object> row = store.requireRow(id);
        if (!Boolean.TRUE.equals(row.get("four_eyes"))) {
            throw new DomainException.NotFound("Approval", id);
        }
        if (!"PENDING_APPROVAL".equals(row.get("state"))) {
            throw new DomainException.Conflict("approval_not_pending", "The request is no longer pending");
        }
        if (OpsRules.expired(instant(row.get("expires_at")), clock)) {
            expire(id);
            throw new DomainException.Conflict("approval_expired", "The 24-hour approval window has elapsed");
        }
        if (me.userId().equals(row.get("requested_by"))) {
            throw new DomainException.Forbidden("four_eyes_same_user",
                    "A second administrator must decide; the requester cannot approve their own request");
        }
        Instant now = clock.instant();
        String type = (String) row.get("op_type");
        if (d.equals("REJECT")) {
            boolean ok = Boolean.TRUE.equals(tx.execute(s -> {
                if (!store.close(id, "REJECTED", me.userId(), n, now)) {
                    return false;
                }
                audit.record(AuditEntry.of("ops.approval.rejected", "OpsJob", id)
                        .withChanges(Map.of("operation", type)).withReason(n));
                return true;
            }));
            if (!ok) {
                throw new DomainException.Conflict("approval_not_pending", "The request is no longer pending");
            }
            return store.requireView(id);
        }
        boolean ok = Boolean.TRUE.equals(tx.execute(s -> {
            if (!store.approve(id, me.userId(), n, now)) {
                return false;
            }
            audit.record(AuditEntry.of("ops.approval.approved", "OpsJob", id)
                    .withChanges(Map.of("operation", type, "approvalMode", "four-eyes",
                            "requestedBy", row.get("requested_by").toString())).withReason(n));
            return true;
        }));
        if (!ok) {
            throw new DomainException.Conflict("approval_not_pending", "The request is no longer pending");
        }
        submit(id, false);
        return store.requireView(id);
    }

    private void expire(UUID id) {
        tx.executeWithoutResult(s -> {
            if (store.close(id, "EXPIRED", null, "approval window elapsed", clock.instant())) {
                audit.record(AuditEntry.of("ops.approval.expired", "OpsJob", id)
                        .withReason("K30: no second approval within 24 h"));
            }
        });
    }

    /** Scheduled: PENDING_APPROVAL older than 24 h → EXPIRED. */
    int expireDue() {
        List<UUID> due = store.dueForExpiry(clock.instant());
        due.forEach(this::expire);
        return due.size();
    }

    // ================================================================== policy

    Map<String, Object> policy() {
        OpsStore.Policy p = store.policy();
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("fourEyes", p.fourEyes());
        m.put("heartbeatEnabled", p.heartbeatEnabled());
        m.put("updatedAt", p.updatedAt());
        m.put("operators", access.usersWith(Permission.PLATFORM_OPS_MANAGE).size());
        return m;
    }

    Map<String, Object> updatePolicy(Boolean fourEyes, Boolean heartbeatEnabled, String reason) {
        UltraPrincipal me = actor();
        OpsStore.Policy cur = store.policy();
        boolean fe = fourEyes == null ? cur.fourEyes() : fourEyes;
        boolean hb = heartbeatEnabled == null ? cur.heartbeatEnabled() : heartbeatEnabled;
        if (fe == cur.fourEyes() && hb == cur.heartbeatEnabled()) {
            return policy();
        }
        String r = OpsRules.reason(reason, true);
        tx.executeWithoutResult(s -> {
            store.savePolicy(fe, hb, me.userId(), clock.instant());
            Map<String, Object> changes = new LinkedHashMap<>();
            if (fe != cur.fourEyes()) {
                changes.put("fourEyes", List.of(cur.fourEyes(), fe));
            }
            if (hb != cur.heartbeatEnabled()) {
                changes.put("heartbeatEnabled", List.of(cur.heartbeatEnabled(), hb));
            }
            String action = cur.fourEyes() && !fe ? "ops.policy.four_eyes_disabled" : "ops.policy.update";
            audit.record(AuditEntry.of(action, "OpsPolicy", "1").withChanges(changes).withReason(r));
        });
        return policy();
    }

    // ================================================================== agent state mirror

    /**
     * Re-reads the agent job of a non-terminal record and mirrors it; resolves submissions the agent never confirmed
     * (looked up by Idempotency-Key = record id). Returns the live agent job, or null when there is none to ask.
     */
    JsonNode refresh(UUID id) {
        Map<String, Object> row = store.requireRow(id);
        String state = (String) row.get("state");
        Object agentId = row.get("agent_job_id");
        if (!agent.configured()) {
            return null;
        }
        if (agentId != null) {
            JsonNode job = agent.get("/v1/jobs/" + AgentClient.segment(agentId.toString()), Map.of());
            if (!OpsStore.TERMINAL.contains(state)) {
                apply(id, job);
            }
            return job;
        }
        if ("SUBMITTING".equals(state)) {
            Instant since = instant(row.get("updated_at"));
            if (since != null && since.plus(SUBMIT_GRACE).isBefore(clock.instant())) {
                JsonNode list = agent.get("/v1/jobs", Map.of("limit", "200")).path("jobs");
                for (JsonNode j : list) {
                    if (id.toString().equals(text(j, "idempotencyKey"))) {
                        store.markSubmitted(id, text(j, "id"), text(j, "state"), clock.instant());
                        apply(id, j);
                        return j;
                    }
                }
                Instant now = clock.instant();
                tx.executeWithoutResult(s -> {
                    store.markSubmitFailed(id, "submit_interrupted", "The agent never received the submission", null, now);
                    audit.record(AuditEntry.of("ops.job.submit_failed", "OpsJob", id)
                            .withChanges(Map.of("code", "submit_interrupted")));
                });
            }
        }
        return null;
    }

    /** Scheduled: mirror every open job. */
    void syncOpen() {
        for (Map<String, Object> r : store.open()) {
            try {
                refresh((UUID) r.get("id"));
            } catch (AgentException e) {
                log.debug("ops mirror: job {} not refreshed ({})", r.get("id"), e.apiCode());
                if (e.fromAgent() && e.agentStatus() == 404 && r.get("agent_job_id") != null) {
                    tx.executeWithoutResult(s -> store.mirror((UUID) r.get("id"), "FAILED", null, clock.instant(),
                            "not_found", "The agent no longer knows this job", null, null, clock.instant()));
                }
            } catch (RuntimeException e) {
                log.warn("ops mirror: job {} failed to refresh", r.get("id"), e);
            }
        }
    }

    /** Mirrors one agent job document; publishes JobFinished exactly once when it turns terminal. */
    private void apply(UUID id, JsonNode job) {
        if (job == null || !job.isObject()) {
            return;
        }
        String state = text(job, "state");
        if (state == null || !OpsStore.AGENT_STATES.contains(state)) {
            return;
        }
        JsonNode err = job.get("error");
        String errorCode = err != null && err.isObject() ? text(err, "code") : null;
        String errorDetail = err != null && err.isObject() ? text(err, "detail") : null;
        JsonNode result = job.get("result");
        JsonNode artifact = job.get("artifact");
        Instant now = clock.instant();
        tx.executeWithoutResult(s -> {
            int n = store.mirror(id, state, time(job, "startedAt"), time(job, "finishedAt"), errorCode, errorDetail,
                    result == null || result.isNull() ? null : result.toString(),
                    artifact == null || artifact.isNull() ? null : artifact.toString(), now);
            if (n > 0 && OpsStore.TERMINAL.contains(state) && store.claimNotification(id, now)) {
                Map<String, Object> row = store.requireRow(id);
                String type = (String) row.get("op_type");
                audit.record(AuditEntry.of("ops.job.finished", "OpsJob", id).withChanges(mapOf("operation", type,
                        "state", state, "errorCode", errorCode)));
                events.publishEvent(new OpsEvents.JobFinished(id, type, state, "SUCCEEDED".equals(state), errorCode,
                        (UUID) row.get("requested_by"), (UUID) row.get("approved_by")));
            }
        });
    }

    // ================================================================== helpers

    private Map<String, Object> base() {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("agentConfigured", agent.configured());
        if (!agent.configured()) {
            m.put("agentConfigProblem", agent.configurationProblem());
        }
        m.put("agentError", null);
        return m;
    }

    void requireAgent() {
        if (!agent.configured()) {
            throw AgentException.notConfigured();
        }
    }

    /** Current operator; every state-changing call is throttled per user (Valkey, all replicas). */
    private UltraPrincipal actor() {
        UltraPrincipal me = CurrentUser.require();
        rateLimiter.hit("ops-action", me.userId().toString(), actionsPerMinute, Duration.ofMinutes(1));
        return me;
    }

    /** Plan phase recorded with a not_implemented failure: the agent's problem member, else the API catalogue. */
    static String phaseOf(String type, AgentException e) {
        if (!"not_implemented".equals(e.apiCode())) {
            return null;
        }
        Object p = e.extensions().get("phase");
        String phase = p instanceof String s && s.matches("^O\\d{1,2}$") ? s : OpsRules.phase(type);
        return phase;
    }

    /** Opaque actor reference sent to the agent (user id, never an e-mail; agent-protocol §4). */
    static String actorRef(UUID userId) {
        return userId == null ? null : "user:" + userId;
    }

    static String text(JsonNode n, String field) {
        return n == null ? null : HeartbeatSchema.text(n.get(field));
    }

    private static Instant time(JsonNode n, String field) {
        String s = text(n, field);
        if (s == null) {
            return null;
        }
        try {
            return Instant.parse(s);
        } catch (DateTimeParseException e) {
            return null;
        }
    }

    private static Instant instant(Object v) {
        if (v instanceof Timestamp t) {
            return t.toInstant();
        }
        if (v instanceof java.time.OffsetDateTime o) {
            return o.toInstant();
        }
        return v instanceof Instant i ? i : null;
    }

    private static String limit(String s, int max) {
        return s.length() <= max ? s : s.substring(0, max);
    }

    private static Map<String, Object> mapOf(Object... kv) {
        Map<String, Object> m = new LinkedHashMap<>();
        for (int i = 0; i < kv.length; i += 2) {
            if (kv[i + 1] != null) {
                m.put((String) kv[i], kv[i + 1]);
            }
        }
        return m;
    }
}
