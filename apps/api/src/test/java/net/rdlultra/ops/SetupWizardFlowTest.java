package net.rdlultra.ops;

import net.rdlultra.IntegrationTest;
import net.rdlultra.SmtpStub;
import net.rdlultra.TestClient;
import net.rdlultra.platform.AppSettings;
import net.rdlultra.shared.json.Json;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;

import java.io.IOException;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static net.rdlultra.TestClient.json;
import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * O2/O3 setup wizard (agent-protocol §9.8) on a fresh installation with a fake agent: drafts with write-only secrets,
 * domain/TLS apply as a setup job, SMTP test, skipped MAW, offsite target + write-read test, completion moving the
 * drafts into the settings (backup policy → config.apply), finish ticket for the summary and one first backup.
 */
@IntegrationTest
class SetupWizardFlowTest {

    static final FakeAgent AGENT;
    static final SmtpStub SMTP;

    static {
        try {
            AGENT = new FakeAgent();
            SMTP = new SmtpStub();
        } catch (IOException e) {
            throw new IllegalStateException(e);
        }
    }

    @DynamicPropertySource
    static void agent(DynamicPropertyRegistry r) {
        r.add("app.ops.agent.base-url", AGENT::baseUrl);
        r.add("app.ops.agent.hmac-key", () -> FakeAgent.KEY_B64);
        r.add("app.ops.mirror-interval", () -> "PT1H");
        r.add("app.ops.offsite-allow-http", () -> "false");
        r.add("test.context", () -> "setup-wizard");
    }

    @AfterAll
    static void stop() throws IOException {
        AGENT.server.stop(0);
        SMTP.close();
    }

    @Autowired
    MockMvc mvc;
    @Autowired
    JdbcTemplate jdbc;
    @Autowired
    AppSettings appSettings;

    static final String SETUP = "/api/v1/setup";
    static final String TOKEN = TestClient.SETUP_TOKEN;

