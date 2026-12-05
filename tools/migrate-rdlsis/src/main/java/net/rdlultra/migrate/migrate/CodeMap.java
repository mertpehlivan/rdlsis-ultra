package net.rdlultra.migrate.migrate;

import net.rdlultra.migrate.Json;
import net.rdlultra.migrate.Text;
import net.rdlultra.migrate.target.MapStore;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Code-mapping decisions made by an administrator in the panel's import wizard (O9): an rdl-sis value
 * that matched no Ultra reference item is mapped to an existing item ({@code code}) or explicitly left
 * unmapped ({@code skip}). Decisions win over the bundled crosswalks and label matching. Every value that
 * still has no code is collected as a "gap" so the plan can list it for a decision.
 *
 * <p>File format ({@code --code-map}): {@code [{"domain":"staff_position","value":"Uzman","code":"tr:lecturer"|null,"skip":bool}]}.
 */
public final class CodeMap {

    public record Decision(String domain, String value, String code, boolean skip) {
    }

    public record Gap(String domain, String value, String issueCode, int occurrences, boolean decided, String code) {
    }

    private final Map<String, Decision> decisions = new LinkedHashMap<>();
    private final Map<String, Gap> gaps = new LinkedHashMap<>();
    private final Map<String, Integer> used = new LinkedHashMap<>();

    public static CodeMap empty() {
        return new CodeMap();
    }

    public static CodeMap load(Path file) throws IOException {
        CodeMap m = new CodeMap();
        if (file == null || !Files.exists(file)) {
            return m;
        }
        Object parsed = Json.parse(Files.readString(file, StandardCharsets.UTF_8));
        if (!(parsed instanceof List<?> list)) {
            throw new IllegalArgumentException("--code-map must be a JSON array");
        }
        for (Object o : list) {
            if (!(o instanceof Map<?, ?> d) || !(d.get("domain") instanceof String domain) || !(d.get("value") instanceof String value)) {
                throw new IllegalArgumentException("--code-map entries need domain and value");
            }
            String code = d.get("code") instanceof String c && !c.isBlank() ? c : null;
            boolean skip = Boolean.TRUE.equals(d.get("skip")) || code == null;
            m.decisions.put(key(domain, value), new Decision(domain, value, code, skip && code == null));
        }
        return m;
    }

    static String key(String domain, String value) {
        return domain + "\u0000" + Text.key(value);
    }

    /** The decision for any of the label variants of a value, or null. */
    public Decision decision(String domain, List<String> labels) {
        for (String l : labels) {
            Decision d = decisions.get(key(domain, l));
            if (d != null) {
                return d;
            }
        }
        return null;
    }

    /** Records that a decision was applied (counted once per value). */
    void used(Decision d) {
        used.merge(key(d.domain(), d.value()), 1, Integer::sum);
    }

    /** Records a value without an Ultra code; {@code decided} when the administrator chose to leave it unmapped. */
    public void gap(String domain, String value, String issueCode, boolean decided) {
        if (value == null || value.isBlank()) {
            return;
        }
        String v = Text.trimTo(value.strip(), 500);
        String k = key(domain, v);
        Decision d = decisions.get(k);
        gaps.merge(k, new Gap(domain, v, issueCode, 1, decided, d == null ? null : d.code()),
                (a, b) -> new Gap(a.domain(), a.value(), a.issueCode(), a.occurrences() + 1, a.decided() && b.decided(), a.code()));
    }

    public List<Gap> gaps() {
        return List.copyOf(gaps.values());
    }

    public int applied() {
        return used.size();
    }

    public List<Decision> decisions() {
        return List.copyOf(decisions.values());
    }

    /** Keeps decisions and remaining gaps in {@code migrate_rdlsis.code_map} for review after the migration. */
    public void persist(MapStore map) throws SQLException {
        Map<String, Object[]> rows = new LinkedHashMap<>();
        for (Decision d : decisions.values()) {
            rows.put(key(d.domain(), d.value()), new Object[]{d.domain(), d.value(), d.code(), used.getOrDefault(key(d.domain(), d.value()), 0), true});
        }
        for (Gap g : gaps.values()) {
            String k = key(g.domain(), g.value());
            Object[] r = rows.get(k);
            if (r == null) {
                rows.put(k, new Object[]{g.domain(), g.value(), null, g.occurrences(), false});
            } else {
                r[3] = (int) r[3] + g.occurrences();
            }
        }
        List<Object[]> list = new ArrayList<>(rows.values());
        for (Object[] r : list) {
            map.codeMap((String) r[0], (String) r[1], (String) r[2], (int) r[3], (boolean) r[4]);
        }
    }
}
