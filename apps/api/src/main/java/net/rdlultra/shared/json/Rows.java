package net.rdlultra.shared.json;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Shapes raw JDBC rows for the JSON API: snake_case → camelCase keys, json/jsonb values parsed
 * (callers may select them as {@code ::text} by naming the column with a {@code _json} suffix),
 * SQL arrays as lists. Keeps every read-model endpoint consistent with the entity-backed ones.
 */
public final class Rows {

    private Rows() {
    }

    public static List<Map<String, Object>> camel(List<Map<String, Object>> rows) {
        return rows.stream().map(Rows::camel).toList();
    }

    public static Map<String, Object> camel(Map<String, Object> row) {
        Map<String, Object> m = new LinkedHashMap<>();
        row.forEach((k, v) -> {
            boolean json = k.endsWith("_json");
            String key = json ? k.substring(0, k.length() - 5) : k;
            m.put(toCamel(key), json ? parse(v) : value(v));
        });
        return m;
    }

    static String toCamel(String k) {
        StringBuilder b = new StringBuilder(k.length());
        boolean up = false;
        for (char c : k.toCharArray()) {
            if (c == '_') {
                up = true;
            } else {
                b.append(up ? Character.toUpperCase(c) : c);
                up = false;
            }
        }
        return b.toString();
    }

    private static Object parse(Object v) {
        return v == null ? null : Json.read(v.toString(), Object.class);
    }

    private static Object value(Object v) {
        if (v instanceof java.sql.Array a) {
            try {
                return java.util.Arrays.asList((Object[]) a.getArray());
            } catch (java.sql.SQLException e) {
                return List.of();
            }
        }
        if (v != null && v.getClass().getName().equals("org.postgresql.util.PGobject")) {
            // driver is runtime-scoped; PGobject.toString() is its value (json/jsonb text for those types)
            String s = v.toString();
            String t = s == null ? "" : s.strip();
            return t.startsWith("{") || t.startsWith("[") ? parse(t) : s;
        }
        return v;
    }
}
