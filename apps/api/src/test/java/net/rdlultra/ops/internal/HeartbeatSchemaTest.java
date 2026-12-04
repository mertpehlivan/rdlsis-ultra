package net.rdlultra.ops.internal;

import net.rdlultra.shared.json.Json;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;

import static org.assertj.core.api.Assertions.assertThat;

/** K28: the heartbeat payload has a closed key set and no free text (no personal data, domain or IP). */
class HeartbeatSchemaTest {

    static final String VALID = """
            {"schema":"rdlultra.heartbeat/v1","installationId":"5b0f7c1e-1111-4222-8333-944455556666","version":"0.2.0",
             "channel":"stable","sentAt":"2026-11-05T03:00:00Z",
             "components":{"api":"healthy","web":"healthy","postgres":"healthy","valkey":"healthy","s3":"running",
                           "caddy":"running","agent":"healthy"},
             "certificate":{"daysLeft":61},"backup":{"lastSuccessAgeHours":12},"disk":{"usedPercent":41}}""";

    @Test
    void protocolExampleIsValid() {
        assertThat(HeartbeatSchema.violations(Json.MAPPER.readTree(VALID))).isEmpty();
        // sections that cannot be determined are null
        assertThat(HeartbeatSchema.violations(Json.MAPPER.readTree("""
                {"schema":"rdlultra.heartbeat/v1","installationId":"","version":"0.2.0","channel":"stable",
                 "sentAt":"2026-11-05T03:00:00Z","components":{"agent":"healthy"},"certificate":{"daysLeft":null},
                 "backup":{"lastSuccessAgeHours":null},"disk":{"usedPercent":null}}"""))).isEmpty();
    }

    @Test
    void anythingInstitutionSpecificIsAViolation() {
        JsonNode leaky = Json.MAPPER.readTree(VALID.replace("\"channel\":\"stable\",",
                "\"channel\":\"stable\",\"domain\":\"arastirma.example.edu.tr\",\"adminEmail\":\"a@example.edu\","));
        assertThat(HeartbeatSchema.violations(leaky)).contains("unexpected key: domain", "unexpected key: adminEmail");
        assertThat(HeartbeatSchema.violations(Json.MAPPER.readTree(VALID.replace("\"agent\":\"healthy\"",
                "\"agent\":\"healthy\",\"ayse-kara-laptop\":\"running\""))))
                .contains("components: unexpected component ayse-kara-laptop");
        assertThat(HeartbeatSchema.violations(Json.MAPPER.readTree(VALID.replace("{\"daysLeft\":61}",
                "{\"daysLeft\":61,\"domain\":\"x.edu.tr\"}")))).contains("certificate: unexpected key domain");
        assertThat(HeartbeatSchema.violations(Json.MAPPER.readTree(VALID.replace("\"lastSuccessAgeHours\":12",
                "\"lastSuccessAgeHours\":\"12 h, by ayse@example.edu\"")))).contains("backup.lastSuccessAgeHours: not an integer");
        assertThat(HeartbeatSchema.violations(Json.MAPPER.readTree(VALID.replace("\"version\":\"0.2.0\"",
                "\"version\":\"0.2.0 installed by Ayşe Kara\"")))).contains("version: not a short token");
        assertThat(HeartbeatSchema.violations(Json.MAPPER.readTree(VALID.replace("5b0f7c1e-1111-4222-8333-944455556666",
                "10.0.0.5")))).contains("installationId: not a UUID");
    }
}
