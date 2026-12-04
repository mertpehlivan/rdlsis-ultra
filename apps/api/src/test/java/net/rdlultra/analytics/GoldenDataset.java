package net.rdlultra.analytics;

import net.rdlultra.TestClient;
import net.rdlultra.shared.domain.Ids;
import net.rdlultra.shared.json.Json;
import org.springframework.jdbc.core.JdbcTemplate;

import java.math.BigDecimal;
import java.sql.Date;
import java.sql.Timestamp;
import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.UUID;

import static net.rdlultra.TestClient.json;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * Programmatic golden dataset (istatistik.md §6.1): faculties, an institute, departments, a unit merge,
 * people moving units mid-year, concurrent memberships, co-authored works across units, two internal
 * authors on one work, conflicting multi-source citations, proxy-year and mistyped quartiles, retracted,
 * unknown-year, removed-at-source and address-less works, multi-currency and cancelled projects,
 * shared patents, co-supervised theses, autumn/spring/summer teaching, group awards, activities.
 *
 * <p>Faculty C is hand-built: its expected values are computed by hand in {@code AnalyticsGoldenTest}.
 * Faculties A, B and the institute are generated from a fixed seed and checked against the oracle.
 */
final class GoldenDataset {

    final JdbcTemplate jdbc;
    final TestClient admin;
    final Random rnd = new Random(20261105L);

    UUID root;
    UUID fa, fb, fc, ins, adminUnit;
    UUID a1, a2, a3, b1, b2, c1u, c2u, i1;
    final Map<String, UUID> people = new LinkedHashMap<>();
    final List<UUID> randomPeople = new ArrayList<>();
    final Map<String, UUID> works = new LinkedHashMap<>();
    final Map<String, UUID> records = new LinkedHashMap<>();
    static final LocalDate MERGE_DATE = LocalDate.of(2024, 7, 1);

    GoldenDataset(JdbcTemplate jdbc, TestClient admin) {
        this.jdbc = jdbc;
        this.admin = admin;
    }

    // ------------------------------------------------------------------ structure (through the API)

    void build() throws Exception {
        root = rootId();
        String tag = Ids.newPublicId().substring(0, 4);
        fa = unit("core:faculty", root, "Golden A " + tag, "Golden Faculty A " + tag);
        fb = unit("core:faculty", root, "Golden B " + tag, "Golden Faculty B " + tag);
        fc = unit("core:faculty", root, "Golden C " + tag, "Golden Faculty C " + tag);
        ins = unit("core:graduate_school", root, "Golden Enstitü " + tag, "Golden Institute " + tag);
        adminUnit = unit("core:administrative_unit", root, "Golden İdari " + tag, "Golden Admin " + tag);
        a1 = unit("core:department", fa, "A1 " + tag, "A1 " + tag);
        a2 = unit("core:department", fa, "A2 " + tag, "A2 " + tag);
        a3 = unit("core:department", fa, "A3 " + tag, "A3 " + tag);
        b1 = unit("core:department", fb, "B1 " + tag, "B1 " + tag);
        b2 = unit("core:department", fb, "B2 " + tag, "B2 " + tag);
        c1u = unit("core:department", fc, "C1 " + tag, "C1 " + tag);
        c2u = unit("core:department", fc, "C2 " + tag, "C2 " + tag);
        i1 = unit("core:department", ins, "I1 " + tag, "I1 " + tag);
        // A3 is merged into A1 (lineage): past memberships of A3 map onto A1 under today's structure
        admin.post("/api/v1/org/units/" + a3 + "/merge", Map.of("targetId", a1.toString(),
                "effectiveDate", MERGE_DATE.toString(), "note", "golden merge")).andExpect(status().isOk());
        handBuiltFacultyC();
        randomFacultiesAB();
        if (withExtensions) {
            extensions();
        }
    }

    /** Catalogue-completion data (degrees, languages, appointments, keywords, countries, partners…); own seed. */
    boolean withExtensions;

    private UUID rootId() throws Exception {
        List<UUID> r = jdbc.queryForList("SELECT id FROM org_unit WHERE parent_id IS NULL AND deleted_at IS NULL", UUID.class);
        if (!r.isEmpty()) {
            return r.getFirst();
        }
        return unit("core:rectorate", null, "Rektörlük", "Rectorate");
    }

    private UUID unit(String type, UUID parent, String tr, String en) throws Exception {
        Map<String, Object> body = new HashMap<>();
        body.put("unitType", type);
        body.put("parentId", parent == null ? null : parent.toString());
        body.put("unit", Map.of("name", Map.of("tr", tr, "en", en), "sortOrder", 0));
        return UUID.fromString((String) json(admin.post("/api/v1/org/units", body).andExpect(status().isCreated())).get("id"));
    }

    // ------------------------------------------------------------------ low-level inserts

    UUID person(String key, String given, String family, String gender, Integer birthYear) {
        UUID id = Ids.newId();
        Timestamp now = Timestamp.from(Instant.now());
        jdbc.update("""
                INSERT INTO person (id, version, created_at, updated_at, public_id, slug, given_name, family_name, gender, birth_year,
                  status, public_profile, maw_external_ref) VALUES (?, 0, ?, ?, ?, ?, ?, ?, ?, ?, 'ACTIVE', true, ?)""",
                id, now, now, Ids.newPublicId(), "golden-" + id, given, family, gender,
                birthYear == null ? null : birthYear.shortValue(), "rdl:" + id);
        people.put(key, id);
        return id;
    }

