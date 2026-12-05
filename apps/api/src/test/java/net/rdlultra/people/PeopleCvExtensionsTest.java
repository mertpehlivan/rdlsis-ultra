package net.rdlultra.people;

import net.rdlultra.Fixtures;
import net.rdlultra.IntegrationTest;
import net.rdlultra.TestClient;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.MockMvc;

import java.time.LocalDate;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static net.rdlultra.TestClient.json;
import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/** Accepted schema changes Ş1–Ş8 (docs/spec/goc.md §7): people API, self-service CV, public profile, analytics. */
@IntegrationTest
class PeopleCvExtensionsTest {

    @Autowired
    MockMvc mvc;
    @Autowired
    JdbcTemplate jdbc;

    @Test
    @SuppressWarnings("unchecked")
    void schemaChangesThroughTheApi() throws Exception {
        TestClient admin = TestClient.admin(mvc);
        String n = Fixtures.uniq();
        String faculty = Fixtures.unit(admin, "core:faculty", Fixtures.rootUnit(admin), "Eğitim Fakültesi " + n);

        // Ş8: new staff positions are valid codes
        Map<String, Object> uzman = Fixtures.person(admin, "Zeynep", "Uzmanoğlu" + n, faculty, "tr:specialist",
                Map.of("publicProfile", true));
        String okutman = (String) Fixtures.person(admin, "Kerem", "Okutmanlı" + n, faculty, "tr:instructor_okutman", Map.of()).get("id");
        String uzmanId = (String) uzman.get("id");

        // Ş2: estimated membership start
        admin.post("/api/v1/admin/people/" + okutman + "/affiliations", Map.of("unitId", faculty, "staffPosition",
                "tr:instructor_okutman", "startDate", "2019-09-01", "startDateEstimated", true, "primary", false))
                .andExpect(status().isOk());
        Map<String, Object> detail = json(admin.get("/api/v1/admin/people/" + okutman));
        assertThat((List<Map<String, Object>>) detail.get("affiliations"))
                .anyMatch(a -> Boolean.TRUE.equals(a.get("startDateEstimated")) && "2019-09-01".equals(a.get("startDate")));

        // Ş1: title with unknown date; Ş7: doctorate without institution
        admin.post("/api/v1/admin/people/" + uzmanId + "/titles", Map.of("titleCode", "core:professor")).andExpect(status().isOk());
        admin.post("/api/v1/admin/people/" + uzmanId + "/degrees", Map.of("levelCode", "core:doctorate", "year", 2001))
                .andExpect(status().isOk());
        Map<String, Object> uzmanDetail = json(admin.get("/api/v1/admin/people/" + uzmanId));
        assertThat((List<Map<String, Object>>) uzmanDetail.get("titles")).singleElement()
                .satisfies(t -> assertThat(t.get("conferredOn")).isNull());
        assertThat((List<Map<String, Object>>) uzmanDetail.get("degrees")).singleElement()
                .satisfies(d -> assertThat(d.get("institutionName")).isNull());

        // undated award = oldest: a dated award wins as the current title (public profile and analytics alike)
        admin.post("/api/v1/admin/people/" + okutman + "/titles", Map.of("titleCode", "core:professor")).andExpect(status().isOk());
        admin.post("/api/v1/admin/people/" + okutman + "/titles", Map.of("titleCode", "core:associate_professor",
                "conferredOn", LocalDate.now(java.time.ZoneOffset.UTC).minusYears(1).toString())).andExpect(status().isOk());
        int year = LocalDate.now(java.time.ZoneOffset.UTC).getYear();
        Fixtures.await("person period projected with the undated title", () -> "core:professor".equals(title(uzmanId, year)));
        Fixtures.await("dated title wins over undated", () -> "core:associate_professor".equals(title(okutman, year)));
        // primary membership started three years ago: the year before the dated award shows the undated title
        assertThat(title(okutman, year - 2)).as("before the dated award only the undated one applies").isEqualTo("core:professor");

        // Ş4: contact details, public only when contactPublic
        String slug = (String) uzman.get("slug");
        admin.put("/api/v1/people/" + uzmanId + "/contact", Map.of("phone", "+90 312 000 00 00", "office", "B-204",
                "website", "https://example.edu/~zeynep", "contactPublic", false)).andExpect(status().isOk());
        TestClient anon = new TestClient(mvc);
        Map<String, Object> profile = json(anon.get("/api/v1/public/researchers/" + slug).andExpect(status().isOk()));
        assertThat(profile.get("contact")).isNull();
        assertThat(profile.toString()).doesNotContain("B-204").doesNotContain("000 00 00");
        assertThat(profile).doesNotContainKey("contactPublic").doesNotContainKey("phone");
        admin.put("/api/v1/people/" + uzmanId + "/contact", Map.of("phone", "+90 312 000 00 00", "office", "B-204",
                "contactPublic", true)).andExpect(status().isOk());
        profile = json(anon.get("/api/v1/public/researchers/" + slug));
        assertThat((Map<String, Object>) profile.get("contact")).containsEntry("office", "B-204")
                .containsEntry("phone", "+90 312 000 00 00").containsEntry("website", null);
        assertThat(((Map<String, Object>) profile.get("academicTitle")).get("code")).isEqualTo("core:professor");
        admin.put("/api/v1/people/" + uzmanId + "/contact", Map.of("website", "javascript:alert(1)"))
                .andExpect(status().isUnprocessableContent());

        // Ş3 / Ş5 via the researcher's own session (self-service), validation included
        TestClient researcher = Fixtures.account(mvc, jdbc, admin, uzmanId, "zeynep." + n + "@example.edu");
        Map<String, Object> emp = json(researcher.post("/api/v1/people/" + uzmanId + "/employment", Map.of(
                "employerName", "Orta Doğu Teknik Üniversitesi", "countryCode", "tr", "positionTitle", "Araştırma Görevlisi",
                "sectorCode", "core:higher_education", "startYear", 2005, "startMonth", 9, "endYear", 2010))
                .andExpect(status().isCreated()));
        assertThat(emp).containsEntry("countryCode", "TR");
        // updates are optimistic: the version is required and a stale one is refused
        String empUrl = "/api/v1/people/" + uzmanId + "/employment/" + emp.get("id");
        Map<String, Object> upd = new java.util.HashMap<>(Map.of("employerName", "ODTÜ", "countryCode", "TR", "startYear", 2005,
                "endYear", 2010, "sectorCode", "core:higher_education"));
        researcher.put(empUrl, upd).andExpect(jsonPath("$.code").value("version_required"));
        upd.put("version", ((Number) emp.get("version")).longValue() + 7);
        researcher.put(empUrl, upd).andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("stale_version"));
        upd.put("version", emp.get("version"));
        Map<String, Object> updated = json(researcher.put(empUrl, upd).andExpect(status().isOk()));
        assertThat(updated).containsEntry("employerName", "ODTÜ");
        researcher.put(empUrl, upd).andExpect(status().isConflict());
        researcher.post("/api/v1/people/" + uzmanId + "/employment", Map.of("employerName", "X", "startYear", 2012,
                "endYear", 2010)).andExpect(jsonPath("$.code").value("invalid_date_range"));
        researcher.post("/api/v1/people/" + uzmanId + "/employment", Map.of("employerName", "X", "sectorCode", "core:nope"))
                .andExpect(jsonPath("$.code").value("unknown_reference"));
        researcher.post("/api/v1/people/" + uzmanId + "/languages", Map.of("languageCode", "en", "reading", "C1",
                "writing", "B2", "speaking", "B2", "listening", "C1", "examCode", "tr:yds", "examScore", "87.5",
                "examDate", "2020-04-12")).andExpect(status().isCreated());
        Map<String, Object> tr = json(researcher.post("/api/v1/people/" + uzmanId + "/languages", Map.of("languageCode", "tr",
                "nativeSpeaker", true)).andExpect(status().isCreated()));
        researcher.put("/api/v1/people/" + uzmanId + "/languages/" + tr.get("id"), Map.of("languageCode", "tr", "nativeSpeaker", true,
                "version", ((Number) tr.get("version")).longValue() + 1)).andExpect(jsonPath("$.code").value("stale_version"));
        researcher.put("/api/v1/people/" + uzmanId + "/languages/" + tr.get("id"), Map.of("languageCode", "tr", "nativeSpeaker", true,
                "version", tr.get("version"))).andExpect(status().isOk());
        researcher.post("/api/v1/people/" + uzmanId + "/languages", Map.of("languageCode", "de", "reading", "D1"))
                .andExpect(status().isUnprocessableContent());
        researcher.post("/api/v1/people/" + uzmanId + "/languages", Map.of("languageCode", "fr", "examScore", "90"))
                .andExpect(jsonPath("$.code").value("exam_required"));
        Map<String, Object> cv = json(researcher.get("/api/v1/me/cv").andExpect(status().isOk()));
        assertThat((List<?>) cv.get("employment")).hasSize(1);
        assertThat((List<Map<String, Object>>) cv.get("languageSkills")).hasSize(2)
                .first().satisfies(l -> assertThat(l.get("nativeSpeaker")).isEqualTo(true));
        assertThat(jdbc.queryForObject("select last_user_edit_at is not null from person where id = ?", Boolean.class,
                UUID.fromString(uzmanId))).as("owner edits mark the profile as user-maintained").isTrue();
        // someone else's CV: forbidden
        researcher.post("/api/v1/people/" + okutman + "/employment", Map.of("employerName", "Y")).andExpect(status().isForbidden());
        researcher.get("/api/v1/people/" + okutman + "/cv").andExpect(status().isForbidden());

