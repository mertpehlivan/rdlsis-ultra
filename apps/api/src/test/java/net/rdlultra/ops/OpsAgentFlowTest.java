package net.rdlultra.ops;

import net.rdlultra.Fixtures;
import net.rdlultra.IntegrationTest;
import net.rdlultra.TestClient;
import net.rdlultra.shared.json.Json;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;

import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static net.rdlultra.TestClient.json;
import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.request;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * O1–O2 API side against a fake agent that verifies every signature: overview, services, logs (tail, SSE), restart
 * allow-list, maintenance, backups, lock_held mapping, job mirror + notifications, diagnostic bundle download, heartbeat
 * schema, authorization (MFA), four-eyes approvals (K30) including expiry and single-approval mode.
 */
@IntegrationTest
class OpsAgentFlowTest {

    static final FakeAgent AGENT;

    static {
        try {
            AGENT = new FakeAgent();
        } catch (java.io.IOException e) {
            throw new IllegalStateException(e);
        }
    }

    @DynamicPropertySource
    static void agent(DynamicPropertyRegistry r) {
        r.add("app.ops.agent.base-url", AGENT::baseUrl);
        r.add("app.ops.agent.hmac-key", () -> FakeAgent.KEY_B64);
        r.add("app.ops.actions-per-minute", () -> "1000");
    }

    @AfterAll
    static void stop() {
        AGENT.server.stop(0);
    }

    @Autowired
    MockMvc mvc;
    @Autowired
    JdbcTemplate jdbc;

    private static TestClient secondAdmin;

    static final String OPS = "/api/v1/admin/ops";

    UUID userId(String email) {
        return jdbc.queryForObject("select id from user_account where lower(email) = lower(?) and deleted_at is null",
                UUID.class, email);
    }

    int notifications(UUID user, String type, String key) {
        Integer n = jdbc.queryForObject("select count(*) from notification where user_id = ? and type = ? and dedupe_key = ?",
                Integer.class, user, type, key);
        return n == null ? 0 : n;
    }

    int audits(String action, String entityId) {
        Integer n = jdbc.queryForObject("select count(*) from audit_event where action = ? and entity_id = ?", Integer.class,
                action, entityId);
        return n == null ? 0 : n;
    }

    /** A second system administrator with an MFA-verified session (K30 approver). */
    synchronized TestClient secondAdmin(TestClient admin) throws Exception {
        if (secondAdmin != null) {
            return secondAdmin;
        }
        String n = Fixtures.uniq();
        String unit = Fixtures.unit(admin, "core:faculty", Fixtures.rootUnit(admin), "Bilgi İşlem " + n);
        String person = (String) Fixtures.person(admin, "İkinci", "Yönetici" + n, unit, "core:professor", Map.of()).get("id");
        String email = "ops2." + n + "@example.edu";
        TestClient c = Fixtures.account(mvc, jdbc, admin, person, email);
        admin.post("/api/v1/admin/access/assignments", Map.of("userId", userId(email).toString(), "roleCode", "SISTEM_YONETICISI",
                "validFrom", LocalDate.now().toString(), "reason", "second operator")).andExpect(status().isCreated());
        String token = (String) json(admin.post("/api/v1/admin/users/" + userId(email) + "/mfa-enrolment-token", Map.of())
                .andExpect(status().isOk())).get("token");
        c.enableMfaWithToken(token);
        c.get("/api/v1/auth/me").andExpect(jsonPath("$.mfaVerified").value(true));
        secondAdmin = c;
        return c;
    }

    @SuppressWarnings("unchecked")
    static <T> T at(Map<String, Object> m, String... path) {
        Object cur = m;
        for (String p : path) {
            cur = ((Map<String, Object>) cur).get(p);
        }
        return (T) cur;
    }

    // ------------------------------------------------------------------ overview & read endpoints

