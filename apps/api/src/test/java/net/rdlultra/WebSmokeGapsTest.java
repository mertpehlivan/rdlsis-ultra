package net.rdlultra;

import net.rdlultra.shared.json.Json;
import org.junit.jupiter.api.BeforeEach;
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
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * Backend gaps found by the web smoke test: approved join requests link the requester (appended author / participant
 * and free slot), duplicate_record names the number, report parameter descriptors, reference option meta, MFA e-mail
 * wording and links, and the journal-article type default. (Retry-After and the trusted client-address hint are
 * covered by SetupCatalogueAndRateLimitTest, which runs with low budgets.)
 */
@IntegrationTest
class WebSmokeGapsTest {

    @Autowired
    MockMvc mvc;
    @Autowired
    JdbcTemplate jdbc;

    TestClient admin;
    String n;
    String faculty;

    @BeforeEach
    void setUp() throws Exception {
        admin = TestClient.admin(mvc);
        n = Fixtures.uniq();
        faculty = Fixtures.unit(admin, "core:faculty", Fixtures.rootUnit(admin), "Duman Fakültesi " + n);
    }

    private String person(String given, String family) throws Exception {
        return (String) Fixtures.person(admin, given, family, faculty, "core:associate_professor", Map.of()).get("id");
    }

    private TestClient account(String personId, String email) throws Exception {
        return Fixtures.account(mvc, jdbc, admin, personId, email);
    }

    private String type(String code, String kind) throws Exception {
        admin.post("/api/v1/admin/forms/types", Map.of("code", code, "coreKind", kind,
                "type", Map.of("groupCode", "test", "sortOrder", 1, "name", Map.of("tr", code, "en", code, "az", code))))
                .andExpect(status().isCreated());
        admin.post("/api/v1/admin/forms/" + code + "/publish", Map.of()).andExpect(status().isOk());
        return code;
    }

    // ------------------------------------------------------------------ 1. join approval links the requester

    @Test
    void approvedPublicationJoinLinksTheRequesterWhenAppendedAndInAFreeSlot() throws Exception {
        String type = type("inst:smoke_article_" + n, "PUBLICATION");
        String ayla = person("Ayla", "Ersoy" + n);
        String cem = person("Cem", "Uz" + n);
        String deniz = person("Deniz", "Yel" + n);
        TestClient aylaC = account(ayla, "ayla.smoke." + n + "@example.edu");
        TestClient cemC = account(cem, "cem.smoke." + n + "@example.edu");
        TestClient denizC = account(deniz, "deniz.smoke." + n + "@example.edu");
        String doi = "10.5555/smoke." + n;
        Map<String, Object> work = json(aylaC.post("/api/v1/people/" + ayla + "/publications", Map.of("recordTypeCode", type,
                "data", Map.of("title", Map.of("lang", "en", "en", "Smoke test work " + n), "publication_type", "core:article",
                        "year", 2025, "doi", doi, "contributors", List.of(Map.of("name", "Ersoy" + n + ", Ayla", "personId", ayla),
                                Map.of("name", "Someone Else"))))).andExpect(status().isCreated()));
        String pubId = (String) work.get("id");

        // append: request by DOI without a slot → approved → a new third author linked to Cem and confirmed
        String append = (String) json(cemC.post("/api/v1/people/" + cem + "/publications/join-requests",
                Map.of("scheme", "doi", "value", doi)).andExpect(status().isAccepted())).get("requestId");
        aylaC.post("/api/v1/publications/join-requests/" + append + "/decision", Map.of("approve", true)).andExpect(status().isOk());
        Map<String, Object> third = jdbc.queryForMap("select person_id, confirmed from publication_contributor "
                + "where publication_id = ? and position = 3", UUID.fromString(pubId));
        assertThat(third.get("person_id")).isEqualTo(UUID.fromString(cem));
        assertThat(third.get("confirmed")).isEqualTo(true);
        assertThat(cemC.get("/api/v1/me/publications").andReturn().getResponse().getContentAsString()).contains(pubId);

        // free slot: claim of an unmatched name → pending → approved → slot 2 linked to Deniz and confirmed
        String slot = (String) json(denizC.post("/api/v1/people/" + deniz + "/publications/" + pubId + "/claim",
                Map.of("position", 2)).andExpect(status().isAccepted())).get("requestId");
        aylaC.post("/api/v1/publications/join-requests/" + slot + "/decision", Map.of("approve", true)).andExpect(status().isOk());
        Map<String, Object> second = jdbc.queryForMap("select person_id, confirmed from publication_contributor "
                + "where publication_id = ? and position = 2", UUID.fromString(pubId));
        assertThat(second.get("person_id")).isEqualTo(UUID.fromString(deniz));
        assertThat(second.get("confirmed")).isEqualTo(true);
        assertThat(jdbc.queryForObject("select count(*) from publication_contributor where publication_id = ?", Integer.class,
                UUID.fromString(pubId))).isEqualTo(3);
    }

