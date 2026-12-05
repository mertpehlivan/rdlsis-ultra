package net.rdlultra.ops.internal;

import jakarta.servlet.http.HttpServletResponse;
import net.rdlultra.shared.domain.DomainException;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;
import tools.jackson.databind.JsonNode;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;

/**
 * Panel "Sistem" section API (kurulum-yonetimi.md §5; agent-protocol.md "API side"). Every endpoint requires
 * {@code platform.ops.manage} institution-wide in an MFA-verified session (privileged atom). Agent problems keep
 * their codes ({@link OpsExceptionHandler}); without a configured agent the read endpoints answer
 * {@code agentConfigured:false} and actions answer 503 {@code agent_not_configured}.
 */
@RestController
@RequestMapping("/api/v1/admin/ops")
@PreAuthorize("hasPermission('institution', 'platform.ops.manage')")
class OpsController {

    private static final Duration SERVICE_STREAM = Duration.ofMinutes(31); // the agent ends a follow stream after 30 min
    private static final Duration JOB_STREAM = Duration.ofMinutes(30);    // the client resumes with Last-Event-ID

    private final OpsService ops;
    private final AgentStreams streams;
    private final AgentClient agent;
    private final BackupOpsService backupOps;
    private final UpdateOpsService updateOps;
    private final CertOpsService certOps;
    private final SecretOpsService secretOps;
    private final HardeningService hardening;
    private final MigrationOpsService migrationOps;
    private final ImportService importOps;
    private final HeartbeatOpsService heartbeatOps;

    OpsController(OpsService service, AgentStreams streams, AgentClient agent, BackupOpsService backupOps,
                  UpdateOpsService updateOps, CertOpsService certOps, SecretOpsService secretOps,
                  HardeningService hardening, MigrationOpsService migrationOps, ImportService importOps,
                  HeartbeatOpsService heartbeatOps) {
        this.importOps = importOps;
        this.heartbeatOps = heartbeatOps;
        this.hardening = hardening;
        this.migrationOps = migrationOps;
        this.certOps = certOps;
        this.secretOps = secretOps;
        this.ops = service;
        this.streams = streams;
        this.agent = agent;
        this.backupOps = backupOps;
        this.updateOps = updateOps;
    }

    record VerifyInput(String reason, Boolean drill) {
    }

    record DrillScheduleInput(Boolean enabled, Integer intervalDays, String reason) {
    }

    record ReasonInput(String reason) {
    }

    record MaintenanceInput(Boolean on, String reason, String message) {
    }

    record DiagInput(String reason, Integer logLines) {
    }

    /** {@code passphrase}: only for migration.export (sealed with the request, never echoed or logged). */
    record ApprovalInput(String type, Map<String, Object> params, String reason, String confirmation, String passphrase) {
        @Override
        public String toString() {
            return "ApprovalInput[type=" + type + ", params=" + params + ", passphrase=" + (passphrase == null ? "null" : "[REDACTED]") + "]";
        }
    }

    record AcknowledgeInput(String check, String note) {
    }

    record DecisionInput(String decision, String note) {
    }

    record PolicyInput(Boolean fourEyes, Boolean heartbeatEnabled, String reason) {
    }

    // ------------------------------------------------------------------ overview

    @GetMapping("/status")
    Map<String, Object> status() {
        Map<String, Object> m = ops.status();
        m.put("update", updateOps.summary());
        return m;
    }

    @GetMapping("/capabilities")
    Map<String, Object> capabilities() {
        return ops.capabilities();
    }

    @GetMapping("/services")
    Map<String, Object> services(@RequestParam(defaultValue = "false") boolean stats) {
        return ops.services(stats);
    }

    @PostMapping("/services/{name}/restart")
    ResponseEntity<Map<String, Object>> restart(@PathVariable String name, @RequestBody(required = false) ReasonInput in) {
        return accepted(ops.restart(name, in == null ? null : in.reason()));
    }

