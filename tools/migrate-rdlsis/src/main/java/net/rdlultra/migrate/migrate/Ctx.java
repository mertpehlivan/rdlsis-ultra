package net.rdlultra.migrate.migrate;

import net.rdlultra.migrate.Db;
import net.rdlultra.migrate.Issues;
import net.rdlultra.migrate.Json;
import net.rdlultra.migrate.Settings;
import net.rdlultra.migrate.Text;
import net.rdlultra.migrate.catalog.Catalog;
import net.rdlultra.migrate.catalog.RefData;
import net.rdlultra.migrate.catalog.Validator;
import net.rdlultra.migrate.source.SourceData;
import net.rdlultra.migrate.target.MapStore;

import java.sql.Connection;
import java.sql.SQLException;
import java.time.Instant;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.UUID;

/** Shared state of one migration run. */
public final class Ctx {

    public enum Outcome { CREATED, UPDATED, UNCHANGED, CONFLICT }

    public interface Writer {
        void insert(UUID id) throws SQLException;

        void update(UUID id) throws SQLException;
    }

    public final Settings settings;
    public final SourceData src;
    public final Connection target;
    public final MapStore map;
    public final Issues issues;
    public final Catalog catalog;
    public final RefData ref;
    public final Validator validator;
    public final Mapping mapping;
    /** Administrator code-mapping decisions (panel wizard) and the gaps found in this run. */
    public CodeMap codeMap = CodeMap.empty();
    public final Instant now = Instant.now();
    /** Phase → outcome → count. */
    public final Map<String, Map<String, Integer>> counts = new LinkedHashMap<>();
    /** Whether commits are allowed (false for plan). */
    public final boolean commit;

    // shared lookups filled by earlier phases
    /** rdl-sis unit id → canonical Ultra unit id (duplicates merged). */
    public final Map<UUID, UUID> unitCanonical = new HashMap<>();
    /** migrated person ids (users and pending users). */
    public final Set<UUID> persons = new HashSet<>();
    /** person id → primary unit (after canonicalisation). */
    public final Map<UUID, UUID> primaryUnit = new HashMap<>();
    /** person id → display name. */
    public final Map<UUID, String> personName = new HashMap<>();
    /** person id → given, family. */
    public final Map<UUID, String[]> personNames = new HashMap<>();
    /** old person slug (rdl-sis) → person id, for redirects. */
    public final Map<String, UUID> legacySlugs = new LinkedHashMap<>();
    /** form entry / staged id → outcome tag for the difference report. */
    public final Map<String, String> claimOutcome = new HashMap<>();
    /** form entry id → publication id (claims that became publications). */
    public final Map<UUID, UUID> claimPublication = new HashMap<>();

    private int sinceCommit;

    public Ctx(Settings settings, SourceData src, Connection target, MapStore map, Issues issues, Catalog catalog,
               RefData ref, Mapping mapping, boolean commit) {
        this.settings = settings;
        this.src = src;
        this.target = target;
        this.map = map;
        this.issues = issues;
        this.catalog = catalog;
        this.ref = ref;
        this.validator = new Validator(ref);
        this.mapping = mapping;
        this.commit = commit;
    }

    public void count(String phase, String key) {
        counts.computeIfAbsent(phase, k -> new TreeMap<>()).merge(key, 1, Integer::sum);
    }

    /** Commit every N writes so an interrupted run resumes where it stopped (plan never commits). */
    public void tick() throws SQLException {
        if (commit && ++sinceCommit >= 500) {
            target.commit();
            sinceCommit = 0;
        }
    }

    public void commitNow() throws SQLException {
        if (commit) {
            target.commit();
            sinceCommit = 0;
        }
    }

    /**
     * Idempotent write of one migrated entity. Unchanged checksum → no write. Changed checksum →
     * update, unless the Ultra row was edited after migration ({@code version > 0}); then the Ultra
     * edit wins and a CONFLICT issue is recorded.
     */
    public Outcome sync(String phase, String entity, String oldId, String table, Object payload, UUID preferredId,
                        Writer writer) throws SQLException {
        String checksum = Text.sha256(Json.canonical(payload));
        MapStore.Entry e = map.get(entity, oldId);
        Outcome o;
        if (e == null) {
            UUID id = preferredId != null ? preferredId : Text.uuid7();
            if (table != null && exists(table, id)) {
                // the row exists (e.g. created by an earlier run whose map write was lost, or by Ultra
                // itself for a preserved UUID); adopt it instead of failing on the primary key
                if (edited(table, id)) {
                    issues.add(entity, oldId, null, "TARGET_ROW_EXISTS_EDITED", Issues.Severity.CONFLICT, null,
                            "Ultra already has row " + id + " edited after creation; kept Ultra's version");
                    map.put(entity, oldId, id, checksum);
                    count(phase, entity + ".conflict");
                    return Outcome.CONFLICT;
                }
                writer.update(id);
                o = Outcome.UPDATED;
            } else {
                writer.insert(id);
                o = Outcome.CREATED;
            }
            map.put(entity, oldId, id, checksum);
        } else if (e.checksum().equals(checksum)) {
            map.touch(entity, oldId);
            o = Outcome.UNCHANGED;
        } else if (table != null && edited(table, e.newId())) {
            issues.add(entity, oldId, null, "EDITED_IN_ULTRA", Issues.Severity.CONFLICT, null,
                    "source changed since last run but Ultra row " + e.newId() + " was edited; not overwritten");
            o = Outcome.CONFLICT;
        } else {
            if (table != null && !exists(table, e.newId())) {
                writer.insert(e.newId());
            } else {
                writer.update(e.newId());
            }
            map.put(entity, oldId, e.newId(), checksum);
            o = Outcome.UPDATED;
        }
        count(phase, entity + "." + o.name().toLowerCase(java.util.Locale.ROOT));
        tick();
        return o;
    }

    private final Map<String, Boolean> hasVersion = new HashMap<>();

    private boolean exists(String table, UUID id) throws SQLException {
        return Db.count(target, "select count(*) from " + table + " where id = ?", id) > 0;
    }

    private boolean edited(String table, UUID id) throws SQLException {
        boolean v = hasVersion.computeIfAbsent(table, t -> {
            try {
                return Db.columns(target, t).contains("version");
            } catch (SQLException ex) {
                throw new IllegalStateException(ex);
            }
        });
        return v && Db.count(target, "select count(*) from " + table + " where id = ? and version > 0", id) > 0;
    }

    public UUID canonicalUnit(UUID rdlUnit) {
        return rdlUnit == null ? null : unitCanonical.get(rdlUnit);
    }
}
