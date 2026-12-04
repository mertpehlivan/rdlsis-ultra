package net.rdlultra.migrate.source;

import net.rdlultra.migrate.Db;
import net.rdlultra.migrate.Json;

import java.sql.Connection;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;

/**
 * In-memory snapshot of the rdl-sis tables the migration needs, read in one read-only
 * transaction (consistent snapshot, REPEATABLE READ). Columns are probed through
 * information_schema: rdl-sis instances that ran with {@code ddl-auto=update} can differ from the
 * Flyway history, so a missing column reads as null instead of failing.
 *
 * <p>Rows are kept as column → value maps; rdl-sis is the system being retired, so the tool does
 * not re-model it beyond what the mapping needs.
 */
public final class SourceData {

    public final List<Map<String, Object>> units;
    public final List<Map<String, Object>> users;
    public final Map<UUID, Map<String, Object>> profilesByUser;
    public final List<Map<String, Object>> formEntries;
    public final List<Map<String, Object>> staged;
    public final List<Map<String, Object>> authors;
    public final List<Map<String, Object>> rejected;
    public final List<Map<String, Object>> harvests;
    public final List<Map<String, Object>> metricSnapshots;
    public final List<Map<String, Object>> externalIdentifiers;
    public final List<Map<String, Object>> pendingUsers;
    public final String fingerprint;

    private SourceData(Connection c) throws SQLException {
        c.commit();
        c.setTransactionIsolation(Connection.TRANSACTION_REPEATABLE_READ);
        units = select(c, "academic_units", "id");
        users = select(c, "users", "id");
        profilesByUser = new LinkedHashMap<>();
        for (Map<String, Object> p : select(c, "researcher_profiles", "user_id")) {
            profilesByUser.put(Db.uuid(p.get("user_id")), p);
        }
        formEntries = select(c, "form_entries", "user_id, category, sort_order, created_at, id");
        formEntries.forEach(r -> r.put("data", parseJson(r.get("data"))));
        staged = select(c, "staged_publications", "user_id, created_at, id", Set.of("raw_data"));
        staged.forEach(r -> r.put("metrics_ext", Json.map(str(r.get("metrics_ext")))));
        authors = select(c, "publication_authors", "staged_publication_id, author_order, id");
        rejected = select(c, "rejected_publications", "user_id, created_at, id");
        harvests = select(c, "external_harvest_requests", "user_id, created_at, id");
        harvests.forEach(r -> {
            r.put("payload_snapshot", Json.map(str(r.get("payload_snapshot"))));
            r.put("source_progress", Json.map(str(r.get("source_progress"))));
        });
        metricSnapshots = select(c, "researcher_metric_snapshots", "user_id, source, snapshot_at, id");
        externalIdentifiers = select(c, "external_identifier", "owner_type, owner_id, scheme, id", Set.of("value_enc"));
        pendingUsers = select(c, "pending_users", "id");
        fingerprint = Db.scalar(c, "select md5(string_agg(t, '|' order by t)) from ("
                + "select 'u' || count(*) || max(id::text) as t from users union all "
                + "select 'f' || count(*) || coalesce(max(updated_at)::text, '') from form_entries union all "
                + "select 's' || count(*) || coalesce(max(updated_at)::text, '') from staged_publications) x");
        c.commit();
    }

    public static SourceData read(Connection readOnlySource) throws SQLException {
        return new SourceData(readOnlySource);
    }

    private static List<Map<String, Object>> select(Connection c, String table, String order) throws SQLException {
        return select(c, table, order, Set.of());
    }

    /** Selects all existing columns except {@code skip}; empty list when the table is absent. */
    private static List<Map<String, Object>> select(Connection c, String table, String order, Set<String> skip)
            throws SQLException {
        Set<String> cols = Db.columns(c, table);
        if (cols.isEmpty()) {
            return new ArrayList<>();
        }
        String list = cols.stream().filter(x -> !skip.contains(x)).sorted()
                .map(x -> cols.contains(x) ? "\"" + x + "\"" : x).collect(Collectors.joining(", "));
        String safeOrder = java.util.Arrays.stream(order.split(","))
                .map(String::strip).filter(o -> cols.contains(o)).collect(Collectors.joining(", "));
        List<Map<String, Object>> rows = Db.rows(c, "select " + list + " from " + table
                + (safeOrder.isEmpty() ? "" : " order by " + safeOrder));
        rows.forEach(r -> r.replaceAll((k, v) -> v instanceof org.postgresql.util.PGobject pg ? pg.getValue() : v));
        return new ArrayList<>(rows);
    }

    private static Object parseJson(Object v) {
        if (v == null) {
            return new LinkedHashMap<String, Object>();
        }
        Object o = Json.parse(v.toString());
        return o instanceof Map<?, ?> ? o : new LinkedHashMap<String, Object>();
    }

    private static String str(Object o) {
        return o == null ? null : o.toString();
    }

    private final Map<String, Map<Object, List<Map<String, Object>>>> indexes = new java.util.HashMap<>();

    /** Rows of {@code table} grouped by the string value of {@code column} (built once; avoids O(n²) scans). */
    public List<Map<String, Object>> by(String table, String column, Object value) {
        Map<Object, List<Map<String, Object>>> idx = indexes.computeIfAbsent(table + "." + column, k -> {
            Map<Object, List<Map<String, Object>>> m = new java.util.HashMap<>();
            for (Map<String, Object> r : rows(table)) {
                m.computeIfAbsent(String.valueOf(r.get(column)), x -> new ArrayList<>()).add(r);
            }
            return m;
        });
        return idx.getOrDefault(String.valueOf(value), List.of());
    }

    private List<Map<String, Object>> rows(String table) {
        return switch (table) {
            case "form_entries" -> formEntries;
            case "staged_publications" -> staged;
            case "publication_authors" -> authors;
            case "external_harvest_requests" -> harvests;
            case "researcher_metric_snapshots" -> metricSnapshots;
            default -> throw new IllegalArgumentException(table);
        };
    }

    public Map<String, Object> profile(UUID userId) {
        return profilesByUser.get(userId);
    }

    public Map<UUID, Map<String, Object>> usersById() {
        Map<UUID, Map<String, Object>> m = new LinkedHashMap<>();
        users.forEach(u -> m.put(Db.uuid(u.get("id")), u));
        return m;
    }
}
