package net.rdlultra.analytics;

import net.rdlultra.IntegrationTest;
import net.rdlultra.TestClient;
import net.rdlultra.shared.domain.Ids;
import net.rdlultra.shared.json.Json;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.MethodOrderer;
import org.junit.jupiter.api.Order;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;
import org.junit.jupiter.api.TestMethodOrder;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.MockMvc;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.UUID;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static net.rdlultra.TestClient.json;
import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * Catalogue completion (istatistik.md §4, §2.9, §6.3): every new metric against the independent
 * {@link OracleCatalogue} over sampled scopes and years, S2 suppression of managers' gender, the exchange-rate
 * table and conversion rules, the MAW reconciliation job, and the institution reference line of forced-unit metrics.
 */
@IntegrationTest
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
@TestMethodOrder(MethodOrderer.OrderAnnotation.class)
class AnalyticsCompletionTest {

    @Autowired
    MockMvc mvc;
    @Autowired
    JdbcTemplate jdbc;
    @Autowired
    AnalyticsMaintenance maintenance;

    TestClient admin;
    GoldenDataset g;
    Oracle oracle;
    OracleCatalogue oc;
    TestClient rector;
    String tag;

    @BeforeAll
    void setUp() throws Exception {
        admin = TestClient.admin(mvc);
        g = new GoldenDataset(jdbc, admin);
        g.withExtensions = true;
        g.build();
        tag = Ids.newPublicId().substring(0, 6);
        rector = user("Rek", "Tör", "rector2-" + tag + "@example.edu", "core:rector", g.root);
        maintenance.rebuildAll();
        oracle = new Oracle(jdbc);
        oc = new OracleCatalogue(oracle, jdbc);
    }

    private TestClient user(String given, String family, String email, String position, UUID unit) throws Exception {
        String id = (String) json(admin.post("/api/v1/admin/people", Map.of(
                "person", Map.of("givenName", given, "familyName", family + tag, "publicProfile", true),
                "unitId", g.adminUnit.toString(), "staffPosition", "core:administrative_staff",
                "startDate", "2020-01-01")).andExpect(status().isCreated())).get("id");
        admin.post("/api/v1/admin/people/" + id + "/appointments", Map.of("positionCode", position, "unitId", unit.toString(),
                "startDate", LocalDate.now(ZoneOffset.UTC).minusDays(1).toString())).andExpect(status().isOk());
        admin.post("/api/v1/admin/people/" + id + "/invite", Map.of("email", email)).andExpect(status().isOk());
        String body = jdbc.queryForObject("SELECT body_text FROM email_message WHERE to_address = ? ORDER BY created_at DESC LIMIT 1",
                String.class, email);
        Matcher m = Pattern.compile("/auth/invitation/([A-Za-z0-9_-]+)").matcher(body);
        assertThat(m.find()).isTrue();
        new TestClient(mvc).post("/api/v1/auth/invitation/accept", Map.of("token", m.group(1), "password", "Akademik-Parola-99"))
                .andExpect(status().isNoContent());
        return new TestClient(mvc).login(email, "Akademik-Parola-99");
    }

    static Map<String, Object> body(String metric, Map<String, Object> filters, List<String> groupBy, Map<String, Object> options) {
        Map<String, Object> b = new HashMap<>();
        b.put("metric", metric);
        b.put("filters", filters);
        b.put("groupBy", groupBy);
        b.put("options", options);
        return b;
    }

    private Map<String, Object> q(TestClient c, String metric, Map<String, Object> f, List<String> groupBy, Map<String, Object> o)
            throws Exception {
        return json(c.post("/api/v1/analytics/query", body(metric, f, groupBy, o)).andExpect(status().isOk()));
    }

    @SuppressWarnings("unchecked")
    static List<Map<String, Object>> rows(Map<String, Object> r) {
        return (List<Map<String, Object>>) r.get("rows");
    }

    @SuppressWarnings("unchecked")
    static Map<String, Object> meta(Map<String, Object> r) {
        return (Map<String, Object>) r.get("meta");
    }

    static BigDecimal num(Object o) {
        return o == null ? null : new BigDecimal(String.valueOf(o)).stripTrailingZeros();
    }

    static Map<String, Object> filters(UUID unit, Integer from, Integer to) {
        Map<String, Object> f = new HashMap<>();
        if (unit != null) {
            f.put("unit", unit.toString());
        }
        if (from != null) {
            f.put("year", List.of(from, to));
        }
        return f;
    }

    private Map<String, Long> byKey(List<Map<String, Object>> rows, String key) {
        Map<String, Long> out = new TreeMap<>();
        rows.forEach(r -> out.put(String.valueOf(r.get(key)), num(r.get("value")).longValueExact()));
        return out;
    }

