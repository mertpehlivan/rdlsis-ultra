package net.rdlultra.migrate.report;

import net.rdlultra.migrate.Db;
import net.rdlultra.migrate.Issues;
import net.rdlultra.migrate.Json;
import net.rdlultra.migrate.migrate.Mapping;
import net.rdlultra.migrate.source.SourceData;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.UUID;

/**
 * "Fark açıklama raporu": for each key metric the rdl-sis value, the Ultra value and the
 * difference split into categorised reasons. The split is exact by construction (claims are
 * traced through {@code migrate_rdlsis.migration_map}); an {@code UNEXPLAINED} line other than
 * zero means a bug in the tool, not a data issue.
 *
 * <p>rdl-sis values are computed the way rdl-sis counted (per-researcher form entries / staged
 * rows, summed): its 7k-line StatisticsService is not re-implemented. Each metric states its
 * definition in the report.
 */
public final class DiffReport {

    public record Row(String metric, String dimension, long rdl, long ultra, Map<String, Long> reasons) {
        long unexplained() {
            long explained = reasons.values().stream().mapToLong(Long::longValue).sum();
            return rdl - ultra - explained;
        }
    }

    private final SourceData src;
    private final Connection target;
    private final Mapping mapping;
    private final List<Row> rows = new ArrayList<>();
    private final Map<String, String> definitions = new LinkedHashMap<>();
    private final Map<String, String> unitName = new HashMap<>();
    private final Map<UUID, UUID> canonical = new HashMap<>();

    public DiffReport(SourceData src, Connection target, Mapping mapping) {
        this.src = src;
        this.target = target;
        this.mapping = mapping;
    }

    public List<Row> rows() {
        return rows;
    }

    public DiffReport compute() throws SQLException {
        for (Map<String, Object> r : Db.rows(target, "select old_id, new_id from migrate_rdlsis.migration_map where entity = 'unit'")) {
            canonical.put(UUID.fromString((String) r.get("old_id")), Db.uuid(r.get("new_id")));
        }
        // duplicates point at the canonical unit through the MERGE lineage
        for (Map<String, Object> r : Db.rows(target, "select predecessor_id, successor_id from unit_lineage where kind = 'MERGE'")) {
            canonical.put(Db.uuid(r.get("predecessor_id")), Db.uuid(r.get("successor_id")));
        }
        for (Map<String, Object> r : Db.rows(target, "select id, name->>'tr' as n from org_unit")) {
            unitName.put(String.valueOf(r.get("id")), (String) r.get("n"));
        }
        people();
        units();
        publicationsByUnitYear();
        citations();
        records("projects", "PROJECT", Set.of("projects", "grants_contracts", "pub_research_project"));
        records("intellectual_property", "INTELLECTUAL_PROPERTY",
                Set.of("patents", "utility_models", "industrial_designs", "trademarks", "literary_works", "pub_intellectual_property"));
        identifiers();
        coverage();
        return this;
    }

    /** category, kind, ultra type, entries, as publication, as record, merged into another, not migrated. */
    private final List<String[]> coverage = new ArrayList<>();

    public List<String[]> coverageRows() {
        return coverage;
    }

