package net.rdlultra.ingestion;

import com.sun.net.httpserver.HttpServer;
import net.rdlultra.IntegrationTest;
import net.rdlultra.TestClient;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.ApplicationContext;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;

import java.io.IOException;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;

import static net.rdlultra.TestClient.json;
import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * F4 acceptance against a fake MAW speaking the /v1/ext contract: harvest → batched poll → first sync
 * to inbox → approve/reject → rejection memory → sync keeps manual corrections → KVKK erasure.
 */
@IntegrationTest
class MawFlowTest {

    static final HttpServer MAW;
    static final List<String> CALLS = new CopyOnWriteArrayList<>();
    static volatile int citations = 12;
    static volatile String requestStatus = "running";

    static {
        try {
            MAW = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        } catch (IOException e) {
            throw new IllegalStateException(e);
        }
        MAW.createContext("/v1/", ex -> {
            String path = ex.getRequestURI().getPath();
            String query = ex.getRequestURI().getRawQuery();
            CALLS.add(ex.getRequestMethod() + " " + path + (query == null ? "" : "?" + query));
            boolean authorised = "Bearer maw_test".equals(ex.getRequestHeaders().getFirst("Authorization"));
            String body;
            int code = 200;
            if (!authorised) {
                code = 401;
                body = "{\"detail\":\"no key\"}";
            } else if (path.equals("/v1/ext/updates")) {
                code = 202;
                body = """
                        {"result":"queued","created":true,"external_ref":"x","warnings":[],
                         "researcher":{"id":77,"display_name":"Ayşe Kara","identifiers":[]},
                         "request":{"id":%d,"status":"queued","requested_at":"2026-11-05T09:00:00Z","jobs":[]}}"""
                        .formatted(CALLS.stream().filter(c -> c.contains("/ext/updates")).count() + 500);
            } else if (path.equals("/v1/ext/requests")) {
                String ids = query.replaceAll(".*ids=([0-9,%2C]+).*", "$1").replace("%2C", ",");
                StringBuilder items = new StringBuilder();
                for (String id : ids.split(",")) {
                    if (!items.isEmpty()) {
                        items.append(',');
                    }
                    items.append("""
                            {"researcher":{"id":77},"request":{"id":%s,"status":"%s","requested_at":"2026-11-05T09:00:00Z",
                             "finished_at":"2026-11-05T09:05:00Z","jobs":[{"source":"WOS","status":"done","progress":{"pct":100}}],
                             "summary":{}}}""".formatted(id, requestStatus));
                }
                body = "{\"items\":[" + items + "]}";
            } else if (path.equals("/v1/ext/researchers/77/profile")) {
                body = """
                        {"researcher":{"id":77},"schema_version":1,"overview":{"publications":{"total":4}},
                         "source_profiles":{"WOS":{"h_index":5,"citations_total":120,"works_count":14,"computed":false,
                            "snapshot_at":"2026-11-05T09:04:00Z","extra":{"exported_at":"2026-11-01T00:00:00Z","citations_without_self":110}},
                           "TRDIZIN":{"h_index":null,"works_count":0,"extra":{"needs_review":true}}}}""";
            } else if (path.equals("/v1/ext/researchers/77/publications")) {
                body = """
                        {"page":1,"size":200,"total":4,"schema_version":1,"items":[
                         {"publication_id":901,"title":"Urban heat islands","year":2024,"type":"article","doi":"10.5555/maw.901",
                          "authors":[{"name":"Kara, Ayşe","position":1,"is_owner":true},{"name":"Doe, J.","position":2}],
                          "sources":[{"source":"WOS","external_id":"WOS:000000000000901","citations":%d,"citation_indexes":["SCI-EXPANDED"]}],
                          "active_sources":["WOS"],"citations_by_year":{"WOS":{"2025":5}},"countries":["tr","DE",{"code":"US"}],
                          "quartiles":{"SJR":{"best_quartile":"Q2","metric_year":2024,"pub_year":2024,"is_proxy_year":false}},
                          "active":true},
                         {"publication_id":902,"title":"Not mine","year":2023,"type":"article","doi":"10.5555/maw.902",
                          "authors":[{"name":"Kara, A.","position":1}],"sources":[],"active_sources":["OPENALEX"],"active":true},
                         {"publication_id":903,"title":"Scholar only","year":2022,"type":"article","sources":[],
                          "active_sources":["SCHOLAR"],"active":true},
                         {"publication_id":904,"title":"Akıllı sensör","year":2023,"type":"patent","doi":"10.5555/maw.904",
                          "authors":[{"name":"Kara, Ayşe","position":1,"is_owner":true}],"sources":[],
                          "active_sources":["OPENALEX"],"active":true}]}""".formatted(citations);
            } else if (path.equals("/v1/ext/researchers/77") && "DELETE".equals(ex.getRequestMethod())) {
                body = "{\"ok\":true,\"researcher_id\":77}";
            } else {
                code = 404;
                body = "{\"detail\":\"not found\"}";
            }
            byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
            ex.getResponseHeaders().add("Content-Type", "application/json");
            ex.sendResponseHeaders(code, bytes.length);
            try (OutputStream os = ex.getResponseBody()) {
                os.write(bytes);
            }
        });
        MAW.start();
    }

