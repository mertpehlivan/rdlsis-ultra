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
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.UUID;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static net.rdlultra.TestClient.json;
import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * Accuracy and enforcement tests of the analytics module (istatistik.md §6, roller §8):
 * hand-verified sample, engine-vs-oracle comparison over sampled metric × scope × filter combinations,
 * the §6.2 invariants, the role/permission matrix, projection events, reconciliation and freezing.
 */
@IntegrationTest
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
@TestMethodOrder(MethodOrderer.OrderAnnotation.class)
class AnalyticsGoldenTest {

    @Autowired
    MockMvc mvc;
    @Autowired
    JdbcTemplate jdbc;
    @Autowired
    AnalyticsMaintenance maintenance;

    TestClient admin;
    GoldenDataset g;
    Oracle oracle;
    TestClient rector;
    TestClient dean;
    TestClient head;
    /** L11: second sessions of the dean and the department head that passed MFA (named level, S1, named export). */
    TestClient deanMfa;
    TestClient headMfa;
    TestClient researcher;
    String tag;

    @BeforeAll
    void setUp() throws Exception {
        admin = TestClient.admin(mvc);
        g = new GoldenDataset(jdbc, admin);
        g.build();
        tag = Ids.newPublicId().substring(0, 6);
        rector = user("Rek", "Tör", "rector-" + tag + "@example.edu", "core:rector", g.root);
        dean = user("De", "Kan", "dean-" + tag + "@example.edu", "core:dean", g.fa);
        head = user("Bö", "Lüm", "head-" + tag + "@example.edu", "core:head_of_department", g.a1);
        deanMfa = new TestClient(mvc).login("dean-" + tag + "@example.edu", "Akademik-Parola-99");
        deanMfa.enableMfa();
        headMfa = new TestClient(mvc).login("head-" + tag + "@example.edu", "Akademik-Parola-99");
        headMfa.enableMfa();
        researcher = invite(g.people.get("c1"), "c1-" + tag + "@example.edu");
        maintenance.rebuildAll();
        oracle = new Oracle(jdbc);
    }

    // ------------------------------------------------------------------ helpers

    private TestClient user(String given, String family, String email, String position, UUID unit) throws Exception {
        String id = (String) json(admin.post("/api/v1/admin/people", Map.of(
                "person", Map.of("givenName", given, "familyName", family + tag, "publicProfile", true),
                "unitId", g.adminUnit.toString(), "staffPosition", "core:administrative_staff",
                "startDate", "2020-01-01")).andExpect(status().isCreated())).get("id");
        admin.post("/api/v1/admin/people/" + id + "/appointments", Map.of("positionCode", position, "unitId", unit.toString(),
                "startDate", LocalDate.now(ZoneOffset.UTC).minusDays(1).toString())).andExpect(status().isOk());
        return invite(UUID.fromString(id), email);
    }

    private TestClient invite(UUID personId, String email) throws Exception {
        admin.post("/api/v1/admin/people/" + personId + "/invite", Map.of("email", email)).andExpect(status().isOk());
        String body = jdbc.queryForObject("SELECT body_text FROM email_message WHERE to_address = ? ORDER BY created_at DESC LIMIT 1",
                String.class, email);
        Matcher m = Pattern.compile("/auth/invitation/([A-Za-z0-9_-]+)").matcher(body);
        assertThat(m.find()).isTrue();
        new TestClient(mvc).post("/api/v1/auth/invitation/accept", Map.of("token", m.group(1), "password", "Akademik-Parola-99"))
                .andExpect(status().isNoContent());
        return new TestClient(mvc).login(email, "Akademik-Parola-99");
    }

    private static Map<String, Object> body(String metric, Map<String, Object> filters, List<String> groupBy, Map<String, Object> options) {
        Map<String, Object> b = new HashMap<>();
        b.put("metric", metric);
        b.put("filters", filters);
        b.put("groupBy", groupBy);
        b.put("options", options);
        return b;
    }

    private Map<String, Object> q(TestClient c, String metric, Map<String, Object> filters, List<String> groupBy,
                                  Map<String, Object> options) throws Exception {
        return json(c.post("/api/v1/analytics/query", body(metric, filters, groupBy, options)).andExpect(status().isOk()));
    }

    @SuppressWarnings("unchecked")
    private static List<Map<String, Object>> rows(Map<String, Object> r) {
        return (List<Map<String, Object>>) r.get("rows");
    }

    private static BigDecimal num(Object o) {
        return o == null ? null : new BigDecimal(String.valueOf(o)).stripTrailingZeros();
    }

    private BigDecimal single(TestClient c, String metric, Map<String, Object> filters, Map<String, Object> options) throws Exception {
        List<Map<String, Object>> r = rows(q(c, metric, filters, List.of(), options));
        assertThat(r).as(metric + " " + filters + " " + options).hasSize(1);
        return num(r.getFirst().get("value"));
    }

    private static Map<String, Object> filters(UUID unit, Integer from, Integer to) {
        Map<String, Object> f = new HashMap<>();
        if (unit != null) {
            f.put("unit", unit.toString());
        }
        if (from != null) {
            f.put("year", List.of(from, to));
        }
        return f;
    }

    private static void assertClose(BigDecimal actual, BigDecimal expected, String what) {
        assertThat(actual.subtract(expected).abs().compareTo(new BigDecimal("0.000001")))
                .as(what + ": engine " + actual + " vs expected " + expected).isLessThanOrEqualTo(0);
    }

    private long drillTotal(TestClient c, String metric, Map<String, Object> filters, Map<String, Object> options) throws Exception {
        Map<String, Object> b = body(metric, filters, List.of(), options);
        b.put("size", 500);
        Map<String, Object> r = json(c.post("/api/v1/analytics/drill", b).andExpect(status().isOk()));
        assertThat(r.get("level")).isEqualTo("NAMED");
        return ((Number) r.get("total")).longValue();
    }

    @SuppressWarnings("unchecked")
    private List<Map<String, Object>> drillAll(TestClient c, String metric, Map<String, Object> filters, Map<String, Object> options)
            throws Exception {
        List<Map<String, Object>> all = new ArrayList<>();
        for (int page = 0; ; page++) {
            Map<String, Object> b = body(metric, filters, List.of(), options);
            b.put("size", 100);
            b.put("page", page);
            Map<String, Object> r = json(c.post("/api/v1/analytics/drill", b).andExpect(status().isOk()));
            List<Map<String, Object>> rows = (List<Map<String, Object>>) r.get("rows");
            all.addAll(rows);
            if (rows.size() < 100) {
                return all;
            }
        }
    }

