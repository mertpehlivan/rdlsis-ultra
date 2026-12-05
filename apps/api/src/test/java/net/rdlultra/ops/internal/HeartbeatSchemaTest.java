package net.rdlultra.ops.internal;

import net.rdlultra.shared.json.Json;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * K28 / O8 acceptance on the API side: the shared heartbeat schema (agent/internal/heartbeat/schema/heartbeat.v1.json,
 * packed into the jar) has a closed key set and no free text, and the API validator refuses anything that could carry
 * personal data, a domain or an IP.
 */
class HeartbeatSchemaTest {

    static final String VALID = "{\"schema\":\"rdlultra.heartbeat/v1\",\"installationId\":\"5b0f7c1e-1111-4222-8333-944455556666\","
            + "\"sentAt\":\"2026-12-05T03:00:00Z\",\"release\":{\"version\":\"0.2.0\",\"agentVersion\":\"0.2.0\",\"channel\":\"stable\","
            + "\"updatePending\":false},\"components\":{\"api\":\"healthy\",\"web\":\"healthy\",\"postgres\":\"healthy\","
            + "\"valkey\":\"healthy\",\"s3\":\"running\",\"caddy\":\"running\",\"agent\":\"healthy\"},"
            + "\"tls\":{\"mode\":\"acme\",\"certDaysLeft\":61},\"backup\":{\"lastSuccessAgeHours\":12,\"lastDrillAgeDays\":30,"
            + "\"offsiteConfigured\":true},\"disk\":{\"usedPercent\":41},\"settings\":{\"version\":3},"
            + "\"hardening\":{\"pass\":23,\"warn\":2,\"fail\":1},\"import\":{\"sessionOpen\":false}}";

    /** The only formats a string may have besides an enumeration (same list as the Go test). */
    static final Set<String> FIXED_FORMATS = Set.of(
            "^[0-9a-f]{8}-[0-9a-f]{4}-4[0-9a-f]{3}-[89ab][0-9a-f]{3}-[0-9a-f]{12}$",
            "^20[0-9]{2}-(0[1-9]|1[0-2])-(0[1-9]|[12][0-9]|3[01])T([01][0-9]|2[0-3]):[0-5][0-9]:[0-5][0-9]Z$",
            "^(unknown|dev|(0|[1-9][0-9]{0,3})\\.(0|[1-9][0-9]{0,3})\\.(0|[1-9][0-9]{0,3})(-(alpha|beta|rc)\\.(0|[1-9][0-9]{0,2}))?)$");

    @Test
    void classpathSchemaIsTheSharedFile() throws Exception {
        Path shared = Path.of("../../agent/internal/heartbeat/schema/heartbeat.v1.json");
        assertThat(shared).exists();
        assertThat(Json.MAPPER.readTree(Files.readString(shared))).isEqualTo(HeartbeatSchema.load());
    }

    @Test
    void schemaHasNoFreeText() {
        List<String> problems = new ArrayList<>();
        int[] strings = {0};
        walk(HeartbeatSchema.load(), "$", problems, strings);
        assertThat(problems).isEmpty();
        assertThat(strings[0]).isGreaterThanOrEqualTo(10);
    }

    private static void walk(JsonNode n, String path, List<String> problems, int[] strings) {
        List<String> types = new ArrayList<>();
        if (n.get("type").isArray()) {
            n.get("type").forEach(t -> types.add(t.asString()));
        } else {
            types.add(n.get("type").asString());
        }
        if (types.contains("array") || types.contains("number")) {
            problems.add(path + ": arrays and floating point numbers are not allowed");
        }
        if (types.contains("object")) {
            if (!n.has("additionalProperties") || n.get("additionalProperties").asBoolean(true)) {
                problems.add(path + ": additionalProperties is not false");
            }
            if (n.path("required").size() != n.path("properties").size()) {
                problems.add(path + ": every property must be required");
            }
            for (String k : n.path("properties").propertyNames()) {
                walk(n.get("properties").get(k), path + "." + k, problems, strings);
            }
        }
        if (types.contains("string")) {
            strings[0]++;
            boolean isEnum = n.has("enum") && !n.has("pattern");
            boolean isFixed = !n.has("enum") && n.has("pattern") && FIXED_FORMATS.contains(n.get("pattern").asString());
            if (!isEnum && !isFixed) {
                problems.add(path + ": a string must be an enumeration or a fixed format");
            }
        }
        if (types.contains("integer") && (!n.has("minimum") || !n.has("maximum"))) {
            problems.add(path + ": integers must be bounded");
        }
    }

