package net.rdlultra.analytics.internal;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Small-cell protection for S2 data (istatistik.md §2.12, roller §4.5).
 *
 * <ol>
 *   <li>The table is completed: every combination of the other dimensions × every category of the
 *       sensitive dimension is present (missing = 0), so absence never discloses a value.</li>
 *   <li>Primary suppression: every cell with n &lt; k (including 0) is suppressed.</li>
 *   <li>Complementary suppression: along every line of the table (fixing all dimensions but one),
 *       a single suppressed cell could be recovered from the line total (which is public through the
 *       S0 head count or a coarser query); the smallest visible cell of that line is suppressed too.
 *       Repeated until stable.</li>
 * </ol>
 * Suppressed cells carry {@code value = null, suppressed = true}; no totals are returned.
 */
final class Privacy {

    private Privacy() {
    }

    static int suppress(List<Map<String, Object>> rows, List<String> dims, String sensitive, List<String> categories, int k) {
        // 1. complete the table
        Set<Object> cats = new LinkedHashSet<>(categories);
        rows.forEach(r -> cats.add(r.get(sensitive)));
        List<String> others = dims.stream().filter(d -> !d.equals(sensitive)).toList();
        Map<List<Object>, Map<String, Object>> cells = new LinkedHashMap<>();
        Set<List<Object>> otherKeys = new LinkedHashSet<>();
        for (Map<String, Object> r : rows) {
            List<Object> ok = new ArrayList<>();
            others.forEach(d -> ok.add(r.get(d)));
            otherKeys.add(ok);
            List<Object> key = new ArrayList<>(ok);
            key.add(r.get(sensitive));
            cells.put(key, r);
        }
        if (otherKeys.isEmpty()) {
            otherKeys.add(List.of());
        }
        List<Map<String, Object>> complete = new ArrayList<>();
        for (List<Object> ok : otherKeys) {
            for (Object cat : cats) {
                List<Object> key = new ArrayList<>(ok);
                key.add(cat);
                Map<String, Object> r = cells.get(key);
                if (r == null) {
                    r = new LinkedHashMap<>();
                    for (int i = 0; i < others.size(); i++) {
                        r.put(others.get(i), ok.get(i));
                    }
                    r.put(sensitive, cat);
                    r.put("value", 0L);
                }
                complete.add(r);
            }
        }
        rows.clear();
        rows.addAll(complete);

        // 2. primary suppression
        for (Map<String, Object> r : rows) {
            r.put("n", Defs.lng(r.get("value")));
            r.put("suppressed", Defs.lng(r.get("value")) < k);
        }
        // 3. complementary suppression along every line
        List<String> all = new ArrayList<>(others);
        all.add(sensitive);
        boolean changed = true;
        while (changed) {
            changed = false;
            for (String free : all) {
                for (List<Map<String, Object>> line : Defs.groups(rows, all, free).values()) {
                    long hidden = line.stream().filter(r -> Boolean.TRUE.equals(r.get("suppressed"))).count();
                    if (hidden == 1 && line.size() > 1) {
                        line.stream().filter(r -> !Boolean.TRUE.equals(r.get("suppressed")))
                                .min(Comparator.comparingLong(r -> Defs.lng(r.get("n"))))
                                .ifPresent(r -> r.put("suppressed", true));
                        changed = true;
                    }
                }
            }
        }
        int count = 0;
        for (Map<String, Object> r : rows) {
            if (Boolean.TRUE.equals(r.get("suppressed"))) {
                r.put("value", null);
                count++;
            }
            r.remove("n");
        }
        return count;
    }
}
