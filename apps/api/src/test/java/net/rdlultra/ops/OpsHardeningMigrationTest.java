package net.rdlultra.ops;

import net.rdlultra.Fixtures;
import net.rdlultra.IntegrationTest;
import net.rdlultra.TestClient;
import net.rdlultra.shared.json.Json;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;

import java.sql.Timestamp;
import java.time.Instant;
import java.time.LocalDate;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static net.rdlultra.TestClient.json;
import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * O7 API side against the fake agent: hardening audit (agent result + API checks, new-failure notification, KEK
 * off-server acknowledgement, on-demand run), break-glass notification of a host CLI action, migration package export
 * as a four-eyes operation with a sealed passphrase, the .ultra artifact download and adoption of migrated settings.
 */
@IntegrationTest
class OpsHardeningMigrationTest {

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
        r.add("app.ops.break-glass-interval", () -> "PT1S");
        r.add("app.ops.break-glass-initial-delay", () -> "PT1S");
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

    synchronized TestClient secondAdmin(TestClient admin) throws Exception {
        if (secondAdmin != null) {
            return secondAdmin;
        }
        String n = Fixtures.uniq();
        String unit = Fixtures.unit(admin, "core:faculty", Fixtures.rootUnit(admin), "Sertleştirme " + n);
        String person = (String) Fixtures.person(admin, "Taşıma", "Onaylayan" + n, unit, "core:professor", Map.of()).get("id");
        String email = "ops7." + n + "@example.edu";
        TestClient c = Fixtures.account(mvc, jdbc, admin, person, email);
        admin.post("/api/v1/admin/access/assignments", Map.of("userId", userId(email).toString(), "roleCode", "SISTEM_YONETICISI",
                "validFrom", LocalDate.now(java.time.ZoneOffset.UTC).toString(), "reason", "second operator")).andExpect(status().isCreated());
        String token = (String) json(admin.post("/api/v1/admin/users/" + userId(email) + "/mfa-enrolment-token", Map.of())
                .andExpect(status().isOk())).get("token");
        c.enableMfaWithToken(token);
        secondAdmin = c;
        return c;
    }

