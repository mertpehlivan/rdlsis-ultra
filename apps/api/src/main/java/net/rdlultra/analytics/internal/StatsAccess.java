package net.rdlultra.analytics.internal;

import net.rdlultra.access.AccessService;
import net.rdlultra.access.Grant;
import net.rdlultra.access.Permission;
import net.rdlultra.shared.domain.DomainException;
import net.rdlultra.shared.security.UltraPrincipal;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.Collection;
import java.util.EnumMap;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

/**
 * Effective statistics permissions of the session: permission → scope roots (ltree paths; null =
 * whole institution). Computed from the access module's grants on every request (role and
 * appointment changes apply immediately). Privileged atoms (stats.class.s2, stats.period.freeze)
 * only count in an MFA-verified session.
 */
@Component
class StatsAccess {

    /** Resolved permissions of one caller. */
    record Caller(UltraPrincipal principal, Map<Permission, Set<String>> roots, String rootPath) {

        static final String INSTITUTION = "*";

        boolean has(Permission p) {
            return roots.containsKey(p);
        }

        boolean institutionWide(Permission p) {
            return roots.getOrDefault(p, Set.of()).contains(INSTITUTION);
        }

        boolean covers(Permission p, String path) {
            Set<String> r = roots.getOrDefault(p, Set.of());
            if (r.contains(INSTITUTION)) {
                return true;
            }
            for (String root : r) {
                if (path.equals(root) || path.startsWith(root + ".")) {
                    return true;
                }
            }
            return false;
        }

        /** Permission covers the whole enforced scope. */
        boolean coversScope(Permission p, Ctx.Scope scope) {
            if (scope.institution()) {
                return institutionWide(p);
            }
            return scope.paths().stream().allMatch(path -> covers(p, path));
        }

        /** Minimal set of scope roots (nested roots removed). */
        List<String> viewRoots() {
            List<String> r = new ArrayList<>(roots.getOrDefault(Permission.STATS_VIEW, Set.of()));
            r.sort(String::compareTo);
            List<String> out = new ArrayList<>();
            for (String p : r) {
                if (out.stream().noneMatch(o -> p.equals(o) || p.startsWith(o + "."))) {
                    out.add(p);
                }
            }
            return out;
        }
    }

    private final AccessService access;
    private final JdbcTemplate jdbc;

    StatsAccess(AccessService access, JdbcTemplate jdbc) {
        this.access = access;
        this.jdbc = jdbc;
    }

    Caller resolve(UltraPrincipal principal) {
        Map<Permission, Set<String>> roots = new EnumMap<>(Permission.class);
        Set<Grant> grants = access.grantsOf(principal.userId());
        Map<Permission, Boolean> privilegedOk = new HashMap<>();
        Set<UUID> unitIds = new LinkedHashSet<>();
        grants.forEach(g -> {
            if (g.scopeUnitId() != null) {
                unitIds.add(g.scopeUnitId());
            }
        });
        Map<UUID, String> paths = paths(unitIds);
        for (Grant g : grants) {
            Permission p = g.permission();
            if (p.privileged() && !privilegedOk.computeIfAbsent(p, x -> access.permits(principal, x, null))) {
                continue;
            }
            String root = g.institutionWide() ? Caller.INSTITUTION : paths.get(g.scopeUnitId());
            if (root != null) {
                roots.computeIfAbsent(p, x -> new LinkedHashSet<>()).add(root);
            }
        }
        return new Caller(principal, roots, rootPath().orElse(null));
    }

    Map<UUID, String> paths(Collection<UUID> ids) {
        Map<UUID, String> out = new HashMap<>();
        if (ids.isEmpty()) {
            return out;
        }
        jdbc.query("SELECT id, path::text FROM org_unit WHERE id = ANY(?::uuid[]) AND deleted_at IS NULL", rs -> {
            out.put(rs.getObject(1, UUID.class), rs.getString(2));
        }, Projector.array(ids));
        return out;
    }

    String requirePath(UUID unitId) {
        String p = paths(List.of(unitId)).get(unitId);
        if (p == null) {
            throw new DomainException.NotFound("OrgUnit", unitId);
        }
        return p;
    }

    Optional<String> rootPath() {
        List<String> r = jdbc.queryForList("SELECT path::text FROM org_unit WHERE parent_id IS NULL AND deleted_at IS NULL "
                + "ORDER BY created_at LIMIT 1", String.class);
        return r.isEmpty() ? Optional.empty() : Optional.of(r.getFirst());
    }

    /** Current unit path of a person (primary membership today), if any. */
    Optional<String> personPath(UUID personId) {
        List<String> r = jdbc.queryForList("SELECT cur_unit_path::text FROM f_data_quality WHERE person_id = ? AND cur_unit_path IS NOT NULL",
                String.class, personId);
        return r.isEmpty() ? Optional.empty() : Optional.of(r.getFirst());
    }
}