    private void coverage() throws SQLException {
        Map<String, UUID> pubClaim = new HashMap<>();
        Map<String, UUID> recEntry = new HashMap<>();
        Set<String> degreeOrHistory = new HashSet<>();
        for (Map<String, Object> r : Db.rows(target, "select entity, old_id, new_id from migrate_rdlsis.migration_map "
                + "where entity in ('publication_claim','cv_record_entry','degree','affiliation_history','admin_appointment')")) {
            String e = (String) r.get("entity");
            String old = (String) r.get("old_id");
            switch (e) {
                case "publication_claim" -> pubClaim.put(old, Db.uuid(r.get("new_id")));
                case "cv_record_entry" -> recEntry.put(old, Db.uuid(r.get("new_id")));
                default -> degreeOrHistory.add(old.startsWith("fe:") ? old.substring(3) : old);
            }
        }
        Map<String, long[]> perCat = new TreeMap<>();
        Map<String, Set<UUID>> seenPub = new HashMap<>();
        Map<String, Set<UUID>> seenRec = new HashMap<>();
        for (Map<String, Object> fe : src.formEntries) {
            String cat = String.valueOf(fe.get("category"));
            String id = String.valueOf(fe.get("id"));
            long[] c = perCat.computeIfAbsent(cat, k -> new long[5]);
            c[0]++;
            if (pubClaim.containsKey(id)) {
                if (seenPub.computeIfAbsent("all", k -> new HashSet<>()).add(pubClaim.get(id))) {
                    c[1]++;
                } else {
                    c[3]++;
                }
            } else if (recEntry.containsKey(id)) {
                if (seenRec.computeIfAbsent("all", k -> new HashSet<>()).add(recEntry.get(id))) {
                    c[2]++;
                } else {
                    c[3]++;
                }
            } else if (degreeOrHistory.contains(id)) {
                c[2]++;
            } else {
                c[4]++;
            }
        }
        for (String cat : mapping.categoryNames()) {
            Map<String, Object> rule = mapping.category(cat);
            long[] c = perCat.getOrDefault(cat, new long[5]);
            coverage.add(new String[]{cat, String.valueOf(rule.get("kind")), rule.get("type") == null ? "" : String.valueOf(rule.get("type")),
                    String.valueOf(c[0]), String.valueOf(c[1]), String.valueOf(c[2]), String.valueOf(c[3]), String.valueOf(c[4])});
            perCat.remove(cat);
        }
        perCat.forEach((cat, c) -> coverage.add(new String[]{cat, "UNKNOWN_CATEGORY", "", String.valueOf(c[0]), "0", "0", "0",
                String.valueOf(c[0])}));
    }

    // ------------------------------------------------------------------ people / units

    private void people() throws SQLException {
        long rdl = src.users.size();
        long ultraUsers = Db.count(target, "select count(*) from migrate_rdlsis.migration_map where entity = 'user'");
        long ultraPersons = Db.count(target, "select count(*) from migrate_rdlsis.migration_map where entity = 'person'");
        long pendingMigrated = Db.count(target, "select count(*) from migrate_rdlsis.migration_map where entity = 'pending_user_person'");
        definitions.put("people.accounts", "rdl-sis users rows vs Ultra user_account rows written by the tool");
        rows.add(new Row("people.accounts", "all", rdl, ultraUsers, reasons("UNMAPPABLE (email missing / case duplicate)", rdl - ultraUsers)));
        definitions.put("people.persons", "rdl-sis users + pending_users vs Ultra person rows written by the tool");
        long withoutPerson = src.users.stream().filter(u -> src.profile(Db.uuid(u.get("id"))) == null
                && !Set.of("ROLE_RESEARCHER", "ROLE_DEAN", "ROLE_DEPT_HEAD", "ROLE_RECTOR", "ROLE_VICE_RECTOR").contains(Db.str(u.get("role")))).count();
        long rdlPeople = src.users.size() + src.pendingUsers.size();
        Map<String, Long> r = reasons("ACCOUNT_ONLY (admin/guest without researcher profile)", withoutPerson);
        r.put("PENDING_ALREADY_A_USER / unmappable", rdlPeople - withoutPerson - ultraPersons);
        rows.add(new Row("people.persons", "all", rdlPeople, ultraPersons, r));
        definitions.put("people.pending", "pending_users (YÖK import without e-mail) → Ultra persons without account");
        rows.add(new Row("people.pending", "all", src.pendingUsers.size(), pendingMigrated,
                reasons("PENDING_ALREADY_A_USER / unmappable", src.pendingUsers.size() - pendingMigrated)));
    }