    @Test
    @SuppressWarnings("unchecked")
    void overviewServicesBackupsCapabilitiesAreSignedProxies() throws Exception {
        TestClient admin = TestClient.admin(mvc);
        int before = AGENT.calls.size();

        Map<String, Object> st = json(admin.get(OPS + "/status").andExpect(status().isOk()));
        assertThat(st).containsEntry("agentConfigured", true).containsEntry("agentReachable", true);
        assertThat((Object) at(st, "agent", "backup", "walAgeSeconds")).isEqualTo(120);
        assertThat((Object) at(st, "agent", "cert", "daysLeft")).isEqualTo(61);
        assertThat((Object) at(st, "agent", "disk", "usedPercent")).isEqualTo(41.2);
        assertThat((Object) at(st, "policy", "fourEyes")).isEqualTo(true);
        assertThat((Object) at(st, "backupFiles", "configured")).isEqualTo(false);

        Map<String, Object> svc = json(admin.get(OPS + "/services?stats=true").andExpect(status().isOk()));
        assertThat((List<Map<String, Object>>) svc.get("services")).extracting(s -> s.get("name"))
                .contains("api", "postgres", "web");
        assertThat((List<String>) svc.get("restartable")).containsExactly("api", "web", "valkey", "caddy");
        assertThat(AGENT.calls("GET", "/v1/services").getLast().query()).isEqualTo("stats=1");

        Map<String, Object> caps = json(admin.get(OPS + "/capabilities").andExpect(status().isOk()));
        assertThat(caps).containsEntry("source", "agent");
        assertThat((List<Map<String, Object>>) caps.get("operations"))
                .anySatisfy(o -> assertThat(o).containsEntry("type", "backup.restore").containsEntry("implemented", false)
                        .containsEntry("phase", "O4"));

        Map<String, Object> b = json(admin.get(OPS + "/backups").andExpect(status().isOk()));
        assertThat(b).containsEntry("configured", false).containsEntry("agentConfigured", true); // file view + agent view
        assertThat((List<Map<String, Object>>) at(b, "agent", "backups")).singleElement()
                .satisfies(x -> assertThat(x).containsEntry("status", "valid").containsEntry("manifestAuthenticated", true));

        // every call to the agent was signed correctly, with a fresh nonce
        List<FakeAgent.Call> made = AGENT.calls.subList(before, AGENT.calls.size());
        assertThat(made).isNotEmpty().allSatisfy(c -> assertThat(c.status()).isNotEqualTo(401));
        assertThat(made.stream().map(c -> c.headers().get("X-Ultra-Nonce")).distinct().count()).isEqualTo(made.size());
    }

