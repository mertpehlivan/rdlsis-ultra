package net.rdlultra.scholarly;

import net.rdlultra.IntegrationTest;
import net.rdlultra.TestClient;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.MockMvc;

import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static net.rdlultra.TestClient.json;
import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/** F3 acceptance: typed records, DOI uniqueness + claim, shared records, scoped access, on-behalf edits. */
@IntegrationTest
class RecordsFlowTest {

    @Autowired
    MockMvc mvc;
    @Autowired
    JdbcTemplate jdbc;

    @Test
    @SuppressWarnings("unchecked")
    void academicRecordsLifecycle() throws Exception {
        TestClient admin = TestClient.admin(mvc);
        long n = System.nanoTime() % 1_000_000;

        // record types: a journal-article type and a project type (starter drafts are publishable)
        String articleType = "inst:article_" + n;
        String projectType = "inst:project_" + n;
        String activityType = "inst:invited_talk_" + n;
        createAndPublish(admin, articleType, "PUBLICATION", "Makale", "Journal article", "Məqalə");
        createAndPublish(admin, projectType, "PROJECT", "Proje", "Project", "Layihə");
        createAndPublish(admin, activityType, "ACTIVITY", "Davetli konuşma", "Invited talk", "Dəvətli məruzə");

        // organisation + two researchers with accounts
        String unit = firstUnit(admin);
        String ayse = person(admin, "Ayşe", "Kara", unit);
        String can = person(admin, "Can", "Demir", unit);
        String other = person(admin, "Deniz", "Ak", unit);
        TestClient ayseC = activate(admin, ayse, "ayse.kara." + n + "@example.edu");
        TestClient canC = activate(admin, can, "can.demir." + n + "@example.edu");
        TestClient otherC = activate(admin, other, "deniz.ak." + n + "@example.edu");

        String doi = "10.5555/rdlultra." + n;
        Map<String, Object> article = Map.of(
                "title", Map.of("lang", "tr", "tr", "Kentsel ısı adaları üzerine bir inceleme", "en", "A study of urban heat islands"),
                "publication_type", "core:article",
                "year", 2025,
                "contributors", List.of(Map.of("name", "Kara, Ayşe", "personId", ayse), Map.of("name", "Demir, Can")),
                "venue", "Journal of Urban Climate",
                "doi", "https://doi.org/" + doi.toUpperCase());
        Map<String, Object> created = json(ayseC.post("/api/v1/people/" + ayse + "/publications",
                Map.of("recordTypeCode", articleType, "data", article)).andExpect(status().isCreated()));
        String pubId = (String) created.get("id");
        assertThat(((List<Map<String, Object>>) created.get("identifiers"))).anyMatch(i -> doi.equals(i.get("value")));
        assertThat((Map<String, Object>) created.get("provenance")).containsEntry("title", "MANUAL");

        // year/date mismatch and missing owner are rejected with field errors
        ayseC.post("/api/v1/people/" + ayse + "/publications", Map.of("recordTypeCode", articleType, "data",
                        Map.of("title", Map.of("lang", "tr", "tr", "X"), "publication_type", "core:article", "year", 2025,
                                "publication_date", "2024-01-01", "contributors", List.of(Map.of("name", "Kara, A.", "personId", ayse)))))
                .andExpect(status().isUnprocessableContent()).andExpect(jsonPath("$.errors[0].code").value("year_date_mismatch"));
        ayseC.post("/api/v1/people/" + ayse + "/publications", Map.of("recordTypeCode", articleType, "data",
                        Map.of("title", Map.of("lang", "tr", "tr", "Y"), "publication_type", "core:article", "year", 2025,
                                "contributors", List.of(Map.of("name", "Someone")))))
                .andExpect(jsonPath("$.errors[0].code").value("owner_not_in_contributors"));

        // the co-author tries to add the same DOI → 409 with the existing work → claims position 2 instead
        Map<String, Object> dup = json(canC.post("/api/v1/people/" + can + "/publications", Map.of("recordTypeCode", articleType,
                "data", Map.of("title", Map.of("lang", "en", "en", "Urban heat islands"), "publication_type", "core:article",
                        "year", 2025, "doi", doi, "contributors", List.of(Map.of("name", "Demir, Can", "personId", can))))));
        assertThat(dup.get("code")).isEqualTo("duplicate_publication");
        assertThat(dup.get("existingPublicId")).isEqualTo(created.get("publicId"));
        canC.post("/api/v1/people/" + can + "/publications/" + pubId + "/claim", Map.of("position", 2)).andExpect(status().isOk());

        // a third researcher can neither read Ayşe's list nor edit the work
        otherC.get("/api/v1/people/" + ayse + "/publications").andExpect(status().isForbidden());
        otherC.put("/api/v1/people/" + other + "/publications/" + pubId, Map.of("version", 0, "data", article))
                .andExpect(jsonPath("$.code").value("not_a_contributor"));

        // Ayşe removes the work from her CV: Can confirmed, so the work survives with Can linked
        ayseC.delete("/api/v1/people/" + ayse + "/publications/" + pubId).andExpect(status().isNoContent());
        Integer alive = jdbc.queryForObject("select count(*) from publication where id = ? and deleted_at is null", Integer.class,
                UUID.fromString(pubId));
        assertThat(alive).isEqualTo(1);
        String canList = canC.get("/api/v1/me/publications").andReturn().getResponse().getContentAsString();
        assertThat(canList).contains(pubId);
        String ayseList = ayseC.get("/api/v1/me/publications").andReturn().getResponse().getContentAsString();
        assertThat(ayseList).doesNotContain(pubId);

        // shared project: same grant number twice → 409 duplicate_record
        Map<String, Object> project = Map.of(
                "title", Map.of("lang", "tr", "tr", "Akıllı şebekeler"),
                "project_type", "core:research",
                "period", Map.of("start", "2024-01-01", "ongoing", true),
                "grant_number", "TUBITAK-1001-" + n,
                "budget", Map.of("amount", "1500000", "currency", "TRY"),
                "participants", List.of(Map.of("name", "Kara, Ayşe", "personId", ayse, "role", "core:principal_investigator")));
        Map<String, Object> proj = json(ayseC.post("/api/v1/people/" + ayse + "/records",
                Map.of("recordTypeCode", projectType, "data", project)).andExpect(status().isCreated()));
        assertThat((Map<String, Object>) ((Map<String, Object>) proj.get("data")).get("budget"))
                .containsEntry("amount", "1500000.00").containsEntry("currency", "TRY");
        canC.post("/api/v1/people/" + can + "/records", Map.of("recordTypeCode", projectType, "data", Map.of(
                        "title", Map.of("lang", "tr", "tr", "Akıllı şebekeler"), "project_type", "core:research",
                        "period", Map.of("start", "2024-01-01"), "grant_number", "tubitak-1001-" + n,
                        "participants", List.of(Map.of("name", "Demir, Can", "personId", can)))))
                .andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("duplicate_record"));