    // ------------------------------------------------------------------ 1. hand-verified sample (faculty C)

    @Test
    @Order(1)
    void handVerifiedSampleOfFacultyC() throws Exception {
        Map<String, Object> fc2023 = filters(g.fc, 2023, 2023);
        // pub.count: w1,w2,w3,w4,w8,w9 (w6 retracted, w7 unknown year, w10 is 2022)
        assertThat(single(admin, "pub.count", fc2023, Map.of())).isEqualByComparingTo("6");
        // by unit: C1 = w1,w2,w4(c4 on 31 Dec in C1),w8,w9; C2 = w2,w3(c4 on 15 Mar in C2); direct = 0
        Map<String, BigDecimal> byUnit = new HashMap<>();
        rows(q(admin, "pub.count", fc2023, List.of("unit"), Map.of())).forEach(r -> byUnit.put((String) r.get("unit"), num(r.get("value"))));
        assertThat(byUnit.get(g.c1u.toString())).isEqualByComparingTo("5");
        assertThat(byUnit.get(g.c2u.toString())).isEqualByComparingTo("2");
        assertThat(byUnit.getOrDefault("DIRECT", BigDecimal.ZERO)).isEqualByComparingTo("0");
        // fractional: 2/3 + 1 + 1 + 1/4 + 1 + 1/2 = 4.416667; C1 = 2/3+1/2+1/4+1+1/2, C2 = 1/2+1
        assertClose(single(admin, "pub.count", fc2023, Map.of("counting", "fractional")), new BigDecimal("4.4166666667"), "fractional FC");
        Map<String, BigDecimal> frac = new HashMap<>();
        rows(q(admin, "pub.count", fc2023, List.of("unit"), Map.of("counting", "fractional")))
                .forEach(r -> frac.put((String) r.get("unit"), num(r.get("value"))));
        assertClose(frac.get(g.c1u.toString()), new BigDecimal("2.9166666667"), "fractional C1");
        assertClose(frac.get(g.c2u.toString()), new BigDecimal("1.5"), "fractional C2");
        // citations per source, never summed: WOS 10+4+2, SCOPUS 12+5
        assertThat(single(admin, "cit.toWorks", fc2023, Map.of("citationSource", "WOS"))).isEqualByComparingTo("16");
        assertThat(single(admin, "cit.toWorks", fc2023, Map.of("citationSource", "SCOPUS"))).isEqualByComparingTo("17");
        assertThat(single(admin, "cit.toWorks", fc2023, Map.of("citationSource", "WOS_ALL"))).isEqualByComparingTo("17");
        assertClose(single(admin, "cit.perWork", fc2023, Map.of("citationSource", "WOS")), new BigDecimal("5.333333"), "perWork");
        assertThat(single(admin, "cit.hIndex.institution", fc2023, Map.of("citationSource", "WOS"))).isEqualByComparingTo("2");
        // citations received in 2024 (WOS yearly series): w1 6 + w2 4, regardless of publication year
        assertThat(single(admin, "cit.receivedInYear", filters(g.fc, 2024, 2024), Map.of("citationSource", "WOS")))
                .isEqualByComparingTo("10");
        admin.post("/api/v1/analytics/query", body("cit.receivedInYear", fc2023, List.of(), Map.of("citationSource", "SCOPUS")))
                .andExpect(status().isUnprocessableContent());
        // quartiles (SJR, journal articles only): Q1 w1, Q2 w2 (proxy), UNCLASSIFIED w4 ('q5'), NOT_IN_SOURCE w8, w9
        Map<String, BigDecimal> qd = new HashMap<>();
        rows(q(admin, "q.distribution", fc2023, List.of(), Map.of())).forEach(r -> qd.put((String) r.get("quartile"), num(r.get("value"))));
        assertThat(qd).containsEntry("Q1", BigDecimal.ONE).containsEntry("Q2", BigDecimal.ONE)
                .containsEntry("UNCLASSIFIED", BigDecimal.ONE).containsEntry("NOT_IN_SOURCE", new BigDecimal("2"))
                .containsEntry("NONE", BigDecimal.ZERO).containsEntry("Q3", BigDecimal.ZERO);
        assertClose(single(admin, "q.q1q2.share", fc2023, Map.of()), new BigDecimal("0.4"), "q1q2");
        assertClose(single(admin, "q.proxyYear.share", fc2023, Map.of()), new BigDecimal("0.333333"), "proxy share");
        assertThat(single(admin, "dq.unknownYear", filters(g.fc, null, null), Map.of())).isEqualByComparingTo("1");
        // E3 of c4: w3 + w4 (career, all years)
        assertThat(single(admin, "pub.count", Map.of("person", g.people.get("c4").toString()), Map.of("set", "E3")))
                .isEqualByComparingTo("2");
        // staff on 31 Dec 2025: c1, c2, c3, c4, c6 (c5 is administrative staff)
        assertThat(single(admin, "staff.academic", filters(g.fc, 2025, 2025), Map.of())).isEqualByComparingTo("5");
        Map<String, BigDecimal> byTitle = new HashMap<>();
        rows(q(admin, "staff.academic.byTitle", filters(g.fc, 2025, 2025), List.of(), Map.of()))
                .forEach(r -> byTitle.put((String) r.get("title"), num(r.get("value"))));
        assertThat(byTitle).containsEntry("core:professor", BigDecimal.ONE).containsEntry("core:associate_professor", new BigDecimal("2"))
                .containsEntry("NONE", new BigDecimal("2"));
        // pub.perStaff 2023: 6 works / 5 academic staff on 31 Dec 2023
        assertClose(single(admin, "pub.perStaff", fc2023, Map.of()), new BigDecimal("1.2"), "perStaff");
        // projects: started 2023 = pj1, pj2 (pj3 cancelled); active 2024 = pj1, pj2; active 2022 = pj4
        Map<String, Object> fc2024 = filters(g.fc, 2024, 2024);
        assertThat(single(admin, "prj.started", fc2023, Map.of())).isEqualByComparingTo("2");
        assertThat(single(admin, "prj.cancelled", fc2023, Map.of())).isEqualByComparingTo("1");
        assertThat(single(admin, "prj.active", fc2024, Map.of())).isEqualByComparingTo("2");
        assertThat(single(admin, "prj.active", filters(g.fc, 2022, 2022), Map.of())).isEqualByComparingTo("1");
        assertThat(single(admin, "prj.completed", filters(g.fc, 2022, 2022), Map.of())).isEqualByComparingTo("1");
        Map<String, BigDecimal> budget = new HashMap<>();
        rows(q(admin, "prj.budget.byCurrency", fc2023, List.of(), Map.of()))
                .forEach(r -> budget.put((String) r.get("currency"), num(r.get("value"))));
        assertThat(budget).hasSize(2);
        assertThat(budget.get("TRY")).isEqualByComparingTo("100000");
        assertThat(budget.get("EUR")).isEqualByComparingTo("50000");
        // shared patent granted 2024 counts once; application year 2022
        assertThat(single(admin, "ip.grants", fc2024, Map.of())).isEqualByComparingTo("1");
        assertThat(single(admin, "ip.applications", filters(g.fc, 2022, 2022), Map.of())).isEqualByComparingTo("1");
        // co-supervised doctorate: main 1, co 1; ongoing master at end of 2024
        assertThat(single(admin, "sup.graduated", fc2023, Map.of())).isEqualByComparingTo("1");
        assertThat(single(admin, "sup.graduated.co", fc2023, Map.of())).isEqualByComparingTo("1");
        assertThat(single(admin, "sup.ongoing", fc2024, Map.of())).isEqualByComparingTo("1");
        // teaching 2024-2025: autumn mean (6+3)/2 = 4.5, spring (4+6)/2 = 5, annual = 4.75 (never 9.5), summer 2
        Map<String, BigDecimal> load = new HashMap<>();
        rows(q(admin, "teach.weeklyLoad.mean", Map.of("unit", g.fc.toString(), "academicYear", "2024-2025"), List.of(), Map.of()))
                .forEach(r -> load.put((String) r.get("semester"), num(r.get("value"))));
        assertThat(load).containsEntry("core:fall", new BigDecimal("4.5")).containsEntry("core:spring", new BigDecimal("5"))
                .containsEntry("core:summer", new BigDecimal("2")).containsEntry("ANNUAL", new BigDecimal("4.75"));
        // group award: one record, two recipients in two departments
        assertThat(single(admin, "award.count", fc2024, Map.of())).isEqualByComparingTo("1");
        Map<String, BigDecimal> awardsByUnit = new HashMap<>();
        rows(q(admin, "award.count", fc2024, List.of("unit"), Map.of()))
                .forEach(r -> awardsByUnit.put((String) r.get("unit"), num(r.get("value"))));
        assertThat(awardsByUnit).containsEntry(g.c1u.toString(), BigDecimal.ONE).containsEntry(g.c2u.toString(), BigDecimal.ONE);
        // activities: 2024 = peer review event + ongoing editorial role; 2023 = editorial role only
        assertThat(single(admin, "act.total", fc2024, Map.of())).isEqualByComparingTo("2");
        assertThat(single(admin, "act.total", fc2023, Map.of())).isEqualByComparingTo("1");
        // open access 2023: known statuses w1 gold (open), w2 closed → 1/2
        assertClose(single(admin, "oa.share", fc2023, Map.of()), new BigDecimal("0.5"), "oa.share");
    }

