package net.rdlultra.analytics.internal;

import net.rdlultra.Fixtures;
import net.rdlultra.IntegrationTest;
import net.rdlultra.TestClient;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.core.io.ClassPathResource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.MockMvc;

import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * V23 / §6.4: the per-work values carried on every authorship row (w_*, c_*, win3_*, ys_*, q_*, qx_*) equal the work,
 * citation, yearly-series and quartile facts they are derived from — after a projection and after the snapshot back-fill
 * of the migration.
 */
@IntegrationTest
class CarriedWorkFactsTest {

    @Autowired
    MockMvc mvc;
    @Autowired
    JdbcTemplate jdbc;
    @Autowired
    Projector projector;

    /** Carried value differs from the source facts (0 rows expected). */
    static String mismatches(String a, String w, String cit, String cy, String q, String scope) {
        StringBuilder cond = new StringBuilder();
        for (String col : WorkQueries.CARRIED_WORK_COLUMNS) {
            cond.append(cond.isEmpty() ? "" : " OR ").append(a).append(".w_").append(col).append(" IS DISTINCT FROM w.").append(col);
        }
        for (String src : List.of("WOS", "WOS_ALL", "SCOPUS", "OPENALEX", "TRDIZIN", "SCHOLAR")) {
            cond.append(" OR ").append(a).append(".c_").append(src.toLowerCase(java.util.Locale.ROOT)).append(" IS DISTINCT FROM (SELECT x.citations FROM ")
                    .append(cit).append(" x WHERE x.work_id = w.work_id AND x.source = '").append(src).append("'").append(scope).append(")");
        }
        for (String src : List.of("WOS", "OPENALEX")) {
            String l = src.toLowerCase(java.util.Locale.ROOT);
            cond.append(" OR ").append(a).append(".win3_").append(l).append(" IS DISTINCT FROM (SELECT sum(y.citations) FROM ").append(cy)
                    .append(" y WHERE y.work_id = w.work_id AND y.source = '").append(src)
                    .append("' AND y.year BETWEEN w.year AND w.year + 2").append(scope).append(")")
                    .append(" OR ").append(a).append(".ys_").append(l).append(" IS DISTINCT FROM EXISTS (SELECT 1 FROM ").append(cy)
                    .append(" y WHERE y.work_id = w.work_id AND y.source = '").append(src).append("'").append(scope).append(")");
        }
        for (String src : List.of("SJR", "JCR", "SCOPUS_CITESCORE")) {
            String l = src.toLowerCase(java.util.Locale.ROOT);
            cond.append(" OR ").append(a).append(".q_").append(l).append(" IS DISTINCT FROM (SELECT x.quartile FROM ").append(q)
                    .append(" x WHERE x.work_id = w.work_id AND x.source = '").append(src).append("'").append(scope).append(")")
                    .append(" OR ").append(a).append(".qx_").append(l)
                    .append(" IS DISTINCT FROM (SELECT ((CASE WHEN x.proxy_year THEN 1 ELSE 0 END) + (CASE WHEN x.future_proxy THEN 2 ELSE 0 END))::smallint FROM ")
                    .append(q).append(" x WHERE x.work_id = w.work_id AND x.source = '").append(src).append("'").append(scope).append(")");
        }
        return "(" + cond + ")";
    }

