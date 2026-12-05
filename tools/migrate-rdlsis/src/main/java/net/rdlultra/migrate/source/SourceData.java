package net.rdlultra.migrate.source;

import net.rdlultra.migrate.Db;
import net.rdlultra.migrate.Json;

import java.sql.Connection;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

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

    /** Builds the in-memory view from raw tables (read live or restored from an encrypted snapshot). */
    public SourceData(SourceTables t) {
        units = t.rows("academic_units");
        users = t.rows("users");
        profilesByUser = new LinkedHashMap<>();
        for (Map<String, Object> p : t.rows("researcher_profiles")) {
            profilesByUser.put(Db.uuid(p.get("user_id")), p);
        }
        formEntries = t.rows("form_entries");
        formEntries.forEach(r -> r.put("data", parseJson(r.get("data"))));
        staged = t.rows("staged_publications");
        staged.forEach(r -> r.put("metrics_ext", Json.map(str(r.get("metrics_ext")))));
        authors = t.rows("publication_authors");
        rejected = t.rows("rejected_publications");
        harvests = t.rows("external_harvest_requests");
        harvests.forEach(r -> {
            r.put("payload_snapshot", Json.map(str(r.get("payload_snapshot"))));
            r.put("source_progress", Json.map(str(r.get("source_progress"))));
        });
        metricSnapshots = t.rows("researcher_metric_snapshots");
        externalIdentifiers = t.rows("external_identifier");
        pendingUsers = t.rows("pending_users");
        fingerprint = t.fingerprint();
    }

    public static SourceData read(Connection readOnlySource) throws SQLException {
        return new SourceData(SourceTables.read(readOnlySource));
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