        // admin view and public profile expose the CV parts
        Map<String, Object> adminView = json(admin.get("/api/v1/admin/people/" + uzmanId));
        assertThat((List<?>) adminView.get("employment")).hasSize(1);
        assertThat((List<?>) adminView.get("languageSkills")).hasSize(2);
        assertThat((Map<String, Object>) adminView.get("contact")).containsEntry("contactPublic", true);
        // M7: employment history and language skills are hidden on the public profile until the person publishes them
        profile = json(anon.get("/api/v1/public/researchers/" + slug + "?locale=en"));
        assertThat((List<?>) profile.get("employment")).isEmpty();
        assertThat((List<?>) profile.get("languageSkills")).isEmpty();
        researcher.put("/api/v1/people/" + uzmanId + "/visibility", Map.of("employmentPublic", true, "languagesPublic", true))
                .andExpect(status().isOk());
        profile = json(anon.get("/api/v1/public/researchers/" + slug + "?locale=en"));
        assertThat((List<Map<String, Object>>) profile.get("employment")).singleElement()
                .satisfies(e -> assertThat(e.get("sector")).isEqualTo("Higher education institution"));
        assertThat((List<Map<String, Object>>) profile.get("languageSkills")).anySatisfy(l -> {
            assertThat(l.get("languageCode")).isEqualTo("en");
            assertThat(l.get("exam")).asString().startsWith("YDS");
            assertThat(l.get("examScore")).isEqualTo("87.5");
        });

