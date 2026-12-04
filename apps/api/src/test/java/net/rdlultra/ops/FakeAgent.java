package net.rdlultra.ops;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import net.rdlultra.shared.json.Json;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import java.io.IOException;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Base64;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * In-process stand-in for ultra-agent speaking agent-protocol v1: verifies every request's signature with its own
 * implementation of §2 (key id, ±60 s window, nonce format, HMAC, replay cache) and serves the O1 endpoints with
 * canned, redacted data. Jobs are kept in memory; tests move them to a terminal state with {@link #finish}.
 */
final class FakeAgent {

    static final byte[] KEY = new byte[32];
    static {
        for (int i = 0; i < KEY.length; i++) {
            KEY[i] = (byte) (i + 100);
        }
    }
    static final String KEY_B64 = Base64.getEncoder().encodeToString(KEY);
    static final Set<String> IMPLEMENTED = Set.of("service.restart", "maintenance.on", "maintenance.off", "backup.run",
            "backup.verify", "diag.bundle");
    static final Map<String, String> PHASE = Map.of("backup.restore", "O4", "update.rollback", "O5", "secret.rotate", "O6");
    static final byte[] ZIP = {'P', 'K', 3, 4, 'f', 'a', 'k', 'e'};

    record Call(String method, String path, String query, Map<String, String> headers, String body, int status) {
    }

    final HttpServer server;
    final List<Call> calls = new CopyOnWriteArrayList<>();
    final Set<String> nonces = ConcurrentHashMap.newKeySet();
    final Map<String, Map<String, Object>> jobs = new ConcurrentHashMap<>();
    final Map<String, String> byIdempotencyKey = new ConcurrentHashMap<>();
    final AtomicInteger seq = new AtomicInteger();
    volatile boolean lockHeld;
    /** Requester of the job holding the lock (lock_held problem). */
    volatile String lockHolder = "cli:root";
    final String keyId;

    FakeAgent() throws IOException {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.setExecutor(Executors.newCachedThreadPool());
        server.createContext("/v1/", this::handle);
        keyId = "k-" + HexFormat.of().formatHex(sha256(KEY)).substring(0, 16);
        server.start();
    }

    String baseUrl() {
        return "http://127.0.0.1:" + server.getAddress().getPort();
    }

    List<Call> calls(String method, String pathPrefix) {
        return calls.stream().filter(c -> c.method().equals(method) && c.path().startsWith(pathPrefix)).toList();
    }

    /** Moves an agent job to a terminal state. */
    void finish(String agentJobId, String state, String errorCode) {
        Map<String, Object> j = jobs.get(agentJobId);
        j.put("state", state);
        j.put("finishedAt", Instant.now().toString());
        if (errorCode != null) {
            j.put("error", Map.of("code", errorCode, "detail", "step failed: see log ([REDACTED])"));
        }
        if ("SUCCEEDED".equals(state) && "diag.bundle".equals(j.get("type"))) {
            j.put("artifact", Map.of("name", "diag-" + agentJobId + ".zip", "size", ZIP.length, "sha256",
                    HexFormat.of().formatHex(sha256(ZIP))));
        }
    }

    // ------------------------------------------------------------------ handler

    private void handle(HttpExchange ex) throws IOException {
        byte[] body = ex.getRequestBody().readAllBytes();
        String method = ex.getRequestMethod();
        String path = ex.getRequestURI().getRawPath();
        String query = ex.getRequestURI().getRawQuery();
        Map<String, String> h = new LinkedHashMap<>();
        for (String name : List.of("X-Ultra-Key-Id", "X-Ultra-Timestamp", "X-Ultra-Nonce", "X-Ultra-Signature",
                "Idempotency-Key", "Accept", "Last-Event-ID")) {
            String v = ex.getRequestHeaders().getFirst(name);
            if (v != null) {
                h.put(name, v);
            }
        }
        String auth = verify(method, path, query, body, h);
        if (auth != null) {
            record(method, path, query, h, body, 401);
            problem(ex, 401, auth, "Request not authenticated", Map.of());
            return;
        }
        int status = route(ex, method, path, query == null ? "" : query, body, h);
        record(method, path, query, h, body, status);
    }

    private void record(String method, String path, String query, Map<String, String> h, byte[] body, int status) {
        calls.add(new Call(method, path, query, h, new String(body, StandardCharsets.UTF_8), status));
    }

    /** agent-protocol §2 verification order; null = authenticated. */
    private String verify(String method, String path, String query, byte[] body, Map<String, String> h) {
        String kid = h.get("X-Ultra-Key-Id"), ts = h.get("X-Ultra-Timestamp"), nonce = h.get("X-Ultra-Nonce"),
                sig = h.get("X-Ultra-Signature");
        if (kid == null || ts == null || nonce == null || sig == null) {
            return "auth_missing";
        }
        if (!kid.equals(keyId)) {
            return "auth_unknown_key";
        }
        long t;
        try {
            t = Long.parseLong(ts);
        } catch (NumberFormatException e) {
            return "auth_clock_skew";
        }
        if (Math.abs(Instant.now().getEpochSecond() - t) > 60) {
            return "auth_clock_skew";
        }
        if (!nonce.matches("^[A-Za-z0-9_-]{22,64}$")) {
            return "auth_bad_nonce";
        }
        String sts = String.join("\n", "ULTRA-HMAC-SHA256", ts, nonce, method, path, canonical(query),
                HexFormat.of().formatHex(sha256(body)));
        if (!MessageDigest.isEqual(hmac(sts).getBytes(StandardCharsets.UTF_8), sig.getBytes(StandardCharsets.UTF_8))) {
            return "auth_bad_signature";
        }
        if (!nonces.add(kid + "/" + nonce)) {
            return "auth_replay";
        }
        return null;
    }

    /** Test-local canonical query (values the API sends are digits, ids and tokens). */
    private static String canonical(String query) {
        if (query == null || query.isEmpty()) {
            return "";
        }
        List<String> pairs = new ArrayList<>();
        for (String p : query.split("&")) {
            if (p.isEmpty()) {
                continue;
            }
            String[] kv = p.split("=", 2);
            String k = URLDecoder.decode(kv[0].replace("+", "%2B"), StandardCharsets.UTF_8);
            String v = kv.length > 1 ? URLDecoder.decode(kv[1].replace("+", "%2B"), StandardCharsets.UTF_8) : "";
            pairs.add(enc(k) + "=" + enc(v));
        }
        pairs.sort(null);
        return String.join("&", pairs);
    }

    private static String enc(String s) {
        StringBuilder b = new StringBuilder();
        for (byte x : s.getBytes(StandardCharsets.UTF_8)) {
            int c = x & 0xff;
            if (Character.isLetterOrDigit(c) && c < 128 || c == '-' || c == '.' || c == '_' || c == '~') {
                b.append((char) c);
            } else {
                b.append(String.format("%%%02X", c));
            }
        }
        return b.toString();
    }

    private static final Pattern JOB = Pattern.compile("^/v1/jobs/([^/]+)(/(logs|cancel|artifact))?$");
    private static final Pattern SVC_LOGS = Pattern.compile("^/v1/services/([^/]+)/logs$");

    @SuppressWarnings("unchecked")
    private int route(HttpExchange ex, String method, String path, String query, byte[] body, Map<String, String> h)
            throws IOException {
        boolean sse = String.valueOf(h.get("Accept")).contains("text/event-stream");
        if (method.equals("GET") && path.equals("/v1/status")) {
            return json(ex, 200, Map.of(
                    "agent", Map.of("version", "0.2.0", "startedAt", "2026-12-04T08:00:00Z", "uptimeSeconds", 3600),
                    "host", Map.of("os", "Ubuntu 24.04.1 LTS", "kernel", "6.8.0-45-generic", "dockerVersion", "29.2.1",
                            "cpus", 8, "memTotalBytes", 16777216000L),
                    "disk", Map.of("path", "/opt/rdlultra", "totalBytes", 1000, "freeBytes", 588, "usedPercent", 41.2),
                    "services", services(),
                    "maintenance", Map.of("enabled", false, "message", ""),
                    "backup", Map.of("latest", "20261204T023000Z", "latestAgeSeconds", 43200, "latestStatus", "valid",
                            "lastFailed", false, "walAgeSeconds", 120, "rpoOk", true),
                    "cert", Map.of("domain", "arastirma.example.edu.tr", "notAfter", "2027-02-03T00:00:00Z", "daysLeft", 61),
                    "release", Map.of("version", "0.2.0", "channel", "stable"),
                    "problems", List.of()));
        }
        if (method.equals("GET") && path.equals("/v1/services")) {
            return json(ex, 200, Map.of("services", services()));
        }
        if (method.equals("GET") && path.equals("/v1/ops")) {
            List<Map<String, Object>> ops = new ArrayList<>();
            for (String t : List.of("service.restart", "backup.run", "backup.verify", "diag.bundle", "maintenance.on",
                    "maintenance.off")) {
                ops.add(Map.of("type", t, "kind", "job", "destructive", !t.startsWith("backup.verify") && !t.startsWith("diag"),
                        "fourEyes", false, "implemented", true, "phase", "O1"));
            }
            PHASE.forEach((t, p) -> {
                Map<String, Object> o = new LinkedHashMap<>(Map.of("type", t, "kind", "job", "destructive", true,
                        "fourEyes", !t.equals("secret.rotate"), "implemented", false, "phase", p));
                if (t.equals("secret.rotate")) {
                    o.put("fourEyesWhen", "secret=kek");
                }
                ops.add(o);
            });
            return json(ex, 200, Map.of("operations", ops));
        }
        if (method.equals("GET") && path.equals("/v1/backups")) {
            return json(ex, 200, Map.of("latest", "20261204T023000Z",
                    "wal", Map.of("newest", "2026-12-04T13:58:00Z", "ageSeconds", 120, "segments", 812),
                    "backups", List.of(Map.of("id", "20261204T023000Z", "createdAt", "2026-12-04T02:30:00Z",
                            "sizeBytes", 123456789, "encryption", "age", "manifest", "present", "manifestAuthenticated", true,
                            "schemaVersion", "24", "status", "valid", "verifiedAt", "2026-12-04T02:41:00Z", "problems", List.of()))));
        }
        if (method.equals("GET") && path.equals("/v1/heartbeat/preview")) {
            Map<String, Object> payload = new LinkedHashMap<>();
            payload.put("schema", "rdlultra.heartbeat/v1");
            payload.put("installationId", "5b0f7c1e-1111-4222-8333-944455556666");
            payload.put("version", "0.2.0");
            payload.put("channel", "stable");
            payload.put("sentAt", "2026-12-04T03:00:00Z");
            payload.put("components", Map.of("api", "healthy", "web", "healthy", "postgres", "healthy", "valkey", "healthy",
                    "s3", "running", "caddy", "running", "agent", "healthy"));
            payload.put("certificate", Map.of("daysLeft", 61));
            payload.put("backup", Map.of("lastSuccessAgeHours", 12));
            payload.put("disk", Map.of("usedPercent", 41));
            return json(ex, 200, Map.of("enabled", true, "endpoint", "https://fleet.rdlultra.net/v1/heartbeat",
                    "payload", payload));
        }
        if (method.equals("POST") && path.equals("/v1/lock/break")) {
            return lockHeld ? problem(ex, 409, "lock_not_stale", "Conflict", Map.of())
                    : problem(ex, 404, "lock_not_held", "No lock is held", Map.of());
        }
        Matcher sl = SVC_LOGS.matcher(path);
        if (method.equals("GET") && sl.matches()) {
            String name = sl.group(1);
            if (services().stream().noneMatch(s -> s.get("name").equals(name))) {
                return problem(ex, 404, "not_found", "Not found", Map.of());
            }
            List<Map<String, Object>> lines = List.of(
                    Map.of("ts", "2026-12-04T13:00:00Z", "stream", "stdout", "line", "Started UltraApplication"),
                    Map.of("ts", "2026-12-04T13:00:01Z", "stream", "stdout", "line", "login ok for [EMAIL] password=[REDACTED]"));
            if (sse) {
                StringBuilder s = new StringBuilder();
                for (Map<String, Object> l : lines) {
                    s.append("event: log\ndata: ").append(Json.write(l)).append("\n\n");
                }
                s.append(": ping\n\n").append("event: end\ndata: {\"reason\":\"stream closed\"}\n\n");
                return stream(ex, s.toString());
            }
            return json(ex, 200, Map.of("service", name, "lines", lines));
        }
        if (method.equals("POST") && path.equals("/v1/jobs")) {
            Map<String, Object> req = Json.read(new String(body, StandardCharsets.UTF_8), Map.class);
            for (String k : req.keySet()) {
                if (!Set.of("type", "params", "requestedBy", "reason", "approvedBy", "approvalMode").contains(k)) {
                    return problem(ex, 400, "bad_request", "Bad request", Map.of());
                }
            }
            String type = (String) req.get("type");
            if (!IMPLEMENTED.contains(type)) {
                return problem(ex, 501, "not_implemented", "Operation not implemented yet",
                        Map.of("operation", type, "phase", PHASE.getOrDefault(type, "later")));
            }
            String idem = h.get("Idempotency-Key");
            if (idem != null && byIdempotencyKey.containsKey(idem)) {
                return json(ex, 200, jobs.get(byIdempotencyKey.get(idem)));
            }
            boolean destructive = !type.equals("backup.verify") && !type.equals("diag.bundle");
            if (destructive && lockHeld) {
                return problem(ex, 409, "lock_held", "Another destructive operation is running",
                        Map.of("lock", Map.of("jobId", "j-20261204T020000Z-00000000", "type", "backup.run",
                                        "acquiredAt", "2026-12-04T02:00:00Z", "heartbeatAt", "2026-12-04T02:16:10Z",
                                        "requestedBy", lockHolder, "stale", false),
                                "jobId", "j-20261204T020000Z-00000000", "operation", "backup.run",
                                "acquiredAt", "2026-12-04T02:00:00Z", "requestedBy", lockHolder));
            }
            String id = String.format("j-20261204T120000Z-%08x", seq.incrementAndGet());
            Map<String, Object> j = new ConcurrentHashMap<>();
            j.put("id", id);
            j.put("type", type);
            j.put("state", "RUNNING");
            j.put("destructive", destructive);
            j.put("params", req.getOrDefault("params", Map.of()));
            j.put("source", "panel");
            j.put("requestedBy", req.get("requestedBy"));
            j.put("reason", req.getOrDefault("reason", ""));
            if (req.get("approvedBy") != null) {
                j.put("approvedBy", req.get("approvedBy"));
                j.put("approvalMode", req.get("approvalMode"));
            }
            if (idem != null) {
                j.put("idempotencyKey", idem);
                byIdempotencyKey.put(idem, id);
            }
            j.put("createdAt", Instant.now().toString());
            j.put("startedAt", Instant.now().toString());
            j.put("steps", List.of(Map.of("name", "preflight", "status", "RUNNING", "startedAt", Instant.now().toString(),
                    "detail", "")));
            j.put("lastSeq", 2);
            jobs.put(id, j);
            ex.getResponseHeaders().add("Location", "/v1/jobs/" + id);
            return json(ex, 202, j);
        }
        if (method.equals("GET") && path.equals("/v1/jobs")) {
            return json(ex, 200, Map.of("jobs", new ArrayList<>(jobs.values())));
        }
        Matcher jm = JOB.matcher(path);
        if (jm.matches()) {
            Map<String, Object> j = jobs.get(jm.group(1));
            if (j == null) {
                return problem(ex, 404, "not_found", "Not found", Map.of());
            }
            String sub = jm.group(3);
            if (sub == null && method.equals("GET")) {
                return json(ex, 200, j);
            }
            if ("cancel".equals(sub) && method.equals("POST")) {
                if (Set.of("SUCCEEDED", "FAILED", "CANCELLED").contains(j.get("state"))) {
                    return problem(ex, 409, "job_terminal", "Conflict", Map.of());
                }
                Map<String, Object> req = Json.read(new String(body, StandardCharsets.UTF_8), Map.class);
                j.put("cancel", Map.of("requestedBy", req.get("requestedBy"), "reason", req.get("reason"),
                        "requestedAt", Instant.now().toString()));
                return json(ex, 202, j);
            }
            if ("logs".equals(sub) && method.equals("GET")) {
                List<Map<String, Object>> lines = List.of(
                        Map.of("seq", 1, "ts", "2026-12-04T12:00:00Z", "level", "info", "step", "preflight",
                                "msg", j.get("type") + " started by " + j.get("requestedBy") + " (panel)"),
                        Map.of("seq", 2, "ts", "2026-12-04T12:00:01Z", "level", "info", "step", "preflight",
                                "msg", "connecting with password=[REDACTED]"));
                boolean terminal = !Set.of("QUEUED", "RUNNING").contains(j.get("state"));
                if (sse) {
                    StringBuilder s = new StringBuilder();
                    long after = h.containsKey("Last-Event-ID") ? Long.parseLong(h.get("Last-Event-ID")) : 0;
                    for (Map<String, Object> l : lines) {
                        if (((Integer) l.get("seq")) > after) {
                            s.append("id: ").append(l.get("seq")).append("\nevent: log\ndata: ").append(Json.write(l)).append("\n\n");
                        }
                    }
                    s.append("event: state\ndata: ").append(Json.write(Map.of("id", j.get("id"), "state", j.get("state"))))
                            .append("\n\n");
                    s.append("event: end\ndata: {\"state\":\"").append(j.get("state")).append("\"}\n\n");
                    return stream(ex, s.toString());
                }
                long after = 0;
                for (String p : query.split("&")) {
                    if (p.startsWith("after=")) {
                        after = Long.parseLong(p.substring(6));
                    }
                }
                long a = after;
                List<Map<String, Object>> out = lines.stream().filter(l -> ((Integer) l.get("seq")) > a).toList();
                return json(ex, 200, Map.of("lines", out, "nextAfter", out.isEmpty() ? after : 2, "state", j.get("state"),
                        "terminal", terminal));
            }
            if ("artifact".equals(sub) && method.equals("GET")) {
                if (j.get("artifact") == null) {
                    return problem(ex, 404, "not_found", "Not found", Map.of());
                }
                ex.getResponseHeaders().add("Content-Type", "application/zip");
                ex.getResponseHeaders().add("Content-Disposition", "attachment; filename=\"diag.zip\"");
                ex.getResponseHeaders().add("X-Ultra-Artifact-Sha256", HexFormat.of().formatHex(sha256(ZIP)));
                ex.sendResponseHeaders(200, ZIP.length);
                try (OutputStream os = ex.getResponseBody()) {
                    os.write(ZIP);
                }
                return 200;
            }
        }
        return problem(ex, 404, "not_found", "no such endpoint", Map.of());
    }

    private static List<Map<String, Object>> services() {
        List<Map<String, Object>> out = new ArrayList<>();
        for (String n : List.of("api", "caddy", "postgres", "s3", "valkey", "web")) {
            out.add(Map.of("name", n, "container", "3f2a" + n, "image", "ghcr.io/rdlultra/" + n + "@sha256:00", "state", "running",
                    "health", "healthy", "restartCount", 0, "startedAt", "2026-12-04T08:00:00Z",
                    "restartable", Set.of("api", "web", "valkey", "caddy").contains(n)));
        }
        return out;
    }

    private static int json(HttpExchange ex, int status, Object body) throws IOException {
        byte[] b = Json.write(body).getBytes(StandardCharsets.UTF_8);
        ex.getResponseHeaders().add("Content-Type", "application/json");
        ex.sendResponseHeaders(status, b.length);
        try (OutputStream os = ex.getResponseBody()) {
            os.write(b);
        }
        return status;
    }

    private static int problem(HttpExchange ex, int status, String code, String title, Map<String, Object> ext)
            throws IOException {
        Map<String, Object> m = new LinkedHashMap<>(ext);
        m.put("type", "https://rdlultra.net/problems/" + code);
        m.put("title", title);
        m.put("status", status);
        m.put("code", code);
        m.put("detail", code + " (fake agent)");
        byte[] b = Json.write(m).getBytes(StandardCharsets.UTF_8);
        ex.getResponseHeaders().add("Content-Type", "application/problem+json");
        ex.sendResponseHeaders(status, b.length);
        try (OutputStream os = ex.getResponseBody()) {
            os.write(b);
        }
        return status;
    }

    private static int stream(HttpExchange ex, String events) throws IOException {
        ex.getResponseHeaders().add("Content-Type", "text/event-stream");
        ex.sendResponseHeaders(200, 0);
        try (OutputStream os = ex.getResponseBody()) {
            os.write(events.getBytes(StandardCharsets.UTF_8));
            os.flush();
        }
        return 200;
    }

    private static String hmac(String sts) {
        try {
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(KEY, "HmacSHA256"));
            return "v1=" + HexFormat.of().formatHex(mac.doFinal(sts.getBytes(StandardCharsets.UTF_8)));
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    static byte[] sha256(byte[] b) {
        try {
            return MessageDigest.getInstance("SHA-256").digest(b);
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }
}