    private static void close(BigDecimal actual, BigDecimal expected, String what) {
        if (expected == null) {
            assertThat(actual).as(what).isNull();
            return;
        }
        assertThat(actual).as(what).isNotNull();
        assertThat(actual.subtract(expected).abs().compareTo(new BigDecimal("0.000001"))).as(what + ": " + actual + " vs " + expected)
                .isLessThanOrEqualTo(0);
    }

    private static BigDecimal ratio(long a, long b) {
        return b == 0 ? null : BigDecimal.valueOf(a).divide(BigDecimal.valueOf(b), 6, RoundingMode.HALF_UP);
    }

    // ------------------------------------------------------------------ 1. engine vs oracle

    @Test
    @Order(1)
    void catalogueMetricsMatchIndependentOracle() throws Exception {
        List<UUID> scopes = new ArrayList<>(List.of(g.fa, g.fb, g.a1, g.b1, g.i1));
        scopes.add(null);
        int checks = 0;
        for (UUID s : scopes) {
            String w = "scope " + s;
            for (int[] y : new int[][]{{2018, 2025}, {2021, 2021}, {2024, 2025}}) {
                Map<String, Object> f = filters(s, y[0], y[1]);
                String what = w + " " + y[0] + "-" + y[1];
                assertThat(byKey(rows(q(admin, "pub.keywords", f, List.of(), Map.of("limit", 1000))), "keyword"))
                        .as("pub.keywords " + what).isEqualTo(oc.keywords(s, y[0], y[1]));
                long[] intl = oc.international(s, y[0], y[1]);
                Map<String, Object> ir = rows(q(admin, "collab.international.share", f, List.of(), Map.of())).getFirst();
                close(num(ir.get("value")), ratio(intl[0], intl[1]), "collab.international.share " + what);
                close(num(ir.get("coverage")), ratio(intl[1], intl[2]), "collab coverage " + what);
                assertThat(byKey(rows(q(admin, "collab.countries", f, List.of(), Map.of())), "country"))
                        .as("collab.countries " + what).isEqualTo(oc.partnerCountries(s, y[0], y[1]));
                for (String src : List.of("OPENALEX", "WOS")) {
                    long[] win = oc.window3y(s, y[0], y[1], src);
                    Map<String, Object> wr = rows(q(admin, "cit.window3y", f, List.of(), Map.of("citationSource", src))).getFirst();
                    close(num(wr.get("value")), ratio(win[0], win[1]), "cit.window3y " + src + " " + what);
                    assertThat(num(wr.get("covered")).longValue()).as("window covered " + src + " " + what).isEqualTo(win[1]);
                    long[] cited = oc.cited(s, y[0], y[1], src);
                    close(num(rows(q(admin, "cit.citedShare", f, List.of(), Map.of("citationSource", src))).getFirst().get("value")),
                            ratio(cited[0], cited[1]), "cit.citedShare " + src + " " + what);
                    checks += 3;
                }
                Map<UUID, Long> pc = oc.personCitations(s, y[0], y[1], "OPENALEX");
                for (Map<String, Object> r : rows(q(admin, "cit.topResearchers", f, List.of(), Map.of("citationSource", "OPENALEX", "limit", 1000)))) {
                    assertThat(num(r.get("value")).longValue()).as("cit.topResearchers " + r.get("person") + " " + what)
                            .isEqualTo(pc.get(UUID.fromString((String) r.get("person"))));
                }
                assertThat(rows(q(admin, "cit.topResearchers", f, List.of(), Map.of("citationSource", "OPENALEX", "limit", 1000))))
                        .hasSize(pc.size());
                checks += 6;
            }
            for (int year : new int[]{2019, 2021, 2023, 2024, 2025}) {
                Map<String, Object> f = filters(s, year, year);
                String what = w + " " + year;
                assertThat(byKey(rows(q(admin, "staff.educationAbroad", f, List.of(), Map.of())), "abroad"))
                        .as("staff.educationAbroad " + what).isEqualTo(oc.abroad(s, year));
                assertThat(byKey(rows(q(admin, "staff.languages", f, List.of(), Map.of())), "language"))
                        .as("staff.languages " + what).isEqualTo(oc.languages(s, year));
                assertThat(byKey(rows(q(admin, "prj.byFunder", f, List.of(), Map.of())), "funder"))
                        .as("prj.byFunder " + what).isEqualTo(oc.projectsByFunder(s, year));
                assertThat(byKey(rows(q(admin, "prj.collaboration", f, List.of(), Map.of())), "collaboration"))
                        .as("prj.collaboration " + what).isEqualTo(oc.projectsByCollaboration(s, year));
                assertThat(byKey(rows(q(admin, "act.byCountry", f, List.of(), Map.of())), "country"))
                        .as("act.byCountry " + what).isEqualTo(oc.activitiesByCountry(s, year));
                assertThat(byKey(rows(q(admin, "sdg.activities", f, List.of(), Map.of())), "sdg"))
                        .as("sdg.activities " + what).isEqualTo(oc.activitiesBySdg(s, year));
                assertThat(byKey(rows(q(admin, "award.byGrantor", f, List.of(), Map.of())), "grantor"))
                        .as("award.byGrantor " + what).isEqualTo(oc.awardsByGrantor(s, year));
                assertThat(byKey(rows(q(admin, "sup.internal", f, List.of(), Map.of())), "studentOrigin"))
                        .as("sup.internal " + what).isEqualTo(oc.supervisionsByOrigin(s, year));
                assertThat(num(rows(q(admin, "ip.inventors", f, List.of(), Map.of())).getFirst().get("value")).longValue())
                        .as("ip.inventors " + what).isEqualTo(oc.inventors(s, year));
                money(rows(q(admin, "prj.budget.tryEquivalent", f, List.of(), Map.of())), oc.budgetConverted(s, year), "budget " + what);
                money(rows(q(admin, "scholarship.amount.byCurrency", f, List.of(), Map.of())), oc.scholarships(s, year), "scholarship " + what);
                checks += 11;
            }
            for (String ay : List.of("2023-2024", "2024-2025")) {
                Map<String, Object> f = new HashMap<>();
                if (s != null) {
                    f.put("unit", s.toString());
                }
                f.put("academicYear", ay);
                Map<String, BigDecimal> annual = new HashMap<>();
                rows(q(admin, "teach.table", f, List.of(), Map.of())).stream().filter(r -> r.get("value") != null)
                        .forEach(r -> annual.put((String) r.get("person"), num(r.get("value"))));
                Map<String, BigDecimal> expected = oc.teachingAnnual(s, ay);
                assertThat(annual.keySet()).as("teach.table people " + ay + " " + w).isEqualTo(expected.keySet());
                expected.forEach((p, v) -> assertThat(annual.get(p)).as("teach.table " + p).isEqualByComparingTo(v));
                checks++;
            }
        }
        assertThat(checks).isGreaterThan(300);
    }

