package net.rdlultra.ops;

import com.sun.net.httpserver.HttpServer;
import net.rdlultra.Fixtures;
import net.rdlultra.IntegrationTest;
import net.rdlultra.SmtpStub;
import net.rdlultra.TestClient;
import net.rdlultra.communication.Mailer;
import net.rdlultra.platform.AppSettings;
import net.rdlultra.shared.json.Json;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.MethodOrderer;
import org.junit.jupiter.api.Order;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestMethodOrder;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;

import java.io.IOException;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static net.rdlultra.TestClient.json;
import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * O3 Sistem → Yapılandırma against a signature-verifying fake agent: infrastructure versions (seed from config.current,
 * preview, apply, ROLLED_BACK keeps the active version, APPLIED supersedes, revert, one apply at a time), settings
 * package export/import, and application settings applied without a restart (SMTP transport rebuilt, MAW client,
 * session lifetime / MFA policy), secrets write-only and KEK-sealed.
 */
@IntegrationTest
@TestMethodOrder(MethodOrderer.OrderAnnotation.class)
class ConfigPanelTest {

    static final FakeAgent AGENT;
    static final SmtpStub SMTP;
    static final HttpServer MAW;
    static final String MAW_KEY = "maw-test-key-0123456789";

    static {
        try {
            AGENT = new FakeAgent();
            SMTP = new SmtpStub();
            MAW = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
            MAW.createContext("/v1/ext/health", ex -> {
                boolean ok = ("Bearer " + MAW_KEY).equals(ex.getRequestHeaders().getFirst("Authorization"));
                byte[] b = (ok ? "{\"schema_version\":\"1\",\"agents\":[]}" : "{\"error\":\"unauthorized\"}")
                        .getBytes(StandardCharsets.UTF_8);
                ex.getResponseHeaders().add("Content-Type", "application/json");
                ex.sendResponseHeaders(ok ? 200 : 401, b.length);
                try (OutputStream os = ex.getResponseBody()) {
                    os.write(b);
                }
            });
            MAW.start();
        } catch (IOException e) {
            throw new IllegalStateException(e);
        }
    }

    @DynamicPropertySource
    static void agent(DynamicPropertyRegistry r) {
        r.add("app.ops.agent.base-url", AGENT::baseUrl);
        r.add("app.ops.agent.hmac-key", () -> FakeAgent.KEY_B64);
        r.add("app.ops.actions-per-minute", () -> "1000");
        r.add("app.ops.mirror-interval", () -> "PT1H");
        r.add("test.context", () -> "config-panel");
    }

    @AfterAll
    static void stop() throws IOException {
        AGENT.server.stop(0);
        MAW.stop(0);
        SMTP.close();
    }

    @Autowired
    MockMvc mvc;
    @Autowired
    JdbcTemplate jdbc;
    @Autowired
    AppSettings appSettings;
    @Autowired
    Mailer mailer;

    static final String OPS = "/api/v1/admin/ops";

    int audits(String action) {
        Integer n = jdbc.queryForObject("select count(*) from audit_event where action = ?", Integer.class, action);
        return n == null ? 0 : n;
    }

    @SuppressWarnings("unchecked")
    Map<String, Object> settingsWith(Map<String, Object> base, String domain, String mode) {
        Map<String, Object> s = Json.read(Json.write(base), Map.class);
        ((Map<String, Object>) s.get("site")).put("domain", domain);
        ((Map<String, Object>) s.get("tls")).put("mode", mode);
        ((Map<String, Object>) s.get("tls")).put("acmeEmail", "acme".equals(mode) ? "bilgiislem@example.edu.tr" : "");
        return s;
    }

    @SuppressWarnings("unchecked")
    String agentJobOf(Map<String, Object> started) {
        Map<String, Object> job = (Map<String, Object>) started.get("job");
        return (String) job.get("agentJobId");
    }

