package net.rdlultra.analytics.internal;

import net.rdlultra.Fixtures;
import net.rdlultra.IntegrationTest;
import net.rdlultra.TestClient;
import net.rdlultra.analytics.AnalyticsMaintenance;
import net.rdlultra.shared.security.UltraPrincipal;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.MockMvc;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Performance harness (istatistik.md §6.4): 10 000 people, 200 000 works (≈400 000 authorships, citations in three
 * sources, yearly series, quartiles, indexes) and 20 000 projects, projected into the fact tables, then the p95 of
 * key dashboard queries measured through the query engine (no result cache). Not part of the default test run:
 * {@code mvn test -Pperf} (tag "perf"). Results are written to target/perf-results.md.
 */
@Tag("perf")
@IntegrationTest
class PerfHarnessTest {

    static final int PEOPLE = Integer.getInteger("perf.people", 10_000);
    static final int WORKS = Integer.getInteger("perf.works", 200_000);
    static final int PROJECTS = Integer.getInteger("perf.projects", 20_000);
    static final int RUNS = Integer.getInteger("perf.runs", 20);

    @Autowired
    MockMvc mvc;
    @Autowired
    JdbcTemplate jdbc;
    @Autowired
    AnalyticsMaintenance maintenance;
    @Autowired
    QueryEngine engine;
    @Autowired
    javax.sql.DataSource dataSource;
    @Autowired(required = false)
    org.testcontainers.postgresql.PostgreSQLContainer postgres;