    void affiliation(UUID person, UUID unit, String position, boolean primary, int fte, LocalDate start, LocalDate end) {
        Timestamp now = Timestamp.from(Instant.now());
        jdbc.update("""
                INSERT INTO affiliation (id, version, created_at, updated_at, person_id, unit_id, staff_position, is_primary,
                  fte_percent, start_date, end_date) VALUES (?, 0, ?, ?, ?, ?, ?, ?, ?, ?, ?)""",
                Ids.newId(), now, now, person, unit, position, primary, (short) fte, Date.valueOf(start),
                end == null ? null : Date.valueOf(end));
    }

    void title(UUID person, String code, LocalDate on) {
        Timestamp now = Timestamp.from(Instant.now());
        jdbc.update("INSERT INTO academic_title_award (id, version, created_at, updated_at, person_id, title_code, conferred_on) "
                + "VALUES (?, 0, ?, ?, ?, ?, ?)", Ids.newId(), now, now, person, code, Date.valueOf(on));
    }

    /** A work; authors = list of {personId|null, confirmed, corresponding}; positions follow list order. */
    UUID work(String key, Integer year, String date, String type, Integer authorCount, List<Object[]> authors, String source,
              String visibility, String addressMatch, boolean retracted, String oa, String language, BigDecimal fwci,
              BigDecimal percentile, List<Integer> sdgs, String venue) {
        UUID id = Ids.newId();
        Timestamp now = Timestamp.from(Instant.now());
        jdbc.update("""
                INSERT INTO publication (id, version, created_at, updated_at, public_id, record_type_code, schema_version, publication_type,
                  title, year, publication_date, venue_name, language, open_access, sdgs, is_retracted, visibility, source,
                  institution_address_match, author_count, fwci, citation_percentile)
                VALUES (?, 0, ?, ?, ?, 'core:journal_article', 0, ?, ?::jsonb, ?, ?, ?, ?, ?, ?::smallint[], ?, ?, ?, ?, ?, ?, ?)""",
                id, now, now, Ids.newPublicId(), type, Json.write(Map.of("lang", "en", "en", "Golden work " + key)),
                year == null ? null : year.shortValue(), date, venue, language, oa,
                "{" + String.join(",", sdgs.stream().map(String::valueOf).toList()) + "}", retracted, visibility, source,
                addressMatch, authorCount, fwci, percentile);
        int pos = 1;
        for (Object[] a : authors) {
            UUID pid = (UUID) a[0];
            jdbc.update("""
                    INSERT INTO publication_contributor (id, publication_id, position, name, person_id, is_corresponding, confirmed)
                    VALUES (?, ?, ?, ?, ?, ?, ?)""", Ids.newId(), id, pos++, pid == null ? "External, X." : "Internal, " + pid,
                    pid, Boolean.TRUE.equals(a.length > 2 ? a[2] : false), pid != null && Boolean.TRUE.equals(a[1]));
        }
        works.put(key, id);
        return id;
    }

    void citations(UUID work, String source, Integer citations, Integer alt, boolean active) {
        jdbc.update("""
                INSERT INTO publication_source_metric (publication_id, source, external_id, citations, citations_alt, active, updated_at)
                VALUES (?, ?, ?, ?, ?, ?, now())""", work, source, source + ":" + work, citations, alt, active);
    }

    void citationYear(UUID work, String source, int year, int n) {
        jdbc.update("INSERT INTO publication_citation_year (publication_id, source, year, citations) VALUES (?, ?, ?, ?)",
                work, source, (short) year, n);
    }

    void quartile(UUID work, String source, String best, Integer metricYear, Integer pubYear, boolean proxy) {
        jdbc.update("""
                INSERT INTO publication_quartile (publication_id, source, best_quartile, metric_year, pub_year, proxy_year)
                VALUES (?, ?, ?, ?, ?, ?)""", work, source, best, metricYear == null ? null : metricYear.shortValue(),
                pubYear == null ? null : pubYear.shortValue(), proxy);
    }

    void index(UUID work, String code) {
        jdbc.update("INSERT INTO publication_index (publication_id, index_code) VALUES (?, ?) ON CONFLICT DO NOTHING", work, code);
    }

    /** Generic cv record; participants = {personId, role, confirmed}. */
    UUID record(String key, String kind, String type, Map<String, Object> f, List<Object[]> participants) {
        UUID id = Ids.newId();
        Timestamp now = Timestamp.from(Instant.now());
        jdbc.update("""
                INSERT INTO cv_record (id, version, created_at, updated_at, public_id, record_type_code, core_kind, schema_version, title,
                  sub_type, period_start, period_end, period_ongoing, event_date, role_code, scope_code, status_code, programme_code,
                  amount, currency, office_code, application_date, registration_date, advisor_role, academic_year, semester_code,
                  weekly_theory_hours, weekly_practice_hours, sdgs, visibility, internal_student)
                VALUES (?, 0, ?, ?, ?, ?, ?, 0, ?::jsonb, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?::smallint[], ?, ?)""",
                id, now, now, Ids.newPublicId(), type, kind, Json.write(Map.of("lang", "en", "en", "Golden record " + key)),
                f.get("subType"), f.get("start"), f.get("end"), Boolean.TRUE.equals(f.get("ongoing")), f.get("event"), f.get("role"),
                f.get("scope"), f.get("status"), f.get("programme"), f.get("amount"), f.get("currency"), f.get("office"),
                f.get("applicationDate"), f.get("registrationDate"), f.get("advisorRole"), f.get("academicYear"), f.get("semester"),
                f.get("theory"), f.get("practice"), f.getOrDefault("sdgs", "{}"), f.getOrDefault("visibility", "PUBLIC"),
                f.get("internalStudent"));
        int pos = 1;
        for (Object[] p : participants) {
            jdbc.update("INSERT INTO record_participant (id, record_id, position, name, person_id, role, confirmed) VALUES (?, ?, ?, ?, ?, ?, ?)",
                    Ids.newId(), id, pos++, p[0] == null ? "External" : "Internal " + p[0], p[0], p[1], p[0] != null && Boolean.TRUE.equals(p[2]));
        }
        records.put(key, id);
        return id;
    }

