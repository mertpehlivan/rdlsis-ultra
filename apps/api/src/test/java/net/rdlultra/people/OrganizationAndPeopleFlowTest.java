package net.rdlultra.people;

import net.rdlultra.IntegrationTest;
import net.rdlultra.TestClient;
import org.junit.jupiter.api.BeforeEach;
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

/** F1 acceptance: unit tree, scoped permissions, appointment-derived roles, merge, KVKK erasure. */
@IntegrationTest
class OrganizationAndPeopleFlowTest {

    @Autowired
    MockMvc mvc;
    @Autowired
    JdbcTemplate jdbc;

    TestClient admin;

    @BeforeEach
    void adminSession() throws Exception {
        admin = TestClient.admin(mvc);
    }

    private String unit(String type, String parentId, String tr, String en) throws Exception {
        Map<String, Object> body = new java.util.HashMap<>();
        body.put("unitType", type);
        body.put("parentId", parentId);
        body.put("unit", Map.of("name", Map.of("tr", tr, "en", en), "sortOrder", 0));
        return (String) json(admin.post("/api/v1/org/units", body).andExpect(status().isCreated())).get("id");
    }

    private String rootId() throws Exception {
        List<Map<String, Object>> units = new tools.jackson.databind.json.JsonMapper().readValue(
                admin.get("/api/v1/org/units").andReturn().getResponse().getContentAsString(), List.class);
        return units.stream().filter(u -> u.get("parentId") == null).map(u -> (String) u.get("id")).findFirst()
                .orElse(null);
    }