        // removal is audited with the person as subject (sealed changes)
        String empId = (String) emp.get("id");
        researcher.delete("/api/v1/people/" + uzmanId + "/employment/" + empId).andExpect(status().isNoContent());
        assertThat(jdbc.queryForObject("select count(*) from audit_event where action = 'employment.remove' and subject_person_id = ?",
                Integer.class, UUID.fromString(uzmanId))).isEqualTo(1);
        // erasure removes the CV parts too
        admin.post("/api/v1/admin/people/" + uzmanId + "/erase", Map.of("reason", "test")).andExpect(status().isOk());
        assertThat(jdbc.queryForObject("select count(*) from language_skill where person_id = ? and deleted_at is null",
                Integer.class, UUID.fromString(uzmanId))).isZero();
        assertThat(jdbc.queryForObject("select phone from person where id = ?", String.class, UUID.fromString(uzmanId))).isNull();
    }

    private String title(String personId, int year) {
        List<String> t = jdbc.queryForList("select title_code from f_person_period where person_id = ? and year = ?", String.class,
                UUID.fromString(personId), year);
        return t.isEmpty() ? null : t.getFirst();
    }

    @SuppressWarnings("unused")
    private static Map<String, Object> map(Object... kv) {
        Map<String, Object> m = new HashMap<>();
        for (int i = 0; i < kv.length; i += 2) {
            m.put((String) kv[i], kv[i + 1]);
        }
        return m;
    }
}
