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
 *
 * <p>Key rotation (O6, agent-protocol §2): with {@code app.ops.agent.key-dir} (production: the config tree
 * {@code /run/secrets/ultra}) the key files {@code ULTRA_AGENT_HMAC_KEY} and {@code ULTRA_AGENT_HMAC_KEY_NEXT} are
 * re-read when they change. The next key, when present, signs; a {@code 401 auth_unknown_key} answer (the agent has
 * not loaded it yet) is retried once with the current key. No restart is needed.
 */
@Component
class AgentClient {

    private static final Logger log = LoggerFactory.getLogger(AgentClient.class);
    /** Path segments the API ever puts into a URL (job ids, service names, backup ids). */
    static final Pattern SAFE_SEGMENT = Pattern.compile("^[A-Za-z0-9][A-Za-z0-9_.-]{0,99}$");

    static final String KEY_FILE = "ULTRA_AGENT_HMAC_KEY";
    static final String NEXT_KEY_FILE = "ULTRA_AGENT_HMAC_KEY_NEXT";
    private static final long KEY_RELOAD_NANOS = Duration.ofSeconds(2).toNanos();

    /** Signing keys: current (always), next (during an agent key rotation); problem when unusable. */
    private record Keys(byte[] current, byte[] next, String problem, String stamp) {
    }

    private final String baseUrl;
    private final String fallbackKey;
    private final java.nio.file.Path keyDir;
    private volatile Keys keys;
    private volatile long keysCheckedAt;
    private final Clock clock;
    private final Duration requestTimeout;
    private final int getRetries;
    private final HttpClient http;
    private final SecureRandom random = new SecureRandom();

    /** Tests: a fixed key, no key files. */
    static AgentClient of(String baseUrl, String hmacKey, Duration connectTimeout, Duration requestTimeout, int getRetries,
                          Clock clock) {
        return new AgentClient(baseUrl, hmacKey, "", connectTimeout, requestTimeout, getRetries, clock);
    }

    AgentClient(@Value("${app.ops.agent.base-url:}") String baseUrl,
                @Value("${app.ops.agent.hmac-key:}") String hmacKey,
                @Value("${app.ops.agent.key-dir:}") String keyDir,
                @Value("${app.ops.agent.connect-timeout:PT3S}") Duration connectTimeout,
                @Value("${app.ops.agent.request-timeout:PT20S}") Duration requestTimeout,
                @Value("${app.ops.agent.get-retries:2}") int getRetries,
                Clock clock) {
        this.clock = clock;
        this.requestTimeout = requestTimeout;
        this.getRetries = Math.max(0, getRetries);
        this.baseUrl = normalise(baseUrl);
        this.fallbackKey = hmacKey == null ? "" : hmacKey;
        this.keyDir = keyDir == null || keyDir.isBlank() ? null : java.nio.file.Path.of(keyDir);
        this.keys = loadKeys();
        this.http = HttpClient.newBuilder().version(HttpClient.Version.HTTP_1_1).connectTimeout(connectTimeout)
                .followRedirects(HttpClient.Redirect.NEVER).build();
        Keys k = keys;
        if (configurationProblem() == null) {
            log.info("Host agent configured at {} (key id {}{})", baseUrl, AgentSigner.keyId(k.current()),
                    k.next() == null ? "" : ", signing with next key " + AgentSigner.keyId(k.next()));
        }
    }

    /** Current keys, re-read from the key directory when the files changed (at most every 2 s). */
    private Keys keys() {
        if (keyDir == null) {
            return keys;
        }
        long now = System.nanoTime();
        if (now - keysCheckedAt < KEY_RELOAD_NANOS) {
            return keys;
        }
        synchronized (this) {
            if (System.nanoTime() - keysCheckedAt >= KEY_RELOAD_NANOS) {
                keysCheckedAt = System.nanoTime();
                if (!keyStamp().equals(keys.stamp())) {
                    Keys fresh = loadKeys();
                    if (fresh.problem() == null) {
                        Keys old = keys;
                        if (old.current() == null || !java.util.Arrays.equals(old.current(), fresh.current())
                                || !java.util.Arrays.equals(old.next(), fresh.next())) {
                            log.info("Host agent key files changed: key id {}{}", AgentSigner.keyId(fresh.current()),
                                    fresh.next() == null ? "" : ", signing with next key " + AgentSigner.keyId(fresh.next()));
                        }
                        keys = fresh;
                    } else if (keys.problem() != null) {
                        keys = fresh;
                    } else {
                        log.warn("Host agent key files unusable ({}); keeping the previous key", fresh.problem());
                    }
                }
            }
            return keys;
        }
    }

