package net.rdlultra.ops.internal;

import net.rdlultra.shared.json.Json;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;
import tools.jackson.databind.JsonNode;

import java.io.IOException;
import java.io.InputStream;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.net.http.HttpTimeoutException;
import java.nio.charset.StandardCharsets;
import java.security.SecureRandom;
import java.time.Clock;
import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.regex.Pattern;

/**
 * Signed HTTP client for the host agent (docs/spec/agent-protocol.md). Every request — GET, POST, long-poll, SSE,
 * download — carries a fresh signature (new nonce, current timestamp). Retries: idempotent GETs are retried on
 * transport errors (fresh signature each time); every request is retried once on {@code 401 auth_clock_skew}
 * (agent restarted after we signed: nothing was executed, protocol §8). POSTs carry an {@code Idempotency-Key}, so a
 * retried submission can never start a second job. Secrets (key, signature) are never logged.
 *
 * <p>Not configured ({@code app.ops.agent.base-url} or {@code app.ops.agent.hmac-key} empty or invalid): every call
 * throws {@link AgentException#notConfigured()} and {@link #configured()} is false — the panel shows
 * {@code agentConfigured:false} instead of failing (dev installations have no agent).
 */
@Component
class AgentClient {

    private static final Logger log = LoggerFactory.getLogger(AgentClient.class);
    /** Path segments the API ever puts into a URL (job ids, service names, backup ids). */
    static final Pattern SAFE_SEGMENT = Pattern.compile("^[A-Za-z0-9][A-Za-z0-9_.-]{0,99}$");

    private final String baseUrl;
    private final byte[] key;
    private final String configProblem;
    private final Clock clock;
    private final Duration requestTimeout;
    private final int getRetries;
    private final HttpClient http;
    private final SecureRandom random = new SecureRandom();

    AgentClient(@Value("${app.ops.agent.base-url:}") String baseUrl,
                @Value("${app.ops.agent.hmac-key:}") String hmacKey,
                @Value("${app.ops.agent.connect-timeout:PT3S}") Duration connectTimeout,
                @Value("${app.ops.agent.request-timeout:PT20S}") Duration requestTimeout,
                @Value("${app.ops.agent.get-retries:2}") int getRetries,
                Clock clock) {
        this.clock = clock;
        this.requestTimeout = requestTimeout;
        this.getRetries = Math.max(0, getRetries);
        String base = normalise(baseUrl);
        byte[] k = null;
        String problem = null;
        if (base.isEmpty()) {
            problem = "base_url_missing";
        } else if (hmacKey == null || hmacKey.isBlank()) {
            problem = "key_missing";
        } else {
            try {
                k = AgentSigner.decodeKey(hmacKey);
            } catch (IllegalArgumentException e) {
                problem = "key_invalid";
                log.warn("Host agent key unusable: {}", e.getMessage()); // message never contains key material
            }
        }
        this.baseUrl = base;
        this.key = k;
        this.configProblem = problem;
        this.http = HttpClient.newBuilder().version(HttpClient.Version.HTTP_1_1).connectTimeout(connectTimeout)
                .followRedirects(HttpClient.Redirect.NEVER).build();
        if (problem == null) {
            log.info("Host agent configured at {} (key id {})", base, AgentSigner.keyId(k));
        }
    }

    /** Strips a trailing slash and a trailing {@code /v1} (ULTRA_AGENT_URL is {@code http://ultra-agent:7701}). */
    static String normalise(String url) {
        String s = url == null ? "" : url.strip();
        while (s.endsWith("/")) {
            s = s.substring(0, s.length() - 1);
        }
        if (s.endsWith("/v1")) {
            s = s.substring(0, s.length() - 3);
        }
        return s;
    }

    boolean configured() {
        return configProblem == null;
    }

    /** {@code base_url_missing}, {@code key_missing}, {@code key_invalid} or null. */
    String configurationProblem() {
        return configProblem;
    }

