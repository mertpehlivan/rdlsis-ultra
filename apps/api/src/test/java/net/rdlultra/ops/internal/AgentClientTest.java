package net.rdlultra.ops.internal;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import java.io.IOException;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Clock;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Base64;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * AgentClient against an embedded server that verifies signatures with an independent implementation of
 * agent-protocol §2 (simple queries): retries, Idempotency-Key, problem mapping, configuration states.
 */
class AgentClientTest {

    static final byte[] KEY = AgentSignerTest.referenceKey();
    static final String KEY_B64 = Base64.getEncoder().encodeToString(KEY);

    HttpServer server;
    final List<Map<String, String>> seen = new CopyOnWriteArrayList<>();
    final AtomicInteger skewAnswers = new AtomicInteger();
    volatile String problemCode;

    @BeforeEach
    void start() throws IOException {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/", this::handle);
        server.start();
    }

    @AfterEach
    void stop() {
        server.stop(0);
    }

    AgentClient client() {
        return new AgentClient("http://127.0.0.1:" + server.getAddress().getPort() + "/v1/", KEY_B64, Duration.ofSeconds(2),
                Duration.ofSeconds(5), 2, Clock.systemUTC());
    }

    void handle(HttpExchange ex) throws IOException {
        byte[] body = ex.getRequestBody().readAllBytes();
        String path = ex.getRequestURI().getRawPath();
        String query = ex.getRequestURI().getRawQuery();
        String ts = ex.getRequestHeaders().getFirst("X-Ultra-Timestamp");
        String nonce = ex.getRequestHeaders().getFirst("X-Ultra-Nonce");
        String sig = ex.getRequestHeaders().getFirst("X-Ultra-Signature");
        String kid = ex.getRequestHeaders().getFirst("X-Ultra-Key-Id");
        String idem = ex.getRequestHeaders().getFirst("Idempotency-Key");
        seen.add(Map.of("method", ex.getRequestMethod(), "path", path, "nonce", String.valueOf(nonce),
                "idem", String.valueOf(idem), "ctype", String.valueOf(ex.getRequestHeaders().getFirst("Content-Type"))));
        boolean ok = "k-630dcd2966c43366".equals(kid) && ts != null && nonce != null && sig != null
                && Math.abs(System.currentTimeMillis() / 1000 - Long.parseLong(ts)) <= 60
                && sig.equals(expected(ex.getRequestMethod(), path, query, body, ts, nonce));
        if (!ok) {
            send(ex, 401, "{\"code\":\"auth_bad_signature\",\"status\":401}");
            return;
        }
        if (path.equals("/v1/skew") && skewAnswers.getAndIncrement() == 0) {
            send(ex, 401, "{\"code\":\"auth_clock_skew\",\"status\":401,\"detail\":\"request signed before the agent started\"}");
            return;
        }
        if (problemCode != null) {
            send(ex, 409, "{\"type\":\"https://rdlultra.net/problems/lock_held\",\"code\":\"" + problemCode + "\",\"status\":409,"
                    + "\"detail\":\"backup.run holds the operations lock\",\"lock\":{\"jobId\":\"j-1\",\"type\":\"backup.run\","
                    + "\"stale\":false},\"secretInternal\":\"never passed\"}");
            return;
        }
        send(ex, ex.getRequestMethod().equals("POST") ? 202 : 200, "{\"ok\":true,\"query\":\"" + (query == null ? "" : query) + "\"}");
    }

    /** Independent string-to-sign: queries here are already in canonical encoding, so only sorting is needed. */
    static String expected(String method, String path, String query, byte[] body, String ts, String nonce) {
        try {
            List<String> pairs = new ArrayList<>(query == null || query.isEmpty() ? List.of() : Arrays.asList(query.split("&")));
            pairs.sort(null);
            String sts = String.join("\n", "ULTRA-HMAC-SHA256", ts, nonce, method, path, String.join("&", pairs),
                    HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(body)));
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(KEY, "HmacSHA256"));
            return "v1=" + HexFormat.of().formatHex(mac.doFinal(sts.getBytes(StandardCharsets.UTF_8)));
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    static void send(HttpExchange ex, int code, String body) throws IOException {
        byte[] b = body.getBytes(StandardCharsets.UTF_8);
        ex.getResponseHeaders().add("Content-Type", code >= 400 ? "application/problem+json" : "application/json");
        ex.sendResponseHeaders(code, b.length);
        try (OutputStream os = ex.getResponseBody()) {
            os.write(b);
        }
    }