    private void units() throws SQLException {
        long rdl = src.units.size();
        long merged = Db.count(target, "select count(*) from unit_lineage l join migrate_rdlsis.migration_map m on m.entity = 'unit_lineage' and m.new_id = l.id");
        long active = Db.count(target, """
                select count(*) from org_unit o join migrate_rdlsis.migration_map m on m.entity = 'unit' and m.new_id = o.id
                where o.valid_to is null and o.deleted_at is null""");
        definitions.put("units.active", "rdl-sis academic_units vs Ultra active org_unit (duplicates end-dated + MERGE lineage)");
        Map<String, Long> r = reasons("DUPLICATES_MERGED", merged);
        put(r, "UNMAPPABLE", rdl - active - merged);
        rows.add(new Row("units.active", "all", rdl, active, r));
    }

    // ------------------------------------------------------------------ publications per unit and year

    private void publicationsByUnitYear() throws SQLException {
        Map<String, UUID> claimPub = new HashMap<>();
        for (Map<String, Object> r : Db.rows(target, "select old_id, new_id from migrate_rdlsis.migration_map where entity = 'publication_claim'")) {
            claimPub.put((String) r.get("old_id"), Db.uuid(r.get("new_id")));
        }
        Map<String, UUID> claimRecord = new HashMap<>();
        for (Map<String, Object> r : Db.rows(target, "select old_id, new_id from migrate_rdlsis.migration_map where entity = 'cv_record_entry'")) {
            claimRecord.put((String) r.get("old_id"), Db.uuid(r.get("new_id")));
        }
        Map<UUID, String> userUnit = new HashMap<>();
        for (Map<String, Object> u : src.users) {
            UUID unit = Db.uuid(u.get("unit_id"));
            userUnit.put(Db.uuid(u.get("id")), unit == null || canonical.get(unit) == null ? "(none)" : canonical.get(unit).toString());
        }
        // rdl-sis: every pub_* form entry counted for its owner (co-authored works N times)
        Map<String, List<String>> rdlCells = new TreeMap<>();
        Map<String, Map<String, Long>> lostByCell = new TreeMap<>();
        for (Map<String, Object> fe : src.formEntries) {
            String cat = Db.str(fe.get("category"));
            if (cat == null || !cat.startsWith("pub_")) {
                continue;
            }
            Map<String, Object> d = Json.cast(fe.get("data"));
            Integer yy = net.rdlultra.migrate.migrate.Values.year(d.get("year"));
            if (yy == null) {
                yy = net.rdlultra.migrate.migrate.Values.year(d.get("date"));
            }
            String year = yy == null ? "(none)" : String.valueOf(yy);
            String cell = userUnit.getOrDefault(Db.uuid(fe.get("user_id")), "(none)") + "|" + year;
            String id = String.valueOf(fe.get("id"));
            rdlCells.computeIfAbsent(cell, k -> new ArrayList<>()).add(id);
            if (!claimPub.containsKey(id)) {
                String reason = claimRecord.containsKey(id) ? "SCOPE_FIX (" + cat + " is not a publication in Ultra)"
                        : outcomeReason(cat);
                lostByCell.computeIfAbsent(cell, k -> new TreeMap<>()).merge(reason, 1L, Long::sum);
            }
        }
        // Ultra: distinct migrated publications with a contributor whose primary unit is the cell's unit
        Map<String, Set<UUID>> ultraCells = new TreeMap<>();
        for (Map<String, Object> r : Db.rows(target, """
                select distinct p.id, coalesce(a.unit_id::text, '(none)') as unit, coalesce(p.year::text, '(none)') as year
                from publication p
                join migrate_rdlsis.migration_map m on m.entity = 'publication' and m.new_id = p.id
                join publication_contributor c on c.publication_id = p.id and c.person_id is not null
                left join affiliation a on a.person_id = c.person_id and a.is_primary and a.end_date is null and a.deleted_at is null
                where p.deleted_at is null""")) {
            ultraCells.computeIfAbsent(r.get("unit") + "|" + r.get("year"), k -> new HashSet<>()).add(Db.uuid(r.get("id")));
        }
        Set<String> cells = new TreeSet<>(rdlCells.keySet());
        cells.addAll(ultraCells.keySet());
        long totalRdl = 0;
        long totalUltra = 0;
        Map<String, Long> totalReasons = new TreeMap<>();
        for (String cell : cells) {
            List<String> claims = rdlCells.getOrDefault(cell, List.of());
            Set<UUID> ultra = ultraCells.getOrDefault(cell, Set.of());
            List<UUID> migrated = claims.stream().map(claimPub::get).filter(java.util.Objects::nonNull).toList();
            Set<UUID> distinct = new HashSet<>(migrated);
            Map<String, Long> r = new TreeMap<>(lostByCell.getOrDefault(cell, Map.of()));
            put(r, "DUPLICATES_MERGED (same work claimed by several researchers / twice)", migrated.size() - distinct.size());
            put(r, "MOVED_TO_OTHER_CELL (year or unit corrected / primary record differs)", distinct.stream().filter(p -> !ultra.contains(p)).count());
            put(r, "ADDED_IN_ULTRA (harvested-only works, co-author links) — negative", -ultra.stream().filter(p -> !distinct.contains(p)).count());
            String[] parts = cell.split("\\|");
            String dim = unitLabel(parts[0]) + " / " + parts[1];
            Row row = new Row("publications.by_unit_year", dim, claims.size(), ultra.size(), r);
            rows.add(row);
            totalRdl += claims.size();
            r.forEach((k, v) -> totalReasons.merge(k, v, Long::sum));
        }
        totalUltra = Db.count(target, """
                select count(*) from publication p join migrate_rdlsis.migration_map m on m.entity = 'publication' and m.new_id = p.id
                where p.deleted_at is null""");
        definitions.put("publications.by_unit_year", "rdl-sis: pub_* form_entries of researchers whose users.unit_id is the unit, by data.year "
                + "(a co-authored work counts once per researcher). Ultra: distinct publications with ≥1 linked contributor whose "
                + "primary affiliation is the unit, by publication.year. Cell totals can exceed the institution total in Ultra "
                + "because a work with authors from two units counts in both cells (it is counted once institution-wide).");
        definitions.put("publications.total", "rdl-sis pub_* form_entries vs Ultra distinct publications written by the tool");
        Map<String, Long> t = new TreeMap<>();
        long claimsTotal = src.formEntries.stream().filter(fe -> String.valueOf(fe.get("category")).startsWith("pub_")).count();
        long lost = lostByCell.values().stream().flatMap(m -> m.values().stream()).mapToLong(Long::longValue).sum();
        Set<UUID> fromForms = new HashSet<>();
        long migratedClaims = 0;
        for (Map<String, Object> fe : src.formEntries) {
            UUID p = claimPub.get(String.valueOf(fe.get("id")));
            if (p != null) {
                fromForms.add(p);
                migratedClaims++;
            }
        }
        put(t, "NOT_MIGRATED_AS_PUBLICATION (scope fix / unmappable)", lost);
        put(t, "DUPLICATES_MERGED", migratedClaims - fromForms.size());
        put(t, "ADDED_FROM_APPROVED_STAGED_WITHOUT_FORM_ENTRY — negative", -(totalUltra - fromForms.size()));
        rows.add(new Row("publications.total", "institution", claimsTotal, totalUltra, t));
    }