    @Test
    @SuppressWarnings("unchecked")
    void dashboardQueriesMeetTheP95Target() throws Exception {
        TestClient admin = TestClient.admin(mvc);
        String root = Fixtures.rootUnit(admin);
        List<String> faculties = new ArrayList<>();
        List<String> departments = new ArrayList<>();
        for (int f = 0; f < 10; f++) {
            String fac = Fixtures.unit(admin, "core:faculty", root, "Perf Fakülte " + f + " " + Fixtures.uniq());
            faculties.add(fac);
            for (int d = 0; d < 10; d++) {
                departments.add(Fixtures.unit(admin, "core:department", fac, "Perf Bölüm " + f + "." + d + " " + Fixtures.uniq()));
            }
        }
        long t0 = System.nanoTime();
        generate(departments);
        jdbc.execute("ANALYZE"); // bulk-loaded domain tables: plan the projection statements with real statistics
        long t1 = System.nanoTime();
        maintenance.rebuildAll();
        long t2 = System.nanoTime();
        // the state autovacuum reaches after a bulk projection (statistics + visibility map), so the timed runs neither
        // race a background vacuum nor plan with stale statistics
        jdbc.execute("VACUUM ANALYZE");

        UUID adminId = jdbc.queryForObject("SELECT id FROM user_account WHERE email = ?", UUID.class, TestClient.ADMIN_EMAIL);
        UltraPrincipal p = new UltraPrincipal(adminId, TestClient.ADMIN_EMAIL, "admin", "tr", null, true);
        String fac = faculties.get(3);
        String dep = departments.get(37);
        Map<String, Object[]> queries = new LinkedHashMap<>();
        queries.put("pub.count institution 5y", q("pub.count", null, List.of(), Map.of()));
        queries.put("pub.count faculty 5y fractional", q("pub.count", fac, List.of(), Map.of("counting", "fractional")));
        queries.put("pub.byUnit institution", q("pub.byUnit", null, List.of(), Map.of()));
        queries.put("pub.trend.byType faculty", q("pub.trend.byType", fac, List.of(), Map.of()));
        queries.put("pub.count.indexed institution", q("pub.count.indexed", null, List.of(), Map.of()));
        queries.put("cit.toWorks institution WOS", q("cit.toWorks", null, List.of(), Map.of("citationSource", "WOS")));
        queries.put("cit.hIndex.institution", q("cit.hIndex.institution", null, List.of(), Map.of("citationSource", "OPENALEX")));
        queries.put("cit.receivedInYear OpenAlex", q("cit.receivedInYear", null, List.of(), Map.of("citationSource", "OPENALEX")));
        queries.put("cit.window3y OpenAlex", q("cit.window3y", null, List.of(), Map.of("citationSource", "OPENALEX")));
        queries.put("q.distribution institution", q("q.distribution", null, List.of(), Map.of()));
        queries.put("q.q1q2.share by unit", q("q.q1q2.share", null, List.of("unit"), Map.of()));
        queries.put("oa.share institution", q("oa.share", null, List.of(), Map.of()));
        queries.put("collab.international.share", q("collab.international.share", null, List.of(), Map.of()));
        queries.put("pub.keywords institution", q("pub.keywords", null, List.of(), Map.of()));
        queries.put("staff.academic.byTitle", q("staff.academic.byTitle", null, List.of(), Map.of()));
        queries.put("pub.perStaff institution", q("pub.perStaff", null, List.of(), Map.of()));
        queries.put("prj.active institution", q("prj.active", null, List.of(), Map.of()));
        queries.put("prj.budget.byCurrency", q("prj.budget.byCurrency", null, List.of(), Map.of()));
        queries.put("pub.byResearcher department", q("pub.byResearcher", dep, List.of(), Map.of()));
        queries.put("cit.topResearchers faculty", q("cit.topResearchers", fac, List.of(), Map.of("citationSource", "OPENALEX")));
        queries.put("staff.table faculty", q("staff.table", fac, List.of(), Map.of()));

        StringBuilder report = new StringBuilder("| Query | p50 ms | p95 ms | max ms |\n|---|---|---|---|\n");
        Map<String, Double> p95s = new LinkedHashMap<>();
        for (var e : queries.entrySet()) {
            List<Double> ms = new ArrayList<>();
            for (int i = 0; i < RUNS + 2; i++) {
                int to = 2025 - (i % 3);
                Map<String, Object> filters = new HashMap<>((Map<String, Object>) e.getValue()[1]);
                filters.put("year", List.of(to - 4, to));
                QueryEngine.Prepared prep = engine.prepare(p, new QueryEngine.Request((String) e.getValue()[0], filters,
                        (List<String>) e.getValue()[2], (Map<String, Object>) e.getValue()[3], 0, 50), QueryEngine.Mode.QUERY);
                long s = System.nanoTime();
                engine.run(prep);
                double d = (System.nanoTime() - s) / 1e6;
                if (i >= 2) {
                    ms.add(d); // two warm-up runs
                }
            }
            Collections.sort(ms);
            double p50 = ms.get(ms.size() / 2);
            double p95 = ms.get((int) Math.ceil(ms.size() * 0.95) - 1);
            p95s.put(e.getKey(), p95);
            report.append(String.format("| %s | %.0f | %.0f | %.0f |%n", e.getKey(), p50, p95, ms.getLast()));
        }
        if (Boolean.getBoolean("perf.explain") && postgres != null) {
            explain(p, queries); // -Dperf.explain=true: EXPLAIN ANALYZE of every statement ≥ 20 ms → target/perf-explain.log
        }
        Map<String, Object> counts = jdbc.queryForMap("SELECT (SELECT count(*) FROM person) AS persons, (SELECT count(*) FROM f_work) AS works, "
                + "(SELECT count(*) FROM f_work_author) AS authorships, (SELECT count(*) FROM f_record) AS records, "
                + "(SELECT count(*) FROM f_work_citation) AS citations, (SELECT count(*) FROM f_work_citation_year) AS yearly");
        String header = String.format("Data: %s; generation %.0f s, full projection (rebuildAll) %.0f s; %d timed runs per query "
                        + "(5-year windows, no result cache).%n%n", counts, (t1 - t0) / 1e9, (t2 - t1) / 1e9, RUNS);
        String out = header + report;
        System.out.println("=== PERF RESULTS ===\n" + out);
        Files.writeString(Path.of("target", "perf-results.md"), out, StandardCharsets.UTF_8);
        assertThat(p95s.values()).allSatisfy(v -> assertThat(v).isLessThan(Double.parseDouble(System.getProperty("perf.limitMs", "300"))));
    }

    /** Plans of the measured statements through auto_explain (server log of the test container). */
    @SuppressWarnings("unchecked")
    private void explain(UltraPrincipal p, Map<String, Object[]> queries) throws Exception {
        jdbc.execute("ALTER SYSTEM SET session_preload_libraries = 'auto_explain'");
        jdbc.execute("ALTER SYSTEM SET auto_explain.log_min_duration = '20ms'");
        jdbc.execute("ALTER SYSTEM SET auto_explain.log_analyze = on");
        jdbc.execute("ALTER SYSTEM SET auto_explain.log_buffers = on");
        jdbc.execute("ALTER SYSTEM SET auto_explain.log_nested_statements = on");
        jdbc.execute("SELECT pg_reload_conf()");
        dataSource.unwrap(com.zaxxer.hikari.HikariDataSource.class).getHikariPoolMXBean().softEvictConnections();
        for (var e : queries.entrySet()) {
            Map<String, Object> filters = new HashMap<>((Map<String, Object>) e.getValue()[1]);
            filters.put("year", List.of(2021, 2025));
            jdbc.execute("SELECT 'PERF-QUERY " + e.getKey().replace("'", "") + "'");
            engine.run(engine.prepare(p, new QueryEngine.Request((String) e.getValue()[0], filters,
                    (List<String>) e.getValue()[2], (Map<String, Object>) e.getValue()[3], 0, 50), QueryEngine.Mode.QUERY));
        }
        Files.writeString(Path.of("target", "perf-explain.log"), postgres.getLogs(), StandardCharsets.UTF_8);
        jdbc.execute("ALTER SYSTEM RESET ALL");
        jdbc.execute("SELECT pg_reload_conf()");
    }

