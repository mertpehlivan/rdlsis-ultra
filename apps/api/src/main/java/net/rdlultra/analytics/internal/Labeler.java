package net.rdlultra.analytics.internal;

import net.rdlultra.reference.ReferenceData;
import net.rdlultra.shared.domain.LocalizedText;
import net.rdlultra.shared.json.Json;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/** Adds localised labels for coded dimension values (codes are data, labels are resolved at read time). */
@Component
class Labeler {

    private static final Map<String, String> LISTS = Map.ofEntries(
            Map.entry("type", "publication_type"), Map.entry("title", "academic_title"),
            Map.entry("position", "staff_position"), Map.entry("oa", "open_access_status"),
            Map.entry("index", "index"), Map.entry("bestIndex", "index"), Map.entry("language", "language"),
            Map.entry("scope", "scope"), Map.entry("office", "ip_office"), Map.entry("status", "record_status"),
            Map.entry("role", "role"), Map.entry("semester", "semester"), Map.entry("country", "country"),
            Map.entry("adminPosition", "admin_position"), Map.entry("degreeLevel", "degree_level"));

    private static final Map<String, LocalizedText> SPECIAL = Map.ofEntries(
            Map.entry("ABROAD", LocalizedText.of("Yurt dışı", "Abroad", "Xaric")),
            Map.entry("DOMESTIC", LocalizedText.of("Yurt içi", "Domestic", "Daxili")),
            Map.entry("INTERNATIONAL", LocalizedText.of("Uluslararası ortaklı", "International partners", "Beynəlxalq tərəfdaşlı")),
            Map.entry("NATIONAL", LocalizedText.of("Ulusal ortaklı", "National partners", "Milli tərəfdaşlı")),
            Map.entry("UNKNOWN_COUNTRY", LocalizedText.of("Ortak ülkesi girilmemiş", "Partner country not given", "Tərəfdaş ölkəsi göstərilməyib")),
            Map.entry("INTERNAL", LocalizedText.of("Kurum içi öğrenci", "Internal student", "Daxili tələbə")),
            Map.entry("EXTERNAL", LocalizedText.of("Kurum dışı öğrenci", "External student", "Xarici tələbə")),
            Map.entry("DIRECT", LocalizedText.of("Doğrudan bu birime bağlı", "Directly attached to this unit", "Birbaşa bu bölməyə bağlı")),
            Map.entry("UNASSIGNED", LocalizedText.of("Birimi atanmamış", "Unit not assigned", "Bölmə təyin edilməyib")),
            Map.entry("NONE", LocalizedText.of("Yok", "None", "Yoxdur")),
            Map.entry("UNKNOWN", LocalizedText.of("Bilinmiyor", "Unknown", "Naməlum")),
            Map.entry("NOT_IN_SOURCE", LocalizedText.of("Kaynakta yok", "Not in source", "Mənbədə yoxdur")),
            Map.entry("UNCLASSIFIED", LocalizedText.of("Sınıflanmamış", "Unclassified", "Təsnif olunmayıb")),
            Map.entry("PROXY_EXCLUDED", LocalizedText.of("Vekil yıl (resmî raporda kullanılmaz)", "Proxy year (excluded in official mode)",
                    "Əvəzedici il (rəsmi rejimdə istisna)")),
            Map.entry("ANNUAL", LocalizedText.of("Yıllık (dönem ortalaması)", "Annual (mean of terms)", "İllik (semestrlərin ortası)")));

