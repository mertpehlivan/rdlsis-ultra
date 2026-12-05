package net.rdlultra.people;

import net.rdlultra.Fixtures;
import net.rdlultra.IntegrationTest;
import net.rdlultra.TestClient;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.MockMvc;

import java.time.LocalDate;
import java.util.List;
import java.util.Map;

import static net.rdlultra.TestClient.json;
import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * T4 research areas (OECD FORD classification, admin + self-service, public profile with section visibility) and the
 * people-module gap columns from the catalogue coverage file (degree, language exam period, affiliation employment
 * type / specialty, external experience in employment history).
 */
@IntegrationTest
class ResearchAreasAndCvGapsTest {

    @Autowired
    MockMvc mvc;
    @Autowired
    JdbcTemplate jdbc;

    @Test
    @SuppressWarnings("unchecked")
    void researchAreasAndGapColumns() throws Exception {
        TestClient admin = TestClient.admin(mvc);
        String n = Fixtures.uniq();
        String faculty = Fixtures.unit(admin, "core:faculty", Fixtures.rootUnit(admin), "Alan Fakültesi " + n);
        Map<String, Object> p = Fixtures.person(admin, "Nil", "Alan" + n, faculty, "core:professor", Map.of("publicProfile", true));
        String id = (String) p.get("id");
        TestClient self = Fixtures.account(mvc, jdbc, admin, id, "area." + n + "@example.edu");

        // the OECD FORD tree is seeded: 6 major fields + 42 fields
        assertThat(jdbc.queryForObject("select count(*) from ref_item where list_code = 'research_field' and parent_code is null",
                Integer.class)).isEqualTo(6);
        assertThat(jdbc.queryForObject("select count(*) from ref_item where list_code = 'research_field' and parent_code is not null",
                Integer.class)).isEqualTo(42);

        Map<String, Object> area = json(self.post("/api/v1/people/" + id + "/research-areas", Map.of(
                "area", Map.of("tr", "Makine öğrenmesi", "en", "Machine learning"),
                "subArea", Map.of("tr", "Derin öğrenme", "en", "Deep learning"),
                "keywords", List.of("sinir ağları", "  ", "sinir ağları", "transformer"),
                "classificationCode", "ford:1.2")).andExpect(status().isCreated()));
        assertThat((List<String>) area.get("keywords")).containsExactly("sinir ağları", "transformer");
        self.post("/api/v1/people/" + id + "/research-areas", Map.of("area", Map.of("tr", "X"), "classificationCode", "ford:9.9"))
                .andExpect(jsonPath("$.code").value("unknown_reference"));
        admin.put("/api/v1/admin/people/" + id + "/research-areas/" + area.get("id"), Map.of("version", area.get("version"),
                "area", Map.of("tr", "Makine öğrenmesi", "en", "Machine learning"), "classificationCode", "ford:2.2",
                "keywords", List.of("transformer"))).andExpect(status().isOk());

        // gap columns: degree, language exam period, affiliation employment type / specialty, external experience
        admin.post("/api/v1/admin/people/" + id + "/degrees", Map.of("levelCode", "core:doctorate", "institutionName", "ODTÜ",
                "facultyName", "Fen Bilimleri Enstitüsü", "departmentName", "Bilgisayar Müh.", "startYear", 2010, "year", 2015,
                "thesisStatus", "core:graduated", "supervisorName", "Prof. Dr. Ali Veli")).andExpect(status().isOk());
        admin.post("/api/v1/admin/people/" + id + "/degrees", Map.of("levelCode", "core:master", "thesisStatus", "core:nope"))
                .andExpect(jsonPath("$.code").value("unknown_reference"));
        admin.post("/api/v1/admin/people/" + id + "/affiliations", Map.of("unitId", faculty, "staffPosition", "core:professor",
                "primary", false, "startDate", LocalDate.now(java.time.ZoneOffset.UTC).minusYears(1).toString(), "employmentType", "core:visiting",
                "specialty", "Yapay zekâ")).andExpect(status().isOk());
        self.post("/api/v1/people/" + id + "/languages", Map.of("languageCode", "en", "examCode", "tr:yds", "examScore", "90",
                "examPeriod", "YDS 2021/1")).andExpect(status().isCreated());
        self.post("/api/v1/people/" + id + "/employment", Map.of("employerName", "Örnek A.Ş.", "department", "Ar-Ge",
                "dutyCategory", "core:rd_centre_manager", "institutionType", "core:private_sector",
                "description", "Ürün geliştirme", "universityStaff", false, "startYear", 2005)).andExpect(status().isCreated());

        Map<String, Object> detail = json(admin.get("/api/v1/admin/people/" + id));
        assertThat((List<Map<String, Object>>) detail.get("degrees")).anySatisfy(d -> {
            assertThat(d.get("thesisStatus")).isEqualTo("core:graduated");
            assertThat(d.get("supervisorName")).isEqualTo("Prof. Dr. Ali Veli");
            assertThat(d.get("startYear")).isEqualTo(2010);
        });
        assertThat((List<Map<String, Object>>) detail.get("affiliations")).anySatisfy(a ->
                assertThat(a.get("employmentType")).isEqualTo("core:visiting"));
        assertThat((List<Map<String, Object>>) detail.get("languageSkills")).anySatisfy(l ->
                assertThat(l.get("examPeriod")).isEqualTo("YDS 2021/1"));
        assertThat((List<Map<String, Object>>) detail.get("employment")).anySatisfy(e -> {
            assertThat(e.get("dutyCategory")).isEqualTo("core:rd_centre_manager");
            assertThat(e.get("universityStaff")).isEqualTo(false);
        });
        assertThat((List<?>) detail.get("researchAreas")).hasSize(1);

        // public profile: research areas shown (default on, labelled), hidden when the person turns the section off
        TestClient anon = new TestClient(mvc);
        Map<String, Object> profile = json(anon.get("/api/v1/public/researchers/" + p.get("slug") + "?locale=en"));
        assertThat((List<Map<String, Object>>) profile.get("researchAreas")).singleElement().satisfies(a -> {
            assertThat(a.get("classification")).isEqualTo("Electrical engineering, electronic engineering, information engineering");
            assertThat((Map<String, Object>) a.get("area")).containsEntry("en", "Machine learning");
        });
        self.put("/api/v1/people/" + id + "/visibility", Map.of("researchAreasPublic", false)).andExpect(status().isOk());
        profile = json(anon.get("/api/v1/public/researchers/" + p.get("slug")));
        assertThat((List<?>) profile.get("researchAreas")).isEmpty();

        self.delete("/api/v1/people/" + id + "/research-areas/" + area.get("id")).andExpect(status().isNoContent());
        assertThat((List<?>) json(self.get("/api/v1/me/cv")).get("researchAreas")).isEmpty();
    }
}
