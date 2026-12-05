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

import javax.crypto.Cipher;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.SecretKeySpec;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.time.Instant;
import java.time.LocalDate;
import java.util.Base64;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.Predicate;

import static net.rdlultra.TestClient.json;
import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * O9 rdl-sis import wizard against the fake agent: session with sealed source credentials, source check, snapshot,
 * password wipe, SMTP adoption, plan with code gaps, code-mapping decisions, four-eyes migration with the session's
 * frozen parameters, automatic continuation after an agent restart, report, dump upload streaming and close
 * (crypto-shredding + cleanup job). The rdl-sis password never reaches ops_job, the audit log or a response.
 */
@IntegrationTest
class OpsImportTest {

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
        r.add("app.ops.import-interval", () -> "PT1S");
        r.add("app.ops.import-initial-delay", () -> "PT1S");
        r.add("app.ops.hardening-poll-initial-delay", () -> "PT1H");
    }

    @AfterAll
    static void stop() {
        AGENT.server.stop(0);
    }

    @Autowired
    MockMvc mvc;
    @Autowired
    JdbcTemplate jdbc;

    static final String OPS = "/api/v1/admin/ops";
    static final String IMPORT = OPS + "/import";
    static final String PASSWORD = "rdl-ro-Gizli-" + UUID.randomUUID();
    static final String SMTP_PASSWORD = "smtp-Gizli-" + UUID.randomUUID();

    UUID userId(String email) {
        return jdbc.queryForObject("select id from user_account where lower(email) = lower(?) and deleted_at is null",
                UUID.class, email);
    }

    TestClient secondAdmin(TestClient admin) throws Exception {
        String n = Fixtures.uniq();
        String unit = Fixtures.unit(admin, "core:faculty", Fixtures.rootUnit(admin), "İçe aktarma " + n);
        String person = (String) Fixtures.person(admin, "Aktarım", "Onaylayan" + n, unit, "core:professor", Map.of()).get("id");
        String email = "ops9." + n + "@example.edu";
        TestClient c = Fixtures.account(mvc, jdbc, admin, person, email);
        admin.post("/api/v1/admin/access/assignments", Map.of("userId", userId(email).toString(), "roleCode", "SISTEM_YONETICISI",
                "validFrom", LocalDate.now(java.time.ZoneOffset.UTC).toString(), "reason", "second operator")).andExpect(status().isCreated());
        String token = (String) json(admin.post("/api/v1/admin/users/" + userId(email) + "/mfa-enrolment-token", Map.of())
                .andExpect(status().isOk())).get("token");
        c.enableMfaWithToken(token);
        return c;
    }

    String phrase() {
        List<String> names = jdbc.queryForList("select short_name from institution_settings where short_name is not null", String.class);
        return names.isEmpty() || names.getFirst().isBlank() ? "İÇE AKTAR" : "İÇE AKTAR " + names.getFirst().strip();
    }

    @SuppressWarnings("unchecked")
    Map<String, Object> lastJob(String type) {
        for (int i = AGENT.calls("POST", "/v1/jobs").size() - 1; i >= 0; i--) {
            Map<String, Object> b = Json.read(AGENT.calls("POST", "/v1/jobs").get(i).body(), Map.class);
            if (type.equals(b.get("type"))) {
                return b;
            }
        }
        return null;
    }

    String agentJob(Map<String, Object> job) {
        return (String) ((Map<?, ?>) job).get("agentJobId");
    }

    Map<String, Object> session(TestClient admin, String id) throws Exception {
        return json(admin.get(IMPORT + "/sessions/" + id).andExpect(status().isOk()));
    }

    Map<String, Object> await(TestClient admin, String id, Predicate<Map<String, Object>> until) throws Exception {
        Map<String, Object> s = session(admin, id);
        for (int i = 0; i < 100 && !until.test(s); i++) {
            Thread.sleep(200);
            s = session(admin, id);
        }
        assertThat(until.test(s)).as("session reached the expected state: " + s.get("state")).isTrue();
        return s;
    }

    static String sealSmtp(String sessionKey, String plain) throws Exception {
        byte[] nonce = new byte[12];
        new SecureRandom().nextBytes(nonce);
        Cipher c = Cipher.getInstance("AES/GCM/NoPadding");
        c.init(Cipher.ENCRYPT_MODE, new SecretKeySpec(Base64.getDecoder().decode(sessionKey), "AES"), new GCMParameterSpec(128, nonce));
        c.updateAAD("rdlultra-import-smtp".getBytes(StandardCharsets.US_ASCII));
        byte[] ct = c.doFinal(plain.getBytes(StandardCharsets.UTF_8));
        byte[] out = new byte[12 + ct.length];
        System.arraycopy(nonce, 0, out, 0, 12);
        System.arraycopy(ct, 0, out, 12, ct.length);
        return Base64.getEncoder().encodeToString(out);
    }

    static Map<String, Object> planResult(boolean decided) {
        Map<String, Object> r = new LinkedHashMap<>();
        r.put("ok", true);
        r.put("command", "plan");
        r.put("blocking", List.of());
        r.put("counts", Map.of("people", Map.of("person.created", 7)));
        r.put("issues", Map.of("bySeverity", Map.of("UNMAPPABLE", 3), "byCode", List.of()));
        r.put("codeGaps", List.of(Map.of("domain", "staff_position", "value", "Uzman", "occurrences", 1,
                "issueCode", "STAFF_POSITION_NO_ULTRA_CODE", "decided", decided)));
        r.put("codeMapApplied", decided ? 1 : 0);
        r.put("diff", Map.of("rows", List.of(), "total", 42, "unexplained", 0));
        r.put("error", null);
        return r;
    }

    @Test
    @SuppressWarnings("unchecked")
    void wizardRunsEndToEndWithSealedCredentialsAndFourEyes() throws Exception {
        TestClient admin = TestClient.admin(mvc);
        TestClient second = secondAdmin(admin);
        if (!Boolean.TRUE.equals(json(admin.get(OPS + "/policy")).get("fourEyes"))) {
            admin.put(OPS + "/policy", Map.of("fourEyes", true, "reason", "Dört göz yeniden açık")).andExpect(status().isOk());
        }
        Map<String, Object> overview = json(admin.get(IMPORT).andExpect(status().isOk()));
        assertThat(overview).containsEntry("agentConfigured", true).containsKey("preflight").containsKey("maxUploadBytes");
        assertThat((List<String>) overview.get("confirmation")).containsExactly("İÇE AKTAR", "IMPORT", "İDXAL ET");
        assertThat((Map<String, Object>) overview.get("preflight")).containsKeys("catalogueInstalled", "targetEmpty", "flywayVersion");

        Map<String, Object> source = new LinkedHashMap<>(Map.of("kind", "connection", "host", "rdlsis-db.example.edu",
                "port", 5432, "database", "rdlsis", "username", "rdl_ro", "password", PASSWORD, "tls", "require"));
        Map<String, Object> options = Map.of("locale", "tr", "passwords", "keep", "maintenance", true, "importSmtp", true);
        admin.post(IMPORT + "/sessions", Map.of("source", Map.of("kind", "connection", "host", "bad host;", "database", "x",
                "username", "y"), "options", options)).andExpect(status().isUnprocessableContent())
                .andExpect(jsonPath("$.code").value("invalid_source"));
        Map<String, Object> s = json(admin.post(IMPORT + "/sessions", Map.of("source", source, "options", options,
                "reason", "rdl-sis verilerinin aktarımı")).andExpect(status().isCreated()));
        String id = (String) s.get("id");
        assertThat(s).containsEntry("state", "DRAFT").containsEntry("passwordStored", true);
        admin.post(IMPORT + "/sessions", Map.of("source", source, "options", options)).andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("import_session_open"));

        // source check: parameters from the session, password and session key only as signed-submission secrets
        s = json(admin.post(IMPORT + "/sessions/" + id + "/test", Map.of()).andExpect(status().isAccepted()));
        Map<String, Object> test = (Map<String, Object>) s.get("test");
        Map<String, Object> sent = lastJob("import.source");
        assertThat(sent.get("params")).isEqualTo(Map.of("session", id, "mode", "test", "smtp", true, "source",
                Map.of("kind", "connection", "host", "rdlsis-db.example.edu", "port", 5432, "database", "rdlsis",
                        "username", "rdl_ro", "tls", "require")));
        Map<String, Object> secrets = (Map<String, Object>) AGENT.secrets.get(agentJob(test));
        assertThat(secrets).containsEntry("password", PASSWORD);
        String sessionKey = (String) secrets.get("sessionKey");
        assertThat(Base64.getDecoder().decode(sessionKey)).hasSize(32);
        assertThat(jdbc.queryForObject("select params::text from ops_job where id = ?::uuid", String.class, test.get("id")))
                .doesNotContain(PASSWORD).doesNotContain(sessionKey);
        Map<String, Object> checkResult = new LinkedHashMap<>(Map.of("ok", true, "command", "check-source", "readOnly", true,
                "writeRejected", true, "schema", Map.of("status", "supported", "max", "20")));
        checkResult.put("smtp", Map.of("present", true, "host", "smtp.example.edu", "port", 587, "username", "rdl@example.edu",
                "auth", true, "startTls", true, "passwordSealed", sealSmtp(sessionKey, SMTP_PASSWORD)));
        AGENT.result(agentJob(test), checkResult);
        AGENT.finish(agentJob(test), "SUCCEEDED", null);
        s = session(admin, id);
        assertThat(((Map<String, Object>) ((Map<String, Object>) ((Map<String, Object>) s.get("test")).get("result")).get("smtp")))
                .containsEntry("host", "smtp.example.edu").doesNotContainKey("passwordSealed");

        // snapshot → the password is wiped by the scheduler; SMTP adopted with the unsealed password
        s = json(admin.post(IMPORT + "/sessions/" + id + "/snapshot", Map.of()).andExpect(status().isAccepted()));
        String snapJob = agentJob((Map<String, Object>) s.get("snapshot"));
        AGENT.result(snapJob, Map.of("ok", true, "command", "snapshot", "snapshot", Map.of("bytes", 6258, "sha256", "a".repeat(64))));
        AGENT.finish(snapJob, "SUCCEEDED", null);
        s = await(admin, id, x -> "SNAPSHOT_READY".equals(x.get("state")) && Boolean.FALSE.equals(x.get("passwordStored")));
        s = json(admin.post(IMPORT + "/sessions/" + id + "/settings", Map.of("smtp", true, "reason", "rdl-sis e-posta ayarları"))
                .andExpect(status().isOk()));
        assertThat((Map<String, Object>) s.get("settingsApplied")).extractingByKey("smtpAt").isNotNull();
        Map<String, Object> app = json(admin.get(OPS + "/settings/app").andExpect(status().isOk()));
        assertThat(app.toString()).contains("smtp.example.edu").doesNotContain(SMTP_PASSWORD);

        // plan with a code gap → blocked until decided and re-planned
        s = json(admin.post(IMPORT + "/sessions/" + id + "/plan", Map.of()).andExpect(status().isAccepted()));
        String planJob = agentJob((Map<String, Object>) s.get("plan"));
        sent = lastJob("import.plan");
        assertThat((Map<String, Object>) sent.get("params")).containsEntry("session", id).containsEntry("codeMap", List.of())
                .containsEntry("options", Map.of("locale", "tr", "passwords", "keep"));
        assertThat((Map<String, Object>) AGENT.secrets.get(planJob)).isEqualTo(Map.of("sessionKey", sessionKey));
        AGENT.result(planJob, planResult(false));
        AGENT.finish(planJob, "SUCCEEDED", null);
        s = session(admin, id);
        assertThat(s).containsEntry("state", "PLANNED").containsEntry("canApprove", false).containsEntry("unresolvedGaps", 1);
        assertThat((List<String>) s.get("blockers")).containsExactly("unresolved_code_gaps");
        Map<String, Object> ref = json(admin.get(IMPORT + "/ref-options?list=staff_position").andExpect(status().isOk()));
        assertThat((List<Map<String, Object>>) ref.get("items")).anySatisfy(i -> assertThat(i).containsEntry("code", "tr:specialist"));
        admin.put(IMPORT + "/sessions/" + id + "/code-map", Map.of("decisions", List.of(Map.of("domain", "staff_position",
                "value", "Uzman", "code", "tr:nonexistent")))).andExpect(status().isUnprocessableContent())
                .andExpect(jsonPath("$.code").value("unknown_ref_code"));
        s = json(admin.put(IMPORT + "/sessions/" + id + "/code-map", Map.of("decisions", List.of(Map.of("domain", "staff_position",
                "value", "Uzman", "code", "tr:specialist")), "reason", "Uzman kadrosu")).andExpect(status().isOk()));
        assertThat(s).containsEntry("planStale", true).containsEntry("unresolvedGaps", 0);
        assertThat((List<String>) s.get("blockers")).contains("plan_stale");
        s = json(admin.post(IMPORT + "/sessions/" + id + "/plan", Map.of()).andExpect(status().isAccepted()));
        planJob = agentJob((Map<String, Object>) s.get("plan"));
        assertThat(((Map<String, Object>) lastJob("import.plan").get("params")).get("codeMap"))
                .isEqualTo(List.of(Map.of("domain", "staff_position", "value", "Uzman", "code", "tr:specialist", "skip", false)));
        AGENT.result(planJob, planResult(true));
        AGENT.finish(planJob, "SUCCEEDED", null);
        s = session(admin, id);
        assertThat(s).containsEntry("canApprove", true);

        // four-eyes migration: typed confirmation, frozen code map, approval by a second administrator
        admin.post(OPS + "/approvals", Map.of("type", "import.migrate", "params", Map.of("session", id), "reason", "rdl-sis aktarımı",
                "confirmation", "İÇE AKTAR yanlış")).andExpect(status().isUnprocessableContent())
                .andExpect(jsonPath("$.code").value("confirmation_mismatch"));
        Map<String, Object> req = json(admin.post(OPS + "/approvals", Map.of("type", "import.migrate", "params", Map.of("session", id),
                "reason", "rdl-sis aktarımı", "confirmation", phrase())).andExpect(status().isCreated()));
        assertThat(req).containsEntry("state", "PENDING_APPROVAL").containsEntry("params", Map.of("session", id));
        assertThat(session(admin, id)).containsEntry("state", "APPROVAL_PENDING");
        admin.put(IMPORT + "/sessions/" + id + "/code-map", Map.of("decisions", List.of(Map.of("domain", "staff_position",
                "value", "Uzman", "skip", true)))).andExpect(status().isConflict());
        Map<String, Object> decided = json(second.post(OPS + "/approvals/" + req.get("id") + "/decision", Map.of("decision", "APPROVE"))
                .andExpect(status().isOk()));
        String migJob = (String) decided.get("agentJobId");
        sent = lastJob("import.migrate");
        assertThat(sent).containsEntry("approvalMode", "four-eyes").containsKey("approvedBy");
        assertThat((Map<String, Object>) sent.get("params")).containsEntry("maintenance", true).containsEntry("session", id)
                .doesNotContainKey("resumeOf");
        assertThat((Map<String, Object>) AGENT.secrets.get(migJob)).isEqualTo(Map.of("sessionKey", sessionKey));
        assertThat(session(admin, id)).containsEntry("state", "MIGRATING");

        // a restore submitted after the run started (the rollback): the restored rows show the run as interrupted, but
        // it must not be continued, neither automatically nor by hand (that would re-apply the import)
        AGENT.jobs.put("j-restore-after", new LinkedHashMap<>(Map.of("id", "j-restore-after", "type", "backup.restore",
                "state", "SUCCEEDED", "createdAt", Instant.now().toString())));
        AGENT.finish(migJob, "FAILED", "interrupted");
        Thread.sleep(3_000);
        assertThat(session(admin, id)).containsEntry("state", "MIGRATE_FAILED").containsEntry("migrateAttempts", 1);
        admin.post(IMPORT + "/sessions/" + id + "/resume", Map.of("reason", "elle devam")).andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("import_restored_since"));
        // once the restore is adopted the session is ROLLED_BACK, although the interrupted run has no backup id
        UUID restore = UUID.randomUUID();
        jdbc.update("""
                insert into ops_job (id, op_type, params, reason, requested_at, state, four_eyes, agent_job_id, submitted_at,
                                     updated_at, origin)
                values (?, 'backup.restore', '{"backup": "20261204T023000Z"}'::jsonb, 'geri al', now(), 'SUCCEEDED', true,
                        'j-restore-after', now(), now(), 'adopted')""", restore);
        assertThat(session(admin, id)).containsEntry("state", "ROLLED_BACK");
        jdbc.update("delete from ops_job where id = ?", restore);
        AGENT.jobs.remove("j-restore-after");

        // agent restart mid-run → FAILED interrupted → continued automatically with the same approval
        s = await(admin, id, x -> x.get("migrate") instanceof Map<?, ?> m && !migJob.equals(m.get("agentJobId")));
        Map<String, Object> cont = lastJob("import.migrate");
        assertThat((Map<String, Object>) cont.get("params")).containsEntry("resumeOf", migJob);
        assertThat(cont).containsEntry("approvalMode", "four-eyes").containsEntry("approvedBy", sent.get("approvedBy"));
        assertThat(s).containsEntry("state", "MIGRATING").containsEntry("migrateAttempts", 2);
        String contJob = agentJob((Map<String, Object>) s.get("migrate"));
        Map<String, Object> migResult = new LinkedHashMap<>(planResult(true));
        migResult.put("command", "migrate");
        migResult.put("backupId", "20261204T023000Z");
        AGENT.result(contJob, migResult);
        AGENT.finish(contJob, "SUCCEEDED", null);
        s = session(admin, id);
        assertThat(s).containsEntry("state", "MIGRATED").containsEntry("backupId", "20261204T023000Z");
        Map<String, Object> report = json(admin.get(IMPORT + "/sessions/" + id + "/report").andExpect(status().isOk()));
        assertThat(report).containsEntry("migrated", true).containsEntry("backupId", "20261204T023000Z");
        // rollback = restore to the end of the pre-migration backup, not to the newest WAL (that re-applies the import)
        assertThat((Map<String, Object>) report.get("rollback")).containsEntry("available", true)
                .containsEntry("backup", "20261204T023000Z").containsEntry("targetTime", "2026-12-04T02:40:00Z");
        json(admin.get(IMPORT + "/sessions/" + id + "/issues?severity=UNMAPPABLE").andExpect(status().isOk()));

        // dump upload: streamed in chunks, checksum at completion
        byte[] dump = new byte[1_700_000];
        new SecureRandom().nextBytes(dump);
        System.arraycopy("PGDMP".getBytes(StandardCharsets.US_ASCII), 0, dump, 0, 5);
        s = json(mvc.perform(post(IMPORT + "/sessions/" + id + "/upload").with(csrf()).cookie(admin.session())
                .contentType(MediaType.APPLICATION_OCTET_STREAM).header("X-File-Name", "rdlsis%20yedek.dump").content(dump))
                .andExpect(status().isOk()));
        assertThat((Map<String, Object>) ((Map<String, Object>) s.get("source")).get("upload")).containsEntry("format", "custom")
                .containsEntry("name", "rdlsis yedek.dump");
        assertThat(AGENT.uploaded.get(id)).isEqualTo(HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(dump)));
        assertThat(AGENT.calls("PUT", "/v1/import/uploads/" + id)).hasSize(3);

        // close: secrets wiped (snapshot crypto-shredded), cleanup job, session in the history
        s = json(admin.post(IMPORT + "/sessions/" + id + "/close", Map.of("reason", "Aktarım tamamlandı")).andExpect(status().isOk()));
        assertThat(s).containsEntry("state", "CLOSED");
        assertThat(jdbc.queryForObject("select secret_sealed is null from ops_import_session where id = ?::uuid", Boolean.class, id)).isTrue();
        assertThat((Map<String, Object>) lastJob("import.cleanup").get("params")).isEqualTo(Map.of("session", id));
        overview = json(admin.get(IMPORT).andExpect(status().isOk()));
        assertThat(overview.get("session")).isNull();
        assertThat((List<Map<String, Object>>) overview.get("history")).anySatisfy(h -> assertThat(h).containsEntry("id", id));

        // the rdl-sis and SMTP passwords and the session key never reached the audit log, ops_job or a response
        for (String secret : List.of(PASSWORD, SMTP_PASSWORD, sessionKey)) {
            assertThat(jdbc.queryForObject("select count(*) from audit_event where changes::text like ? or reason like ?", Integer.class,
                    "%" + secret + "%", "%" + secret + "%")).isZero();
            assertThat(jdbc.queryForObject("select count(*) from ops_job where params::text like ? or coalesce(result::text, '') like ?",
                    Integer.class, "%" + secret + "%", "%" + secret + "%")).isZero();
        }
        assertThat(admin.get(IMPORT).andReturn().getResponse().getContentAsString()).doesNotContain(PASSWORD).doesNotContain(sessionKey);
    }
}
