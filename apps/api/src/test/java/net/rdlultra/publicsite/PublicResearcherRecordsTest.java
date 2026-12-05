package net.rdlultra.publicsite;

import net.rdlultra.Fixtures;
import net.rdlultra.IntegrationTest;
import net.rdlultra.TestClient;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.MockMvc;

import java.util.List;
import java.util.Map;
import java.util.UUID;

import static net.rdlultra.TestClient.json;
import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/** CV records on a public profile: menu of types with counts, one type as a page; public + confirmed only. */
@IntegrationTest
class PublicResearcherRecordsTest {

    @Autowired
    MockMvc mvc;
    @Autowired
    JdbcTemplate jdbc;

    private String type;

    private UUID project(TestClient admin, String personId, String name, String title, String role, String start) throws Exception {
        Map<String, Object> r = json(admin.post("/api/v1/people/" + personId + "/records", Map.of("recordTypeCode", type,
                "data", Map.of("title", Map.of("lang", "tr", "tr", title), "project_type", "core:research",
                        "period", Map.of("start", start, "ongoing", true),
                        "participants", List.of(Map.of("name", name, "personId", personId, "role", role)))))
                .andExpect(status().isCreated()));
        return UUID.fromString((String) r.get("id"));
    }

    @Test
    @SuppressWarnings("unchecked")
    void publicProfileListsConfirmedPublicRecordsByType() throws Exception {
        TestClient admin = TestClient.admin(mvc);
        String n = Fixtures.uniq();
        type = "inst:pubrec_project_" + n;
        admin.post("/api/v1/admin/forms/types", Map.of("code", type, "coreKind", "PROJECT",
                "type", Map.of("groupCode", "projects", "sortOrder", 1, "name", Map.of("tr", "Proje", "en", "Project", "az", "Layihə"))))
                .andExpect(status().isCreated());
        admin.post("/api/v1/admin/forms/" + type + "/publish", Map.of()).andExpect(status().isOk());
        String unit = Fixtures.unit(admin, "core:faculty", Fixtures.rootUnit(admin), "Kayıt Fakültesi " + n);
        Map<String, Object> me = Fixtures.person(admin, "Aylin", "Kayıt" + n, unit, "core:professor", Map.of("publicProfile", true));
        String meId = (String) me.get("id");
        String slug = (String) me.get("slug");
        String name = "Kayıt" + n + ", Aylin";

        project(admin, meId, name, "Açık proje " + n, "core:principal_investigator", "2024-01-01");
        project(admin, meId, name, "Eski proje " + n, "core:researcher", "2020-01-01");
        UUID priv = project(admin, meId, name, "Gizli proje " + n, "core:researcher", "2023-01-01");
        UUID unconfirmed = project(admin, meId, name, "Onaysız proje " + n, "core:researcher", "2022-01-01");
        UUID gone = project(admin, meId, name, "Silinmiş proje " + n, "core:researcher", "2021-01-01");
        jdbc.update("update cv_record set visibility = 'PRIVATE' where id = ?", priv);
        jdbc.update("update record_participant set confirmed = false where record_id = ?", unconfirmed);
        jdbc.update("update cv_record set deleted_at = now() where id = ?", gone);

        TestClient anon = new TestClient(mvc);
        Map<String, Object> profile = json(anon.get("/api/v1/public/researchers/" + slug + "?locale=tr").andExpect(status().isOk()));
        List<Map<String, Object>> types = (List<Map<String, Object>>) profile.get("recordTypes");
        assertThat(types).hasSize(1);
        assertThat(types.getFirst()).containsEntry("code", type).containsEntry("name", "Proje")
                .containsEntry("group", "projects").containsEntry("count", 2).containsKey("groupName");

        String body = anon.get("/api/v1/public/researchers/" + slug + "/records?type=" + type + "&locale=tr")
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
        assertThat(body).doesNotContain("Gizli proje").doesNotContain("Onaysız proje").doesNotContain("Silinmiş proje");
        Map<String, Object> page = net.rdlultra.shared.json.Json.read(body, Map.class);
        assertThat(page).containsEntry("total", 2);
        List<Map<String, Object>> items = (List<Map<String, Object>>) page.get("items");
        assertThat(items).extracting(x -> x.get("title")).containsExactly("Açık proje " + n, "Eski proje " + n);
        // codes become labels of the list the published form binds the field to
        assertThat(items.getFirst()).containsEntry("subType", label("project_type", "core:research"))
                .containsEntry("periodStart", "2024-01-01").containsEntry("ongoing", true);

        // paging and an unknown type
        Map<String, Object> second = json(anon.get("/api/v1/public/researchers/" + slug + "/records?type=" + type + "&size=1&page=1"));
        assertThat((List<?>) second.get("items")).hasSize(1);
        assertThat(json(anon.get("/api/v1/public/researchers/" + slug + "/records?type=core:nothing_" + n)))
                .containsEntry("total", 0);

        // gate: a profile that is not public → 404
        String hiddenId = (String) Fixtures.person(admin, "Cemre", "Gizli" + n, unit, "core:professor",
                Map.of("publicProfile", false)).get("id");
        String hidden = jdbc.queryForObject("select slug from person where id = ?", String.class, UUID.fromString(hiddenId));
        anon.get("/api/v1/public/researchers/" + hidden + "/records?type=" + type + "").andExpect(status().isNotFound());
    }

    private String label(String list, String code) {
        return jdbc.queryForObject("select labels ->> 'tr' from ref_item where list_code = ? and code = ? and deleted_at is null",
                String.class, list, code);
    }
}