    // ------------------------------------------------------------------ 2. engine vs independent oracle

    @Test
    @Order(2)
    void engineMatchesIndependentOracle() throws Exception {
        List<UUID> scopes = new ArrayList<>(List.of(g.fa, g.fb, g.fc, g.ins, g.a1, g.a2, g.b1, g.b2, g.c1u, g.i1));
        scopes.add(null);
        int[][] years = {{2020, 2020}, {2023, 2023}, {2018, 2025}, {2024, 2025}, {2017, 2017}};
        Random rnd = new Random(7);
        int checks = 0;
        for (UUID s : scopes) {
            for (int[] y : years) {
                Map<String, Object> f = filters(s, y[0], y[1]);
                String what = "scope " + s + " years " + y[0] + "-" + y[1];
                // publications: whole/fractional × E1/E2/E3
                for (String set : List.of("E1", "E2", "E3")) {
                    for (boolean fr : List.of(false, true)) {
                        assertClose(single(admin, "pub.count", f, Map.of("set", set, "counting", fr ? "fractional" : "whole")),
                                oracle.pubCount(s, y[0], y[1], set, fr), "pub.count " + set + " " + fr + " " + what);
                        checks++;
                    }
                }
                // citations per source
                String src = List.of("WOS", "SCOPUS", "OPENALEX", "WOS_ALL", "SCHOLAR").get(rnd.nextInt(5));
                assertThat(single(admin, "cit.toWorks", f, Map.of("citationSource", src)))
                        .as("cit.toWorks " + src + " " + what).isEqualByComparingTo(String.valueOf(oracle.citToWorks(s, y[0], y[1], src)));
                long cov = oracle.covered(s, y[0], y[1], src);
                BigDecimal pw = single(admin, "cit.perWork", f, Map.of("citationSource", src));
                if (cov == 0) {
                    assertThat(pw).as("perWork without coverage is null, never 0").isNull();
                } else {
                    assertClose(pw, BigDecimal.valueOf(oracle.citToWorks(s, y[0], y[1], src)).divide(BigDecimal.valueOf(cov), 6,
                            RoundingMode.HALF_UP), "cit.perWork " + src + " " + what);
                }
                assertThat(single(admin, "cit.hIndex.institution", f, Map.of("citationSource", src)))
                        .as("h " + src + " " + what).isEqualByComparingTo(String.valueOf(oracle.hIndex(s, y[0], y[1], src)));
                // quartile buckets
                Map<String, Long> expected = oracle.quartiles(s, y[0], y[1], "SJR");
                for (Map<String, Object> r : rows(q(admin, "q.distribution", f, List.of(), Map.of("quartileSource", "SJR")))) {
                    assertThat(num(r.get("value"))).as("q " + r.get("quartile") + " " + what)
                            .isEqualByComparingTo(String.valueOf(expected.getOrDefault((String) r.get("quartile"), 0L)));
                }
                long[] oa = oracle.openAccess(s, y[0], y[1]);
                BigDecimal oaShare = single(admin, "oa.share", f, Map.of());
                if (oa[1] == 0) {
                    assertThat(oaShare).isNull();
                } else {
                    assertClose(oaShare, BigDecimal.valueOf(oa[0]).divide(BigDecimal.valueOf(oa[1]), 6, RoundingMode.HALF_UP), "oa " + what);
                }
                checks += 5;
            }
            // staff, records (single years)
            for (int year : new int[]{2019, 2022, 2023, 2024, 2025}) {
                Map<String, Object> f = filters(s, year, year);
                String what = "scope " + s + " year " + year;
                assertThat(single(admin, "staff.academic", f, Map.of())).as("staff " + what)
                        .isEqualByComparingTo(String.valueOf(oracle.staffAcademic(s, year)));
                assertThat(single(admin, "prj.started", f, Map.of())).as("prj.started " + what)
                        .isEqualByComparingTo(String.valueOf(oracle.prjStarted(s, year)));
                assertThat(single(admin, "prj.active", f, Map.of())).as("prj.active " + what)
                        .isEqualByComparingTo(String.valueOf(oracle.prjActive(s, year)));
                assertThat(single(admin, "ip.grants", f, Map.of())).as("ip.grants " + what)
                        .isEqualByComparingTo(String.valueOf(oracle.ipGrants(s, year)));
                assertThat(single(admin, "sup.graduated", f, Map.of())).as("sup.graduated " + what)
                        .isEqualByComparingTo(String.valueOf(oracle.supGraduated(s, year, true)));
                assertThat(single(admin, "sup.graduated.co", f, Map.of())).as("sup.graduated.co " + what)
                        .isEqualByComparingTo(String.valueOf(oracle.supGraduated(s, year, false)));
                assertThat(single(admin, "award.count", f, Map.of())).as("award " + what)
                        .isEqualByComparingTo(String.valueOf(oracle.awards(s, year)));
                assertThat(single(admin, "act.total", f, Map.of())).as("act " + what)
                        .isEqualByComparingTo(String.valueOf(oracle.activities(s, year)));
                Map<String, BigDecimal> budget = new HashMap<>();
                rows(q(admin, "prj.budget.byCurrency", f, List.of(), Map.of()))
                        .forEach(r -> budget.put((String) r.get("currency"), num(r.get("value"))));
                Map<String, BigDecimal> expectedBudget = oracle.budget(s, year);
                assertThat(budget.keySet()).as("budget currencies " + what).isEqualTo(expectedBudget.keySet());
                expectedBudget.forEach((cur, v) -> assertThat(budget.get(cur)).as("budget " + cur + " " + what).isEqualByComparingTo(v));
                checks += 9;
            }
            // teaching per term
            for (String ay : List.of("2023-2024", "2024-2025")) {
                Map<String, Object> f = new HashMap<>();
                if (s != null) {
                    f.put("unit", s.toString());
                }
                f.put("academicYear", ay);
                Map<String, BigDecimal> load = new HashMap<>();
                rows(q(admin, "teach.weeklyLoad.mean", f, List.of(), Map.of())).forEach(r -> load.put((String) r.get("semester"), num(r.get("value"))));
                for (String sem : List.of("core:fall", "core:spring", "core:summer")) {
                    BigDecimal expected = oracle.teachingMean(s, ay, sem);
                    if (expected == null) {
                        assertThat(load).doesNotContainKey(sem);
                    } else {
                        assertThat(load.get(sem)).as("teaching " + ay + " " + sem + " scope " + s).isEqualByComparingTo(expected);
                    }
                }
                checks += 3;
            }
        }
        // unit breakdowns (whole and fractional) against the oracle
        for (UUID parent : List.of(g.fa, g.fb, g.fc, g.root)) {
            for (boolean fr : List.of(false, true)) {
                Map<String, BigDecimal> expected = oracle.pubByUnit(parent, 2018, 2025, fr);
                Map<String, BigDecimal> actual = new HashMap<>();
                rows(q(admin, "pub.byUnit", filters(parent, 2018, 2025), List.of(), Map.of("counting", fr ? "fractional" : "whole")))
                        .forEach(r -> actual.put((String) r.get("unit"), num(r.get("value"))));
                assertThat(actual.keySet()).as("buckets of " + parent).isEqualTo(expected.keySet());
                expected.forEach((k, v) -> assertClose(actual.get(k), v, "bucket " + k + " of " + parent + " fractional=" + fr));
                checks++;
            }
        }
        assertThat(checks).isGreaterThan(400);
    }