    @Test
    @SuppressWarnings("unchecked")
    void approvedRecordJoinLinksTheRequesterAndDuplicateRecordNamesTheNumber() throws Exception {
        String type = type("inst:smoke_project_" + n, "PROJECT");
        String ayla = person("Aylin", "Proje" + n);
        String cem = person("Cemal", "Ortak" + n);
        String deniz = person("Derya", "Katılımcı" + n);
        String bora = person("Bora", "Dışarıda" + n);
        TestClient aylaC = account(ayla, "aylin.smoke." + n + "@example.edu");
        TestClient cemC = account(cem, "cemal.smoke." + n + "@example.edu");
        TestClient denizC = account(deniz, "derya.smoke." + n + "@example.edu");
        TestClient boraC = account(bora, "bora.smoke." + n + "@example.edu");
        String grant = "SMOKE-1001-" + n;
        Map<String, Object> project = json(aylaC.post("/api/v1/people/" + ayla + "/records", Map.of("recordTypeCode", type,
                "data", Map.of("title", Map.of("lang", "tr", "tr", "Duman projesi " + n), "project_type", "core:research",
                        "period", Map.of("start", "2024-01-01", "ongoing", true), "grant_number", grant,
                        "participants", List.of(Map.of("name", "Proje" + n + ", Aylin", "personId", ayla),
                                Map.of("name", "Başka Biri"))))).andExpect(status().isCreated()));
        String id = (String) project.get("id");

        // append: request by grant number without a slot → approved → participant 3 linked to Cemal and confirmed
        String append = (String) json(cemC.post("/api/v1/people/" + cem + "/records/join-requests", Map.of("number", grant))
                .andExpect(status().isAccepted())).get("requestId");
        aylaC.post("/api/v1/records/join-requests/" + append + "/decision", Map.of("approve", true)).andExpect(status().isOk());
        Map<String, Object> third = jdbc.queryForMap("select person_id, confirmed from record_participant "
                + "where record_id = ? and position = 3", UUID.fromString(id));
        assertThat(third.get("person_id")).isEqualTo(UUID.fromString(cem));
        assertThat(third.get("confirmed")).isEqualTo(true);
        assertThat(cemC.get("/api/v1/me/records").andReturn().getResponse().getContentAsString()).contains(id);

        // free slot: claim → pending → approved → participant 2 linked to Derya
        String slot = (String) json(denizC.post("/api/v1/people/" + deniz + "/records/" + id + "/claim", Map.of("position", 2))
                .andExpect(status().isAccepted())).get("requestId");
        aylaC.post("/api/v1/records/join-requests/" + slot + "/decision", Map.of("approve", true)).andExpect(status().isOk());
        Map<String, Object> second = jdbc.queryForMap("select person_id, confirmed from record_participant "
                + "where record_id = ? and position = 2", UUID.fromString(id));
        assertThat(second.get("person_id")).isEqualTo(UUID.fromString(deniz));
        assertThat(second.get("confirmed")).isEqualTo(true);

        // 4. duplicate_record carries scheme/value; ids only for readers (H1)
        Map<String, Object> dupData = Map.of("title", Map.of("lang", "tr", "tr", "Aynı proje"), "project_type", "core:research",
                "period", Map.of("start", "2024-01-01"), "grant_number", grant.toLowerCase(),
                "participants", List.of(Map.of("name", "Dışarıda" + n + ", Bora", "personId", bora)));
        Map<String, Object> readable = json(boraC.post("/api/v1/people/" + bora + "/records",
                Map.of("recordTypeCode", type, "data", dupData)).andExpect(status().isConflict()));
        assertThat(readable).containsEntry("code", "duplicate_record").containsEntry("scheme", "grant_number")
                .containsEntry("value", grant.toLowerCase()).containsEntry("existingId", id).containsEntry("readable", true);
        aylaC.put("/api/v1/people/" + ayla + "/records/" + id + "/visibility", Map.of("visibility", "PRIVATE"))
                .andExpect(status().isOk());
        Map<String, Object> hidden = json(boraC.post("/api/v1/people/" + bora + "/records",
                Map.of("recordTypeCode", type, "data", dupData)).andExpect(status().isConflict()));
        assertThat(hidden).containsEntry("code", "duplicate_record").containsEntry("scheme", "grant_number")
                .containsEntry("value", grant.toLowerCase()).containsEntry("existingId", null)
                .containsEntry("existingPublicId", null).containsEntry("readable", false);
        // the client can ask to join by the number it was given
        boraC.post("/api/v1/people/" + bora + "/records/join-requests", Map.of("number", (String) hidden.get("value")))
                .andExpect(status().isAccepted()).andExpect(jsonPath("$.status").value("PENDING"));
    }

