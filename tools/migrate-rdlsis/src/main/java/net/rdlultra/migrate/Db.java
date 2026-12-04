package net.rdlultra.migrate;

import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.ResultSetMetaData;
import java.sql.SQLException;
import java.sql.Statement;
import java.sql.Timestamp;
import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Properties;
import java.util.Set;
import java.util.UUID;

/** Thin JDBC helpers. */
public final class Db {

    private Db() {
    }

    /**
     * Opens the rdl-sis connection in read-only mode: JDBC read-only flag plus
     * {@code default_transaction_read_only = on} for the session, verified before use. Any write
     * attempt fails inside PostgreSQL ("cannot execute … in a read-only transaction").
     */
    public static Connection openSourceReadOnly(Settings s) throws SQLException {
        s.requireSource();
        Properties p = new Properties();
        if (s.sourceUser != null) {
            p.setProperty("user", s.sourceUser);
        }
        if (s.sourcePassword != null) {
            p.setProperty("password", s.sourcePassword);
        }
        p.setProperty("readOnly", "true");
        p.setProperty("readOnlyMode", "always");
        p.setProperty("ApplicationName", "migrate-rdlsis (read-only)");
        Connection c = DriverManager.getConnection(s.sourceUrl, p);
        c.setReadOnly(true);
        try (Statement st = c.createStatement()) {
            st.execute("SET SESSION CHARACTERISTICS AS TRANSACTION READ ONLY");
            st.execute("SET default_transaction_read_only = on");
        }
        c.setAutoCommit(false);
        String ro = scalar(c, "show transaction_read_only");
        c.commit();
        if (!"on".equalsIgnoreCase(ro)) {
            c.close();
            throw new SQLException("source connection is not read-only (transaction_read_only=" + ro + ")");
        }
        return c;
    }

    public static Connection openTarget(Settings s) throws SQLException {
        s.requireTarget();
        Properties p = new Properties();
        if (s.targetUser != null) {
            p.setProperty("user", s.targetUser);
        }
        if (s.targetPassword != null) {
            p.setProperty("password", s.targetPassword);
        }
        p.setProperty("ApplicationName", "migrate-rdlsis");
        Connection c = DriverManager.getConnection(s.targetUrl, p);
        c.setAutoCommit(false);
        return c;
    }

    public static String scalar(Connection c, String sql, Object... args) throws SQLException {
        try (PreparedStatement ps = prepare(c, sql, args); ResultSet rs = ps.executeQuery()) {
            return rs.next() ? rs.getString(1) : null;
        }
    }

    public static long count(Connection c, String sql, Object... args) throws SQLException {
        String v = scalar(c, sql, args);
        return v == null ? 0 : Long.parseLong(v);
    }

    public static List<Map<String, Object>> rows(Connection c, String sql, Object... args) throws SQLException {
        try (PreparedStatement ps = prepare(c, sql, args); ResultSet rs = ps.executeQuery()) {
            ResultSetMetaData md = rs.getMetaData();
            List<Map<String, Object>> out = new ArrayList<>();
            while (rs.next()) {
                Map<String, Object> m = new LinkedHashMap<>();
                for (int i = 1; i <= md.getColumnCount(); i++) {
                    m.put(md.getColumnLabel(i).toLowerCase(Locale.ROOT), rs.getObject(i));
                }
                out.add(m);
            }
            return out;
        }
    }

    public static int update(Connection c, String sql, Object... args) throws SQLException {
        try (PreparedStatement ps = prepare(c, sql, args)) {
            return ps.executeUpdate();
        }
    }

    public static void exec(Connection c, String sql) throws SQLException {
        try (Statement st = c.createStatement()) {
            st.execute(sql);
        }
    }

    public static PreparedStatement prepare(Connection c, String sql, Object... args) throws SQLException {
        PreparedStatement ps = c.prepareStatement(sql);
        for (int i = 0; i < args.length; i++) {
            Object a = args[i];
            if (a instanceof Instant in) {
                ps.setTimestamp(i + 1, Timestamp.from(in));
            } else if (a instanceof LocalDate d) {
                ps.setObject(i + 1, d);
            } else if (a instanceof Set<?> || a instanceof List<?>) {
                throw new IllegalArgumentException("use array(...) for collections");
            } else {
                ps.setObject(i + 1, a);
            }
        }
        return ps;
    }

    public static java.sql.Array textArray(Connection c, List<String> values) throws SQLException {
        return c.createArrayOf("text", values.toArray());
    }

    public static java.sql.Array shortArray(Connection c, List<Integer> values) throws SQLException {
        return c.createArrayOf("int2", values.stream().map(Integer::shortValue).toArray());
    }

    /** Lower-case column names of a table, empty when the table does not exist. */
    public static Set<String> columns(Connection c, String table) throws SQLException {
        Set<String> out = new HashSet<>();
        for (Map<String, Object> r : rows(c, """
                select column_name from information_schema.columns
                where table_schema = current_schema() and table_name = ?""", table)) {
            out.add(String.valueOf(r.get("column_name")));
        }
        return out;
    }

    public static boolean tableExists(Connection c, String table) throws SQLException {
        return !columns(c, table).isEmpty();
    }

    public static UUID uuid(Object o) {
        if (o == null) {
            return null;
        }
        return o instanceof UUID u ? u : UUID.fromString(o.toString());
    }

    public static Instant instant(Object o) {
        if (o == null) {
            return null;
        }
        if (o instanceof Timestamp t) {
            return t.toInstant();
        }
        if (o instanceof java.time.OffsetDateTime odt) {
            return odt.toInstant();
        }
        if (o instanceof java.time.LocalDateTime ldt) {
            return ldt.atZone(java.time.ZoneOffset.UTC).toInstant();
        }
        return null;
    }

    public static LocalDate date(Object o) {
        if (o == null) {
            return null;
        }
        if (o instanceof java.sql.Date d) {
            return d.toLocalDate();
        }
        if (o instanceof LocalDate d) {
            return d;
        }
        Instant i = instant(o);
        return i == null ? null : i.atZone(java.time.ZoneOffset.UTC).toLocalDate();
    }

    public static String str(Object o) {
        if (o == null) {
            return null;
        }
        String s = o.toString();
        return s.isBlank() ? null : s.strip();
    }

    public static Integer integer(Object o) {
        if (o == null) {
            return null;
        }
        if (o instanceof Number n) {
            return n.intValue();
        }
        try {
            return Integer.parseInt(o.toString().strip());
        } catch (NumberFormatException e) {
            return null;
        }
    }

    public static boolean bool(Object o) {
        return o instanceof Boolean b ? b : o != null && "true".equalsIgnoreCase(o.toString());
    }
}
