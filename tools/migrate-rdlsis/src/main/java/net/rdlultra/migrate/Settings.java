package net.rdlultra.migrate;

import java.nio.file.Path;
import java.time.LocalDate;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Run configuration. Every value can come from an environment variable or a {@code --flag value}
 * argument (argument wins). Secrets are only ever read from the environment or arguments, never
 * written to reports.
 */
public final class Settings {

    public String sourceUrl;
    public String sourceUser;
    public String sourcePassword;
    public String targetUrl;
    public String targetUser;
    public String targetPassword;
    /** Directory with Ultra's catalog (forms/ + reference/). */
    public Path catalogDir = Path.of("../../catalog");
    public Path outDir = Path.of("out");
    /** Institution default locale: original language of migrated free text. */
    public String locale = "tr";
    /** keep = compatible bcrypt hashes are migrated as {bcrypt}…; invite = no hash, everyone is invited. */
    public String passwords = "keep";
    public LocalDate migrationDate = LocalDate.now();
    /** Safety margin subtracted from the last rdl-sis harvest time when seeding the MAW watermark. */
    public int baselineSkewHours = 24;
    /** Salt for deterministic anonymisation (extract --anonymise). */
    public String anonSalt;
    public boolean anonymise;
    /** Optional JSON file overriding/extending the bundled mapping resources. */
    public Path mappingOverrides;

    // ---- panel import wizard (O9): agent job containers
    /** Secrets come as one JSON object on stdin ({@code --secrets-stdin}); never env, argv or files. */
    public boolean secretsStdin;
    /** Encrypted source snapshot: written by {@code snapshot}, read by plan/migrate instead of the live source. */
    public Path snapshot;
    /** AES-256 key of the snapshot (stdin {@code snapshotKey}, base64). */
    public byte[] snapshotKey;
    /** Uploaded pg_dump file restored into a temporary PostgreSQL ({@code snapshot --from-dump}). */
    public Path fromDump;
    /** PEM CA certificate of the source server (stdin {@code sourceCaPem}). */
    public String sourceCaPem;
    /** Also read rdl-sis' SMTP settings (system_settings.SMTP_CONFIG); the password leaves the tool sealed. */
    public boolean smtp;
    /** Administrator code-mapping decisions ({@link net.rdlultra.migrate.migrate.CodeMap}). */
    public Path codeMapFile;
    /** Print {@code @@phase <name>} progress markers on stdout (recorded as job steps by the agent). */
    public boolean phaseMarkers;

    public static Settings from(String[] args, Map<String, String> env) {
        Settings s = new Settings();
        s.sourceUrl = env.get("RDLSIS_JDBC_URL");
        s.sourceUser = env.get("RDLSIS_JDBC_USER");
        s.sourcePassword = env.get("RDLSIS_JDBC_PASSWORD");
        s.targetUrl = env.get("ULTRA_JDBC_URL");
        s.targetUser = env.get("ULTRA_JDBC_USER");
        s.targetPassword = env.get("ULTRA_JDBC_PASSWORD");
        s.anonSalt = env.get("ANON_SALT");
        if (env.get("ULTRA_CATALOG_DIR") != null) {
            s.catalogDir = Path.of(env.get("ULTRA_CATALOG_DIR"));
        }
        Map<String, String> a = flags(args);
        s.sourceUrl = a.getOrDefault("source-url", s.sourceUrl);
        s.sourceUser = a.getOrDefault("source-user", s.sourceUser);
        s.sourcePassword = a.getOrDefault("source-password", s.sourcePassword);
        s.targetUrl = a.getOrDefault("target-url", s.targetUrl);
        s.targetUser = a.getOrDefault("target-user", s.targetUser);
        s.targetPassword = a.getOrDefault("target-password", s.targetPassword);
        if (a.containsKey("catalog")) {
            s.catalogDir = Path.of(a.get("catalog"));
        }
        if (a.containsKey("out")) {
            s.outDir = Path.of(a.get("out"));
        }
        s.locale = a.getOrDefault("locale", s.locale);
        s.passwords = a.getOrDefault("passwords", s.passwords);
        if (!s.passwords.equals("keep") && !s.passwords.equals("invite")) {
            throw new IllegalArgumentException("--passwords must be keep or invite");
        }
        if (a.containsKey("migration-date")) {
            s.migrationDate = LocalDate.parse(a.get("migration-date"));
        }
        if (a.containsKey("baseline-skew-hours")) {
            s.baselineSkewHours = Integer.parseInt(a.get("baseline-skew-hours"));
        }
        s.anonSalt = a.getOrDefault("anon-salt", s.anonSalt);
        s.anonymise = a.containsKey("anonymise") || a.containsKey("anonymize");
        if (a.containsKey("mapping")) {
            s.mappingOverrides = Path.of(a.get("mapping"));
        }
        s.secretsStdin = a.containsKey("secrets-stdin");
        s.phaseMarkers = s.secretsStdin || a.containsKey("phase-markers");
        if (a.containsKey("snapshot")) {
            s.snapshot = Path.of(a.get("snapshot"));
        }
        if (a.containsKey("from-dump")) {
            s.fromDump = Path.of(a.get("from-dump"));
        }
        if (a.containsKey("code-map")) {
            s.codeMapFile = Path.of(a.get("code-map"));
        }
        s.smtp = a.containsKey("smtp");
        if (!java.util.List.of("tr", "en", "az").contains(s.locale)) {
            throw new IllegalArgumentException("--locale must be tr, en or az");
        }
        return s;
    }

    /**
     * Applies the stdin secrets object: {@code sourcePassword}, {@code targetPassword}, {@code snapshotKey}
     * (base64, 32 bytes), {@code sourceCaPem}. Unknown keys are refused.
     */
    public void applySecrets(Map<String, Object> secrets) {
        for (Map.Entry<String, Object> e : secrets.entrySet()) {
            if (e.getValue() != null && !(e.getValue() instanceof String)) {
                throw new IllegalArgumentException("secret " + e.getKey() + " must be a string");
            }
            String v = (String) e.getValue();
            switch (e.getKey()) {
                case "sourcePassword" -> sourcePassword = v;
                case "targetPassword" -> targetPassword = v;
                case "sourceCaPem" -> sourceCaPem = v;
                case "snapshotKey" -> {
                    byte[] k = v == null ? null : java.util.Base64.getDecoder().decode(v);
                    if (k != null && k.length != 32) {
                        throw new IllegalArgumentException("snapshotKey must be 32 bytes");
                    }
                    snapshotKey = k;
                }
                default -> throw new IllegalArgumentException("unknown secret " + e.getKey());
            }
        }
    }

    static Map<String, String> flags(String[] args) {
        Map<String, String> m = new LinkedHashMap<>();
        for (int i = 0; i < args.length; i++) {
            String arg = args[i];
            if (!arg.startsWith("--")) {
                continue;
            }
            String k = arg.substring(2);
            int eq = k.indexOf('=');
            if (eq > 0) {
                m.put(k.substring(0, eq), k.substring(eq + 1));
            } else if (i + 1 < args.length && !args[i + 1].startsWith("--")) {
                m.put(k, args[++i]);
            } else {
                m.put(k, "true");
            }
        }
        return m;
    }

    public void requireSource() {
        if (sourceUrl == null) {
            throw new IllegalArgumentException("rdl-sis connection missing: set RDLSIS_JDBC_URL or --source-url");
        }
    }

    public void requireTarget() {
        if (targetUrl == null) {
            throw new IllegalArgumentException("Ultra connection missing: set ULTRA_JDBC_URL or --target-url");
        }
    }
}