        // single-owner activity record
        ayseC.post("/api/v1/people/" + ayse + "/records", Map.of("recordTypeCode", activityType, "data", Map.of(
                "title", Map.of("lang", "en", "en", "Keynote, European Climate Conference"),
                "period", Map.of("start", "2025-06-12", "end", "2025-06-12"), "country", "DE", "role", "core:speaker")))
                .andExpect(status().isCreated());

        // admin edits Ayşe's project on her behalf: allowed (people.manage) and audited with her as subject
        Map<String, Object> projAfter = json(admin.put("/api/v1/people/" + ayse + "/records/" + proj.get("id"),
                Map.of("version", proj.get("version"), "data", Map.of(
                        "title", Map.of("lang", "tr", "tr", "Akıllı şebekelerde enerji verimliliği"),
                        "project_type", "core:research", "period", Map.of("start", "2024-01-01", "ongoing", true),
                        "grant_number", "TUBITAK-1001-" + n,
                        "participants", List.of(Map.of("name", "Kara, Ayşe", "personId", ayse))))).andExpect(status().isOk()));
        assertThat(projAfter.get("version")).isNotEqualTo(proj.get("version"));
        Integer audited = jdbc.queryForObject("""
                select count(*) from audit_event where action = 'record.update' and subject_person_id = ?
                and reason = 'on behalf of person'""", Integer.class, UUID.fromString(ayse));
        assertThat(audited).isEqualTo(1);
    }

    private void createAndPublish(TestClient admin, String code, String kind, String tr, String en, String az) throws Exception {
        admin.post("/api/v1/admin/forms/types", Map.of("code", code, "coreKind", kind,
                "type", Map.of("groupCode", "test", "sortOrder", 1, "name", Map.of("tr", tr, "en", en, "az", az))))
                .andExpect(status().isCreated());
        admin.post("/api/v1/admin/forms/" + code + "/publish", Map.of()).andExpect(status().isOk());
    }

    @SuppressWarnings("unchecked")
    private String firstUnit(TestClient admin) throws Exception {
        List<Map<String, Object>> units = net.rdlultra.shared.json.Json.read(
                admin.get("/api/v1/org/units").andReturn().getResponse().getContentAsString(), List.class);
        if (units.isEmpty()) {
            return (String) json(admin.post("/api/v1/org/units", Map.of("unitType", "core:rectorate",
                    "unit", Map.of("name", Map.of("tr", "Rektörlük", "en", "Rectorate"), "sortOrder", 0)))).get("id");
        }
        return (String) units.getFirst().get("id");
    }

    private String person(TestClient admin, String given, String family, String unit) throws Exception {
        return (String) json(admin.post("/api/v1/admin/people", Map.of(
                "person", Map.of("givenName", given, "familyName", family),
                "unitId", unit, "staffPosition", "core:associate_professor",
                "startDate", LocalDate.now(java.time.ZoneOffset.UTC).minusYears(1).toString())).andExpect(status().isCreated())).get("id");
    }

    private TestClient activate(TestClient admin, String personId, String email) throws Exception {
        admin.post("/api/v1/admin/people/" + personId + "/invite", Map.of("email", email)).andExpect(status().isOk());
        String body = jdbc.queryForObject("select body_text from email_message where to_address = ? order by created_at desc limit 1",
                String.class, email);
        Matcher m = Pattern.compile("/auth/invitation/([A-Za-z0-9_-]+)").matcher(body);
        assertThat(m.find()).isTrue();
        new TestClient(mvc).post("/api/v1/auth/invitation/accept", Map.of("token", m.group(1), "password", "Akademik-Parola-99"))
                .andExpect(status().isNoContent());
        return new TestClient(mvc).login(email, "Akademik-Parola-99");
    }
}