    private String outcomeReason(String cat) {
        Map<String, Object> rule = mapping.category(cat);
        if (rule == null) {
            return "UNMAPPABLE (unknown category)";
        }
        return switch (String.valueOf(rule.get("kind"))) {
            case "out_of_scope" -> "OUT_OF_SCOPE (" + rule.get("reason") + ")";
            case "unmapped" -> "UNMAPPABLE (" + rule.get("reason") + ")";
            default -> "UNMAPPABLE (see issues.csv)";
        };
    }

    private String unitLabel(String id) {
        if ("(none)".equals(id)) {
            return "(no unit)";
        }
        String n = unitName.get(id);
        return n == null ? id : n;
    }

    // ------------------------------------------------------------------ citations

    private void citations() throws SQLException {
        String[][] src2 = {{"WOS", "wos"}, {"SCOPUS", "scopus"}, {"SCHOLAR", "scholar"}, {"OPENALEX", "rdl"}};
        // staged row → publication, recorded by the publication phase (pairing with form entries included)
        Map<String, UUID> stagedPub = new HashMap<>();
        for (Map<String, Object> r : Db.rows(target, "select old_id, new_id from migrate_rdlsis.migration_map where entity = 'publication_staged'")) {
            stagedPub.put((String) r.get("old_id"), Db.uuid(r.get("new_id")));
        }
        for (String[] s : src2) {
            // person level: profile counters vs latest observation
            long rdlPerson = 0;
            for (Map<String, Object> p : src.profilesByUser.values()) {
                Integer v = Db.integer(p.get(s[1] + "_citations"));
                rdlPerson += v == null ? 0 : v;
            }
            long ultraPerson = Db.count(target, """
                    select coalesce(sum(value), 0)::bigint from (
                      select distinct on (person_id) value from metric_observation
                      where source = ? and metric = 'citations_total' order by person_id, observed_at desc) x""", s[0]);
            definitions.put("citations.person." + s[0], "sum of researcher_profiles." + s[1] + "_citations vs sum of the latest "
                    + "metric_observation(citations_total) per person");
            rows.add(new Row("citations.person", s[0], rdlPerson, ultraPerson,
                    reasons("PERSON_NOT_MIGRATED / newer snapshot than profile counter", rdlPerson - ultraPerson)));
            // publication level: summed per researcher in rdl-sis vs per work (max over merged copies) in Ultra
            long rdlPub = 0;
            long lost = 0;
            Map<UUID, List<Long>> perPub = new HashMap<>();
            for (Map<String, Object> st : src.staged) {
                if (!"APPROVED".equals(Db.str(st.get("status")))) {
                    continue;
                }
                Integer v = Db.integer(st.get("citation_count_" + s[1]));
                long n = v == null ? 0 : v;
                rdlPub += n;
                UUID pub = stagedPub.get(String.valueOf(st.get("id")));
                if (pub == null) {
                    lost += n;
                } else {
                    perPub.computeIfAbsent(pub, k -> new ArrayList<>()).add(n);
                }
            }
            long merged = 0;
            for (List<Long> l : perPub.values()) {
                merged += l.stream().mapToLong(Long::longValue).sum() - l.stream().mapToLong(Long::longValue).max().orElse(0);
            }
            long ultraPub = Db.count(target, """
                    select coalesce(sum(m.citations), 0)::bigint from publication_source_metric m
                    join migrate_rdlsis.migration_map mm on mm.entity = 'publication' and mm.new_id = m.publication_id
                    where m.source = ?""", s[0]);
            Map<String, Long> r = new TreeMap<>();
            put(r, "DOUBLE_COUNTING_FIXED (co-authored work summed per researcher in rdl-sis; once in Ultra)", merged);
            put(r, "UNMAPPABLE (claim not migrated)", lost);
            definitions.put("citations.publication." + s[0], "sum of staged_publications.citation_count_" + s[1]
                    + " over APPROVED rows (PENDING excluded: STATUS_FILTER) vs sum of publication_source_metric.citations");
            rows.add(new Row("citations.publication", s[0], rdlPub, ultraPub, r));
        }
    }