    /** Labels of fixed codes of a dimension (gender, quartile buckets). */
    private static final Map<String, LocalizedText> CODED = Map.ofEntries(
            Map.entry("gender:F", LocalizedText.of("Kadın", "Female", "Qadın")),
            Map.entry("gender:M", LocalizedText.of("Erkek", "Male", "Kişi")),
            Map.entry("quartile:Q1", LocalizedText.of("Q1", "Q1", "Q1")),
            Map.entry("quartile:Q2", LocalizedText.of("Q2", "Q2", "Q2")),
            Map.entry("quartile:Q3", LocalizedText.of("Q3", "Q3", "Q3")),
            Map.entry("quartile:Q4", LocalizedText.of("Q4", "Q4", "Q4")),
            Map.entry("quartile:NONE", LocalizedText.of("Kaynakta var, çeyrekliği yok", "In source, no quartile", "Mənbədə var, kvartil yoxdur")),
            Map.entry("abroad:DOMESTIC", LocalizedText.of("Yurt içi", "Domestic", "Ölkədaxili")),
            Map.entry("abroad:ABROAD", LocalizedText.of("Yurt dışı", "Abroad", "Xarici ölkə")),
            Map.entry("collaboration:NONE", LocalizedText.of("Ortak yok", "No partner", "Tərəfdaş yoxdur")),
            Map.entry("collaboration:NATIONAL", LocalizedText.of("Ulusal iş birliği", "National collaboration", "Milli əməkdaşlıq")),
            Map.entry("collaboration:INTERNATIONAL", LocalizedText.of("Uluslararası iş birliği", "International collaboration", "Beynəlxalq əməkdaşlıq")),
            Map.entry("collaboration:UNKNOWN_COUNTRY", LocalizedText.of("Ortağın ülkesi bilinmiyor", "Partner country unknown", "Tərəfdaşın ölkəsi məlum deyil")),
            Map.entry("studentOrigin:INTERNAL", LocalizedText.of("Kurum içi öğrenci", "Internal student", "Daxili tələbə")),
            Map.entry("studentOrigin:EXTERNAL", LocalizedText.of("Kurum dışı öğrenci", "External student", "Kənar tələbə")));

    private final ReferenceData reference;
    private final JdbcTemplate jdbc;

    Labeler(ReferenceData reference, JdbcTemplate jdbc) {
        this.reference = reference;
        this.jdbc = jdbc;
    }

    /** Converts unit bucket labels to ids and adds {@code <dim>Label} entries. */
    void label(List<Map<String, Object>> rows, List<String> dims, String locale, String kind) {
        if (dims.contains("unit")) {
            Set<UUID> ids = new HashSet<>();
            for (Map<String, Object> r : rows) {
                Object v = r.get("unit");
                if (v instanceof String s && s.length() == 32) {
                    UUID id = Sql.labelToUuid(s);
                    r.put("unit", id.toString());
                    ids.add(id);
                } else if (v instanceof String s && s.length() == 36) {
                    ids.add(UUID.fromString(s));
                }
            }
            Map<String, String> names = unitNames(ids, locale);
            for (Map<String, Object> r : rows) {
                Object v = r.get("unit");
                String s = String.valueOf(v);
                r.put("unitLabel", SPECIAL.containsKey(s) ? SPECIAL.get(s).resolve(locale) : names.get(s));
            }
        }
        if (dims.contains("person")) {
            Set<UUID> ids = new HashSet<>();
            rows.forEach(r -> {
                if (r.get("person") != null) {
                    ids.add(UUID.fromString(String.valueOf(r.get("person"))));
                }
            });
            Map<String, String> names = new HashMap<>();
            if (!ids.isEmpty()) {
                jdbc.query("SELECT id::text, btrim(given_name || ' ' || family_name) FROM person WHERE id = ANY(?::uuid[])",
                        rs -> {
                            names.put(rs.getString(1), rs.getString(2));
                        }, Projector.array(ids));
            }
            rows.forEach(r -> r.put("personLabel", names.get(String.valueOf(r.get("person")))));
        }
        if (dims.contains("funder")) {
            for (Map<String, Object> r : rows) {
                String v = String.valueOf(r.get("funder"));
                if (v.startsWith("programme:")) {
                    reference.item("funding_programme", v.substring("programme:".length()))
                            .ifPresent(i -> r.put("funderLabel", i.labels().resolve(locale)));
                } else if (r.get("funderName") != null) {
                    r.put("funderLabel", r.get("funderName"));
                }
            }
        }
        if (dims.contains("grantor")) {
            for (Map<String, Object> r : rows) {
                String v = String.valueOf(r.get("grantor"));
                if (v.startsWith("body:")) {
                    reference.item("awarding_body", v.substring("body:".length()))
                            .ifPresent(i -> r.put("grantorLabel", i.labels().resolve(locale)));
                } else if (r.get("grantorName") != null) {
                    r.put("grantorLabel", r.get("grantorName"));
                }
            }
        }
        for (String d : List.of("gender", "quartile", "abroad", "collaboration", "studentOrigin")) {
            if (!dims.contains(d)) {
                continue;
            }
            for (Map<String, Object> r : rows) {
                String v = String.valueOf(r.get(d));
                LocalizedText t = SPECIAL.containsKey(v) ? SPECIAL.get(v) : CODED.get(d + ":" + v);
                if (t != null) {
                    r.put(d + "Label", t.resolve(locale));
                }
            }
        }
        for (String d : dims) {
            String list = LISTS.get(d);
            if ("subType".equals(d)) {
                list = switch (kind == null ? "" : kind) {
                    case "PROJECT" -> "project_type";
                    case "INTELLECTUAL_PROPERTY" -> "ip_type";
                    case "AWARD" -> "award_type";
                    case "SUPERVISION", "TEACHING" -> "degree_level";
                    default -> null;
                };
            }
            if ("type".equals(d) && kind != null) {
                labelRecordTypes(rows, locale);
                continue;
            }
            if ("role".equals(d)) {
                labelRoles(rows, locale);
                continue;
            }
            if (list == null) {
                continue;
            }
            for (Map<String, Object> r : rows) {
                Object v = r.get(d);
                if (v == null) {
                    continue;
                }
                String code = String.valueOf(v);
                if (SPECIAL.containsKey(code)) {
                    r.put(d + "Label", SPECIAL.get(code).resolve(locale));
                } else {
                    final String l = list;
                    reference.item(l, code).ifPresent(i -> r.put(d + "Label", i.labels().resolve(locale)));
                }
            }
        }
    }