    @Test
    @SuppressWarnings("unchecked")
    void heartbeatPreviewIsVerbatimAndHasNoPersonalData() throws Exception {
        TestClient admin = TestClient.admin(mvc);
        Map<String, Object> hb = json(admin.get(OPS + "/heartbeat/preview").andExpect(status().isOk()));
        assertThat(hb).containsEntry("enabled", true).containsEntry("agentEnabled", true).containsEntry("schemaValid", true);
        assertThat((List<String>) hb.get("violations")).isEmpty();
        Map<String, Object> payload = (Map<String, Object>) hb.get("payload");
        // schema assertion: exactly the K28 key set, nothing institution-specific
        assertThat(payload.keySet()).containsExactlyInAnyOrder("schema", "installationId", "version", "channel", "sentAt",
                "components", "certificate", "backup", "disk");
        assertThat(((Map<String, Object>) payload.get("components")).keySet())
                .isSubsetOf("api", "web", "postgres", "valkey", "s3", "caddy", "agent");
        String text = Json.write(payload);
        assertThat(text).doesNotContain("@", "example.edu", "arastirma", "127.0.0.1", "Yönetici");

        // institution setting (K28): editable, audited, reason required
        admin.put(OPS + "/policy", Map.of("heartbeatEnabled", false)).andExpect(status().isUnprocessableContent())
                .andExpect(jsonPath("$.code").value("reason_required"));
        admin.put(OPS + "/policy", Map.of("heartbeatEnabled", false, "reason", "Kurul kararı 2026/12"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.heartbeatEnabled").value(false));
        assertThat(json(admin.get(OPS + "/heartbeat/preview"))).containsEntry("enabled", false);
        admin.put(OPS + "/policy", Map.of("heartbeatEnabled", true, "reason", "Kurul kararı geri alındı"))
                .andExpect(status().isOk());
        assertThat(audits("ops.policy.update", "1")).isGreaterThanOrEqualTo(2);
    }

    // ------------------------------------------------------------------ restart, job mirror, logs, cancel

    @Test
    @SuppressWarnings("unchecked")
    void restartAllowListReasonJobMirrorAndNotification() throws Exception {
        TestClient admin = TestClient.admin(mvc);
        UUID adminId = userId(TestClient.ADMIN_EMAIL);

        admin.post(OPS + "/services/postgres/restart", Map.of("reason", "Bellek sızıntısı"))
                .andExpect(status().isUnprocessableContent()).andExpect(jsonPath("$.code").value("service_not_restartable"))
                .andExpect(jsonPath("$.allowed[0]").value("api"));
        admin.post(OPS + "/services/api/restart", Map.of()).andExpect(status().isUnprocessableContent())
                .andExpect(jsonPath("$.code").value("reason_required"));
        admin.post(OPS + "/services/api/restart", Map.of("reason", "abc")).andExpect(status().isUnprocessableContent())
                .andExpect(jsonPath("$.code").value("reason_required"));
        assertThat(AGENT.calls("POST", "/v1/jobs").stream().filter(c -> c.body().contains("service.restart"))).isEmpty();

        Map<String, Object> job = json(admin.post(OPS + "/services/web/restart", Map.of("reason", "Yeni sertifika sonrası"))
                .andExpect(status().isAccepted()));
        String id = (String) job.get("id");
        String agentId = (String) job.get("agentJobId");
        assertThat(job).containsEntry("type", "service.restart").containsEntry("state", "RUNNING")
                .containsEntry("reason", "Yeni sertifika sonrası");
        assertThat(agentId).startsWith("j-");
        FakeAgent.Call submit = AGENT.calls("POST", "/v1/jobs").getLast();
        assertThat(submit.headers()).containsEntry("Idempotency-Key", id);
        Map<String, Object> sent = Json.read(submit.body(), Map.class);
        assertThat(sent).containsEntry("type", "service.restart").containsEntry("requestedBy", "user:" + adminId)
                .containsEntry("params", Map.of("service", "web")).doesNotContainKey("approvalMode");
        assertThat(audits("ops.service.restart", id)).isEqualTo(1);

        // long-poll log page and SSE relay (redaction preserved verbatim)
        Map<String, Object> page = json(admin.get(OPS + "/jobs/" + id + "/logs?after=0&wait=1").andExpect(status().isOk()));
        assertThat((List<Map<String, Object>>) page.get("lines")).hasSize(2);
        assertThat(page).containsEntry("terminal", false).containsEntry("nextAfter", 2);
        assertThat(AGENT.calls("GET", "/v1/jobs/" + agentId + "/logs").getLast().query()).contains("after=0", "wait=1");
        String sse = stream(admin, OPS + "/jobs/" + id + "/logs", null);
        assertThat(sse).contains("id:1", "event:log", "password=[REDACTED]", "event:end");
        String resumed = stream(admin, OPS + "/jobs/" + id + "/logs", "1");
        assertThat(resumed).doesNotContain("id:1\n").contains("id:2");

        // job finishes at the agent → mirror → OPS_JOB_DONE for the requester, once
        AGENT.finish(agentId, "SUCCEEDED", null);
        Map<String, Object> detail = json(admin.get(OPS + "/jobs/" + id).andExpect(status().isOk()));
        assertThat(detail).containsEntry("state", "SUCCEEDED");
        assertThat((Map<String, Object>) detail.get("agentJob")).containsEntry("id", agentId);
        admin.get(OPS + "/jobs/" + id).andExpect(status().isOk());
        Fixtures.await("job done notification", () -> notifications(adminId, "OPS_JOB_DONE", "ops-job:" + id) == 1);
        assertThat(jdbc.queryForObject("select link from notification where user_id = ? and dedupe_key = ?", String.class,
                adminId, "ops-job:" + id)).isEqualTo("/panel/admin/system/jobs/" + id);
        assertThat(audits("ops.job.finished", id)).isEqualTo(1);
        admin.post(OPS + "/jobs/" + id + "/cancel", Map.of("reason", "artık gerek yok")).andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("job_terminal"));

        Map<String, Object> list = json(admin.get(OPS + "/jobs?type=service.restart").andExpect(status().isOk()));
        assertThat((List<Map<String, Object>>) list.get("items")).anySatisfy(i -> assertThat(i).containsEntry("id", id)
                .containsEntry("requestedByName", "Sistem Yöneticisi"));
        List<Map<String, Object>> agentJobs = (List<Map<String, Object>>) json(admin.get(OPS + "/agent-jobs?limit=10")).get("jobs");
        assertThat(agentJobs).isNotEmpty().anySatisfy(j -> assertThat(j).containsEntry("id", agentId)
                .containsEntry("requestedBy", "user:" + adminId).containsEntry("requestedByName", "Sistem Yöneticisi"));
    }

    @Test
    void cancelARunningJob() throws Exception {
        TestClient admin = TestClient.admin(mvc);
        Map<String, Object> job = json(admin.post(OPS + "/backups/latest/verify", Map.of()).andExpect(status().isAccepted()));
        String id = (String) job.get("id");
        admin.post(OPS + "/jobs/" + id + "/cancel", Map.of()).andExpect(status().isUnprocessableContent())
                .andExpect(jsonPath("$.code").value("reason_required"));
        admin.post(OPS + "/jobs/" + id + "/cancel", Map.of("reason", "Yanlış yedek seçildi")).andExpect(status().isAccepted());
        FakeAgent.Call c = AGENT.calls("POST", "/v1/jobs/" + job.get("agentJobId") + "/cancel").getLast();
        assertThat(c.body()).contains("\"reason\":\"Yanlış yedek seçildi\"", "\"requestedBy\":\"user:");
        assertThat(audits("ops.job.cancel", id)).isEqualTo(1);
        assertThat(jdbc.queryForObject("select cancel_requested_at is not null from ops_job where id = ?", Boolean.class,
                UUID.fromString(id))).isTrue();
    }

    @Test
    void serviceLogsTailAndStream() throws Exception {
        TestClient admin = TestClient.admin(mvc);
        admin.get(OPS + "/logs/api?tail=50").andExpect(status().isOk()).andExpect(jsonPath("$.lines.length()").value(2))
                .andExpect(jsonPath("$.lines[1].line").value("login ok for [EMAIL] password=[REDACTED]"));
        assertThat(AGENT.calls("GET", "/v1/services/api/logs").getLast().query()).isEqualTo("tail=50");
        MvcResult sseResult = streamResult(admin, OPS + "/logs/web?tail=10", null);
        String sse = sseResult.getResponse().getContentAsString();
        assertThat(sse).contains("event:log", "[REDACTED]", ":ping", "event:end");
        // proxies (Caddy encode, nginx) must neither compress nor buffer the stream
        assertThat(sseResult.getResponse().getHeader("Cache-Control")).isEqualTo("no-cache, no-transform");
        assertThat(sseResult.getResponse().getHeader("X-Accel-Buffering")).isEqualTo("no");
        assertThat(sseResult.getResponse().getContentType()).startsWith("text/event-stream");
        assertThat(AGENT.calls("GET", "/v1/services/web/logs").getLast().query()).contains("follow=1", "tail=10");
        admin.get(OPS + "/logs/nosuch").andExpect(status().isNotFound()).andExpect(jsonPath("$.code").value("not_found"));
        admin.get(OPS + "/logs/..%2Fstatus").andExpect(status().is4xxClientError());
        assertThat(audits("ops.logs.stream", "web")).isGreaterThanOrEqualTo(1);
    }

    // ------------------------------------------------------------------ maintenance, backups, lock

    @Test
    void maintenanceBackupsAndLockHeld() throws Exception {
        TestClient admin = TestClient.admin(mvc);
        admin.post(OPS + "/maintenance", Map.of("on", true)).andExpect(status().isUnprocessableContent())
                .andExpect(jsonPath("$.code").value("reason_required"));
        admin.post(OPS + "/maintenance", Map.of("reason", "Güncelleme öncesi")).andExpect(status().isUnprocessableContent())
                .andExpect(jsonPath("$.code").value("invalid_params"));
        Map<String, Object> on = json(admin.post(OPS + "/maintenance", Map.of("on", true, "reason", "Güncelleme öncesi",
                "message", "Sistem 30 dakika bakımda")).andExpect(status().isAccepted()));
        assertThat(on).containsEntry("type", "maintenance.on");
        assertThat(AGENT.calls("POST", "/v1/jobs").getLast().body()).contains("\"message\":\"Sistem 30 dakika bakımda\"");
        AGENT.finish((String) on.get("agentJobId"), "SUCCEEDED", null);

        admin.post(OPS + "/backups", Map.of()).andExpect(status().isUnprocessableContent())
                .andExpect(jsonPath("$.code").value("reason_required"));
        Map<String, Object> run = json(admin.post(OPS + "/backups", Map.of("reason", "SMTP ayarı öncesi"))
                .andExpect(status().isAccepted()));
        assertThat(run).containsEntry("type", "backup.run");
        admin.post(OPS + "/backups/not-an-id/verify", Map.of()).andExpect(status().isUnprocessableContent())
                .andExpect(jsonPath("$.code").value("invalid_backup_id"));

        // another destructive job holds the agent's lock: the panel learns who holds it
        AGENT.lockHeld = true;
        AGENT.lockHolder = "user:" + userId(TestClient.ADMIN_EMAIL);
        try {
            admin.post(OPS + "/backups", Map.of("reason", "İkinci deneme")).andExpect(status().isConflict())
                    .andExpect(jsonPath("$.code").value("lock_held"))
                    .andExpect(jsonPath("$.lock.type").value("backup.run"))
                    .andExpect(jsonPath("$.jobId").value("j-20261204T020000Z-00000000"))
                    .andExpect(jsonPath("$.operation").value("backup.run"))
                    .andExpect(jsonPath("$.acquiredAt").value("2026-12-04T02:00:00Z"))
                    .andExpect(jsonPath("$.requestedBy").value(AGENT.lockHolder))
                    .andExpect(jsonPath("$.requestedByName").value("Sistem Yöneticisi"))
                    .andExpect(jsonPath("$.lock.requestedByName").value("Sistem Yöneticisi"));
            admin.post(OPS + "/lock/break", Map.of("reason", "Kilit takıldı")).andExpect(status().isConflict())
                    .andExpect(jsonPath("$.code").value("lock_not_stale"));
            // break-glass CLI holder: no account behind it, only the opaque reference
            AGENT.lockHolder = "cli:root";
            admin.post(OPS + "/backups", Map.of("reason", "Üçüncü deneme")).andExpect(status().isConflict())
                    .andExpect(jsonPath("$.requestedBy").value("cli:root"))
                    .andExpect(jsonPath("$.requestedByName").doesNotExist());
        } finally {
            AGENT.lockHeld = false;
            AGENT.lockHolder = "cli:root";
        }
        assertThat(jdbc.queryForObject("select count(*) from ops_job where state = 'SUBMIT_FAILED' and error_code = 'lock_held'",
                Integer.class)).isGreaterThanOrEqualTo(1);
        // no lock at all: a specific code, not a generic not_found
        admin.post(OPS + "/lock/break", Map.of("reason", "Kilit takıldı")).andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value("lock_not_held"));
    }

