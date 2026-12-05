package net.rdlultra.migrate.panel;

import net.rdlultra.migrate.Db;
import net.rdlultra.migrate.Issues;
import net.rdlultra.migrate.Json;
import net.rdlultra.migrate.Settings;
import net.rdlultra.migrate.migrate.CodeMap;
import net.rdlultra.migrate.migrate.Migrator;
import net.rdlultra.migrate.report.DiffReport;
import net.rdlultra.migrate.source.SourceTables;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermissions;
import java.sql.Connection;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

/**
 * Commands of the panel import wizard (O9), run by the ultra-agent in one-off job containers:
 * <ul>
 *   <li>{@code check-source} — read-only checks of the rdl-sis connection (no rows read)</li>
 *   <li>{@code snapshot} — the checks, then one consistent read into an encrypted snapshot (from a live
 *       connection or from an uploaded dump restored into a temporary PostgreSQL)</li>
 *   <li>{@code plan} / {@code migrate} with {@code --snapshot} — as on the command line, from the snapshot</li>
 * </ul>
 * Every command writes {@code <out>/result.json} (also on failure) and prints {@code @@phase} markers.
 * Exit codes: 0 ok, 2 the source check or the target preflight blocks, 1 any other error.
 */
public final class Panel {

    private Panel() {
    }

    public static int run(String command, Settings s) {
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("ok", false);
        result.put("command", command);
        int code;
        try {
            Files.createDirectories(s.outDir);
            code = switch (command) {
                case "check-source" -> source(s, result, false);
                case "snapshot" -> source(s, result, true);
                case "plan", "migrate" -> migrate(s, result, command.equals("plan"));
                default -> throw new IllegalArgumentException("unknown panel command " + command);
            };
        } catch (Snapshot.SnapshotException e) {
            code = fail(result, e.code(), e.getMessage(), 1);
        } catch (DumpRestore.DumpException e) {
            code = fail(result, e.code(), e.getMessage(), 2);
        } catch (SQLException e) {
            code = command.equals("plan") || command.equals("migrate")
                    ? fail(result, "target_error", safeMessage(e), 1)
                    : fail(result, sqlCode(e), safeMessage(e), 2);
        } catch (IllegalStateException e) {
            // Migrator: target preflight failed for migrate
            code = fail(result, "preflight_blocking", e.getMessage(), 2);
        } catch (IllegalArgumentException e) {
            code = fail(result, "invalid_arguments", e.getMessage(), 1);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            code = fail(result, "interrupted", "interrupted", 1);
        } catch (IOException | RuntimeException e) {
            code = fail(result, "import_failed", e.getClass().getSimpleName() + ": " + e.getMessage(), 1);
        }
        if (!result.containsKey("error")) {
            result.put("error", null);
        }
        try {
            writeResult(s.outDir, result);
        } catch (IOException e) {
            System.err.println("cannot write result.json: " + e.getMessage());
            return code == 0 ? 1 : code;
        }
        return code;
    }

    private static int fail(Map<String, Object> result, String code, String detail, int exit) {
        result.put("ok", false);
        Map<String, Object> err = new LinkedHashMap<>();
        err.put("code", code);
        err.put("detail", detail == null ? null : detail.length() > 1000 ? detail.substring(0, 1000) : detail);
        result.put("error", err);
        System.out.println("error: " + code + (detail == null ? "" : " - " + err.get("detail")));
        return exit;
    }

    static void writeResult(Path out, Map<String, Object> result) throws IOException {
        Path f = out.resolve("result.json");
        Path tmp = out.resolve("result.json.tmp");
        Files.writeString(tmp, Json.write(result), StandardCharsets.UTF_8);
        try {
            Files.setPosixFilePermissions(tmp, PosixFilePermissions.fromString("rw-r-----"));
        } catch (UnsupportedOperationException ignored) {
            // non-POSIX file system (developer machine)
        }
        Files.move(tmp, f, java.nio.file.StandardCopyOption.REPLACE_EXISTING, java.nio.file.StandardCopyOption.ATOMIC_MOVE);
    }

    // ------------------------------------------------------------------ source: check / snapshot