    /** One-shot tail (JSON). */
    @GetMapping("/logs/{service}")
    JsonNode logs(@PathVariable String service, @RequestParam(defaultValue = "200") int tail,
                  @RequestParam(required = false) Long since) {
        return ops.serviceLogTail(service, tail, since);
    }

    /** Live follow stream (SSE, {@code Accept: text/event-stream}); events {@code log} and a final {@code end}. */
    @GetMapping(path = "/logs/{service}", produces = MediaType.TEXT_EVENT_STREAM_VALUE)
    ResponseEntity<SseEmitter> followLogs(@PathVariable String service, @RequestParam(defaultValue = "200") int tail,
                          @RequestParam(required = false) Long since) {
        ops.requireAgent();
        String name = OpsService.service(service);
        Map<String, String> q = new LinkedHashMap<>();
        q.put("tail", Integer.toString(Math.clamp(tail, 1, 5000)));
        q.put("follow", "1");
        if (since != null && since > 0) {
            q.put("since", Long.toString(since));
        }
        ResponseEntity<SseEmitter> e = streams.relay("/v1/services/" + name + "/logs", q, null, SERVICE_STREAM);
        ops.auditLogStream(name);
        return e;
    }

    @PostMapping("/maintenance")
    ResponseEntity<Map<String, Object>> maintenance(@RequestBody MaintenanceInput in) {
        if (in == null || in.on() == null) {
            throw new DomainException.Invalid("invalid_params", "on (true/false) is required");
        }
        return accepted(ops.maintenance(in.on(), in.reason(), in.message()));
    }

    @PostMapping("/lock/break")
    Map<String, Object> breakLock(@RequestBody(required = false) ReasonInput in) {
        return ops.breakLock(in == null ? null : in.reason());
    }

    // ------------------------------------------------------------------ backups

    @GetMapping("/backups")
    Map<String, Object> backups() {
        Map<String, Object> m = ops.backups();
        m.putAll(backupOps.extras());
        return m;
    }

    @PostMapping("/backups")
    ResponseEntity<Map<String, Object>> runBackup(@RequestBody(required = false) ReasonInput in) {
        return accepted(ops.runBackup(in == null ? null : in.reason()));
    }

    /** {@code drill: true}: restore rehearsal into a throw-away database (RTO, schema version, counts). */
    @PostMapping("/backups/{id}/verify")
    ResponseEntity<Map<String, Object>> verify(@PathVariable String id, @RequestBody(required = false) VerifyInput in) {
        return accepted(ops.verifyBackup(id, in == null ? null : in.reason(), in != null && Boolean.TRUE.equals(in.drill())));
    }

    @GetMapping("/backups/drills")
    Map<String, Object> drills() {
        return backupOps.drills();
    }

    @PutMapping("/backups/drills/schedule")
    Map<String, Object> drillSchedule(@RequestBody DrillScheduleInput in) {
        return backupOps.updateDrillSchedule(in.enabled(), in.intervalDays(), in.reason());
    }

    /** Offsite target without any credential (only which ones are stored). */
    @GetMapping("/backups/offsite")
    Map<String, Object> offsite() {
        return backupOps.offsite();
    }

    @PutMapping("/backups/offsite")
    Map<String, Object> updateOffsite(@RequestBody BackupOpsService.OffsiteInput in) {
        return backupOps.updateOffsite(in);
    }

    @PostMapping("/backups/offsite/test")
    ResponseEntity<Map<String, Object>> testOffsite(@RequestBody(required = false) ReasonInput in) {
        return accepted(backupOps.testOffsite(in == null ? null : in.reason()));
    }

    @PostMapping("/backups/{id}/offsite")
    ResponseEntity<Map<String, Object>> copyOffsite(@PathVariable String id, @RequestBody(required = false) ReasonInput in) {
        return accepted(backupOps.copyOffsite(id, in == null ? null : in.reason()));
    }

