package net.rdlultra.migrate.migrate;

import net.rdlultra.migrate.Db;
import net.rdlultra.migrate.Json;
import net.rdlultra.migrate.Text;

import java.sql.SQLException;
import java.time.LocalDate;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.Deque;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/**
 * academic_units → org_unit. UUIDs are kept. The ltree path is rebuilt from the parent chain
 * (labels = unit id hex without dashes, as Ultra's OrgUnit does). Siblings with the same folded
 * Turkish name and type are rdl-sis duplicates: the one with most people is canonical, the others
 * are migrated as ended units (valid_to = migration date − 1) with a MERGE lineage record, their
 * people and sub-units move to the canonical unit — exactly what Ultra's own unit merge does.
 */
final class UnitPhase {

    static final String PHASE = "units";
    private final Ctx ctx;

    UnitPhase(Ctx ctx) {
        this.ctx = ctx;
    }

    record U(UUID id, String nameTr, String nameEn, String nameAz, String rdlType, UUID parent) {
    }

    void run() throws SQLException {
        ctx.issues.phase(PHASE);
        Map<UUID, U> units = new LinkedHashMap<>();
        for (Map<String, Object> r : ctx.src.units) {
            UUID id = Db.uuid(r.get("id"));
            units.put(id, new U(id, Db.str(r.get("name_tr")), Db.str(r.get("name_en")), Db.str(r.get("name_az")),
                    Db.str(r.get("type")), Db.uuid(r.get("parent_id"))));
        }
        Map<UUID, Integer> people = new HashMap<>();
        for (Map<String, Object> u : ctx.src.users) {
            UUID unit = Db.uuid(u.get("unit_id"));
            if (unit != null) {
                people.merge(unit, 1, Integer::sum);
            }
        }
        // children + roots (unknown parent or cycle → root, reported)
        Map<UUID, List<U>> children = new HashMap<>();
        List<U> roots = new ArrayList<>();
        for (U u : units.values()) {
            if (u.parent() == null || !units.containsKey(u.parent()) || cyclic(u, units)) {
                if (u.parent() != null) {
                    ctx.issues.warning("unit", u.id(), "parent_id", "PARENT_MISSING_OR_CYCLE", u.parent(),
                            "migrated as a root unit");
                }
                roots.add(u);
            } else {
                children.computeIfAbsent(u.parent(), k -> new ArrayList<>()).add(u);
            }
        }
        Set<String> slugs = new HashSet<>(Db.rows(ctx.target, "select slug from org_unit where deleted_at is null")
                .stream().map(m -> (String) m.get("slug")).toList());
        Set<String> publicIds = publicIds("org_unit");

        Map<UUID, String> ultraType = new HashMap<>();
        Map<UUID, String> path = new HashMap<>();
        Map<UUID, UUID> lineage = new LinkedHashMap<>();
        Deque<List<U>> level = new ArrayDeque<>();
        level.add(roots);
        // breadth-first so parents (and their canonical decision) precede children
        while (!level.isEmpty()) {
            List<U> siblings = level.poll();
            // duplicate detection among siblings that end up under the same canonical parent
            Map<String, List<U>> groups = new LinkedHashMap<>();
            for (U u : siblings) {
                String type = type(u, units, ultraType);
                ultraType.put(u.id(), type);
                UUID parent = ctx.canonicalUnit(u.parent());
                groups.computeIfAbsent(parent + "|" + type + "|" + Text.key(u.nameTr()), k -> new ArrayList<>()).add(u);
            }
            List<U> next = new ArrayList<>();
            for (List<U> g : groups.values()) {
                g.sort(Comparator.comparing((U u) -> -people.getOrDefault(u.id(), 0))
                        .thenComparing(u -> -children.getOrDefault(u.id(), List.of()).size())
                        .thenComparing(u -> u.id().toString()));
                U canonical = g.getFirst();
                for (U u : g) {
                    ctx.unitCanonical.put(u.id(), canonical.id());
                    if (u != canonical) {
                        lineage.put(u.id(), canonical.id());
                    }
                }
                for (U u : g) {
                    write(u, ultraType.get(u.id()), u == canonical ? null : canonical, path, slugs, publicIds);
                    next.addAll(children.getOrDefault(u.id(), List.of()));
                }
            }
            // children of every member of a group are placed under the canonical unit
            Map<UUID, List<U>> byParent = new LinkedHashMap<>();
            for (U c : next) {
                byParent.computeIfAbsent(ctx.canonicalUnit(c.parent()), k -> new ArrayList<>()).add(c);
            }
            byParent.values().forEach(level::add);
        }
        for (Map.Entry<UUID, UUID> e : lineage.entrySet()) {
            Map<String, Object> payload = Map.of("pred", e.getKey().toString(), "succ", e.getValue().toString(),
                    "date", ctx.settings.migrationDate.toString());
            ctx.sync(PHASE, "unit_lineage", e.getKey().toString(), "unit_lineage", payload,
                    Text.nameUuid("unit_lineage", e.getKey().toString()), new Ctx.Writer() {
                        @Override
                        public void insert(UUID id) throws SQLException {
                            Db.update(ctx.target, """
                                    insert into unit_lineage (id, predecessor_id, successor_id, kind, effective_date, note, created_at)
                                    values (?,?,?,'MERGE',?,?,?)""", id, e.getKey(), e.getValue(), ctx.settings.migrationDate,
                                    "rdl-sis duplicate unit merged during migration", ctx.now);
                        }

                        @Override
                        public void update(UUID id) throws SQLException {
                            Db.update(ctx.target, "update unit_lineage set successor_id = ?, effective_date = ? where id = ?",
                                    e.getValue(), ctx.settings.migrationDate, id);
                        }
                    });
            ctx.issues.warning("unit", e.getKey(), "name_tr", "DUPLICATE_UNIT_MERGED", units.get(e.getKey()).nameTr(),
                    "merged into " + e.getValue());
        }
        ctx.commitNow();
    }

