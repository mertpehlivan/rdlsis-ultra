package net.rdlultra.migrate.panel;

import net.rdlultra.migrate.Db;
import net.rdlultra.migrate.Json;
import net.rdlultra.migrate.source.SourceTables;

import javax.crypto.Cipher;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.SecretKeySpec;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.SecureRandom;
import java.sql.Connection;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Checks of an rdl-sis source before anything is read (panel import wizard, O9): the session is read-only
 * and a write attempt is rejected by PostgreSQL itself, the schema is an rdl-sis schema of a supported Flyway
 * version (V1–V20), the role's privileges (a dedicated read-only role is recommended), row counts and,
 * optionally, rdl-sis' SMTP settings (the password leaves this process only sealed with the session key).
 */
public final class SourceCheck {

    /** Highest rdl-sis Flyway version the mapping was written and tested against. */
    public static final int SUPPORTED_MAX = 20;
    static final String SMTP_AAD = "rdlultra-import-smtp";

    private SourceCheck() {
    }

    /** Result map in the result.json shape; {@code blocking} lists why the source cannot be used. */
    public static Map<String, Object> run(Connection c, boolean smtp, byte[] sessionKey) throws SQLException {
        Map<String, Object> r = new LinkedHashMap<>();
        List<String> warnings = new ArrayList<>();
        List<String> blocking = new ArrayList<>();
        boolean readOnly = "on".equalsIgnoreCase(Db.scalar(c, "show transaction_read_only"));
        c.commit();
        r.put("readOnly", readOnly);
        boolean writeRejected = writeRejected(c);
        r.put("writeRejected", writeRejected);
        r.put("server", "PostgreSQL " + Db.scalar(c, "show server_version"));
        c.commit();
        if (!readOnly) {
            blocking.add("source_not_read_only");
        }
        if (!writeRejected) {
            blocking.add("write_not_rejected");
        }

        Map<String, Object> schema = schema(c, warnings);
        r.put("schema", schema);
        if ("not_rdlsis".equals(schema.get("status"))) {
            blocking.add("not_rdlsis");
        }

        Map<String, Object> role = new LinkedHashMap<>();
        Map<String, Object> rr = Db.rows(c, "select current_user as name, r.rolsuper as superuser from pg_roles r where r.rolname = current_user")
                .stream().findFirst().orElse(Map.of());
        role.put("name", rr.get("name"));
        role.put("superuser", Boolean.TRUE.equals(rr.get("superuser")));
        long writable = Db.count(c, """
                select count(*) from pg_tables t where t.schemaname = current_schema()
                  and has_table_privilege(format('%I.%I', t.schemaname, t.tablename), 'INSERT,UPDATE,DELETE,TRUNCATE')""");
        role.put("writePrivileges", writable > 0);
        r.put("role", role);
        if (Boolean.TRUE.equals(role.get("superuser"))) {
            warnings.add("role_superuser");
        } else if (writable > 0) {
            warnings.add("role_has_write_privileges");
        }

        Map<String, Object> counts = new LinkedHashMap<>();
        for (SourceTables.Spec s : SourceTables.SPECS) {
            if (Db.tableExists(c, s.table())) {
                counts.put(s.table(), Db.count(c, "select count(*) from " + s.table()));
            }
        }
        r.put("counts", counts);
        if (smtp) {
            r.put("smtp", smtp(c, sessionKey, warnings));
        }
        c.commit();
        r.put("warnings", warnings);
        r.put("blocking", blocking);
        return r;
    }

    /**
     * A DDL statement must fail with SQLSTATE 25006 (read_only_sql_transaction). The transaction is rolled back
     * either way, so even an unexpectedly writable session changes nothing.
     */
    static boolean writeRejected(Connection c) throws SQLException {
        try (Statement st = c.createStatement()) {
            st.execute("create table migrate_rdlsis_write_probe (x int)");
            return false;
        } catch (SQLException e) {
            return "25006".equals(e.getSQLState());
        } finally {
            c.rollback();
        }
    }

