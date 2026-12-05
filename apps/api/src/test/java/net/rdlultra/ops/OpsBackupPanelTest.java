package net.rdlultra.ops;

import net.rdlultra.Fixtures;
import net.rdlultra.IntegrationTest;
import net.rdlultra.TestClient;
import net.rdlultra.shared.json.Json;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.ApplicationContext;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;

import java.lang.reflect.Method;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

import static net.rdlultra.TestClient.json;
import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * O4 backup panel API against a signature-verifying fake agent: restore drills and their schedule (system jobs),
 * offsite target with sealed credentials (never shown back, only in the signed submission), one-time download links,
 * the backup list extras, failure notifications of system jobs, and adoption of a restore the database forgot.
 */
@IntegrationTest
class OpsBackupPanelTest {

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
        r.add("app.ops.backup-schedule-initial-delay", () -> "PT1H"); // driven explicitly below
        r.add("app.ops.mirror-interval", () -> "PT1H");
    }

    @AfterAll
    static void stop() {
        AGENT.server.stop(0);
    }

    @Autowired
    MockMvc mvc;
    @Autowired
    JdbcTemplate jdbc;
    @Autowired
    ApplicationContext ctx;

    static final String OPS = "/api/v1/admin/ops";
    static final String SECRET = "wJalrXUtnFEMI/K7MDENG/bPxRfiCYEXAMPLEKEY";
    static final String KEY_ID = "AKIAIOSFODNN7EXAMPLE";

    int audits(String action) {
        Integer n = jdbc.queryForObject("select count(*) from audit_event where action = ?", Integer.class, action);
        return n == null ? 0 : n;
    }

    /** Runs a package-private scheduled component of the ops module (as its scheduler would). */
    void runScheduled(String beanClass, String method) throws Exception {
        Object bean = ctx.getBean(Class.forName("net.rdlultra.ops.internal." + beanClass));
        Method m = bean.getClass().getMethod(method);
        m.setAccessible(true);
        m.invoke(bean);
    }

    @Test
    @SuppressWarnings("unchecked")
    void drillJobScheduleAndSystemJobFailureNotification() throws Exception {
        TestClient admin = TestClient.admin(mvc);
        Map<String, Object> job = json(admin.post(OPS + "/backups/20261204T023000Z/verify", Map.of("reason", "tatbikat", "drill", true))
                .andExpect(status().isAccepted()));
        Map<String, Object> sent = Json.read(AGENT.calls("POST", "/v1/jobs").getLast().body(), Map.class);
        assertThat(sent).containsEntry("type", "backup.verify")
                .containsEntry("params", Map.of("backup", "20261204T023000Z", "drill", true));
        assertThat(audits("ops.backup.drill")).isGreaterThanOrEqualTo(1);
        Map<String, Object> agentJob = AGENT.jobs.get((String) job.get("agentJobId"));
        agentJob.put("result", Map.of("backup", "20261204T023000Z", "status", "valid", "drill",
                Map.of("passed", true, "rtoSeconds", 41, "rtoOk", true, "schemaVersion", "27", "counts", Map.of("people", 3))));
        AGENT.finish((String) job.get("agentJobId"), "SUCCEEDED", null);
        admin.get(OPS + "/jobs/" + job.get("id")).andExpect(status().isOk());

        Map<String, Object> drills = json(admin.get(OPS + "/backups/drills").andExpect(status().isOk()));
        List<Map<String, Object>> items = (List<Map<String, Object>>) drills.get("items");
        assertThat(items.getFirst()).containsEntry("id", job.get("id")).containsEntry("state", "SUCCEEDED")
                .containsEntry("trigger", "user").containsEntry("backup", "20261204T023000Z");
        assertThat((Map<String, Object>) items.getFirst().get("drill")).containsEntry("rtoSeconds", 41);
        assertThat((Map<String, Object>) drills.get("schedule")).containsEntry("enabled", true).containsEntry("intervalDays", 91)
                .containsEntry("lastPassed", true);

        // schedule: reason required, interval bounded, audited
        admin.put(OPS + "/backups/drills/schedule", Map.of("enabled", true, "intervalDays", 10, "reason", "daha sık"))
                .andExpect(status().isUnprocessableContent()).andExpect(jsonPath("$.code").value("invalid_interval"));
        admin.put(OPS + "/backups/drills/schedule", Map.of("enabled", true, "intervalDays", 30))
                .andExpect(status().isUnprocessableContent()).andExpect(jsonPath("$.code").value("reason_required"));
        admin.put(OPS + "/backups/drills/schedule", Map.of("enabled", true, "intervalDays", 30, "reason", "aylık tatbikat"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.intervalDays").value(30));

        // the scheduler starts a drill once the last one is older than the interval — as a system job
        jdbc.update("update ops_job set requested_at = requested_at - interval '40 days' where op_type = 'backup.verify'");
        int before = AGENT.calls("POST", "/v1/jobs").size();
        runScheduled("BackupScheduler", "run");
        assertThat(AGENT.calls("POST", "/v1/jobs")).hasSize(before + 1);
        Map<String, Object> sys = Json.read(AGENT.calls("POST", "/v1/jobs").getLast().body(), Map.class);
        assertThat(sys).containsEntry("requestedBy", "system:schedule").containsEntry("type", "backup.verify");
        assertThat((Map<String, Object>) sys.get("params")).containsEntry("drill", true);
        String sysId = AGENT.calls("POST", "/v1/jobs").getLast().headers().get("Idempotency-Key");
        assertThat(jdbc.queryForObject("select origin from ops_job where id = ?", String.class, UUID.fromString(sysId)))
                .isEqualTo("schedule");
        // no second drill while one is open
        runScheduled("BackupScheduler", "run");
        assertThat(AGENT.calls("POST", "/v1/jobs")).hasSize(before + 1);
        // a failed system job notifies every operator
        String agentId = jdbc.queryForObject("select agent_job_id from ops_job where id = ?", String.class, UUID.fromString(sysId));
        AGENT.finish(agentId, "FAILED", "drill_failed");
        admin.get(OPS + "/jobs/" + sysId).andExpect(status().isOk()).andExpect(jsonPath("$.origin").value("schedule"));
        UUID adminId = jdbc.queryForObject("select id from user_account where lower(email) = lower(?)", UUID.class, TestClient.ADMIN_EMAIL);
        Fixtures.await("drill failure notification", () -> jdbc.queryForObject(
                "select count(*) from notification where user_id = ? and type = 'OPS_JOB_FAILED' and dedupe_key = ?",
                Integer.class, adminId, "ops-job:" + sysId) == 1);
        // switching the schedule off stops it
        admin.put(OPS + "/backups/drills/schedule", Map.of("enabled", false, "intervalDays", 30, "reason", "tatbikat kapalı"))
                .andExpect(status().isOk());
        jdbc.update("update ops_job set requested_at = requested_at - interval '400 days' where op_type = 'backup.verify'");
        runScheduled("BackupScheduler", "run");
        assertThat(AGENT.calls("POST", "/v1/jobs")).hasSize(before + 1);
        admin.put(OPS + "/backups/drills/schedule", Map.of("enabled", true, "intervalDays", 91, "reason", "varsayılana dön"))
                .andExpect(status().isOk());
    }

    @Test
    @SuppressWarnings("unchecked")
    void offsiteCredentialsAreSealedAndOnlySentToTheAgent() throws Exception {
        TestClient admin = TestClient.admin(mvc);
        Map<String, Object> s3 = Map.of("endpoint", "https://s3.example.org", "region", "eu-central-1", "bucket", "uni-backups",
                "prefix", "rdl/prod", "pathStyle", true);
        // plain http is refused (credentials only over TLS) and so are unknown kinds / missing credentials
        admin.put(OPS + "/backups/offsite", Map.of("enabled", true, "kind", "s3", "s3", Map.of("endpoint", "http://s3.example.org",
                        "bucket", "uni-backups"), "retentionDays", 90, "secrets", Map.of("accessKeyId", KEY_ID, "secretAccessKey", SECRET),
                "reason", "uzak kopya")).andExpect(status().isUnprocessableContent())
                .andExpect(jsonPath("$.code").value("invalid_offsite_target"));
        admin.put(OPS + "/backups/offsite", Map.of("enabled", true, "kind", "s3", "s3", s3, "retentionDays", 90,
                "reason", "uzak kopya")).andExpect(status().isUnprocessableContent())
                .andExpect(jsonPath("$.code").value("offsite_secrets_required"));
        String body = admin.put(OPS + "/backups/offsite", Map.of("enabled", true, "kind", "s3", "s3", s3, "retentionDays", 90,
                        "secrets", Map.of("accessKeyId", KEY_ID, "secretAccessKey", SECRET), "reason", "uzak kopya"))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
        assertThat(body).doesNotContain(SECRET).doesNotContain(KEY_ID);
        Map<String, Object> got = json(admin.get(OPS + "/backups/offsite").andExpect(status().isOk()));
        assertThat(got).containsEntry("configured", true).containsEntry("kind", "s3").containsEntry("retentionDays", 90);
        assertThat((Map<String, Object>) got.get("secretsSet")).containsEntry("accessKeyId", true)
                .containsEntry("secretAccessKey", true).containsEntry("password", false);
        assertThat(Json.write(got)).doesNotContain(SECRET).doesNotContain(KEY_ID);
        // at rest: sealed (no plaintext in the row or the audit trail)
        byte[] sealed = jdbc.queryForObject("select offsite_secret from ops_backup_settings where id = 1", byte[].class);
        assertThat(new String(sealed, java.nio.charset.StandardCharsets.ISO_8859_1)).doesNotContain(SECRET);
        assertThat(jdbc.queryForObject("select count(*) from audit_event where changes::text like ? or changes::text like ?",
                Integer.class, "%" + SECRET + "%", "%" + KEY_ID + "%")).isZero();
        assertThat(audits("ops.backup.offsite_settings")).isGreaterThanOrEqualTo(1);

        // a later update without credentials keeps the stored ones
        admin.put(OPS + "/backups/offsite", Map.of("enabled", true, "kind", "s3", "s3", s3, "retentionDays", 30,
                "reason", "saklama 30 gün")).andExpect(status().isOk()).andExpect(jsonPath("$.retentionDays").value(30));

        // write-read test: secrets only in the signed submission, not in params nor the API's job record
        Map<String, Object> test = json(admin.post(OPS + "/backups/offsite/test", Map.of("reason", "bağlantı testi"))
                .andExpect(status().isAccepted()));
        String agentId = (String) test.get("agentJobId");
        assertThat((Map<String, Object>) AGENT.secrets.get(agentId)).containsEntry("accessKeyId", KEY_ID)
                .containsEntry("secretAccessKey", SECRET);
        Map<String, Object> params = (Map<String, Object>) AGENT.jobs.get(agentId).get("params");
        assertThat(params).containsEntry("mode", "test");
        assertThat((Map<String, Object>) params.get("target")).containsEntry("kind", "s3").containsEntry("bucket", "uni-backups")
                .doesNotContainKey("secretAccessKey");
        assertThat(jdbc.queryForObject("select count(*) from ops_job where params::text like ? or coalesce(result::text, '') like ?",
                Integer.class, "%" + SECRET + "%", "%" + SECRET + "%")).isZero();
        AGENT.finish(agentId, "SUCCEEDED", null);
        admin.get(OPS + "/jobs/" + test.get("id")).andExpect(status().isOk());

        // copy now + per-backup status in the list (only for the current target)
        Map<String, Object> copy = json(admin.post(OPS + "/backups/20261204T023000Z/offsite", Map.of("reason", "elle kopya"))
                .andExpect(status().isAccepted()));
        Map<String, Object> copyParams = (Map<String, Object>) AGENT.jobs.get((String) copy.get("agentJobId")).get("params");
        assertThat(copyParams).containsEntry("mode", "copy").containsEntry("backup", "20261204T023000Z").containsEntry("retentionDays", 30);
        AGENT.finish((String) copy.get("agentJobId"), "SUCCEEDED", null);
        admin.get(OPS + "/jobs/" + copy.get("id")).andExpect(status().isOk());
        Map<String, Object> list = json(admin.get(OPS + "/backups").andExpect(status().isOk()));
        Map<String, Object> off = (Map<String, Object>) list.get("offsite");
        assertThat(off).containsEntry("configured", true).containsEntry("enabled", true).containsEntry("kind", "s3");
        assertThat((Map<String, Object>) ((Map<String, Object>) off.get("copies")).get("20261204T023000Z"))
                .containsEntry("state", "SUCCEEDED");
        assertThat((Map<String, Object>) off.get("lastTest")).containsEntry("state", "SUCCEEDED");
        assertThat(list).containsKeys("drills", "erasureLedger", "retentionDays");
        assertThat((Map<String, Object>) list.get("erasureLedger")).containsKeys("available", "verified", "entries");
        assertThat(Json.write(list)).doesNotContain(SECRET);

        // the scheduler does not copy a backup again that already has a successful copy on this target
        int before = AGENT.calls("POST", "/v1/jobs").size();
        jdbc.update("update ops_backup_settings set drill_enabled = false");
        try {
            runScheduled("BackupScheduler", "run");
            assertThat(AGENT.calls("POST", "/v1/jobs")).hasSize(before);
            // a changed target has no copy yet → nightly copy as a system job
            admin.put(OPS + "/backups/offsite", Map.of("enabled", true, "kind", "sftp", "sftp", Map.of("host", "backup.example.org",
                    "port", 2222, "username", "rdl", "path", "/srv/rdl", "hostKey",
                    "ssh-ed25519 AAAAC3NzaC1lZDI1NTE5AAAAIOMqqnkVzrm0SdG6UOoqKLsabgH5C9okWi0dh2l9GKJl"), "retentionDays", 0,
                    "secrets", Map.of("password", "s3cr3t-Passw0rd"), "reason", "sftp hedefi")).andExpect(status().isOk());
            runScheduled("BackupScheduler", "run");
            assertThat(AGENT.calls("POST", "/v1/jobs")).hasSize(before + 1);
            Map<String, Object> sys = Json.read(AGENT.calls("POST", "/v1/jobs").getLast().body(), Map.class);
            assertThat(sys).containsEntry("requestedBy", "system:schedule").containsEntry("type", "backup.offsite");
            assertThat((Map<String, Object>) sys.get("secrets")).containsEntry("password", "s3cr3t-Passw0rd");
            assertThat((Map<String, Object>) sys.get("params")).doesNotContainKey("retentionDays");
        } finally {
            jdbc.update("update ops_backup_settings set drill_enabled = true");
        }
    }

    @Test
    void downloadLinkIsSingleUseAndBoundToTheIssuer() throws Exception {
        TestClient admin = TestClient.admin(mvc);
        admin.post(OPS + "/backups/20261204T023000Z/download-link", Map.of()).andExpect(status().isUnprocessableContent())
                .andExpect(jsonPath("$.code").value("reason_required"));
        admin.post(OPS + "/backups/20261101T023000Z/download-link", Map.of("reason", "denetim kopyası"))
                .andExpect(jsonPath("$.code").value("backup_not_downloadable"));
        Map<String, Object> link = json(admin.post(OPS + "/backups/20261204T023000Z/download-link", Map.of("reason", "denetim kopyası"))
                .andExpect(status().isCreated()));
        String url = (String) link.get("url");
        assertThat(url).matches("^/api/v1/ops-download/[A-Za-z0-9_-]{43}$");
        assertThat(Instant.parse((String) link.get("expiresAt"))).isBefore(Instant.now().plusSeconds(15 * 60 + 5));
        new TestClient(mvc).get(url).andExpect(status().isUnauthorized());
        byte[] got = admin.get(url).andExpect(status().isOk()).andReturn().getResponse().getContentAsByteArray();
        assertThat(got).isEqualTo(FakeAgent.TAR);
        admin.get(url).andExpect(status().isNotFound());
        assertThat(audits("ops.backup.download_link")).isGreaterThanOrEqualTo(1);
        assertThat(audits("ops.backup.download")).isGreaterThanOrEqualTo(1);
        admin.get("/api/v1/ops-download/not-a-token").andExpect(status().isNotFound());
    }

    @Test
    void restoreForgottenByTheRestoredDatabaseIsAdopted() throws Exception {
        TestClient admin = TestClient.admin(mvc);
        UUID lost = UUID.randomUUID();
        Map<String, Object> j = new ConcurrentHashMap<>();
        j.put("id", "j-20261204T150000Z-0000abcd");
        j.put("type", "backup.restore");
        j.put("state", "SUCCEEDED");
        j.put("params", Map.of("backup", "20261204T023000Z", "targetTime", "2026-12-04T13:00:00Z"));
        j.put("requestedBy", "user:" + UUID.randomUUID()); // a user the restored database does not know
        j.put("approvedBy", "user:" + UUID.randomUUID());
        j.put("approvalMode", "four-eyes");
        j.put("reason", "Yanlış toplu silme geri alınacak");
        j.put("idempotencyKey", lost.toString());
        j.put("createdAt", "2026-12-04T14:00:00Z");
        j.put("finishedAt", "2026-12-04T14:20:00Z");
        j.put("steps", List.of());
        j.put("result", Map.of("backup", "20261204T023000Z", "rolledBack", false));
        AGENT.jobs.put((String) j.get("id"), j);
        runScheduled("OpsMirror", "sync");
        admin.get(OPS + "/jobs/" + lost).andExpect(status().isOk()).andExpect(jsonPath("$.origin").value("adopted"))
                .andExpect(jsonPath("$.state").value("SUCCEEDED")).andExpect(jsonPath("$.type").value("backup.restore"))
                .andExpect(jsonPath("$.requestedBy").doesNotExist());
        assertThat(jdbc.queryForObject("select count(*) from audit_event where action = 'ops.backup.restore.adopted' and entity_id = ?",
                Integer.class, lost.toString())).isEqualTo(1);
        // idempotent
        runScheduled("OpsMirror", "sync");
        assertThat(jdbc.queryForObject("select count(*) from ops_job where id = ?", Integer.class, lost)).isEqualTo(1);
        assertThat(LocalDate.now(java.time.ZoneOffset.UTC)).isNotNull();
    }
}
