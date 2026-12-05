package net.rdlultra.analytics;

import net.rdlultra.Fixtures;
import net.rdlultra.IntegrationTest;
import net.rdlultra.TestClient;
import net.rdlultra.shared.json.Json;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.MockMvc;

import java.time.LocalDate;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static net.rdlultra.TestClient.json;
import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * Permission tests generated from the dashboard × role matrix (istatistik-roller-panolar.md §4.2, §8): for every
 * role with dashboards and every dashboard P01–P20 the API must show it (level A = named, T = aggregate only) or
 * hide it, and the query engine must refuse metrics of hidden dashboards and reduce drills to the unit breakdown
 * where the role only has the aggregate level. The matrix below is copied verbatim from the specification.
 */
@IntegrationTest
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class DashboardMatrixTest {

    /** Spec §4.2, columns: Rektör R.Yrd Dekan D.Yrd Böl.Bşk ABD Merkez Kalite Arş.K TTO Ulus. Kütüp. VeriS. Sis.Y Arş. Ziy. */
    static final String MATRIX = """
            | P01 Genel bakış | A | A | A | A | A | A | T | T | T | — | — | — | — | A | — | P |
            | P02 Yayınlar | A | A | A | A | A | A | A | T | A | — | — | A | — | A | K | P |
            | P03 Atıf ve etki | A | A | A | A | A | A | A | T | A | — | — | A | — | A | K | P |
            | P04 Kalite (çeyreklik, indeks) | A | A | A | A | A | A | A | T | A | — | — | A | — | A | K | P |
            | P05 Açık bilim | A | A | A | A | A | A | T | T | A | — | — | A | — | A | K | P |
            | P06 İş birliği | A | A | A | A | A | A | A | T | A | T | A | — | — | A | K | P |
            | P07 Kadro | A + S2:T | A + S2:T | A + S2:T | A | A | A | — | T + S2:T | — | — | — | — | — | A | — | P (yalnız toplam) |
            | P08 Projeler ve fonlar | A | A | A | A (bütçe yok) | A | A (bütçe yok) | A | T | A | A (sanayi) | A (uluslararası) | — | — | A | K | P (bütçe yok) |
            | P09 Fikri mülkiyet | A | A | A | A (tescilli) | A (tescilli) | A (tescilli) | T | T | T | A (tümü) | — | — | — | A | K | P (tescilli) |
            | P10 Bilimsel faaliyetler | A | A | A | A | A | A | A | T | A | — | A (hareketlilik) | — | — | A | K | — |
            | P11 Ödüller | A | A | A | A | A | A | A | T | A | — | — | — | — | A | K | P |
            | P12 Ders yükü | A | A (eğitim portföyü) | A | A | A | A | — | T | — | — | — | — | — | A | K | — |
            | P13 Tez danışmanlığı | A | A | A | A | A | A | — | T | T | — | — | — | — | A | K | P (sayılar) |
            | P14 Sürdürülebilirlik (SDG) | A | A | A | A | A | A | A | T | A | — | — | — | — | A | K | P |
            | P15 Birim karşılaştırma | A (tüm birimler) | A | §4.3 | §4.3 | §4.3 | — | — | T | T | — | — | — | — | A | — | — |
            | P16 Resmî göstergeler | A | A (kalite portföyü) | T (kendi birimi) | — | — | — | — | A | T | — | — | — | — | A | — | — |
            | P17 Veri kalitesi | A | A | A | A | A | A | A | A | A | — | — | A (yayın) | A | A | K | — |
            | P18 Performans dağılımı | T | T | T | T | T | T | — | T | T | — | — | — | — | — | K (konum) | — |
            | P19 Araştırmacı tablosu | A | A | A | A | A | A | A (üyeler) | — | A | — | — | — | — | A | — | — |
            | P20 Hedef izleme | A (tanımla) | A | A (kendi hedefleri) | T | T | — | — | A | T | — | — | — | — | A | — | — |
            """;

    /** Role code per matrix column (researcher K and visitor P are served by /me/stats and /public/stats). */
    static final List<String> COLUMNS = java.util.Arrays.asList("REKTOR", "REKTOR_YRD", "BIRIM_YONETICISI", "BIRIM_YONETICI_YRD", "BOLUM_BASKANI",
            "ABD_BASKANI", "MERKEZ_MUDURU", "KALITE_KOORD", "ARASTIRMA_KOORD", "TTO", "ULUSLARARASI_OFIS", "KUTUPHANE",
            "VERI_SORUMLUSU", "SISTEM_YONETICISI", null, null);

    @Autowired
    MockMvc mvc;
    @Autowired
    JdbcTemplate jdbc;

    TestClient admin;
    final Map<String, TestClient> clients = new LinkedHashMap<>();
    final Map<String, Map<String, String>> expected = new LinkedHashMap<>();

    @BeforeAll
    void setUp() throws Exception {
        admin = TestClient.admin(mvc);
        String root = Fixtures.rootUnit(admin);
        String unit = Fixtures.unit(admin, "core:faculty", root, "Matris " + Fixtures.uniq());
        for (String line : MATRIX.strip().split("\n")) {
            String[] cells = line.strip().split("\\|");
            String dashboard = cells[1].strip().substring(0, 3);
            for (int i = 0; i < COLUMNS.size(); i++) {
                String role = COLUMNS.get(i);
                if (role == null) {
                    continue;
                }
                String cell = cells[i + 2].strip();
                String level = cell.startsWith("§4.3") ? "A" : cell.startsWith("A") ? "A" : cell.startsWith("T") ? "T" : "-";
                expected.computeIfAbsent(role, k -> new LinkedHashMap<>()).put(dashboard, level);
            }
        }
        for (String role : expected.keySet()) {
            if ("SISTEM_YONETICISI".equals(role)) {
                clients.put(role, admin);
                continue;
            }
            String email = "matrix-" + role.toLowerCase() + "-" + Fixtures.uniq() + "@example.edu";
            Map<String, Object> p = Fixtures.person(admin, "Matris", role, unit, "core:administrative_staff", Map.of());
            TestClient c = Fixtures.account(mvc, jdbc, admin, (String) p.get("id"), email);
            UUID user = jdbc.queryForObject("SELECT id FROM user_account WHERE lower(email) = lower(?)", UUID.class, email);
            Map<String, Object> a = new HashMap<>();
            a.put("userId", user.toString());
            a.put("roleCode", role);
            a.put("validFrom", LocalDate.now(java.time.ZoneOffset.UTC).minusDays(1).toString());
            a.put("reason", "matrix test");
            admin.post("/api/v1/admin/access/assignments", a).andExpect(status().isCreated());
            c.enableMfa(); // L11: the named level needs an MFA-verified session
            clients.put(role, c);
        }
    }

    @Test
    @SuppressWarnings("unchecked")
    void dashboardsFollowTheMatrixForEveryRole() throws Exception {
        int checks = 0;
        for (var e : expected.entrySet()) {
            List<Map<String, Object>> dash = (List<Map<String, Object>>) (List<?>) Json.read(clients.get(e.getKey())
                    .get("/api/v1/analytics/dashboards").andExpect(status().isOk()).andReturn().getResponse().getContentAsString(), List.class);
            Map<String, String> actual = new HashMap<>();
            dash.forEach(d -> actual.put((String) d.get("id"), (String) d.get("level")));
            for (var d : e.getValue().entrySet()) {
                String what = e.getKey() + " × " + d.getKey();
                if ("-".equals(d.getValue())) {
                    assertThat(actual).as(what + " hidden").doesNotContainKey(d.getKey());
                } else {
                    assertThat(actual).as(what + " visible").containsKey(d.getKey());
                    assertThat(actual.get(d.getKey())).as(what + " level").isEqualTo(d.getValue());
                }
                checks++;
            }
        }
        assertThat(checks).isEqualTo(14 * 20);
    }

    private static Map<String, Object> body(String metric) {
        Map<String, Object> b = new HashMap<>();
        b.put("metric", metric);
        b.put("filters", Map.of());
        b.put("groupBy", List.of());
        b.put("options", Map.of());
        return b;
    }

    @Test
    void engineEnforcesDashboardAtoms() throws Exception {
        // TTO: IP and industry projects, no publications (P02 hidden) and no staff (P07 hidden)
        TestClient tto = clients.get("TTO");
        tto.post("/api/v1/analytics/query", body("pub.count")).andExpect(status().isForbidden());
        tto.post("/api/v1/analytics/query", body("staff.academic")).andExpect(status().isForbidden());
        tto.post("/api/v1/analytics/query", body("ip.applications")).andExpect(status().isOk());
        assertThat(json(tto.post("/api/v1/analytics/drill", body("ip.grants")).andExpect(status().isOk())).get("level")).isEqualTo("NAMED");
        // library: open science and publications named, no projects
        TestClient lib = clients.get("KUTUPHANE");
        lib.post("/api/v1/analytics/query", body("prj.active")).andExpect(status().isForbidden());
        assertThat(json(lib.post("/api/v1/analytics/drill", body("pub.count")).andExpect(status().isOk())).get("level")).isEqualTo("NAMED");
        // quality coordinator: aggregate everywhere except official indicators and data quality
        TestClient quality = clients.get("KALITE_KOORD");
        assertThat(json(quality.post("/api/v1/analytics/drill", body("pub.count")).andExpect(status().isOk())).get("level")).isEqualTo("UNIT");
        assertThat(json(quality.post("/api/v1/analytics/drill", body("dq.unknownYear")).andExpect(status().isOk())).get("level"))
                .isEqualTo("NAMED");
        quality.post("/api/v1/analytics/query", Map.of("metric", "pub.byResearcher", "filters", Map.of(), "groupBy", List.of(),
                "options", Map.of())).andExpect(status().isForbidden());
        // data steward: data quality only
        TestClient steward = clients.get("VERI_SORUMLUSU");
        steward.post("/api/v1/analytics/query", body("pub.count")).andExpect(status().isForbidden());
        steward.post("/api/v1/analytics/query", body("dq.pendingInbox")).andExpect(status().isOk());
        // international office: collaboration named, no staff or teaching
        TestClient intl = clients.get("ULUSLARARASI_OFIS");
        intl.post("/api/v1/analytics/query", body("collab.international.share")).andExpect(status().isOk());
        intl.post("/api/v1/analytics/query", body("staff.academic")).andExpect(status().isForbidden());
        // P18 anonymous distribution: not for the system administrator (matrix "—")
        admin.get("/api/v1/analytics/newton/distribution").andExpect(status().isForbidden());
        clients.get("ARASTIRMA_KOORD").get("/api/v1/analytics/newton/distribution").andExpect(status().isOk());
        // periods list: stats.view or stats.period.freeze
        quality.get("/api/v1/analytics/periods").andExpect(status().isOk());
    }

    @Test
    void existingRolesReceiveTheAtomsOnceInsertOnly() {
        // the upgrade step ran once and is recorded; system roles carry their matrix atoms
        assertThat(jdbc.queryForObject("SELECT count(*) FROM access_seed_step WHERE code = 'dashboard-atoms-v1'", Integer.class)).isEqualTo(1);
        List<String> tto = List.of(jdbc.queryForObject("SELECT array_to_string(permissions, ',') FROM role WHERE code = 'TTO'",
                String.class).split(","));
        assertThat(tto).contains("stats.dashboard.p09.view", "stats.dashboard.p09.named", "stats.dashboard.p06.view")
                .doesNotContain("stats.dashboard.p06.named", "stats.dashboard.p02.view");
        List<String> admin = List.of(jdbc.queryForObject("SELECT array_to_string(permissions, ',') FROM role WHERE code = 'SISTEM_YONETICISI'",
                String.class).split(","));
        assertThat(admin).doesNotContain("stats.dashboard.p18.view", "stats.class.s2");
    }
}
