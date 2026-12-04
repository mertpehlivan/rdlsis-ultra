package net.rdlultra.migrate.catalog;

import net.rdlultra.migrate.Db;
import net.rdlultra.migrate.Json;
import net.rdlultra.migrate.Text;

import java.sql.Connection;
import java.sql.SQLException;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * Reference codes valid in the target, with label → code lookup. Source of truth is the target's
 * {@code ref_item} table (what Ultra's validator accepts). {@code language} and {@code country}
 * are seeded by Ultra at application start from the JDK's ISO tables; when the target has not run
 * that seeder yet, the same JDK tables are used here so the codes are identical.
 */
public final class RefData {

    private final Map<String, Set<String>> codes = new HashMap<>();
    private final Map<String, Map<String, String>> byLabel = new HashMap<>();
    private final Map<String, Map<String, Object>> meta = new HashMap<>();
    private final Set<String> ambiguous = new HashSet<>();

    public static RefData fromTarget(Connection target, Catalog catalog) throws SQLException {
        RefData r = new RefData();
        for (Map<String, Object> row : Db.rows(target,
                "select list_code, code, labels::text as labels, meta::text as meta from ref_item where deleted_at is null and active")) {
            String list = (String) row.get("list_code");
            String code = (String) row.get("code");
            Map<String, Object> labels = Json.map((String) row.get("labels"));
            r.add(list, code, labels.values().stream().map(String::valueOf).toList());
            r.meta.put(list + "|" + code, Json.map((String) row.get("meta")));
        }
        r.iso();
        return r;
    }

    /** For dry runs without a target: the shipped catalogue + V3/V7 core lists are not available, catalogue only. */
    public static RefData fromCatalog(Catalog catalog) {
        RefData r = new RefData();
        catalog.lists().forEach((list, items) -> items.forEach(i -> r.add(list, i.code(), List.copyOf(i.labels().values()))));
        r.iso();
        return r;
    }

    private void iso() {
        if (!codes.containsKey("country")) {
            for (String cc : Locale.getISOCountries()) {
                Locale l = Locale.of("", cc);
                add("country", cc, List.of(l.getDisplayCountry(Locale.of("tr")), l.getDisplayCountry(Locale.ENGLISH),
                        l.getDisplayCountry(Locale.of("az"))));
            }
        }
        if (!codes.containsKey("language")) {
            for (String code : Locale.getISOLanguages()) {
                Locale l = Locale.of(code);
                String en = l.getDisplayLanguage(Locale.ENGLISH);
                if (!en.equals(code)) {
                    add("language", code, List.of(l.getDisplayLanguage(Locale.of("tr")), en, l.getDisplayLanguage(Locale.of("az"))));
                }
            }
        }
        // common aliases seen in rdl-sis / WoS
        alias("language", "turkce", "tr");
        alias("language", "ingilizce", "en");
        alias("language", "english", "en");
        alias("language", "turkish", "tr");
        alias("language", "azerbaijani", "az");
        alias("language", "azerbaycanca", "az");
        alias("language", "azerbaycan turkcesi", "az");
        alias("country", "turkiye", "TR");
        alias("country", "turkey", "TR");
        alias("country", "usa", "US");
        alias("country", "abd", "US");
        alias("country", "united states", "US");
        alias("country", "uk", "GB");
        alias("country", "ingiltere", "GB");
    }

    private void alias(String list, String label, String code) {
        if (exists(list, code)) {
            byLabel.computeIfAbsent(list, k -> new HashMap<>()).putIfAbsent(label, code);
        }
    }

    public void add(String list, String code, List<String> labels) {
        codes.computeIfAbsent(list, k -> new HashSet<>()).add(code);
        Map<String, String> m = byLabel.computeIfAbsent(list, k -> new HashMap<>());
        for (String l : labels) {
            put(list, m, Text.key(l), code);
        }
        String bare = code.contains(":") ? code.substring(code.indexOf(':') + 1) : code;
        put(list, m, Text.key(bare.replace('_', ' ')), code);
    }

    private void put(String list, Map<String, String> m, String k, String code) {
        if (k.isEmpty()) {
            return;
        }
        String prev = m.putIfAbsent(k, code);
        if (prev != null && !prev.equals(code)) {
            ambiguous.add(list + "|" + k);
        }
    }

    public boolean exists(String list, String code) {
        return code != null && codes.getOrDefault(list, Set.of()).contains(code);
    }

    public boolean hasList(String list) {
        return codes.containsKey(list);
    }

    /** Label (any language, any case, Turkish folding) → code; null when unknown or ambiguous. */
    public String byLabel(String list, String label) {
        if (label == null) {
            return null;
        }
        if (exists(list, label.strip())) {
            return label.strip();
        }
        String k = Text.key(label);
        if (ambiguous.contains(list + "|" + k)) {
            return null;
        }
        return byLabel.getOrDefault(list, Map.of()).get(k);
    }

    public Map<String, Object> meta(String list, String code) {
        return meta.getOrDefault(list + "|" + code, Map.of());
    }

    public Map<String, Set<String>> codes() {
        return new LinkedHashMap<>(codes);
    }
}
