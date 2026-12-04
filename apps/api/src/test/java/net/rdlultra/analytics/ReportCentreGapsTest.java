package net.rdlultra.analytics;

import net.rdlultra.Fixtures;
import net.rdlultra.IntegrationTest;
import net.rdlultra.TestClient;
import net.rdlultra.shared.json.Json;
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

/**
 * Report centre gaps found by the web smoke test: empty XLSX sections, ISO exchange-rate dates, structured report scope
 * and kind, job parameters and the QUEUED state; plus catalogue follow-up 2 (manual retraction drives
 * publication.is_retracted, so analytics excludes the work).
 */
@IntegrationTest
class ReportCentreGapsTest {

    @Autowired
    MockMvc mvc;
    @Autowired
    JdbcTemplate jdbc;

    @Test
    @SuppressWarnings("unchecked")
    void reportCentreContract() throws Exception {
        TestClient admin = TestClient.admin(mvc);

        // 1. a report whose sections are all empty still renders as XLSX (no 500 / FAILED job)
        byte[] xlsx = admin.post("/api/v1/reports/R-ARC-01/run", Map.of("params", Map.of("yearFrom", 1990, "yearTo", 1990),
                "format", "xlsx", "locale", "tr")).andExpect(status().isOk()).andReturn().getResponse().getContentAsByteArray();
        assertThat(xlsx[0]).isEqualTo((byte) 'P');

        // 2. exchange-rate dates are ISO dates (no time zone shift)
        admin.post("/api/v1/admin/analytics/exchange-rates", Map.of("currency", "CHF", "year", 2019, "rate", 5.5,
                "sourceLabel", "TCMB", "rateDate", "2019-12-31")).andExpect(status().isOk());
        Map<String, Object> rates = json(admin.get("/api/v1/admin/analytics/exchange-rates"));
        assertThat((List<Map<String, Object>>) rates.get("rates")).anySatisfy(r -> {
            assertThat(r.get("currency")).isEqualTo("CHF");
            assertThat(r.get("rateDate")).isEqualTo("2019-12-31");
        });

        // 3 + 4. structured scope and report kind
        List<Map<String, Object>> reports = (List<Map<String, Object>>) (List<?>) Json.read(admin.get("/api/v1/reports")
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString(), List.class);
        assertThat(reports).allSatisfy(r -> {
            assertThat((Map<String, Object>) r.get("scope")).containsEntry("kind", "INSTITUTION");
            assertThat(r.get("kind")).isIn("CV", "OFFICIAL", "STANDARD");
        });
        assertThat(reports).anySatisfy(r -> assertThat(r.get("code")).isEqualTo("R-ARS-03"))
                .filteredOn(r -> "R-ARS-03".equals(r.get("code"))).first().satisfies(r -> assertThat(r.get("kind")).isEqualTo("CV"));

        // 5 + 6. background jobs start QUEUED and list their run parameters
        Map<String, Object> queued = json(admin.post("/api/v1/reports/R-ARC-01/run", Map.of("params", Map.of("yearFrom", 2020,
                "yearTo", 2021), "format", "xlsx", "locale", "en", "async", true)).andExpect(status().isAccepted()));
        assertThat(queued.get("status")).isEqualTo("QUEUED");
        List<Map<String, Object>> jobs = (List<Map<String, Object>>) (List<?>) Json.read(admin.get("/api/v1/reports/jobs")
                .andReturn().getResponse().getContentAsString(), List.class);
        assertThat(jobs).anySatisfy(j -> {
            assertThat(j.get("id")).isEqualTo(queued.get("jobId"));
            assertThat((Map<String, Object>) j.get("params")).containsEntry("yearFrom", 2020).containsEntry("yearTo", 2021);
            assertThat(j.get("format")).isEqualTo("xlsx");
            assertThat(j.get("status")).isIn("QUEUED", "RUNNING", "DONE");
        });
    }

    @Test
    void manualRetractionMarksTheWorkRetracted() throws Exception {
        TestClient admin = TestClient.admin(mvc);
        admin.post("/api/v1/admin/forms/catalog/install?region=TR", Map.of()).andExpect(status().isOk());
        String n = Fixtures.uniq();
        String unit = Fixtures.unit(admin, "core:faculty", Fixtures.rootUnit(admin), "Geri Çekme Fakültesi " + n);
        String p = (String) Fixtures.person(admin, "Rana", "Geri" + n, unit, "core:professor", Map.of()).get("id");
        Map<String, Object> data = new java.util.HashMap<>(Map.of(
                "title", Map.of("lang", "en", "en", "A retracted study " + n),
                "publication_type", "core:article",
                "contributors", List.of(Map.of("name", "Geri" + n + ", Rana", "personId", p)),
                "venue", "Journal of Examples", "year", "2024", "scope", "core:international", "retracted", true));
        Map<String, Object> work = json(admin.post("/api/v1/people/" + p + "/publications",
                Map.of("recordTypeCode", "core:journal_article", "data", data)).andExpect(status().isCreated()));
        UUID id = UUID.fromString((String) work.get("id"));
        assertThat(jdbc.queryForObject("select is_retracted from publication where id = ?", Boolean.class, id)).isTrue();
        data.put("retracted", false);
        admin.put("/api/v1/people/" + p + "/publications/" + id, Map.of("version", work.get("version"), "data", data))
                .andExpect(status().isOk());
        assertThat(jdbc.queryForObject("select is_retracted from publication where id = ?", Boolean.class, id)).isFalse();
    }
}