    @Test
    void signedGetWithSortedQuery() {
        JsonNode r = client().get("/v1/jobs", Map.of("type", "backup.run", "limit", "5"));
        assertThat(r.path("ok").asBoolean()).isTrue();
        assertThat(seen).hasSize(1);
        assertThat(seen.getFirst()).containsEntry("idem", "null");
    }

    @Test
    void postCarriesIdempotencyKeyAndJson() {
        AgentClient.Posted p = client().post("/v1/jobs", Map.of("type", "backup.run", "params", Map.of(),
                "requestedBy", "user:1", "reason", "nightly test"), "0193a1b2-c3d4-7e5f-8a9b-0c1d2e3f4a5b");
        assertThat(p.created()).isTrue();
        assertThat(seen.getFirst()).containsEntry("idem", "0193a1b2-c3d4-7e5f-8a9b-0c1d2e3f4a5b")
                .containsEntry("ctype", "application/json");
    }

    @Test
    void clockSkewIsResignedOnceWithAFreshNonce() {
        assertThat(client().post("/v1/skew", Map.of(), "k1").status()).isEqualTo(202);
        assertThat(seen).hasSize(2);
        assertThat(seen.get(0).get("nonce")).isNotEqualTo(seen.get(1).get("nonce"));
        assertThat(seen.get(0).get("idem")).isEqualTo(seen.get(1).get("idem")).isEqualTo("k1");
    }

    @Test
    void agentProblemsKeepTheirCodeAndAllowedExtensions() {
        problemCode = "lock_held";
        assertThatThrownBy(() -> client().post("/v1/jobs", Map.of("type", "backup.run"), "k2"))
                .isInstanceOfSatisfying(AgentException.class, e -> {
                    assertThat(e.apiStatus()).isEqualTo(409);
                    assertThat(e.apiCode()).isEqualTo("lock_held");
                    assertThat(e.extensions()).containsKey("lock").doesNotContainKey("secretInternal");
                });
    }

    @Test
    void wrongKeyBecomesAgentAuthFailed() {
        AgentClient wrong = new AgentClient("http://127.0.0.1:" + server.getAddress().getPort(),
                Base64.getEncoder().encodeToString(new byte[32]), Duration.ofSeconds(2), Duration.ofSeconds(5), 0,
                Clock.systemUTC());
        assertThatThrownBy(() -> wrong.get("/v1/status", Map.of())).isInstanceOfSatisfying(AgentException.class, e -> {
            assertThat(e.apiStatus()).isEqualTo(502);
            assertThat(e.apiCode()).isEqualTo("agent_auth_failed");
        });
    }

    @Test
    void unreachableAndNotConfigured() {
        int port = server.getAddress().getPort();
        server.stop(0);
        AgentClient c = new AgentClient("http://127.0.0.1:" + port, KEY_B64, Duration.ofMillis(500), Duration.ofSeconds(2), 1,
                Clock.systemUTC());
        assertThatThrownBy(() -> c.get("/v1/status", Map.of())).isInstanceOfSatisfying(AgentException.class,
                e -> assertThat(e.apiCode()).isEqualTo("agent_unreachable"));

        AgentClient none = new AgentClient("", KEY_B64, Duration.ofSeconds(1), Duration.ofSeconds(1), 0, Clock.systemUTC());
        assertThat(none.configured()).isFalse();
        assertThat(none.configurationProblem()).isEqualTo("base_url_missing");
        assertThatThrownBy(() -> none.get("/v1/status", Map.of())).isInstanceOfSatisfying(AgentException.class,
                e -> assertThat(e.apiCode()).isEqualTo("agent_not_configured"));
        assertThat(new AgentClient("http://ultra-agent:7701", "", Duration.ofSeconds(1), Duration.ofSeconds(1), 0,
                Clock.systemUTC()).configurationProblem()).isEqualTo("key_missing");
        assertThat(new AgentClient("http://ultra-agent:7701", "c2hvcnQ=", Duration.ofSeconds(1), Duration.ofSeconds(1), 0,
                Clock.systemUTC()).configurationProblem()).isEqualTo("key_invalid");
        assertThat(AgentClient.normalise("http://ultra-agent:7701/v1/")).isEqualTo("http://ultra-agent:7701");
    }

    @Test
    void pathSegmentsAreValidated() {
        assertThat(AgentClient.segment("j-20261105T143000Z-1a2b3c4d")).isEqualTo("j-20261105T143000Z-1a2b3c4d");
        assertThatThrownBy(() -> AgentClient.segment("../lock/break")).hasFieldOrPropertyWithValue("code", "invalid_identifier");
        assertThatThrownBy(() -> AgentClient.segment("a%2Fb")).hasFieldOrPropertyWithValue("code", "invalid_identifier");
    }
}