    private String keyStamp() {
        StringBuilder sb = new StringBuilder();
        for (String f : java.util.List.of(KEY_FILE, NEXT_KEY_FILE)) {
            try {
                java.nio.file.attribute.BasicFileAttributes a = java.nio.file.Files.readAttributes(keyDir.resolve(f),
                        java.nio.file.attribute.BasicFileAttributes.class);
                sb.append(a.lastModifiedTime().toMillis()).append(':').append(a.size()).append(':').append(a.fileKey()).append(';');
            } catch (IOException e) {
                sb.append("-;");
            }
        }
        return sb.toString();
    }

    private Keys loadKeys() {
        String stamp = keyDir == null ? "" : keyStamp();
        String cur = keyDir == null ? null : readKeyFile(KEY_FILE);
        if (cur == null) {
            cur = fallbackKey;
        }
        if (cur == null || cur.isBlank()) {
            return new Keys(null, null, "key_missing", stamp);
        }
        byte[] current;
        try {
            current = AgentSigner.decodeKey(cur);
        } catch (IllegalArgumentException e) {
            log.warn("Host agent key unusable: {}", e.getMessage()); // message never contains key material
            return new Keys(null, null, "key_invalid", stamp);
        }
        byte[] next = null;
        String n = keyDir == null ? null : readKeyFile(NEXT_KEY_FILE);
        if (n != null && !n.isBlank()) {
            try {
                next = AgentSigner.decodeKey(n);
            } catch (IllegalArgumentException e) {
                log.warn("Next host agent key unusable ({}); signing with the current key", e.getMessage());
            }
        }
        return new Keys(current, next, null, stamp);
    }

    private String readKeyFile(String name) {
        try {
            return java.nio.file.Files.readString(keyDir.resolve(name), StandardCharsets.UTF_8).strip();
        } catch (IOException e) {
            return null;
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
        return configurationProblem() == null;
    }

    /** {@code base_url_missing}, {@code key_missing}, {@code key_invalid} or null. */
    String configurationProblem() {
        return baseUrl.isEmpty() ? "base_url_missing" : keys().problem();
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

    /**
     * Signed POST of a synchronous query (config.render: throw-away validation containers run inside the call), with
     * its own timeout and no Idempotency-Key; never retried.
     */
    JsonNode postQuery(String path, Object body, Duration timeout) {
        byte[] bytes = Json.MAPPER.writeValueAsBytes(body);
        HttpResponse<byte[]> r = execute("POST", path, Map.of(), bytes, null, "application/json", timeout, 0,
                HttpResponse.BodyHandlers.ofByteArray());
        return json(r);
    }

    /**
     * Signed call with a raw body (import upload chunks: {@code PUT application/octet-stream}; {@code DELETE} without
     * body); never retried, answers JSON.
     */
    JsonNode send(String method, String path, Map<String, String> query, byte[] body, String contentType, Duration timeout) {
        HttpResponse<byte[]> r = executeWithHeaders(method, path, query, body, null, "application/json", timeout, 0,
                HttpResponse.BodyHandlers.ofByteArray(), contentType == null ? Map.of() : Map.of("Content-Type", contentType));
        if (r.statusCode() / 100 != 2) {
            throw problem(r.statusCode(), r.body());
        }
        return json(r);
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
        boolean keyRetried = false;
        Keys ks = keys();
        int attempt = 0;
        while (true) {
            HttpRequest.Builder b = HttpRequest.newBuilder(uri);
            if (timeout != null) {
                b.timeout(timeout);
            }
            byte[] payload = body == null ? new byte[0] : body;
            long ts = clock.instant().getEpochSecond();
            String nonce = AgentSigner.newNonce(random);
            byte[] signing = ks.next() != null && !keyRetried ? ks.next() : ks.current();
            AgentSigner.headers(signing, method, uri.getRawPath(), uri.getRawQuery(), payload, ts, nonce).forEach(b::header);
            b.header("Accept", accept);
            extraHeaders.forEach((k, v) -> {
                if (!"Content-Type".equals(k)) {
                    b.header(k, v);
                }
            });
            if (idempotencyKey != null) {
                b.header("Idempotency-Key", idempotencyKey);
            }
            if (body != null) {
                b.header("Content-Type", extraHeaders.getOrDefault("Content-Type", "application/json"));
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
            if (r.statusCode() == 401 && !keyRetried && ks.next() != null && hasCode(r, "auth_unknown_key")) {
                keyRetried = true; // the agent has not loaded the next key yet: sign with the current one
                log.info("Host agent does not know the next key yet on {} {}; re-signing with the current key", method, path);
                continue;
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
        return hasCode(r, "auth_clock_skew");
    }

    private static boolean hasCode(HttpResponse<?> r, String code) {
        if (r.body() instanceof byte[] b) {
            return new String(b, StandardCharsets.UTF_8).contains("\"" + code + "\"");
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
