package net.rdlultra.records;

import net.rdlultra.IntegrationTest;
import net.rdlultra.TestClient;
import net.rdlultra.shared.json.Json;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.test.web.servlet.MockMvc;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static net.rdlultra.TestClient.json;
import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/** F2 acceptance: record type → draft → publish → incompatible change blocked → transform → pack → rollback. */
@IntegrationTest
class FormLifecycleTest {

    @Autowired
    MockMvc mvc;

    TestClient admin;

    @BeforeEach
    void login() throws Exception {
        admin = TestClient.admin(mvc);
    }

    @Test
    @SuppressWarnings("unchecked")
    void formLifecycle() throws Exception {
        String code = "inst:panel_membership_" + System.nanoTime() % 100000;
        admin.post("/api/v1/admin/forms/types", Map.of("code", code, "coreKind", "ACTIVITY",
                "type", Map.of("groupCode", "service", "sortOrder", 10,
                        "name", Map.of("tr", "Panelistlik", "en", "Panel membership", "az", "Panel üzvlüyü"))))
                .andExpect(status().isCreated());

        // starter draft contains every core field of the kind and is publishable
        Map<String, Object> check = json(admin.post("/api/v1/admin/forms/" + code + "/draft/check", Map.of()));
        assertThat((List<?>) check.get("schemaErrors")).isEmpty();
        admin.post("/api/v1/admin/forms/" + code + "/publish", Map.of()).andExpect(status().isOk())
                .andExpect(jsonPath("$.schemaVersion").value(1));

        // valid / invalid data against v1
        Map<String, Object> valid = json(admin.post("/api/v1/forms/" + code + "/validate", Map.of(
                "title", Map.of("lang", "tr", "tr", "TÜBİTAK 1001 paneli"),
                "period", Map.of("start", "2025-03-01", "end", "2025-03-02"),
                "role", "core:member", "country", "TR")));
        assertThat((List<?>) valid.get("errors")).isEmpty();
        assertThat((Map<String, Object>) valid.get("core")).containsKeys("title", "period", "role", "country");
        Map<String, Object> invalid = json(admin.post("/api/v1/forms/" + code + "/validate",
                Map.of("role", "Üye", "unknown", 1)));
        assertThat(Json.write(invalid.get("errors"))).contains("unknown_reference", "unknown_field", "required");

        // removing a core field is impossible
        Map<String, Object> draft = json(admin.get("/api/v1/admin/forms/" + code + "/draft"));
        Map<String, Object> schema = (Map<String, Object>) draft.get("schema");
        List<Map<String, Object>> fields = new ArrayList<>((List<Map<String, Object>>) schema.get("fields"));
        List<Map<String, Object>> withoutCountry = fields.stream().filter(f -> !"country".equals(f.get("key"))).toList();
        admin.put("/api/v1/admin/forms/" + code + "/draft", Map.of("version", draft.get("version"),
                "schema", Map.of("fields", withoutCountry, "sections", List.of()))).andExpect(status().isOk());
        admin.post("/api/v1/admin/forms/" + code + "/publish", Map.of())
                .andExpect(status().isUnprocessableContent())
                .andExpect(jsonPath("$.code").value("publish_blocked"));

        // add an institution field that is required → blocked until a default transform is supplied
        Map<String, Object> callField = new HashMap<>();
        callField.put("key", "call_name");
        callField.put("type", "text");
        callField.put("label", Map.of("tr", "Çağrı adı", "en", "Call name"));
        callField.put("required", true);
        fields.add(callField);
        draft = json(admin.get("/api/v1/admin/forms/" + code + "/draft"));
        admin.put("/api/v1/admin/forms/" + code + "/draft", Map.of("version", draft.get("version"),
                "schema", Map.of("fields", fields, "sections", List.of()))).andExpect(status().isOk());
        Map<String, Object> blocked = json(admin.post("/api/v1/admin/forms/" + code + "/draft/check", Map.of()));
        assertThat(Json.write(blocked.get("compatibilityProblems"))).contains("new_required_without_default");

        draft = json(admin.get("/api/v1/admin/forms/" + code + "/draft"));
        admin.put("/api/v1/admin/forms/" + code + "/draft", Map.of("version", draft.get("version"),
                "schema", Map.of("fields", fields, "sections", List.of()),
                "transforms", List.of(Map.of("op", "default", "field", "call_name", "value", "Belirtilmemiş")),
                "changeNote", "Çağrı adı eklendi")).andExpect(status().isOk());
        admin.post("/api/v1/admin/forms/" + code + "/publish", Map.of()).andExpect(status().isOk())
                .andExpect(jsonPath("$.schemaVersion").value(2));

        // package round trip: export → analyze reports SAME; tampered checksum is rejected
        Map<String, Object> pack = json(admin.get("/api/v1/admin/forms/export?types=" + code));
        Map<String, Object> analysis = json(admin.post("/api/v1/admin/forms/import/analyze", pack));
        assertThat(analysis.get("checksumValid")).isEqualTo(true);
        assertThat(Json.write(analysis.get("types"))).contains("\"SAME\"");
        Map<String, Object> tampered = new HashMap<>(pack);
        tampered.put("checksum", "0".repeat(64));
        admin.post("/api/v1/admin/forms/import/apply", Map.of("pack", tampered, "types", Map.of(code, "IMPORT_AS_DRAFT")))
                .andExpect(jsonPath("$.code").value("pack_checksum_invalid"));

        // rollback creates a new draft with the old schema; history keeps all versions
        admin.post("/api/v1/admin/forms/" + code + "/rollback?toVersion=1", Map.of()).andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("DRAFT"))
                .andExpect(jsonPath("$.schemaVersion").value(3));
        String versions = admin.get("/api/v1/admin/forms/" + code + "/versions").andReturn().getResponse().getContentAsString();
        assertThat(versions).contains("\"RETIRED\"", "\"PUBLISHED\"", "\"DRAFT\"");
    }
}