    // ------------------------------------------------------------------ 3. invariants (§6.2)

    @Test
    @Order(3)
    @SuppressWarnings("unchecked")
    void invariants() throws Exception {
        // (1) card == drill rows (counts) / == Σ rows (sums)
        for (UUID s : List.of(g.fa, g.fc, g.a1)) {
            Map<String, Object> f = filters(s, 2018, 2025);
            for (String metric : List.of("pub.count", "pub.count.indexed", "dq.unknownYear", "prj.started", "ip.grants",
                    "sup.graduated", "award.count", "act.total", "staff.academic")) {
                Map<String, Object> ff = metric.equals("dq.unknownYear") || metric.equals("staff.academic") ? filters(s, 2025, 2025) : f;
                if (metric.equals("dq.unknownYear")) {
                    ff = filters(s, null, null);
                }
                if (metric.equals("prj.active")) {
                    continue;
                }
                BigDecimal card = single(admin, metric, ff, Map.of());
                assertThat(drillTotal(admin, metric, ff, Map.of())).as("card == drill " + metric + " " + s)
                        .isEqualTo(card.longValueExact());
                assertThat(drillAll(admin, metric, ff, Map.of())).hasSize(card.intValueExact());
            }
            for (String set : List.of("E2", "E3")) {
                BigDecimal card = single(admin, "pub.count", f, Map.of("set", set));
                assertThat(drillTotal(admin, "pub.count", f, Map.of("set", set))).isEqualTo(card.longValueExact());
            }
            BigDecimal cit = single(admin, "cit.toWorks", f, Map.of("citationSource", "OPENALEX"));
            BigDecimal sum = drillAll(admin, "cit.toWorks", f, Map.of("citationSource", "OPENALEX")).stream()
                    .map(r -> r.get("citations") == null ? BigDecimal.ZERO : num(r.get("citations"))).reduce(BigDecimal.ZERO, BigDecimal::add);
            assertThat(sum).as("Σ drill citations == card").isEqualByComparingTo(cit);
            BigDecimal frac = single(admin, "pub.count", f, Map.of("counting", "fractional"));
            BigDecimal fracDrill = drillAll(admin, "pub.count", f, Map.of("counting", "fractional")).stream()
                    .map(r -> num(r.get("share"))).reduce(BigDecimal.ZERO, BigDecimal::add);
            assertClose(fracDrill, frac, "Σ drill shares == fractional card");
            List<Map<String, Object>> qRows = rows(q(admin, "q.distribution", f, List.of(), Map.of()));
            long qTotal = qRows.stream().mapToLong(r -> num(r.get("value")).longValue()).sum();
            assertThat(drillTotal(admin, "q.distribution", f, Map.of())).isEqualTo(qTotal);
        }
        // (2) fractional: children + DIRECT + UNASSIGNED == parent; (3) whole: parent = distinct works ≤ Σ children
        for (UUID parent : List.of(g.fa, g.fb, g.fc, g.root)) {
            Map<String, Object> f = filters(parent, 2018, 2025);
            BigDecimal parentFrac = single(admin, "pub.count", f, Map.of("counting", "fractional"));
            BigDecimal childFrac = rows(q(admin, "pub.byUnit", f, List.of(), Map.of("counting", "fractional"))).stream()
                    .map(r -> num(r.get("value"))).reduce(BigDecimal.ZERO, BigDecimal::add);
            assertClose(childFrac, parentFrac, "fractional additivity at " + parent);
            BigDecimal parentWhole = single(admin, "pub.count", f, Map.of());
            BigDecimal childWhole = rows(q(admin, "pub.byUnit", f, List.of(), Map.of())).stream()
                    .map(r -> num(r.get("value"))).reduce(BigDecimal.ZERO, BigDecimal::add);
            assertThat(parentWhole).isLessThanOrEqualTo(childWhole);
            assertThat(drillTotal(admin, "pub.count", f, Map.of())).isEqualTo(parentWhole.longValueExact());
        }
        // (5) irrelevant filter/option does not change the result
        Map<String, Object> f = filters(g.fa, 2018, 2025);
        BigDecimal base = single(admin, "pub.count", f, Map.of());
        for (String src : List.of("SCOPUS", "OPENALEX", "WOS_ALL")) {
            assertThat(single(admin, "pub.count", f, Map.of("citationSource", src))).isEqualByComparingTo(base);
        }
        assertThat(single(admin, "pub.count", f, Map.of("quartileSource", "JCR"))).isEqualByComparingTo(base);
        assertThat(single(admin, "prj.started", filters(g.fa, 2023, 2023), Map.of("citationSource", "SCOPUS")))
                .isEqualByComparingTo(single(admin, "prj.started", filters(g.fa, 2023, 2023), Map.of()));
        // (6) money never summed across currencies: one row per currency, each equal to the per-currency oracle
        for (int year = 2018; year <= 2025; year++) {
            List<Map<String, Object>> b = rows(q(admin, "prj.budget.byCurrency", filters(null, year, year), List.of(), Map.of()));
            assertThat(b.stream().map(r -> r.get("currency")).distinct().count()).isEqualTo(b.size());
            assertThat(b).allSatisfy(r -> assertThat(r.get("currency")).isNotNull());
        }
        // (7) citation sources never summed: comparison returns one row per source, no total row
        List<Map<String, Object>> cmp = rows(q(admin, "cit.sourceComparison", filters(null, 2018, 2025), List.of(), Map.of()));
        assertThat(cmp).allSatisfy(r -> assertThat(r.get("source")).isNotNull());
        assertThat(cmp.stream().map(r -> r.get("source")).distinct().count()).isEqualTo(cmp.size());
        for (Map<String, Object> r : cmp) {
            assertThat(num(r.get("value"))).as("source " + r.get("source"))
                    .isEqualByComparingTo(String.valueOf(oracle.citToWorks(null, 2018, 2025, (String) r.get("source"))));
        }
        // scope narrowing: a client filter can narrow but never widen the scope (admin sees FA; dean A cannot ask for root)
        assertThat(single(admin, "pub.count", filters(g.a1, 2018, 2025), Map.of()))
                .isLessThanOrEqualTo(single(admin, "pub.count", filters(g.fa, 2018, 2025), Map.of()));
    }