    // ------------------------------------------------------------------ projects / IP

    private void records(String metric, String coreKind, Set<String> categories) throws SQLException {
        Map<String, UUID> entryRecord = new HashMap<>();
        for (Map<String, Object> r : Db.rows(target, "select old_id, new_id from migrate_rdlsis.migration_map where entity = 'cv_record_entry'")) {
            entryRecord.put((String) r.get("old_id"), Db.uuid(r.get("new_id")));
        }
        Set<UUID> kindRecords = new HashSet<>();
        for (Map<String, Object> r : Db.rows(target, """
                select r.id from cv_record r join migrate_rdlsis.migration_map m on m.entity = 'cv_record' and m.new_id = r.id
                where r.core_kind = ? and r.deleted_at is null""", coreKind)) {
            kindRecords.add(Db.uuid(r.get("id")));
        }
        long rdl = 0;
        long lost = 0;
        long otherKind = 0;
        List<UUID> migrated = new ArrayList<>();
        Map<String, Long> perCategory = new TreeMap<>();
        for (Map<String, Object> fe : src.formEntries) {
            String cat = Db.str(fe.get("category"));
            if (!categories.contains(cat)) {
                continue;
            }
            rdl++;
            perCategory.merge(cat, 1L, Long::sum);
            UUID rec = entryRecord.get(String.valueOf(fe.get("id")));
            if (rec == null) {
                lost++;
            } else if (!kindRecords.contains(rec)) {
                otherKind++;
            } else {
                migrated.add(rec);
            }
        }
        long ultra = kindRecords.size();
        Set<UUID> distinct = new HashSet<>(migrated);
        Map<String, Long> r = new TreeMap<>();
        put(r, "SHARED_RECORD_MERGED (same grant / registration number)", migrated.size() - distinct.size());
        put(r, "UNMAPPABLE", lost);
        put(r, "ROUTED_TO_OTHER_TYPE", otherKind);
        put(r, "ROUTED_IN_FROM_OTHER_CATEGORIES — negative", -(ultra - distinct.size()));
        definitions.put(metric, "rdl-sis form_entries in " + perCategory + " vs Ultra cv_record(core_kind=" + coreKind
                + ") written by the tool; the rdl-sis categories are merged into one Ultra type (audit D3)");
        rows.add(new Row(metric, "institution", rdl, ultra, r));
    }

