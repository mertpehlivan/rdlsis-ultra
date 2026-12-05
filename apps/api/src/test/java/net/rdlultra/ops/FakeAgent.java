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
            "backup.verify", "diag.bundle", "backup.restore", "backup.offsite", "update.run", "update.rollback", "config.apply",
            "secret.rotate", "hardening.audit", "migration.export", "import.source", "import.plan", "import.migrate",
            "import.cleanup");
    /** Operations the fake lists as not implemented (none since O6). */
    static final Map<String, String> PHASE = Map.of();
    /** The archive the fake streams for GET /v1/backups/{id}/archive. */
    static final byte[] TAR = "rdlultra-backup-20261204T023000Z/MANIFEST.sha256 (fake tar, still encrypted)".getBytes(StandardCharsets.UTF_8);
    static final byte[] ZIP = {'P', 'K', 3, 4, 'f', 'a', 'k', 'e'};

    record Call(String method, String path, String query, Map<String, String> headers, String body, int status) {
    }

    final HttpServer server;
    final List<Call> calls = new CopyOnWriteArrayList<>();
    final Set<String> nonces = ConcurrentHashMap.newKeySet();
    final Map<String, Map<String, Object>> jobs = new ConcurrentHashMap<>();
    final Map<String, String> byIdempotencyKey = new ConcurrentHashMap<>();
    final AtomicInteger seq = new AtomicInteger();
    /** "secrets" member of each job submission, by agent job id (never stored by the real agent). */
    final Map<String, Object> secrets = new ConcurrentHashMap<>();
    volatile boolean lockHeld;
    /** Body of GET /v1/hardening (O7 hardening.latest); tests replace it. */
    volatile Map<String, Object> hardening = Map.of("result", Map.of(), "leftovers", Map.of("keyCopies", List.of(),
            "secretSnapshots", List.of()));
    /** Body of GET /v1/migration (O7 migration.status). */
    volatile Map<String, Object> migration = Map.of("artifactTtlHours", 24);
    /** Body of GET /v1/updates (agent-protocol §5 update.check); tests replace it. */
    volatile Map<String, Object> updates = defaultUpdates();
    /** Problem GET /v1/updates answers instead (e.g. "unreachable" with 503); null = the view above. */
    volatile String updatesProblem;
    /** Requester of the job holding the lock (lock_held problem). */
    volatile String lockHolder = "cli:root";
    final String keyId;
    /** Installed settings (config.current); config.apply moves them when the test finishes the job SUCCEEDED. */
    volatile Map<String, Object> configSettings = defaultSettings();
    volatile int configVersion;
    volatile String configSource = "bootstrap";
    /** Hash config.current / config.render report; changes with every successful apply. */
    volatile String configSha = "a".repeat(64);
    /** O8: exact heartbeat payload the preview shows (agent canonical encoding) and the last attempt. */
    static final String HEARTBEAT_TEXT = "{\"schema\":\"rdlultra.heartbeat/v1\",\"installationId\":\"5b0f7c1e-1111-4222-8333-944455556666\","
            + "\"sentAt\":\"2026-12-05T03:00:00Z\",\"release\":{\"version\":\"0.2.0\",\"agentVersion\":\"0.2.0\",\"channel\":\"stable\","
            + "\"updatePending\":false},\"components\":{\"api\":\"healthy\",\"web\":\"healthy\",\"postgres\":\"healthy\","
            + "\"valkey\":\"healthy\",\"s3\":\"running\",\"caddy\":\"running\",\"agent\":\"healthy\"},"
            + "\"tls\":{\"mode\":\"acme\",\"certDaysLeft\":61},\"backup\":{\"lastSuccessAgeHours\":12,\"lastDrillAgeDays\":30,"
            + "\"offsiteConfigured\":true},\"disk\":{\"usedPercent\":41},\"settings\":{\"version\":3},"
            + "\"hardening\":{\"pass\":23,\"warn\":2,\"fail\":1},\"import\":{\"sessionOpen\":false}}";
    volatile String heartbeatPayloadText = HEARTBEAT_TEXT;
    volatile Map<String, Object> heartbeatLast = null;
    /** Problems config.render answers (empty = valid). */
    volatile List<Map<String, Object>> renderProblems = List.of();
    /** Body of GET /v1/certs (agent-protocol §5.6 cert.status); tests replace it. */
    volatile Map<String, Object> certStatus = certStatus("custom", 61, false);
    /** Body of GET /v1/secrets (§5.7 secret.status). */
    volatile Map<String, Object> secretStatus = Map.of("kek", Map.of("currentKid", "0a1b2c3d", "history", List.of()),
            "agentKey", Map.of("currentId", "k-0123456789abcdef"), "db", Map.of());
    /** Bodies of POST /v1/secrets/kek/report. */
    final List<Map<String, Object>> kekReports = new CopyOnWriteArrayList<>();

    static Map<String, Object> certStatus(String mode, int daysLeft, boolean stuck) {
        Instant notAfter = Instant.now().plusSeconds(daysLeft * 86400L + 3600);
        Map<String, Object> leaf = new LinkedHashMap<>();
        leaf.put("sha256", String.format("%064x", 1000 + daysLeft));
        leaf.put("subject", "CN=arastirma.example.edu.tr");
        leaf.put("issuer", "CN=Uni Test CA");
        leaf.put("serial", "0a");
        leaf.put("notBefore", "2026-01-01T00:00:00Z");
        leaf.put("notAfter", notAfter.toString());
        leaf.put("daysLeft", daysLeft);
        leaf.put("sans", List.of("arastirma.example.edu.tr"));
        leaf.put("keyType", "ECDSA");
        leaf.put("keyBits", 256);
        leaf.put("chainLength", 2);
        leaf.put("selfSigned", false);
        Map<String, Object> target = new LinkedHashMap<>();
        target.put("name", "arastirma.example.edu.tr");
        target.put("kind", "domain");
        target.put("ok", true);
        target.put("error", "");
        target.put("leaf", leaf);
        target.put("chain", List.of(Map.of("subject", "CN=Uni Test CA", "issuer", "CN=Uni Test CA", "notAfter", "2036-01-01T00:00:00Z")));
        target.put("chainOk", true);
        target.put("chainDetail", "0 (ok)");
        target.put("nameOk", true);
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("checkedAt", Instant.now().toString());
        m.put("mode", mode);
        m.put("targets", List.of(target));
        m.put("installed", "custom".equals(mode) ? leaf : null);
        m.put("acme", Map.of("stuck", stuck, "detail", stuck ? "arastirma.example.edu.tr: " + daysLeft + " days left, renewal is overdue" : ""));
        return m;
    }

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

    static Map<String, Object> defaultSettings() {
        Map<String, Object> d = new LinkedHashMap<>();
        d.put("site", new LinkedHashMap<>(Map.of("domain", "", "additionalDomains", List.of(), "ipAccess", false)));
        d.put("tls", new LinkedHashMap<>(Map.of("mode", "internal", "acmeEmail", "", "acmeCa", "", "acmeDirectory", "",
                "acmeCaRoot", "", "trustedProxies", List.of())));
        d.put("proxy", new LinkedHashMap<>(Map.of("httpProxy", "", "noProxy", "")));
        d.put("backup", new LinkedHashMap<>(Map.of("time", "02:30", "retentionDays", 35)));
        d.put("resources", new LinkedHashMap<>(Map.of("api", Map.of("memory", "2g", "cpus", 2))));
        // O8: a fresh bootstrap records the heartbeat decision (K28 default on); tests remove it for a pre-O8 document
        d.put("fleet", new LinkedHashMap<>(Map.of("heartbeat", true)));
        return d;
    }

    /** Import dump uploads (O9): session → received bytes, announced size and sha256. */
    final Map<String, java.io.ByteArrayOutputStream> uploads = new ConcurrentHashMap<>();
    final Map<String, Long> uploadSize = new ConcurrentHashMap<>();
    /** Completed uploads: session → sha256 hex. */
    final Map<String, String> uploaded = new ConcurrentHashMap<>();

    @SuppressWarnings("unchecked")
    private int upload(HttpExchange ex, String method, String path, String query, byte[] body) throws IOException {
        if (method.equals("POST") && path.equals("/v1/import/uploads")) {
            Map<String, Object> req = Json.read(new String(body, StandardCharsets.UTF_8), Map.class);
            String session = (String) req.get("session");
            uploads.put(session, new java.io.ByteArrayOutputStream());
            uploadSize.put(session, ((Number) req.get("size")).longValue());
            return json(ex, 201, Map.of("session", session, "received", 0, "chunkMax", 786432));
        }
        Matcher m = Pattern.compile("^/v1/import/uploads/([0-9a-f-]{36})(/complete)?$").matcher(path);
        if (!m.matches()) {
            return problem(ex, 404, "not_found", "Not found", Map.of());
        }
        String session = m.group(1);
        java.io.ByteArrayOutputStream buf = uploads.get(session);
        if (method.equals("DELETE")) {
            uploads.remove(session);
            return json(ex, 200, Map.of("deleted", true));
        }
        if (buf == null) {
            return problem(ex, 404, "no_upload", "Not found", Map.of());
        }
        if (method.equals("PUT")) {
            long offset = Long.parseLong(query.replaceFirst("^offset=", ""));
            if (offset != buf.size()) {
                return problem(ex, 409, "offset_mismatch", "Conflict", Map.of("received", buf.size()));
            }
            if (body.length > 786432) {
                return problem(ex, 413, "chunk_too_large", "Too large", Map.of());
            }
            buf.write(body);
            return json(ex, 200, Map.of("received", buf.size()));
        }
        Map<String, Object> req = body.length == 0 ? Map.of() : Json.read(new String(body, StandardCharsets.UTF_8), Map.class);
        String sum = HexFormat.of().formatHex(sha256(buf.toByteArray()));
        if (buf.size() != uploadSize.get(session) || !sum.equals(req.get("sha256"))) {
            return problem(ex, 422, "checksum_mismatch", "Unprocessable", Map.of());
        }
        uploaded.put(session, sum);
        byte[] b = buf.toByteArray();
        String format = b.length >= 5 && new String(b, 0, 5, StandardCharsets.US_ASCII).equals("PGDMP") ? "custom" : "plain";
        return json(ex, 200, Map.of("format", format, "size", b.length, "sha256", sum));
    }

    /** Sets the result.json passthrough of a job before {@link #finish}. */
    void result(String agentJobId, Map<String, Object> result) {
        jobs.get(agentJobId).put("result", result);
    }

    /** Moves an agent job to a terminal state. */
    @SuppressWarnings("unchecked")
    void finish(String agentJobId, String state, String errorCode) {
        Map<String, Object> j = jobs.get(agentJobId);
        if ("config.apply".equals(j.get("type"))) {
            Map<String, Object> p = (Map<String, Object>) j.get("params");
            if ("SUCCEEDED".equals(state)) {
                configSettings = (Map<String, Object>) p.get("settings");
                configVersion = ((Number) p.get("settingsVersion")).intValue();
                configSource = "applied";
                configSha = String.format("%064x", configVersion);
                j.put("result", Map.of("settingsVersion", configVersion, "files", List.of("caddy/Caddyfile"),
                        "services", List.of("caddy"), "probes", List.of(), "durationSeconds", 12, "rolledBack", false));
            } else if ("ROLLED_BACK".equals(state)) {
                j.put("result", Map.of("rolledBack", true, "cause", "health_gate_failed",
                        "settingsVersion", p.get("settingsVersion"), "restoredVersion", configVersion));
            }
        }
        j.put("state", state);
        j.put("finishedAt", Instant.now().toString());
        if (errorCode != null) {
            j.put("error", Map.of("code", errorCode, "detail", "step failed: see log ([REDACTED])"));
        }
        if ("SUCCEEDED".equals(state) && ("diag.bundle".equals(j.get("type")) || "migration.export".equals(j.get("type")))) {
            j.put("artifact", Map.of("name", "diag-" + agentJobId + ".zip", "size", ZIP.length, "sha256",
                    HexFormat.of().formatHex(sha256(ZIP))));
        }
    }

    /** An installation on 0.2.0 with the patch release 0.2.1 verified and eligible; no rollback offered. */
    static Map<String, Object> defaultUpdates() {
        return updatesView(List.of(release("0.2.1", true, true)), Map.of("available", false), true);
    }

    static Map<String, Object> release(String version, boolean eligible, boolean patch) {
        Map<String, Object> r = new LinkedHashMap<>();
        r.put("version", version);
        r.put("channel", "stable");
        r.put("releasedAt", "2026-12-01T10:00:00Z");
        r.put("minFromVersion", "0.1.0");
        r.put("eligible", eligible);
        if (!eligible) {
            r.put("ineligibleReason", "version_window");
        }
        r.put("patch", patch);
        r.put("changelog", Map.of("tr", "Hata düzeltmeleri", "en", "Bug fixes", "az", "Xəta düzəlişləri"));
        r.put("migrationNotes", Map.of("tr", "", "en", "", "az", ""));
        r.put("images", Map.of("api", "ghcr.io/rdlultra/api@sha256:" + "a".repeat(64)));
        r.put("changed", List.of("api", "web"));
        r.put("signature", Map.of("verified", true, "tlogEntry", false));
        r.put("source", "online");
        return r;
    }

    static Map<String, Object> updatesView(List<Map<String, Object>> available, Map<String, Object> rollback, boolean checksOk) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("current", "0.2.0");
        m.put("channel", "stable");
        m.put("arch", "amd64");
        m.put("checkedAt", "2026-12-04T03:00:00Z");
        m.put("checkError", null);
        m.put("available", available);
        m.put("latest", available.isEmpty() ? null : available.getLast());
        m.put("offline", List.of());
        m.put("checks", List.of(Map.of("name", "last_backup", "ok", true, "detail", "20261204T023000Z valid"),
                Map.of("name", "disk", "ok", true), Map.of("name", "no_running_jobs", "ok", checksOk),
                Map.of("name", "docker", "ok", true)));
        m.put("lastUpdate", null);
        m.put("rollback", rollback);
        m.put("releasesUrl", "https://get.rdlultra.net");
        m.put("running", null);
        return m;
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
            ops.add(Map.of("type", "update.check", "kind", "query", "destructive", false, "fourEyes", false,
                    "implemented", true, "phase", "O5"));
            ops.add(Map.of("type", "update.run", "kind", "job", "destructive", true, "fourEyes", false,
                    "implemented", true, "phase", "O5"));
            ops.add(Map.of("type", "update.rollback", "kind", "job", "destructive", true, "fourEyes", true,
                    "implemented", true, "phase", "O5"));
            ops.add(Map.of("type", "config.current", "kind", "query", "destructive", false, "fourEyes", false,
                    "implemented", true, "phase", "O3"));
            ops.add(Map.of("type", "config.render", "kind", "query", "destructive", false, "fourEyes", false,
                    "implemented", true, "phase", "O3"));
            ops.add(Map.of("type", "config.apply", "kind", "job", "destructive", true, "fourEyes", false,
                    "implemented", true, "phase", "O3"));
            for (String q : List.of("cert.status", "cert.upload", "secret.status")) {
                ops.add(Map.of("type", q, "kind", "query", "destructive", false, "fourEyes", false, "implemented", true, "phase", "O6"));
            }
            ops.add(Map.of("type", "secret.rotate", "kind", "job", "destructive", true, "fourEyes", false,
                    "fourEyesWhen", "secret=kek", "implemented", true, "phase", "O6"));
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
        if (method.equals("GET") && path.equals("/v1/hardening")) {
            return json(ex, 200, hardening);
        }
        if (method.equals("GET") && path.equals("/v1/migration")) {
            return json(ex, 200, migration);
        }
        if (method.equals("GET") && path.equals("/v1/updates")) {
            if (updatesProblem != null) {
                return problem(ex, 503, updatesProblem, "Update check unavailable", Map.of());
            }
            return json(ex, 200, updates);
        }
        if (method.equals("GET") && path.equals("/v1/backups")) {
            return json(ex, 200, Map.of("latest", "20261204T023000Z",
                    "wal", Map.of("newest", "2026-12-04T13:58:00Z", "ageSeconds", 120, "segments", 812),
                    "backups", List.of(Map.ofEntries(Map.entry("id", "20261204T023000Z"),
                            Map.entry("createdAt", "2026-12-04T02:30:00Z"), Map.entry("sizeBytes", 123456789),
                            Map.entry("encryption", "age"), Map.entry("manifest", "present"),
                            Map.entry("manifestAuthenticated", true), Map.entry("schemaVersion", "24"),
                            Map.entry("status", "valid"), Map.entry("verifiedAt", "2026-12-04T02:41:00Z"),
                            Map.entry("problems", List.of()), Map.entry("completedAt", "2026-12-04T02:40:00Z")))));
        }
        if (method.equals("GET") && path.equals("/v1/backups/20261204T023000Z/archive")) {
            ex.getResponseHeaders().add("Content-Type", "application/x-tar");
            ex.getResponseHeaders().add("X-Ultra-Backup-Id", "20261204T023000Z");
            ex.sendResponseHeaders(200, TAR.length);
            try (OutputStream os = ex.getResponseBody()) {
                os.write(TAR);
            }
            return 200;
        }
        if (method.equals("GET") && path.equals("/v1/heartbeat/preview")) {
            Map<String, Object> hb = new LinkedHashMap<>();
            hb.put("schema", "rdlultra.heartbeat/v1");
            boolean on = configSettings.get("fleet") instanceof Map<?, ?> f && Boolean.TRUE.equals(f.get("heartbeat"));
            hb.put("enabled", on);
            hb.put("state", !(configSettings.get("fleet") instanceof Map<?, ?>) ? "awaiting_settings" : on ? "enabled" : "disabled");
            hb.put("endpoint", "https://fleet.rdlultra.net/v1/heartbeat");
            hb.put("intervalSeconds", 86400);
            hb.put("nextAttemptAt", on ? "2026-12-05T03:10:00Z" : null);
            hb.put("payload", Json.read(heartbeatPayloadText, Map.class));
            hb.put("payloadText", heartbeatPayloadText);
            hb.put("schemaValid", true);
            hb.put("violations", List.of());
            hb.put("last", heartbeatLast);
            hb.put("lastSuccessAt", heartbeatLast == null ? null : heartbeatLast.get("at"));
            return json(ex, 200, hb);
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
        if (method.equals("GET") && path.equals("/v1/config")) {
            Map<String, Object> c = new LinkedHashMap<>();
            c.put("settingsVersion", configVersion);
            c.put("source", configSource);
            c.put("appliedAt", null);
            c.put("jobId", null);
            c.put("settings", configSettings);
            c.put("baseSha256", configSha);
            c.put("host", Map.of("serverIp", "203.0.113.10"));
            c.put("templates", "0.3.0");
            return json(ex, 200, c);
        }
        if (method.equals("POST") && path.equals("/v1/config/render")) {
            Map<String, Object> req = Json.read(new String(body, StandardCharsets.UTF_8), Map.class);
            if (!(req.get("settings") instanceof Map<?, ?>)) {
                return problem(ex, 400, "invalid_params", "settings required", Map.of());
            }
            boolean valid = renderProblems.isEmpty();
            Map<String, Object> r = new LinkedHashMap<>();
            r.put("valid", valid);
            r.put("settingsVersion", req.get("settingsVersion"));
            r.put("baseSha256", configSha);
            r.put("files", List.of(Map.of("path", "caddy/Caddyfile", "action", "update", "sha256", "b".repeat(64),
                    "diff", "--- a/caddy/Caddyfile\n+++ b/caddy/Caddyfile\n")));
            r.put("services", List.of("caddy"));
            r.put("checks", List.of(Map.of("name", "schema", "ok", valid), Map.of("name", "caddy", "ok", true, "detail", ""),
                    Map.of("name", "compose", "ok", true, "detail", "")));
            r.put("problems", renderProblems);
            return json(ex, 200, r);
        }
        if (method.equals("GET") && path.equals("/v1/certs")) {
            return json(ex, 200, certStatus);
        }
        if (method.equals("POST") && path.equals("/v1/certs/upload")) {
            Map<String, Object> req = Json.read(new String(body, StandardCharsets.UTF_8), Map.class);
            for (String k : req.keySet()) {
                if (!Set.of("certPem", "keyPem", "caRootPem", "domains").contains(k)) {
                    return problem(ex, 400, "invalid_params", "unknown field " + k, Map.of());
                }
            }
            String key = String.valueOf(req.get("keyPem"));
            boolean mismatch = key.contains("MISMATCH");
            Map<String, Object> r = new LinkedHashMap<>();
            r.put("ok", !mismatch);
            r.put("problems", mismatch ? List.of(Map.of("code", "key_mismatch", "detail", "the private key does not belong to the certificate"))
                    : List.of());
            r.put("warnings", List.of());
            Map<String, Object> cert = new LinkedHashMap<>(((Map<String, Object>) ((List<Map<String, Object>>) certStatus.get("targets"))
                    .getFirst().get("leaf")));
            cert.put("sha256", "c".repeat(64));
            r.put("cert", cert);
            r.put("domains", List.of("arastirma.example.edu.tr"));
            return json(ex, 200, r);
        }
        if (method.equals("GET") && path.equals("/v1/secrets")) {
            return json(ex, 200, secretStatus);
        }
        if (method.equals("POST") && path.equals("/v1/secrets/kek/report")) {
            kekReports.add(Json.read(new String(body, StandardCharsets.UTF_8), Map.class));
            return json(ex, 200, Map.of("accepted", true));
        }
        if (path.startsWith("/v1/import/uploads")) {
            return upload(ex, method, path, query, body);
        }
        if (method.equals("POST") && path.equals("/v1/jobs")) {
            Map<String, Object> req = Json.read(new String(body, StandardCharsets.UTF_8), Map.class);
            for (String k : req.keySet()) {
                if (!Set.of("type", "params", "requestedBy", "reason", "approvedBy", "approvalMode", "secrets").contains(k)) {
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
            boolean destructive = !type.equals("backup.verify") && !type.equals("diag.bundle") && !type.equals("backup.offsite")
                    && !type.equals("hardening.audit") && !Set.of("import.source", "import.plan", "import.cleanup").contains(type);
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
            if (req.get("secrets") != null) {
                secrets.put(id, req.get("secrets"));
            }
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
                String name = "migration.export".equals(j.get("type")) ? "rdlultra-migration-0a1b2c3d-20261204T120000Z.ultra" : "diag.zip";
                ex.getResponseHeaders().add("Content-Disposition", "attachment; filename=\"" + name + "\"");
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
