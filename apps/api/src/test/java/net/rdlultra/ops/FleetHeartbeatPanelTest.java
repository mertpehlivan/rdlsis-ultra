package net.rdlultra.ops;

import net.rdlultra.Fixtures;
import net.rdlultra.IntegrationTest;
import net.rdlultra.TestClient;
import net.rdlultra.shared.crypto.Hashing;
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
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static net.rdlultra.TestClient.json;
import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * O8 Sistem → Filo bildirimi against a signature-verifying fake agent: the heartbeat decision lives in the versioned
 * settings ({@code fleet.heartbeat}); a pre-O8 document gets the earlier panel decision carried in (source
 * {@code system}); switching is MFA + reason + audited and applied by config.apply; every other settings apply and
 * revert carries the active decision forward, so no form or revert can flip consent.
 */
@IntegrationTest
@TestMethodOrder(MethodOrderer.OrderAnnotation.class)
class FleetHeartbeatPanelTest {

    static final FakeAgent AGENT;

    static {
        try {
            AGENT = new FakeAgent();
            // an installation from before O8: the installed settings carry no heartbeat decision
            Map<String, Object> pre = FakeAgent.defaultSettings();
            pre.remove("fleet");
            AGENT.configSettings = pre;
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
        r.add("app.ops.heartbeat-schedule-interval", () -> "PT1S");
        r.add("app.ops.heartbeat-schedule-initial-delay", () -> "PT1S");
        r.add("test.context", () -> "fleet-heartbeat");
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

    int audits(String action) {
        Integer n = jdbc.queryForObject("select count(*) from audit_event where action = ?", Integer.class, action);
        return n == null ? 0 : n;
    }

    @SuppressWarnings("unchecked")
    Map<String, Object> lastApply() {
        List<FakeAgent.Call> jobs = AGENT.calls("POST", "/v1/jobs").stream()
                .filter(c -> c.body().contains("\"config.apply\"")).toList();
        assertThat(jobs).isNotEmpty();
        return Json.read(jobs.getLast().body(), Map.class);
    }

    int applies() {
        return (int) AGENT.calls("POST", "/v1/jobs").stream().filter(c -> c.body().contains("\"config.apply\"")).count();
    }

    @SuppressWarnings("unchecked")
    static Object fleetOf(Map<String, Object> job) {
        Map<String, Object> settings = (Map<String, Object>) ((Map<String, Object>) job.get("params")).get("settings");
        return ((Map<String, Object>) settings.get("fleet")).get("heartbeat");
    }

    @SuppressWarnings("unchecked")
    void finishLast(TestClient admin, Map<String, Object> started, String state) throws Exception {
        Map<String, Object> job = (Map<String, Object>) started.get("job");
        AGENT.finish((String) job.get("agentJobId"), state, null);
        admin.get(OPS + "/jobs/" + job.get("id")).andExpect(status().isOk());
    }

    @Test
    @Order(1)
    @SuppressWarnings("unchecked")
    void preO8DecisionIsCarriedIntoTheSettings() throws Exception {
        TestClient admin = TestClient.admin(mvc);
        Fixtures.await("carry-over started config.apply", () -> applies() > 0);
        Map<String, Object> job = lastApply();
        assertThat(fleetOf(job)).isEqualTo(true);
        assertThat(audits("ops.heartbeat.enabled")).isEqualTo(1);

        Map<String, Object> hb = json(admin.get(OPS + "/heartbeat").andExpect(status().isOk()));
        // the active document has no decision yet (agent: awaiting_settings); the pending version carries it
        assertThat(hb).containsEntry("enabled", null).containsEntry("settingsVersion", 1);
        assertThat((Map<String, Object>) hb.get("pending")).containsEntry("version", 2).containsEntry("enabled", true);
        assertThat((Map<String, Object>) hb.get("agent")).containsEntry("state", "awaiting_settings");
        Map<String, Object> v2 = json(admin.get(OPS + "/config/history/2").andExpect(status().isOk()));
        assertThat(v2).containsEntry("source", "system").containsEntry("state", "APPLYING");

        Map<String, Object> mirror = json(admin.get(OPS + "/jobs?type=config.apply").andExpect(status().isOk()));
        List<Map<String, Object>> items = (List<Map<String, Object>>) mirror.get("items");
        assertThat(items).hasSize(1);
        Map<String, Object> started = Map.of("job", items.getFirst());
        finishLast(admin, started, "SUCCEEDED");

        Map<String, Object> after = json(admin.get(OPS + "/heartbeat").andExpect(status().isOk()));
        assertThat(after).containsEntry("enabled", true).containsEntry("settingsVersion", 2).containsEntry("pending", null)
                .containsEntry("schemaValid", true).containsEntry("payloadText", FakeAgent.HEARTBEAT_TEXT);
        assertThat((Map<String, Object>) after.get("agent")).containsEntry("state", "enabled").containsEntry("enabled", true);
        // the scheduler keeps running every second: nothing more to carry
        Thread.sleep(2500);
        assertThat(applies()).isEqualTo(1);
    }

    @Test
    @Order(2)
    @SuppressWarnings("unchecked")
    void switchingIsAReasonedAuditedSettingsVersion() throws Exception {
        TestClient admin = TestClient.admin(mvc);
        admin.put(OPS + "/heartbeat", Map.of("enabled", false)).andExpect(status().isUnprocessableContent())
                .andExpect(jsonPath("$.code").value("reason_required"));
        admin.put(OPS + "/heartbeat", Map.of("reason", "Kurul kararı 2026/12")).andExpect(status().isUnprocessableContent())
                .andExpect(jsonPath("$.code").value("invalid_settings"));
        // unchanged: no version, no audit
        assertThat(json(admin.put(OPS + "/heartbeat", Map.of("enabled", true, "reason", "Kurul kararı 2026/12"))
                .andExpect(status().isOk()))).containsEntry("unchanged", true);
        assertThat(applies()).isEqualTo(1);

        Map<String, Object> off = json(admin.put(OPS + "/heartbeat", Map.of("enabled", false, "reason", "Kurul kararı 2026/12"))
                .andExpect(status().isOk()));
        assertThat(off).containsEntry("unchanged", false).containsEntry("version", 3);
        Map<String, Object> job = lastApply();
        assertThat(fleetOf(job)).isEqualTo(false);
        assertThat(audits("ops.heartbeat.disabled")).isEqualTo(1);
        assertThat(audits("ops.config.apply")).isGreaterThanOrEqualTo(1);
        assertThat(jdbc.queryForObject("select reason from audit_event where action = 'ops.heartbeat.disabled'", String.class))
                .isEqualTo("Kurul kararı 2026/12");
        assertThat(jdbc.queryForObject("select (changes->'heartbeat')::text from audit_event where action = 'ops.heartbeat.disabled'",
                String.class)).isEqualTo("[true, false]");
        // the policy mirror follows (API rollback compatibility)
        assertThat(jdbc.queryForObject("select heartbeat_enabled from ops_policy where id = 1", Boolean.class)).isFalse();

        Map<String, Object> pending = json(admin.get(OPS + "/heartbeat"));
        assertThat(pending).containsEntry("enabled", true);
        assertThat((Map<String, Object>) pending.get("pending")).containsEntry("version", 3).containsEntry("enabled", false);
        // one settings version at a time
        admin.put(OPS + "/heartbeat", Map.of("enabled", false, "reason", "ikinci deneme yapılıyor"))
                .andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("config_apply_running"));

        finishLast(admin, off, "SUCCEEDED");
        Map<String, Object> hb = json(admin.get(OPS + "/heartbeat"));
        assertThat(hb).containsEntry("enabled", false).containsEntry("settingsVersion", 3).containsEntry("pending", null);
        assertThat((Map<String, Object>) hb.get("agent")).containsEntry("state", "disabled").containsEntry("nextAttemptAt", null);

        // the last attempt as the agent recorded it, with its own hash
        Map<String, Object> last = new LinkedHashMap<>();
        last.put("at", "2026-12-05T03:10:00Z");
        last.put("result", "accepted");
        last.put("httpStatus", 202);
        last.put("errorCode", "");
        last.put("payloadText", FakeAgent.HEARTBEAT_TEXT);
        AGENT.heartbeatLast = last;
        Map<String, Object> withLast = json(admin.get(OPS + "/heartbeat"));
        assertThat((Map<String, Object>) withLast.get("last")).containsEntry("result", "accepted").containsEntry("httpStatus", 202)
                .containsEntry("errorCode", null).containsEntry("sha256", Hashing.sha256Hex(FakeAgent.HEARTBEAT_TEXT));
        assertThat(withLast).containsEntry("lastSuccessAt", "2026-12-05T03:10:00Z");
    }

    @Test
    @Order(3)
    @SuppressWarnings("unchecked")
    void otherAppliesAndRevertsCarryTheActiveDecision() throws Exception {
        TestClient admin = TestClient.admin(mvc);
        Map<String, Object> active = (Map<String, Object>) json(admin.get(OPS + "/config")).get("active");
        assertThat(active).containsEntry("version", 3);
        // a stale form that still says "on"
        Map<String, Object> form = Json.read(Json.write(active.get("settings")), Map.class);
        form.put("fleet", Map.of("heartbeat", true));
        ((Map<String, Object>) form.get("backup")).put("time", "03:15");
        Map<String, Object> preview = json(admin.post(OPS + "/config/preview", Map.of("settings", form)).andExpect(status().isOk()));
        assertThat(preview).isNotNull();
        Map<String, Object> started = json(admin.post(OPS + "/config/apply", Map.of("settings", form,
                "expectSha256", "a".repeat(64), "reason", "yedek saati değişti")).andExpect(status().isAccepted()));
        assertThat(fleetOf(lastApply())).isEqualTo(false);
        finishLast(admin, started, "SUCCEEDED");

        // revert to version 1 (written before O8, no decision): the decision stays off
        Map<String, Object> v1 = (Map<String, Object>) json(admin.get(OPS + "/config/history/1")).get("settings");
        assertThat(v1).doesNotContainKey("fleet");
        Map<String, Object> rv = json(admin.post(OPS + "/config/apply", Map.of("settings", v1, "expectSha256",
                "a".repeat(64), "reason", "önceki ayarlara dön", "revertOf", 1)).andExpect(status().isAccepted()));
        assertThat(fleetOf(lastApply())).isEqualTo(false);
        finishLast(admin, rv, "SUCCEEDED");
        assertThat(json(admin.get(OPS + "/heartbeat"))).containsEntry("enabled", false);
        assertThat(audits("ops.heartbeat.enabled")).isEqualTo(1);
        assertThat(audits("ops.heartbeat.disabled")).isEqualTo(1);
        // a fleet section from a form is replaced by the active decision: an extra member never reaches the agent
        Map<String, Object> bad = Json.read(Json.write(form), Map.class);
        bad.put("fleet", Map.of("heartbeat", true, "endpoint", "https://evil.example"));
        admin.post(OPS + "/config/preview", Map.of("settings", bad)).andExpect(status().isOk());
        Map<String, Object> rendered = Json.read(AGENT.calls("POST", "/v1/config/render").getLast().body(), Map.class);
        assertThat(Json.write(rendered)).doesNotContain("evil.example").contains("\"fleet\":{\"heartbeat\":false}");
    }
}
