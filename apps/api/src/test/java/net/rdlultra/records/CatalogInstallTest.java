package net.rdlultra.records;

import net.rdlultra.IntegrationTest;
import net.rdlultra.TestClient;
import net.rdlultra.reference.ReferenceData;
import net.rdlultra.shared.json.Json;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.core.io.ClassPathResource;
import org.springframework.core.io.support.PathMatchingResourcePatternResolver;
import org.springframework.test.web.servlet.MockMvc;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

import static net.rdlultra.TestClient.json;
import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * The shipped default catalogue (catalog/forms + catalog/reference) installs and publishes through the
 * normal validation gate without a single failure, covers every rdl-sis form field (catalog/coverage), and
 * contains no duplication: one type per publication_type code, unique type names, no two reference lists
 * with the same code set, no extra field repeating a core field. The installed forms accept realistic records.
 */
@IntegrationTest
class CatalogInstallTest {

    /** Exclusion reasons the catalogue may use (katalog.md §5); everything else must be a field, a relation or people data. */
    private static final Set<String> ALLOWED_EXCLUSIONS = Set.of("incentive_k19", "manual_quartile_maw", "examined_abolished_2017",
            "duplicate_of_core");
    private static final Pattern TARGET = Pattern.compile(
            "^(type:([a-z]+:[a-z0-9_]+)\\.([a-z][a-z0-9_]*)|relation:[A-Z_]+|people:[a-z_]+\\.[a-z_+|.]+|excluded:[a-z0-9_]+)$");

    /** Extra-field keys that would store the same information as a core field of the kind (in addition to the core keys). */
    private static final Map<CoreKind, Set<String>> CORE_SYNONYMS = Map.of(
            CoreKind.PUBLICATION, Set.of("authors", "journal", "journal_name", "link", "paper_link", "date", "index"),
            CoreKind.ACTIVITY, Set.of("start_date", "end_date", "date", "year", "organization", "organisation"),
            CoreKind.PROJECT, Set.of("start_date", "end_date", "grantor", "amount", "authors"),
            CoreKind.INTELLECTUAL_PROPERTY, Set.of("patent_number", "filing_date", "grant_date"),
            CoreKind.SUPERVISION, Set.of("year", "start_date", "end_date", "university"),
            CoreKind.TEACHING, Set.of("year", "weekly_hours"),
            CoreKind.AWARD, Set.of("year", "awarding_org", "start_date"));

    @Autowired
    MockMvc mvc;

    @Autowired
    ReferenceData reference;

    @Autowired
    org.springframework.context.ApplicationContext ctx;

    private static int count(String dir) throws Exception {
        return new PathMatchingResourcePatternResolver().getResources("classpath*:catalog/forms/" + dir + "/*.json").length;
    }