    private static int source(Settings s, Map<String, Object> result, boolean snapshot)
            throws IOException, SQLException, InterruptedException {
        if (snapshot && s.snapshot == null) {
            throw new IllegalArgumentException("--snapshot <file> missing");
        }
        if (snapshot && s.snapshotKey == null) {
            throw new Snapshot.SnapshotException("snapshot_key_missing", "snapshot key missing on stdin");
        }
        if (s.fromDump != null) {
            if (!snapshot) {
                throw new IllegalArgumentException("check-source works on connections; an uploaded dump is checked by snapshot");
            }
            phase("restore");
            try (DumpRestore pg = new DumpRestore(s.snapshot.toAbsolutePath().getParent())) {
                pg.start(s.fromDump);
                System.out.println("dump restored (" + pg.format() + " format, " + Math.max(pg.restoreErrors(), 0) + " statement errors)");
                Settings tmp = new Settings();
                tmp.sourceUrl = pg.jdbcUrl();
                tmp.sourceUser = pg.user();
                int code = readSource(tmp, s, result, true);
                result.put("dump", Map.of("format", pg.format(), "restoreErrors", pg.restoreErrors()));
                if (pg.restoreErrors() != 0) {
                    @SuppressWarnings("unchecked")
                    List<String> w = (List<String>) result.get("warnings");
                    if (w != null) {
                        w.add("dump_restore_errors");
                    }
                }
                return code;
            }
        }
        phase("connect");
        prepareTls(s);
        return readSource(s, s, result, snapshot);
    }

    /** {@code conn} names the connection (live source or the temporary restore), {@code s} the run. */
    private static int readSource(Settings conn, Settings s, Map<String, Object> result, boolean snapshot)
            throws IOException, SQLException {
        try (Connection c = Db.openSourceReadOnly(conn)) {
            phase("check");
            Map<String, Object> check = SourceCheck.run(c, s.smtp, s.snapshotKey);
            @SuppressWarnings("unchecked")
            List<String> blocking = (List<String>) check.remove("blocking");
            result.putAll(check);
            result.put("blocking", blocking);
            if (!blocking.isEmpty()) {
                return fail(result, "source_check_failed", String.join(", ", blocking), 2);
            }
            if (snapshot) {
                phase("snapshot");
                SourceTables t = SourceTables.read(c);
                Snapshot.Written w = Snapshot.write(t, s.snapshot, s.snapshotKey);
                Map<String, Object> sn = new LinkedHashMap<>();
                sn.put("bytes", w.bytes());
                sn.put("sha256", w.sha256());
                sn.put("fingerprint", w.fingerprint());
                sn.put("createdAt", w.createdAt().toString());
                sn.put("rows", t.counts());
                result.put("snapshot", sn);
                System.out.println("snapshot written: " + w.bytes() + " bytes, " + t.counts().values().stream().mapToInt(Integer::intValue).sum()
                        + " rows");
            }
            result.put("ok", true);
            return 0;
        }
    }

    /** CA certificate from stdin → /tmp/source-ca.pem (container tmpfs); Java trust store for verify-* without one. */
    static void prepareTls(Settings s) throws IOException {
        if (s.sourceUrl == null) {
            throw new IllegalArgumentException("--source-url missing");
        }
        String url = s.sourceUrl;
        if (s.sourceCaPem != null && !s.sourceCaPem.isBlank()) {
            Path ca = Path.of(System.getProperty("java.io.tmpdir"), "source-ca.pem");
            Files.writeString(ca, s.sourceCaPem, StandardCharsets.US_ASCII);
            try {
                Files.setPosixFilePermissions(ca, PosixFilePermissions.fromString("rw-------"));
            } catch (UnsupportedOperationException ignored) {
                // non-POSIX file system (developer machine)
            }
            if (!url.contains("sslrootcert=")) {
                url += (url.contains("?") ? "&" : "?") + "sslrootcert=" + ca;
            }
        } else if (url.matches(".*sslmode=verify-(ca|full).*") && !url.contains("sslrootcert=") && !url.contains("sslfactory=")) {
            url += "&sslfactory=org.postgresql.ssl.DefaultJavaSSLFactory";
        }
        if (!url.contains("connectTimeout=")) {
            url += (url.contains("?") ? "&" : "?") + "connectTimeout=20";
        }
        s.sourceUrl = url;
    }

    static String sqlCode(SQLException e) {
        String st = e.getSQLState() == null ? "" : e.getSQLState();
        String msg = String.valueOf(e.getMessage()).toLowerCase(java.util.Locale.ROOT);
        if (st.equals("28P01") || st.equals("28000")) {
            return "source_auth_failed";
        }
        if (st.equals("3D000")) {
            return "source_database_missing";
        }
        if (msg.contains("ssl") || msg.contains("certificate")) {
            return "source_tls_failed";
        }
        if (st.startsWith("08")) {
            return "source_unreachable";
        }
        if (msg.contains("not read-only")) {
            return "source_not_read_only";
        }
        return "source_error";
    }