    private static void money(List<Map<String, Object>> rows, Map<String, BigDecimal[]> expected, String what) {
        Map<String, Map<String, Object>> byCur = new HashMap<>();
        rows.forEach(r -> byCur.put((String) r.get("currency"), r));
        assertThat(byCur.keySet()).as(what + " currencies").isEqualTo(expected.keySet());
        expected.forEach((cur, t) -> {
            Map<String, Object> r = byCur.get(cur);
            assertThat(num(r.get("amount"))).as(what + " amount " + cur).isEqualByComparingTo(t[0]);
            assertThat(num(r.get("convertedAmount"))).as(what + " converted " + cur).isEqualByComparingTo(t[1]);
            assertThat(num(r.get("unconvertedAmount"))).as(what + " unconverted " + cur).isEqualByComparingTo(t[2]);
        });
    }

    // ------------------------------------------------------------------ 2. conversion, rates, Newton budget

    @Test
    @Order(2)
    @SuppressWarnings("unchecked")
    void exchangeRatesAreAdministeredAuditedAndNeverGuessed() throws Exception {
        // USD has no rate for 2025: amounts stay unconverted and the year is listed
        Map<String, Object> r = q(admin, "prj.budget.tryEquivalent", filters(null, 2025, 2025), List.of(), Map.of());
        for (Map<String, Object> row : rows(r)) {
            if ("USD".equals(row.get("currency"))) {
                assertThat((List<Object>) row.get("missingRateYears")).contains(2025);
                assertThat(num(row.get("convertedAmount"))).isEqualByComparingTo("0");
            }
            if ("EUR".equals(row.get("currency"))) {
                assertThat(String.valueOf(row.get("rates"))).contains("TCMB yıllık ortalama döviz alış kuru").contains("2025-12-31");
            }
        }
        assertThat(meta(r).get("baseCurrency")).isEqualTo("TRY");
        // administration: create (audited), duplicate refused, update with version, delete
        String id = (String) json(admin.post("/api/v1/admin/analytics/exchange-rates", Map.of("currency", "GBP", "year", 2024,
                "rate", 41.25, "sourceLabel", "TCMB yıllık ortalama döviz alış kuru", "rateDate", "2024-12-31"))
                .andExpect(status().isOk())).get("id");
        admin.post("/api/v1/admin/analytics/exchange-rates", Map.of("currency", "GBP", "year", 2024, "rate", 40,
                "sourceLabel", "x")).andExpect(status().isConflict());
        admin.post("/api/v1/admin/analytics/exchange-rates", Map.of("currency", "GBP", "year", 2023, "rate", -1,
                "sourceLabel", "x")).andExpect(status().isUnprocessableContent());
        Map<String, Object> list = json(rector.get("/api/v1/analytics/exchange-rates").andExpect(status().isOk()));
        Map<String, Object> gbp = ((List<Map<String, Object>>) list.get("rates")).stream().filter(x -> id.equals(x.get("id"))).findFirst()
                .orElseThrow();
        admin.put("/api/v1/admin/analytics/exchange-rates/" + id, Map.of("rate", 42.0, "sourceLabel", "TCMB", "version", gbp.get("version")))
                .andExpect(status().isOk());
        admin.put("/api/v1/admin/analytics/exchange-rates/" + id, Map.of("rate", 43.0, "sourceLabel", "TCMB", "version", gbp.get("version")))
                .andExpect(status().isConflict());
        rector.post("/api/v1/admin/analytics/exchange-rates", Map.of("currency", "CHF", "year", 2024, "rate", 1,
                "sourceLabel", "x")).andExpect(status().isForbidden());
        admin.delete("/api/v1/admin/analytics/exchange-rates/" + id).andExpect(status().isOk());
        assertThat(jdbc.queryForObject("SELECT count(*) FROM audit_event WHERE action LIKE 'analytics.exchange_rate.%'", Integer.class))
                .isGreaterThanOrEqualTo(3);

        // Newton: optional budget component uses converted amounts; configurations without it stay valid
        Map<String, Object> cfg = Map.of("weights", Map.of("education", 0.2, "publication", 0.3, "project", 0.2, "invention", 0.1,
                        "reputation", 0.1, "budget", 0.1), "thresholds", Map.of("education", 10, "publication", 25, "project", 10,
                        "invention", 3, "reputation", 20, "budget", 1000000), "normalization", "LINEAR", "windowYears", 8);
        String cid = (String) json(admin.post("/api/v1/admin/analytics/newton/configs", cfg).andExpect(status().isOk())).get("id");
        admin.post("/api/v1/admin/analytics/newton/configs/" + cid + "/publish", Map.of()).andExpect(status().isOk());
        admin.post("/api/v1/admin/analytics/newton/recompute", Map.of()).andExpect(status().isOk());
        String components = jdbc.queryForObject("SELECT components::text FROM analytics_newton_score s JOIN analytics_newton_config c "
                + "ON c.id = s.config_id AND c.status = 'PUBLISHED' ORDER BY s.computed_at DESC LIMIT 1", String.class);
        assertThat(components).contains("\"budget\"").contains("budgetConverted").contains("budgetUnconverted");
        admin.post("/api/v1/admin/analytics/newton/configs", Map.of("weights", Map.of("education", 1.0), "thresholds",
                Map.of("education", 1), "normalization", "LINEAR", "windowYears", 5)).andExpect(status().isUnprocessableContent());
    }