    // ------------------------------------------------------------------ 5. report parameter descriptors

    @Test
    @SuppressWarnings("unchecked")
    void reportCatalogueDescribesItsParameters() throws Exception {
        Object adminPerson = Json.read(admin.get("/api/v1/auth/me").andReturn().getResponse().getContentAsString(), Map.class)
                .get("personId");
        List<Map<String, Object>> reports = (List<Map<String, Object>>) (List<?>) Json.read(admin.get("/api/v1/reports")
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString(), List.class);
        Map<String, Map<String, Object>> byCode = new HashMap<>();
        reports.forEach(r -> byCode.put((String) r.get("code"), (Map<String, Object>) r.get("parameters")));
        assertThat(byCode.values()).allSatisfy(p -> assertThat(p.get("periodMode")).isIn("RANGE", "SINGLE_YEAR", "FROZEN_ONLY", "NONE"));
        assertThat(byCode.get("R-ARC-03")).containsEntry("periodMode", "SINGLE_YEAR").containsEntry("needsPerson", false);
        assertThat(byCode.get("R-ARC-01")).containsEntry("periodMode", "RANGE").containsEntry("needsPerson", false);
        assertThat((List<String>) byCode.get("R-ARC-01").get("options")).contains("unit", "counting");
        assertThat(byCode.get("R-RSM-01")).containsEntry("periodMode", "FROZEN_ONLY");
        assertThat(byCode.get("R-ARS-03")).containsEntry("periodMode", "NONE").containsEntry("needsPerson", adminPerson == null)
                .containsEntry("personSelectable", true);
        assertThat((List<String>) byCode.get("R-ARS-03").get("options")).contains("person", "cvFormat", "style");

        // a researcher with a person link: own CV only, no person needed
        String p = person("Rapor", "Sahibi" + n);
        TestClient researcher = account(p, "rapor.smoke." + n + "@example.edu");
        List<Map<String, Object>> mine = (List<Map<String, Object>>) (List<?>) Json.read(researcher.get("/api/v1/reports")
                .andReturn().getResponse().getContentAsString(), List.class);
        assertThat(mine).singleElement().satisfies(r -> assertThat((Map<String, Object>) r.get("parameters"))
                .containsEntry("periodMode", "NONE").containsEntry("needsPerson", false).containsEntry("personSelectable", false));
    }

    // ------------------------------------------------------------------ 6. reference option meta

