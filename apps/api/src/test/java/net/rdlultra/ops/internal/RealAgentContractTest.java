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
        return new AgentClient(base, Base64.getEncoder().encodeToString(key), Duration.ofSeconds(3), Duration.ofSeconds(20),
                0, Clock.systemUTC());
    }

    @Test
    void signedQueriesAndCatalogue() {
        AgentClient c = client(KEY);
        JsonNode ops = c.get("/v1/ops", Map.of());
        assertThat(ops.path("operations").isArray()).isTrue();
        boolean restoreLater = false;
        boolean kekFourEyes = false;
        for (JsonNode o : ops.path("operations")) {
            if (o.path("type").asString().equals("backup.restore")) {
                restoreLater = !o.path("implemented").asBoolean() && o.path("phase").asString().equals("O4")
                        && o.path("fourEyes").asBoolean();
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
            });
        }
        assertThat(restoreLater).isTrue();
        assertThat(kekFourEyes).isTrue();
        JsonNode st = c.get("/v1/status", Map.of());
        assertThat(st.path("agent").path("version").asString()).isEqualTo("0.2.0-test");
        assertThat(c.get("/v1/jobs", Map.of("limit", "5", "type", "backup.run")).path("jobs").isArray()).isTrue();
        JsonNode hb = c.get("/v1/heartbeat/preview", Map.of());
        assertThat(HeartbeatSchema.violations(hb.get("payload"))).isEmpty();
    }

    @Test
    void problemsMapToTheApiVocabulary() {
        AgentClient c = client(KEY);
        // four-eyes op before its phase: 501 with operation + phase (the UI shows "coming in O4")
        assertThatThrownBy(() -> c.post("/v1/jobs", Map.of("type", "backup.restore", "params", Map.of("backup", "latest"),
                "requestedBy", "user:test", "reason", "contract test", "approvedBy", "user:other", "approvalMode", "four-eyes"),
                "contract-1")).isInstanceOfSatisfying(AgentException.class, e -> {
                    assertThat(e.apiStatus()).isEqualTo(501);
                    assertThat(e.apiCode()).isEqualTo("not_implemented");
                    assertThat(e.extensions()).containsEntry("phase", "O4");
                });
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