    // ------------------------------------------------------------------ 3. S2 managers, named tables

    @Test
    @Order(3)
    void managersGenderIsSensitiveAndNamedTablesNeedTheNamedLevel() throws Exception {
        rector.post("/api/v1/analytics/query", body("staff.gender.managers", Map.of(), List.of(), Map.of())).andExpect(status().isForbidden());
        rector.enableMfa();
        for (int year : new int[]{2021, 2025}) {
            Map<String, Long> expected = oc.managersByGender(null, year);
            for (Map<String, Object> c : rows(q(rector, "staff.gender.managers", filters(null, year, year), List.of(), Map.of()))) {
                assertThat(c).doesNotContainKey("person");
                if (Boolean.TRUE.equals(c.get("suppressed"))) {
                    assertThat(c.get("value")).isNull();
                } else {
                    assertThat(num(c.get("value")).longValue()).as("managers " + c.get("gender") + " " + year)
                            .isEqualTo(expected.getOrDefault(String.valueOf(c.get("gender")), 0L)).isGreaterThanOrEqualTo(10);
                }
            }
        }
        rector.post("/api/v1/analytics/query", body("staff.gender.managers", Map.of(), List.of("person"), Map.of()))
                .andExpect(status().is4xxClientError());
        // staff.table: one row per academic staff member, no row cap, works per person from the domain tables
        Map<String, Object> f = filters(null, 2018, 2025);
        List<Map<String, Object>> table = rows(q(rector, "staff.table", f, List.of(), Map.of()));
        assertThat(table).hasSize((int) oracleAcademic(2025));
        for (Map<String, Object> r : table) {
            assertThat(num(r.get("works")).longValue()).as("staff.table works " + r.get("person"))
                    .isEqualTo(worksOf(UUID.fromString((String) r.get("person")), 2018, 2025));
            assertThat(r).containsKeys("citationsWOS", "hWOS", "citationsOPENALEX", "profileHWOS", "identifiers", "personLabel");
        }
        var xlsx = rector.post("/api/v1/analytics/export", Map.of("metric", "staff.table", "filters", f, "options",
                Map.of("format", "csv"))).andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
        assertThat(xlsx.replace("\uFEFF", "").lines().filter(l -> !l.startsWith("#")).count() - 1).as("export carries every row").isEqualTo(table.size());
        // self-citations: only where the source provides them, never summed
        Map<String, Object> self = q(rector, "cit.selfExcluded", f, List.of(), Map.of());
        assertThat(String.valueOf(meta(self).get("note"))).isIn("profile_level_values_never_summed", "self_citations_not_provided_by_source");
        assertThat(rows(self)).allSatisfy(r -> assertThat(r).containsKey("citationsTotal"));
    }

