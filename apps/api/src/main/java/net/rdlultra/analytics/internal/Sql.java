package net.rdlultra.analytics.internal;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.List;
import java.util.UUID;
import java.util.regex.Pattern;

/**
 * Minimal SQL builder: SQL text is assembled only from code constants and validated identifiers;
 * every client value is a bound parameter. Inline literals are limited to values that were read
 * from the database or matched a strict pattern (ltree paths, UUIDs, enum constants).
 */
final class Sql {

    private static final Pattern LTREE = Pattern.compile("^[A-Za-z0-9_]+(\\.[A-Za-z0-9_]+)*$");
    private static final Pattern CODE = Pattern.compile("^[A-Za-z0-9_:.\\-]{1,128}$");

    final StringBuilder text = new StringBuilder();
    final List<Object> args = new ArrayList<>();

    Sql add(String sql, Object... params) {
        text.append(sql);
        Collections.addAll(args, params);
        return this;
    }

    /** {@code col IN (?, ?, …)} — empty collections yield a false predicate. */
    Sql in(String column, Collection<?> values) {
        if (values.isEmpty()) {
            return add(" AND false");
        }
        text.append(" AND ").append(column).append(" IN (");
        int i = 0;
        for (Object v : values) {
            text.append(i++ == 0 ? "?" : ", ?");
            args.add(v);
        }
        text.append(')');
        return this;
    }

    Object[] params() {
        return args.toArray();
    }

    @Override
    public String toString() {
        return text.toString();
    }

    /** ltree literal from a database path (never from a client). */
    static String ltree(String path) {
        if (path == null || !LTREE.matcher(path).matches()) {
            throw new IllegalArgumentException("invalid ltree path");
        }
        return "'" + path + "'::ltree";
    }

    static String ltreeArray(Collection<String> paths) {
        StringBuilder b = new StringBuilder("'{");
        int i = 0;
        for (String p : paths) {
            if (!LTREE.matcher(p).matches()) {
                throw new IllegalArgumentException("invalid ltree path");
            }
            b.append(i++ == 0 ? "" : ",").append(p);
        }
        return b.append("}'::ltree[]").toString();
    }

    static String uuid(UUID id) {
        return "'" + id + "'::uuid";
    }

    /** Validated code literal (enum constants such as a citation source). */
    static String code(String value) {
        if (value == null || !CODE.matcher(value).matches()) {
            throw new IllegalArgumentException("invalid code");
        }
        return "'" + value + "'";
    }

    static boolean isCode(String value) {
        return value != null && CODE.matcher(value).matches();
    }

    static UUID labelToUuid(String label) {
        if (label == null || label.length() != 32) {
            return null;
        }
        return UUID.fromString(label.substring(0, 8) + "-" + label.substring(8, 12) + "-" + label.substring(12, 16) + "-"
                + label.substring(16, 20) + "-" + label.substring(20));
    }
}