    // ------------------------------------------------------------------ diagnostics

    @Test
    void diagnosticBundleDownloadIsAudited() throws Exception {
        TestClient admin = TestClient.admin(mvc);
        Map<String, Object> job = json(admin.post(OPS + "/diag-bundle", Map.of("logLines", 100)).andExpect(status().isAccepted()));
        String id = (String) job.get("id");
        admin.get(OPS + "/jobs/" + id + "/artifact").andExpect(status().isNotFound());
        AGENT.finish((String) job.get("agentJobId"), "SUCCEEDED", null);
        MvcResult r = admin.get(OPS + "/jobs/" + id + "/artifact").andExpect(status().isOk()).andReturn();
        assertThat(r.getResponse().getContentType()).isEqualTo("application/zip");
        assertThat(r.getResponse().getContentAsByteArray()).isEqualTo(FakeAgent.ZIP);
        assertThat(r.getResponse().getHeader("Content-Disposition")).contains("rdlultra-" + job.get("agentJobId") + ".zip");
        assertThat(r.getResponse().getHeader("X-Artifact-Sha256")).hasSize(64);
        assertThat(audits("ops.artifact.download", id)).isEqualTo(1);
        assertThat(audits("ops.diag.bundle", id)).isEqualTo(1);
    }

    // ------------------------------------------------------------------ authorization