    private long oracleAcademic(int year) {
        long n = 0;
        LocalDate ref = LocalDate.of(year, 12, 31).isAfter(oracle.today) ? oracle.today : LocalDate.of(year, 12, 31);
        for (UUID p : oracle.persons.keySet()) {
            if ("LEFT".equals(oracle.persons.get(p)[0]) && ref.equals(oracle.today)) {
                continue;
            }
            Oracle.Aff a = oracle.primaryOn(p, ref);
            if (a != null && oracle.academicPosition.getOrDefault(a.position(), false)) {
                n++;
            }
        }
        return n;
    }

    private long worksOf(UUID person, int from, int to) {
        long n = 0;
        for (Oracle.Pub p : oracle.pubs.values()) {
            if (!oracle.eligible(p) || p.year() == null || p.year() < from || p.year() > to) {
                continue;
            }
            if (oracle.rows(p).stream().anyMatch(r -> r.person().equals(person) && r.inPeriod())) {
                n++;
            }
        }
        return n;
    }

    // ------------------------------------------------------------------ 4. MAW reconciliation (§6.3)

    @Test
    @Order(4)
    @SuppressWarnings("unchecked")
    void mawReconciliationExplainsDifferencesAndWarnsOtherwise() throws Exception {
        UUID explained = g.randomPeople.get(1);
        UUID unexplained = g.randomPeople.get(2);
        UUID noOverview = g.randomPeople.get(3);
        int ultra1 = ultraWorks(explained);
        int manual1 = manualWorks(explained);
        jdbc.update("INSERT INTO ingestion_candidate (id, person_id, maw_publication_id, status, payload, created_at) "
                + "VALUES (?, ?, 777001, 'PENDING', '{}'::jsonb, now()), (?, ?, 777002, 'PENDING', '{}'::jsonb, now())",
                Ids.newId(), explained, Ids.newId(), explained);
        jdbc.update("INSERT INTO rejected_match (id, person_id, maw_publication_id, reason, created_at) VALUES (?, ?, 777003, 'NOT_MINE', now())",
                Ids.newId(), explained);
        jdbc.update("INSERT INTO maw_excluded_work (person_id, maw_publication_id, reason, last_seen_at) VALUES (?, 777004, 'scholar_only', now())",
                explained);
        int total1 = ultra1 - manual1 + 2 + 1 + 1 + 1; // pending 2, rejected 1, excluded 1, awaiting merge 1
        overview(explained, "{\"publications\":{\"total\":" + total1 + "},\"merge_candidates_pending\":1}");
        overview(unexplained, "{\"publications\":{\"total\":" + (ultraWorks(unexplained) - manualWorks(unexplained) + 3) + "}}");
        jdbc.update("INSERT INTO maw_sync_state (person_id, updated_at, last_overview) VALUES (?, now(), NULL) ON CONFLICT (person_id) "
                + "DO UPDATE SET last_overview = NULL", noOverview);

        Map<String, Object> run = json(admin.post("/api/v1/admin/analytics/maw-reconcile", Map.of()).andExpect(status().isOk()));
        assertThat(((Number) run.get("unexplained")).intValue()).isGreaterThanOrEqualTo(1);
        Map<String, Object> e = jdbc.queryForMap("SELECT * FROM analytics_maw_reconciliation WHERE person_id = ?", explained);
        assertThat(e.get("status")).isEqualTo("EXPLAINED");
        assertThat(e.get("pending_inbox")).isEqualTo(2);
        assertThat(e.get("rejected")).isEqualTo(1);
        assertThat(e.get("excluded_by_rule")).isEqualTo(1);
        assertThat(e.get("merge_pending")).isEqualTo(1);
        assertThat(e.get("unexplained")).isEqualTo(0);
        Map<String, Object> u = jdbc.queryForMap("SELECT * FROM analytics_maw_reconciliation WHERE person_id = ?", unexplained);
        assertThat(u.get("status")).isEqualTo("UNEXPLAINED");
        assertThat(u.get("unexplained")).isEqualTo(3);
        assertThat(jdbc.queryForObject("SELECT status FROM analytics_maw_reconciliation WHERE person_id = ?", String.class, noOverview))
                .isEqualTo("NO_OVERVIEW");
        assertThat(jdbc.queryForObject("SELECT count(*) FROM audit_event WHERE action = 'analytics.maw_reconciliation.unexplained'",
                Integer.class)).isPositive();
        // the data-quality metric: people with an unexplained difference, drill to the named list
        Long expected = jdbc.queryForObject("SELECT count(*) FROM analytics_maw_reconciliation x JOIN f_data_quality d ON d.person_id = x.person_id "
                + "WHERE d.active AND x.status = 'UNEXPLAINED'", Long.class);
        Map<String, Object> dq = rows(q(admin, "dq.mawReconciliation", Map.of(), List.of(), Map.of())).getFirst();
        assertThat(num(dq.get("value")).longValue()).isEqualTo(expected);
        Map<String, Object> drill = json(admin.post("/api/v1/analytics/drill", body("dq.mawReconciliation", Map.of(), List.of(), Map.of()))
                .andExpect(status().isOk()));
        assertThat(((Number) drill.get("total")).longValue()).isEqualTo(expected);
        assertThat(String.valueOf(drill.get("rows"))).contains(unexplained.toString());
    }