    @Test
    @SuppressWarnings("unchecked")
    void referenceOptionsCarryWhitelistedMeta() throws Exception {
        List<Map<String, Object>> oa = (List<Map<String, Object>>) (List<?>) Json.read(admin.get("/api/v1/ref/open_access_status")
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString(), List.class);
        assertThat(oa).filteredOn(o -> "core:gold".equals(o.get("code"))).singleElement()
                .satisfies(o -> assertThat((Map<String, Object>) o.get("meta")).containsEntry("open", true));
        List<Map<String, Object>> types = (List<Map<String, Object>>) (List<?>) Json.read(admin.get("/api/v1/ref/publication_type")
                .andReturn().getResponse().getContentAsString(), List.class);
        assertThat(types).filteredOn(o -> "core:article".equals(o.get("code"))).singleElement().satisfies(o -> {
            Map<String, Object> meta = (Map<String, Object>) o.get("meta");
            assertThat(meta).containsEntry("journal", true).doesNotContainKey("maw"); // integration mapping stays private
        });
        assertThat(types).allSatisfy(o -> assertThat(o).containsKey("meta"));
    }

    // ------------------------------------------------------------------ 7 + 8. MFA e-mails: glossary term, account link

    @Test
    void mfaEmailsUseTheGlossaryTermAndLinkToTheAccountSecurityPage() throws Exception {
        List<Map<String, Object>> rows = jdbc.queryForList("""
                select code, locale, subject || ' ' || body_html || ' ' || body_text as t from email_template
                where code in ('identity.mfa_enrolment', 'identity.mfa_enabled', 'identity.mfa_reset') and deleted_at is null""");
        assertThat(rows).hasSize(9);
        for (Map<String, Object> r : rows) {
            String t = (String) r.get("t");
            assertThat(t).doesNotContainIgnoringCase("adımlı").doesNotContainIgnoringCase("two-step")
                    .doesNotContainIgnoringCase("addımlı");
            switch ((String) r.get("locale")) {
                case "tr" -> assertThat(t).contains("aşamalı doğrulama");
                case "en" -> assertThat(t).containsIgnoringCase("two-factor authentication");
                case "az" -> assertThat(t).contains("mərhələli autentifikasiya");
                default -> throw new AssertionError(r);
            }
        }
        assertThat(jdbc.queryForObject("select subject from email_template where code = 'identity.mfa_reset' and locale = 'az' "
                + "and deleted_at is null", String.class)).isEqualTo("İki mərhələli autentifikasiyanız sıfırlandı");

        String p = person("Güven", "Lik" + n);
        String email = "guven.smoke." + n + "@example.edu";
        TestClient user = account(p, email);
        user.enableMfa();
        Fixtures.await("mfa_enabled notice", () -> jdbc.queryForObject("select count(*) from email_message where to_address = ? "
                + "and template_code = 'identity.mfa_enabled'", Integer.class, email) > 0);
        String text = jdbc.queryForObject("select body_text from email_message where to_address = ? and template_code = "
                + "'identity.mfa_enabled' order by created_at desc limit 1", String.class, email);
        assertThat(text).contains("/panel/account/security").doesNotContain("/panel/security");
    }

    // ------------------------------------------------------------------ 9. journal article default type

    @Test
    void journalArticleDefaultsToResearchArticle() throws Exception {
        admin.post("/api/v1/admin/forms/catalog/install?region=TR", Map.of()).andExpect(status().isOk());
        String p = person("Varsayılan", "Tür" + n);
        Map<String, Object> work = json(admin.post("/api/v1/people/" + p + "/publications", Map.of("recordTypeCode",
                "core:journal_article", "data", Map.of("title", Map.of("lang", "en", "en", "Defaulted type " + n),
                        "contributors", List.of(Map.of("name", "Tür" + n + ", Varsayılan", "personId", p)),
                        "venue", "Journal of Defaults", "year", 2024, "scope", "core:international")))
                .andExpect(status().isCreated()));
        assertThat(jdbc.queryForObject("select publication_type from publication where id = ?", String.class,
                UUID.fromString((String) work.get("id")))).isEqualTo("core:article");
    }
}