    static Map<String, Object> f(Object... kv) {
        Map<String, Object> m = new HashMap<>();
        for (int i = 0; i < kv.length; i += 2) {
            m.put((String) kv[i], kv[i + 1]);
        }
        return m;
    }

    static Object[] au(UUID p, boolean confirmed) {
        return new Object[]{p, confirmed, false};
    }

    static Object[] ext() {
        return new Object[]{null, false, false};
    }

    // ------------------------------------------------------------------ faculty C: hand-built (expected values by hand)

    private void handBuiltFacultyC() {
        UUID c1 = person("c1", "Cemile", "Bir", "F", 1970);
        affiliation(c1, c1u, "core:professor", true, 100, LocalDate.of(2015, 1, 1), null);
        title(c1, "core:professor", LocalDate.of(2015, 1, 1));
        UUID c2 = person("c2", "Cem", "İki", "M", 1980);
        affiliation(c2, c1u, "core:associate_professor", true, 100, LocalDate.of(2018, 1, 1), null);
        title(c2, "core:associate_professor", LocalDate.of(2018, 1, 1));
        UUID c3 = person("c3", "Ceren", "Üç", "F", 1995);
        affiliation(c3, c2u, "core:research_assistant", true, 100, LocalDate.of(2020, 1, 1), null);
        UUID c4 = person("c4", "Cenk", "Dört", "M", 1985);
        affiliation(c4, c2u, "core:lecturer", true, 100, LocalDate.of(2019, 1, 1), LocalDate.of(2023, 6, 30));
        affiliation(c4, c1u, "core:lecturer", true, 100, LocalDate.of(2023, 7, 1), null);
        UUID c5 = person("c5", "Celal", "Beş", "M", 1975);
        affiliation(c5, c1u, "core:administrative_staff", true, 100, LocalDate.of(2010, 1, 1), null);
        UUID c6 = person("c6", "Ceyda", "Altı", "F", 1983);
        affiliation(c6, fc, "core:associate_professor", true, 100, LocalDate.of(2019, 1, 1), null);
        title(c6, "core:associate_professor", LocalDate.of(2019, 6, 1));

        UUID w1 = work("w1", 2023, null, "core:article", 3, List.of(au(c1, true), au(c2, true), ext()), "MAW", "PUBLIC",
                "MATCHED", false, "core:gold", "en", new BigDecimal("1.5"), new BigDecimal("0.95"), List.of(3), "Journal One");
        citations(w1, "WOS", 10, 11, true);
        citations(w1, "SCOPUS", 12, null, true);
        citations(w1, "OPENALEX", 15, null, true);
        citationYear(w1, "WOS", 2024, 6);
        citationYear(w1, "WOS", 2025, 4);
        citationYear(w1, "OPENALEX", 2024, 9);
        quartile(w1, "SJR", "Q1", 2023, 2023, false);
        index(w1, "wos:sci_e");
        index(w1, "core:scopus");

        UUID w2 = work("w2", 2023, null, "core:article", 2, List.of(au(c1, true), au(c3, true)), "MAW", "PUBLIC", "UNKNOWN",
                false, "core:closed", "tr", null, null, List.of(), "Journal Two");
        citations(w2, "WOS", 4, 4, true);
        citations(w2, "SCOPUS", 5, null, true);
        citationYear(w2, "WOS", 2024, 4);
        quartile(w2, "SJR", "Q2", 2022, 2023, true);
        index(w2, "wos:esci");

        UUID w3 = work("w3", 2023, "2023-03-15", "core:conference_paper", 1, List.<Object[]>of(au(c4, true)), "MANUAL", "PUBLIC",
                "UNKNOWN", false, null, "en", null, null, List.of(), "Conf");
        index(w3, "core:scopus");

        UUID w4 = work("w4", 2023, "2023", "core:article", 4, List.of(au(c4, true), ext(), ext(), ext()), "MAW", "INSTITUTION",
                "UNKNOWN", false, null, "en", null, null, List.of(), "Journal Four");
        citations(w4, "WOS", 2, 2, true);
        quartile(w4, "SJR", "q5", 2023, 2023, false);

        UUID w5 = work("w5", 2024, null, "core:review", 2, List.of(au(c6, true), au(c2, true)), "MANUAL", "PUBLIC", "UNKNOWN",
                false, "core:closed", "en", null, null, List.of(), "Journal Five");
        citations(w5, "WOS", 7, 7, true);
        quartile(w5, "SJR", null, 2024, 2024, false);

        work("w6", 2023, null, "core:article", 1, List.<Object[]>of(au(c1, true)), "MANUAL", "PUBLIC", "UNKNOWN", true, null, "en",
                null, null, List.of(), "Retracted Journal");
        work("w7", null, null, "core:article", 1, List.<Object[]>of(au(c2, true)), "MANUAL", "PUBLIC", "UNKNOWN", false, null, "en",
                null, null, List.of(), "Unknown Year Journal");
        work("w8", 2023, null, "core:article", 1, List.<Object[]>of(au(c5, true)), "MANUAL", "PUBLIC", "UNKNOWN", false, null, "en",
                null, null, List.of(), "Admin Journal");
        work("w9", 2023, null, "core:article", 2, List.of(au(c1, true), au(c2, false)), "MANUAL", "PUBLIC", "UNKNOWN", false,
                null, "en", null, null, List.of(), "Journal Nine");
        work("w10", 2022, null, "core:book", 1, List.<Object[]>of(au(c3, true)), "MANUAL", "PUBLIC", "UNKNOWN", false, null, "tr",
                null, null, List.of(), null);

        // projects
        record("pj1", "PROJECT", "core:project", f("start", "2023-01-01", "end", "2025-12-31", "status", "core:ongoing",
                "amount", new BigDecimal("100000"), "currency", "TRY", "programme", "tr:tubitak_1001"),
                List.of(new Object[]{c1, "core:principal_investigator", true}, new Object[]{c2, "core:co_investigator", true}));
        record("pj2", "PROJECT", "core:project", f("start", "2023-05-01", "end", "2024-04-30", "status", "core:completed",
                "amount", new BigDecimal("50000"), "currency", "EUR", "programme", "eu:horizon_europe"),
                List.of(new Object[]{c1, "core:principal_investigator", true}, new Object[]{c3, "core:co_investigator", true}));
        record("pj3", "PROJECT", "core:project", f("start", "2023-02-01", "status", "core:cancelled",
                "amount", new BigDecimal("20000"), "currency", "TRY"), List.<Object[]>of(new Object[]{c2, "core:principal_investigator", true}));
        record("pj4", "PROJECT", "core:project", f("start", "2021-01-01", "end", "2022-12-31", "status", "core:completed",
                "amount", new BigDecimal("10000"), "currency", "USD", "programme", "tr:bap"),
                List.<Object[]>of(new Object[]{c4, "core:principal_investigator", true}));
        // shared patent (granted 2024) and an application-only record
        record("ip1", "INTELLECTUAL_PROPERTY", "core:intellectual_property", f("subType", "core:patent", "office", "tr:turkpatent",
                "applicationDate", "2022-06-01", "registrationDate", "2024-03-01", "status", "core:granted"),
                List.of(new Object[]{c1, null, true}, new Object[]{c2, null, true}));
        record("ip2", "INTELLECTUAL_PROPERTY", "core:intellectual_property", f("subType", "core:utility_model",
                "applicationDate", "2024-02-01", "status", "core:applied"), List.<Object[]>of(new Object[]{c1, null, true}));
        // co-supervised doctoral thesis (main + co) and an ongoing master thesis
        record("s1", "SUPERVISION", "core:thesis_supervision", f("subType", "core:doctorate", "advisorRole", "core:advisor",
                "start", "2019-09", "end", "2023-06"), List.<Object[]>of(new Object[]{c1, null, true}));
        record("s2", "SUPERVISION", "core:thesis_supervision", f("subType", "core:doctorate", "advisorRole", "core:co_advisor",
                "start", "2019-09", "end", "2023-06"), List.<Object[]>of(new Object[]{c2, null, true}));
        record("s3", "SUPERVISION", "core:thesis_supervision", f("subType", "core:master", "advisorRole", "core:advisor",
                "start", "2022-09", "ongoing", true), List.<Object[]>of(new Object[]{c2, null, true}));
        // teaching 2024-2025: autumn c1 6h (2 courses), c2 3h; spring c1 4h, c2 6h; summer c4 2h
        teach("t1", c1, "2024-2025", "core:fall", "3", "1");
        teach("t2", c1, "2024-2025", "core:fall", "2", "0");
        teach("t3", c2, "2024-2025", "core:fall", "3", "0");
        teach("t4", c1, "2024-2025", "core:spring", "4", "0");
        teach("t5", c2, "2024-2025", "core:spring", "3", "0");
        teach("t6", c2, "2024-2025", "core:spring", "3", "0");
        teach("t7", c4, "2024-2025", "core:summer", "2", "0");
        // group award: one record, two recipients in two departments
        record("a1", "AWARD", "core:award", f("subType", "core:science_award", "event", "2024-05-10", "scope", "core:national"),
                List.of(new Object[]{c1, null, true}, new Object[]{c3, null, true}));
        // activities: an event (peer review, March 2024) and an ongoing editorial role since January 2022
        record("act1", "ACTIVITY", "core:peer_review", f("start", "2024-03"), List.<Object[]>of(new Object[]{c2, null, true}));
        record("act2", "ACTIVITY", "core:editorial_role", f("start", "2022-01", "ongoing", true),
                List.<Object[]>of(new Object[]{c1, null, true}));
    }