    /**
     * Role codes come from the role field of each record type, and the catalogue gives types their own role lists
     * ({@code editorial_role}, {@code panel_role}, {@code supervision_role} …; katalog.md §6). A row that carries its
     * record type ({@code type} dimension) is labelled from that type's role list; otherwise from the generic
     * {@code role} list, then from any published form's role list that knows the code.
     */
    private void labelRoles(List<Map<String, Object>> rows, String locale) {
        Map<String, List<String>> listsByType = roleLists();
        Set<String> allLists = new java.util.LinkedHashSet<>();
        allLists.add("role");
        listsByType.values().forEach(allLists::addAll);
        for (Map<String, Object> r : rows) {
            Object v = r.get("role");
            if (v == null) {
                continue;
            }
            String code = String.valueOf(v);
            if (SPECIAL.containsKey(code)) {
                r.put("roleLabel", SPECIAL.get(code).resolve(locale));
                continue;
            }
            List<String> candidates = new java.util.ArrayList<>();
            if (r.get("type") != null) {
                candidates.addAll(listsByType.getOrDefault(String.valueOf(r.get("type")), List.of()));
            }
            candidates.addAll(allLists);
            for (String l : candidates) {
                var item = reference.item(l, code);
                if (item.isPresent()) {
                    r.put("roleLabel", item.get().labels().resolve(locale));
                    break;
                }
            }
        }
    }

    /** record type code → reference lists of its published role fields (core {@code role} / {@code advisor_role}). */
    Map<String, List<String>> roleLists() {
        Map<String, List<String>> out = new HashMap<>();
        jdbc.query("""
                SELECT d.record_type_code, f ->> 'list'
                FROM form_definition d, jsonb_array_elements(d.schema -> 'fields') f
                WHERE d.status = 'PUBLISHED' AND d.deleted_at IS NULL
                  AND f ->> 'core' IN ('role', 'advisor_role') AND f ->> 'list' IS NOT NULL
                ORDER BY d.record_type_code""", rs -> {
            out.computeIfAbsent(rs.getString(1), k -> new java.util.ArrayList<>()).add(rs.getString(2));
        });
        return out;
    }

    private void labelRecordTypes(List<Map<String, Object>> rows, String locale) {
        Map<String, String> names = new HashMap<>();
        jdbc.query("SELECT code, name::text FROM record_type WHERE deleted_at IS NULL", rs -> {
            @SuppressWarnings("unchecked")
            Map<String, String> m = Json.read(rs.getString(2), Map.class);
            names.put(rs.getString(1), LocalizedText.fromMap(m).resolve(locale));
        });
        rows.forEach(r -> {
            if (r.get("type") != null) {
                r.put("typeLabel", names.get(String.valueOf(r.get("type"))));
            }
        });
    }

    Map<String, String> unitNames(Set<UUID> ids, String locale) {
        Map<String, String> out = new HashMap<>();
        if (ids.isEmpty()) {
            return out;
        }
        jdbc.query("SELECT id::text, name::text FROM org_unit WHERE id = ANY(?::uuid[])", rs -> {
            @SuppressWarnings("unchecked")
            Map<String, String> m = Json.read(rs.getString(2), Map.class);
            out.put(rs.getString(1), LocalizedText.fromMap(m).resolve(locale));
        }, Projector.array(ids));
        return out;
    }
}