    Map<String, Object> body(Object... kv) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("token", TOKEN);
        for (int i = 0; i < kv.length; i += 2) {
            m.put((String) kv[i], kv[i + 1]);
        }
        return m;
    }

    @Test
    @SuppressWarnings("unchecked")
    void fullWizard() throws Exception {
        TestClient anon = new TestClient(mvc);
        anon.post(SETUP + "/draft", Map.of("token", "yanlis")).andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("setup_token_invalid"));
        Map<String, Object> draft = json(anon.post(SETUP + "/draft", body()).andExpect(status().isOk()));
        assertThat(draft).containsEntry("step", 0);
        assertThat((Map<String, Object>) draft.get("host")).containsEntry("serverIp", "203.0.113.10")
                .containsEntry("agentConfigured", true).containsEntry("siteUrl", "https://203.0.113.10");
        assertThat((Map<String, Object>) draft.get("infra")).containsEntry("version", 1);

        // institution draft
        Map<String, Object> institution = Map.of("name", Map.of("tr", "Örnek Üniversitesi", "en", "Example University",
                        "az", "Nümunə Universiteti"), "countryCode", "TR", "regionProfile", "TR", "defaultLocale", "tr",
                "requiredLocales", List.of("tr", "en"), "fallbackChain", List.of("tr", "en", "az"),
                "publicBaseUrl", "https://203.0.113.10"); // the address the browser used during the installation
        draft = json(anon.put(SETUP + "/draft", body("step", 2, "section", "institution", "data",
                Map.of("institution", institution))).andExpect(status().isOk()));
        assertThat(draft).containsEntry("step", 2);
        assertThat(((Map<String, Object>) draft.get("data")).get("institution")).isNotNull();

        // domain & TLS: preview, apply as a setup job, the check settles when the job ends
        anon.post(SETUP + "/dns", body("domain", "not a domain")).andExpect(status().isUnprocessableContent());
        Map<String, Object> site = Map.of("domain", "arastirma.example.edu.tr", "additionalDomains", List.of(), "ipAccess", true);
        Map<String, Object> tls = Map.of("mode", "acme", "acmeEmail", "bilgiislem@example.edu.tr", "acmeCa", "letsencrypt",
                "acmeDirectory", "", "acmeCaRoot", "", "trustedProxies", List.of());
        Map<String, Object> preview = json(anon.post(SETUP + "/site/preview", body("site", site, "tls", tls))
                .andExpect(status().isOk()));
        assertThat(preview).containsEntry("version", 2);
        Map<String, Object> applied = json(anon.post(SETUP + "/site/apply", body("site", site, "tls", tls,
                "expectSha256", "a".repeat(64))).andExpect(status().isAccepted()));
        assertThat(applied).containsEntry("version", 2).containsKey("jobId");
        Map<String, Object> sent = Json.read(AGENT.calls("POST", "/v1/jobs").getLast().body(), Map.class);
        assertThat(sent).containsEntry("type", "config.apply").containsEntry("requestedBy", "system:setup");
        String applyAgentJob = (String) AGENT.jobs.keySet().stream().filter(k -> "config.apply".equals(AGENT.jobs.get(k).get("type")))
                .findFirst().orElseThrow();
        AGENT.finish(applyAgentJob, "SUCCEEDED", null);
        Map<String, Object> job = json(anon.post(SETUP + "/job", body("jobId", applied.get("jobId"))).andExpect(status().isOk()));
        assertThat(job).containsEntry("type", "config.apply").containsEntry("state", "SUCCEEDED");
        draft = json(anon.post(SETUP + "/draft", body()));
        assertThat((Map<String, Object>) ((Map<String, Object>) draft.get("checks")).get("tls")).containsEntry("ok", true);
        assertThat((Map<String, Object>) draft.get("host")).containsEntry("siteUrl", "https://arastirma.example.edu.tr");

        // e-mail: password write-only, test against the stub
        Map<String, Object> mail = Map.of("host", "127.0.0.1", "port", SMTP.port(), "security", "none", "username", "rdl",
                "password", "Kurulum-Smtp-Parola", "from", "RDL Ultra <no-reply@example.edu.tr>");
        String saved = anon.put(SETUP + "/draft", body("step", 4, "section", "mail", "data", Map.of("mail", mail)))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
        assertThat(saved).doesNotContain("Kurulum-Smtp-Parola").contains("\"passwordSet\":true");
        Map<String, Object> mailNoPw = new LinkedHashMap<>(mail);
        mailNoPw.remove("password");
        Map<String, Object> test = json(anon.post(SETUP + "/mail/test", body("to", "bilgiislem@example.edu.tr", "mail", mailNoPw))
                .andExpect(status().isOk()));
        assertThat(test).containsEntry("ok", true);
        assertThat(SMTP.authLines).isNotEmpty();

        // MAW skipped (optional)
        draft = json(anon.put(SETUP + "/draft", body("step", 5, "section", "maw", "skip", true)).andExpect(status().isOk()));
        assertThat((List<String>) draft.get("skipped")).contains("maw");
        anon.put(SETUP + "/draft", body("step", 5, "section", "institution", "skip", true))
                .andExpect(status().isUnprocessableContent());

        // backup policy + offsite target (credentials write-only), write-read test as a setup job
        Map<String, Object> offsite = Map.of("kind", "s3", "s3", Map.of("endpoint", "https://s3.example.edu.tr",
                        "region", "tr-1", "bucket", "rdl-yedek", "prefix", "kurulum", "pathStyle", true),
                "retentionDays", 120, "secrets", Map.of("accessKeyId", "AKIAKURULUM", "secretAccessKey", "Kurulum/Gizli/Anahtar"));
        saved = anon.put(SETUP + "/draft", body("step", 5, "section", "backup", "data",
                        Map.of("backup", Map.of("time", "03:15", "retentionDays", 20, "offsite", offsite))))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
        assertThat(saved).doesNotContain("Kurulum/Gizli/Anahtar").contains("\"secretAccessKey\":true");
        Map<String, Object> off = json(anon.post(SETUP + "/offsite/test", body()).andExpect(status().isAccepted()));
        assertThat(off).containsKey("jobId");
        Map<String, Object> offSent = Json.read(AGENT.calls("POST", "/v1/jobs").getLast().body(), Map.class);
        assertThat(offSent).containsEntry("type", "backup.offsite").containsEntry("requestedBy", "system:setup");
        assertThat((Map<String, Object>) offSent.get("secrets")).containsEntry("secretAccessKey", "Kurulum/Gizli/Anahtar");
        assertThat(jdbc.queryForObject("select count(*) from audit_event where changes::text like '%Kurulum%'", Integer.class))
                .isZero();
        assertThat(jdbc.queryForObject("select count(*) from setup_draft where data::text like '%Gizli%'", Integer.class)).isZero();

        // completion moves the drafts into the settings
        String completeBody = Json.write(Map.of("token", TOKEN, "institution", institution, "admin", Map.of(
                "email", "kurulum-admin@example.edu", "displayName", "Kurulum Yöneticisi", "password", "Gizli-Parola-2026!")));
        Map<String, Object> result = Json.read(mvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders
                        .post(SETUP + "/complete").with(org.springframework.security.test.web.servlet.request
                                .SecurityMockMvcRequestPostProcessors.csrf())
                        .contentType(org.springframework.http.MediaType.APPLICATION_JSON).content(completeBody))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString(), Map.class);
        assertThat(result).containsEntry("completed", true).containsEntry("siteUrl", "https://arastirma.example.edu.tr");
        String ticket = (String) result.get("finishTicket");
        assertThat(ticket).isNotBlank();
        assertThat(result.get("configJobId")).isNotNull(); // backup time/retention differ from the installed ones
        assertThat((Map<String, Object>) result.get("checks")).containsKeys("tls", "smtp", "maw");
        assertThat((Map<String, Object>) ((Map<String, Object>) result.get("checks")).get("maw")).containsEntry("skipped", true);
        assertThat(jdbc.queryForObject("select count(*) from setup_draft", Integer.class)).isZero();
        assertThat(appSettings.mail().host()).isEqualTo("127.0.0.1");
        assertThat(appSettings.mail().password()).isEqualTo("Kurulum-Smtp-Parola");
        assertThat(jdbc.queryForObject("select source from app_setting where section = 'mail'", String.class)).isEqualTo("setup");
        // the public base URL follows the configured site (it was the installation address)
        assertThat(jdbc.queryForObject("select public_base_url from institution_settings", String.class))
                .isEqualTo("https://arastirma.example.edu.tr");
        assertThat(jdbc.queryForObject("select settings->'backup'->>'time' from ops_setting where version = 3", String.class))
                .isEqualTo("03:15");
        assertThat(jdbc.queryForObject("select offsite_kind from ops_backup_settings where id = 1", String.class)).isEqualTo("s3");

        // the token is spent; the finish ticket opens the summary and exactly one first backup
        anon.post(SETUP + "/draft", body()).andExpect(status().isForbidden());
        anon.post(SETUP + "/summary", Map.of("ticket", "x".repeat(43))).andExpect(status().isForbidden());
        Map<String, Object> summary = json(anon.post(SETUP + "/summary", Map.of("ticket", ticket)).andExpect(status().isOk()));
        assertThat(summary).containsEntry("siteUrl", "https://arastirma.example.edu.tr").containsKey("configJob");
        Map<String, Object> fb = json(anon.post(SETUP + "/first-backup", Map.of("ticket", ticket)).andExpect(status().isAccepted()));
        anon.post(SETUP + "/first-backup", Map.of("ticket", ticket)).andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("first_backup_started"));
        Map<String, Object> fbJob = json(anon.post(SETUP + "/job", Map.of("ticket", ticket, "jobId", fb.get("jobId")))
                .andExpect(status().isOk()));
        assertThat(fbJob).containsEntry("type", "backup.run");
        assertThat(jdbc.queryForObject("select count(*) from audit_event where action = 'setup.first_backup'", Integer.class))
                .isEqualTo(1);
    }
}
