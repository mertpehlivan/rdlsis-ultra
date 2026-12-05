package net.rdlultra.ops.internal;

import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.testcontainers.DockerClientFactory;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.containers.wait.strategy.Wait;
import org.testcontainers.images.builder.Transferable;
import tools.jackson.databind.JsonNode;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.security.SecureRandom;
import java.time.Clock;
import java.time.Duration;
import java.util.Base64;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * Contract test of the Java client against the real Go agent (image built from infra/docker/agent.Dockerfile):
 * signatures, replay protection, problem mapping and the operation catalogue. Runs when the image exists locally —
 * build it with {@code docker build -f infra/docker/agent.Dockerfile -t rdlultra/agent:api-contract-test .}
 * (or name another image in {@code -Dultra.agent.image=…}); skipped otherwise. No Docker socket proxy is attached,
 * so Docker-backed sections report {@code docker_unavailable}, which is part of the contract too.
 */
class RealAgentContractTest {

    static final String IMAGE = System.getProperty("ultra.agent.image", "rdlultra/agent:api-contract-test");
    static final byte[] KEY = new byte[32];
    static GenericContainer<?> agent;
    static String base;

    @BeforeAll
    static void start() {
        boolean present;
        try {
            DockerClientFactory.instance().client().inspectImageCmd(IMAGE).exec();
            present = true;
        } catch (Exception e) {
            present = false;
        }
        Assumptions.assumeTrue(present, "agent image " + IMAGE + " not built locally");
        new SecureRandom().nextBytes(KEY);
        agent = new GenericContainer<>(IMAGE)
                .withEnv("ULTRA_AGENT_KEY_FILES", "/opt/rdlultra/secrets/agent_hmac.key")
                .withEnv("DOCKER_HOST", "tcp://127.0.0.1:1")
                .withEnv("ULTRA_VERSION", "0.2.0-test")
                .withCopyToContainer(Transferable.of(Base64.getEncoder().encodeToString(KEY) + "\n", 0600),
                        "/opt/rdlultra/secrets/agent_hmac.key")
                .withExposedPorts(7701)
                .waitingFor(Wait.forHttp("/v1/health").forPort(7701).withStartupTimeout(Duration.ofSeconds(60)));
        agent.start();
        base = "http://" + agent.getHost() + ":" + agent.getMappedPort(7701);
    }

    @AfterAll
    static void stop() {
        if (agent != null) {
            agent.stop();
        }
    }

    static AgentClient client(byte[] key) {
        return AgentClient.of(base, Base64.getEncoder().encodeToString(key), Duration.ofSeconds(3), Duration.ofSeconds(20),
                0, Clock.systemUTC());
    }

    @Test
    void signedQueriesAndCatalogue() {
        AgentClient c = client(KEY);
        JsonNode ops = c.get("/v1/ops", Map.of());
        assertThat(ops.path("operations").isArray()).isTrue();
        boolean restoreFourEyes = false;
        boolean kekFourEyes = false;
        for (JsonNode o : ops.path("operations")) {
            if (o.path("type").asString().equals("backup.restore")) {
                restoreFourEyes = o.path("implemented").asBoolean() && o.path("phase").asString().equals("O4")
                        && o.path("fourEyes").asBoolean() && o.path("destructive").asBoolean();
            }
            if (o.path("type").asString().equals("secret.rotate")) {
                kekFourEyes = !o.path("fourEyes").asBoolean() && o.path("fourEyesWhen").asString().equals("secret=kek");
            }
            // the API's static catalogue (used when the agent cannot be asked) classifies every operation the same way
            String type = o.path("type").asString();
            OpsRules.CATALOGUE.stream().filter(r -> r.type().equals(type)).findFirst().ifPresent(r -> {
                assertThat(r.fourEyes()).as(type).isEqualTo(o.path("fourEyes").asBoolean());
                assertThat(r.fourEyesWhen()).as(type).isEqualTo(o.hasNonNull("fourEyesWhen") ? o.get("fourEyesWhen").asString() : null);
                assertThat(r.phase()).as(type).isEqualTo(o.path("phase").asString());
                assertThat(OpsService.IMPLEMENTED_PHASES.contains(r.phase())).as(type + " implemented")
                        .isEqualTo(o.path("implemented").asBoolean());
            });
        }
        assertThat(restoreFourEyes).isTrue();
        assertThat(ops.path("operations").findValuesAsString("type")).contains("backup.offsite", "backup.download");
        assertThat(kekFourEyes).isTrue();
        JsonNode st = c.get("/v1/status", Map.of());
        assertThat(st.path("agent").path("version").asString()).isEqualTo("0.2.0-test");
        assertThat(c.get("/v1/jobs", Map.of("limit", "5", "type", "backup.run")).path("jobs").isArray()).isTrue();
        JsonNode hb = c.get("/v1/heartbeat/preview", Map.of());
        // O8: the real agent's exact payload bytes validate against the shared schema
        assertThat(HeartbeatSchema.violations(HeartbeatSchema.text(hb.get("payloadText")))).isEmpty();
        assertThat(hb.path("schemaValid").asBoolean()).isTrue();
        assertThat(hb.path("state").asString()).isIn("enabled", "disabled", "awaiting_settings", "host_disabled");
    }

