package net.rdlultra;

import net.rdlultra.shared.json.Json;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.MockMvc;

import java.time.LocalDate;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.function.BooleanSupplier;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static net.rdlultra.TestClient.json;
import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/** Shared builders for integration tests (units, people, accounts). */
public final class Fixtures {

    private Fixtures() {
    }

    /** Unique suffix so tests sharing one database never collide. */
    public static String uniq() {
        return Long.toString(Math.floorMod(System.nanoTime(), 100_000_000L), 36); // never negative
    }

    @SuppressWarnings("unchecked")
    public static String rootUnit(TestClient admin) throws Exception {
        List<Map<String, Object>> units = Json.read(admin.get("/api/v1/org/units").andReturn().getResponse().getContentAsString(), List.class);
        return units.stream().filter(u -> u.get("parentId") == null).map(u -> (String) u.get("id")).findFirst()
                .orElseGet(() -> {
                    try {
                        return (String) json(admin.post("/api/v1/org/units", Map.of("unitType", "core:rectorate",
                                "unit", Map.of("name", Map.of("tr", "Rektörlük", "en", "Rectorate", "az", "Rektorluq"),
                                        "sortOrder", 0)))).get("id");
                    } catch (Exception e) {
                        throw new IllegalStateException(e);
                    }
                });
    }

    public static String unit(TestClient admin, String type, String parentId, String name) throws Exception {
        Map<String, Object> body = new HashMap<>();
        body.put("unitType", type);
        body.put("parentId", parentId);
        body.put("unit", Map.of("name", Map.of("tr", name, "en", name + " (en)", "az", name + " (az)"), "sortOrder", 0));
        return (String) json(admin.post("/api/v1/org/units", body).andExpect(status().isCreated())).get("id");
    }

    /** Creates a person with a primary membership; {@code extra} goes into the person input (email, publicProfile …). */
    public static Map<String, Object> person(TestClient admin, String given, String family, String unitId, String position,
                                             Map<String, Object> extra) throws Exception {
        Map<String, Object> p = new HashMap<>(extra);
        p.put("givenName", given);
        p.put("familyName", family);
        return json(admin.post("/api/v1/admin/people", Map.of("person", p, "unitId", unitId, "staffPosition", position,
                "startDate", LocalDate.now(java.time.ZoneOffset.UTC).minusYears(3).toString())).andExpect(status().isCreated()));
    }

    /** Invites the person, accepts the invitation from the outbox mail and logs in (no MFA). */
    public static TestClient account(MockMvc mvc, JdbcTemplate jdbc, TestClient admin, String personId, String email)
            throws Exception {
        admin.post("/api/v1/admin/people/" + personId + "/invite", Map.of("email", email)).andExpect(status().isOk());
        String body = jdbc.queryForObject("select body_text from email_message where to_address = ? and template_code = 'identity.invitation' "
                + "order by created_at desc limit 1", String.class, email);
        Matcher m = Pattern.compile("/auth/invitation/([A-Za-z0-9_-]+)").matcher(body);
        assertThat(m.find()).isTrue();
        new TestClient(mvc).post("/api/v1/auth/invitation/accept", Map.of("token", m.group(1), "password", "Akademik-Parola-99"))
                .andExpect(status().isNoContent());
        return new TestClient(mvc).login(email, "Akademik-Parola-99");
    }

    /** Polls an asynchronous outcome (event listeners run after commit on another thread). */
    public static void await(String what, BooleanSupplier condition) throws InterruptedException {
        for (int i = 0; i < 100; i++) {
            if (condition.getAsBoolean()) {
                return;
            }
            Thread.sleep(100);
        }
        assertThat(condition.getAsBoolean()).as(what).isTrue();
    }
}
