package net.rdlultra.publicsite;

import net.rdlultra.Fixtures;
import net.rdlultra.IntegrationTest;
import net.rdlultra.TestClient;
import net.rdlultra.shared.domain.Ids;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.MockMvc;

import java.math.BigDecimal;
import java.sql.Timestamp;
import java.time.Instant;
import java.time.LocalDate;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static net.rdlultra.TestClient.json;
import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/** Statistics tab of a public researcher profile: only public works, only public co-author profiles linked, 404 gate. */
@IntegrationTest
class PublicResearcherStatsTest {

    @Autowired
    MockMvc mvc;
    @Autowired
    JdbcTemplate jdbc;

    private UUID work(TestClient admin, String type, String personId, String title, String pubType, int year, String venue,
                      List<Map<String, Object>> contributors) throws Exception {
        Map<String, Object> w = json(admin.post("/api/v1/people/" + personId + "/publications", Map.of("recordTypeCode", type,
                "data", Map.of("title", Map.of("lang", "tr", "tr", title), "publication_type", pubType, "year", year,
                        "venue", venue, "contributors", contributors))).andExpect(status().isCreated()));
        return UUID.fromString((String) w.get("id"));
    }

    private void obs(String personId, String source, String metric, int value, Instant at) {
        jdbc.update("insert into metric_observation (id, person_id, source, metric, value, computed, observed_at, source_date) "
                + "values (?, ?, ?, ?, ?, false, ?, ?)", Ids.newId(), UUID.fromString(personId), source, metric,
                BigDecimal.valueOf(value), Timestamp.from(at), Timestamp.from(at));
    }

    private void citations(UUID work, String source, int year, int n) {
        jdbc.update("insert into publication_source_metric (publication_id, source, citations, active, updated_at) "
                + "values (?, ?, ?, true, now()) on conflict do nothing", work, source, n);
        jdbc.update("insert into publication_citation_year (publication_id, source, year, citations) values (?, ?, ?, ?)",
                work, source, (short) year, n);
    }