    // ------------------------------------------------------------------ 4. roles, scope isolation, S2, S3, public

    @Test
    @Order(4)
    @SuppressWarnings("unchecked")
    void roleMatrixScopeAndPrivacy() throws Exception {
        Map<String, Object> fa = filters(g.fa, 2018, 2025);
        Map<String, Object> fb = filters(g.fb, 2018, 2025);
        // rector: institution-wide; L11: without an MFA-verified session only the aggregate level (T), no named drill
        Map<String, Object> rr = q(rector, "pub.count", filters(null, 2018, 2025), List.of(), Map.of());
        assertThat(((Map<String, Object>) rr.get("meta")).get("level")).isEqualTo("T");
        assertThat(num(rows(rr).getFirst().get("value"))).isEqualByComparingTo(oracle.pubCount(null, 2018, 2025, "E1", false));
        assertThat(json(rector.post("/api/v1/analytics/drill", body("pub.count", fb, List.of(), Map.of()))
                .andExpect(status().isOk())).get("level")).isEqualTo("UNIT");
        assertThat(json(dean.post("/api/v1/analytics/drill", body("pub.count", fa, List.of(), Map.of()))
                .andExpect(status().isOk())).get("level")).isEqualTo("UNIT");
        dean.post("/api/v1/analytics/query", body("prj.budget.byCurrency", fa, List.of(), Map.of())).andExpect(status().isForbidden());

        // dean A: without a unit filter the scope is faculty A only
        assertThat(single(dean, "pub.count", filters(null, 2018, 2025), Map.of()))
                .isEqualByComparingTo(oracle.pubCount(g.fa, 2018, 2025, "E1", false));
        assertThat(single(dean, "staff.academic", filters(null, 2025, 2025), Map.of()))
                .isEqualByComparingTo(String.valueOf(oracle.staffAcademic(g.fa, 2025)));
        // K21: S0 unit-level comparison of faculty B is allowed …
        Map<String, Object> cmp = q(dean, "pub.count", fb, List.of("unit"), Map.of());
        assertThat(((Map<String, Object>) cmp.get("meta")).get("outOfScope")).isEqualTo(true);
        assertThat(((Map<String, Object>) cmp.get("meta")).get("level")).isEqualTo("T");
        // … but no detail rows, no S1 data, no person breakdown, no person filter of faculty B
        dean.post("/api/v1/analytics/drill", body("pub.count", fb, List.of(), Map.of())).andExpect(status().isForbidden());
        dean.post("/api/v1/analytics/query", body("prj.budget.byCurrency", fb, List.of(), Map.of())).andExpect(status().isForbidden());
        dean.post("/api/v1/analytics/query", body("teach.weeklyLoad.mean", Map.of("unit", g.fb.toString()), List.of(), Map.of()))
                .andExpect(status().isForbidden());
        dean.post("/api/v1/analytics/query", body("pub.byResearcher", fb, List.of(), Map.of())).andExpect(status().isForbidden());
        // a person filter is named-level data (L11: MFA-verified session); own scope only — applied inside faculty A
        dean.post("/api/v1/analytics/query", body("pub.count", Map.of("person", g.randomPeople.getFirst().toString()), List.of(), Map.of()))
                .andExpect(status().isForbidden());
        deanMfa.post("/api/v1/analytics/query", body("pub.count", Map.of("person", g.randomPeople.getFirst().toString()), List.of(), Map.of()))
                .andExpect(status().isOk());
        dean.post("/api/v1/analytics/export", body("pub.count", fb, List.of(), Map.of())).andExpect(status().isForbidden());
        // the dean's own faculty: named detail and S1 allowed (MFA-verified session, L11)
        deanMfa.post("/api/v1/analytics/drill", body("pub.count", fa, List.of(), Map.of())).andExpect(status().isOk());
        deanMfa.post("/api/v1/analytics/query", body("prj.budget.byCurrency", fa, List.of(), Map.of())).andExpect(status().isOk());
        deanMfa.post("/api/v1/analytics/drill", body("pub.count", fb, List.of(), Map.of())).andExpect(status().isForbidden());
        // dean A gets nothing of faculty B in named rows: every drill row of FA belongs to FA
        String drillJson = deanMfa.post("/api/v1/analytics/drill", body("pub.count", Map.of(), List.of(), Map.of("set", "E1")))
                .andReturn().getResponse().getContentAsString();
        for (String key : g.works.keySet()) {
            if (key.startsWith("w")) {
                assertThat(drillJson).doesNotContain(g.works.get(key).toString());
            }
        }
        // S2 needs an MFA-verified session (stats.class.s2 is privileged)
        dean.post("/api/v1/analytics/query", body("staff.gender", Map.of(), List.of(), Map.of())).andExpect(status().isForbidden());

        // department head A1: scope A1, S1 yes, S2 no, out-of-scope S0 comparison yes
        assertThat(single(head, "pub.count", filters(null, 2018, 2025), Map.of()))
                .isEqualByComparingTo(oracle.pubCount(g.a1, 2018, 2025, "E1", false));
        head.post("/api/v1/analytics/query", body("staff.gender", Map.of(), List.of(), Map.of())).andExpect(status().isForbidden());
        head.post("/api/v1/analytics/query", body("pub.count", filters(g.fa, 2020, 2020), List.of(), Map.of())).andExpect(status().isOk());
        head.post("/api/v1/analytics/drill", body("pub.count", filters(g.fa, 2020, 2020), List.of(), Map.of()))
                .andExpect(status().isForbidden());

        // researcher: no statistics role → only own statistics
        researcher.post("/api/v1/analytics/query", body("pub.count", Map.of(), List.of(), Map.of())).andExpect(status().isForbidden());
        List<Object> rDash = Json.read(researcher.get("/api/v1/analytics/dashboards").andReturn().getResponse().getContentAsString(), List.class);
        assertThat(rDash).isEmpty();
        Map<String, Object> mine = json(researcher.get("/api/v1/me/stats").andExpect(status().isOk()));
        assertThat(mine.get("set")).isEqualTo("E3");
        // anonymous: 401 on the analytics API, 200 on public statistics
        mvc.perform(MockMvcRequestBuilders.post("/api/v1/analytics/query").contentType("application/json")
                .content(Json.write(body("pub.count", Map.of(), List.of(), Map.of())))).andExpect(status().is4xxClientError());
        ResultActions pub = mvc.perform(MockMvcRequestBuilders.get("/api/v1/public/stats")).andExpect(status().isOk());
        assertThat(pub.andReturn().getResponse().getHeader("Cache-Control")).contains("max-age");
        Map<String, Object> publicStats = Json.read(pub.andReturn().getResponse().getContentAsString(), Map.class);
        Map<String, Object> counters = (Map<String, Object>) publicStats.get("counters");
        BigDecimal publicWorks = oracle.works(null, null, null, "E3", false, true, p -> true).values().stream()
                .reduce(BigDecimal.ZERO, BigDecimal::add);
        assertThat(num(counters.get("publications"))).as("public counts only public + approved works").isEqualByComparingTo(publicWorks);
        assertThat(num(counters.get("publications"))).isLessThan(oracle.pubCount(null, null, null, "E3", false));

        // dashboards derived from the matrix
        List<Map<String, Object>> deanDash = Json.read(dean.get("/api/v1/analytics/dashboards").andReturn().getResponse().getContentAsString(), List.class);
        // L11: without MFA, dashboards made only of S1 / named content (P12, P17, P19) are not offered
        assertThat(deanDash.stream().map(d -> d.get("id"))).contains("P01", "P02", "P07", "P08", "P15", "P20")
                .doesNotContain("P12", "P17", "P19");
        List<Map<String, Object>> deanMfaDash = Json.read(deanMfa.get("/api/v1/analytics/dashboards").andReturn().getResponse()
                .getContentAsString(), List.class);
        assertThat(deanMfaDash.stream().map(d -> d.get("id"))).contains("P01", "P02", "P07", "P08", "P12", "P15", "P17", "P19", "P20");
        Map<String, Object> deanP07 = deanDash.stream().filter(d -> "P07".equals(d.get("id"))).findFirst().orElseThrow();
        assertThat(String.valueOf(deanP07.get("metrics"))).doesNotContain("staff.gender"); // no MFA → no S2
        List<Map<String, Object>> headDash = Json.read(head.get("/api/v1/analytics/dashboards").andReturn().getResponse().getContentAsString(), List.class);
        Map<String, Object> headP07 = headDash.stream().filter(d -> "P07".equals(d.get("id"))).findFirst().orElseThrow();
        assertThat(String.valueOf(headP07.get("metrics"))).doesNotContain("staff.gender").contains("staff.academic");

        // rector with MFA: S2 aggregated, n < k suppressed, never recoverable from a single complement
        rector.enableMfa();
        List<Map<String, Object>> deanAfter = Json.read(rector.get("/api/v1/analytics/dashboards").andReturn().getResponse()
                .getContentAsString(), List.class);
        assertThat(String.valueOf(deanAfter.stream().filter(d -> "P07".equals(d.get("id"))).findFirst().orElseThrow().get("metrics")))
                .contains("staff.gender");
        for (List<String> dims : List.of(List.<String>of(), List.of("unit"), List.of("unit", "title"))) {
            Map<String, Object> gender = q(rector, "staff.gender", filters(null, 2025, 2025), dims, Map.of());
            List<Map<String, Object>> cells = rows(gender);
            assertThat(cells).allSatisfy(c -> {
                assertThat(c).doesNotContainKey("person");
                if (Boolean.TRUE.equals(c.get("suppressed"))) {
                    assertThat(c.get("value")).isNull();
                } else {
                    assertThat(num(c.get("value"))).isGreaterThanOrEqualTo(new BigDecimal(10));
                }
            });
            List<String> all = new ArrayList<>(dims);
            all.add("gender");
            for (String free : all) {
                Map<List<Object>, List<Map<String, Object>>> lines = new LinkedHashMap<>();
                for (Map<String, Object> c : cells) {
                    List<Object> k = new ArrayList<>();
                    all.stream().filter(d -> !d.equals(free)).forEach(d -> k.add(c.get(d)));
                    lines.computeIfAbsent(k, x -> new ArrayList<>()).add(c);
                }
                for (List<Map<String, Object>> line : lines.values()) {
                    long hidden = line.stream().filter(c -> Boolean.TRUE.equals(c.get("suppressed"))).count();
                    assertThat(hidden).as("a line never has exactly one suppressed cell (" + free + ")")
                            .isNotEqualTo(line.size() > 1 ? 1L : -1L);
                }
            }
        }
        // faculty C has 3 F + 2 M academics: everything below k=10 is hidden
        assertThat(rows(q(rector, "staff.gender", filters(g.fc, 2025, 2025), List.of(), Map.of())))
                .allSatisfy(c -> assertThat(c.get("value")).isNull());
        rector.post("/api/v1/analytics/drill", body("staff.gender", Map.of(), List.of(), Map.of())).andExpect(status().isForbidden());
        rector.post("/api/v1/analytics/query", body("staff.gender", Map.of(), List.of("person"), Map.of()))
                .andExpect(status().is4xxClientError());

        // S3: RDL Newton — the person sees their score, managers only an anonymous distribution
        admin.post("/api/v1/admin/analytics/newton/recompute", Map.of()).andExpect(status().isOk());
        Map<String, Object> own = json(researcher.get("/api/v1/me/stats").andExpect(status().isOk()));
        assertThat(own.get("newton")).isNotNull();
        assertThat(String.valueOf(own.get("newton"))).contains("score");
        String dist = rector.get("/api/v1/analytics/newton/distribution").andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
        String deanDist = dean.get("/api/v1/analytics/newton/distribution").andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
        dean.get("/api/v1/analytics/newton/distribution?unit=" + g.fb).andExpect(status().isForbidden());
        for (String d : List.of(dist, deanDist)) {
            assertThat(d).doesNotContain("\"score\"").doesNotContain("person").doesNotContain("percentile").doesNotContain("category");
            for (UUID p : g.people.values()) {
                assertThat(d).doesNotContain(p.toString());
            }
            Map<String, Object> m = Json.read(d, Map.class);
            if (Boolean.FALSE.equals(m.get("suppressed"))) {
                for (Map<String, Object> b : (List<Map<String, Object>>) m.get("histogram")) {
                    assertThat(((Number) b.get("count")).intValue()).isGreaterThanOrEqualTo(5);
                }
            }
        }
        // the dean never sees another person's position/score via any manager endpoint
        String deanMetrics = dean.get("/api/v1/analytics/metrics").andReturn().getResponse().getContentAsString();
        assertThat(deanMetrics).doesNotContain("newton");
    }