    /** One-time, 15-minute link to the still-encrypted backup (GET /api/v1/ops-download/{token}). */
    @PostMapping("/backups/{id}/download-link")
    ResponseEntity<Map<String, Object>> downloadLink(@PathVariable String id, @RequestBody(required = false) ReasonInput in) {
        return ResponseEntity.status(HttpStatus.CREATED).body(backupOps.downloadLink(id, in == null ? null : in.reason()));
    }

    // ------------------------------------------------------------------ updates (O5)

    /** Agent view (verified releases, changelog, pre-checks, rollback offer), settings, next window, schedule, history. */
    @GetMapping("/updates")
    Map<String, Object> updates() {
        return updateOps.overview();
    }

    /** The agent fetches and verifies the channel's signed manifest now. */
    @PostMapping("/updates/check")
    Map<String, Object> checkUpdates() {
        return updateOps.checkNow();
    }

    @PostMapping("/updates/run")
    ResponseEntity<Map<String, Object>> runUpdate(@RequestBody UpdateOpsService.RunInput in) {
        return accepted(updateOps.runNow(in));
    }

    @PostMapping("/updates/schedule")
    ResponseEntity<Map<String, Object>> scheduleUpdate(@RequestBody UpdateOpsService.RunInput in) {
        return ResponseEntity.status(HttpStatus.CREATED).body(updateOps.schedule(in));
    }

    @PostMapping("/updates/schedule/{id}/cancel")
    Map<String, Object> cancelScheduledUpdate(@PathVariable UUID id, @RequestBody(required = false) ReasonInput in) {
        return updateOps.cancelSchedule(id, in == null ? null : in.reason());
    }

    @PutMapping("/updates/settings")
    Map<String, Object> updateSettings(@RequestBody UpdateOpsService.SettingsInput in) {
        return updateOps.updateSettings(in);
    }

    // ------------------------------------------------------------------ certificates and secrets (O6)

    /** Served certificates (last check; probed now when there is none), settings summary, thresholds. */
    @GetMapping("/certs")
    Map<String, Object> certs() {
        return certOps.certs();
    }

    /** Probe now and evaluate the expiry notifications (audited). */
    @PostMapping("/certs/check")
    Map<String, Object> checkCerts() {
        return certOps.checkNow();
    }

    /** Validates and stages a certificate + private key on the host (TLS mode custom); never returns the key. */
    @PostMapping("/certs/upload")
    Map<String, Object> uploadCert(@RequestBody CertOpsService.UploadInput in) {
        return certOps.upload(in);
    }

    @GetMapping("/secrets")
    Map<String, Object> secrets() {
        return secretOps.secrets();
    }

    /** Database password or agent key rotation (secret.rotate job); the KEK goes through POST approvals. */
    @PostMapping("/secrets/{kind}/rotate")
    ResponseEntity<Map<String, Object>> rotateSecret(@PathVariable String kind, @RequestBody(required = false) ReasonInput in) {
        return accepted(secretOps.rotate(kind, in == null ? null : in.reason()));
    }

    // ------------------------------------------------------------------ diagnostics

    /** Starts a redacted diagnostic bundle job; download with GET jobs/{id}/artifact once it SUCCEEDED. */
    @PostMapping("/diag-bundle")
    ResponseEntity<Map<String, Object>> diagBundle(@RequestBody(required = false) DiagInput in) {
        return accepted(ops.diagBundle(in == null ? null : in.reason(), in == null ? null : in.logLines()));
    }

    /** O8 fleet heartbeat (K28): setting, exact payload, last attempt; {@code heartbeat/preview} is the O1 alias. */
    @GetMapping({"/heartbeat", "/heartbeat/preview"})
    Map<String, Object> heartbeat() {
        return heartbeatOps.view();
    }

    record HeartbeatInput(Boolean enabled, String reason) {
    }