    @DynamicPropertySource
    static void maw(DynamicPropertyRegistry r) {
        r.add("app.maw.base-url", () -> "http://127.0.0.1:" + MAW.getAddress().getPort());
        r.add("app.maw.api-key", () -> "maw_test");
        r.add("app.maw.assessor-mode", () -> "on");
        r.add("app.maw.poll-interval", () -> "PT1H"); // jobs are triggered manually in the test
    }

    @AfterAll
    static void stop() {
        MAW.stop(0);
    }

    @Autowired
    MockMvc mvc;
    @Autowired
    JdbcTemplate jdbc;
    @Autowired
    ApplicationContext ctx;

    @Test
    @SuppressWarnings("unchecked")
    void harvestInboxSyncErase() throws Exception {
        TestClient admin = TestClient.admin(mvc);
        // a publication record type that receives every imported work (fallback)
        admin.post("/api/v1/admin/forms/types", Map.of("code", "inst:works", "coreKind", "PUBLICATION",
                "type", Map.of("groupCode", "publications", "sortOrder", 1,
                        "name", Map.of("tr", "Eserler", "en", "Works", "az", "Əsərlər"),
                        "sourceMapping", Map.of("fallback", true)))).andExpect(status().isCreated());
        admin.post("/api/v1/admin/forms/inst:works/publish", Map.of()).andExpect(status().isOk());

        String unit = (String) json(admin.post("/api/v1/org/units", Map.of("unitType", "core:rectorate",
                "unit", Map.of("name", Map.of("tr", "Rektörlük", "en", "Rectorate"), "sortOrder", 0)))).get("id");
        String person = (String) json(admin.post("/api/v1/admin/people", Map.of(
                "person", Map.of("givenName", "Ayşe", "familyName", "Kara"), "unitId", unit,
                "staffPosition", "core:professor", "startDate", LocalDate.now(java.time.ZoneOffset.UTC).minusYears(3).toString()))).get("id");

        // no MAW-supported identifier → clear error, no MAW call
        admin.post("/api/v1/people/" + person + "/harvest", Map.of())
                .andExpect(jsonPath("$.code").value("no_supported_identifier"));
        admin.post("/api/v1/admin/people/" + person + "/identifiers", Map.of("scheme", "orcid", "value", "0000-0002-1825-0097"))
                .andExpect(status().isOk());

        admin.post("/api/v1/people/" + person + "/harvest", Map.of()).andExpect(status().isAccepted());
        assertThat(CALLS).anyMatch(c -> c.startsWith("POST /v1/ext/updates"));
        assertThat(jdbc.queryForObject("select maw_researcher_id from person where id = ?", Long.class, UUID.fromString(person)))
                .isEqualTo(77L);

        var jobs = ctx.getBean(Class.forName("net.rdlultra.ingestion.internal.IngestionJobs"));
        var run = jobs.getClass().getMethod("pollAndProcess");

        run.invoke(jobs); // MAW still running → nothing processed, one batched poll call
        assertThat(CALLS).anyMatch(c -> c.startsWith("GET /v1/ext/requests?ids="));
        requestStatus = "done";
        run.invoke(jobs); // done → profile + publications (full pull: no since yet)
        assertThat(CALLS).anyMatch(c -> c.startsWith("GET /v1/ext/researchers/77/publications") && !c.contains("since="));

        // first sync → everything to the inbox, scholar-only excluded
        List<Map<String, Object>> inbox = net.rdlultra.shared.json.Json.read(
                admin.get("/api/v1/people/" + person + "/inbox").andReturn().getResponse().getContentAsString(), List.class);
        assertThat(inbox).hasSize(2);
        assertThat(net.rdlultra.shared.json.Json.write(inbox)).contains("first_sync").doesNotContain("Scholar only");
        // metric observations recorded; unverified TR Dizin snapshot skipped (M3)
        assertThat(jdbc.queryForObject("select count(*) from metric_observation where person_id = ? and source = 'WOS'",
                Integer.class, UUID.fromString(person))).isEqualTo(4);
        // profile-level citations without self-citations (WoS extra) are kept for cit.selfExcluded
        assertThat(jdbc.queryForObject("select value from metric_observation where person_id = ? and source = 'WOS' "
                + "and metric = 'citations_without_self'", java.math.BigDecimal.class, UUID.fromString(person))).isEqualByComparingTo("110");
        // works excluded by rule are remembered for the MAW reconciliation (istatistik.md §6.3)
        assertThat(jdbc.queryForObject("select reason from maw_excluded_work where person_id = ? and maw_publication_id = 903",
                String.class, UUID.fromString(person))).isEqualTo("scholar_only");
        // a MAW patent never becomes a publication (IP module; katalog.md §6, maw-contract.md §4)
        assertThat(jdbc.queryForObject("select reason from maw_excluded_work where person_id = ? and maw_publication_id = 904",
                String.class, UUID.fromString(person))).isEqualTo("patent_ip_domain");
        assertThat(net.rdlultra.shared.json.Json.write(inbox)).doesNotContain("Akıllı sensör");
        assertThat(jdbc.queryForObject("select count(*) from metric_observation where person_id = ? and source = 'TRDIZIN'",
                Integer.class, UUID.fromString(person))).isZero();

        String mine = inbox.stream().filter(c -> ((Number) c.get("mawPublicationId")).longValue() == 901)
                .map(c -> (String) c.get("id")).findFirst().orElseThrow();
        String notMine = inbox.stream().filter(c -> ((Number) c.get("mawPublicationId")).longValue() == 902)
                .map(c -> (String) c.get("id")).findFirst().orElseThrow();
        Map<String, Object> approved = json(admin.post("/api/v1/people/" + person + "/inbox/" + mine + "/approve", Map.of()));
        String pubId = (String) approved.get("publicationId");
        admin.post("/api/v1/people/" + person + "/inbox/" + notMine + "/reject", Map.of("reason", "NOT_MINE"))
                .andExpect(status().isOk());
        assertThat(jdbc.queryForObject("select citations from publication_source_metric where publication_id = ? and source = 'WOS'",
                Integer.class, UUID.fromString(pubId))).isEqualTo(12);
        assertThat(jdbc.queryForObject("select best_quartile from publication_quartile where publication_id = ? and source = 'SJR'",
                String.class, UUID.fromString(pubId))).isEqualTo("Q2");
        assertThat(jdbc.queryForObject("select count(*) from publication_index where publication_id = ? and index_code = 'wos:sci_e'",
                Integer.class, UUID.fromString(pubId))).isEqualTo(1);

        // researcher corrects the title manually (admin acting on behalf)
        Map<String, Object> pub = json(admin.get("/api/v1/people/" + person + "/publications/" + pubId));
        Map<String, Object> data = new java.util.HashMap<>((Map<String, Object>) pub.get("data"));
        data.put("title", Map.of("lang", "en", "en", "Urban heat islands: a corrected title"));
        data.put("contributors", List.of(Map.of("name", "Kara, Ayşe", "personId", person), Map.of("name", "Doe, J.")));
        admin.put("/api/v1/people/" + person + "/publications/" + pubId, Map.of("version", pub.get("version"), "data", data))
                .andExpect(status().isOk());

        // second harvest: citations changed at the source; rejected work must not come back
        citations = 30;
        requestStatus = "running";
        admin.post("/api/v1/people/" + person + "/harvest", Map.of()).andExpect(status().isAccepted());
        requestStatus = "done";
        run.invoke(jobs);
        assertThat(CALLS).anyMatch(c -> c.startsWith("GET /v1/ext/researchers/77/publications") && c.contains("since="));
        assertThat(jdbc.queryForObject("select citations from publication_source_metric where publication_id = ? and source = 'WOS'",
                Integer.class, UUID.fromString(pubId))).isEqualTo(30);
        assertThat(jdbc.queryForObject("select title::text from publication where id = ?", String.class, UUID.fromString(pubId)))
                .contains("corrected title");
        assertThat(jdbc.queryForObject("select count(*) from ingestion_candidate where person_id = ? and maw_publication_id = 902 and status = 'PENDING'",
                Integer.class, UUID.fromString(person))).isZero();

        // structured OpenAlex countries are stored (normalised ISO codes)
        assertThat(jdbc.queryForObject("select array_to_string(countries, ',') from publication where id = ?", String.class,
                UUID.fromString(pubId))).isEqualTo("TR,DE,US");

        // nightly MAW reconciliation, no MAW call: total 4 = 1 confirmed + 1 rejected (902) + 2 excluded by rule (903 scholar-only, 904 patent)
        int callsBefore = CALLS.size();
        admin.post("/api/v1/admin/analytics/maw-reconcile", Map.of()).andExpect(status().isOk());
        assertThat(CALLS).hasSize(callsBefore);
        Map<String, Object> rec = jdbc.queryForMap("select * from analytics_maw_reconciliation where person_id = ?", UUID.fromString(person));
        assertThat(rec.get("maw_total")).isEqualTo(4);
        assertThat(rec.get("ultra_total")).isEqualTo(1);
        assertThat(rec.get("rejected")).isEqualTo(1);
        assertThat(rec.get("excluded_by_rule")).isEqualTo(2);
        assertThat(rec.get("status")).isEqualTo("EXPLAINED");

        // KVKK erasure propagates to MAW
        admin.post("/api/v1/admin/people/" + person + "/erase", Map.of("reason", "KVKK talebi")).andExpect(status().isOk());
        boolean deleted = false;
        for (int i = 0; i < 50 && !deleted; i++) {
            deleted = CALLS.contains("DELETE /v1/ext/researchers/77");
            if (!deleted) {
                Thread.sleep(100);
            }
        }
        assertThat(deleted).as("MAW erase called").isTrue();
    }
}