    @Test
    void privilegedAtomNeedsMfaAndTheRole() throws Exception {
        TestClient admin = TestClient.admin(mvc);
        String n = Fixtures.uniq();
        String unit = Fixtures.unit(admin, "core:faculty", Fixtures.rootUnit(admin), "Ops Yetki " + n);
        String p1 = (String) Fixtures.person(admin, "Rana", "Araştırmacı" + n, unit, "core:professor", Map.of()).get("id");
        TestClient researcher = Fixtures.account(mvc, jdbc, admin, p1, "rana." + n + "@example.edu");
        researcher.get(OPS + "/status").andExpect(status().isForbidden());
        researcher.post(OPS + "/backups", Map.of("reason", "deneme yedek")).andExpect(status().isForbidden());

        String p2 = (String) Fixtures.person(admin, "Mfa", "Yok" + n, unit, "core:professor", Map.of()).get("id");
        String email = "nomfa." + n + "@example.edu";
        TestClient noMfa = Fixtures.account(mvc, jdbc, admin, p2, email);
        admin.post("/api/v1/admin/access/assignments", Map.of("userId", userId(email).toString(), "roleCode", "SISTEM_YONETICISI",
                "validFrom", LocalDate.now().toString(), "reason", "test")).andExpect(status().isCreated());
        noMfa.get(OPS + "/status").andExpect(status().isForbidden());
        noMfa.get(OPS + "/jobs").andExpect(status().isForbidden());
        noMfa.post(OPS + "/approvals", Map.of("type", "update.rollback", "reason", "Sürüm hatalı")).andExpect(status().isForbidden());
        new TestClient(mvc).get(OPS + "/status").andExpect(status().isUnauthorized());

        // the seeded system administrator role carries the atom
        assertThat(jdbc.queryForObject("select 'platform.ops.manage' = any(permissions) from role where code = 'SISTEM_YONETICISI' and deleted_at is null",
                Boolean.class)).isTrue();
    }