    private int ultraWorks(UUID person) {
        return jdbc.queryForObject("""
                SELECT count(DISTINCT p.id) FROM publication_contributor c JOIN publication p ON p.id = c.publication_id AND p.deleted_at IS NULL
                WHERE c.person_id = ? AND c.confirmed AND NOT (p.source <> 'MANUAL'
                  AND EXISTS (SELECT 1 FROM publication_source_metric m WHERE m.publication_id = p.id)
                  AND NOT EXISTS (SELECT 1 FROM publication_source_metric m WHERE m.publication_id = p.id AND m.active))""", Integer.class, person);
    }

    private int manualWorks(UUID person) {
        return jdbc.queryForObject("""
                SELECT count(DISTINCT p.id) FROM publication_contributor c JOIN publication p ON p.id = c.publication_id AND p.deleted_at IS NULL
                WHERE c.person_id = ? AND c.confirmed AND p.maw_publication_id IS NULL""", Integer.class, person);
    }

    private void overview(UUID person, String json) {
        jdbc.update("INSERT INTO maw_sync_state (person_id, updated_at, last_overview) VALUES (?, now(), ?::jsonb) ON CONFLICT (person_id) "
                + "DO UPDATE SET last_overview = excluded.last_overview", person, json);
    }

    // ------------------------------------------------------------------ 5. reference line of forced-unit metrics, admin catalogue

    @Test
    @Order(5)
    @SuppressWarnings("unchecked")
    void institutionReferenceOfForcedUnitMetricsIsOneAggregate() throws Exception {
        Map<String, Object> r = q(admin, "pub.byUnit", filters(g.fa, 2018, 2025), List.of(), Map.of("institutionReference", true));
        List<Map<String, Object>> ref = (List<Map<String, Object>>) meta(r).get("institutionReference");
        assertThat(ref).hasSize(1);
        assertThat(ref.getFirst()).doesNotContainKey("unit");
        assertThat(num(ref.getFirst().get("value"))).isEqualByComparingTo(String.valueOf(oracle.works(null, 2018, 2025, "E1", false, false,
                p -> true).size()));
        Map<String, Object> ps = q(admin, "pub.perStaff.byUnit", filters(g.fa, 2025, 2025), List.of(), Map.of("institutionReference", true));
        assertThat((List<Object>) meta(ps).get("institutionReference")).hasSize(1);
        // admin catalogue lists hidden metrics too
        Map<String, Object> m = json(admin.get("/api/v1/admin/analytics/metrics/pub.peak/meta"));
        admin.put("/api/v1/admin/analytics/metrics/pub.peak/meta", Map.of("hidden", true, "version", m.get("version"))).andExpect(status().isOk());
        String pub = admin.get("/api/v1/analytics/metrics").andReturn().getResponse().getContentAsString();
        String all = admin.get("/api/v1/admin/analytics/metrics?locale=az").andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
        assertThat(pub).doesNotContain("\"pub.peak\"");
        assertThat(all).contains("\"pub.peak\"").contains("\"hidden\":true");
        rector.get("/api/v1/admin/analytics/metrics").andExpect(status().isForbidden());
        m = json(admin.get("/api/v1/admin/analytics/metrics/pub.peak/meta"));
        admin.put("/api/v1/admin/analytics/metrics/pub.peak/meta", Map.of("hidden", false, "version", m.get("version"))).andExpect(status().isOk());
        // every metric sits on at least one dashboard (otherwise no role could query it)
        for (Map<String, Object> x : (List<Map<String, Object>>) (List<?>) Json.read(all, List.class)) {
            assertThat((List<Object>) x.get("dashboards")).as("placement of " + x.get("code")).isNotEmpty();
        }
    }
    // ------------------------------------------------------------------ 6. report centre (§5)

    @Autowired
    org.springframework.context.ApplicationContext context;

    private static String zipEntry(byte[] zip, String prefix) throws Exception {
        StringBuilder b = new StringBuilder();
        try (var in = new java.util.zip.ZipInputStream(new java.io.ByteArrayInputStream(zip))) {
            java.util.zip.ZipEntry e;
            while ((e = in.getNextEntry()) != null) {
                if (e.getName().startsWith(prefix)) {
                    b.append(new String(in.readAllBytes(), java.nio.charset.StandardCharsets.UTF_8));
                }
            }
        }
        return b.toString();
    }