    @Test
    @Order(1)
    @SuppressWarnings("unchecked")
    void versionsPreviewApplyRollbackAndRevert() throws Exception {
        TestClient admin = TestClient.admin(mvc);
        Map<String, Object> overview = json(admin.get(OPS + "/config").andExpect(status().isOk()));
        Map<String, Object> active = (Map<String, Object>) overview.get("active");
        assertThat(active).containsEntry("version", 1).containsEntry("state", "INSTALLED").containsEntry("source", "install");
        assertThat((Map<String, Object>) overview.get("host")).containsEntry("serverIp", "203.0.113.10");
        assertThat(overview.get("drift")).isEqualTo(false);
        assertThat((Map<String, Object>) overview.get("defaults")).containsKeys("site", "tls", "proxy", "backup", "resources");
        Map<String, Object> base = (Map<String, Object>) active.get("settings");

        // unknown top-level members never reach the agent
        Map<String, Object> bad = new LinkedHashMap<>(base);
        bad.put("files", Map.of("path", "/etc/passwd"));
        admin.post(OPS + "/config/preview", Map.of("settings", bad)).andExpect(status().isUnprocessableContent())
                .andExpect(jsonPath("$.code").value("invalid_settings"))
                .andExpect(jsonPath("$.errors[0].field").value("settings.files"));

        Map<String, Object> wrong = settingsWith(base, "yanlis.example.edu.tr", "acme");
        Map<String, Object> preview = json(admin.post(OPS + "/config/preview", Map.of("settings", wrong)).andExpect(status().isOk()));
        assertThat(preview).containsEntry("version", 2);
        Map<String, Object> render = (Map<String, Object>) preview.get("render");
        assertThat(render).containsEntry("valid", true).containsEntry("baseSha256", "a".repeat(64));

        admin.post(OPS + "/config/apply", Map.of("settings", wrong, "expectSha256", "a".repeat(64)))
                .andExpect(status().isUnprocessableContent()).andExpect(jsonPath("$.code").value("reason_required"));
        Map<String, Object> started = json(admin.post(OPS + "/config/apply", Map.of("settings", wrong,
                "expectSha256", "a".repeat(64), "reason", "alan adı geçişi")).andExpect(status().isAccepted()));
        assertThat(started).containsEntry("version", 2);
        Map<String, Object> sent = Json.read(AGENT.calls("POST", "/v1/jobs").getLast().body(), Map.class);
        assertThat(sent).containsEntry("type", "config.apply");
        assertThat((Map<String, Object>) sent.get("params")).containsEntry("settingsVersion", 2)
                .containsEntry("expectSha256", "a".repeat(64));
        // one version at a time
        admin.post(OPS + "/config/apply", Map.of("settings", wrong, "expectSha256", "a".repeat(64), "reason", "ikinci deneme"))
                .andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("config_apply_running"));
        assertThat(audits("ops.config.apply")).isEqualTo(1);

        // health gate failed on the host: the agent put the previous files back
        AGENT.finish(agentJobOf(started), "ROLLED_BACK", "rolled_back");
        admin.get(OPS + "/jobs/" + ((Map<String, Object>) started.get("job")).get("id")).andExpect(status().isOk());
        Map<String, Object> v2 = json(admin.get(OPS + "/config/history/2").andExpect(status().isOk()));
        assertThat(v2).containsEntry("state", "ROLLED_BACK").containsEntry("errorCode", "health_gate_failed");
        assertThat((Map<String, Object>) ((Map<String, Object>) json(admin.get(OPS + "/config")).get("active")))
                .containsEntry("version", 1);

        // a correct change: APPLIED, the installed version is superseded
        Map<String, Object> right = settingsWith(base, "arastirma.example.edu.tr", "acme");
        Map<String, Object> ok = json(admin.post(OPS + "/config/apply", Map.of("settings", right,
                "expectSha256", "a".repeat(64), "reason", "alan adı geçişi")).andExpect(status().isAccepted()));
        assertThat(ok).containsEntry("version", 3);
        AGENT.finish(agentJobOf(ok), "SUCCEEDED", null);
        admin.get(OPS + "/jobs/" + ((Map<String, Object>) ok.get("job")).get("id")).andExpect(status().isOk());
        Map<String, Object> after = json(admin.get(OPS + "/config"));
        assertThat((Map<String, Object>) after.get("active")).containsEntry("version", 3).containsEntry("state", "APPLIED");
        assertThat((Map<String, Object>) ((Map<String, Object>) after.get("active")).get("summary"))
                .containsEntry("domain", "arastirma.example.edu.tr").containsEntry("tlsMode", "acme");
        assertThat(after.get("drift")).isEqualTo(false);
        Map<String, Object> history = json(admin.get(OPS + "/config/history").andExpect(status().isOk()));
        assertThat((List<Map<String, Object>>) history.get("items")).extracting(m -> m.get("state"))
                .containsExactly("APPLIED", "ROLLED_BACK", "SUPERSEDED");
        assertThat(audits("ops.config.result")).isEqualTo(2);

