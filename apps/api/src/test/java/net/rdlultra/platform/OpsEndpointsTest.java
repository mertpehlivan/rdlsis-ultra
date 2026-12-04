package net.rdlultra.platform;

import net.rdlultra.Fixtures;
import net.rdlultra.IntegrationTest;
import net.rdlultra.TestClient;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.MockMvc;

import java.util.Map;

import static net.rdlultra.TestClient.json;
import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * F8 operations surface: backup status (permission-gated) and the token-protected Prometheus endpoint; O1 ops
 * endpoints without a configured host agent (dev): agentConfigured:false instead of failures, actions 503.
 */
@IntegrationTest
class OpsEndpointsTest {

    @Autowired
    MockMvc mvc;
    @Autowired
    JdbcTemplate jdbc;

    @Test
    void backupStatusAndMetrics() throws Exception {
        TestClient admin = TestClient.admin(mvc);
        Map<String, Object> s = json(admin.get("/api/v1/admin/ops/backups").andExpect(status().isOk()));
        assertThat(s).containsEntry("configured", false); // BACKUP_DIR_MOUNT is not set in tests
        assertThat(s).containsEntry("agentConfigured", false).containsEntry("agent", null);

        // no agent configured in this context: read endpoints report it, actions refuse with a stable code
        assertThat(json(admin.get("/api/v1/admin/ops/status").andExpect(status().isOk())))
                .containsEntry("agentConfigured", false).containsEntry("agentReachable", false)
                .containsEntry("agentConfigProblem", "base_url_missing");
        assertThat(json(admin.get("/api/v1/admin/ops/services").andExpect(status().isOk())))
                .containsEntry("agentConfigured", false).containsEntry("services", java.util.List.of());
        Map<String, Object> caps = json(admin.get("/api/v1/admin/ops/capabilities").andExpect(status().isOk()));
        assertThat(caps).containsEntry("agentConfigured", false).containsEntry("source", "static");
        assertThat(json(admin.get("/api/v1/admin/ops/heartbeat/preview").andExpect(status().isOk())))
                .containsEntry("agentConfigured", false).containsEntry("enabled", true).containsEntry("payload", null);
        assertThat(json(admin.get("/api/v1/admin/ops/jobs").andExpect(status().isOk()))).containsEntry("agentConfigured", false);
        admin.post("/api/v1/admin/ops/backups", Map.of("reason", "Elle yedek")).andExpect(status().isServiceUnavailable())
                .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath("$.code")
                        .value("agent_not_configured"))
                .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath("$.agentConfigured")
                        .value(false));
        admin.get("/api/v1/admin/ops/logs/api").andExpect(status().isServiceUnavailable());

        String n = Fixtures.uniq();
        String unit = Fixtures.unit(admin, "core:faculty", Fixtures.rootUnit(admin), "Ops Fakültesi " + n);
        String person = (String) Fixtures.person(admin, "Oya", "Operasyon" + n, unit, "core:professor", Map.of()).get("id");
        TestClient researcher = Fixtures.account(mvc, jdbc, admin, person, "oya." + n + "@example.edu");
        researcher.get("/api/v1/admin/ops/backups").andExpect(status().isForbidden());
        researcher.get("/api/v1/admin/ops/status").andExpect(status().isForbidden());
        new TestClient(mvc).get("/api/v1/admin/ops/backups").andExpect(status().isUnauthorized());

        // Prometheus: closed without the bearer token, also for signed-in administrators
        mvc.perform(get("/actuator/prometheus")).andExpect(status().isUnauthorized());
        admin.get("/actuator/prometheus").andExpect(status().isForbidden());
        mvc.perform(get("/actuator/prometheus").header("Authorization", "Bearer wrong")).andExpect(status().isUnauthorized());
        String body = mvc.perform(get("/actuator/prometheus").header("Authorization", "Bearer test-metrics-token"))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
        assertThat(body).contains("rdlultra_mail_outbox_pending", "rdlultra_analytics_projection_backlog",
                "rdlultra_analytics_projection_lag_seconds", "rdlultra_events_incomplete", "rdlultra_maw_circuit_open",
                "http_server_requests_seconds");
    }
}