    private void teach(String key, UUID p, String ay, String sem, String theory, String practice) {
        record(key, "TEACHING", "core:course_taught", f("academicYear", ay, "semester", sem, "theory", new BigDecimal(theory),
                "practice", new BigDecimal(practice), "subType", "core:bachelor"), List.<Object[]>of(new Object[]{p, null, true}));
    }

    // ------------------------------------------------------------------ faculties A, B and the institute: seeded random

    private static final String[] POSITIONS = {"core:professor", "core:associate_professor", "tr:assistant_professor",
            "core:lecturer", "core:research_assistant", "core:research_assistant", "core:administrative_staff"};

    private void randomFacultiesAB() {
        UUID[] units = {a1, a2, a3, b1, b2, i1, fa, fb};
        for (int i = 0; i < 32; i++) {
            String g = rnd.nextInt(10) < 4 ? "F" : rnd.nextInt(10) < 8 ? "M" : null;
            Integer by = rnd.nextInt(10) == 0 ? null : 1955 + rnd.nextInt(44);
            UUID p = person("r" + i, "Rnd" + i, "Person" + i, g, by);
            randomPeople.add(p);
            String pos = POSITIONS[rnd.nextInt(POSITIONS.length)];
            UUID u = units[rnd.nextInt(units.length)];
            LocalDate start = LocalDate.of(2014 + rnd.nextInt(8), 1 + rnd.nextInt(12), 1);
            if (u.equals(a3)) {
                // A3 closed on the merge: membership ends the day before, continues in A1
                affiliation(p, a3, pos, true, 100, start, MERGE_DATE.minusDays(1));
                affiliation(p, a1, pos, true, 100, MERGE_DATE, null);
            } else if (i % 7 == 0) {
                // moves mid-year to another unit
                UUID other = units[(java.util.Arrays.asList(units).indexOf(u) + 3) % units.length];
                if (other.equals(a3)) {
                    other = b2;
                }
                LocalDate move = LocalDate.of(2021 + rnd.nextInt(4), 7, 1);
                affiliation(p, u, pos, true, 100, start, move.minusDays(1));
                affiliation(p, other, pos, true, 100, move, null);
            } else if (i % 11 == 0) {
                // concurrent memberships: 60 % primary + 40 % secondary
                affiliation(p, u, pos, true, 60, start, null);
                affiliation(p, u.equals(b1) ? i1 : b1, pos, false, 40, start, null);
            } else if (i % 13 == 0) {
                // left the institution
                affiliation(p, u, pos, true, 100, start, LocalDate.of(2022, 12, 31));
            } else {
                affiliation(p, u, pos, true, 100, start, null);
            }
            if (pos.equals("core:professor")) {
                title(p, "core:professor", start);
            } else if (pos.equals("core:associate_professor")) {
                title(p, "core:associate_professor", start);
            }
        }
        String[] types = {"core:article", "core:article", "core:article", "core:review", "core:conference_paper",
                "core:book_chapter", "core:book", "core:editorial"};
        String[] oas = {"core:gold", "core:green", "core:closed", "core:hybrid", null};
        String[] iam = {"UNKNOWN", "MATCHED", "NOT_MATCHED", "CONFIRMED"};
        String[] vis = {"PUBLIC", "PUBLIC", "PUBLIC", "PUBLIC", "INSTITUTION", "PRIVATE"};
        String[] idx = {"wos:sci_e", "wos:ssci", "wos:esci", "core:scopus", "tr:trdizin", "core:pubmed"};
        String[] qs = {"Q1", "Q2", "Q3", "Q4", null, "-", "q2 ", "Q1"};
        for (int i = 0; i < 160; i++) {
            Integer year = rnd.nextInt(20) == 0 ? null : 2017 + rnd.nextInt(9);
            String date = year != null && rnd.nextInt(3) == 0 ? year + "-" + String.format("%02d", 1 + rnd.nextInt(12)) + "-15" : null;
            String type = types[rnd.nextInt(types.length)];
            List<Object[]> authors = new ArrayList<>();
            int internal = 1 + rnd.nextInt(3);
            List<UUID> chosen = new ArrayList<>();
            for (int k = 0; k < internal; k++) {
                UUID p = randomPeople.get(rnd.nextInt(randomPeople.size()));
                if (!chosen.contains(p)) {
                    chosen.add(p);
                    authors.add(new Object[]{p, rnd.nextInt(10) != 0, rnd.nextInt(4) == 0});
                }
            }
            int externals = rnd.nextInt(4);
            for (int k = 0; k < externals; k++) {
                authors.add(rnd.nextInt(authors.size() + 1), ext());
            }
            Integer authorCount = rnd.nextInt(10) == 0 ? Integer.valueOf(authors.size() + 100) : rnd.nextBoolean() ? Integer.valueOf(authors.size()) : null;
            boolean maw = rnd.nextInt(5) < 3;
            UUID w = work("r" + i, year, date, type, authorCount, authors, maw ? "MAW" : "MANUAL", vis[rnd.nextInt(vis.length)],
                    iam[rnd.nextInt(iam.length)], rnd.nextInt(30) == 0, oas[rnd.nextInt(oas.length)],
                    rnd.nextBoolean() ? "en" : rnd.nextBoolean() ? "tr" : null,
                    rnd.nextInt(10) < 6 ? BigDecimal.valueOf(rnd.nextInt(300), 2) : null,
                    rnd.nextBoolean() ? BigDecimal.valueOf(rnd.nextInt(100), 2) : null,
                    rnd.nextInt(3) == 0 ? List.of(1 + rnd.nextInt(17)) : List.of(), "Venue " + rnd.nextInt(25));
            boolean removed = maw && rnd.nextInt(25) == 0;
            if (maw) {
                if (rnd.nextInt(10) < 6) {
                    citations(w, "WOS", rnd.nextInt(60), rnd.nextInt(80), !removed);
                }
                if (rnd.nextInt(10) < 6) {
                    citations(w, "SCOPUS", rnd.nextInt(70), null, !removed);
                }
                if (rnd.nextInt(10) < 7) {
                    citations(w, "OPENALEX", rnd.nextInt(90), null, !removed);
                    if (year != null) {
                        for (int y = year; y <= 2025; y++) {
                            if (rnd.nextBoolean()) {
                                citationYear(w, "OPENALEX", y, rnd.nextInt(10));
                            }
                        }
                    }
                }
                if (rnd.nextInt(10) < 3) {
                    citations(w, "SCHOLAR", rnd.nextInt(120), null, !removed);
                }
            } else if (rnd.nextInt(4) == 0) {
                citations(w, "WOS", rnd.nextInt(30), null, true);
                if (year != null) {
                    citationYear(w, "WOS", Math.min(2025, year + 1), rnd.nextInt(5));
                }
            }
            if (rnd.nextInt(10) < 7) {
                int my = year == null ? 2024 : year - rnd.nextInt(2);
                quartile(w, "SJR", qs[rnd.nextInt(qs.length)], my, year, rnd.nextInt(10) < 3);
            }
            if (rnd.nextInt(10) < 4) {
                quartile(w, "JCR", qs[rnd.nextInt(4)], year == null ? 2024 : year, year, false);
            }
            for (String code : idx) {
                if (rnd.nextInt(4) == 0) {
                    index(w, code);
                }
            }
        }
        // records for A/B/I people
        String[] currencies = {"TRY", "USD", "EUR", null};
        String[] statuses = {"core:ongoing", "core:completed", "core:cancelled", null};
        for (int i = 0; i < 24; i++) {
            int sy = 2018 + rnd.nextInt(8);
            String status = statuses[rnd.nextInt(statuses.length)];
            boolean hasEnd = rnd.nextBoolean();
            List<Object[]> parts = new ArrayList<>();
            int n = 1 + rnd.nextInt(3);
            for (int k = 0; k < n; k++) {
                parts.add(new Object[]{randomPeople.get(rnd.nextInt(randomPeople.size())),
                        k == 0 ? "core:principal_investigator" : "core:co_investigator", rnd.nextInt(8) != 0});
            }
            String cur = currencies[rnd.nextInt(currencies.length)];
            record("rp" + i, "PROJECT", "core:project", f("start", sy + "-0" + (1 + rnd.nextInt(9)) + "-01",
                    "end", hasEnd ? (sy + 1 + rnd.nextInt(3)) + "-12-31" : null, "status", status,
                    "amount", cur == null ? null : BigDecimal.valueOf(1000L * (1 + rnd.nextInt(500))), "currency", cur,
                    "programme", rnd.nextBoolean() ? "tr:tubitak" : "core:industry",
                    "sdgs", rnd.nextInt(3) == 0 ? "{" + (1 + rnd.nextInt(17)) + "}" : "{}",
                    "visibility", rnd.nextInt(5) == 0 ? "INSTITUTION" : "PUBLIC"), parts);
        }
        for (int i = 0; i < 10; i++) {
            int ay = 2019 + rnd.nextInt(6);
            boolean granted = rnd.nextBoolean();
            List<Object[]> inv = new ArrayList<>();
            inv.add(new Object[]{randomPeople.get(rnd.nextInt(randomPeople.size())), null, true});
            if (rnd.nextBoolean()) {
                inv.add(new Object[]{randomPeople.get(rnd.nextInt(randomPeople.size())), null, true});
            }
            record("rip" + i, "INTELLECTUAL_PROPERTY", "core:intellectual_property", f("subType",
                    rnd.nextBoolean() ? "core:patent" : "core:industrial_design", "office", rnd.nextBoolean() ? "tr:turkpatent" : null,
                    "applicationDate", ay + "-03-01", "registrationDate", granted ? (ay + 1 + rnd.nextInt(2)) + "-05-01" : null), inv);
        }
        for (int i = 0; i < 16; i++) {
            int sy = 2016 + rnd.nextInt(8);
            boolean done = rnd.nextBoolean();
            record("rs" + i, "SUPERVISION", "core:thesis_supervision", f("subType", rnd.nextBoolean() ? "core:master" : "core:doctorate",
                    "advisorRole", rnd.nextInt(4) == 0 ? "core:co_advisor" : "core:advisor", "start", sy + "-09",
                    "end", done ? (sy + 2 + rnd.nextInt(3)) + "-06" : null, "ongoing", !done),
                    List.<Object[]>of(new Object[]{randomPeople.get(rnd.nextInt(randomPeople.size())), null, true}));
        }
        String[] sems = {"core:fall", "core:spring", "core:summer"};
        for (int i = 0; i < 40; i++) {
            int ay = 2023 + rnd.nextInt(2);
            record("rt" + i, "TEACHING", "core:course_taught", f("academicYear", ay + "-" + (ay + 1), "semester",
                    sems[rnd.nextInt(3)], "theory", BigDecimal.valueOf(1 + rnd.nextInt(4)), "practice", BigDecimal.valueOf(rnd.nextInt(3)),
                    "subType", "core:bachelor"), List.<Object[]>of(new Object[]{randomPeople.get(rnd.nextInt(randomPeople.size())), null, true}));
        }
        for (int i = 0; i < 10; i++) {
            List<Object[]> rec = new ArrayList<>();
            rec.add(new Object[]{randomPeople.get(rnd.nextInt(randomPeople.size())), null, true});
            if (rnd.nextInt(3) == 0) {
                rec.add(new Object[]{randomPeople.get(rnd.nextInt(randomPeople.size())), null, true});
            }
            record("raw" + i, "AWARD", "core:award", f("subType", "core:science_award", "event", (2018 + rnd.nextInt(8)) + "-06-01",
                    "scope", rnd.nextBoolean() ? "core:international" : "core:national"), rec);
        }
        for (int i = 0; i < 24; i++) {
            int y = 2018 + rnd.nextInt(8);
            boolean ongoing = rnd.nextInt(3) == 0;
            record("ra" + i, "ACTIVITY", rnd.nextBoolean() ? "core:peer_review" : "core:invited_talk", f("start", y + "-04",
                    "end", !ongoing && rnd.nextBoolean() ? (y + 1) + "-02" : null, "ongoing", ongoing),
                    List.<Object[]>of(new Object[]{randomPeople.get(rnd.nextInt(randomPeople.size())), null, true}));
        }
    }
    // ------------------------------------------------------------------ catalogue completion (F6 completion metrics)