    @Test
    void carriedValuesMatchTheWorkFactsLiveAndInSnapshots() throws Exception {
        TestClient admin = TestClient.admin(mvc);
        String root = Fixtures.rootUnit(admin);
        String unit = Fixtures.unit(admin, "core:faculty", root, "Taşınan Değerler " + Fixtures.uniq());
        UUID person = UUID.fromString((String) Fixtures.person(admin, "Carry", "Facts" + Fixtures.uniq(), unit,
                "core:professor", Map.of()).get("id"));
        UUID w1 = UUID.randomUUID();
        UUID w2 = UUID.randomUUID();
        String tag = Fixtures.uniq();
        for (Object[] w : new Object[][]{{w1, "core:article", 2019}, {w2, "core:book", 2023}}) {
            jdbc.update("""
                    INSERT INTO publication (id, version, created_at, updated_at, public_id, record_type_code, schema_version,
                      publication_type, title, year, language, open_access, sdgs, is_retracted, visibility, source,
                      institution_address_match, author_count, fwci, citation_percentile, keywords, countries, venue_name)
                    VALUES (?, 0, now(), now(), ?, 'core:journal_article', 0, ?, jsonb_build_object('lang', 'en', 'en', 'Carried'),
                      ?, 'en', 'core:gold', ARRAY[3]::smallint[], false, 'PUBLIC', 'MAW', 'MATCHED', 3, 1.25, 0.95,
                      ARRAY['Heat', 'islands'], ARRAY['TR', 'DE'], 'Journal of Carrying')""",
                    w[0], "cw" + tag + w[2], w[1], ((Integer) w[2]).shortValue());
            jdbc.update("""
                    INSERT INTO publication_contributor (id, publication_id, position, name, person_id, confirmed, is_corresponding,
                      institution_match) VALUES (gen_random_uuid(), ?, 1, 'Facts, C.', ?, true, true, 'MATCHED')""", w[0], person);
        }
        // citations: WOS (with All Databases) and OpenAlex with a yearly series; quartiles with proxy flags
        jdbc.update("""
                INSERT INTO publication_source_metric (publication_id, source, external_id, citations, citations_alt, active, updated_at)
                VALUES (?, 'WOS', 'w1', 12, 15, true, now()), (?, 'OPENALEX', 'o1', 20, NULL, true, now()),
                       (?, 'SCOPUS', 's2', 0, NULL, true, now())""", w1, w1, w2);
        jdbc.update("""
                INSERT INTO publication_citation_year (publication_id, source, year, citations)
                VALUES (?, 'OPENALEX', 2019, 2), (?, 'OPENALEX', 2020, 5), (?, 'OPENALEX', 2021, 4), (?, 'OPENALEX', 2022, 9)""",
                w1, w1, w1, w1);
        jdbc.update("""
                INSERT INTO publication_quartile (publication_id, source, best_quartile, metric_year, pub_year, proxy_year)
                VALUES (?, 'SJR', 'Q1', 2019, 2019, true), (?, 'JCR', 'Q2', 2020, 2019, false)""", w1, w1);
        projector.projectWorks(List.of(w1, w2));

        Map<String, Object> row = jdbc.queryForMap("SELECT * FROM f_work_author WHERE work_id = ?", w1);
        assertThat(((Number) row.get("w_year")).intValue()).isEqualTo(2019);
        assertThat(row.get("c_wos")).isEqualTo(12);
        assertThat(row.get("c_wos_all")).isEqualTo(15);
        assertThat(row.get("c_scopus")).isNull();
        assertThat(row.get("win3_openalex")).as("2019–2021").isEqualTo(11);
        assertThat(row.get("ys_openalex")).isEqualTo(true);
        assertThat(row.get("ys_wos")).isEqualTo(false);
        assertThat(row.get("q_sjr")).isEqualTo("Q1");
        assertThat(((Number) row.get("qx_sjr")).intValue()).isEqualTo(1);
        assertThat(((Number) row.get("qx_jcr")).intValue()).as("metric year after the publication year").isEqualTo(2);
        assertThat(jdbc.queryForObject("SELECT c_scopus FROM f_work_author WHERE work_id = ?", Integer.class, w2)).isZero();

        String ids = Projector.array(List.of(w1, w2));
        Integer live = jdbc.queryForObject("SELECT count(*) FROM f_work_author a JOIN f_work w ON w.work_id = a.work_id "
                + "WHERE a.work_id = ANY(?::uuid[]) AND " + mismatches("a", "w", "f_work_citation", "f_work_citation_year",
                "f_work_quartile", ""), Integer.class, ids);
        assertThat(live).isZero();

        // snapshot rows without the carried columns (frozen before V23) are back-filled by the migration statement
        UUID snap = UUID.randomUUID();
        for (String t : List.of("work", "work_author", "work_citation", "work_citation_year", "work_quartile")) {
            jdbc.update("INSERT INTO s_" + t + " SELECT ?, f.* FROM f_" + t + " f WHERE f.work_id = ANY(?::uuid[])", snap, ids);
        }
        StringBuilder nulls = new StringBuilder();
        for (String col : List.of("w_year", "w_eligible", "w_keywords", "c_wos", "c_openalex", "win3_openalex", "ys_openalex",
                "q_sjr", "qx_sjr", "qx_jcr")) {
            nulls.append(nulls.isEmpty() ? "" : ", ").append(col).append(" = NULL");
        }
        jdbc.update("UPDATE s_work_author SET " + nulls + " WHERE snapshot_id = ?", snap);
        String migration = new ClassPathResource("db/migration/V23__analytics_carried_work_facts.sql").getContentAsString(StandardCharsets.UTF_8);
        int from = migration.indexOf("UPDATE s_work_author");
        String backfill = migration.substring(from, migration.indexOf(';', from));
        jdbc.update(backfill + " AND a.snapshot_id = ?", snap);
        Integer snapshot = jdbc.queryForObject("SELECT count(*) FROM s_work_author a JOIN s_work w ON w.snapshot_id = a.snapshot_id "
                + "AND w.work_id = a.work_id WHERE a.snapshot_id = ? AND "
                + mismatches("a", "w", "s_work_citation", "s_work_citation_year", "s_work_quartile", "")
                .replace("x.work_id = w.work_id", "x.work_id = w.work_id AND x.snapshot_id = w.snapshot_id")
                .replace("y.work_id = w.work_id", "y.work_id = w.work_id AND y.snapshot_id = w.snapshot_id"), Integer.class, snap);
        assertThat(snapshot).isZero();
        Integer copied = jdbc.queryForObject("SELECT count(*) FROM (SELECT * FROM s_work_author WHERE snapshot_id = ? "
                + "EXCEPT ALL SELECT ?::uuid, f.* FROM f_work_author f WHERE f.work_id = ANY(?::uuid[])) d", Integer.class, snap, snap, ids);
        assertThat(copied).as("back-filled snapshot rows equal the projected rows").isZero();
        for (String t : List.of("work", "work_author", "work_citation", "work_citation_year", "work_quartile")) {
            jdbc.update("DELETE FROM s_" + t + " WHERE snapshot_id = ?", snap);
        }
    }
}
