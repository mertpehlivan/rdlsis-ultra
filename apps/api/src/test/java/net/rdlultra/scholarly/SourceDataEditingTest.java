package net.rdlultra.scholarly;

import net.rdlultra.Fixtures;
import net.rdlultra.IntegrationTest;
import net.rdlultra.TestClient;
import net.rdlultra.scholarly.PublicationIngest.SourceAuthor;
import net.rdlultra.scholarly.PublicationIngest.SourceMetric;
import net.rdlultra.scholarly.PublicationIngest.SourcePublication;
import net.rdlultra.scholarly.PublicationIngest.SourceQuartile;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.MockMvc;

import java.math.BigDecimal;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static net.rdlultra.TestClient.json;
import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * Source data from MAW (identifiers, citations, quartiles, indexes, FWCI, …) is editable: corrections are marked,
 * survive a re-sync, reach the statistics and can be reverted to the MAW value; managers edit on behalf (ADMIN).
 */
@IntegrationTest
class SourceDataEditingTest {

    @Autowired
    MockMvc mvc;
    @Autowired
    JdbcTemplate jdbc;
    @Autowired
    PublicationIngest ingest;

    private static SourcePublication maw(long mawId, String title) {
        return new SourcePublication(mawId, "core:article", Map.of("lang", "en", "en", title), 2023, null,
                "Journal of Source Data", "4", "2", "10-20", "en", null, "WOS:000123456789012", "2-s2.0-85000000001",
                null, "W4300000001", null, null, null, null, null, null, false, List.of(9), new BigDecimal("1.25"),
                new BigDecimal("0.8"),
                List.of(new SourceAuthor("Kaynak, Selin", 1, null, true, null, true),
                        new SourceAuthor("Doe, Jane", 2, null, false, null, false)),
                List.of(new SourceMetric("WOS", "WOS:000123456789012", 10, 12, true, null, Map.of(2024, 6, 2025, 4)),
                        new SourceMetric("SCOPUS", "2-s2.0-85000000001", 8, null, true, null, null)),
                List.of(new SourceQuartile("JCR", "Q2", 2023, 2023, false, new BigDecimal("3.1"))),
                List.of("wos:sci_e"), 5, List.of("TR", "DE"));
    }