    @Test
    void problemsMapToTheApiVocabulary() {
        AgentClient c = client(KEY);
        // O6: secret.rotate validates the secret kind; the KEK needs the second approval
        assertThatThrownBy(() -> c.post("/v1/jobs", Map.of("type", "secret.rotate", "params", Map.of("secret", "smtp"),
                "requestedBy", "user:test", "reason", "contract test"), "contract-1"))
                .isInstanceOfSatisfying(AgentException.class, e -> assertThat(e.apiCode()).isEqualTo("invalid_params"));
        assertThatThrownBy(() -> c.post("/v1/jobs", Map.of("type", "secret.rotate", "params", Map.of("secret", "kek"),
                "requestedBy", "user:test", "reason", "contract test"), "contract-1b"))
                .isInstanceOfSatisfying(AgentException.class, e -> assertThat(e.apiCode()).isEqualTo("approval_required"));
        // O5: update.run validates its parameters; update.rollback needs the second approval
        assertThatThrownBy(() -> c.post("/v1/jobs", Map.of("type", "update.run", "params", Map.of("version", "1.2"),
                "requestedBy", "user:test", "reason", "contract test"), "contract-7"))
                .isInstanceOfSatisfying(AgentException.class, e -> assertThat(e.apiCode()).isEqualTo("invalid_params"));
        assertThatThrownBy(() -> c.post("/v1/jobs", Map.of("type", "update.rollback", "params", Map.of(),
                "requestedBy", "user:test", "reason", "contract test"), "contract-8"))
                .isInstanceOfSatisfying(AgentException.class, e -> assertThat(e.apiCode()).isEqualTo("approval_required"));
        // update.check: signed query; parameters validated; without the release key (config/cosign.pub) nothing is trusted
        assertThatThrownBy(() -> c.get("/v1/updates", Map.of("channel", "beta")))
                .isInstanceOfSatisfying(AgentException.class, e -> {
                    assertThat(e.apiStatus()).isEqualTo(400);
                    assertThat(e.apiCode()).isEqualTo("invalid_params");
                });
        assertThatThrownBy(() -> c.get("/v1/updates", Map.of("channel", "stable")))
                .isInstanceOfSatisfying(AgentException.class, e -> {
                    assertThat(e.apiStatus()).isEqualTo(503);
                    assertThat(e.apiCode()).isEqualTo("not_configured");
                });
        // O4: a restore without the second approval is refused; secrets only for operations that take them
        assertThatThrownBy(() -> c.post("/v1/jobs", Map.of("type", "backup.restore", "params", Map.of("backup", "latest"),
                "requestedBy", "user:test", "reason", "contract test"), "contract-5"))
                .isInstanceOfSatisfying(AgentException.class, e -> assertThat(e.apiCode()).isEqualTo("approval_required"));
        assertThatThrownBy(() -> c.post("/v1/jobs", Map.of("type", "backup.verify", "params", Map.of(), "requestedBy", "user:test",
                "reason", "contract test", "secrets", Map.of("password", "x")), "contract-6"))
                .isInstanceOfSatisfying(AgentException.class, e -> assertThat(e.apiStatus()).isEqualTo(400));
        assertThatThrownBy(() -> c.get("/v1/backups/not-an-id/archive", Map.of()))
                .isInstanceOfSatisfying(AgentException.class, e -> assertThat(e.apiCode()).isEqualTo("invalid_backup"));
        assertThatThrownBy(() -> c.post("/v1/jobs", Map.of("type", "service.restart", "params", Map.of("service", "postgres"),
                "requestedBy", "user:test", "reason", "contract test"), "contract-2"))
                .isInstanceOfSatisfying(AgentException.class, e -> assertThat(e.apiCode()).isEqualTo("invalid_params"));
        assertThatThrownBy(() -> c.post("/v1/jobs", Map.of("type", "backup.run", "params", Map.of(),
                "requestedBy", "user:test", "reason", ""), "contract-3"))
                .isInstanceOfSatisfying(AgentException.class, e -> assertThat(e.apiCode()).isEqualTo("reason_required"));
        // breaking a lock nobody holds has its own code
        assertThatThrownBy(() -> c.post("/v1/lock/break", Map.of("requestedBy", "user:test", "reason", "contract test lock"),
                "contract-4")).isInstanceOfSatisfying(AgentException.class, e -> {
                    assertThat(e.apiStatus()).isEqualTo(404);
                    assertThat(e.apiCode()).isEqualTo("lock_not_held");
                });
        assertThatThrownBy(() -> c.get("/v1/jobs/j-20261204T120000Z-00000000", Map.of()))
                .isInstanceOfSatisfying(AgentException.class, e -> assertThat(e.apiStatus()).isEqualTo(404));
        // a wrong key never authenticates; the API reports its own configuration problem
        byte[] wrong = KEY.clone();
        wrong[0] ^= 1;
        assertThatThrownBy(() -> client(wrong).get("/v1/status", Map.of()))
                .isInstanceOfSatisfying(AgentException.class, e -> assertThat(e.apiCode()).isEqualTo("agent_auth_failed"));
    }