    /** JDBC messages name host, database and user, never the password. */
    static String safeMessage(SQLException e) {
        String m = String.valueOf(e.getMessage());
        return m.length() > 500 ? m.substring(0, 500) : m;
    }

    // ------------------------------------------------------------------ plan / migrate

    private static int migrate(Settings s, Map<String, Object> result, boolean plan) throws IOException, SQLException {
        if (s.snapshot == null) {
            throw new IllegalArgumentException("--snapshot <file> missing");
        }
        s.outDir = s.outDir.toAbsolutePath();
        Migrator.Result r = Migrator.run(s, plan);
        result.put("runId", r.runId() == null ? null : r.runId().toString());
        result.put("fingerprint", r.fingerprint());
        result.put("blocking", r.blocking());
        result.put("counts", r.counts());
        result.put("issues", issues(r.issues()));
        result.put("codeGaps", gaps(r.codeMap()));
        result.put("codeMapApplied", r.codeMap().applied());
        result.put("diff", diff(r.report()));
        result.put("coverage", coverage(r.coverage()));
        if (!r.blocking().isEmpty()) {
            return fail(result, "preflight_blocking", String.join("; ", r.blocking()), 2);
        }
        result.put("ok", true);
        return 0;
    }

    static Map<String, Object> issues(Issues issues) {
        Map<String, Object> out = new LinkedHashMap<>();
        Map<String, Long> bySev = new LinkedHashMap<>();
        for (Issues.Severity sev : Issues.Severity.values()) {
            bySev.put(sev.name(), issues.count(sev));
        }
        out.put("bySeverity", bySev);
        Map<String, long[]> by = new TreeMap<>();
        Map<String, String[]> keys = new LinkedHashMap<>();
        for (Issues.Issue i : issues.all()) {
            String k = i.severity() + "\u0000" + i.entity() + "\u0000" + i.code();
            by.computeIfAbsent(k, x -> new long[1])[0]++;
            keys.putIfAbsent(k, new String[]{i.severity().name(), i.entity(), i.code()});
        }
        List<Map<String, Object>> byCode = new ArrayList<>();
        by.entrySet().stream().sorted(Comparator.comparingLong((Map.Entry<String, long[]> e) -> -e.getValue()[0])).limit(300)
                .forEach(e -> {
                    String[] k = keys.get(e.getKey());
                    Map<String, Object> m = new LinkedHashMap<>();
                    m.put("severity", k[0]);
                    m.put("entity", k[1]);
                    m.put("code", k[2]);
                    m.put("count", e.getValue()[0]);
                    byCode.add(m);
                });
        out.put("byCode", byCode);
        out.put("total", issues.all().size());
        return out;
    }

    static List<Map<String, Object>> gaps(CodeMap cm) {
        List<Map<String, Object>> out = new ArrayList<>();
        cm.gaps().stream().sorted(Comparator.comparing(CodeMap.Gap::domain).thenComparing(g -> -g.occurrences()))
                .limit(5000).forEach(g -> {
                    Map<String, Object> m = new LinkedHashMap<>();
                    m.put("domain", g.domain());
                    m.put("value", g.value());
                    m.put("occurrences", g.occurrences());
                    m.put("issueCode", g.issueCode());
                    m.put("decided", g.decided());
                    out.add(m);
                });
        return out;
    }

    static Map<String, Object> diff(List<DiffReport.Row> rows) {
        List<Map<String, Object>> list = new ArrayList<>();
        long unexplained = 0;
        for (DiffReport.Row r : rows) {
            long explained = r.reasons().values().stream().mapToLong(Long::longValue).sum();
            long rest = r.rdl() - r.ultra() - explained;
            if (rest != 0) {
                unexplained++;
            }
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("metric", r.metric());
            m.put("dimension", r.dimension() == null ? "" : r.dimension());
            m.put("rdl", r.rdl());
            m.put("ultra", r.ultra());
            m.put("reasons", r.reasons());
            m.put("unexplained", rest);
            list.add(m);
        }
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("rows", list);
        out.put("total", rows.size());
        out.put("unexplained", unexplained);
        return out;
    }

    static Map<String, Object> coverage(List<String[]> rows) {
        long entries = 0;
        long notMigrated = 0;
        for (String[] c : rows) {
            entries += Long.parseLong(c[3]);
            notMigrated += Long.parseLong(c[7]);
        }
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("categories", rows.size());
        out.put("entries", entries);
        out.put("notMigrated", notMigrated);
        return out;
    }

    private static void phase(String name) {
        System.out.println("@@phase " + name);
        System.out.flush();
    }
}