    final Random rx = new Random(20261106L);
    static final String[] KEYWORDS = {"machine learning", "Machine  Learning", "SOIL EROSION", "soil erosion", "graphene", "Ankara",
            "deep learning", "climate"};

    private void extensions() {
        Timestamp now = Timestamp.from(Instant.now());
        String[] countries = {"TR", "DE", null, "US", "AZ"};
        String[] levels = {"core:bachelor", "core:master", "core:doctorate"};
        for (UUID p : randomPeople) {
            // degrees: sometimes several, sometimes abroad, sometimes without a country
            int n = rx.nextInt(4);
            for (int k = 0; k < n; k++) {
                jdbc.update("""
                        INSERT INTO degree (id, version, created_at, updated_at, person_id, level_code, institution_name, country_code, year)
                        VALUES (?, 0, ?, ?, ?, ?, ?, ?, ?)""", Ids.newId(), now, now, p, levels[Math.min(k + rx.nextInt(2), 2)],
                        "Uni " + rx.nextInt(9), countries[rx.nextInt(countries.length)], (short) (1990 + rx.nextInt(30)));
            }
            // languages: CEFR self-assessment; native languages never count
            int l = rx.nextInt(3);
            String[] langs = {"en", "de", "fr", "ru"};
            String[] lv = {"A2", "B1", "B2", "C1", null};
            for (int k = 0; k < l; k++) {
                boolean exam = rx.nextInt(5) == 0;
                jdbc.update("""
                        INSERT INTO language_skill (id, version, created_at, updated_at, person_id, language_code, native, reading, speaking,
                          exam_code) VALUES (?, 0, ?, ?, ?, ?, ?, ?, ?, ?)""", Ids.newId(), now, now, p, langs[(k + rx.nextInt(4)) % 4],
                        rx.nextInt(6) == 0, lv[rx.nextInt(lv.length)], lv[rx.nextInt(lv.length)], exam ? "tr:yds" : null);
            }
        }
        // administrative appointments (gender of managers); one ended in 2020
        String[] pos = {"core:dean", "core:head_of_department", "core:vice_rector"};
        for (int i = 0; i < 14; i++) {
            UUID p = randomPeople.get(rx.nextInt(randomPeople.size()));
            LocalDate start = LocalDate.of(2015 + rx.nextInt(8), 1, 1);
            jdbc.update("""
                    INSERT INTO admin_appointment (id, version, created_at, updated_at, person_id, position_code, unit_id, start_date, end_date)
                    VALUES (?, 0, ?, ?, ?, ?, ?, ?, ?)""", Ids.newId(), now, now, p, pos[rx.nextInt(pos.length)], fa, Date.valueOf(start),
                    i == 0 ? Date.valueOf(LocalDate.of(2020, 6, 30)) : null);
        }
        // keywords (case and whitespace variants normalise to one keyword) and OpenAlex countries
        for (int i = 0; i < 160; i++) {
            UUID w = works.get("r" + i);
            if (rx.nextInt(3) > 0) {
                String a = KEYWORDS[rx.nextInt(KEYWORDS.length)];
                String b = KEYWORDS[rx.nextInt(KEYWORDS.length)];
                jdbc.update("UPDATE publication SET keywords = ARRAY[?, ?]::text[] WHERE id = ?", a, b, w);
            }
            String arr = switch (rx.nextInt(5)) {
                case 0 -> null;
                case 1 -> "{TR}";
                case 2 -> "{TR,DE}";
                case 3 -> "{us,TR,GB}";
                default -> "{AZ}";
            };
            jdbc.update("UPDATE publication SET countries = ?::text[] WHERE id = ?", arr, w);
        }
        // projects: partners (structured country), funder names / ROR
        String[][] partners = {{}, {"TR"}, {"TR", "DE"}, {"FR"}, {""}};
        for (int i = 0; i < 24; i++) {
            UUID r = records.get("rp" + i);
            String[] ps = partners[rx.nextInt(partners.length)];
            List<Map<String, Object>> list = new ArrayList<>();
            for (int k = 0; k < ps.length; k++) {
                Map<String, Object> m = new LinkedHashMap<>();
                m.put("name", "Partner " + k);
                if (!ps[k].isEmpty()) {
                    m.put("country", ps[k]);
                }
                list.add(m);
            }
            int fk = rx.nextInt(3);
            jdbc.update("UPDATE cv_record SET extra = jsonb_build_object('partners', ?::jsonb), funder = ?, funder_ror = ? WHERE id = ?",
                    Json.write(list), fk == 0 ? "Some Industry  Ltd" : fk == 1 ? "some industry ltd" : null,
                    rx.nextInt(4) == 0 ? "https://ror.org/0abc12345" : null, r);
        }
        // awards: awarding body code or free-text grantor
        for (int i = 0; i < 10; i++) {
            jdbc.update("UPDATE cv_record SET extra = CASE WHEN ? THEN jsonb_build_object('awarding_body', 'tr:tubitak') ELSE '{}'::jsonb END, "
                    + "grantor = ? WHERE id = ?", rx.nextBoolean(), rx.nextBoolean() ? "TÜBA" : "Rotary  Club", records.get("raw" + i));
        }
        // scholarships (award kind) with amounts in several currencies
        String[] cur = {"TRY", "USD", "EUR", "USD"};
        for (int i = 0; i < 8; i++) {
            int y = 2019 + rx.nextInt(7);
            record("rsch" + i, "AWARD", "core:scholarship", f("subType", "core:doctoral_fellowship", "event", y + "-09-01",
                    "amount", rx.nextInt(5) == 0 ? null : BigDecimal.valueOf(1000L * (1 + rx.nextInt(50))), "currency", cur[rx.nextInt(cur.length)],
                    "scope", "core:national"), List.<Object[]>of(new Object[]{randomPeople.get(rx.nextInt(randomPeople.size())), null, true}));
            jdbc.update("UPDATE cv_record SET extra = jsonb_build_object('awarding_body', ?) WHERE id = ?",
                    rx.nextBoolean() ? "tr:tubitak_bideb" : "tr:yok", records.get("rsch" + i));
        }
        // activities: country and SDGs; supervisions: internal student flag; teaching: student counts
        String[] actCountry = {"TR", "DE", null, "US"};
        for (int i = 0; i < 24; i++) {
            jdbc.update("UPDATE cv_record SET country_code = ?, sdgs = ?::smallint[] WHERE id = ?", actCountry[rx.nextInt(actCountry.length)],
                    rx.nextInt(3) == 0 ? "{" + (1 + rx.nextInt(17)) + "}" : "{}", records.get("ra" + i));
        }
        for (int i = 0; i < 16; i++) {
            int v = rx.nextInt(3);
            jdbc.update("UPDATE cv_record SET internal_student = ? WHERE id = ?", v == 0 ? null : v == 1, records.get("rs" + i));
        }
        for (int i = 0; i < 40; i++) {
            jdbc.update("UPDATE cv_record SET student_count = ? WHERE id = ?", 5 + rx.nextInt(60), records.get("rt" + i));
        }
        // exchange rates into TRY: USD 2019–2023 and EUR 2018–2025; USD 2024+ deliberately missing
        double[] usd = {5.67, 7.00, 8.88, 16.55, 23.75};
        for (int i = 0; i < usd.length; i++) {
            rate("USD", 2019 + i, BigDecimal.valueOf(usd[i]));
        }
        for (int y = 2018; y <= 2025; y++) {
            rate("EUR", y, BigDecimal.valueOf(6 + (y - 2018) * 4.25));
        }
        // source profiles (MAW observations): WoS with citations without self-citations for some people
        for (int i = 0; i < randomPeople.size(); i += 3) {
            UUID p = randomPeople.get(i);
            int total = 50 + rx.nextInt(500);
            obs(p, "WOS", "citations_total", total);
            obs(p, "WOS", "h_index", 2 + rx.nextInt(20));
            if (rx.nextBoolean()) {
                obs(p, "WOS", "citations_without_self", total - rx.nextInt(40));
            }
            obs(p, "SCOPUS", "h_index", 3 + rx.nextInt(20));
        }
    }

    void rate(String currency, int year, BigDecimal rate) {
        Timestamp now = Timestamp.from(Instant.now());
        jdbc.update("""
                INSERT INTO exchange_rate (id, created_at, updated_at, currency, base_currency, year, rate, source_label, rate_date)
                SELECT ?, ?, ?, ?, 'TRY', ?, ?, 'TCMB yıllık ortalama döviz alış kuru', ?
                WHERE NOT EXISTS (SELECT 1 FROM exchange_rate WHERE currency = ? AND base_currency = 'TRY' AND year = ? AND deleted_at IS NULL)""",
                Ids.newId(), now, now, currency, (short) year, rate, Date.valueOf(LocalDate.of(year, 12, 31)), currency, (short) year);
    }

    void obs(UUID person, String source, String metric, int value) {
        jdbc.update("INSERT INTO metric_observation (id, person_id, source, metric, value, computed, observed_at, source_date) "
                + "VALUES (?, ?, ?, ?, ?, false, now(), now())", Ids.newId(), person, source, metric, BigDecimal.valueOf(value));
    }
}