    // ------------------------------------------------------------------ 5. projection events and reconciliation

    @Test
    @Order(5)
    void eventsProjectAndReconciliationRepairs() throws Exception {
        UUID c3 = g.people.get("c3");
        admin.post("/api/v1/admin/people/" + c3 + "/titles", Map.of("titleCode", "core:associate_professor",
                "conferredOn", "2025-01-01")).andExpect(status().isOk());
        String title = null;
        for (int i = 0; i < 100 && !"core:associate_professor".equals(title); i++) {
            List<String> t = jdbc.queryForList("SELECT title_code FROM f_person_period WHERE person_id = ? AND year = 2025", String.class, c3);
            title = t.isEmpty() ? null : t.getFirst();
            if (!"core:associate_professor".equals(title)) {
                Thread.sleep(100);
            }
        }
        assertThat(title).as("PersonChanged event re-projected the person").isEqualTo("core:associate_professor");

        var clean = maintenance.reconcile(false);
        assertThat(clean.totalDrift()).as("live facts equal a fresh recomputation: " + clean.drift()).isZero();
        jdbc.update("UPDATE f_work SET year = 1901 WHERE work_id = ?", g.works.get("w1"));
        jdbc.update("DELETE FROM f_work_citation WHERE work_id = ?", g.works.get("w2"));
        var drift = maintenance.reconcile(true);
        assertThat(drift.totalDrift()).isPositive();
        assertThat(drift.repaired()).isGreaterThanOrEqualTo(2);
        assertThat(maintenance.reconcile(false).totalDrift()).isZero();
        assertThat(single(admin, "pub.count", filters(g.fc, 2023, 2023), Map.of())).isEqualByComparingTo("6");
    }

