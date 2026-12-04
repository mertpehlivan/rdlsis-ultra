package net.rdlultra.analytics.internal;

import net.rdlultra.analytics.AnalyticsMaintenance;
import net.rdlultra.audit.AuditEntry;
import net.rdlultra.audit.AuditLog;
import net.rdlultra.shared.domain.Ids;
import net.rdlultra.shared.json.Json;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.sql.Timestamp;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;

/**
 * Projector of the analytics read model (istatistik.md §3.1). State-based: an event only names
 * the aggregate; the projector re-reads it from the domain tables and rewrites its fact rows.
 * Re-running a projection is idempotent. A transaction-scoped advisory lock serialises
 * projections so that two concurrent events for the same aggregate cannot interleave
 * delete/insert; the later one always re-reads the newest committed state.
 */
@Service
class Projector implements AnalyticsMaintenance {

    private static final Logger log = LoggerFactory.getLogger(Projector.class);
    private static final long LOCK_KEY = 0x5244_4c55_4146_4331L; // "RDLUAFC1"
    private static final int CHUNK = 500;

    /**
     * Fact families: table name → (statement, key column, aggregate kind). Projected in declaration order, so a
     * statement may read the facts of the same aggregate declared before it ({@code {P}} = f_ or rc_).
     */
    enum Fact {
        WORK("work", ProjectionSql.WORK, "work_id", Agg.WORK),
        WORK_CITATION("work_citation", ProjectionSql.WORK_CITATION, "work_id", Agg.WORK),
        WORK_CITATION_YEAR("work_citation_year", ProjectionSql.WORK_CITATION_YEAR, "work_id", Agg.WORK),
        WORK_QUARTILE("work_quartile", ProjectionSql.WORK_QUARTILE, "work_id", Agg.WORK),
        WORK_INDEX("work_index", ProjectionSql.WORK_INDEX, "work_id", Agg.WORK),
        // after the work facts above: its rows carry their per-work values (§6.4)
        WORK_AUTHOR("work_author", ProjectionSql.WORK_AUTHOR, "work_id", Agg.WORK),
        PERSON_PERIOD("person_period", ProjectionSql.PERSON_PERIOD, "person_id", Agg.PERSON),
        DATA_QUALITY("data_quality", ProjectionSql.DATA_QUALITY, "person_id", Agg.PERSON),
        RECORD("record", ProjectionSql.RECORD, "record_id", Agg.RECORD),
        RECORD_MEMBER("record_member", ProjectionSql.RECORD_MEMBER, "record_id", Agg.RECORD);

        final String table;
        final String sql;
        final String key;
        final Agg agg;

        Fact(String table, String sql, String key, Agg agg) {
            this.table = table;
            this.sql = sql;
            this.key = key;
            this.agg = agg;
        }
    }

    enum Agg { WORK, PERSON, RECORD }

    private final JdbcTemplate jdbc;
    private final DataVersions versions;
    private final AuditLog audit;

    Projector(JdbcTemplate jdbc, DataVersions versions, AuditLog audit) {
        this.jdbc = jdbc;
        this.versions = versions;
        this.audit = audit;
    }

    // ------------------------------------------------------------------ aggregate projections

    @Transactional
    public void projectWorks(Collection<UUID> ids) {
        if (ids.isEmpty()) {
            return;
        }
        lock();
        Set<UUID> people = new LinkedHashSet<>();
        for (List<UUID> chunk : chunks(ids)) {
            String arr = array(chunk);
            people.addAll(jdbc.queryForList("SELECT DISTINCT person_id FROM f_work_author WHERE work_id = ANY(?::uuid[])",
                    UUID.class, arr));
            people.addAll(jdbc.queryForList("""
                    SELECT DISTINCT person_id FROM publication_contributor
                    WHERE publication_id = ANY(?::uuid[]) AND person_id IS NOT NULL""", UUID.class, arr));
            rewrite(Agg.WORK, arr);
        }
        projectDataQuality(people);
        versions.bump("pub", "cit", "dq");
    }

    @Transactional
    public void projectRecords(Collection<UUID> ids) {
        if (ids.isEmpty()) {
            return;
        }
        lock();
        for (List<UUID> chunk : chunks(ids)) {
            rewrite(Agg.RECORD, array(chunk));
        }
        versions.bump("rec");
    }