    @PutMapping("/heartbeat")
    Map<String, Object> setHeartbeat(@RequestBody HeartbeatInput in) {
        return heartbeatOps.set(in.enabled(), in.reason());
    }

    @GetMapping("/policy")
    Map<String, Object> policy() {
        return ops.policy();
    }

    @PutMapping("/policy")
    Map<String, Object> updatePolicy(@RequestBody PolicyInput in) {
        return ops.updatePolicy(in.fourEyes(), in.heartbeatEnabled(), in.reason());
    }

    // ------------------------------------------------------------------ jobs

    @GetMapping("/jobs")
    Map<String, Object> jobs(@RequestParam(required = false) String state, @RequestParam(required = false) String type,
                             @RequestParam(defaultValue = "0") int page, @RequestParam(defaultValue = "20") int size) {
        return ops.jobs(state, type, Math.max(page, 0), Math.clamp(size, 1, 100));
    }

    @GetMapping("/jobs/{id}")
    Map<String, Object> job(@PathVariable UUID id) {
        return ops.job(id);
    }

    /** Long-poll: {@code {lines, nextAfter, state, terminal}}; repeat with after = nextAfter until terminal and empty. */
    @GetMapping("/jobs/{id}/logs")
    JsonNode jobLogs(@PathVariable UUID id, @RequestParam(defaultValue = "0") long after,
                     @RequestParam(defaultValue = "0") int wait, @RequestParam(defaultValue = "500") int limit) {
        return ops.jobLogs(id, after, wait, limit);
    }

    /** SSE: events {@code log} (id = seq), {@code state}, {@code end}; resume with Last-Event-ID or ?after=. */
    @GetMapping(path = "/jobs/{id}/logs", produces = MediaType.TEXT_EVENT_STREAM_VALUE)
    ResponseEntity<SseEmitter> jobLogStream(@PathVariable UUID id, @RequestParam(required = false) Long after,
                            @RequestHeader(name = "Last-Event-ID", required = false) String lastEventId) {
        String agentId = AgentClient.segment(ops.agentJobId(id));
        Map<String, String> q = after == null ? Map.of() : Map.of("after", Long.toString(Math.max(0, after)));
        String resume = lastEventId != null && lastEventId.matches("^\\d{1,18}$") ? lastEventId : null;
        return streams.relay("/v1/jobs/" + agentId + "/logs", q, resume, JOB_STREAM);
    }

    @PostMapping("/jobs/{id}/cancel")
    ResponseEntity<Map<String, Object>> cancel(@PathVariable UUID id, @RequestBody(required = false) ReasonInput in) {
        return accepted(ops.cancel(id, in == null ? null : in.reason()));
    }

    /** Download of a job's artifact (diagnostic bundle zip), audited. */
    @GetMapping("/jobs/{id}/artifact")
    void artifact(@PathVariable UUID id, HttpServletResponse res) throws IOException {
        String agentId = AgentClient.segment(ops.agentJobId(id));
        HttpResponse<InputStream> up = agent.open("/v1/jobs/" + agentId + "/artifact", Map.of(), "*/*", null);
        ops.auditArtifactDownload(id, agentId);
        String name = artifactName(up.headers().firstValue("Content-Disposition").orElse(null), agentId);
        try (InputStream in = up.body(); OutputStream out = res.getOutputStream()) {
            res.setStatus(200);
            res.setContentType(name.endsWith(".ultra") ? "application/octet-stream" : "application/zip");
            res.setHeader("Content-Disposition", "attachment; filename=\"" + name + "\"");
            res.setHeader("Cache-Control", "no-store");
            up.headers().firstValue("X-Ultra-Artifact-Sha256")
                    .filter(s -> s.matches("^[0-9a-f]{64}$")).ifPresent(s -> res.setHeader("X-Artifact-Sha256", s));
            up.headers().firstValueAsLong("Content-Length").ifPresent(res::setContentLengthLong);
            in.transferTo(out);
        }
    }