    // ------------------------------------------------------------------ calls

    /** Signed GET returning JSON; retried on transport errors. */
    JsonNode get(String path, Map<String, String> query) {
        return get(path, query, requestTimeout, getRetries);
    }

    /** Signed GET with an explicit timeout (long-poll: wait + margin, no transport retry). */
    JsonNode get(String path, Map<String, String> query, Duration timeout, int retries) {
        HttpResponse<byte[]> r = execute("GET", path, query, null, null, "application/json", timeout, retries,
                HttpResponse.BodyHandlers.ofByteArray());
        return json(r);
    }

    /** Signed POST of a JSON body with an Idempotency-Key (never retried on transport errors). */
    Posted post(String path, Object body, String idempotencyKey) {
        byte[] bytes = Json.MAPPER.writeValueAsBytes(body);
        HttpResponse<byte[]> r = execute("POST", path, Map.of(), bytes, idempotencyKey, "application/json", requestTimeout, 0,
                HttpResponse.BodyHandlers.ofByteArray());
        return new Posted(r.statusCode(), json(r));
    }

    record Posted(int status, JsonNode body) {
        /** 202 = new job, 200 = idempotent replay of an existing job. */
        boolean created() {
            return status == 202;
        }
    }

    /**
     * Opens a signed streaming GET (SSE when {@code accept} is {@code text/event-stream}, or a file download).
     * The caller must close the returned stream. Non-2xx answers are read and thrown as {@link AgentException}.
     */
    HttpResponse<InputStream> open(String path, Map<String, String> query, String accept, String lastEventId) {
        Map<String, String> extra = lastEventId == null ? Map.of() : Map.of("Last-Event-ID", lastEventId);
        HttpResponse<InputStream> r = executeWithHeaders("GET", path, query, null, null, accept, null, 0,
                HttpResponse.BodyHandlers.ofInputStream(), extra);
        if (r.statusCode() / 100 != 2) {
            byte[] body;
            try (InputStream in = r.body()) {
                body = in.readNBytes(64 * 1024);
            } catch (IOException e) {
                body = new byte[0];
            }
            throw problem(r.statusCode(), body);
        }
        return r;
    }

    // ------------------------------------------------------------------ transport

    private <T> HttpResponse<T> execute(String method, String path, Map<String, String> query, byte[] body,
                                        String idempotencyKey, String accept, Duration timeout, int retries,
                                        HttpResponse.BodyHandler<T> handler) {
        HttpResponse<T> r = executeWithHeaders(method, path, query, body, idempotencyKey, accept, timeout, retries, handler,
                Map.of());
        if (r.statusCode() / 100 != 2) {
            byte[] raw = r.body() instanceof byte[] b ? b : new byte[0];
            throw problem(r.statusCode(), raw);
        }
        return r;
    }