    @Test
    void fullOrganisationAndPeopleLifecycle() throws Exception {
        String root = rootId();
        if (root == null) {
            root = unit("core:rectorate", null, "Rektörlük", "Rectorate");
        }
        // a second root is rejected
        admin.post("/api/v1/org/units", Map.of("unitType", "core:rectorate",
                        "unit", Map.of("name", Map.of("tr", "İkinci", "en", "Second"), "sortOrder", 0)))
                .andExpect(status().isUnprocessableContent())
                .andExpect(jsonPath("$.code").value("invalid_root"));
        // missing required English name is rejected
        admin.post("/api/v1/org/units", Map.of("unitType", "core:faculty", "parentId", root,
                        "unit", Map.of("name", Map.of("tr", "Eksik Çeviri"), "sortOrder", 0)))
                .andExpect(jsonPath("$.code").value("missing_required_translation"));

        String sci = unit("core:faculty", root, "Fen Fakültesi", "Faculty of Science");
        String eng = unit("core:faculty", root, "Mühendislik Fakültesi", "Faculty of Engineering");
        String math = unit("core:department", sci, "Matematik Bölümü", "Department of Mathematics");
        String stats = unit("core:department", sci, "İstatistik Bölümü", "Department of Statistics");
        String ceng = unit("core:department", eng, "Bilgisayar Mühendisliği", "Computer Engineering");

        // moving a unit under its own subtree is rejected
        admin.post("/api/v1/org/units/" + sci + "/move", Map.of("newParentId", math, "reason", "test"))
                .andExpect(jsonPath("$.code").value("move_creates_cycle"));

        // people
        String ayse = person("Ayşe", "Yılmaz", math);
        String elnur = person("Elnur", "Əliyev", ceng);

        Map<String, Object> ayseDetail = json(admin.get("/api/v1/admin/people/" + ayse));
        assertThat((List<String>) ayseDetail.get("nameVariants")).contains("Yilmaz, A.", "Yılmaz, A.");
        assertThat(ayseDetail.get("mawExternalRef")).isEqualTo("rdl:" + ayse);
        Map<String, Object> elnurDetail = json(admin.get("/api/v1/admin/people/" + elnur));
        assertThat((List<String>) elnurDetail.get("nameVariants")).contains("Aliyev, E.", "Eliyev, E.");

        // identifier validation: ORCID checksum
        admin.post("/api/v1/admin/people/" + ayse + "/identifiers", Map.of("scheme", "orcid", "value", "0000-0002-1825-0098"))
                .andExpect(jsonPath("$.code").value("orcid_checksum"));
        admin.post("/api/v1/admin/people/" + ayse + "/identifiers",
                Map.of("scheme", "orcid", "value", "https://orcid.org/0000-0002-1825-0097")).andExpect(status().isOk());
        admin.post("/api/v1/admin/people/" + elnur + "/identifiers", Map.of("scheme", "orcid", "value", "0000-0002-1825-0097"))
                .andExpect(jsonPath("$.code").value("identifier_taken"));

        // scoped role: a "people secretary" for the Faculty of Science only
        admin.post("/api/v1/admin/access/roles", Map.of("code", "FAKULTE_SEKRETERI",
                "name", Map.of("tr", "Fakülte Sekreteri", "en", "Faculty Secretary"),
                "permissions", List.of("people.manage"))).andExpect(status().isCreated());
        String secretaryPerson = person("Mehmet", "Kaya", math);
        String secretaryUser = invite(secretaryPerson, "mehmet.kaya@example.edu");
        admin.post("/api/v1/admin/access/assignments", Map.of("userId", secretaryUser, "roleCode", "FAKULTE_SEKRETERI",
                "scopeUnitId", sci, "validFrom", LocalDate.now(java.time.ZoneOffset.UTC).toString(), "reason", "test")).andExpect(status().isCreated());
        TestClient secretary = activate("mehmet.kaya@example.edu");
        // people.manage is privileged: without MFA every path is denied (single policy point)
        secretary.get("/api/v1/admin/people/" + ayse).andExpect(status().isForbidden());
        secretary.get("/api/v1/admin/people").andExpect(status().isForbidden());
        secretary.enableMfa();
        secretary.get("/api/v1/admin/people/" + ayse).andExpect(status().isOk());
        secretary.get("/api/v1/admin/people/" + elnur).andExpect(status().isForbidden());
        String list = secretary.get("/api/v1/admin/people?size=200").andReturn().getResponse().getContentAsString();
        assertThat(list).contains(ayse).doesNotContain(elnur);

        // appointment → derived role (K20): Ayşe becomes head of Mathematics
        admin.post("/api/v1/admin/people/" + ayse + "/appointments", Map.of("positionCode", "core:dean",
                        "unitId", math, "startDate", LocalDate.now(java.time.ZoneOffset.UTC).toString()))
                .andExpect(jsonPath("$.code").value("appointment_unit_type_mismatch"));
        admin.post("/api/v1/admin/people/" + ayse + "/appointments", Map.of("positionCode", "core:head_of_department",
                "unitId", math, "startDate", LocalDate.now(java.time.ZoneOffset.UTC).toString())).andExpect(status().isOk());
        String ayseUser = invite(ayse, "ayse.yilmaz@example.edu");
        TestClient head = activate("ayse.yilmaz@example.edu");
        String me = head.get("/api/v1/auth/me").andReturn().getResponse().getContentAsString();
        assertThat(me).contains("stats.view").contains(math);
        assertThat(ayseUser).isNotBlank();

        // merge Statistics into Mathematics: memberships move (asynchronous event consumer)
        String carol = person("Selin", "Demir", stats);
        admin.post("/api/v1/org/units/" + stats + "/merge", Map.of("targetId", math,
                "effectiveDate", LocalDate.now(java.time.ZoneOffset.UTC).toString(), "note", "Yeniden yapılanma")).andExpect(status().isOk());
        boolean moved = false;
        for (int i = 0; i < 50 && !moved; i++) {
            Integer n = jdbc.queryForObject("select count(*) from affiliation where person_id = ? and unit_id = ? and end_date is null",
                    Integer.class, UUID.fromString(carol), UUID.fromString(math));
            moved = n != null && n == 1;
            if (!moved) {
                Thread.sleep(100);
            }
        }
        assertThat(moved).as("affiliation transferred to merged unit").isTrue();

        // KVKK erasure: personal data removed, sealed audit payloads become unreadable
        admin.post("/api/v1/admin/people/" + elnur + "/erase", Map.of("reason", "KVKK talebi")).andExpect(status().isOk());
        Integer remaining = jdbc.queryForObject("select count(*) from person where id = ? and family_name = 'Əliyev'",
                Integer.class, UUID.fromString(elnur));
        assertThat(remaining).isZero();
        String audit = admin.get("/api/v1/admin/audit?entityType=Person&entityId=" + elnur + "&size=50")
                .andReturn().getResponse().getContentAsString();
        assertThat(audit).contains("\"changesErased\":true").doesNotContain("Əliyev");
    }

    private String person(String given, String family, String unitId) throws Exception {
        return (String) json(admin.post("/api/v1/admin/people", Map.of(
                "person", Map.of("givenName", given, "familyName", family, "publicProfile", true),
                "unitId", unitId, "staffPosition", "core:associate_professor",
                "startDate", LocalDate.now(java.time.ZoneOffset.UTC).minusYears(2).toString())).andExpect(status().isCreated())).get("id");
    }

    private String invite(String personId, String email) throws Exception {
        return (String) json(admin.post("/api/v1/admin/people/" + personId + "/invite", Map.of("email", email))
                .andExpect(status().isOk())).get("userId").toString();
    }

    /** Reads the invitation link from the mail outbox, accepts it and logs in. */
    private TestClient activate(String email) throws Exception {
        String body = jdbc.queryForObject("select body_text from email_message where to_address = ? order by created_at desc limit 1",
                String.class, email);
        Matcher m = Pattern.compile("/auth/invitation/([A-Za-z0-9_-]+)").matcher(body);
        assertThat(m.find()).isTrue();
        new TestClient(mvc).post("/api/v1/auth/invitation/accept",
                Map.of("token", m.group(1), "password", "Akademik-Parola-99")).andExpect(status().isNoContent());
        return new TestClient(mvc).login(email, "Akademik-Parola-99");
    }
}