    private static String pdfText(byte[] pdf) throws Exception {
        com.lowagie.text.pdf.PdfReader reader = new com.lowagie.text.pdf.PdfReader(pdf);
        com.lowagie.text.pdf.parser.PdfTextExtractor ex = new com.lowagie.text.pdf.parser.PdfTextExtractor(reader);
        StringBuilder b = new StringBuilder();
        for (int i = 1; i <= reader.getNumberOfPages(); i++) {
            b.append(ex.getTextFromPage(i)).append('\n');
        }
        reader.close();
        return b.toString().replaceAll("\\s+", " ");
    }

    private org.springframework.mock.web.MockHttpServletResponse run(TestClient c, String code, Map<String, Object> params, String format,
                                                                     String locale, int expected) throws Exception {
        Map<String, Object> b = new HashMap<>();
        b.put("params", params);
        b.put("format", format);
        b.put("locale", locale);
        return c.post("/api/v1/reports/" + code + "/run", b).andExpect(status().is(expected)).andReturn().getResponse();
    }

    @Test
    @Order(6)
    @SuppressWarnings("unchecked")
    void reportCentreComposesRegistryMetricsIntoXlsxAndPdf() throws Exception {
        List<Map<String, Object>> list = (List<Map<String, Object>>) (List<?>) Json.read(rector.get("/api/v1/reports?locale=en")
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString(), List.class);
        assertThat(list.stream().map(r -> r.get("code"))).contains("R-ARS-01", "R-ARS-02", "R-BRM-01", "R-BRM-02", "R-BRM-03", "R-ARC-01",
                "R-ARC-02", "R-ARC-03", "R-ARS-03", "R-RSM-01", "R-RSM-04");

        // XLSX: one sheet per section, numeric cells stay numeric, header and definitions sheets
        var x = run(rector, "R-BRM-01", Map.of("unit", g.fa.toString(), "yearFrom", 2018, "yearTo", 2025), "xlsx", "tr", 200);
        assertThat(x.getHeader("X-Report-Job")).isNotNull();
        byte[] xlsx = x.getContentAsByteArray();
        String wb = zipEntry(xlsx, "xl/workbook.xml");
        assertThat(wb).contains("Rapor").contains("Tanımlar").contains("Yayın sayısı");
        String sheets = zipEntry(xlsx, "xl/worksheets/");
        assertThat(sheets).contains("t=\"n\"").contains("pub.count").contains("canlı").contains("rector2-" + tag);
        // the report's pub.count section equals the card of the same query
        assertThat(sheets).contains("<v>" + oracle.pubCount(g.fa, 2018, 2025, "E1", false).toBigInteger() + "</v>");

        // PDF: institution-branded, three languages (Azerbaijani glyphs are embedded)
        byte[] pdf = run(rector, "R-ARC-01", Map.of("yearFrom", 2020, "yearTo", 2024), "pdf", "az", 200).getContentAsByteArray();
        assertThat(new String(pdf, 0, 5, java.nio.charset.StandardCharsets.ISO_8859_1)).isEqualTo("%PDF-");
        String text = pdfText(pdf);
        assertThat(text).contains("Layihələr və maliyyə").contains("Nümunə Universiteti").contains("Əhatə");
        assertThat(pdfText(run(rector, "R-ARC-02", Map.of("yearFrom", 2019, "yearTo", 2025), "pdf", "tr", 200).getContentAsByteArray()))
                .contains("Fikri mülkiyet").contains("Örnek Üniversitesi");

        // background job: 202 + job id, notification with the download link, file downloadable by its owner only
        Map<String, Object> b = new HashMap<>(Map.of("params", Map.of("yearTo", 2024), "format", "xlsx", "async", true));
        Map<String, Object> accepted = json(rector.post("/api/v1/reports/R-ARC-03/run", b).andExpect(status().isAccepted()));
        String job = (String) accepted.get("jobId");
        net.rdlultra.Fixtures.await("background report done", () ->
                "DONE".equals(jdbc.queryForObject("SELECT status FROM report_job WHERE id = ?::uuid", String.class, job)));
        rector.get("/api/v1/reports/jobs/" + job + "/file").andExpect(status().isOk());
        admin.get("/api/v1/reports/jobs/" + job + "/file").andExpect(status().isNotFound());
        net.rdlultra.Fixtures.await("report notification", () -> jdbc.queryForObject(
                "SELECT count(*) FROM notification WHERE type = 'REPORT_READY' AND link LIKE ?", Integer.class, "%" + job) > 0);

        // official reports: frozen period only
        Map<String, Object> err = json(rector.post("/api/v1/reports/R-RSM-01/run", Map.of("params", Map.of("yearTo", 2024), "format", "xlsx"))
                .andExpect(status().isConflict()));
        assertThat(String.valueOf(err)).contains("frozen_period_required");
        String period = "rsm-" + tag;
        admin.post("/api/v1/admin/analytics/periods", Map.of("code", period, "name", Map.of("tr", "2024", "en", "2024"),
                "yearFrom", 2024, "yearTo", 2024)).andExpect(status().is4xxClientError()); // reason is mandatory
        admin.post("/api/v1/admin/analytics/periods", Map.of("code", period, "name", Map.of("tr", "2024", "en", "2024"),
                "yearFrom", 2024, "yearTo", 2024, "reason", "ÜİDR 2024")).andExpect(status().isOk());
        String uidr = zipEntry(run(rector, "R-RSM-01", Map.of("period", period), "xlsx", "tr", 200).getContentAsByteArray(), "xl/worksheets/");
        assertThat(uidr).contains("B.1").contains("B.2.2").contains("Veri yok").contains("Ultra hesabı").contains(period)
                .contains("dondurulmuş");
        assertThat(pdfText(run(rector, "R-RSM-04", Map.of("period", period), "pdf", "en", 200).getContentAsByteArray()))
                .contains("4.21").contains("KİDR").contains("Not available");

        // academic CV: self (no statistics role needed), YÖK-like format, Chicago and APA styles
        UUID c1 = g.people.get("c1");
        TestClient researcher = invite(c1, "cv-" + tag + "@example.edu");
        List<Object> mine = Json.read(researcher.get("/api/v1/reports").andReturn().getResponse().getContentAsString(), List.class);
        assertThat(mine).hasSize(1);
        String cv = pdfText(run(researcher, "R-ARS-03", Map.of("cvFormat", "yok", "style", "chicago"), "pdf", "tr", 200)
                .getContentAsByteArray());
        assertThat(cv).contains("Akademik özgeçmiş").contains("Uluslararası hakemli dergilerde").contains("Golden work w1");
        String apa = zipEntry(run(researcher, "R-ARS-03", Map.of("style", "apa"), "xlsx", "en", 200).getContentAsByteArray(), "xl/worksheets/");
        assertThat(apa).contains("(2023). Golden work w1. Journal One.");
        run(researcher, "R-ARS-03", Map.of("person", g.people.get("c2").toString()), "pdf", "tr", 403);
        run(researcher, "R-BRM-01", Map.of(), "xlsx", "tr", 403);
        run(rector, "R-ARS-03", Map.of("person", g.people.get("c2").toString()), "xlsx", "tr", 200);

        // scheduled subscription: e-mailed as a download link with the subscriber's grants
        String sub = (String) json(rector.post("/api/v1/reports/subscriptions", Map.of("reportCode", "R-BRM-03", "params",
                Map.of("yearFrom", 2020, "yearTo", 2024), "format", "xlsx", "frequency", "MONTHLY")).andExpect(status().isOk())).get("id");
        jdbc.update("UPDATE report_subscription SET next_run_at = now() - interval '1 minute' WHERE id = ?::uuid", sub);
        Object service = context.getBean("reportService");
        java.lang.reflect.Method m = service.getClass().getDeclaredMethod("runDueSubscriptions", java.time.Instant.class);
        m.setAccessible(true);
        assertThat((Integer) m.invoke(service, java.time.Instant.now())).isEqualTo(1);
        assertThat(jdbc.queryForObject("SELECT count(*) FROM email_message WHERE template_code = 'report.ready' AND to_address = ?",
                Integer.class, "rector2-" + tag + "@example.edu")).isEqualTo(1);
        assertThat(jdbc.queryForObject("SELECT count(*) FROM report_job WHERE subscription_id = ?::uuid AND status = 'DONE'", Integer.class, sub))
                .isEqualTo(1);
        rector.delete("/api/v1/reports/subscriptions/" + sub).andExpect(status().isOk());
        assertThat(jdbc.queryForObject("SELECT count(*) FROM audit_event WHERE action = 'report.run'", Integer.class)).isGreaterThan(5);
    }

    private TestClient invite(UUID personId, String email) throws Exception {
        admin.post("/api/v1/admin/people/" + personId + "/invite", Map.of("email", email)).andExpect(status().isOk());
        String body = jdbc.queryForObject("SELECT body_text FROM email_message WHERE to_address = ? ORDER BY created_at DESC LIMIT 1",
                String.class, email);
        Matcher mm = Pattern.compile("/auth/invitation/([A-Za-z0-9_-]+)").matcher(body);
        assertThat(mm.find()).isTrue();
        new TestClient(mvc).post("/api/v1/auth/invitation/accept", Map.of("token", mm.group(1), "password", "Akademik-Parola-99"))
                .andExpect(status().isNoContent());
        return new TestClient(mvc).login(email, "Akademik-Parola-99");
    }
}