    private boolean cyclic(U u, Map<UUID, U> units) {
        Set<UUID> seen = new HashSet<>();
        UUID p = u.parent();
        while (p != null) {
            if (!seen.add(p) || p.equals(u.id())) {
                return true;
            }
            U pu = units.get(p);
            p = pu == null ? null : pu.parent();
        }
        return false;
    }

    private String type(U u, Map<UUID, U> units, Map<UUID, String> resolved) {
        Mapping.Lookup l = ctx.mapping.person("unitTypes", u.rdlType());
        String t = l.code();
        if (t == null) {
            ctx.issues.warning("unit", u.id(), "type", "UNKNOWN_UNIT_TYPE", u.rdlType(), "migrated as core:administrative_unit");
            t = "core:administrative_unit";
        }
        if ("DEPARTMENT".equals(u.rdlType()) && u.parent() != null && units.containsKey(u.parent())
                && "DEPARTMENT".equals(units.get(u.parent()).rdlType())) {
            t = (String) ctx.mapping.person.get("departmentUnderDepartment");
            ctx.issues.info("unit", u.id(), "type", "DEPARTMENT_UNDER_DEPARTMENT_AS_DIVISION", t);
        }
        if (!ctx.ref.exists("unit_type", t)) {
            ctx.issues.unmappable("unit", u.id(), "type", "UNIT_TYPE_NOT_IN_ULTRA", t);
        }
        return t;
    }

    private void write(U u, String type, U canonical, Map<UUID, String> path, Set<String> slugs, Set<String> publicIds)
            throws SQLException {
        UUID parent = ctx.canonicalUnit(u.parent());
        if (parent != null && parent.equals(u.id())) {
            parent = null;
        }
        String label = u.id().toString().replace("-", "");
        String p = parent == null || path.get(parent) == null ? label : path.get(parent) + "." + label;
        path.put(u.id(), p);
        Map<String, Object> name = new LinkedHashMap<>();
        name.put("tr", u.nameTr() == null ? u.nameEn() : u.nameTr());
        if (u.nameEn() != null) {
            name.put("en", u.nameEn());
        }
        if (u.nameAz() != null) {
            name.put("az", u.nameAz());
        }
        if (u.nameEn() == null) {
            ctx.issues.incomplete("unit", u.id(), "name.en", "MISSING_TRANSLATION");
        }
        if (u.nameAz() == null) {
            ctx.issues.add("unit", u.id(), "name.az", "MISSING_TRANSLATION_AZ", net.rdlultra.migrate.Issues.Severity.INFO,
                    null, "rdl-sis units had no az name");
        }
        LocalDate validTo = canonical == null ? null : ctx.settings.migrationDate.minusDays(1);
        UUID parentFinal = parent;
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("name", name);
        payload.put("type", type);
        payload.put("parent", parentFinal == null ? null : parentFinal.toString());
        payload.put("path", p);
        payload.put("validTo", validTo == null ? null : validTo.toString());
        ctx.sync(PHASE, "unit", u.id().toString(), "org_unit", payload, u.id(), new Ctx.Writer() {
            @Override
            public void insert(UUID id) throws SQLException {
                String base = Text.slugify(String.valueOf(name.get("tr")), 120);
                String slug = unique(base, slugs);
                Db.update(ctx.target, """
                        insert into org_unit (id, version, created_at, updated_at, public_id, slug, name, unit_type, parent_id, path,
                          sort_order, valid_to) values (?,0,?,?,?,?,?::jsonb,?,?,?::ltree,0,?)""",
                        id, ctx.now, ctx.now, publicId(publicIds), slug, Json.write(name), type, parentFinal, p, validTo);
            }

            @Override
            public void update(UUID id) throws SQLException {
                Db.update(ctx.target, """
                        update org_unit set name = ?::jsonb, unit_type = ?, parent_id = ?, path = ?::ltree, valid_to = ?, updated_at = ?
                        where id = ?""", Json.write(name), type, parentFinal, p, validTo, ctx.now, id);
            }
        });
    }

    static String unique(String base, Set<String> taken) {
        String candidate = base;
        for (int i = 2; taken.contains(candidate); i++) {
            candidate = base + "-" + i;
        }
        taken.add(candidate);
        return candidate;
    }

    Set<String> publicIds(String table) throws SQLException {
        return new HashSet<>(Db.rows(ctx.target, "select public_id from " + table).stream().map(m -> (String) m.get("public_id")).toList());
    }

    static String publicId(Set<String> taken) {
        String p;
        do {
            p = Text.newPublicId();
        } while (!taken.add(p));
        return p;
    }
}
