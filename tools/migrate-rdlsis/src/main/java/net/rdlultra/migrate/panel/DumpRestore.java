package net.rdlultra.migrate.panel;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.concurrent.TimeUnit;
import java.util.stream.Stream;

/**
 * Uploaded rdl-sis dump → temporary PostgreSQL (panel import wizard, O9). Runs inside the migrate image
 * (PostgreSQL 17 binaries), as the postgres user, in a container without network: the server listens on
 * 127.0.0.1 only, the data directory lives under the session directory and is removed afterwards. Supported:
 * {@code pg_dump} custom/tar format (pg_restore) and plain SQL (psql). Restore errors (missing roles,
 * extensions) are counted, never echoed: their text can contain row values.
 */
public final class DumpRestore implements AutoCloseable {

    static final int PORT = 55432;
    static final String USER = "migrate";
    static final String DB = "rdlsis";

    private final Path dir;
    private final Path data;
    private boolean started;
    private int restoreErrors;
    private String format;

    public static final class DumpException extends IOException {
        private final String code;

        DumpException(String code, String message) {
            super(message);
            this.code = code;
        }

        public String code() {
            return code;
        }
    }

    public DumpRestore(Path workDir) {
        this.dir = workDir.resolve("pgtmp");
        this.data = dir.resolve("data");
    }

    public String jdbcUrl() {
        return "jdbc:postgresql://127.0.0.1:" + PORT + "/" + DB;
    }

    public String user() {
        return USER;
    }

    public int restoreErrors() {
        return restoreErrors;
    }

    public String format() {
        return format;
    }

    /** Detects the dump format from its first bytes: custom ("PGDMP"), tar ("ustar" at 257) or plain SQL. */
    static String detect(Path dump) throws IOException {
        byte[] head = new byte[512];
        int n;
        try (InputStream in = Files.newInputStream(dump)) {
            n = in.readNBytes(head, 0, head.length);
        }
        if (n >= 5 && new String(head, 0, 5, StandardCharsets.US_ASCII).equals("PGDMP")) {
            return "custom";
        }
        if (n >= 262 && new String(head, 257, 5, StandardCharsets.US_ASCII).equals("ustar")) {
            return "tar";
        }
        if (n >= 2 && (head[0] & 0xff) == 0x1f && (head[1] & 0xff) == 0x8b) {
            throw new DumpException("dump_compressed", "the dump is gzip-compressed: upload the uncompressed file "
                    + "or a pg_dump custom-format dump (-Fc)");
        }
        if (n >= 4 && head[0] == 'P' && head[1] == 'K') {
            throw new DumpException("dump_unsupported_format", "zip archives are not supported");
        }
        return "plain";
    }

    public void start(Path dump) throws IOException, InterruptedException {
        if (!Files.isRegularFile(dump)) {
            throw new DumpException("no_upload", "no uploaded dump at " + dump);
        }
        format = detect(dump);
        deleteTree(dir);
        Files.createDirectories(dir);
        run(List.of("initdb", "-D", data.toString(), "-U", USER, "-A", "trust", "-E", "UTF8", "--locale=C.UTF-8", "--no-sync",
                "--no-instructions"), "initdb_failed", 600);
        run(List.of("pg_ctl", "-D", data.toString(), "-l", dir.resolve("server.log").toString(), "-w", "-t", "180", "-o",
                "-c listen_addresses=127.0.0.1 -p " + PORT + " -c unix_socket_directories=/tmp -c fsync=off "
                        + "-c full_page_writes=off -c synchronous_commit=off -c max_wal_size=2GB", "start"), "temp_db_failed", 240);
        started = true;
        run(List.of("createdb", "-h", "127.0.0.1", "-p", String.valueOf(PORT), "-U", USER, DB), "temp_db_failed", 60);
        List<String> cmd = new ArrayList<>();
        if (format.equals("plain")) {
            cmd.addAll(List.of("psql", "-h", "127.0.0.1", "-p", String.valueOf(PORT), "-U", USER, "-d", DB, "-X", "-q",
                    "-v", "ON_ERROR_STOP=0", "-f", dump.toString()));
        } else {
            cmd.addAll(List.of("pg_restore", "-h", "127.0.0.1", "-p", String.valueOf(PORT), "-U", USER, "-d", DB, "--no-owner",
                    "--no-acl", "--no-comments", dump.toString()));
        }
        Path log = dir.resolve("restore.log");
        Process p = new ProcessBuilder(cmd).redirectErrorStream(true).redirectOutput(log.toFile()).start();
        if (!p.waitFor(6, TimeUnit.HOURS)) {
            p.destroyForcibly();
            throw new DumpException("restore_timeout", "restoring the dump took longer than 6 hours");
        }
        try (Stream<String> lines = Files.lines(log, StandardCharsets.UTF_8)) {
            restoreErrors = (int) lines.filter(l -> l.contains("ERROR:") || l.contains("error:")).count();
        } catch (java.io.UncheckedIOException e) {
            restoreErrors = -1;
        }
        Files.deleteIfExists(log);
    }

    private void run(List<String> cmd, String code, int timeoutSeconds) throws IOException, InterruptedException {
        Path log = dir.resolve(cmd.getFirst() + ".log");
        Process p;
        try {
            p = new ProcessBuilder(cmd).redirectErrorStream(true).redirectOutput(log.toFile()).start();
        } catch (IOException e) {
            throw new DumpException(code, cmd.getFirst() + " not available: " + e.getMessage());
        }
        if (!p.waitFor(timeoutSeconds, TimeUnit.SECONDS)) {
            p.destroyForcibly();
            throw new DumpException(code, cmd.getFirst() + " timed out");
        }
        if (p.exitValue() != 0) {
            String tail = Files.exists(log) ? tail(log) : "";
            throw new DumpException(code, cmd.getFirst() + " failed (exit " + p.exitValue() + ")" + (tail.isEmpty() ? "" : ": " + tail));
        }
    }

    /** Last line of a tool log (initdb/pg_ctl/createdb only: they never print row data). */
    private static String tail(Path log) throws IOException {
        List<String> l = Files.readAllLines(log, StandardCharsets.UTF_8);
        for (int i = l.size() - 1; i >= 0; i--) {
            if (!l.get(i).isBlank()) {
                String s = l.get(i).strip();
                return s.length() > 300 ? s.substring(0, 300) : s;
            }
        }
        return "";
    }

    @Override
    public void close() {
        if (started) {
            try {
                Process p = new ProcessBuilder("pg_ctl", "-D", data.toString(), "-m", "fast", "-w", "stop")
                        .redirectErrorStream(true).redirectOutput(ProcessBuilder.Redirect.DISCARD).start();
                p.waitFor(120, TimeUnit.SECONDS);
            } catch (IOException | InterruptedException e) {
                if (e instanceof InterruptedException) {
                    Thread.currentThread().interrupt();
                }
            }
        }
        try {
            deleteTree(dir);
        } catch (IOException ignored) {
            // the agent removes the whole session directory when the import is closed
        }
    }

    static void deleteTree(Path p) throws IOException {
        if (!Files.exists(p, java.nio.file.LinkOption.NOFOLLOW_LINKS)) {
            return;
        }
        try (Stream<Path> s = Files.walk(p)) {
            for (Path x : s.sorted(Comparator.reverseOrder()).toList()) {
                Files.deleteIfExists(x);
            }
        }
    }
}