    @Test
    @SuppressWarnings("unchecked")
    void publicResearcherStatistics() throws Exception {
        TestClient admin = TestClient.admin(mvc);
        String n = Fixtures.uniq();
        String type = "inst:pubstats_" + n;
        admin.post("/api/v1/admin/forms/types", Map.of("code", type, "coreKind", "PUBLICATION",
                "type", Map.of("groupCode", "test", "sortOrder", 1, "name", Map.of("tr", "Makale", "en", "Article", "az", "Məqalə"))))
                .andExpect(status().isCreated());
        admin.post("/api/v1/admin/forms/" + type + "/publish", Map.of()).andExpect(status().isOk());
        String unit = Fixtures.unit(admin, "core:faculty", Fixtures.rootUnit(admin), "İstatistik Fakültesi " + n);
        Map<String, Object> me = Fixtures.person(admin, "Aylin", "Sayar" + n, unit, "core:professor", Map.of("publicProfile", true));
        String meId = (String) me.get("id");
        String slug = (String) me.get("slug");
        Map<String, Object> colleague = Fixtures.person(admin, "Burak", "Ortak" + n, unit, "core:professor",
                Map.of("publicProfile", true));
        String colleagueId = (String) colleague.get("id");
        jdbc.update("update person set photo_object_key = ? where id = ?", "abcdef123456photo" + n, UUID.fromString(colleagueId));
        String hiddenId = (String) Fixtures.person(admin, "Cemre", "Gizli" + n, unit, "core:professor",
                Map.of("publicProfile", false)).get("id");
        String hiddenSlug = jdbc.queryForObject("select slug from person where id = ?", String.class, UUID.fromString(hiddenId));

        Map<String, Object> mine = Map.of("name", "Sayar, Aylin", "personId", meId, "corresponding", true);
        Map<String, Object> mineLast = Map.of("name", "Sayar, A.", "personId", meId);
        Map<String, Object> burak = Map.of("name", "Ortak, B.", "personId", colleagueId);
        Map<String, Object> cemre = Map.of("name", "Gizli, C.", "personId", hiddenId);
        Map<String, Object> smith = Map.of("name", "Smith, John");
        UUID w1 = work(admin, type, meId, "Birinci eser " + n, "core:article", 2022, "Journal of Materials",
                List.of(mine, burak, cemre, smith));
        UUID w2 = work(admin, type, meId, "İkinci eser " + n, "core:article", 2023, "journal of  materials",
                List.of(burak, Map.of("name", "smith,  john"), mineLast));
        UUID w3 = work(admin, type, meId, "Üçüncü eser " + n, "core:conference_paper", 2023, "Proceedings X " + n,
                List.of(Map.of("name", "Sayar, Aylin", "personId", meId)));
        jdbc.update("update publication set open_access = 'core:gold', fwci = 1.5, countries = '{TR,DE}' where id = ?", w1);
        jdbc.update("update publication set open_access = 'core:closed', fwci = 0.5, countries = '{tr}' where id = ?", w2);

        // never counted: private, institution-only and deleted works (with a private-only co-author and venue)
        Map<String, Object> secretCo = Map.of("name", "Saklı, Ortak" + n);
        UUID priv = work(admin, type, meId, "Gizli eser " + n, "core:book", 2019, "Secret Venue " + n, List.of(mine, secretCo, cemre));
        UUID inst = work(admin, type, meId, "Kurum içi eser " + n, "core:book", 2019, "Secret Venue " + n, List.of(mine, secretCo));
        UUID gone = work(admin, type, meId, "Silinmiş eser " + n, "core:book", 2019, "Secret Venue " + n, List.of(mine, secretCo));
        jdbc.update("update publication set visibility = 'PRIVATE', fwci = 9, open_access = 'core:gold' where id = ?", priv);
        jdbc.update("update publication set visibility = 'INSTITUTION' where id = ?", inst);
        jdbc.update("update publication set deleted_at = now() where id = ?", gone);

        int y = LocalDate.now(java.time.ZoneOffset.UTC).getYear();
        citations(w1, "WOS", y - 1, 4);
        citations(w1, "OPENALEX", y - 1, 6);
        citations(w2, "WOS", y, 2);
        citations(priv, "WOS", y - 1, 100);
        Instant now = Instant.now().truncatedTo(ChronoUnit.SECONDS);
        obs(meId, "WOS", "h_index", 3, now.minus(30, ChronoUnit.DAYS));
        obs(meId, "WOS", "h_index", 5, now);
        obs(meId, "WOS", "citations_total", 120, now);
        obs(meId, "SCOPUS", "h_index", 6, now);
        obs(meId, "SCOPUS", "citations_total", 100, now);
        obs(meId, "SCOPUS", "works_count", 30, now);

        TestClient anon = new TestClient(mvc);
        // the public list is the reference set
        assertThat(json(anon.get("/api/v1/public/publications?researcher=" + slug))).containsEntry("total", 3);
        String body = anon.get("/api/v1/public/researchers/" + slug + "/stats?locale=en").andExpect(status().isOk())
                .andExpect(header().string("Cache-Control", "max-age=300, public")).andReturn().getResponse().getContentAsString();
        Map<String, Object> stats = net.rdlultra.shared.json.Json.read(body, Map.class);
        assertThat(stats).containsOnlyKeys("summary", "publicationsByYear", "publicationsByType", "topVenues", "topCoAuthors",
                "sources", "citationsByYear", "openAccess", "authorship", "international", "fwci",
                "publicationPower");
        assertThat(body).doesNotContain("Secret Venue").doesNotContain("Saklı").doesNotContain("Gizli eser")
                .doesNotContain(hiddenSlug).doesNotContain("Cemre");

        Map<String, Object> summary = (Map<String, Object>) stats.get("summary");
        assertThat(summary).containsEntry("totalPublications", 3).containsEntry("firstYear", 2022).containsEntry("lastYear", 2023)
                .containsEntry("activeYears", 2).containsEntry("mostProductiveYear", 2023).containsEntry("mostProductiveCount", 2)
                .containsEntry("totalCitations", 120).containsEntry("maxHIndex", 6);
        assertThat(((Number) summary.get("avgPerYear")).doubleValue()).isEqualTo(1.5);
        assertThat(stats.get("publicationsByYear")).isEqualTo(List.of(Map.of("year", 2022, "count", 1), Map.of("year", 2023, "count", 2)));
        assertThat((List<Map<String, Object>>) stats.get("publicationsByType")).containsExactly(
                Map.of("code", "core:article", "label", typeLabel("core:article"), "count", 2),
                Map.of("code", "core:conference_paper", "label", typeLabel("core:conference_paper"), "count", 1));
        List<Map<String, Object>> venues = (List<Map<String, Object>>) stats.get("topVenues");
        assertThat(venues).hasSize(2);
        assertThat((String) venues.getFirst().get("name")).isEqualToIgnoringCase("Journal of Materials");
        assertThat(venues.getFirst()).containsEntry("count", 2);

        List<Map<String, Object>> co = (List<Map<String, Object>>) stats.get("topCoAuthors");
        assertThat(co).hasSize(3).noneMatch(c -> String.valueOf(c.get("name")).contains("Sayar"));
        Map<String, Object> b = co.stream().filter(c -> slugOf(colleague).equals(c.get("slug"))).findFirst().orElseThrow();
        assertThat(b).containsEntry("name", "Burak Ortak" + n).containsEntry("count", 2);
        assertThat((String) b.get("photoUrl")).isEqualTo("/api/v1/public/researchers/" + slugOf(colleague) + "/photo?v=abcdef123456");
        Map<String, Object> s = co.stream().filter(c -> "Smith, John".equalsIgnoreCase(String.valueOf(c.get("name")))
                || "smith, john".equals(c.get("name"))).findFirst().orElseThrow();
        assertThat(s).containsEntry("count", 2).containsEntry("slug", null).containsEntry("photoUrl", null);
        // a co-author without a public profile: by-line name only, no link, no photo
        assertThat(co).anySatisfy(c -> assertThat(c).containsEntry("name", "Gizli, C.").containsEntry("slug", null)
                .containsEntry("photoUrl", null).containsEntry("count", 1));

        List<Map<String, Object>> sources = (List<Map<String, Object>>) stats.get("sources");
        assertThat(sources).extracting(x -> x.get("source")).containsExactly("SCOPUS", "WOS");
        assertThat(sources.get(1)).containsEntry("hIndex", 5).containsEntry("citations", 120).containsEntry("i10", null)
                .containsEntry("documents", null);
        assertThat(sources.getFirst()).containsEntry("documents", 30);
        assertThat(sources.getFirst().get("asOf")).isNotNull();

        List<Map<String, Object>> cy = (List<Map<String, Object>>) stats.get("citationsByYear");
        assertThat(cy).hasSize(10);
        assertThat(cy.getFirst().get("year")).isEqualTo(y - 9);
        assertThat(cy.get(8)).isEqualTo(Map.of("year", y - 1, "bySource", Map.of("OPENALEX", 6, "WOS", 4)));
        assertThat(cy.get(9)).isEqualTo(Map.of("year", y, "bySource", Map.of("OPENALEX", 0, "WOS", 2)));

        // power graph: public works only, citations = highest source count, JCR quartile first, strongest index
        jdbc.update("insert into publication_quartile (publication_id, source, best_quartile, metric_year) values (?, 'SJR', 'Q1', 2022)", w1);
        jdbc.update("insert into publication_quartile (publication_id, source, best_quartile, metric_year) values (?, 'JCR', 'Q2', 2022)", w1);
        jdbc.update("insert into publication_index (publication_id, index_code, source) values (?, 'core:scopus', 'MANUAL')", w1);
        jdbc.update("insert into publication_index (publication_id, index_code, source) values (?, 'wos:sci_e', 'MANUAL')", w1);
        jdbc.update("insert into publication_index (publication_id, index_code, source) values (?, 'tr:trdizin', 'MANUAL')", w2);
        List<Map<String, Object>> power = (List<Map<String, Object>>) json(anon.get("/api/v1/public/researchers/" + slug
                + "/stats?locale=tr")).get("publicationPower");
        assertThat(power).hasSize(3).noneMatch(x -> String.valueOf(x.get("title")).contains("Gizli"));
        Map<String, Object> p1 = power.stream().filter(x -> String.valueOf(x.get("title")).startsWith("Birinci")).findFirst().orElseThrow();
        assertThat(p1).containsEntry("year", 2022).containsEntry("quartile", "Q2").containsEntry("index", "SCIE")
                .containsEntry("citations", 6);
        Map<String, Object> p2 = power.stream().filter(x -> String.valueOf(x.get("title")).startsWith("İkinci")).findFirst().orElseThrow();
        assertThat(p2).containsEntry("quartile", null).containsEntry("index", "TRDIZIN").containsEntry("citations", 2);
        assertThat(power).anySatisfy(x -> assertThat(x).containsEntry("index", null).containsEntry("citations", 0));

        // publication cards: details only on request, from the same public facts as the work page
        List<Map<String, Object>> plain = (List<Map<String, Object>>) json(anon.get("/api/v1/public/publications?researcher=" + slug))
                .get("items");
        assertThat(plain).allSatisfy(x -> assertThat(x.get("detail")).isNull());
        List<Map<String, Object>> cards = (List<Map<String, Object>>) json(anon.get("/api/v1/public/publications?researcher="
                + slug + "&detail=true&locale=en")).get("items");
        assertThat(cards).hasSize(3);
        Map<String, Object> c1 = (Map<String, Object>) cards.stream().filter(x -> String.valueOf(x.get("title")).startsWith("Birinci"))
                .findFirst().orElseThrow().get("detail");
        assertThat(c1).containsEntry("typeCode", "core:article").containsEntry("openAccess", "core:gold").containsEntry("open", true)
                .containsEntry("international", true);
        assertThat((List<Map<String, Object>>) c1.get("indexes")).extracting(x -> x.get("code"))
                .containsExactly("wos:sci_e", "core:scopus");
        assertThat((List<Map<String, Object>>) c1.get("quartiles")).extracting(x -> x.get("source")).containsExactly("JCR", "SJR");
        assertThat((List<Map<String, Object>>) c1.get("citations")).extracting(x -> x.get("source")).containsExactly("OPENALEX", "WOS");
        List<Map<String, Object>> by = (List<Map<String, Object>>) c1.get("contributors");
        assertThat(by).extracting(x -> x.get("name")).containsExactly("Sayar, Aylin", "Ortak, B.", "Gizli, C.", "Smith, John");
        assertThat(by.get(0)).containsEntry("researcherSlug", slug).containsEntry("corresponding", true);
        assertThat(by.get(1)).containsEntry("researcherSlug", slugOf(colleague));
        assertThat(by.get(2)).containsEntry("researcherSlug", null);

        assertThat(stats.get("openAccess")).isEqualTo(Map.of("open", 1, "known", 2));
        assertThat(stats.get("authorship")).isEqualTo(Map.of("first", 2, "last", 2, "corresponding", 1, "known", 3));
        assertThat(stats.get("international")).isEqualTo(Map.of("international", 1, "known", 2));
        Map<String, Object> fwci = (Map<String, Object>) stats.get("fwci");
        assertThat(((Number) fwci.get("mean")).doubleValue()).isEqualTo(1.0);
        assertThat(((Number) fwci.get("median")).doubleValue()).isEqualTo(1.0);
        assertThat(fwci).containsEntry("aboveWorldAverage", 1).containsEntry("known", 2);

        // gate: not public / unknown → 404, exactly like the profile
        anon.get("/api/v1/public/researchers/" + hiddenSlug + "/stats").andExpect(status().isNotFound());
        anon.get("/api/v1/public/researchers/" + hiddenSlug).andExpect(status().isNotFound());
        anon.get("/api/v1/public/researchers/no-such-" + n + "/stats").andExpect(status().isNotFound());

        // a researcher without works: every key present, empty values
        Map<String, Object> empty = json(anon.get("/api/v1/public/researchers/" + slugOf(Fixtures.person(admin, "Deniz",
                "Boş" + n, unit, "core:professor", Map.of("publicProfile", true))) + "/stats").andExpect(status().isOk()));
        assertThat((Map<String, Object>) empty.get("summary")).containsEntry("totalPublications", 0).containsEntry("firstYear", null)
                .containsEntry("mostProductiveYear", null).containsEntry("totalCitations", null).containsEntry("maxHIndex", null);
        assertThat(new ArrayList<>(List.of(empty.get("publicationsByYear"), empty.get("publicationsByType"), empty.get("topVenues"),
                empty.get("topCoAuthors"), empty.get("sources"), empty.get("citationsByYear")))).allMatch(List.of()::equals);
        assertThat((Map<String, Object>) empty.get("fwci")).containsEntry("mean", null).containsEntry("median", null)
                .containsEntry("known", 0);
    }

    private String typeLabel(String code) {
        return jdbc.queryForObject("select labels ->> 'en' from ref_item where list_code = 'publication_type' and code = ?",
                String.class, code);
    }

    private static String slugOf(Map<String, Object> person) {
        return (String) person.get("slug");
    }
}