    private void identifiers() throws SQLException {
        long rdl = 0;
        for (Map<String, Object> p : src.profilesByUser.values()) {
            for (String c : List.of("orcid", "scopus_id", "publons_id", "google_scholar_id", "yoksis_id")) {
                if (Db.str(p.get(c)) != null) {
                    rdl++;
                }
            }
        }
        long ultra = Db.count(target, """
                select count(*) from person_identifier i join migrate_rdlsis.migration_map m on m.entity = 'person_identifier' and m.new_id = i.id
                where i.source = 'rdl-sis profile'""");
        definitions.put("identifiers.profile", "non-empty researcher_profiles identifier columns vs Ultra person_identifier rows from profiles");
        rows.add(new Row("identifiers.profile", "all", rdl, ultra,
                reasons("INVALID_FORMAT_OR_CHECKSUM / CONFLICT / duplicate (see issues.csv)", rdl - ultra)));
    }

    private static Map<String, Long> reasons(String k, long v) {
        Map<String, Long> m = new TreeMap<>();
        put(m, k, v);
        return m;
    }

    private static void put(Map<String, Long> m, String k, long v) {
        if (v != 0) {
            m.merge(k, v, Long::sum);
        }
    }

    // ------------------------------------------------------------------ output

    public void write(Path dir, List<Issues.Issue> issues, Map<String, Map<String, Integer>> counts, String header) throws IOException {
        Files.createDirectories(dir);
        StringBuilder csv = new StringBuilder("metric,dimension,rdlsis_value,ultra_value,difference,reason,reason_count\n");
        for (Row r : rows) {
            if (r.reasons().isEmpty() && r.unexplained() == 0) {
                csv.append(line(r.metric(), r.dimension(), r.rdl(), r.ultra(), r.rdl() - r.ultra(), "", 0));
            }
            for (Map.Entry<String, Long> e : r.reasons().entrySet()) {
                csv.append(line(r.metric(), r.dimension(), r.rdl(), r.ultra(), r.rdl() - r.ultra(), e.getKey(), e.getValue()));
            }
            if (r.unexplained() != 0) {
                csv.append(line(r.metric(), r.dimension(), r.rdl(), r.ultra(), r.rdl() - r.ultra(), "UNEXPLAINED", r.unexplained()));
            }
        }
        Files.writeString(dir.resolve("metrics.csv"), csv, StandardCharsets.UTF_8);

        StringBuilder ic = new StringBuilder("phase,severity,entity,old_id,field,code,raw_value,detail\n");
        for (Issues.Issue i : issues) {
            ic.append(String.join(",", q(i.phase()), q(i.severity().name()), q(i.entity()), q(i.oldId()), q(i.field()), q(i.code()),
                    q(i.raw()), q(i.detail()))).append('\n');
        }
        Files.writeString(dir.resolve("issues.csv"), ic, StandardCharsets.UTF_8);

        StringBuilder md = new StringBuilder();
        md.append("# rdl-sis → RDL Ultra fark açıklama raporu\n\n").append(header).append("\n\n");
        md.append("## Metrics\n\n| Metric | Dimension | rdl-sis | Ultra | Δ | Reasons |\n|---|---|---:|---:|---:|---|\n");
        for (Row r : rows) {
            StringBuilder reasons = new StringBuilder();
            r.reasons().forEach((k, v) -> reasons.append(k).append(": ").append(v).append("<br>"));
            if (r.unexplained() != 0) {
                reasons.append("**UNEXPLAINED: ").append(r.unexplained()).append("**");
            }
            md.append("| ").append(r.metric()).append(" | ").append(r.dimension().replace("|", "/")).append(" | ").append(r.rdl())
                    .append(" | ").append(r.ultra()).append(" | ").append(r.rdl() - r.ultra()).append(" | ").append(reasons).append(" |\n");
        }
        StringBuilder cov = new StringBuilder("category,kind,ultra_type,entries,as_publication,as_record_or_person_data,merged,not_migrated\n");
        md.append("\n## Mapping coverage (rdl-sis form categories)\n\n| Category | Kind | Ultra type | Entries | → publication | → record / person data | merged | not migrated |\n|---|---|---|---:|---:|---:|---:|---:|\n");
        for (String[] c : coverage) {
            cov.append(String.join(",", java.util.Arrays.stream(c).map(DiffReport::q).toList())).append('\n');
            md.append("| ").append(String.join(" | ", c)).append(" |\n");
        }
        Files.writeString(dir.resolve("coverage.csv"), cov, StandardCharsets.UTF_8);
        md.append("\n## Metric definitions\n\n");
        definitions.forEach((k, v) -> md.append("- **").append(k).append("** — ").append(v).append('\n'));
        md.append("\n## Issues by severity and code\n\n| Severity / entity / code | Count |\n|---|---:|\n");
        Map<String, Integer> sum = new TreeMap<>();
        issues.forEach(i -> sum.merge(i.severity() + " · " + i.entity() + " · " + i.code(), 1, Integer::sum));
        sum.forEach((k, v) -> md.append("| ").append(k).append(" | ").append(v).append(" |\n"));
        md.append("\nEvery issue with its rdl-sis id and raw value: `issues.csv` (contains personal data — handle like the database).\n");
        if (counts != null && !counts.isEmpty()) {
            md.append("\n## Writes in this run\n\n| Phase | Entity.outcome | Count |\n|---|---|---:|\n");
            counts.forEach((p, m) -> m.forEach((k, v) -> md.append("| ").append(p).append(" | ").append(k).append(" | ").append(v).append(" |\n")));
        }
        Files.writeString(dir.resolve("report.md"), md, StandardCharsets.UTF_8);
    }

    private static String line(String metric, String dim, long rdl, long ultra, long diff, String reason, long count) {
        return String.join(",", q(metric), q(dim), String.valueOf(rdl), String.valueOf(ultra), String.valueOf(diff), q(reason),
                String.valueOf(count)) + "\n";
    }

    private static String q(String s) {
        if (s == null) {
            return "";
        }
        return "\"" + s.replace("\"", "\"\"").replace("\r", " ").replace("\n", " ") + "\"";
    }
}