    /** O3 (agent-protocol §5.5): config.current, config.render (no Docker → checks docker_unavailable), config.apply params. */
    @Test
    @SuppressWarnings("unchecked")
    void configurationOperations() {
        AgentClient c = client(KEY);
        JsonNode current = c.get("/v1/config", Map.of());
        assertThat(current.path("settingsVersion").asInt(-1)).isZero();
        assertThat(current.path("source").asString()).isIn("derived", "bootstrap");
        assertThat(current.path("baseSha256").asString()).matches("^[0-9a-f]{64}$");
        assertThat(current.path("settings").path("tls").path("mode").asString()).isNotEmpty();
        assertThat(current.path("settings").path("backup").path("retentionDays").asInt()).isPositive();
        Map<String, Object> settings = net.rdlultra.shared.json.Json.read(current.path("settings").toString(), Map.class);

        // without SERVER_IP (no installation) the site needs a domain: typed problem, nothing rendered
        JsonNode noDomain = c.postQuery("/v1/config/render", Map.of("settingsVersion", 1, "settings", settings),
                Duration.ofSeconds(45));
        assertThat(noDomain.path("valid").asBoolean(true)).isFalse();
        assertThat(noDomain.path("problems").get(0).path("field").asString()).isEqualTo("site.domain");
        assertThat(noDomain.path("problems").get(0).path("code").asString()).isEqualTo("required");
        ((Map<String, Object>) settings.get("site")).put("domain", "arastirma.example.edu.tr");

        JsonNode render = c.postQuery("/v1/config/render", Map.of("settingsVersion", 1, "settings", settings),
                Duration.ofSeconds(45));
        assertThat(render.path("valid").asBoolean(true)).isFalse();
        assertThat(render.path("baseSha256").asString()).isEqualTo(current.path("baseSha256").asString());
        assertThat(render.path("files").isArray()).isTrue();
        boolean dockerUnavailable = false;
        for (JsonNode ch : render.path("checks")) {
            if (ch.path("name").asString().equals("schema")) {
                assertThat(ch.path("ok").asBoolean()).as(render.toString()).isTrue();
            }
            dockerUnavailable |= ch.path("name").asString().equals("caddy") && !ch.path("ok").asBoolean()
                    && ch.path("detail").asString().equals("docker_unavailable");
        }
        assertThat(dockerUnavailable).isTrue();

        // the document is closed: unknown members and invalid values never render
        Map<String, Object> unknown = new java.util.LinkedHashMap<>(settings);
        unknown.put("files", Map.of("path", "/etc/passwd"));
        assertThatThrownBy(() -> c.postQuery("/v1/config/render", Map.of("settingsVersion", 1, "settings", unknown),
                Duration.ofSeconds(45))).isInstanceOfSatisfying(AgentException.class, e -> {
                    assertThat(e.apiStatus()).isEqualTo(400);
                    assertThat(e.apiCode()).isEqualTo("invalid_params");
                });
        assertThatThrownBy(() -> c.post("/v1/jobs", Map.of("type", "config.apply", "params", Map.of("settingsVersion", 1),
                "requestedBy", "user:test", "reason", "contract test"), "contract-9"))
                .isInstanceOfSatisfying(AgentException.class, e -> assertThat(e.apiCode()).isEqualTo("invalid_params"));
    }

