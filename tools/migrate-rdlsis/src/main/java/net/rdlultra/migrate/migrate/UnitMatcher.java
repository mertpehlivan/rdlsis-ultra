package net.rdlultra.migrate.migrate;

import net.rdlultra.migrate.Db;
import net.rdlultra.migrate.Text;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * Resolves rdl-sis free-text unit names (researcher_profiles.faculty/department/division, form
 * fields) to migrated units. A name resolves only when it is unambiguous, optionally narrowed by
 * the parent chain (division within department within faculty). Never fuzzy.
 */
final class UnitMatcher {

    private final Map<String, List<UUID>> byName = new HashMap<>();
    private final Map<UUID, UUID> parent = new HashMap<>();
    private final Ctx ctx;

    UnitMatcher(Ctx ctx) {
        this.ctx = ctx;
        for (Map<String, Object> u : ctx.src.units) {
            UUID id = Db.uuid(u.get("id"));
            UUID canonical = ctx.canonicalUnit(id);
            if (canonical == null) {
                continue;
            }
            parent.put(id, Db.uuid(u.get("parent_id")));
            for (String col : List.of("name_tr", "name_en", "name_az")) {
                String n = Db.str(u.get(col));
                if (n != null) {
                    List<UUID> l = byName.computeIfAbsent(Text.key(n), k -> new ArrayList<>());
                    if (!l.contains(id)) {
                        l.add(id);
                    }
                }
            }
        }
    }

    /** Deepest resolvable unit for (faculty, department, division); canonical id or null. */
    UUID resolve(String faculty, String department, String division) {
        UUID f = unique(faculty, null);
        UUID d = unique(department, f);
        UUID v = unique(division, d != null ? d : f);
        UUID best = v != null ? v : d != null ? d : f;
        return best == null ? null : ctx.canonicalUnit(best);
    }

    private UUID unique(String name, UUID within) {
        if (name == null || name.isBlank()) {
            return null;
        }
        List<UUID> hits = byName.getOrDefault(Text.key(name), List.of());
        if (within != null) {
            List<UUID> narrowed = hits.stream().filter(h -> isUnder(h, within)).toList();
            if (!narrowed.isEmpty()) {
                hits = narrowed;
            }
        }
        // duplicates of one canonical unit count as one hit
        List<UUID> canonical = hits.stream().map(ctx::canonicalUnit).distinct().toList();
        return canonical.size() == 1 ? hits.getFirst() : null;
    }

    private boolean isUnder(UUID unit, UUID ancestor) {
        UUID p = parent.get(unit);
        UUID canonicalAncestor = ctx.canonicalUnit(ancestor);
        for (int i = 0; p != null && i < 50; i++) {
            if (p.equals(ancestor) || canonicalAncestor != null && canonicalAncestor.equals(ctx.canonicalUnit(p))) {
                return true;
            }
            p = parent.get(p);
        }
        return false;
    }
}