    // ------------------------------------------------------------------ four-eyes (K30)

    @Test
    @SuppressWarnings("unchecked")
    void fourEyesApprovalBySecondAdministrator() throws Exception {
        TestClient admin = TestClient.admin(mvc);
        TestClient second = secondAdmin(admin);
        UUID adminId = userId(TestClient.ADMIN_EMAIL);
        UUID secondId = UUID.fromString((String) json(second.get("/api/v1/auth/me")).get("id"));

        admin.post(OPS + "/approvals", Map.of("type", "backup.restore", "params", Map.of("backup", "latest")))
                .andExpect(status().isUnprocessableContent()).andExpect(jsonPath("$.code").value("reason_required"));
        admin.post(OPS + "/approvals", Map.of("type", "backup.run", "reason", "Dört göz değil"))
                .andExpect(jsonPath("$.code").value("not_four_eyes_operation"));
        Map<String, Object> req = json(admin.post(OPS + "/approvals", Map.of("type", "backup.restore",
                "params", Map.of("backup", "20261204T023000Z"), "reason", "Yanlış toplu silme geri alınacak"))
                .andExpect(status().isCreated()));
        String id = (String) req.get("id");
        assertThat(req).containsEntry("state", "PENDING_APPROVAL").containsEntry("fourEyes", true);
        assertThat(req.get("expiresAt")).isNotNull();
        assertThat(req.get("agentJobId")).isNull();
        assertThat(audits("ops.approval.requested", id)).isEqualTo(1);
        Fixtures.await("approval notification", () -> notifications(secondId, "OPS_APPROVAL_REQUESTED", "ops-approval:" + id) == 1);
        assertThat(notifications(adminId, "OPS_APPROVAL_REQUESTED", "ops-approval:" + id)).isZero();

        // the requester cannot approve (nor reject) their own request
        admin.post(OPS + "/approvals/" + id + "/decision", Map.of("decision", "APPROVE")).andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("four_eyes_same_user"));
        Map<String, Object> pending = json(second.get(OPS + "/approvals?state=PENDING_APPROVAL").andExpect(status().isOk()));
        assertThat((List<Map<String, Object>>) pending.get("items")).anySatisfy(i -> assertThat(i).containsEntry("id", id));

