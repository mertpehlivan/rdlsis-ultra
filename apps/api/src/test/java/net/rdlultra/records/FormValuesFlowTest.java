package net.rdlultra.records;

import net.rdlultra.IntegrationTest;
import net.rdlultra.TestClient;
import net.rdlultra.shared.json.Json;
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

/**
 * T5 (katalog.md §6): reference subsets ({@code allowedCodes}), {@code default} and {@code fixedValue} through the
 * forms API — publish gate, schema payload for the UI, server-side application and enforcement.
 */
@IntegrationTest
class FormValuesFlowTest {

    @Autowired
    MockMvc mvc;

    @Test
    @SuppressWarnings("unchecked")
    void allowedCodesDefaultAndFixedValue() throws Exception {
        TestClient admin = TestClient.admin(mvc);
        String code = "inst:keynote_" + System.nanoTime() % 100000;
        admin.post("/api/v1/admin/forms/types", Map.of("code", code, "coreKind", "ACTIVITY",
                "type", Map.of("groupCode", "events", "sortOrder", 10,
                        "name", Map.of("tr", "Çağrılı konuşma", "en", "Keynote", "az", "Dəvətli məruzə"))))
                .andExpect(status().isCreated());

        Map<String, Object> draft = json(admin.get("/api/v1/admin/forms/" + code + "/draft"));
        List<Map<String, Object>> fields = new ArrayList<>();
        for (Map<String, Object> f : (List<Map<String, Object>>) ((Map<String, Object>) draft.get("schema")).get("fields")) {
            Map<String, Object> m = new HashMap<>(f);
            if ("role".equals(m.get("key"))) {
                m.put("allowedCodes", List.of("core:speaker", "core:chair", "core:nope"));
                m.put("default", "core:member"); // not in allowedCodes
            }
            if ("scope".equals(m.get("key"))) {
                m.put("fixedValue", "core:international");
                m.put("hidden", true);
            }
            fields.add(m);
        }
        Map<String, Object> audience = new HashMap<>();
        audience.put("key", "audience");
        audience.put("type", "text");
        audience.put("label", Map.of("tr", "Dinleyici", "en", "Audience"));
        audience.put("required", true);
        audience.put("default", "Genel");
        fields.add(audience);
        admin.put("/api/v1/admin/forms/" + code + "/draft", Map.of("version", draft.get("version"),
                "schema", Map.of("fields", fields, "sections", List.of()))).andExpect(status().isOk());

        // publish gate: unknown allowed code, default outside the subset
        Map<String, Object> check = json(admin.post("/api/v1/admin/forms/" + code + "/draft/check", Map.of()));
        assertThat(Json.write(check.get("schemaErrors")))
                .contains("role.allowedCodes[2]", "unknown_allowed_code", "role.default", "code_not_allowed");
        admin.post("/api/v1/admin/forms/" + code + "/publish", Map.of()).andExpect(status().isUnprocessableContent());

        for (Map<String, Object> m : fields) {
            if ("role".equals(m.get("key"))) {
                m.put("allowedCodes", List.of("core:speaker", "core:chair"));
                m.put("default", "core:speaker");
            }
        }
        draft = json(admin.get("/api/v1/admin/forms/" + code + "/draft"));
        admin.put("/api/v1/admin/forms/" + code + "/draft", Map.of("version", draft.get("version"),
                "schema", Map.of("fields", fields, "sections", List.of()))).andExpect(status().isOk());
        admin.post("/api/v1/admin/forms/" + code + "/publish", Map.of()).andExpect(status().isOk());

        // the published schema carries the new properties for the UI
        Map<String, Object> published = json(admin.get("/api/v1/forms/" + code));
        Map<String, Map<String, Object>> byKey = new HashMap<>();
        ((List<Map<String, Object>>) ((Map<String, Object>) published.get("schema")).get("fields"))
                .forEach(f -> byKey.put((String) f.get("key"), f));
        assertThat(byKey.get("role")).containsEntry("allowedCodes", List.of("core:speaker", "core:chair"))
                .containsEntry("default", "core:speaker");
        assertThat(byKey.get("scope")).containsEntry("fixedValue", "core:international").containsEntry("hidden", true);

        // validation fills default and fixed values ...
        Map<String, Object> filled = json(admin.post("/api/v1/forms/" + code + "/validate", Map.of(
                "title", Map.of("lang", "en", "en", "Keynote at ECC"), "period", Map.of("start", "2025-06-12"))));
        assertThat((List<?>) filled.get("errors")).isEmpty();
        assertThat((Map<String, Object>) filled.get("core")).containsEntry("role", "core:speaker")
                .containsEntry("scope", "core:international");
        assertThat((Map<String, Object>) filled.get("extra")).containsEntry("audience", "Genel");

        // ... and rejects codes outside the subset and a different fixed value
        admin.post("/api/v1/forms/" + code + "/validate", Map.of(
                        "title", Map.of("lang", "en", "en", "Keynote"), "period", Map.of("start", "2025-06-12"),
                        "role", "core:member", "scope", "core:national"))
                .andExpect(jsonPath("$.errors[?(@.path == 'role')].code").value("code_not_allowed"))
                .andExpect(jsonPath("$.errors[?(@.path == 'scope')].code").value("fixed_value_mismatch"));

        // changing the fixed value of a published core field is blocked (stored rows could not be saved again)
        for (Map<String, Object> m : fields) {
            if ("scope".equals(m.get("key"))) {
                m.put("fixedValue", "core:national");
            }
        }
        draft = json(admin.get("/api/v1/admin/forms/" + code + "/draft"));
        admin.put("/api/v1/admin/forms/" + code + "/draft", Map.of("version", draft.get("version"),
                "schema", Map.of("fields", fields, "sections", List.of()))).andExpect(status().isOk());
        Map<String, Object> blocked = json(admin.post("/api/v1/admin/forms/" + code + "/draft/check", Map.of()));
        assertThat(Json.write(blocked.get("compatibilityProblems"))).contains("fixed_value_without_map");
    }
}