    @SuppressWarnings("unchecked")
    private static List<Map<String, Object>> list(Object o) {
        return (List<Map<String, Object>>) o;
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> map(Object o) {
        return (Map<String, Object>) o;
    }

    @Test
    @SuppressWarnings("unchecked")
    void defaultCatalogueInstallsAndPublishes() throws Exception {
        TestClient admin = TestClient.admin(mvc);
        int core = count("core");
        int tr = count("tr");
        int az = count("az");
        assertThat(core).isGreaterThan(60);

        // ---------------------------------------------------------------- TR and AZ installs: zero failures
        Map<String, Object> report = json(admin.post("/api/v1/admin/forms/catalog/install?region=TR", Map.of())
                .andExpect(status().isOk()));
        assertThat((Map<String, Object>) report.get("failures")).as(Json.write(report.get("failures"))).isEmpty();
        // insert-only: another test of the shared context may have installed the TR catalogue already
        assertThat(((List<String>) report.get("installed")).size() + ((List<String>) report.get("skipped")).size())
                .isEqualTo(core + tr);

        List<Map<String, Object>> azCatalog = list(Json.read(admin.get("/api/v1/admin/forms/catalog?region=AZ")
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString(), List.class));
        assertThat(azCatalog).hasSize(core + az);
        Map<String, Object> azReport = json(admin.post("/api/v1/admin/forms/catalog/install?region=AZ", Map.of())
                .andExpect(status().isOk()));
        assertThat((Map<String, Object>) azReport.get("failures")).as(Json.write(azReport.get("failures"))).isEmpty();
        assertThat(((List<String>) azReport.get("installed")).size() + ((List<String>) azReport.get("skipped")).size())
                .isEqualTo(core + az);
        assertThat((List<String>) azReport.get("skipped")).hasSizeGreaterThanOrEqualTo(core);

        List<Map<String, Object>> trCatalog = list(Json.read(admin.get("/api/v1/admin/forms/catalog?region=TR")
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString(), List.class));
        Map<String, Map<String, Object>> entries = new LinkedHashMap<>();
        trCatalog.forEach(e -> entries.put((String) e.get("code"), e));
        azCatalog.forEach(e -> entries.put((String) e.get("code"), e));

        // ---------------------------------------------------------------- type count = catalogue files, every type installed
        assertThat(entries).as("one file per record type, codes unique").hasSize(core + tr + az);
        Set<String> installedCodes = list(Json.read(admin.get("/api/v1/forms/types").andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString(), List.class)).stream()
                .map(t -> (String) t.get("code")).collect(Collectors.toSet());
        assertThat(installedCodes).containsAll(entries.keySet());

        // ---------------------------------------------------------------- publication_type: each code in exactly one PUBLICATION type
        Map<String, List<String>> owners = new HashMap<>();
        int fallbacks = 0;
        for (Map<String, Object> e : entries.values()) {
            if (!"PUBLICATION".equals(e.get("coreKind"))) {
                continue;
            }
            Map<String, Object> sm = map(e.get("sourceMapping"));
            assertThat(sm).as(e.get("code") + " sourceMapping").isNotNull();
            List<String> codes = (List<String>) sm.get("publicationTypes");
            assertThat(codes).as(e.get("code") + " publicationTypes").isNotEmpty();
            codes.forEach(c -> owners.computeIfAbsent(c, k -> new ArrayList<>()).add((String) e.get("code")));
            if (Boolean.TRUE.equals(sm.get("fallback"))) {
                fallbacks++;
            }
        }
        assertThat(fallbacks).as("exactly one fallback type for unknown imported works").isEqualTo(1);
        Set<String> listCodes = reference.items("publication_type").stream().map(ReferenceData.Item::code)
                .collect(Collectors.toCollection(TreeSet::new));
        for (String c : listCodes) {
            assertThat(owners.getOrDefault(c, List.of())).as("publication_type " + c + " owned by exactly one type").hasSize(1);
        }
        assertThat(listCodes).as("mapped codes exist in the canonical list").containsAll(owners.keySet());

        // ---------------------------------------------------------------- unique names (tr and en)
        for (String locale : List.of("tr", "en")) {
            Map<String, String> seen = new HashMap<>();
            for (Map<String, Object> e : entries.values()) {
                String n = ((String) map(e.get("name")).get(locale)).strip().toLowerCase(java.util.Locale.ROOT);
                assertThat(seen.put(n, (String) e.get("code"))).as("duplicate " + locale + " type name '" + n + "'").isNull();
            }
        }

        // ---------------------------------------------------------------- no extra field repeating a core field of its kind
        Map<String, Set<String>> formFields = new HashMap<>();
        Set<String> listsUsed = new TreeSet<>();
        for (Map<String, Object> e : entries.values()) {
            CoreKind kind = CoreKind.valueOf((String) e.get("coreKind"));
            Set<String> keys = new HashSet<>();
            for (Map<String, Object> f : list(map(e.get("schema")).get("fields"))) {
                String key = (String) f.get("key");
                keys.add(key);
                if (f.get("core") == null) {
                    assertThat(kind.coreFields()).as(e.get("code") + "." + key + " reuses a core field key").doesNotContainKey(key);
                    assertThat(CORE_SYNONYMS.get(kind)).as(e.get("code") + "." + key + " duplicates a core field").doesNotContain(key);
                }
                collectLists(f, listsUsed);
            }
            formFields.put((String) e.get("code"), keys);
        }

        // ---------------------------------------------------------------- no two reference lists with identical code sets
        Set<String> lists = new TreeSet<>(listsUsed);
        for (String dir : List.of("core", "tr", "az")) {
            for (var r : new PathMatchingResourcePatternResolver().getResources("classpath*:catalog/reference/" + dir + "/*.json")) {
                lists.add((String) Json.read(r.getContentAsString(StandardCharsets.UTF_8), Map.class).get("code"));
            }
        }
        Map<Set<String>, String> bySet = new HashMap<>();
        for (String l : lists) {
            Set<String> codes = reference.items(l).stream().map(ReferenceData.Item::code).collect(Collectors.toSet());
            assertThat(codes).as("list " + l + " installed").isNotEmpty();
            String other = bySet.put(codes, l);
            assertThat(other).as("lists " + l + " and " + other + " have identical code sets").isNull();
        }

        // ---------------------------------------------------------------- rdl-sis field coverage
        Map<String, Object> coverage = Json.read(new ClassPathResource("catalog/coverage/rdlsis-field-coverage.json")
                .getContentAsString(StandardCharsets.UTF_8), Map.class);
        Map<String, Object> categories = map(coverage.get("categories"));
        assertThat(categories).hasSize(((Number) coverage.get("categoryCount")).intValue()).hasSize(93);
        int fields = 0;
        List<String> problems = new ArrayList<>();
        for (Map.Entry<String, Object> c : categories.entrySet()) {
            Map<String, Object> fm = map(map(c.getValue()).get("fields"));
            assertThat(fm).as(c.getKey() + " fields").isNotEmpty();
            for (Map.Entry<String, Object> f : fm.entrySet()) {
                fields++;
                String target = (String) map(f.getValue()).get("target");
                String where = c.getKey() + "." + f.getKey() + " → " + target;
                var m = target == null ? null : TARGET.matcher(target);
                if (m == null || !m.matches()) {
                    problems.add("unmapped or malformed: " + where);
                } else if (target.startsWith("type:")) {
                    Set<String> keys = formFields.get(m.group(2));
                    if (keys == null || !keys.contains(m.group(3))) {
                        problems.add("no such form field: " + where);
                    }
                } else if (target.startsWith("excluded:") && !ALLOWED_EXCLUSIONS.contains(target.substring(9))) {
                    problems.add("exclusion reason not allowed: " + where);
                }
            }
        }
        assertThat(problems).as(String.join("\n", problems)).isEmpty();
        assertThat(fields).isEqualTo(((Number) coverage.get("fieldCount")).intValue());

        // ---------------------------------------------------------------- installed forms accept realistic data
        Map<String, Object> article = json(admin.post("/api/v1/forms/core:journal_article/validate", Map.of(
                "title", Map.of("lang", "en", "en", "A study of something"),
                "publication_type", "core:review",
                "contributors", List.of(Map.of("name", "Ayşe Yılmaz")),
                "venue", "Journal of Examples",
                "year", "2024",
                "references", "1. Example 2020.",
                "indexes", List.of("wos:sci_e", "core:scopus", "core:doaj"))));
        assertThat((List<?>) article.get("errors")).as(Json.write(article.get("errors"))).isEmpty();

        Map<String, Object> retracted = json(admin.post("/api/v1/forms/core:journal_article/validate", Map.of(
                "title", Map.of("lang", "tr", "tr", "Geri çekilen çalışma"),
                "publication_type", "core:article",
                "contributors", List.of(Map.of("name", "Ali Kaya")),
                "venue", "Örnek Dergi",
                "year", 2021,
                "retracted", true,
                "retraction_note", "Veri tutarsızlığı nedeniyle geri çekildi.")));
        assertThat((List<?>) retracted.get("errors")).as(Json.write(retracted.get("errors"))).isEmpty();

        Map<String, Object> chapter = json(admin.post("/api/v1/forms/core:book_chapter/validate", Map.of(
                "title", Map.of("lang", "tr", "tr", "Bölüm"),
                "publication_type", "core:book_chapter",
                "contributors", List.of(Map.of("name", "Ali Kaya")),
                "chapter_number", "7",
                "venue", "Örnek Kitap",
                "year", 2022)));
        assertThat((List<?>) chapter.get("errors")).as(Json.write(chapter.get("errors"))).isEmpty();

        Map<String, Object> project = json(admin.post("/api/v1/forms/core:project/validate", Map.of(
                "title", Map.of("lang", "tr", "tr", "Örnek proje"),
                "project_type", "core:research",
                "funder", "TÜBİTAK",
                "programme", "tr:tubitak_1001",
                "period", Map.of("start", "2024-01", "ongoing", true),
                "status", "core:ongoing",
                "role", "core:principal_investigator",
                "scope", "core:national",
                "partners", List.of(Map.of("name", "Example University", "country", "DE")))));
        assertThat((List<?>) project.get("errors")).as(Json.write(project.get("errors"))).isEmpty();

        Map<String, Object> patent = json(admin.post("/api/v1/forms/core:patent/validate", Map.of(
                "title", Map.of("lang", "tr", "tr", "Akıllı sensör"),
                "ip_type", "core:patent",
                "inventors", List.of(Map.of("name", "Ayşe Yılmaz")),
                "status", "core:granted",
                "registration_number", "TR2020/12345",
                "registration_date", "2021-06-15",
                "ipc_classes", List.of("G01N 33/00"))));
        assertThat((List<?>) patent.get("errors")).as(Json.write(patent.get("errors"))).isEmpty();

        Map<String, Object> panel = json(admin.post("/api/v1/forms/core:panel/validate", Map.of(
                "title", Map.of("lang", "tr", "tr", "Yapay zekâ ve etik"),
                "role", "core:panel_chair",
                "city", "Ankara",
                "country", "TR",
                "period", Map.of("start", "2023"))));
        assertThat((List<?>) panel.get("errors")).as(Json.write(panel.get("errors"))).isEmpty();

        Map<String, Object> wrongList = json(admin.post("/api/v1/forms/core:panel/validate", Map.of(
                "title", Map.of("lang", "tr", "tr", "Panel"),
                "role", "core:keynote_speaker",
                "period", Map.of("start", "2023"))));
        assertThat(Json.write(wrongList.get("errors"))).contains("role", "unknown_reference");
    }

    /**
     * Engine restrictions from katalog.md §6 (allowedCodes / fixedValue): every PUBLICATION type pins its own
     * publication_type code(s), every IP type its ip_type; the server fills fixed values and rejects other codes.
     */
    @Test
    @SuppressWarnings("unchecked")
    void restrictionsGroupsCoarAndRoleLabels() throws Exception {
        TestClient admin = TestClient.admin(mvc);
        admin.post("/api/v1/admin/forms/catalog/install?region=TR", Map.of()).andExpect(status().isOk());
        List<Map<String, Object>> types = list(Json.read(admin.get("/api/v1/forms/types").andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString(), List.class));

        int checked = 0;
        for (Map<String, Object> t : types) {
            String code = (String) t.get("code");
            if (!code.startsWith("core:")) {
                continue; // types created by other tests of the shared context
            }
            Map<String, Object> form = json(admin.get("/api/v1/forms/" + code).andExpect(status().isOk()));
            Map<String, Map<String, Object>> byCore = new HashMap<>();
            for (Map<String, Object> f : list(map(form.get("schema")).get("fields"))) {
                if (f.get("core") != null) {
                    byCore.put((String) f.get("core"), f);
                }
            }
            if ("PUBLICATION".equals(t.get("coreKind"))) {
                List<String> own = (List<String>) map(t.get("sourceMapping")).get("publicationTypes");
                Map<String, Object> pt = byCore.get("publication_type");
                if (own.size() == 1) {
                    assertThat(pt.get("fixedValue")).as(code + " publication_type fixed").isEqualTo(own.getFirst());
                    // the stored code is the type's own code, never the core:other fallback
                    Map<String, Object> v = json(admin.post("/api/v1/forms/" + code + "/validate", Map.of(
                            "title", Map.of("lang", "tr", "tr", "Deneme"), "contributors", List.of(Map.of("name", "Ali Kaya")))));
                    assertThat(map(v.get("core"))).as(code).containsEntry("publication_type", own.getFirst());
                } else {
                    assertThat((List<String>) pt.get("allowedCodes")).as(code + " publication_type allowed")
                            .containsExactlyInAnyOrderElementsOf(own);
                }
                assertThat((List<String>) byCore.get("scope").get("allowedCodes")).as(code + " scope")
                        .containsExactlyInAnyOrder("core:international", "core:national");
                checked++;
            }
            if ("INTELLECTUAL_PROPERTY".equals(t.get("coreKind"))) {
                assertThat(byCore.get("ip_type").get("fixedValue")).as(code + " ip_type fixed").isNotNull();
                assertThat((List<String>) byCore.get("status").get("allowedCodes")).as(code + " status")
                        .containsExactlyInAnyOrder("core:applied", "core:published", "core:granted", "core:expired", "core:cancelled");
            }
            if ("PROJECT".equals(t.get("coreKind"))) {
                assertThat((List<String>) byCore.get("status").get("allowedCodes")).as(code + " status")
                        .containsExactlyInAnyOrder("core:ongoing", "core:completed", "core:cancelled", "core:applied");
            }
        }
        assertThat(checked).isGreaterThan(20);

        // the server enforces the restrictions
        Map<String, Object> wrongType = json(admin.post("/api/v1/forms/core:journal_article/validate", Map.of(
                "title", Map.of("lang", "en", "en", "X"), "publication_type", "core:book",
                "contributors", List.of(Map.of("name", "Ali Kaya")), "venue", "J", "year", 2024)));
        assertThat(Json.write(wrongType.get("errors"))).contains("publication_type", "code_not_allowed");
        Map<String, Object> mismatch = json(admin.post("/api/v1/forms/core:book_chapter/validate", Map.of(
                "title", Map.of("lang", "en", "en", "X"), "publication_type", "core:article",
                "contributors", List.of(Map.of("name", "Ali Kaya")), "venue", "Book", "year", 2024)));
        assertThat(Json.write(mismatch.get("errors"))).contains("publication_type", "fixed_value_mismatch");
        Map<String, Object> patent = json(admin.post("/api/v1/forms/core:patent/validate", Map.of(
                "title", Map.of("lang", "tr", "tr", "Sensör"), "inventors", List.of(Map.of("name", "Ayşe Yılmaz")),
                "status", "core:ongoing")));
        assertThat(Json.write(patent.get("errors"))).contains("status", "code_not_allowed").doesNotContain("ip_type");
        Map<String, Object> scholarship = json(admin.post("/api/v1/forms/core:scholarship/validate", Map.of(
                "title", Map.of("lang", "tr", "tr", "Burs"), "award_type", "core:honorary_doctorate")));
        assertThat(Json.write(scholarship.get("errors"))).contains("award_type", "code_not_allowed");
        Map<String, Object> thesis = json(admin.post("/api/v1/forms/core:thesis/validate", Map.of(
                "title", Map.of("lang", "tr", "tr", "Tez"), "contributors", List.of(Map.of("name", "Ali Kaya")),
                "degree_level", "core:bachelor", "year", 2020)));
        assertThat(Json.write(thesis.get("errors"))).contains("degree_level", "code_not_allowed");

        // record groups: labels and order come from the record_group list, not from the web
        List<Map<String, Object>> groups = list(Json.read(admin.get("/api/v1/forms/groups").andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString(), List.class));
        assertThat(groups).isNotEmpty();
        assertThat(groups.getFirst()).containsEntry("code", "publications");
        assertThat(map(groups.getFirst().get("name"))).containsEntry("en", "Publications");
        List<Integer> orders = groups.stream().map(g -> ((Number) g.get("sortOrder")).intValue()).toList();
        assertThat(orders).isSorted();
        Set<String> groupCodes = groups.stream().map(g -> (String) g.get("code")).collect(Collectors.toSet());
        for (Map<String, Object> t : types) {
            if (((String) t.get("code")).startsWith("core:")) {
                assertThat(groupCodes).as(t.get("code") + " group in record_group").contains((String) t.get("groupCode"));
                assertThat(t.get("groupName")).as(t.get("code") + " groupName").isNotNull();
                assertThat(t.get("groupSortOrder")).as(t.get("code") + " groupSortOrder").isNotNull();
            }
        }

        // every publication_type code carries a COAR resource type (V10 + V19 + catalogue meta)
        for (ReferenceData.Item i : reference.items("publication_type")) {
            assertThat(i.metaString("coar")).as(i.code() + " meta.coar").isPresent();
        }

        // analytics labels a role from the record type's own role list (panel_role), not only the generic list
        Object labeler = ctx.getBean(Class.forName("net.rdlultra.analytics.internal.Labeler"));
        java.lang.reflect.Method label = labeler.getClass().getDeclaredMethod("label", List.class, List.class, String.class,
                String.class);
        label.setAccessible(true);
        List<Map<String, Object>> rows = new ArrayList<>(List.of(
                new HashMap<>(Map.of("role", "core:panel_chair", "type", "core:panel")),
                new HashMap<>(Map.of("role", "core:panel_chair")),
                new HashMap<>(Map.of("role", "core:principal_investigator")),
                new HashMap<>(Map.of("role", "UNKNOWN"))));
        label.invoke(labeler, rows, List.of("role"), "en", null);
        String panelChair = reference.item("panel_role", "core:panel_chair").orElseThrow().labels().resolve("en");
        assertThat(rows.get(0)).containsEntry("roleLabel", panelChair);
        assertThat(rows.get(1)).containsEntry("roleLabel", panelChair);
        assertThat(rows.get(2)).containsEntry("roleLabel", "Principal investigator");
        assertThat(rows.get(3)).containsEntry("roleLabel", "Unknown");
    }

    private static void collectLists(Map<String, Object> field, Set<String> out) {
        if (field.get("list") != null) {
            out.add((String) field.get("list"));
        }
        if (field.get("fields") instanceof List<?> sub) {
            for (Object o : sub) {
                collectLists(map(o), out);
            }
        }
    }
}