    @Test
    @SuppressWarnings("unchecked")
    void correctKeepRevertAndOnBehalf() throws Exception {
        TestClient admin = TestClient.admin(mvc);
        admin.post("/api/v1/admin/forms/catalog/install?region=TR", Map.of()).andExpect(status().isOk());
        String n = Fixtures.uniq();
        String unit = Fixtures.unit(admin, "core:faculty", Fixtures.rootUnit(admin), "Kaynak Fakültesi " + n);
        String person = (String) Fixtures.person(admin, "Selin", "Kaynak" + n, unit, "core:professor", Map.of()).get("id");
        String stranger = (String) Fixtures.person(admin, "Oya", "Yabancı" + n, unit, "core:professor", Map.of()).get("id");
        TestClient owner = Fixtures.account(mvc, jdbc, admin, person, "selin" + n + "@example.edu");
        TestClient other = Fixtures.account(mvc, jdbc, admin, stranger, "oya" + n + "@example.edu");
        long mawId = Math.abs(UUID.randomUUID().getMostSignificantBits() % 1_000_000_000L) + 5_000_000_000L;

        UUID work = ingest.upsert(UUID.fromString(person), "core:journal_article", maw(mawId, "Editable source data " + n)).publicationId();
        String url = "/api/v1/people/" + person + "/publications/" + work + "/source-data";

        // 1. the editor shows MAW values, nothing corrected yet
        Map<String, Object> view = json(owner.get(url).andExpect(status().isOk()));
        Map<String, Object> current = (Map<String, Object>) view.get("current");
        assertThat(view.get("fromMaw")).isEqualTo(true);
        assertThat((Map<String, Object>) view.get("provenance")).isEmpty();
        assertThat(view.get("source")).isEqualTo(current);
        assertThat((Map<String, Object>) current.get("identifiers"))
                .containsEntry("wos", "WOS:000123456789012").containsEntry("openalex", "W4300000001");
        assertThat((Map<String, Object>) current.get("citations")).containsKeys("WOS", "SCOPUS");
        assertThat(current.get("indexes")).isEqualTo(List.of("wos:sci_e"));

        // 2. corrections: changed values only are marked MANUAL
        Map<String, Object> data = new HashMap<>(current);
        data.put("identifiers", Map.of("wos", "WOS:000123456789012", "scopus", "2-s2.0-85000000001",
                "openalex", "W4300000001", "pmid", "0012345"));
        data.put("citations", Map.of("WOS", Map.of("citations", 15, "citationsAlt", 20), "SCOPUS", Map.of("citations", 8),
                "TRDIZIN", Map.of("citations", 3)));
        data.put("quartiles", Map.of("JCR", Map.of("quartile", "q1", "metricYear", 2024, "value", 4.2)));
        data.put("indexes", List.of());
        data.put("fwci", 2);
        data.put("countries", List.of("tr", "de", "us"));
        long version = ((Number) view.get("version")).longValue();
        view = json(owner.put(url, Map.of("version", version, "data", data)).andExpect(status().isOk()));
        assertThat((Map<String, Object>) view.get("provenance")).containsOnlyKeys("id.pmid", "citations.WOS", "citations.TRDIZIN",
                "quartile.JCR", "indexes", "fwci", "countries").containsValue("MANUAL");
        assertThat(jdbc.queryForObject("select citations from publication_source_metric where publication_id = ? and source = 'WOS'",
                Integer.class, work)).isEqualTo(15);
        assertThat(jdbc.queryForObject("select value from publication_identifier where publication_id = ? and scheme = 'pmid' and deleted_at is null",
                String.class, work)).isEqualTo("12345");
        assertThat(jdbc.queryForObject("select best_quartile from publication_quartile where publication_id = ? and source = 'JCR'",
                String.class, work)).isEqualTo("Q1");
        assertThat(jdbc.queryForObject("select count(*) from publication_index where publication_id = ?", Integer.class, work)).isZero();
        assertThat(jdbc.queryForObject("select count(*) from audit_event where action = 'publication.source_data' and entity_id = ?",
                Long.class, work.toString())).isEqualTo(1L);
        // statistics use the corrected values
        Fixtures.await("corrected FWCI projected", () -> new BigDecimal("2").compareTo(
                jdbc.queryForObject("select coalesce(fwci, 0) from f_work where work_id = ?", BigDecimal.class, work)) == 0);

        // the data-quality list marks works with hand-entered source data
        Map<String, Object> drillBody = new HashMap<>();
        drillBody.put("metric", "dq.manualSourceData");
        drillBody.put("filters", Map.of());
        drillBody.put("groupBy", List.of());
        drillBody.put("options", Map.of());
        Fixtures.await("marked in data quality", () -> {
            try {
                return String.valueOf(json(admin.post("/api/v1/analytics/drill", drillBody).andExpect(status().isOk())).get("rows"))
                        .contains("Editable source data " + n);
            } catch (Exception e) {
                throw new IllegalStateException(e);
            }
        });

        // 3. refused: bad values, stale version, someone who is not an author
        long v2 = ((Number) view.get("version")).longValue();
        Map<String, Object> bad = new HashMap<>(data);
        bad.put("quartiles", Map.of("JCR", Map.of("quartile", "Q5")));
        owner.put(url, Map.of("version", v2, "data", bad)).andExpect(status().isUnprocessableContent())
                .andExpect(jsonPath("$.code").value("invalid_quartile"));
        bad.put("quartiles", Map.of());
        bad.put("identifiers", Map.of("wos", "not-an-id"));
        owner.put(url, Map.of("version", v2, "data", bad)).andExpect(status().isUnprocessableContent())
                .andExpect(jsonPath("$.code").value("invalid_wos_ut"));
        owner.put(url, Map.of("version", version, "data", data)).andExpect(status().isConflict());
        other.get("/api/v1/people/" + person + "/publications/" + work + "/source-data").andExpect(status().isForbidden());

        // 4. a MAW re-sync keeps every correction and refreshes the rest
        ingest.upsert(UUID.fromString(person), "core:journal_article", maw(mawId, "Editable source data " + n));
        assertThat(jdbc.queryForList("select source || '=' || citations from publication_source_metric where publication_id = ? order by 1",
                String.class, work)).containsExactly("SCOPUS=8", "TRDIZIN=3", "WOS=15");
        assertThat(jdbc.queryForObject("select best_quartile from publication_quartile where publication_id = ? and source = 'JCR'",
                String.class, work)).isEqualTo("Q1");
        assertThat(jdbc.queryForObject("select count(*) from publication_index where publication_id = ?", Integer.class, work)).isZero();
        assertThat(jdbc.queryForObject("select fwci from publication where id = ?", BigDecimal.class, work)).isEqualByComparingTo("2");
        assertThat(jdbc.queryForObject("select array_to_string(countries, ',') from publication where id = ?", String.class, work))
                .isEqualTo("DE,TR,US");
        assertThat(jdbc.queryForObject("select count(*) from publication_citation_year where publication_id = ?", Integer.class, work))
                .isEqualTo(2);

        // 5. revert to the MAW value
        view = json(owner.get(url));
        view = json(owner.put(url, Map.of("version", ((Number) view.get("version")).longValue(), "data", view.get("current"),
                "revert", List.of("citations.WOS", "indexes"))).andExpect(status().isOk()));
        assertThat((Map<String, Object>) view.get("provenance")).containsEntry("citations.WOS", "MAW").containsEntry("indexes", "MAW");
        assertThat(jdbc.queryForObject("select citations_alt from publication_source_metric where publication_id = ? and source = 'WOS'",
                Integer.class, work)).isEqualTo(12);
        assertThat(jdbc.queryForList("select source || ':' || index_code from publication_index where publication_id = ?",
                String.class, work)).containsExactly("MAW:wos:sci_e");

        // 6. a manager edits on behalf: ADMIN provenance
        view = json(admin.get(url).andExpect(status().isOk()));
        Map<String, Object> adminData = new HashMap<>((Map<String, Object>) view.get("current"));
        adminData.put("authorCount", 7);
        view = json(admin.put(url, Map.of("version", ((Number) view.get("version")).longValue(), "data", adminData))
                .andExpect(status().isOk()));
        assertThat((Map<String, Object>) view.get("provenance")).containsEntry("author_count", "ADMIN");

        // 7. clearing a hand-entered value the source never had leaves nothing marked
        Map<String, Object> cleared = new HashMap<>((Map<String, Object>) view.get("current"));
        Map<String, Object> ids = new HashMap<>((Map<String, Object>) cleared.get("identifiers"));
        ids.remove("pmid");
        cleared.put("identifiers", ids);
        view = json(owner.put(url, Map.of("version", ((Number) view.get("version")).longValue(), "data", cleared))
                .andExpect(status().isOk()));
        assertThat((Map<String, Object>) view.get("provenance")).doesNotContainKey("id.pmid");
        assertThat(jdbc.queryForObject("select count(*) from publication_identifier where publication_id = ? and scheme = 'pmid' and deleted_at is null",
                Integer.class, work)).isZero();

        // 8. citations by academic-incentive category (citing year → category), entered by hand, kept by a re-sync
        Map<String, Object> incentive = new HashMap<>((Map<String, Object>) view.get("current"));
        incentive.put("incentiveCitations", Map.of("2024", Map.of("WOS_JOURNAL", 3, "INTL_BOOK", 1, "ULAKBIM_JOURNAL", 0),
                "2025", Map.of("FIELD_INDEX_JOURNAL", 2)));
        long v8 = ((Number) view.get("version")).longValue();
        Map<String, Object> wrongCategory = new HashMap<>(incentive);
        wrongCategory.put("incentiveCitations", Map.of("2024", Map.of("PATENT", 1)));
        owner.put(url, Map.of("version", v8, "data", wrongCategory)).andExpect(status().isUnprocessableContent())
                .andExpect(jsonPath("$.code").value("unknown_citation_category"));
        wrongCategory.put("incentiveCitations", Map.of("1800", Map.of("WOS_JOURNAL", 1)));
        owner.put(url, Map.of("version", v8, "data", wrongCategory)).andExpect(status().isUnprocessableContent())
                .andExpect(jsonPath("$.code").value("invalid_citation_year"));
        view = json(owner.put(url, Map.of("version", v8, "data", incentive)).andExpect(status().isOk()));
        assertThat((Map<String, Object>) view.get("provenance")).containsEntry("incentive_citations", "MANUAL");
        assertThat((Map<String, Object>) ((Map<String, Object>) view.get("current")).get("incentiveCitations"))
                .isEqualTo(Map.of("2024", Map.of("INTL_BOOK", 1, "WOS_JOURNAL", 3), "2025", Map.of("FIELD_INDEX_JOURNAL", 2)));
        ingest.upsert(UUID.fromString(person), "core:journal_article", maw(mawId, "Editable source data " + n));
        assertThat(jdbc.queryForList("""
                select year || ':' || category || '=' || citations from publication_incentive_citation
                where publication_id = ? order by 1""", String.class, work))
                .containsExactly("2024:INTL_BOOK=1", "2024:WOS_JOURNAL=3", "2025:FIELD_INDEX_JOURNAL=2");
    }
}