    private static Map<String, Object> schema(Connection c, List<String> warnings) throws SQLException {
        Map<String, Object> s = new LinkedHashMap<>();
        boolean rdlsis = Db.tableExists(c, "users") && Db.tableExists(c, "form_entries") && Db.tableExists(c, "researcher_profiles");
        boolean flyway = Db.tableExists(c, "flyway_schema_history");
        s.put("flyway", flyway);
        s.put("supported", "1-" + SUPPORTED_MAX);
        List<String> versions = new ArrayList<>();
        int max = 0;
        boolean failed = false;
        if (flyway) {
            for (Map<String, Object> row : Db.rows(c,
                    "select version, success from flyway_schema_history where version is not null order by installed_rank")) {
                String v = String.valueOf(row.get("version"));
                if (!Boolean.TRUE.equals(row.get("success"))) {
                    failed = true;
                    continue;
                }
                versions.add(v);
                try {
                    max = Math.max(max, Integer.parseInt(v.split("\\.")[0]));
                } catch (NumberFormatException ignored) {
                    // non-numeric version: reported as unknown below
                }
            }
        }
        s.put("versions", versions);
        s.put("max", max == 0 ? null : String.valueOf(max));
        String status;
        if (!rdlsis) {
            status = "not_rdlsis";
        } else if (!flyway || max == 0) {
            status = "unknown";
            warnings.add("schema_unknown");
        } else if (max > SUPPORTED_MAX) {
            status = "newer";
            warnings.add("schema_newer");
        } else if (max < SUPPORTED_MAX) {
            status = "older";
            warnings.add("schema_older");
        } else {
            status = "supported";
        }
        if (failed) {
            warnings.add("schema_failed_migration");
        }
        s.put("status", status);
        return s;
    }

    private static Map<String, Object> smtp(Connection c, byte[] key, List<String> warnings) throws SQLException {
        Map<String, Object> out = new LinkedHashMap<>();
        String json = Db.tableExists(c, "system_settings")
                ? Db.scalar(c, "select config_value from system_settings where config_key = 'SMTP_CONFIG'") : null;
        Map<String, Object> m = Json.map(json);
        if (m.isEmpty() || m.get("host") == null || String.valueOf(m.get("host")).isBlank()) {
            out.put("present", false);
            return out;
        }
        out.put("present", true);
        out.put("host", String.valueOf(m.get("host")).strip());
        out.put("port", m.get("port") instanceof Number n ? n.intValue() : null);
        out.put("username", m.get("username") == null ? null : String.valueOf(m.get("username")));
        out.put("auth", Boolean.TRUE.equals(m.get("auth")));
        out.put("startTls", Boolean.TRUE.equals(m.get("startTls")));
        String password = m.get("password") == null ? null : String.valueOf(m.get("password"));
        out.put("passwordPresent", password != null && !password.isEmpty());
        if (password != null && !password.isEmpty()) {
            if (key == null) {
                warnings.add("smtp_password_not_sealed");
            } else {
                out.put("passwordSealed", seal(key, password));
            }
        }
        return out;
    }

    /** base64(nonce ‖ AES-256-GCM(ciphertext ‖ tag)), additional data {@value #SMTP_AAD}. */
    static String seal(byte[] key, String plain) {
        try {
            byte[] nonce = new byte[12];
            new SecureRandom().nextBytes(nonce);
            Cipher ci = Cipher.getInstance("AES/GCM/NoPadding");
            ci.init(Cipher.ENCRYPT_MODE, new SecretKeySpec(key, "AES"), new GCMParameterSpec(128, nonce));
            ci.updateAAD(SMTP_AAD.getBytes(StandardCharsets.US_ASCII));
            byte[] ct = ci.doFinal(plain.getBytes(StandardCharsets.UTF_8));
            byte[] out = new byte[nonce.length + ct.length];
            System.arraycopy(nonce, 0, out, 0, nonce.length);
            System.arraycopy(ct, 0, out, nonce.length, ct.length);
            return Base64.getEncoder().encodeToString(out);
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException(e);
        }
    }
}