    @Test
    void validPayloadPasses() {
        assertThat(HeartbeatSchema.violations(VALID)).isEmpty();
        // undeterminable facts are null; the hardening audit may be absent
        assertThat(HeartbeatSchema.violations(VALID.replace("\"certDaysLeft\":61", "\"certDaysLeft\":null")
                .replace("\"usedPercent\":41", "\"usedPercent\":null")
                .replace("{\"pass\":23,\"warn\":2,\"fail\":1}", "null"))).isEmpty();
    }

    @Test
    void anythingInstitutionSpecificIsAViolation() {
        Map<String, String> leaky = Map.ofEntries(
                Map.entry("extra top-level", VALID.replace("\"import\":", "\"domain\":\"arastirma.example.edu.tr\",\"import\":")),
                Map.entry("admin e-mail", VALID.replace("\"import\":", "\"adminEmail\":\"ayse.kara@example.edu.tr\",\"import\":")),
                Map.entry("extra nested", VALID.replace("{\"mode\":\"acme\",", "{\"mode\":\"acme\",\"domain\":\"x.edu.tr\",")),
                Map.entry("unknown component", VALID.replace("\"agent\":\"healthy\"", "\"agent\":\"healthy\",\"ayse-kara-laptop\":\"running\"")),
                Map.entry("free-text component", VALID.replace("\"api\":\"healthy\"", "\"api\":\"down since ayse@x\"")),
                Map.entry("free-text version", VALID.replace("\"version\":\"0.2.0\"", "\"version\":\"0.2.0 by Ayşe Kara\"")),
                Map.entry("prerelease label", VALID.replace("\"version\":\"0.2.0\"", "\"version\":\"0.2.0-ayse.1\"")),
                Map.entry("ip as id", VALID.replace("5b0f7c1e-1111-4222-8333-944455556666", "10.0.0.5")),
                Map.entry("string as number", VALID.replace("\"usedPercent\":41", "\"usedPercent\":\"41 % ayse\"")),
                Map.entry("float", VALID.replace("\"usedPercent\":41", "\"usedPercent\":41.5")),
                Map.entry("out of range", VALID.replace("\"usedPercent\":41", "\"usedPercent\":101")),
                Map.entry("array", VALID.replace("{\"pass\":23,\"warn\":2,\"fail\":1}", "[\"Ayşe\",\"10.0.0.5\"]")),
                Map.entry("missing", VALID.replace(",\"import\":{\"sessionOpen\":false}", "")),
                Map.entry("duplicate key", VALID.replace("{\"schema\":\"rdlultra.heartbeat/v1\",",
                        "{\"schema\":\"Ayşe Kara, ayse@example.edu.tr\",\"schema\":\"rdlultra.heartbeat/v1\",")),
                Map.entry("non-identifier key", VALID.replace("\"import\":", "\"ayse@example.edu.tr\":1,\"import\":")),
                Map.entry("not json", "Ayşe Kara 10.0.0.5"));
        leaky.forEach((name, text) -> {
            List<String> v = HeartbeatSchema.violations(text);
            assertThat(v).as(name).isNotEmpty();
            assertThat(v).as(name + ": messages name paths only")
                    .allSatisfy(m -> assertThat(m).doesNotContain("Ayşe", "ayse", "example.edu", "10.0.0.5", "x.edu.tr"));
        });
        assertThat(HeartbeatSchema.violations(leaky.get("extra top-level"))).containsExactly("$: unexpected property domain");
        assertThat(HeartbeatSchema.violations(leaky.get("unknown component")))
                .containsExactly("$.components: unexpected property (non-identifier key)");
        assertThat(HeartbeatSchema.violations(leaky.get("duplicate key"))).containsExactly("$: not JSON or duplicate keys");
    }

    @Test
    void schemaCompilerRefusesKeywordsOutsideTheSubset() {
        for (String bad : List.of("{\"type\":\"object\",\"patternProperties\":{}}",
                "{\"type\":\"object\",\"additionalProperties\":true}", "{\"type\":\"string\",\"pattern\":\"[a-z]+\"}",
                "{\"type\":\"string\",\"format\":\"email\"}", "{\"properties\":{}}", "{\"type\":\"array\"}")) {
            assertThatThrownBy(() -> HeartbeatSchema.compile(Json.MAPPER.readTree(bad))).as(bad)
                    .isInstanceOf(IllegalArgumentException.class);
        }
    }
}