    private <T> HttpResponse<T> executeWithHeaders(String method, String path, Map<String, String> query, byte[] body,
                                                   String idempotencyKey, String accept, Duration timeout, int retries,
                                                   HttpResponse.BodyHandler<T> handler, Map<String, String> extraHeaders) {
        if (!configured()) {
            throw AgentException.notConfigured();
        }
        String rawQuery = encodeQuery(query);
        URI uri = URI.create(baseUrl + path + (rawQuery.isEmpty() ? "" : "?" + rawQuery));
        boolean skewRetried = false;
        int attempt = 0;
        while (true) {
            HttpRequest.Builder b = HttpRequest.newBuilder(uri);
            if (timeout != null) {
                b.timeout(timeout);
            }
            byte[] payload = body == null ? new byte[0] : body;
            long ts = clock.instant().getEpochSecond();
            String nonce = AgentSigner.newNonce(random);
            AgentSigner.headers(key, method, uri.getRawPath(), uri.getRawQuery(), payload, ts, nonce).forEach(b::header);
            b.header("Accept", accept);
            extraHeaders.forEach(b::header);
            if (idempotencyKey != null) {
                b.header("Idempotency-Key", idempotencyKey);
            }
            if (body != null) {
                b.header("Content-Type", "application/json");
                b.method(method, HttpRequest.BodyPublishers.ofByteArray(payload));
            } else {
                b.method(method, HttpRequest.BodyPublishers.noBody());
            }
            HttpResponse<T> r;
            try {
                r = http.send(b.build(), handler);
            } catch (HttpTimeoutException e) {
                log.warn("Host agent timeout: {} {}", method, path);
                throw AgentException.timeout();
            } catch (IOException e) {
                if ("GET".equals(method) && attempt < retries) {
                    attempt++;
                    log.info("Host agent transport error on {} {} ({}); retry {}", method, path, e.getClass().getSimpleName(), attempt);
                    continue;
                }
                log.warn("Host agent unreachable: {} {} ({})", method, path, e.getClass().getSimpleName());
                throw AgentException.unreachable("The host agent could not be reached");
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                throw AgentException.unreachable("Interrupted");
            }
            if (r.statusCode() == 401 && !skewRetried && isClockSkew(r)) {
                skewRetried = true; // rejected before anything ran (agent restart / skew): re-sign once
                log.info("Host agent answered auth_clock_skew on {} {}; re-signing once", method, path);
                continue;
            }
            if (r.statusCode() / 100 != 2) {
                log.info("Host agent answered {} on {} {}", r.statusCode(), method, path);
            }
            return r;
        }
    }

    private static boolean isClockSkew(HttpResponse<?> r) {
        if (r.body() instanceof byte[] b) {
            return new String(b, StandardCharsets.UTF_8).contains("\"auth_clock_skew\"");
        }
        if (r.body() instanceof InputStream) {
            return false; // streams: not retried (the caller re-opens with a fresh signature)
        }
        return false;
    }

    /** Builds the raw query from API-controlled values (ids, integers), RFC 3986-encoded. */
    static String encodeQuery(Map<String, String> query) {
        if (query == null || query.isEmpty()) {
            return "";
        }
        StringBuilder q = new StringBuilder();
        new LinkedHashMap<>(query).forEach((k, v) -> {
            if (v == null) {
                return;
            }
            if (!q.isEmpty()) {
                q.append('&');
            }
            q.append(AgentSigner.rfc3986(k.getBytes(StandardCharsets.UTF_8))).append('=')
                    .append(AgentSigner.rfc3986(v.getBytes(StandardCharsets.UTF_8)));
        });
        return q.toString();
    }

    /** A path segment taken from a request (job id, service, backup id) — validated, never escaped into something else. */
    static String segment(String s) {
        if (s == null || !SAFE_SEGMENT.matcher(s).matches()) {
            throw new net.rdlultra.shared.domain.DomainException.Invalid("invalid_identifier", "Invalid identifier");
        }
        return s;
    }

    private static JsonNode json(HttpResponse<byte[]> r) {
        byte[] b = r.body();
        if (b == null || b.length == 0) {
            return Json.MAPPER.createObjectNode();
        }
        try {
            return Json.MAPPER.readTree(b);
        } catch (RuntimeException e) {
            throw AgentException.badResponse("The host agent answered with invalid JSON");
        }
    }

    @SuppressWarnings("unchecked")
    static AgentException problem(int status, byte[] body) {
        Map<String, Object> m = null;
        try {
            if (body != null && body.length > 0) {
                m = Json.read(new String(body, StandardCharsets.UTF_8), Map.class);
            }
        } catch (RuntimeException ignored) {
            // not a problem document
        }
        if (m == null) {
            return new AgentException(status, "agent_error", "Host agent answered HTTP " + status, true, null);
        }
        Object code = m.get("code");
        Object detail = m.getOrDefault("detail", m.get("title"));
        return new AgentException(status, code == null ? "agent_error" : code.toString(),
                detail == null ? "Host agent answered HTTP " + status : detail.toString(), true, m);
    }
}
