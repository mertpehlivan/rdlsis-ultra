package net.rdlultra.scholarly;

import net.rdlultra.Fixtures;
import net.rdlultra.IntegrationTest;
import net.rdlultra.TestClient;
import net.rdlultra.shared.json.Json;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.MockMvc;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static net.rdlultra.TestClient.json;
import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * Backend gaps reported by the web app: record type metadata in the type views, canonical work slugs in
 * listings, manual index claims (form "indexes") persisted with MANUAL provenance, CMS page by id.
 */
@IntegrationTest
class ManualIndexAndPortalFixesTest {

    @Autowired
    MockMvc mvc;
    @Autowired
    JdbcTemplate jdbc;

    @Test
    @SuppressWarnings("unchecked")
    void manualIndexesSlugsTypeViewsAndCmsPage() throws Exception {
        TestClient admin = TestClient.admin(mvc);
        admin.post("/api/v1/admin/forms/catalog/install?region=TR", Map.of()).andExpect(status().isOk());

        // 1. type views carry yoksisMapping, region and sourceMapping
        List<Map<String, Object>> types = Json.read(admin.get("/api/v1/forms/types").andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString(), List.class);
        Map<String, Object> article = types.stream().filter(t -> "core:journal_article".equals(t.get("code"))).findFirst().orElseThrow();
        assertThat(article).containsKeys("yoksisMapping", "region", "sourceMapping");
        assertThat((Map<String, Object>) article.get("yoksisMapping")).containsEntry("category", "pub_article");
        assertThat((Map<String, Object>) article.get("sourceMapping")).containsKey("publicationTypes");

        // 3. manual index claims → publication_index (MANUAL) → analytics
        String n = Fixtures.uniq();
        String unit = Fixtures.unit(admin, "core:faculty", Fixtures.rootUnit(admin), "Fen Fakültesi " + n);
        String person = (String) Fixtures.person(admin, "Deniz", "Kaya" + n, unit, "core:professor", Map.of()).get("id");
        Map<String, Object> data = new HashMap<>();
        data.put("title", Map.of("lang", "tr", "tr", "Çok ölçekli ısı aktarımı " + n, "en", "Multiscale heat transfer " + n));
        data.put("publication_type", "core:article");
        data.put("contributors", List.of(Map.of("name", "Kaya, Deniz", "personId", person)));
        data.put("venue", "Isı Bilimi ve Tekniği Dergisi");
        data.put("year", 2024);
        data.put("indexes", List.of("wos:sci_e", "tr:trdizin"));
        Map<String, Object> work = json(admin.post("/api/v1/people/" + person + "/publications",
                Map.of("recordTypeCode", "core:journal_article", "data", data)).andExpect(status().isCreated()));
        UUID workId = UUID.fromString((String) work.get("id"));
        assertThat(jdbc.queryForList("select index_code from publication_index where publication_id = ? and source = 'MANUAL' order by 1",
                String.class, workId)).containsExactly("tr:trdizin", "wos:sci_e");
        Fixtures.await("manual index projected", () -> jdbc.queryForObject(
                "select count(*) from f_work_index where work_id = ?", Integer.class, workId) == 2);

        // a MAW row for the same code coexists; analytics counts the index once
        jdbc.update("insert into publication_index (publication_id, index_code, source) values (?, 'wos:sci_e', 'MAW')", workId);
        data.put("indexes", List.of("wos:sci_e"));
        admin.put("/api/v1/people/" + person + "/publications/" + workId, Map.of("version",
                ((Number) work.get("version")).longValue(), "data", data)).andExpect(status().isOk());
        assertThat(jdbc.queryForList("select source || ':' || index_code from publication_index where publication_id = ? order by 1",
                String.class, workId)).containsExactly("MANUAL:wos:sci_e", "MAW:wos:sci_e");
        Fixtures.await("re-projected without duplicates", () -> jdbc.queryForObject(
                "select count(*) from f_work_index where work_id = ?", Integer.class, workId) == 1);
        // removing the claim keeps the MAW row
        data.remove("indexes");
        Map<String, Object> current = json(admin.get("/api/v1/people/" + person + "/publications/" + workId));
        admin.put("/api/v1/people/" + person + "/publications/" + workId, Map.of("version",
                ((Number) current.get("version")).longValue(), "data", data)).andExpect(status().isOk());
        assertThat(jdbc.queryForList("select source from publication_index where publication_id = ?", String.class, workId))
                .containsExactly("MAW");

        // 2. listing slug comes from the original-language title, whatever the UI locale
        Map<String, Object> list = json(new TestClient(mvc).get("/api/v1/public/publications?locale=en&q=" + n));
        Map<String, Object> row = ((List<Map<String, Object>>) list.get("items")).getFirst();
        assertThat(row.get("title")).asString().startsWith("Multiscale");
        assertThat(row.get("slug")).asString().startsWith("cok-olcekli-isi-aktarimi");

        // 4. CMS page by id (drafts included)
        Map<String, Object> page = json(admin.post("/api/v1/admin/publicsite/pages", Map.of("slug", "taslak-" + n, "kind", "PAGE",
                "title", Map.of("tr", "Taslak " + n, "en", "Draft " + n), "body", Map.of("tr", "Metin", "en", "Text")))
                .andExpect(status().isCreated()));
        Map<String, Object> byId = json(admin.get("/api/v1/admin/publicsite/pages/" + page.get("id")).andExpect(status().isOk()));
        assertThat(byId).containsEntry("slug", page.get("slug"));
        admin.get("/api/v1/admin/publicsite/pages/" + UUID.randomUUID()).andExpect(status().isNotFound());
    }
}