    static final java.util.regex.Pattern ARTIFACT_NAME = java.util.regex.Pattern.compile("filename=\"?([A-Za-z0-9._-]{1,120}\\.(zip|ultra))\"?");

    /** The agent's artifact name (diagnostic bundle .zip, migration package .ultra), else rdlultra-&lt;job&gt;.zip. */
    static String artifactName(String disposition, String agentId) {
        if (disposition != null) {
            java.util.regex.Matcher m = ARTIFACT_NAME.matcher(disposition);
            if (m.find() && !m.group(1).startsWith(".")) {
                return m.group(1);
            }
        }
        return "rdlultra-" + agentId + ".zip";
    }

    // ------------------------------------------------------------------ hardening (O7)

    @GetMapping("/hardening")
    Map<String, Object> hardening() {
        Map<String, Object> m = hardening.overview();
        m.put("breakGlass", hardening.breakGlass());
        return m;
    }

    @PostMapping("/hardening/run")
    ResponseEntity<Map<String, Object>> runHardening(@RequestBody(required = false) ReasonInput in) {
        return accepted(hardening.run(in == null ? null : in.reason()));
    }

    @PostMapping("/hardening/acknowledge")
    Map<String, Object> acknowledge(@RequestBody AcknowledgeInput in) {
        return hardening.acknowledge(in.check(), in.note());
    }

    // ------------------------------------------------------------------ migration package (O7)

    /** Package state; the export itself is POST approvals {type: migration.export, passphrase, …}. */
    @GetMapping("/migration")
    Map<String, Object> migration() {
        return migrationOps.overview();
    }

    /** The agent's own job list (includes break-glass CLI jobs, which have no API record). */
    @GetMapping("/agent-jobs")
    Map<String, Object> agentJobs(@RequestParam(required = false) String type, @RequestParam(required = false) String state,
                       @RequestParam(defaultValue = "50") int limit, @RequestParam(required = false) String before) {
        return ops.agentJobs(type, state, limit, before);
    }

    // ------------------------------------------------------------------ four-eyes approvals (K30)

    @GetMapping("/approvals")
    Map<String, Object> approvals(@RequestParam(required = false) String state,
                                  @RequestParam(defaultValue = "0") int page, @RequestParam(defaultValue = "20") int size) {
        return ops.approvals(state, Math.max(page, 0), Math.clamp(size, 1, 100));
    }

    /**
     * update.rollback is checked against the agent's rollback offer first (MFA, "GERİ AL" confirmation); secret.rotate
     * (KEK) needs MFA and the "ANAHTARI YENİLE" confirmation.
     */
    @PostMapping("/approvals")
    ResponseEntity<Map<String, Object>> requestApproval(@RequestBody ApprovalInput in) {
        String type = in.type() == null ? "" : in.type().strip();
        Map<String, Object> body = switch (type) {
            case "update.rollback" -> updateOps.requestRollback(in.params(), in.reason(), in.confirmation());
            case "secret.rotate" -> secretOps.requestKek(in.params(), in.reason(), in.confirmation());
            case "migration.export" -> migrationOps.requestExport(in.params(), in.passphrase(), in.reason(), in.confirmation());
            case "import.migrate" -> importOps.requestMigrate(in.params(), in.reason(), in.confirmation());
            default -> ops.requestApproval(in.type(), in.params(), in.reason(), in.confirmation());
        };
        return ResponseEntity.status(HttpStatus.CREATED).body(body);
    }

    @PostMapping("/approvals/{id}/decision")
    Map<String, Object> decide(@PathVariable UUID id, @RequestBody DecisionInput in) {
        return ops.decide(id, in.decision(), in.note());
    }

    private static ResponseEntity<Map<String, Object>> accepted(Map<String, Object> body) {
        return ResponseEntity.status(HttpStatus.ACCEPTED).body(body);
    }
}