    /** A person changed (memberships, titles, identifiers…): staff facts and every attribution of the person. */
    @Transactional
    public void projectPersons(Collection<UUID> ids) {
        if (ids.isEmpty()) {
            return;
        }
        lock();
        for (List<UUID> chunk : chunks(ids)) {
            String arr = array(chunk);
            rewrite(Agg.PERSON, arr);
            Set<UUID> works = new LinkedHashSet<>(jdbc.queryForList(
                    "SELECT DISTINCT publication_id FROM publication_contributor WHERE person_id = ANY(?::uuid[])", UUID.class, arr));
            works.addAll(jdbc.queryForList("SELECT DISTINCT work_id FROM f_work_author WHERE person_id = ANY(?::uuid[])",
                    UUID.class, arr));
            for (List<UUID> w : chunks(works)) {
                rewrite(Agg.WORK, array(w));
            }
            Set<UUID> records = new LinkedHashSet<>(jdbc.queryForList(
                    "SELECT DISTINCT record_id FROM record_participant WHERE person_id = ANY(?::uuid[])", UUID.class, arr));
            records.addAll(jdbc.queryForList("SELECT DISTINCT record_id FROM f_record_member WHERE person_id = ANY(?::uuid[])",
                    UUID.class, arr));
            for (List<UUID> r : chunks(records)) {
                rewrite(Agg.RECORD, array(r));
            }
        }
        versions.bump("staff", "pub", "cit", "rec", "dq");
    }

    @Transactional
    public void projectDataQuality(Collection<UUID> personIds) {
        if (personIds.isEmpty()) {
            return;
        }
        lock();
        for (List<UUID> chunk : chunks(personIds)) {
            String arr = array(chunk);
            jdbc.update("DELETE FROM f_data_quality WHERE person_id = ANY(?::uuid[])", arr);
            insert(Fact.DATA_QUALITY, "f_data_quality", "f_record", arr);
        }
        versions.bump("dq");
    }

    /** Unit moved/renamed: refresh ltree paths everywhere (paths are denormalised for ltree scope queries). */
    @Transactional
    public void refreshUnitPaths() {
        lock();
        jdbc.update("UPDATE f_work_author a SET unit_path = u.path FROM org_unit u WHERE u.id = a.unit_id AND a.unit_path IS DISTINCT FROM u.path");
        jdbc.update("UPDATE f_work_author a SET cur_unit_path = u.path FROM org_unit u WHERE u.id = a.cur_unit_id AND a.cur_unit_path IS DISTINCT FROM u.path");
        jdbc.update("UPDATE f_person_period a SET unit_path = u.path FROM org_unit u WHERE u.id = a.unit_id AND a.unit_path IS DISTINCT FROM u.path");
        jdbc.update("UPDATE f_record_member a SET unit_path = u.path FROM org_unit u WHERE u.id = a.unit_id AND a.unit_path IS DISTINCT FROM u.path");
        jdbc.update("UPDATE f_record_member a SET cur_unit_path = u.path FROM org_unit u WHERE u.id = a.cur_unit_id AND a.cur_unit_path IS DISTINCT FROM u.path");
        jdbc.update("UPDATE f_data_quality a SET cur_unit_path = u.path FROM org_unit u WHERE u.id = a.cur_unit_id AND a.cur_unit_path IS DISTINCT FROM u.path");
        versions.bump("pub", "cit", "staff", "rec", "dq");
    }

    /** Persons whose memberships touch the given units (merge: lineage changes their attribution). */
    List<UUID> personsOfUnits(Collection<UUID> unitIds) {
        return jdbc.queryForList("SELECT DISTINCT person_id FROM affiliation WHERE unit_id = ANY(?::uuid[])",
                UUID.class, array(unitIds));
    }

    // ------------------------------------------------------------------ full rebuild & reconciliation

    @Override
    @Transactional
    public void rebuildAll() {
        lock();
        for (Fact f : Fact.values()) {
            jdbc.update("DELETE FROM f_" + f.table);
        }
        List<UUID> persons = jdbc.queryForList("SELECT id FROM person WHERE deleted_at IS NULL", UUID.class);
        // in publication-year order: a rebuild leaves the work facts physically clustered by year, so the year-range
        // scans of the work core read only the pages of those years (§6.4)
        List<UUID> works = jdbc.queryForList("SELECT id FROM publication WHERE deleted_at IS NULL ORDER BY year NULLS LAST, id",
                UUID.class);
        List<UUID> records = jdbc.queryForList("SELECT id FROM cv_record WHERE deleted_at IS NULL", UUID.class);
        for (List<UUID> c : chunks(persons)) {
            String arr = array(c);
            insert(Fact.PERSON_PERIOD, "f_person_period", "f_record", arr);
            insert(Fact.DATA_QUALITY, "f_data_quality", "f_record", arr);
        }
        for (List<UUID> c : chunks(works)) {
            insertAll(Agg.WORK, array(c), "f_");
        }
        for (List<UUID> c : chunks(records)) {
            insertAll(Agg.RECORD, array(c), "f_");
        }
        versions.bump("pub", "cit", "staff", "rec", "dq");
        log.info("Analytics facts rebuilt: {} persons, {} works, {} records", persons.size(), works.size(), records.size());
    }