    // ------------------------------------------------------------------ 6. frozen period

    @Test
    @Order(6)
    void frozenPeriodIsStableAfterLiveChanges() throws Exception {
        String code = "golden-" + tag;
        admin.post("/api/v1/admin/analytics/periods", Map.of("code", code, "name", Map.of("tr", "Altın 2023", "en", "Golden 2023"),
                "yearFrom", 2023, "yearTo", 2023, "reason", "test")).andExpect(status().isOk());
        Map<String, Object> f = filters(g.fc, 2023, 2023);
        assertThat(single(admin, "pub.count", f, Map.of("period", code))).isEqualByComparingTo("6");
        // a late addition to faculty C in 2023
        g.work("late", 2023, null, "core:article", 1, List.<Object[]>of(GoldenDataset.au(g.people.get("c2"), true)), "MANUAL",
                "PUBLIC", "UNKNOWN", false, null, "en", null, null, List.of(), "Late Journal");
        maintenance.rebuildAll();
        assertThat(single(admin, "pub.count", f, Map.of())).isEqualByComparingTo("7");
        assertThat(single(admin, "pub.count", f, Map.of("period", code))).as("frozen value unchanged").isEqualByComparingTo("6");
        assertThat(single(admin, "staff.academic", filters(g.fc, 2023, 2023), Map.of("period", code))).isEqualByComparingTo("5");
        // unfreezing needs a reason and is audited
        admin.post("/api/v1/admin/analytics/periods/" + code + "/unfreeze", Map.of("reason", "")).andExpect(status().is4xxClientError());
        admin.post("/api/v1/admin/analytics/periods/" + code + "/unfreeze", Map.of("reason", "correction")).andExpect(status().isOk());
        admin.post("/api/v1/analytics/query", body("pub.count", f, List.of(), Map.of("period", code))).andExpect(status().isConflict());
        Integer audits = jdbc.queryForObject("SELECT count(*) FROM audit_event WHERE action IN ('stats.period.freeze', 'stats.period.unfreeze')",
                Integer.class);
        assertThat(audits).isGreaterThanOrEqualTo(2);
        // freezing is privileged: a dean cannot freeze
        dean.post("/api/v1/admin/analytics/periods", Map.of("code", "x-" + tag, "name", Map.of("tr", "x"), "reason", "x"))
                .andExpect(status().isForbidden());
    }

