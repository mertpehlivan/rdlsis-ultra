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
                "validFrom", LocalDate.now(java.time.ZoneOffset.UTC).toString(), "reason", "second operator")).andExpect(status().isCreated());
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
                .anySatisfy(o -> assertThat(o).containsEntry("type", "secret.rotate").containsEntry("implemented", true)
                        .containsEntry("phase", "O6"))
                .anySatisfy(o -> assertThat(o).containsEntry("type", "update.rollback").containsEntry("implemented", true)
                        .containsEntry("phase", "O5"));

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
        Map<String, Object> hb = json(admin.get(OPS + "/heartbeat").andExpect(status().isOk()));
        assertThat(hb).containsEntry("schemaValid", true).containsEntry("payloadText", FakeAgent.HEARTBEAT_TEXT)
                .containsEntry("sha256", net.rdlultra.shared.crypto.Hashing.sha256Hex(FakeAgent.HEARTBEAT_TEXT));
        assertThat((List<String>) hb.get("violations")).isEmpty();
        assertThat(json(admin.get(OPS + "/heartbeat/preview"))).containsEntry("payloadText", FakeAgent.HEARTBEAT_TEXT);
        Map<String, Object> payload = (Map<String, Object>) hb.get("payload");
        // schema assertion: exactly the K28 key set, nothing institution-specific
        assertThat(payload.keySet()).containsExactly("schema", "installationId", "sentAt", "release", "components", "tls",
                "backup", "disk", "settings", "hardening", "import");
        assertThat((String) hb.get("payloadText")).doesNotContain("@", "example.edu", "arastirma", "127.0.0.1", "Yönetici");
        assertThat((Map<String, Object>) hb.get("agent")).containsEntry("endpoint", "https://fleet.rdlultra.net/v1/heartbeat");

        // the decision moved to the versioned settings (PUT heartbeat); the policy endpoint refuses it
        admin.put(OPS + "/policy", Map.of("heartbeatEnabled", false, "reason", "Kurul kararı 2026/12"))
                .andExpect(status().isUnprocessableContent()).andExpect(jsonPath("$.code").value("heartbeat_setting_moved"));
        admin.put(OPS + "/heartbeat", Map.of("enabled", false)).andExpect(status().isUnprocessableContent())
                .andExpect(jsonPath("$.code").value("reason_required"));

        // a leaky agent: the API shows the violation (paths only, never the value)
        AGENT.heartbeatPayloadText = FakeAgent.HEARTBEAT_TEXT.replace("\"import\":", "\"domain\":\"arastirma.example.edu.tr\",\"import\":");
        try {
            Map<String, Object> leaky = json(admin.get(OPS + "/heartbeat").andExpect(status().isOk()));
            assertThat(leaky).containsEntry("schemaValid", false);
            assertThat((List<String>) leaky.get("violations")).containsExactly("$: unexpected property domain")
                    .allSatisfy(v -> assertThat(v).doesNotContain("arastirma"));
        } finally {
            AGENT.heartbeatPayloadText = FakeAgent.HEARTBEAT_TEXT;
        }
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
        assertThat(r.getResponse().getHeader("Content-Disposition")).contains("diag.zip");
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
                "validFrom", LocalDate.now(java.time.ZoneOffset.UTC).toString(), "reason", "test")).andExpect(status().isCreated());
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
        // O4: typed confirmation, a valid backup, a target inside [end of the backup, newest WAL]
        String phrase = restorePhrase();
        admin.post(OPS + "/approvals", Map.of("type", "backup.restore", "params", Map.of("backup", "20261204T023000Z"),
                        "reason", "Yanlış toplu silme geri alınacak", "confirmation", "GERI YUKLE yanlış"))
                .andExpect(status().isUnprocessableContent()).andExpect(jsonPath("$.code").value("confirmation_mismatch"));
        admin.post(OPS + "/approvals", Map.of("type", "backup.restore", "params", Map.of("backup", "20261203T023000Z"),
                        "reason", "Yanlış toplu silme geri alınacak", "confirmation", phrase))
                .andExpect(jsonPath("$.code").value("backup_not_restorable"));
        admin.post(OPS + "/approvals", Map.of("type", "backup.restore", "params", Map.of("backup", "20261204T023000Z",
                        "targetTime", "2026-12-04T02:00:00Z"), "reason", "Yanlış toplu silme geri alınacak", "confirmation", phrase))
                .andExpect(jsonPath("$.code").value("target_out_of_range"));
        admin.post(OPS + "/approvals", Map.of("type", "backup.restore", "params", Map.of("backup", "20261204T023000Z",
                        "targetTime", "2026-12-04T14:30:00Z"), "reason", "Yanlış toplu silme geri alınacak", "confirmation", phrase))
                .andExpect(jsonPath("$.code").value("target_out_of_range"));
        Map<String, Object> req = json(admin.post(OPS + "/approvals", Map.of("type", "backup.restore",
                "params", Map.of("backup", "20261204T023000Z", "targetTime", "2026-12-04T13:00:00Z"),
                "reason", "Yanlış toplu silme geri alınacak", "confirmation", "  " + phrase.toLowerCase(java.util.Locale.forLanguageTag("tr")).replace(" ", "   ")))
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

        // a second MFA-verified administrator approves → submitted with approvedBy/approvalMode (O4: implemented)
        Map<String, Object> decided = json(second.post(OPS + "/approvals/" + id + "/decision",
                Map.of("decision", "APPROVE", "note", "Kontrol ettim")).andExpect(status().isOk()));
        assertThat(decided).containsEntry("approvalMode", "four-eyes").containsEntry("approvedBy", secondId.toString())
                .containsEntry("state", "RUNNING");
        Map<String, Object> sent = Json.read(AGENT.calls("POST", "/v1/jobs").getLast().body(), Map.class);
        assertThat(sent).containsEntry("type", "backup.restore").containsEntry("approvedBy", "user:" + secondId)
                .containsEntry("approvalMode", "four-eyes").containsEntry("requestedBy", "user:" + adminId)
                .containsEntry("params", Map.of("backup", "20261204T023000Z", "targetTime", "2026-12-04T13:00:00Z"));
        assertThat(audits("ops.approval.approved", id)).isEqualTo(1);
        // the restore fails and is rolled back: both are told
        AGENT.finish((String) decided.get("agentJobId"), "ROLLED_BACK", "rolled_back");
        json(admin.get(OPS + "/jobs/" + id).andExpect(status().isOk()));
        Fixtures.await("failed notification (requester)", () -> notifications(adminId, "OPS_JOB_FAILED", "ops-job:" + id) == 1);
        Fixtures.await("failed notification (approver)", () -> notifications(secondId, "OPS_JOB_FAILED", "ops-job:" + id) == 1);
        second.post(OPS + "/approvals/" + id + "/decision", Map.of("decision", "APPROVE")).andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("approval_not_pending"));

        // reject path and withdrawal
        String r2 = (String) json(admin.post(OPS + "/approvals", Map.of("type", "secret.rotate", "params", Map.of("secret", "kek"),
                "reason", "Yıllık KEK rotasyonu", "confirmation", kekPhrase())).andExpect(status().isCreated())).get("id");
        second.post(OPS + "/approvals/" + r2 + "/decision", Map.of("decision", "REJECT", "note", "Yedek güncel değil"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.state").value("REJECTED"));
        String r3 = (String) json(admin.post(OPS + "/approvals", Map.of("type", "secret.rotate", "params", Map.of("secret", "kek"),
                "reason", "KEK rotasyonu öne alınacak", "confirmation", kekPhrase())).andExpect(status().isCreated())).get("id");
        admin.post(OPS + "/jobs/" + r3 + "/cancel", Map.of("reason", "Sorun başka yerde")).andExpect(status().isAccepted())
                .andExpect(jsonPath("$.state").value("WITHDRAWN"));
    }

    @Test
    void approvalExpiresAfter24Hours() throws Exception {
        TestClient admin = TestClient.admin(mvc);
        TestClient second = secondAdmin(admin);
        String id = (String) json(admin.post(OPS + "/approvals", Map.of("type", "secret.rotate", "params", Map.of("secret", "kek"),
                "reason", "KEK yenilenmeli", "confirmation", kekPhrase())).andExpect(status().isCreated())).get("id");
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
            Map<String, Object> r = json(admin.post(OPS + "/approvals", Map.of("type", "secret.rotate",
                    "params", Map.of("secret", "kek"), "reason", "Tek onayla KEK rotasyonu", "confirmation", kekPhrase()))
                    .andExpect(status().isCreated()));
            String id = (String) r.get("id");
            assertThat(r).containsEntry("approvalMode", "single").containsEntry("state", "RUNNING");
            AGENT.finish((String) r.get("agentJobId"), "SUCCEEDED", null);
            json(admin.get(OPS + "/jobs/" + id).andExpect(status().isOk()));
            assertThat(jdbc.queryForObject("select reason from audit_event where action = 'ops.approval.single' and entity_id = ?",
                    String.class, id)).startsWith("single approval");
            assertThat(AGENT.calls("POST", "/v1/jobs").getLast().body()).contains("\"approvalMode\":\"single\"");
        } finally {
            admin.put(OPS + "/policy", Map.of("fourEyes", true, "reason", "Dört göz yeniden açık")).andExpect(status().isOk());
        }
    }

    // ------------------------------------------------------------------ helpers

    // ------------------------------------------------------------------ certificates and secrets (O6)

    @Test
    @SuppressWarnings("unchecked")
    void certificateCheckNotifiesOncePerThresholdAndUploadKeepsNoKey() throws Exception {
        TestClient admin = TestClient.admin(mvc);
        UUID adminId = userId(TestClient.ADMIN_EMAIL);
        Map<String, Object> saved = AGENT.certStatus;
        try {
            // custom certificate, 6 days left: the 7-day threshold, once however often it is checked
            AGENT.certStatus = FakeAgent.certStatus("custom", 6, false);
            String sha = at(AGENT.certStatus, "installed", "sha256");
            Map<String, Object> m = json(admin.post(OPS + "/certs/check", Map.of()).andExpect(status().isOk()));
            assertThat(m).containsEntry("daysLeft", 6);
            String key = "ops-cert:" + sha + ":7";
            Fixtures.await("expiry notification", () -> notifications(adminId, "OPS_CERT_EXPIRING", key) == 1);
            admin.post(OPS + "/certs/check", Map.of()).andExpect(status().isOk());
            admin.get(OPS + "/certs").andExpect(status().isOk()).andExpect(jsonPath("$.daysLeft").value(6));
            Thread.sleep(500);
            assertThat(notifications(adminId, "OPS_CERT_EXPIRING", key)).isEqualTo(1);
            assertThat(jdbc.queryForObject("select link from notification where user_id = ? and dedupe_key = ?", String.class,
                    adminId, key)).isEqualTo("/panel/admin/system/certificates");
            assertThat(audits("ops.cert.check", "tls")).isGreaterThanOrEqualTo(2);

            // ACME renewal stuck (3 days left)
            AGENT.certStatus = FakeAgent.certStatus("acme", 3, true);
            String acmeSha = (String) ((Map<String, Object>) ((List<Map<String, Object>>) AGENT.certStatus.get("targets")).getFirst()
                    .get("leaf")).get("sha256");
            admin.post(OPS + "/certs/check", Map.of()).andExpect(status().isOk());
            Fixtures.await("renewal stuck notification", () -> notifications(adminId, "OPS_CERT_RENEWAL_STUCK",
                    "ops-cert-stuck:arastirma.example.edu.tr:" + acmeSha) == 1);
            Fixtures.await("3-day threshold", () -> notifications(adminId, "OPS_CERT_EXPIRING", "ops-cert:" + acmeSha + ":7") == 1);

            // the internal CA renews itself: no notification however short the certificate
            AGENT.certStatus = FakeAgent.certStatus("internal", 2, false);
            String internalSha = at(((List<Map<String, Object>>) AGENT.certStatus.get("targets")).getFirst(), "leaf", "sha256");
            admin.post(OPS + "/certs/check", Map.of()).andExpect(status().isOk());
            Thread.sleep(500);
            assertThat(notifications(adminId, "OPS_CERT_EXPIRING", "ops-cert:" + internalSha + ":1")).isZero();
        } finally {
            AGENT.certStatus = saved;
        }

        // upload: the key transits to the agent once and is never stored, returned or audited
        String keyPem = "-----BEGIN PRIVATE KEY-----\nGIZLIANAHTARMATERYALI\n-----END PRIVATE KEY-----\n";
        Map<String, Object> up = json(admin.post(OPS + "/certs/upload", Map.of("certPem",
                "-----BEGIN CERTIFICATE-----\nMIIB\n-----END CERTIFICATE-----\n", "keyPem", keyPem, "reason", "Kurumsal sertifika"))
                .andExpect(status().isOk()));
        assertThat(up).containsEntry("ok", true);
        assertThat(Json.write(up)).doesNotContain("GIZLIANAHTAR");
        assertThat(AGENT.calls("POST", "/v1/certs/upload").getLast().body()).contains("GIZLIANAHTAR");
        assertThat(audits("ops.cert.upload", "c".repeat(64))).isEqualTo(1);
        Map<String, Object> bad = json(admin.post(OPS + "/certs/upload", Map.of("certPem",
                "-----BEGIN CERTIFICATE-----\nMIIB\n-----END CERTIFICATE-----\n", "keyPem", keyPem.replace("GIZLI", "MISMATCH"),
                "reason", "Yanlış anahtar denemesi")).andExpect(status().isOk()));
        assertThat(bad).containsEntry("ok", false);
        assertThat((List<Map<String, Object>>) bad.get("problems")).extracting(p -> p.get("code")).containsExactly("key_mismatch");
        Integer leaked = jdbc.queryForObject("select count(*) from audit_event where coalesce(changes::text, '') like '%ANAHTARMATERYAL%' "
                + "or coalesce(reason, '') like '%ANAHTARMATERYAL%'", Integer.class);
        assertThat(leaked).isZero();
        Integer settingsLeak = jdbc.queryForObject("select count(*) from app_setting where coalesce(value::text, '') like '%ANAHTARMATERYAL%'",
                Integer.class);
        assertThat(settingsLeak).isZero();
    }

    @Test
    @SuppressWarnings("unchecked")
    void secretRotationRequests() throws Exception {
        TestClient admin = TestClient.admin(mvc);
        Map<String, Object> view = json(admin.get(OPS + "/secrets").andExpect(status().isOk()));
        assertThat((List<Map<String, Object>>) view.get("items")).extracting(i -> i.get("kind"))
                .containsExactly("smtp", "maw", "db", "agent", "kek");
        assertThat((List<Map<String, Object>>) view.get("items")).filteredOn(i -> "agent".equals(i.get("kind")))
                .singleElement().satisfies(i -> assertThat(i).containsEntry("keyId", "k-0123456789abcdef"));
        assertThat((Map<String, Object>) view.get("kek")).containsKeys("currentKid", "sealingKid", "retired", "values", "macGraceDays");
        assertThat(Json.write(view)).doesNotContain("password").doesNotContain("Base64");

        admin.post(OPS + "/secrets/smtp/rotate", Map.of("reason", "Parola sızdı")).andExpect(status().isUnprocessableContent())
                .andExpect(jsonPath("$.code").value("invalid_secret"));
        admin.post(OPS + "/secrets/db/rotate", Map.of()).andExpect(status().isUnprocessableContent())
                .andExpect(jsonPath("$.code").value("reason_required"));
        Map<String, Object> job = json(admin.post(OPS + "/secrets/db/rotate", Map.of("reason", "Yıllık parola yenileme"))
                .andExpect(status().isAccepted()));
        assertThat(job).containsEntry("type", "secret.rotate").containsEntry("state", "RUNNING");
        assertThat(Json.read(AGENT.calls("POST", "/v1/jobs").getLast().body(), Map.class)).containsEntry("params", Map.of("secret", "db"));
        admin.post(OPS + "/secrets/db/rotate", Map.of("reason", "İkinci deneme")).andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("secret_rotation_running"));
        assertThat(audits("ops.secret.rotate", (String) job.get("id"))).isEqualTo(1);
        AGENT.finish((String) job.get("agentJobId"), "SUCCEEDED", null);
        json(admin.get(OPS + "/jobs/" + job.get("id")).andExpect(status().isOk()));
        Map<String, Object> after = json(admin.get(OPS + "/secrets").andExpect(status().isOk()));
        assertThat((List<Map<String, Object>>) after.get("items")).filteredOn(i -> "db".equals(i.get("kind"))).singleElement()
                .satisfies(i -> assertThat(i.get("lastRotatedAt")).isNotNull());

        // the KEK: four-eyes request with the typed confirmation
        admin.post(OPS + "/approvals", Map.of("type", "secret.rotate", "params", Map.of("secret", "kek"),
                "reason", "Yıllık KEK rotasyonu", "confirmation", "ANAHTARI YENILE yanlış")).andExpect(status().isUnprocessableContent())
                .andExpect(jsonPath("$.code").value("confirmation_mismatch"));
    }

    /** "ANAHTARI YENİLE &lt;institution short name&gt;" of the test installation. */
    String kekPhrase() {
        List<String> names = jdbc.queryForList("select short_name from institution_settings where short_name is not null", String.class);
        return names.isEmpty() || names.getFirst().isBlank() ? "ANAHTARI YENİLE" : "ANAHTARI YENİLE " + names.getFirst().strip();
    }

    /** "GERİ YÜKLE &lt;institution short name&gt;" of the test installation. */
    String restorePhrase() {
        List<String> names = jdbc.queryForList("select short_name from institution_settings where short_name is not null", String.class);
        return names.isEmpty() || names.getFirst().isBlank() ? "GERİ YÜKLE" : "GERİ YÜKLE " + names.getFirst().strip();
    }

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