    static Map<String, Object> check(String id, String category, String status, Map<String, Object> facts) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("id", id);
        m.put("category", category);
        m.put("status", status);
        m.put("summary", id + " " + status);
        if (facts != null) {
            m.put("facts", facts);
        }
        if (!"pass".equals(status)) {
            m.put("remediation", "fix " + id);
        }
        return m;
    }

    static Map<String, Object> agentResult(String jobId, String kid, Map<String, Object>... checks) {
        Map<String, Object> r = new LinkedHashMap<>();
        r.put("schema", "rdlultra.hardening/v1");
        r.put("at", Instant.now().toString());
        r.put("jobId", jobId);
        r.put("version", "1.0.0");
        r.put("agentVersion", "1.0.0");
        List<Map<String, Object>> all = new java.util.ArrayList<>(List.of(checks));
        all.add(check("kek_history", "keys", "pass", Map.of("currentKid", kid, "historyKids", List.of(), "historySha256", "ab12")));
        r.put("checks", all);
        r.put("counts", Map.of());
        return Map.of("result", r, "leftovers", Map.of("keyCopies", List.of(), "secretSnapshots", List.of()));
    }

    @SuppressWarnings("unchecked")
    static Map<String, Object> byId(Map<String, Object> overview, String id) {
        List<Map<String, Object>> checks = (List<Map<String, Object>>) ((Map<String, Object>) overview.get("latest")).get("checks");
        return checks.stream().filter(c -> id.equals(c.get("id"))).findFirst().orElseThrow(() -> new AssertionError("no check " + id));
    }

    // ------------------------------------------------------------------ hardening

    @Test
    @SuppressWarnings("unchecked")
    void hardeningStoresRunsAddsApiChecksNotifiesNewFailuresAndTakesTheKekAcknowledgement() throws Exception {
        TestClient admin = TestClient.admin(mvc);
        UUID adminId = userId(TestClient.ADMIN_EMAIL);
        String kid = "k" + Fixtures.uniq().replaceAll("[^a-z0-9]", "");
        AGENT.hardening = agentResult("j-20261204T040000Z-0000aa01", kid,
                check("published_ports", "network", "fail", Map.of("bad", List.of("5432"))),
                check("tls", "tls", "pass", null));

        Map<String, Object> o = json(admin.get(OPS + "/hardening").andExpect(status().isOk()));
        Map<String, Object> latest = (Map<String, Object>) o.get("latest");
        assertThat(latest).containsEntry("origin", "cli").containsEntry("agentJobId", "j-20261204T040000Z-0000aa01");
        assertThat((List<String>) latest.get("newFailures")).contains("published_ports");
        assertThat(byId(o, "published_ports")).containsEntry("status", "fail").containsEntry("source", "agent");
        for (String api : List.of("admins_without_mfa", "mfa_policy", "setup_token", "four_eyes", "offsite_backup", "kek_offsite",
                "erasure_ledger", "ledger_copies")) {
            assertThat(byId(o, api)).containsEntry("source", "api");
        }
        assertThat(byId(o, "mfa_policy")).containsEntry("status", "pass");
        assertThat(byId(o, "setup_token")).containsEntry("status", "pass");
        assertThat(byId(o, "kek_offsite")).containsEntry("status", "warn");
        assertThat(((Map<String, Object>) latest.get("counts")).get("fail")).isNotNull();
        String runId = String.valueOf(latest.get("id"));
        Fixtures.await("hardening notification", () -> notifications(adminId, "OPS_HARDENING_FAILED", "ops-hardening:" + runId) == 1);

        // the same agent result is stored once
        json(admin.get(OPS + "/hardening").andExpect(status().isOk()));
        assertThat(jdbc.queryForObject("select count(*) from ops_hardening_run where agent_job_id = ?", Integer.class,
                "j-20261204T040000Z-0000aa01")).isEqualTo(1);

        // the KEK acknowledgement is pinned to the current kid
        admin.post(OPS + "/hardening/acknowledge", Map.of("check", "tls")).andExpect(status().isUnprocessableContent())
                .andExpect(jsonPath("$.code").value("not_acknowledgeable"));
        Map<String, Object> acked = json(admin.post(OPS + "/hardening/acknowledge",
                Map.of("check", "kek_offsite", "note", "Kasada, zarf 7")).andExpect(status().isOk()));
        assertThat(byId(acked, "kek_offsite")).containsEntry("status", "pass");
        assertThat(jdbc.queryForObject("select count(*) from audit_event where action = 'ops.hardening.acknowledged'", Integer.class))
                .isPositive();

        // a later run with the same failure is not a new failure; a rotated KEK asks again
        AGENT.hardening = agentResult("j-20261204T040000Z-0000aa02", kid + "x",
                check("published_ports", "network", "fail", Map.of("bad", List.of("5432"))));
        Map<String, Object> o2 = json(admin.get(OPS + "/hardening").andExpect(status().isOk()));
        assertThat((List<String>) ((Map<String, Object>) o2.get("latest")).get("newFailures")).doesNotContain("published_ports");
        assertThat(byId(o2, "kek_offsite")).containsEntry("status", "warn");
        assertThat((List<Map<String, Object>>) o2.get("history")).hasSizeGreaterThanOrEqualTo(2);

        // on demand: the agent job is submitted (non-destructive, reason optional)
        Map<String, Object> job = json(admin.post(OPS + "/hardening/run", Map.of()).andExpect(status().isAccepted()));
        assertThat(job).containsEntry("type", "hardening.audit");
        assertThat(Json.read(AGENT.calls("POST", "/v1/jobs").getLast().body(), Map.class)).containsEntry("type", "hardening.audit");
        // results never carry secret values: the stored checks are what the agent and the API reported
        assertThat(jdbc.queryForObject("select checks::text from ops_hardening_run where agent_job_id = ?", String.class,
                "j-20261204T040000Z-0000aa02")).doesNotContain("password");
    }

    // ------------------------------------------------------------------ break-glass

    @Test
    @SuppressWarnings("unchecked")
    void breakGlassActionOfTheHostCliIsNotifiedToTheOtherOperatorsOnce() throws Exception {
        TestClient admin = TestClient.admin(mvc);
        TestClient second = secondAdmin(admin);
        UUID adminId = userId(TestClient.ADMIN_EMAIL);
        UUID secondId = UUID.fromString((String) json(second.get("/api/v1/auth/me")).get("id"));
        UUID entry = UUID.randomUUID();
        // as the agent writes it (admin.reset_mfa, in the same transaction as the reset)
        jdbc.update("insert into ops_break_glass (id, occurred_at, kind, target_user_id, actor, job_id, reason) values (?, ?, 'MFA_RESET', ?, ?, ?, ?)",
                entry, Timestamp.from(Instant.now()), secondId, "cli:root", "j-20261204T050000Z-0000bb01", "telefon kayboldu");
        Fixtures.await("break-glass notification", () -> notifications(adminId, "OPS_BREAK_GLASS", "ops-break-glass:" + entry) == 1);
        assertThat(notifications(secondId, "OPS_BREAK_GLASS", "ops-break-glass:" + entry)).isZero(); // the target is not told here
        assertThat(jdbc.queryForObject("select notified_at is not null from ops_break_glass where id = ?", Boolean.class, entry)).isTrue();
        Map<String, Object> o = json(admin.get(OPS + "/hardening").andExpect(status().isOk()));
        assertThat((List<Map<String, Object>>) o.get("breakGlass")).anySatisfy(b -> assertThat(b)
                .containsEntry("kind", "MFA_RESET").containsEntry("jobId", "j-20261204T050000Z-0000bb01"));
    }

    // ------------------------------------------------------------------ migration package

    String migrationPhrase() {
        List<String> names = jdbc.queryForList("select short_name from institution_settings where short_name is not null", String.class);
        return names.isEmpty() || names.getFirst().isBlank() ? "TAŞIMA PAKETİ" : "TAŞIMA PAKETİ " + names.getFirst().strip();
    }

    @Test
    @SuppressWarnings("unchecked")
    void migrationExportIsFourEyesWithASealedPassphraseAndAnUltraDownload() throws Exception {
        TestClient admin = TestClient.admin(mvc);
        TestClient second = secondAdmin(admin);
        if (!Boolean.TRUE.equals(json(admin.get(OPS + "/policy")).get("fourEyes"))) {
            admin.put(OPS + "/policy", Map.of("fourEyes", true, "reason", "Dört göz yeniden açık")).andExpect(status().isOk());
        }
        String pass = "uzun-ve-gizli-parola-" + Fixtures.uniq();
        String phrase = migrationPhrase();

        admin.post(OPS + "/approvals", Map.of("type", "migration.export", "reason", "Yeni sunucuya taşınma",
                        "confirmation", phrase, "passphrase", "kisa"))
                .andExpect(status().isUnprocessableContent()).andExpect(jsonPath("$.code").value("passphrase_too_short"));
        admin.post(OPS + "/approvals", Map.of("type", "migration.export", "reason", "Yeni sunucuya taşınma",
                        "confirmation", "TASIMA yanlış", "passphrase", pass))
                .andExpect(status().isUnprocessableContent()).andExpect(jsonPath("$.code").value("confirmation_mismatch"));
        admin.post(OPS + "/approvals", Map.of("type", "migration.export", "reason", "Yeni sunucuya taşınma",
                        "confirmation", phrase, "passphrase", pass, "params", Map.of("x", 1)))
                .andExpect(status().isUnprocessableContent()).andExpect(jsonPath("$.code").value("invalid_params"));

        Map<String, Object> req = json(admin.post(OPS + "/approvals", Map.of("type", "migration.export",
                "reason", "Yeni sunucuya taşınma", "confirmation", phrase, "passphrase", pass)).andExpect(status().isCreated()));
        String id = (String) req.get("id");
        assertThat(req).containsEntry("state", "PENDING_APPROVAL").containsEntry("fourEyes", true);
        assertThat(jdbc.queryForObject("select secret_sealed is not null from ops_job where id = ?::uuid", Boolean.class, id)).isTrue();
        assertThat(new String(jdbc.queryForObject("select secret_sealed from ops_job where id = ?::uuid", byte[].class, id),
                java.nio.charset.StandardCharsets.ISO_8859_1)).doesNotContain(pass);
        admin.post(OPS + "/approvals", Map.of("type", "migration.export", "reason", "İkinci istek", "confirmation", phrase,
                "passphrase", pass)).andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("migration_export_open"));

        Map<String, Object> decided = json(second.post(OPS + "/approvals/" + id + "/decision", Map.of("decision", "APPROVE"))
                .andExpect(status().isOk()));
        String agentJobId = (String) decided.get("agentJobId");
        assertThat(decided).containsEntry("state", "RUNNING").containsEntry("approvalMode", "four-eyes");
        assertThat(AGENT.secrets.get(agentJobId)).isEqualTo(Map.of("passphrase", pass));
        Map<String, Object> sent = Json.read(AGENT.calls("POST", "/v1/jobs").getLast().body(), Map.class);
        assertThat(sent).containsEntry("type", "migration.export").containsEntry("params", Map.of());
        assertThat(jdbc.queryForObject("select secret_sealed is null from ops_job where id = ?::uuid", Boolean.class, id)).isTrue();
        // the passphrase is never audited, stored as a parameter or returned
        assertThat(jdbc.queryForObject("select count(*) from audit_event where changes::text like ? or reason like ?", Integer.class,
                "%" + pass + "%", "%" + pass + "%")).isZero();
        assertThat(jdbc.queryForObject("select params::text from ops_job where id = ?::uuid", String.class, id)).doesNotContain(pass);
        assertThat(admin.get(OPS + "/jobs/" + id).andReturn().getResponse().getContentAsString()).doesNotContain(pass);

        AGENT.finish(agentJobId, "SUCCEEDED", null);
        json(admin.get(OPS + "/jobs/" + id).andExpect(status().isOk()));
        MvcResult r = admin.get(OPS + "/jobs/" + id + "/artifact").andExpect(status().isOk()).andReturn();
        assertThat(r.getResponse().getContentType()).isEqualTo("application/octet-stream");
        assertThat(r.getResponse().getHeader("Content-Disposition")).contains("rdlultra-migration-0a1b2c3d-20261204T120000Z.ultra");

        Map<String, Object> mig = json(admin.get(OPS + "/migration").andExpect(status().isOk()));
        assertThat((List<Map<String, Object>>) mig.get("exports")).anySatisfy(e -> assertThat(e).containsEntry("id", id));
        assertThat((List<String>) mig.get("confirmation")).contains("TAŞIMA PAKETİ", "MIGRATION PACKAGE", "KÖÇÜRMƏ PAKETİ");

        // rejection erases the sealed passphrase too
        String r2 = (String) json(admin.post(OPS + "/approvals", Map.of("type", "migration.export", "reason", "Deneme taşıma paketi",
                "confirmation", phrase, "passphrase", pass)).andExpect(status().isCreated())).get("id");
        second.post(OPS + "/approvals/" + r2 + "/decision", Map.of("decision", "REJECT", "note", "Şimdi değil"))
                .andExpect(status().isOk());
        assertThat(jdbc.queryForObject("select secret_sealed is null from ops_job where id = ?::uuid", Boolean.class, r2)).isTrue();
    }

    @Test
    @SuppressWarnings("unchecked")
    void settingsOfAMigratedInstallationWithANewDomainAreAdopted() throws Exception {
        TestClient admin = TestClient.admin(mvc);
        json(admin.get(OPS + "/config").andExpect(status().isOk())); // seeds version 1 when the table is empty
        Integer active = jdbc.queryForObject("select max(version) from ops_setting where state in ('APPLIED', 'INSTALLED')", Integer.class);
        Map<String, Object> settings = new LinkedHashMap<>(AGENT.configSettings);
        Map<String, Object> site = new LinkedHashMap<>((Map<String, Object>) settings.get("site"));
        site.put("domain", "yeni.example.edu.tr");
        settings.put("site", site);
        AGENT.configSettings = settings;
        AGENT.configVersion = active + 1;
        AGENT.configSource = "migration";
        try {
            Map<String, Object> o = json(admin.get(OPS + "/config").andExpect(status().isOk()));
            assertThat(o).containsEntry("drift", false);
            assertThat(((Map<String, Object>) o.get("active")).get("version")).isEqualTo(active + 1);
            assertThat(jdbc.queryForObject("select source from ops_setting where version = ?", String.class, active + 1)).isEqualTo("import");
            assertThat(jdbc.queryForObject("select state from ops_setting where version = ?", String.class, active)).isEqualTo("SUPERSEDED");
        } finally {
            AGENT.configSource = "bootstrap";
        }
    }
}
