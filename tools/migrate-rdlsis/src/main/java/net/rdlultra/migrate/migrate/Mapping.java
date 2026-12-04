package net.rdlultra.migrate.migrate;

import net.rdlultra.migrate.Json;
import net.rdlultra.migrate.Text;

import java.io.IOException;
import java.nio.file.Path;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Bundled mapping tables ({@code src/main/resources/mapping/*.json}) with optional institution
 * overrides ({@code --mapping overrides.json}; top-level keys {@code category}, {@code values},
 * {@code person}, {@code redirects} are deep-merged over the defaults).
 */
public final class Mapping {

    public final Map<String, Object> categories;
    public final Map<String, Object> values;
    public final Map<String, Object> person;
    public final Map<String, Object> redirects;
    public final Set<String> globalDrop = new HashSet<>();

    public Mapping(Path overrides) {
        categories = Json.resource("/mapping/category-map.json");
        values = Json.resource("/mapping/value-crosswalk.json");
        person = Json.resource("/mapping/person-crosswalk.json");
        redirects = Json.resource("/mapping/redirects.json");
        if (overrides != null) {
            try {
                Map<String, Object> o = Json.read(overrides);
                merge(categories, o.get("category"));
                merge(values, o.get("values"));
                merge(person, o.get("person"));
                merge(redirects, o.get("redirects"));
            } catch (IOException e) {
                throw new IllegalArgumentException("cannot read mapping overrides " + overrides, e);
            }
        }
        Json.list(categories.get("_globalDrop")).forEach(x -> globalDrop.add(String.valueOf(x)));
    }

    @SuppressWarnings("unchecked")
    private static void merge(Map<String, Object> base, Object over) {
        if (!(over instanceof Map<?, ?> m)) {
            return;
        }
        ((Map<String, Object>) m).forEach((k, v) -> {
            if (v instanceof Map<?, ?> && base.get(k) instanceof Map<?, ?> bm) {
                merge((Map<String, Object>) bm, v);
            } else {
                base.put(k, v);
            }
        });
    }

    public Map<String, Object> category(String cat) {
        Object o = categories.get(cat);
        return o instanceof Map<?, ?> ? Json.cast(o) : null;
    }

    public List<String> categoryNames() {
        return categories.keySet().stream().filter(k -> !k.startsWith("_")).toList();
    }

    /** Explicit value crosswalk (folded label → code) for a reference list. */
    public String value(String list, String raw) {
        Object m = values.get(list);
        if (!(m instanceof Map<?, ?> mm) || raw == null) {
            return null;
        }
        Object v = mm.get(Text.key(raw));
        return v == null ? null : v.toString();
    }

    /** Person crosswalk lookup; {@code present} distinguishes "known, no code" from "unknown". */
    public record Lookup(boolean present, String code) {
    }

    public Lookup person(String table, String raw) {
        Object m = person.get(table);
        if (!(m instanceof Map<?, ?> mm) || raw == null) {
            return new Lookup(false, null);
        }
        String k = table.equals("unitTypes") ? raw : Text.key(raw);
        if (!mm.containsKey(k)) {
            return new Lookup(false, null);
        }
        Object v = mm.get(k);
        return new Lookup(true, v == null ? null : v.toString());
    }

    public List<String> personList(String key) {
        return Json.list(person.get(key)).stream().map(String::valueOf).toList();
    }

    public Map<String, Object> role(String rdlRole) {
        Object roles = person.get("roles");
        if (roles instanceof Map<?, ?> m && m.get(rdlRole) instanceof Map<?, ?> r) {
            return Json.cast(r);
        }
        return null;
    }

    /** Locale-less legacy page path → Ultra path. */
    public Map<String, String> legacyPages() {
        Map<String, String> out = new LinkedHashMap<>();
        if (redirects.get("pages") instanceof Map<?, ?> m) {
            m.forEach((k, v) -> out.put(String.valueOf(k), String.valueOf(v)));
        }
        return out;
    }

    /** Locale-less Ultra path template with {slug}, e.g. "/researchers/{slug}". */
    public String redirectTemplate(String kind) {
        return String.valueOf(redirects.get(kind));
    }
}