    /**
     * Recomputes every fact table from the domain tables into temporary tables and compares them
     * row-by-row with the live facts (EXCEPT ALL both ways). Drifted aggregates are re-projected
     * when {@code repair} is true; every run is stored and drift raises an audited alert.
     */
    @Override
    @Transactional
    public ReconcileReport reconcile(boolean repair) {
        lock();
        UUID runId = Ids.newId();
        Instant started = Instant.now();
        List<UUID> persons = jdbc.queryForList("SELECT id FROM person WHERE deleted_at IS NULL", UUID.class);
        List<UUID> works = jdbc.queryForList("SELECT id FROM publication WHERE deleted_at IS NULL", UUID.class);
        List<UUID> records = jdbc.queryForList("SELECT id FROM cv_record WHERE deleted_at IS NULL", UUID.class);
        for (Fact f : Fact.values()) {
            jdbc.execute("CREATE TEMP TABLE IF NOT EXISTS rc_" + f.table + " (LIKE f_" + f.table + ") ON COMMIT DROP");
            jdbc.execute("TRUNCATE rc_" + f.table);
        }
        for (List<UUID> c : chunks(persons)) {
            String arr = array(c);
            insert(Fact.PERSON_PERIOD, "rc_person_period", "rc_record", arr);
            insert(Fact.DATA_QUALITY, "rc_data_quality", "rc_record", arr);
        }
        for (List<UUID> c : chunks(works)) {
            insertAll(Agg.WORK, array(c), "rc_");
        }
        for (List<UUID> c : chunks(records)) {
            insertAll(Agg.RECORD, array(c), "rc_");
        }
        Map<String, Long> drift = new LinkedHashMap<>();
        Map<Agg, Set<UUID>> dirty = new LinkedHashMap<>();
        for (Fact f : Fact.values()) {
            String diff = "(SELECT * FROM f_" + f.table + " EXCEPT ALL SELECT * FROM rc_" + f.table + ") UNION ALL "
                    + "(SELECT * FROM rc_" + f.table + " EXCEPT ALL SELECT * FROM f_" + f.table + ")";
            List<UUID> keys = jdbc.queryForList("SELECT DISTINCT " + f.key + " FROM (" + diff + ") d", UUID.class);
            Long rows = jdbc.queryForObject("SELECT count(*) FROM (" + diff + ") d", Long.class);
            drift.put(f.table, rows == null ? 0 : rows);
            dirty.computeIfAbsent(f.agg, k -> new LinkedHashSet<>()).addAll(keys);
        }
        long total = drift.values().stream().mapToLong(Long::longValue).sum();
        int repaired = 0;
        if (total > 0) {
            log.warn("Analytics projection drift detected: {}", drift);
            audit.record(AuditEntry.of("analytics.reconcile.drift", "AnalyticsProjection", runId)
                    .withChanges(Map.copyOf(drift)));
            if (repair) {
                for (Map.Entry<Agg, Set<UUID>> e : dirty.entrySet()) {
                    repaired += e.getValue().size();
                    for (List<UUID> c : chunks(e.getValue())) {
                        rewrite(e.getKey(), array(c));
                    }
                }
                versions.bump("pub", "cit", "staff", "rec", "dq");
            }
        }
        jdbc.update("""
                INSERT INTO analytics_reconciliation_run (id, started_at, finished_at, drift, repaired, status)
                VALUES (?, ?, ?, ?::jsonb, ?, ?)""", runId, Timestamp.from(started), Timestamp.from(Instant.now()),
                Json.write(drift), repaired, total == 0 ? "CLEAN" : repair ? "REPAIRED" : "DRIFT");
        return new ReconcileReport(drift, repaired);
    }

    // ------------------------------------------------------------------ internals

    private void rewrite(Agg agg, String arr) {
        for (Fact f : Fact.values()) {
            if (f.agg == agg) {
                jdbc.update("DELETE FROM f_" + f.table + " WHERE " + f.key + " = ANY(?::uuid[])", arr);
            }
        }
        insertAll(agg, arr, "f_");
    }

    private void insertAll(Agg agg, String arr, String prefix) {
        for (Fact f : Fact.values()) {
            if (f.agg == agg) {
                insert(f, prefix + f.table, prefix + "record", arr);
            }
        }
    }

    private void insert(Fact f, String target, String recordTable, String arr) {
        String prefix = target.startsWith("rc_") ? "rc_" : "f_";
        String sql = f.sql.replace("{T}", target).replace("{R}", recordTable).replace("{P}", prefix);
        int params = (int) sql.chars().filter(ch -> ch == '?').count();
        Object[] args = new Object[params];
        java.util.Arrays.fill(args, arr);
        jdbc.update(sql, args);
    }

    private void lock() {
        jdbc.queryForObject("SELECT pg_advisory_xact_lock(?)", Object.class, LOCK_KEY);
    }

    static String array(Collection<UUID> ids) {
        return ids.stream().map(UUID::toString).collect(Collectors.joining(",", "{", "}"));
    }

    private static List<List<UUID>> chunks(Collection<UUID> ids) {
        List<UUID> all = new ArrayList<>(new LinkedHashSet<>(ids));
        List<List<UUID>> out = new ArrayList<>();
        for (int i = 0; i < all.size(); i += CHUNK) {
            out.add(all.subList(i, Math.min(all.size(), i + CHUNK)));
        }
        return out;
    }
}