    @Test
    void replayedAndUnsignedRequestsAreRejected() throws Exception {
        HttpClient http = HttpClient.newBuilder().version(HttpClient.Version.HTTP_1_1).build();
        long ts = System.currentTimeMillis() / 1000;
        String nonce = AgentSigner.newNonce(new SecureRandom());
        Map<String, String> h = AgentSigner.headers(KEY, "GET", "/v1/ops", null, new byte[0], ts, nonce);
        HttpRequest.Builder b = HttpRequest.newBuilder(URI.create(base + "/v1/ops")).GET();
        h.forEach(b::header);
        HttpRequest signed = b.build();
        assertThat(http.send(signed, HttpResponse.BodyHandlers.ofString()).statusCode()).isEqualTo(200);
        HttpResponse<String> replay = http.send(signed, HttpResponse.BodyHandlers.ofString());
        assertThat(replay.statusCode()).isEqualTo(401);
        assertThat(replay.body()).contains("\"auth_replay\"");

        HttpResponse<String> unsigned = http.send(HttpRequest.newBuilder(URI.create(base + "/v1/status")).GET().build(),
                HttpResponse.BodyHandlers.ofString());
        assertThat(unsigned.statusCode()).isEqualTo(401);
        assertThat(unsigned.body()).contains("\"auth_missing\"");

        // signed for another path/query → bad signature
        Map<String, String> other = AgentSigner.headers(KEY, "GET", "/v1/jobs", "limit=5", new byte[0], ts,
                AgentSigner.newNonce(new SecureRandom()));
        HttpRequest.Builder tampered = HttpRequest.newBuilder(URI.create(base + "/v1/jobs?limit=6")).GET();
        other.forEach(tampered::header);
        HttpResponse<String> bad = http.send(tampered.build(), HttpResponse.BodyHandlers.ofString());
        assertThat(bad.statusCode()).isEqualTo(401);
        assertThat(bad.body()).contains("\"auth_bad_signature\"");

        // outside the ±60 s window
        Map<String, String> old = AgentSigner.headers(KEY, "GET", "/v1/ops", null, new byte[0], ts - 600,
                AgentSigner.newNonce(new SecureRandom()));
        HttpRequest.Builder stale = HttpRequest.newBuilder(URI.create(base + "/v1/ops")).GET();
        old.forEach(stale::header);
        HttpResponse<String> skew = http.send(stale.build(), HttpResponse.BodyHandlers.ofString());
        assertThat(skew.statusCode()).isEqualTo(401);
        assertThat(skew.body()).contains("\"auth_clock_skew\"");
    }
}
