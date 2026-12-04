package net.rdlultra.migrate.catalog;

import net.rdlultra.migrate.Json;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;

/**
 * Read-only view of Ultra's shipped catalogue ({@code catalog/forms/**} and
 * {@code catalog/reference/**}). Used for field mapping metadata ({@code yoksisMapping}), schemas
 * (validation of migrated {@code extra}) and reference labels (label → code matching).
 */
public final class Catalog {

    public record Condition(String field, List<Object> values) {
    }

    public record FieldDef(String key, String type, boolean required, Condition requiredIf, Condition visibleIf,
                           String core, String list, boolean multiple, String precision, boolean allowOngoing,
                           Double min, Double max, Integer maxLength, String pattern, List<FieldDef> fields) {
    }

    public record FormDef(String code, String coreKind, String region, List<FieldDef> fields,
                          Map<String, String> yoksisFields, List<String> yoksisSources,
                          List<String> publicationTypes) {

        public FieldDef field(String key) {
            return fields.stream().filter(f -> f.key().equals(key)).findFirst().orElse(null);
        }
    }

    public record RefItem(String list, String code, Map<String, String> labels, String region) {
    }

    private final Map<String, FormDef> forms = new LinkedHashMap<>();
    private final Map<String, List<RefItem>> lists = new LinkedHashMap<>();

    public static Catalog load(Path dir) {
        Catalog c = new Catalog();
        try {
            for (String region : List.of("core", "tr", "az")) {
                for (Path p : jsonFiles(dir.resolve("forms").resolve(region))) {
                    FormDef f = form(Json.read(p));
                    c.forms.put(f.code(), f);
                }
                for (Path p : jsonFiles(dir.resolve("reference").resolve(region))) {
                    Map<String, Object> m = Json.read(p);
                    String list = (String) m.get("code");
                    for (Object o : Json.list(m.get("items"))) {
                        Map<String, Object> i = Json.cast(o);
                        Map<String, String> labels = new LinkedHashMap<>();
                        Json.cast(i.get("labels")).forEach((k, v) -> labels.put(k, String.valueOf(v)));
                        c.lists.computeIfAbsent(list, k -> new ArrayList<>())
                                .add(new RefItem(list, (String) i.get("code"), labels,
                                        i.get("region") == null ? (region.equals("core") ? null : region.toUpperCase(java.util.Locale.ROOT)) : (String) i.get("region")));
                    }
                }
            }
        } catch (IOException e) {
            throw new UncheckedIOException("cannot read Ultra catalog at " + dir.toAbsolutePath(), e);
        }
        if (c.forms.isEmpty()) {
            throw new IllegalStateException("no forms found in catalog " + dir.toAbsolutePath()
                    + " (set --catalog or ULTRA_CATALOG_DIR)");
        }
        return c;
    }

    private static List<Path> jsonFiles(Path dir) throws IOException {
        if (!Files.isDirectory(dir)) {
            return List.of();
        }
        try (Stream<Path> s = Files.list(dir)) {
            return s.filter(p -> p.toString().endsWith(".json")).sorted().toList();
        }
    }

    @SuppressWarnings("unchecked")
    private static FormDef form(Map<String, Object> m) {
        Map<String, Object> schema = Json.cast(m.get("schema"));
        List<FieldDef> fields = Json.list(schema.get("fields")).stream().map(o -> field(Json.cast(o))).toList();
        Map<String, Object> ym = m.get("yoksisMapping") == null ? Map.of() : Json.cast(m.get("yoksisMapping"));
        Map<String, String> yf = new LinkedHashMap<>();
        if (ym.get("fields") instanceof Map<?, ?> mm) {
            ((Map<String, Object>) mm).forEach((k, v) -> yf.put(k, String.valueOf(v)));
        }
        List<String> sources = Json.list(ym.get("sources")).stream().map(String::valueOf).toList();
        Map<String, Object> sm = m.get("sourceMapping") == null ? Map.of() : Json.cast(m.get("sourceMapping"));
        List<String> pubTypes = Json.list(sm.get("publicationTypes")).stream().map(String::valueOf).toList();
        return new FormDef((String) m.get("code"), (String) m.get("coreKind"), (String) m.get("region"), fields, yf,
                sources, pubTypes);
    }

    private static FieldDef field(Map<String, Object> f) {
        return new FieldDef((String) f.get("key"), String.valueOf(f.get("type")).toLowerCase(java.util.Locale.ROOT),
                Boolean.TRUE.equals(f.get("required")), condition(f.get("requiredIf")), condition(f.get("visibleIf")),
                (String) f.get("core"), (String) f.get("list"), Boolean.TRUE.equals(f.get("multiple")),
                (String) f.get("precision"), Boolean.TRUE.equals(f.get("allowOngoing")),
                f.get("min") == null ? null : ((Number) f.get("min")).doubleValue(),
                f.get("max") == null ? null : ((Number) f.get("max")).doubleValue(),
                f.get("maxLength") == null ? null : ((Number) f.get("maxLength")).intValue(),
                (String) f.get("pattern"),
                Json.list(f.get("fields")).stream().map(o -> field(Json.cast(o))).toList());
    }

    private static Condition condition(Object o) {
        if (!(o instanceof Map<?, ?> m)) {
            return null;
        }
        return new Condition(String.valueOf(m.get("field")), Json.list(m.get("values")));
    }

    public FormDef form(String code) {
        return forms.get(code);
    }

    public Map<String, FormDef> forms() {
        return forms;
    }

    public List<RefItem> items(String list) {
        return lists.getOrDefault(list, List.of());
    }

    public Map<String, List<RefItem>> lists() {
        return lists;
    }
}