    // ------------------------------------------------------------------ 7. export, catalogue, metadata, Newton weights

    @Test
    @Order(7)
    void exportCatalogueMetadataAndNewtonWeights() throws Exception {
        var xlsx = admin.post("/api/v1/analytics/export", body("pub.count", filters(g.fc, 2023, 2023), List.of("unit"),
                Map.of("format", "xlsx", "includeRows", true))).andExpect(status().isOk()).andReturn().getResponse();
        assertThat(xlsx.getContentType()).contains("spreadsheetml");
        assertThat(xlsx.getContentAsByteArray()[0]).isEqualTo((byte) 'P'); // zip
        String sheets = new String(unzip(xlsx.getContentAsByteArray(), "xl/workbook.xml"), java.nio.charset.StandardCharsets.UTF_8);
        assertThat(sheets).contains("Data").contains("Detail").contains("Definitions &amp; filters");
        var csv = admin.post("/api/v1/analytics/export", body("pub.count", filters(g.fc, 2023, 2023), List.of(), Map.of("format", "csv")))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
        assertThat(csv).contains("Exported by " + TestClient.ADMIN_EMAIL).contains("metric=pub.count");
        Integer exports = jdbc.queryForObject("SELECT count(*) FROM audit_event WHERE action = 'stats.export'", Integer.class);
        assertThat(exports).isGreaterThanOrEqualTo(2);
        // dean without stats.export.named cannot export named rows? (dean has it) — department head has export but not … named export
        headMfa.post("/api/v1/analytics/export", body("pub.count", Map.of(), List.of(), Map.of("includeRows", true)))
                .andExpect(status().isOk());

        // catalogue: labels in the requested locale, S2 hidden for callers without S2
        String en = admin.get("/api/v1/analytics/metrics?locale=en").andReturn().getResponse().getContentAsString();
        assertThat(en).contains("Number of publications").doesNotContain("staff.gender");
        String az = admin.get("/api/v1/analytics/metrics?locale=az").andReturn().getResponse().getContentAsString();
        assertThat(az).contains("Nəşrlərin sayı");

        // metadata is editable (labels, k ≥ 5) but never a formula
        Map<String, Object> meta = json(admin.get("/api/v1/admin/analytics/metrics/pub.count/meta").andExpect(status().isOk()));
        Map<String, Object> upd = new HashMap<>();
        upd.put("labels", Map.of("tr", "Yayın sayısı (düzenlendi)", "en", "Publications (edited)", "az", "Nəşrlər"));
        upd.put("kThreshold", 4);
        upd.put("version", meta.get("version"));
        admin.put("/api/v1/admin/analytics/metrics/pub.count/meta", upd).andExpect(status().is4xxClientError());
        upd.put("kThreshold", 12);
        admin.put("/api/v1/admin/analytics/metrics/pub.count/meta", upd).andExpect(status().isOk());
        assertThat(admin.get("/api/v1/analytics/metrics?locale=en").andReturn().getResponse().getContentAsString())
                .contains("Publications (edited)");

        // Newton weights must sum to 1 before publication
        Map<String, Object> bad = Map.of("weights", Map.of("education", 0.3, "publication", 0.3, "project", 0.2, "invention", 0.1,
                "reputation", 0.2), "thresholds", Map.of("education", 10, "publication", 25, "project", 10, "invention", 3,
                "reputation", 20), "normalization", "LINEAR", "windowYears", 5);
        String badId = (String) json(admin.post("/api/v1/admin/analytics/newton/configs", bad).andExpect(status().isOk())).get("id");
        admin.post("/api/v1/admin/analytics/newton/configs/" + badId + "/publish", Map.of())
                .andExpect(status().isUnprocessableContent());
    }

    private static byte[] unzip(byte[] zip, String name) throws Exception {
        try (var in = new java.util.zip.ZipInputStream(new java.io.ByteArrayInputStream(zip))) {
            java.util.zip.ZipEntry e;
            while ((e = in.getNextEntry()) != null) {
                if (e.getName().equals(name)) {
                    return in.readAllBytes();
                }
            }
        }
        throw new IllegalStateException(name);
    }
}