        // a second MFA-verified administrator approves → submitted with approvedBy/approvalMode; the agent does not
        // implement restores before O4 → recorded as SUBMIT_FAILED / not_implemented, both are told
        Map<String, Object> decided = json(second.post(OPS + "/approvals/" + id + "/decision",
                Map.of("decision", "APPROVE", "note", "Kontrol ettim")).andExpect(status().isOk()));
        assertThat(decided).containsEntry("approvalMode", "four-eyes").containsEntry("approvedBy", secondId.toString())
                .containsEntry("state", "SUBMIT_FAILED").containsEntry("errorCode", "not_implemented")
                .containsEntry("phase", "O4");
        Map<String, Object> sent = Json.read(AGENT.calls("POST", "/v1/jobs").getLast().body(), Map.class);
        assertThat(sent).containsEntry("type", "backup.restore").containsEntry("approvedBy", "user:" + secondId)
                .containsEntry("approvalMode", "four-eyes").containsEntry("requestedBy", "user:" + adminId);
        assertThat(audits("ops.approval.approved", id)).isEqualTo(1);
        Fixtures.await("failed notification (requester)", () -> notifications(adminId, "OPS_JOB_FAILED", "ops-job:" + id) == 1);
        Fixtures.await("failed notification (approver)", () -> notifications(secondId, "OPS_JOB_FAILED", "ops-job:" + id) == 1);
        second.post(OPS + "/approvals/" + id + "/decision", Map.of("decision", "APPROVE")).andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("approval_not_pending"));

        // reject path and withdrawal
        String r2 = (String) json(admin.post(OPS + "/approvals", Map.of("type", "secret.rotate", "params", Map.of("secret", "kek"),
                "reason", "Yıllık KEK rotasyonu")).andExpect(status().isCreated())).get("id");
        second.post(OPS + "/approvals/" + r2 + "/decision", Map.of("decision", "REJECT", "note", "Yedek güncel değil"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.state").value("REJECTED"));
        String r3 = (String) json(admin.post(OPS + "/approvals", Map.of("type", "update.rollback",
                "reason", "Sürüm 0.3 hatalı")).andExpect(status().isCreated())).get("id");
        admin.post(OPS + "/jobs/" + r3 + "/cancel", Map.of("reason", "Sorun başka yerde")).andExpect(status().isAccepted())
                .andExpect(jsonPath("$.state").value("WITHDRAWN"));
    }

    @Test
    void approvalExpiresAfter24Hours() throws Exception {
        TestClient admin = TestClient.admin(mvc);
        TestClient second = secondAdmin(admin);
        String id = (String) json(admin.post(OPS + "/approvals", Map.of("type", "update.rollback",
                "reason", "Sürüm geri alınmalı")).andExpect(status().isCreated())).get("id");
        // 24 h pass (the window is checked against the clock at decision time and by the scheduled sweep)
        jdbc.update("update ops_job set requested_at = requested_at - interval '25 hours', "
                + "expires_at = expires_at - interval '25 hours' where id = ?", UUID.fromString(id));
        second.post(OPS + "/approvals/" + id + "/decision", Map.of("decision", "APPROVE")).andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("approval_expired"));
        assertThat(jdbc.queryForObject("select state from ops_job where id = ?", String.class, UUID.fromString(id)))
                .isEqualTo("EXPIRED");
        assertThat(audits("ops.approval.expired", id)).isEqualTo(1);
        assertThat(AGENT.calls("POST", "/v1/jobs").stream().noneMatch(c -> id.equals(c.headers().get("Idempotency-Key")))).isTrue();
    }

    @Test
    void singleApprovalModeIsAudited() throws Exception {
        TestClient admin = TestClient.admin(mvc);
        try {
            admin.put(OPS + "/policy", Map.of("fourEyes", false)).andExpect(status().isUnprocessableContent());
            admin.put(OPS + "/policy", Map.of("fourEyes", false, "reason", "Tek yöneticili kurum (K30)"))
                    .andExpect(status().isOk()).andExpect(jsonPath("$.fourEyes").value(false));
            assertThat(audits("ops.policy.four_eyes_disabled", "1")).isGreaterThanOrEqualTo(1);
            Map<String, Object> r = json(admin.post(OPS + "/approvals", Map.of("type", "update.rollback",
                    "reason", "Tek onayla geri al")).andExpect(status().isCreated()));
            String id = (String) r.get("id");
            assertThat(r).containsEntry("approvalMode", "single").containsEntry("state", "SUBMIT_FAILED")
                    .containsEntry("errorCode", "not_implemented").containsEntry("phase", "O5");
            assertThat(jdbc.queryForObject("select reason from audit_event where action = 'ops.approval.single' and entity_id = ?",
                    String.class, id)).startsWith("single approval");
            assertThat(AGENT.calls("POST", "/v1/jobs").getLast().body()).contains("\"approvalMode\":\"single\"");
        } finally {
            admin.put(OPS + "/policy", Map.of("fourEyes", true, "reason", "Dört göz yeniden açık")).andExpect(status().isOk());
        }
    }

    // ------------------------------------------------------------------ helpers

    /** Opens an SSE endpoint through MockMvc and returns the relayed body once the agent ended the stream. */
    String stream(TestClient c, String url, String lastEventId) throws Exception {
        return streamResult(c, url, lastEventId).getResponse().getContentAsString();
    }

    MvcResult streamResult(TestClient c, String url, String lastEventId) throws Exception {
        var b = get(url).accept(MediaType.TEXT_EVENT_STREAM).cookie(c.session());
        if (lastEventId != null) {
            b.header("Last-Event-ID", lastEventId);
        }
        MvcResult r = mvc.perform(b).andExpect(request().asyncStarted()).andReturn();
        r.getAsyncResult(10_000);
        // the container's ASYNC re-dispatch after completion passes the security chain (session context)
        mvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.asyncDispatch(r))
                .andExpect(status().isOk());
        return r;
    }
}