    private static Object[] q(String metric, String unit, List<String> groupBy, Map<String, Object> options) {
        Map<String, Object> f = new HashMap<>();
        if (unit != null) {
            f.put("unit", unit);
        }
        return new Object[]{metric, f, groupBy, options};
    }

    private void generate(List<String> departments) {
        String deps = "{" + String.join(",", departments) + "}";
        jdbc.update("""
                INSERT INTO person (id, version, created_at, updated_at, public_id, slug, given_name, family_name, gender, birth_year, status,
                  public_profile)
                SELECT gen_random_uuid(), 0, now(), now(), 'pf' || lpad(g::text, 8, '0'), 'perf-' || g, 'Perf', 'Person ' || g,
                  CASE WHEN g % 2 = 0 THEN 'F' ELSE 'M' END, 1950 + g % 45, 'ACTIVE', true FROM generate_series(1, ?) g""", PEOPLE);
        jdbc.execute("CREATE TABLE perf_person AS SELECT substr(slug, 6)::int AS n, id FROM person WHERE slug LIKE 'perf-%'");
        jdbc.execute("CREATE UNIQUE INDEX ON perf_person (n)");
        jdbc.update("""
                INSERT INTO affiliation (id, version, created_at, updated_at, person_id, unit_id, staff_position, is_primary, fte_percent, start_date)
                SELECT gen_random_uuid(), 0, now(), now(), pp.id, (?::uuid[])[1 + pp.n % 100],
                  (ARRAY['core:professor','core:associate_professor','tr:assistant_professor','core:lecturer','core:research_assistant',
                         'core:administrative_staff'])[1 + pp.n % 6], true, 100, make_date(2005 + pp.n % 15, 1, 1)
                FROM perf_person pp""", deps);
        jdbc.update("""
                INSERT INTO academic_title_award (id, version, created_at, updated_at, person_id, title_code, conferred_on)
                SELECT gen_random_uuid(), 0, now(), now(), pp.id, CASE WHEN pp.n % 6 = 0 THEN 'core:professor' ELSE 'core:associate_professor' END,
                  make_date(2005 + pp.n % 15, 6, 1) FROM perf_person pp WHERE pp.n % 6 IN (0, 1)""");
        jdbc.update("""
                INSERT INTO publication (id, version, created_at, updated_at, public_id, record_type_code, schema_version, publication_type, title,
                  year, language, open_access, sdgs, is_retracted, visibility, source, institution_address_match, author_count, fwci,
                  citation_percentile, keywords, countries, venue_name)
                SELECT gen_random_uuid(), 0, now(), now(), 'pw' || lpad(g::text, 10, '0'), 'core:journal_article', 0,
                  (ARRAY['core:article','core:article','core:review','core:conference_paper','core:book_chapter'])[1 + g % 5],
                  jsonb_build_object('lang', 'en', 'en', 'Perf work ' || g), 2010 + g % 16, (ARRAY['en','tr','en'])[1 + g % 3],
                  (ARRAY['core:gold','core:green','core:closed',NULL])[1 + g % 4],
                  CASE WHEN g % 4 = 0 THEN ARRAY[(1 + g % 17)::smallint] ELSE '{}' END, g % 97 = 0, 'PUBLIC',
                  CASE WHEN g % 3 = 0 THEN 'MANUAL' ELSE 'MAW' END, (ARRAY['MATCHED','UNKNOWN','CONFIRMED'])[1 + g % 3],
                  2 + g % 6, CASE WHEN g % 3 > 0 THEN (g % 300) / 100.0 END, CASE WHEN g % 2 = 0 THEN (g % 100) / 100.0 END,
                  ARRAY['kw' || (g % 400), 'topic ' || (g % 50)], CASE WHEN g % 3 = 0 THEN ARRAY['TR', (ARRAY['DE','US','GB','TR'])[1 + g % 4]] END,
                  'Journal ' || (g % 900)
                FROM generate_series(1, ?) g""", WORKS);
        jdbc.execute("CREATE TABLE perf_work AS SELECT substr(public_id, 3)::int AS n, id, publication_type FROM publication WHERE public_id LIKE 'pw%'");
        jdbc.execute("CREATE UNIQUE INDEX ON perf_work (n)");
        jdbc.update("""
                INSERT INTO publication_contributor (id, publication_id, position, name, person_id, confirmed, is_corresponding, institution_match)
                SELECT gen_random_uuid(), w.id, k, 'Author ' || k, pp.id, true, k = 1, 'MATCHED'
                FROM perf_work w CROSS JOIN LATERAL generate_series(1, 1 + w.n % 3) k
                JOIN perf_person pp ON pp.n = ((w.n * 7 + k * 131) % ?) + 1""", PEOPLE);
        jdbc.update("""
                INSERT INTO publication_source_metric (publication_id, source, external_id, citations, citations_alt, active, updated_at)
                SELECT w.id, s.src, s.src || ':' || w.n, (w.n * s.m) % 80, CASE WHEN s.src = 'WOS' THEN (w.n * s.m) % 90 END, true, now()
                FROM perf_work w CROSS JOIN (VALUES ('WOS', 3), ('SCOPUS', 5), ('OPENALEX', 7)) AS s(src, m)
                WHERE (w.n + s.m) % 10 < 7""");
        jdbc.update("""
                INSERT INTO publication_citation_year (publication_id, source, year, citations)
                SELECT w.id, 'OPENALEX', y, (w.n + y) % 9 FROM perf_work w
                JOIN publication p ON p.id = w.id CROSS JOIN LATERAL generate_series(p.year, least(p.year + 4, 2025)) y
                WHERE EXISTS (SELECT 1 FROM publication_source_metric m WHERE m.publication_id = w.id AND m.source = 'OPENALEX')""");
        jdbc.update("""
                INSERT INTO publication_quartile (publication_id, source, best_quartile, metric_year, pub_year, proxy_year)
                SELECT w.id, 'SJR', (ARRAY['Q1','Q2','Q3','Q4',NULL])[1 + w.n % 5], p.year, p.year, w.n % 10 = 0
                FROM perf_work w JOIN publication p ON p.id = w.id WHERE w.publication_type IN ('core:article', 'core:review')""");
        jdbc.update("""
                INSERT INTO publication_index (publication_id, index_code)
                SELECT w.id, 'wos:sci_e' FROM perf_work w WHERE w.n % 5 < 2
                UNION ALL SELECT w.id, 'core:scopus' FROM perf_work w WHERE w.n % 5 < 3""");
        jdbc.update("""
                INSERT INTO cv_record (id, version, created_at, updated_at, public_id, record_type_code, core_kind, schema_version, title, period_start,
                  period_end, status_code, programme_code, amount, currency, visibility)
                SELECT gen_random_uuid(), 0, now(), now(), 'pr' || lpad(g::text, 10, '0'), 'core:project', 'PROJECT', 0,
                  jsonb_build_object('lang', 'en', 'en', 'Perf project ' || g), (2012 + g % 13) || '-0' || (1 + g % 9) || '-01',
                  (2014 + g % 13) || '-12-31', (ARRAY['core:ongoing','core:completed','core:cancelled'])[1 + g % 3],
                  (ARRAY['tr:tubitak','tr:bap','core:industry','eu:horizon_europe'])[1 + g % 4], 1000 * (1 + g % 500),
                  (ARRAY['TRY','USD','EUR'])[1 + g % 3], 'PUBLIC' FROM generate_series(1, ?) g""", PROJECTS);
        jdbc.update("""
                INSERT INTO record_participant (id, record_id, position, name, person_id, role, confirmed)
                SELECT gen_random_uuid(), r.id, k, 'P', pp.id, CASE WHEN k = 1 THEN 'core:principal_investigator' ELSE 'core:co_investigator' END, true
                FROM (SELECT id, substr(public_id, 3)::int AS n FROM cv_record WHERE public_id LIKE 'pr%') r
                CROSS JOIN LATERAL generate_series(1, 1 + r.n % 3) k JOIN perf_person pp ON pp.n = ((r.n * 11 + k * 17) % ?) + 1""", PEOPLE);
    }
}
