package net.rdlultra.migrate.source;

import net.rdlultra.migrate.Db;

import java.sql.Connection;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * The raw rdl-sis rows the migration reads, exactly as JDBC returned them (jsonb as text), taken in
 * one read-only REPEATABLE READ transaction. This is also the content of an encrypted snapshot
 * ({@link net.rdlultra.migrate.panel.Snapshot}): the panel reads the source once and plans/migrates
 * from the snapshot, so the containers that write Ultra never see the source credentials.
 */
public final class SourceTables {

    /** table → ORDER BY columns (filtered to existing ones) and columns never read. */
    public record Spec(String table, String order, Set<String> skip) {
    }

    public static final List<Spec> SPECS = List.of(
            new Spec("academic_units", "id", Set.of()),
            new Spec("users", "id", Set.of()),
            new Spec("researcher_profiles", "user_id", Set.of()),
            new Spec("form_entries", "user_id, category, sort_order, created_at, id", Set.of()),
            new Spec("staged_publications", "user_id, created_at, id", Set.of("raw_data")),
            new Spec("publication_authors", "staged_publication_id, author_order, id", Set.of()),
            new Spec("rejected_publications", "user_id, created_at, id", Set.of()),
            new Spec("external_harvest_requests", "user_id, created_at, id", Set.of()),
            new Spec("researcher_metric_snapshots", "user_id, source, snapshot_at, id", Set.of()),
            new Spec("external_identifier", "owner_type, owner_id, scheme, id", Set.of("value_enc")),
            new Spec("pending_users", "id", Set.of()));

    private final Map<String, List<Map<String, Object>>> tables;
    private final String fingerprint;

    public SourceTables(Map<String, List<Map<String, Object>>> tables, String fingerprint) {
        this.tables = tables;
        this.fingerprint = fingerprint;
    }

    public static SourceTables read(Connection c) throws SQLException {
        c.commit();
        c.setTransactionIsolation(Connection.TRANSACTION_REPEATABLE_READ);
        Map<String, List<Map<String, Object>>> t = new LinkedHashMap<>();
        for (Spec s : SPECS) {
            t.put(s.table(), select(c, s.table(), s.order(), s.skip()));
        }
        String fp = Db.scalar(c, "select md5(string_agg(t, '|' order by t)) from ("
                + "select 'u' || count(*) || max(id::text) as t from users union all "
                + "select 'f' || count(*) || coalesce(max(updated_at)::text, '') from form_entries union all "
                + "select 's' || count(*) || coalesce(max(updated_at)::text, '') from staged_publications) x");
        c.commit();
        return new SourceTables(t, fp);
    }

    /** Mutable copies of the rows of a table (empty when the table was absent in the source). */
    public List<Map<String, Object>> rows(String table) {
        List<Map<String, Object>> out = new ArrayList<>();
        for (Map<String, Object> r : tables.getOrDefault(table, List.of())) {
            out.add(new LinkedHashMap<>(r));
        }
        return out;
    }

    public Map<String, List<Map<String, Object>>> tables() {
        return tables;
    }

    public String fingerprint() {
        return fingerprint;
    }

    public Map<String, Integer> counts() {
        Map<String, Integer> m = new LinkedHashMap<>();
        tables.forEach((k, v) -> m.put(k, v.size()));
        return m;
    }

    /** Selects all existing columns except {@code skip}; empty list when the table is absent. */
    private static List<Map<String, Object>> select(Connection c, String table, String order, Set<String> skip)
            throws SQLException {
        Set<String> cols = Db.columns(c, table);
        if (cols.isEmpty()) {
            return new ArrayList<>();
        }
        String list = cols.stream().filter(x -> !skip.contains(x)).sorted()
                .map(x -> "\"" + x + "\"").collect(Collectors.joining(", "));
        String safeOrder = Arrays.stream(order.split(","))
                .map(String::strip).filter(cols::contains).collect(Collectors.joining(", "));
        List<Map<String, Object>> rows = Db.rows(c, "select " + list + " from " + table
                + (safeOrder.isEmpty() ? "" : " order by " + safeOrder));
        rows.forEach(r -> r.replaceAll((k, v) -> v instanceof org.postgresql.util.PGobject pg ? pg.getValue() : v));
        return new ArrayList<>(rows);
    }
}