        // revert to version 1 = a new version with revertOf, audited as a revert
        Map<String, Object> rv = json(admin.post(OPS + "/config/apply", Map.of("settings", base, "expectSha256", "0".repeat(64)
                .replace('0', 'f'), "reason", "önceki ayarlara dön", "revertOf", 1)).andExpect(status().isAccepted()));
        assertThat(rv).containsEntry("version", 4);
        assertThat((Map<String, Object>) json(admin.get(OPS + "/config/history/4"))).containsEntry("source", "revert")
                .containsEntry("revertOf", 1).containsEntry("state", "APPLYING");
        assertThat(audits("ops.config.revert")).isEqualTo(1);
        AGENT.finish(agentJobOf(rv), "FAILED", "config_conflict");
        admin.get(OPS + "/jobs/" + ((Map<String, Object>) rv.get("job")).get("id")).andExpect(status().isOk());
        assertThat((Map<String, Object>) json(admin.get(OPS + "/config/history/4"))).containsEntry("state", "FAILED")
                .containsEntry("errorCode", "config_conflict");

        // capabilities: config.* are implemented now
        String caps = admin.get(OPS + "/capabilities").andReturn().getResponse().getContentAsString();
        assertThat(caps).contains("config.apply");
    }

    @Test
    @Order(2)
    @SuppressWarnings("unchecked")
    void settingsPackageExportAndImportAnalysisWithoutSecrets() throws Exception {
        TestClient admin = TestClient.admin(mvc);
        admin.put(OPS + "/settings/app/mail", Map.of("host", "127.0.0.1", "port", SMTP.port(), "security", "none",
                "username", "rdl", "password", "Smtp-Gizli-Parola-1", "from", "RDL Ultra <no-reply@example.edu.tr>"))
                .andExpect(status().isOk());
        String body = admin.get(OPS + "/config/export").andExpect(status().isOk())
                .andExpect(header().string("Content-Disposition", org.hamcrest.Matchers.containsString(".rdlpack")))
                .andExpect(header().string("Content-Disposition", org.hamcrest.Matchers.matchesPattern(
                        ".*filename=\"rdlultra-settings-[a-z0-9]+(-[a-z0-9]+)*-\\d{4}-\\d{2}-\\d{2}\\.rdlpack\".*")))
                .andReturn().getResponse().getContentAsString();
        assertThat(body).doesNotContain("Smtp-Gizli-Parola-1").contains("\"secretsExcluded\"");
        Map<String, Object> pack = Json.read(body, Map.class);
        Map<String, Object> analysis = json(admin.post(OPS + "/config/import", pack).andExpect(status().isOk()));
        assertThat(analysis).containsEntry("checksumValid", true).containsEntry("formatSupported", true);
        assertThat((List<String>) analysis.get("warnings")).contains("secrets_not_included");
        assertThat((Map<String, Object>) ((Map<String, Object>) analysis.get("application")).get("mail"))
                .containsEntry("host", "127.0.0.1").doesNotContainKey("password");

        ((Map<String, Object>) pack.get("payload")).put("kind", "rdlultra.settings");
        ((Map<String, Object>) ((Map<String, Object>) pack.get("payload")).get("application")).put("maw", Map.of("baseUrl", "http://evil"));
        admin.post(OPS + "/config/import", pack).andExpect(status().isUnprocessableContent())
                .andExpect(jsonPath("$.code").value("pack_checksum_invalid"));
        admin.post(OPS + "/config/import", Map.of("payload", Map.of("kind", "rdlultra.forms"), "checksum", "x"))
                .andExpect(status().isUnprocessableContent()).andExpect(jsonPath("$.code").value("pack_kind_invalid"));
        assertThat(audits("ops.config.export")).isGreaterThanOrEqualTo(1);
    }

    @Test
    @Order(3)
    @SuppressWarnings("unchecked")
    void smtpSettingsApplyAtOnceAndSecretsStayWriteOnly() throws Exception {
        TestClient admin = TestClient.admin(mvc);
        Map<String, Object> app = json(admin.get(OPS + "/settings/app").andExpect(status().isOk()));
        Map<String, Object> mail = (Map<String, Object>) app.get("mail");
        assertThat(mail).containsEntry("passwordSet", true).containsEntry("host", "127.0.0.1").doesNotContainKey("password");
        assertThat(app.toString()).doesNotContain("Smtp-Gizli-Parola-1");
        // sealed in the database, never in history or audit
        byte[] secret = jdbc.queryForObject("select secret from app_setting where section = 'mail'", byte[].class);
        assertThat(new String(secret, StandardCharsets.ISO_8859_1)).doesNotContain("Smtp-Gizli-Parola-1");
        assertThat(jdbc.queryForObject("select count(*) from app_setting_history where value::text like '%Gizli%'", Integer.class))
                .isZero();
        assertThat(jdbc.queryForObject("select count(*) from audit_event where changes::text like '%Smtp-Gizli%'", Integer.class))
                .isZero();
        assertThat(audits("settings.mail.update")).isGreaterThanOrEqualTo(1);

        // invalid input → field errors
        admin.put(OPS + "/settings/app/mail", Map.of("host", "bad host!", "port", 70000, "security", "starttls", "from", "x"))
                .andExpect(status().isUnprocessableContent()).andExpect(jsonPath("$.code").value("invalid_settings"))
                .andExpect(jsonPath("$.errors").isArray());

        // test e-mail with the stored settings (password kept)
        int before = SMTP.messages.size();
        Map<String, Object> test = json(admin.post(OPS + "/settings/app/mail/test", Map.of("to", "deneme@example.edu.tr"))
                .andExpect(status().isOk()));
        assertThat(test).containsEntry("ok", true).containsEntry("code", "ok");
        assertThat(SMTP.messages.size()).isGreaterThan(before);
        // authentication failure is classified
        SMTP.rejectAuth(true);
        Map<String, Object> failed = json(admin.post(OPS + "/settings/app/mail/test", Map.of("to", "deneme@example.edu.tr"))
                .andExpect(status().isOk()));
        assertThat(failed).containsEntry("ok", false).containsEntry("code", "smtp_auth_failed");
        assertThat(String.valueOf(failed.get("detail"))).doesNotContain("Smtp-Gizli-Parola-1");
        SMTP.rejectAuth(false);
        Map<String, Object> unreachable = json(admin.post(OPS + "/settings/app/mail/test", Map.of("to", "deneme@example.edu.tr",
                "mail", Map.of("host", "127.0.0.1", "port", 1, "security", "none", "from", "a@example.edu.tr"))));
        assertThat(unreachable).containsEntry("ok", false).containsEntry("code", "smtp_connect_failed");

        // the outbox is delivered through the database settings, without a restart
        mailer.send("identity.password_reset", "tr", "alici-" + Fixtures.uniq() + "@example.edu.tr", Map.of("link", "https://x"));
        int count = SMTP.messages.size();
        Fixtures.await("outbox delivered to the configured SMTP server", () -> SMTP.messages.size() > count);
        assertThat(appSettings.mail().from()).isEqualTo("RDL Ultra <no-reply@example.edu.tr>");

        // remove the password ("" = remove)
        Map<String, Object> saved = json(admin.put(OPS + "/settings/app/mail", Map.of("host", "127.0.0.1", "port", SMTP.port(),
                "security", "none", "password", "", "from", "RDL Ultra <no-reply@example.edu.tr>")).andExpect(status().isOk()));
        assertThat(saved).containsEntry("passwordSet", false);
        Map<String, Object> history = json(admin.get(OPS + "/settings/app/history?section=mail").andExpect(status().isOk()));
        assertThat((List<Map<String, Object>>) history.get("items")).isNotEmpty()
                .allSatisfy(h -> assertThat(h.toString()).doesNotContain("Gizli"));
    }

    @Test
    @Order(4)
    @SuppressWarnings("unchecked")
    void mawConnectionTestAndChangeWithoutRestart() throws Exception {
        TestClient admin = TestClient.admin(mvc);
        String url = "http://127.0.0.1:" + MAW.getAddress().getPort();
        Map<String, Object> bad = json(admin.post(OPS + "/settings/app/maw/test",
                Map.of("maw", Map.of("baseUrl", url, "apiKey", "yanlis-anahtar"))).andExpect(status().isOk()));
        assertThat(bad).containsEntry("ok", false).containsEntry("code", "maw_unauthorized").containsEntry("status", 401);
        Map<String, Object> good = json(admin.post(OPS + "/settings/app/maw/test",
                Map.of("maw", Map.of("baseUrl", url, "apiKey", MAW_KEY))).andExpect(status().isOk()));
        assertThat(good).containsEntry("ok", true).containsEntry("schemaVersion", "1");
        assertThat(appSettings.maw().configured()).isFalse();
        Map<String, Object> saved = json(admin.put(OPS + "/settings/app/maw", Map.of("baseUrl", url, "apiKey", MAW_KEY))
                .andExpect(status().isOk()));
        assertThat(saved).containsEntry("apiKeySet", true).doesNotContainKey("apiKey");
        assertThat(appSettings.maw().configured()).isTrue();
        assertThat(appSettings.maw().baseUrl()).isEqualTo(url);
        // stored key used when the test carries none
        assertThat(json(admin.post(OPS + "/settings/app/maw/test", Map.of()))).containsEntry("ok", true);
    }

    @Test
    @Order(5)
    @SuppressWarnings("unchecked")
    void generalSettingsSessionLifetimeAndMfaPolicy() throws Exception {
        TestClient admin = TestClient.admin(mvc);
        String root = Fixtures.rootUnit(admin);
        String n = Fixtures.uniq();
        Map<String, Object> p = Fixtures.person(admin, "Ayşe", "Kaya" + n, root, "core:professor", Map.of());
        String email = "ayse" + n + "@example.edu";
        TestClient user = Fixtures.account(mvc, jdbc, admin, (String) p.get("id"), email);
        assertThat(json(user.get("/api/v1/auth/me"))).containsEntry("mfaSetupRequired", false)
                .containsEntry("mfaTokenRequired", false);

        admin.put(OPS + "/settings/app/general", Map.of("publicBaseUrl", "https://arastirma.example.edu.tr",
                "sessionIdleMinutes", 5, "mfaPolicy", "all")).andExpect(status().isUnprocessableContent());
        Map<String, Object> g = json(admin.put(OPS + "/settings/app/general", Map.of("publicBaseUrl",
                "https://arastirma.example.edu.tr", "sessionIdleMinutes", 60, "mfaPolicy", "all")).andExpect(status().isOk()));
        assertThat(g).containsEntry("mfaPolicy", "all").containsEntry("sessionIdleMinutes", 60);
        // applied at once: every account without MFA is asked to set it up; no enrolment token for non-privileged
        assertThat(json(user.get("/api/v1/auth/me"))).containsEntry("mfaSetupRequired", true)
                .containsEntry("mfaTokenRequired", false);
        assertThat(appSettings.publicBaseUrl()).isEqualTo("https://arastirma.example.edu.tr");
        assertThat(appSettings.general().sessionIdleMinutes()).isEqualTo(60);
        admin.put(OPS + "/settings/app/general", Map.of("publicBaseUrl", "https://arastirma.example.edu.tr",
                "sessionIdleMinutes", 480, "mfaPolicy", "privileged")).andExpect(status().isOk());
        assertThat(json(user.get("/api/v1/auth/me"))).containsEntry("mfaSetupRequired", false);
    }
}
