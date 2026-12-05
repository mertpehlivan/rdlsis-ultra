package net.rdlultra.publicsite;

import net.rdlultra.IntegrationTest;
import net.rdlultra.TestClient;
import net.rdlultra.shared.json.Json;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.MockMvc;

import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static net.rdlultra.TestClient.json;
import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/** F5 acceptance: anonymous read model, visibility rules, sitemap, redirects, CMS and OAI-PMH. */
@IntegrationTest
class PublicSiteFlowTest {

    @Autowired
    MockMvc mvc;
    @Autowired
    JdbcTemplate jdbc;

    @Test
    @SuppressWarnings("unchecked")
    void publicPortalReadModel() throws Exception {
        TestClient admin = TestClient.admin(mvc);
        long n = System.nanoTime() % 1_000_000;
        String type = "inst:pubarticle_" + n;
        admin.post("/api/v1/admin/forms/types", Map.of("code", type, "coreKind", "PUBLICATION",
                "type", Map.of("groupCode", "test", "sortOrder", 1, "name", Map.of("tr", "Makale", "en", "Article", "az", "Məqalə"))))
                .andExpect(status().isCreated());
        admin.post("/api/v1/admin/forms/" + type + "/publish", Map.of()).andExpect(status().isOk());

        String unit = (String) json(admin.post("/api/v1/org/units", Map.of("unitType", "core:faculty", "parentId", rootUnit(admin),
                "unit", Map.of("name", Map.of("tr", "Mühendislik Fakültesi " + n, "en", "Faculty of Engineering " + n,
                        "az", "Mühəndislik fakültəsi " + n), "sortOrder", 0)))).get("id");
        String family = "Yıldırım" + n;
        Map<String, Object> person = json(admin.post("/api/v1/admin/people", Map.of(
                "person", Map.of("givenName", "Elif", "familyName", family, "publicProfile", true,
                        "biography", Map.of("tr", "Malzeme bilimci.", "en", "Materials scientist.")),
                "unitId", unit, "staffPosition", "core:professor",
                "startDate", LocalDate.now(java.time.ZoneOffset.UTC).minusYears(2).toString())).andExpect(status().isCreated()));
        String personId = (String) person.get("id");
        String hidden = (String) json(admin.post("/api/v1/admin/people", Map.of(
                "person", Map.of("givenName", "Gizli", "familyName", "Kişi" + n, "publicProfile", false),
                "unitId", unit, "staffPosition", "core:professor",
                "startDate", LocalDate.now(java.time.ZoneOffset.UTC).minusYears(2).toString())).andExpect(status().isCreated())).get("id");

        String doi = "10.5555/public." + n;
        Map<String, Object> work = json(admin.post("/api/v1/people/" + personId + "/publications", Map.of("recordTypeCode", type,
                "data", Map.of("title", Map.of("lang", "tr", "tr", "Grafen kompozitlerde <ısıl> iletkenlik & dayanım",
                                "en", "Thermal conductivity in graphene composites"),
                        "publication_type", "core:article", "year", 2024, "venue", "Journal of Materials",
                        "contributors", List.of(Map.of("name", "Yıldırım, Elif", "personId", personId), Map.of("name", "Smith, John")),
                        "doi", doi))).andExpect(status().isCreated()));
        String publicId = (String) work.get("publicId");
        Map<String, Object> secret = json(admin.post("/api/v1/people/" + personId + "/publications", Map.of("recordTypeCode", type,
                "data", Map.of("title", Map.of("lang", "tr", "tr", "Taslak çalışma " + n), "publication_type", "core:article",
                        "year", 2025, "contributors", List.of(Map.of("name", "Yıldırım, Elif", "personId", personId))))));
        // a work that was never public (L13: oai_exposed stays false — no deleted header either)
        jdbc.update("update publication set visibility = 'PRIVATE', oai_exposed = false where id = ?",
                UUID.fromString((String) secret.get("id")));

        TestClient anon = new TestClient(mvc);

        // researcher listing: public profile only, with counts; cacheable
        String list = anon.get("/api/v1/public/researchers?q=" + family.toLowerCase())
                .andExpect(status().isOk()).andExpect(header().string("Cache-Control", "max-age=300, public"))
                .andReturn().getResponse().getContentAsString();
        assertThat(list).contains(family).contains("\"publications\":1");
        assertThat(anon.get("/api/v1/public/researchers?q=kisi" + n).andReturn().getResponse().getContentAsString())
                .contains("\"total\":0");
        String slug = (String) person.get("slug");
        Map<String, Object> profile = json(anon.get("/api/v1/public/researchers/" + slug + "?locale=en").andExpect(status().isOk()));
        assertThat(((Map<String, Object>) profile.get("biography")).get("en")).isEqualTo("Materials scientist.");
        assertThat(profile).containsEntry("publicationCount", 1).doesNotContainKey("email").doesNotContainKey("id");
        assertThat((List<Map<String, Object>>) profile.get("affiliations")).singleElement()
                .satisfies(a -> assertThat(a.get("unitName")).isEqualTo("Faculty of Engineering " + n));
        String hiddenSlug = jdbc.queryForObject("select slug from person where id = ?", String.class, UUID.fromString(hidden));
        anon.get("/api/v1/public/researchers/" + hiddenSlug).andExpect(status().isNotFound());

        // publications: private work invisible everywhere
        Map<String, Object> works = json(anon.get("/api/v1/public/publications?researcher=" + slug));
        assertThat(works).containsEntry("total", 1);
        anon.get("/api/v1/public/publications/" + secret.get("publicId")).andExpect(status().isNotFound());
        Map<String, Object> detail = json(anon.get("/api/v1/public/publications/" + publicId + "-any-slug?locale=en")
                .andExpect(status().isOk()));
        assertThat(((Map<String, Object>) detail.get("title")).get("tr")).asString().startsWith("Grafen");
        List<Map<String, Object>> authors = (List<Map<String, Object>>) detail.get("authors");
        assertThat(authors.getFirst()).containsEntry("researcherSlug", slug);
        assertThat(authors.get(1).get("researcherSlug")).isNull();
        assertThat((List<Map<String, Object>>) detail.get("identifiers")).anyMatch(i -> doi.equals(i.get("value")));
        Map<String, Object> byUnit = json(anon.get("/api/v1/public/publications?unit="
                + jdbc.queryForObject("select slug from org_unit where id = ?", String.class, UUID.fromString(unit))));
        assertThat(byUnit).containsEntry("total", 1);

        // sitemap
        Map<String, Object> counts = json(anon.get("/api/v1/public/sitemap"));
        assertThat(((Number) counts.get("publications")).longValue()).isGreaterThanOrEqualTo(1);
        assertThat(anon.get("/api/v1/public/sitemap/publications").andReturn().getResponse().getContentAsString())
                .contains("publications/" + publicId + "-grafen-kompozitlerde-isil-iletkenlik-dayanim")
                .doesNotContain((String) secret.get("publicId"));
        anon.get("/api/v1/public/sitemap/users").andExpect(status().isNotFound());

        // slug change → 301 entry (async listener), chains collapse
        admin.put("/api/v1/admin/people/" + personId, Map.of("version", ((Number) person.get("version")).longValue(),
                "person", Map.of("givenName", "Elif", "familyName", family + "-Kaya"))).andExpect(status().isOk());
        String newSlug = jdbc.queryForObject("select slug from person where id = ?", String.class, UUID.fromString(personId));
        String to = null;
        for (int i = 0; i < 50 && to == null; i++) {
            to = jdbc.queryForList("select to_path from url_redirect where from_path = ?", String.class, "/researchers/" + slug)
                    .stream().findFirst().orElse(null);
            if (to == null) {
                Thread.sleep(100);
            }
        }
        assertThat(to).isEqualTo("/researchers/" + newSlug);
        anon.get("/api/v1/public/redirect?path=/researchers/" + slug).andExpect(jsonPath("$.to").value("/researchers/" + newSlug));
        anon.get("/api/v1/public/redirect?path=/nowhere-" + n).andExpect(status().isNoContent());
        admin.post("/api/v1/admin/publicsite/redirects", Map.of("fromPath", "/legacy/arastirmaci/" + n,
                "toPath", "/researchers/" + slug)).andExpect(status().isCreated());
        anon.get("/api/v1/public/redirect?path=/legacy/arastirmaci/" + n)
                .andExpect(jsonPath("$.to").value("/researchers/" + newSlug));
        admin.post("/api/v1/admin/publicsite/redirects", Map.of("fromPath", "/researchers/" + newSlug,
                "toPath", "/researchers/" + slug)).andExpect(status().isConflict());
        admin.post("/api/v1/admin/publicsite/redirects", Map.of("fromPath", "https://evil.example/x",
                "toPath", "/x")).andExpect(status().isUnprocessableContent());

        // CMS: draft invisible, published visible, slug change redirected
        Map<String, Object> page = json(admin.post("/api/v1/admin/publicsite/pages", Map.of("kind", "PAGE",
                "slug", "hakkinda-" + n, "title", Map.of("tr", "Hakkında", "en", "About"),
                "body", Map.of("tr", "Kurumsal **açık bilim** politikası.", "en", "Institutional open science policy.")))
                .andExpect(status().isCreated()));
        anon.get("/api/v1/public/pages/hakkinda-" + n).andExpect(status().isNotFound());
        admin.put("/api/v1/admin/publicsite/pages/" + page.get("id"), Map.of("kind", "PAGE", "slug", "kurum-" + n,
                "title", Map.of("tr", "Hakkında", "en", "About"), "body", Map.of("tr", "Metin"), "published", true,
                "version", page.get("version"))).andExpect(status().isOk());
        anon.get("/api/v1/public/pages/kurum-" + n).andExpect(jsonPath("$.title.en").value("About"));
        anon.get("/api/v1/public/redirect?path=/pages/hakkinda-" + n).andExpect(jsonPath("$.to").value("/pages/kurum-" + n));
        anon.post("/api/v1/admin/publicsite/pages", Map.of("kind", "PAGE", "title", Map.of("tr", "x")))
                .andExpect(status().isUnauthorized());

        // OAI-PMH
        String identify = oai("verb=Identify");
        assertThat(identify).contains("<protocolVersion>2.0</protocolVersion>").contains("<deletedRecord>transient</deletedRecord>");
        assertThat(oai("verb=Nope")).contains("code=\"badVerb\"");
        assertThat(oai("verb=ListRecords")).contains("code=\"badArgument\"");
        assertThat(oai("verb=ListRecords&metadataPrefix=marc")).contains("code=\"cannotDisseminateFormat\"");
        String dc = oai("verb=ListRecords&metadataPrefix=oai_dc&set=type:core.article");
        assertThat(dc).contains("Grafen kompozitlerde &lt;ısıl&gt; iletkenlik &amp; dayanım")
                .contains("<dc:creator>Smith, John</dc:creator>")
                .contains("https://doi.org/" + doi)
                .doesNotContain("Taslak çalışma " + n);
        String host = identify.replaceAll("(?s).*<repositoryIdentifier>([^<]+)</repositoryIdentifier>.*", "$1");
        String rec = oai("verb=GetRecord&metadataPrefix=oai_openaire&identifier=oai:" + host + ":publication/" + publicId);
        assertThat(rec).contains("<datacite:identifier identifierType=\"DOI\">" + doi)
                .contains("http://purl.org/coar/resource_type/c_6501").contains("<datacite:title xml:lang=\"tr\">");
        assertThat(oai("verb=GetRecord&metadataPrefix=oai_dc&identifier=oai:" + host + ":publication/" + secret.get("publicId")))
                .contains("code=\"idDoesNotExist\"");
        assertThat(oai("verb=ListIdentifiers&metadataPrefix=oai_dc&from=2000-01-01&until=2000-01-02"))
                .contains("code=\"noRecordsMatch\"");
        assertThat(oai("verb=ListIdentifiers&resumptionToken=garbage")).contains("code=\"badResumptionToken\"");

        // deleted work → header status="deleted"
        admin.delete("/api/v1/people/" + personId + "/publications/" + work.get("id")).andExpect(status().isNoContent());
        assertThat(oai("verb=GetRecord&metadataPrefix=oai_dc&identifier=oai:" + host + ":publication/" + publicId))
                .contains("status=\"deleted\"").doesNotContain("<metadata>");
        anon.get("/api/v1/public/publications/" + publicId).andExpect(status().isNotFound());
        assertThat(Json.read(anon.get("/api/v1/public/search?q=" + family.toLowerCase())
                .andReturn().getResponse().getContentAsString(), Map.class)).containsKey("researchers");
    }

    @SuppressWarnings("unchecked")
    private String rootUnit(TestClient admin) throws Exception {
        List<Map<String, Object>> units = Json.read(admin.get("/api/v1/org/units").andReturn().getResponse().getContentAsString(), List.class);
        if (units.isEmpty()) {
            return (String) json(admin.post("/api/v1/org/units", Map.of("unitType", "core:rectorate",
                    "unit", Map.of("name", Map.of("tr", "Rektörlük", "en", "Rectorate"), "sortOrder", 0)))).get("id");
        }
        return units.stream().filter(u -> u.get("parentId") == null).map(u -> (String) u.get("id")).findFirst().orElseThrow();
    }

    private String oai(String query) throws Exception {
        return mvc.perform(get("/api/v1/public/oai?" + query)).andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString(java.nio.charset.StandardCharsets.UTF_8);
    }
}
