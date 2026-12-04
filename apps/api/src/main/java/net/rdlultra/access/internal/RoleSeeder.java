package net.rdlultra.access.internal;

import net.rdlultra.access.Permission;
import net.rdlultra.access.SystemRoles;
import net.rdlultra.audit.AuditEntry;
import net.rdlultra.audit.AuditLog;
import net.rdlultra.shared.domain.LocalizedText;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.core.annotation.Order;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

import java.util.Arrays;
import java.util.EnumSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.stream.Collectors;

import static net.rdlultra.access.Permission.*;

/**
 * Inserts the default roles when missing. Never overwrites an existing role: administrators own
 * them after installation (rdl-sis seeders overwrote admin changes on every start). Atoms introduced
 * later are added to existing roles exactly once by a recorded upgrade step (insert-only), so an
 * administrator's later removal is respected.
 */
@Component
@Order(10)
class RoleSeeder implements ApplicationRunner {

    private static final Set<Permission> STATS_FULL = EnumSet.of(STATS_VIEW, STATS_NAMED, STATS_CLASS_S1, STATS_BUDGET,
            STATS_CLASS_S2, STATS_COMPARE_OUT_OF_SCOPE, STATS_EXPORT, STATS_EXPORT_NAMED, STATS_TARGETS_MANAGE,
            STATS_DQ_REMIND, REPORTS_RUN);

    static final String STEP_DASHBOARD_ATOMS = "dashboard-atoms-v1";
    /** Existing installations: the system administrator role receives platform.ops.manage once (insert-only). */
    static final String STEP_OPS_ATOM = "ops-manage-v1";

    /** Columns of {@link #DASHBOARD_MATRIX} (istatistik-roller-panolar.md §4.2, roles with dashboards). */
    static final List<String> MATRIX_ROLES = List.of(SystemRoles.RECTOR, SystemRoles.VICE_RECTOR, SystemRoles.UNIT_HEAD,
            SystemRoles.UNIT_HEAD_DEPUTY, SystemRoles.DEPARTMENT_HEAD, SystemRoles.DIVISION_HEAD, SystemRoles.CENTER_DIRECTOR,
            SystemRoles.QUALITY_COORDINATOR, SystemRoles.RESEARCH_COORDINATOR, SystemRoles.TECH_TRANSFER,
            SystemRoles.INTERNATIONAL_OFFICE, SystemRoles.LIBRARY, SystemRoles.DATA_STEWARD, SystemRoles.SYSTEM_ADMIN);

    /**
     * Default dashboard visibility: A = named (view + named atoms), T = aggregate only (view atom), - = hidden.
     * P15 for deans / deputies / department heads is "§4.3" in the spec: named in scope, S0 out of scope (K21).
     * Researcher (K) and visitor (P) are served by /me/stats and /public/stats, not by dashboards.
     */
    static final Map<String, String> DASHBOARD_MATRIX = matrix(
            "P01", "A A A A A A T T T - - - - A",
            "P02", "A A A A A A A T A - - A - A",
            "P03", "A A A A A A A T A - - A - A",
            "P04", "A A A A A A A T A - - A - A",
            "P05", "A A A A A A T T A - - A - A",
            "P06", "A A A A A A A T A T A - - A",
            "P07", "A A A A A A - T - - - - - A",
            "P08", "A A A A A A A T A A A - - A",
            "P09", "A A A A A A T T T A - - - A",
            "P10", "A A A A A A A T A - A - - A",
            "P11", "A A A A A A A T A - - - - A",
            "P12", "A A A A A A - T - - - - - A",
            "P13", "A A A A A A - T T - - - - A",
            "P14", "A A A A A A A T A - - - - A",
            "P15", "A A A A A - - T T - - - - A",
            "P16", "A A T - - - - A T - - - - A",
            "P17", "A A A A A A A A A - - A A A",
            "P18", "T T T T T T - T T - - - - -",
            "P19", "A A A A A A A - A - - - - A",
            "P20", "A A A T T - - A T - - - - A");

    /** Class atoms a role needs so that its dashboards are not empty (§4.1: quality S1 aggregate, centre S1 aggregate). */
    private static final Map<String, Set<Permission>> MATRIX_SUPPORT = Map.of(
            SystemRoles.QUALITY_COORDINATOR, EnumSet.of(STATS_CLASS_S1, STATS_BUDGET, STATS_NAMED),
            SystemRoles.CENTER_DIRECTOR, EnumSet.of(STATS_CLASS_S1));

    private final RoleRepository roles;
    private final JdbcTemplate jdbc;
    private final AuditLog audit;

    RoleSeeder(RoleRepository roles, JdbcTemplate jdbc, AuditLog audit) {
        this.roles = roles;
        this.jdbc = jdbc;
        this.audit = audit;
    }

    @Override
    @Transactional
    public void run(ApplicationArguments args) {
        Set<Permission> adminPerms = EnumSet.allOf(Permission.class);
        adminPerms.remove(STATS_CLASS_S2); // K24: system admin does not see sensitive personal statistics by default
        adminPerms.removeAll(dashboardAtoms()); // dashboards come from the matrix (no P18 for the system admin)

        seed(SystemRoles.SYSTEM_ADMIN, "Sistem Yöneticisi", "System Administrator", "Sistem inzibatçısı", adminPerms);
        seed(SystemRoles.RECTOR, "Rektör", "Rector", "Rektor", STATS_FULL);
        seed(SystemRoles.VICE_RECTOR, "Rektör Yardımcısı", "Vice-Rector", "Prorektor", STATS_FULL);
        seed(SystemRoles.UNIT_HEAD, "Dekan / Müdür", "Dean / Director", "Dekan / Direktor", STATS_FULL);
        seed(SystemRoles.UNIT_HEAD_DEPUTY, "Dekan / Müdür Yardımcısı", "Vice-Dean / Deputy Director",
                "Dekan müavini", EnumSet.of(STATS_VIEW, STATS_NAMED, STATS_CLASS_S1, STATS_COMPARE_OUT_OF_SCOPE,
                        STATS_EXPORT, STATS_DQ_REMIND, REPORTS_RUN));
        seed(SystemRoles.DEPARTMENT_HEAD, "Bölüm Başkanı", "Head of Department", "Kafedra müdiri",
                EnumSet.of(STATS_VIEW, STATS_NAMED, STATS_CLASS_S1, STATS_BUDGET, STATS_COMPARE_OUT_OF_SCOPE,
                        STATS_EXPORT, STATS_EXPORT_NAMED, STATS_DQ_REMIND, REPORTS_RUN));
        seed(SystemRoles.DIVISION_HEAD, "Anabilim Dalı Başkanı", "Head of Division", "Bölmə müdiri",
                EnumSet.of(STATS_VIEW, STATS_NAMED, STATS_CLASS_S1, STATS_COMPARE_OUT_OF_SCOPE, STATS_EXPORT,
                        STATS_DQ_REMIND));
        seed(SystemRoles.CENTER_DIRECTOR, "Araştırma Merkezi Müdürü", "Research Centre Director",
                "Tədqiqat mərkəzinin müdiri", EnumSet.of(STATS_VIEW, STATS_NAMED, STATS_EXPORT));
        seed(SystemRoles.QUALITY_COORDINATOR, "Kalite Koordinatörü", "Quality Coordinator", "Keyfiyyət koordinatoru",
                EnumSet.of(STATS_VIEW, STATS_CLASS_S2, STATS_EXPORT, STATS_PERIOD_FREEZE, STATS_TARGETS_MANAGE,
                        STATS_DQ_REMIND, REPORTS_RUN));
        seed(SystemRoles.RESEARCH_COORDINATOR, "Araştırma Koordinatörü", "Research Coordinator",
                "Tədqiqat koordinatoru", EnumSet.of(STATS_VIEW, STATS_NAMED, STATS_CLASS_S1, STATS_BUDGET,
                        STATS_EXPORT, STATS_EXPORT_NAMED, STATS_DQ_REMIND, REPORTS_RUN));
        seed(SystemRoles.TECH_TRANSFER, "Teknoloji Transfer Ofisi", "Technology Transfer Office",
                "Texnologiya transferi ofisi", EnumSet.of(STATS_VIEW, STATS_NAMED, STATS_CLASS_S1, STATS_EXPORT));
        seed(SystemRoles.INTERNATIONAL_OFFICE, "Uluslararası İlişkiler Ofisi", "International Office",
                "Beynəlxalq əlaqələr ofisi", EnumSet.of(STATS_VIEW, STATS_NAMED, STATS_EXPORT));
        seed(SystemRoles.LIBRARY, "Kütüphane ve Açık Bilim", "Library and Open Science", "Kitabxana və açıq elm",
                EnumSet.of(STATS_VIEW, STATS_NAMED, STATS_CLASS_S1, STATS_EXPORT));
        seed(SystemRoles.DATA_STEWARD, "Veri Sorumlusu", "Data Steward", "Məlumat məsulu",
                EnumSet.of(STATS_VIEW, STATS_NAMED, STATS_CLASS_S1, STATS_DQ_REMIND));
        seed(SystemRoles.RESEARCHER, "Araştırmacı", "Researcher", "Tədqiqatçı", EnumSet.noneOf(Permission.class));

        upgradeOnce();
        addOnce(STEP_OPS_ATOM, SystemRoles.SYSTEM_ADMIN, PLATFORM_OPS_MANAGE,
                "kurulum-yonetimi.md §2: system operations atom for the system administrator");
    }

    /**
     * Adds one atom to one role exactly once per installation (recorded in access_seed_step). New installations already
     * get it from {@link #seed}; an administrator's later removal is respected because the step never runs again.
     */
    private void addOnce(String step, String roleCode, Permission atom, String reason) {
        Integer done = jdbc.queryForObject("SELECT count(*) FROM access_seed_step WHERE code = ?", Integer.class, step);
        if (done != null && done > 0) {
            return;
        }
        roles.findByCode(roleCode).ifPresent(r -> {
            if (!r.getPermissions().contains(atom.code())) {
                Set<String> merged = new TreeSet<>(r.getPermissions());
                merged.add(atom.code());
                r.update(r.getName(), r.getDescription(), merged);
                roles.save(r);
                audit.record(AuditEntry.of("role.upgrade", "Role", r.getCode())
                        .withChanges(Map.of("step", step, "added", List.of(atom.code())))
                        .withReason(reason));
            }
        });
        jdbc.update("INSERT INTO access_seed_step (code, applied_at) VALUES (?, now()) ON CONFLICT DO NOTHING", step);
    }

    private void seed(String code, String tr, String en, String az, Set<Permission> perms) {
        if (roles.findByCode(code).isPresent()) {
            return;
        }
        Set<Permission> all = EnumSet.copyOf(perms.isEmpty() ? EnumSet.noneOf(Permission.class) : perms);
        all.addAll(matrixAtoms(code));
        Set<String> codes = all.stream().map(Permission::code).collect(Collectors.toSet());
        roles.save(new Role(code, LocalizedText.of(tr, en, az), null, true, codes));
    }

    /**
     * Step {@value #STEP_DASHBOARD_ATOMS}: existing installations get the dashboard atoms once. System roles
     * receive their matrix atoms; custom roles with stats.view keep their previous behaviour (every dashboard,
     * named where they had the named level).
     */
    private void upgradeOnce() {
        Integer done = jdbc.queryForObject("SELECT count(*) FROM access_seed_step WHERE code = ?", Integer.class,
                STEP_DASHBOARD_ATOMS);
        if (done != null && done > 0) {
            return;
        }
        for (Role r : roles.findAllActive()) {
            Set<String> current = r.getPermissions();
            Set<Permission> add = EnumSet.noneOf(Permission.class);
            if (DASHBOARD_MATRIX_ROLE_INDEX.containsKey(r.getCode())) {
                add.addAll(matrixAtoms(r.getCode()));
            } else if (current.contains(STATS_VIEW.code())) {
                for (int i = 1; i <= 20; i++) {
                    String id = String.format("P%02d", i);
                    add.add(Permission.dashboardView(id));
                    if (current.contains(STATS_NAMED.code())) {
                        add.add(Permission.dashboardNamed(id));
                    }
                }
            }
            Set<String> merged = new TreeSet<>(current);
            add.forEach(p -> merged.add(p.code()));
            if (!merged.equals(new TreeSet<>(current))) {
                r.update(r.getName(), r.getDescription(), merged);
                roles.save(r);
                Set<String> added = new TreeSet<>(merged);
                added.removeAll(current);
                audit.record(AuditEntry.of("role.upgrade", "Role", r.getCode())
                        .withChanges(Map.of("step", STEP_DASHBOARD_ATOMS, "added", List.copyOf(added)))
                        .withReason("istatistik-roller-panolar.md §4.2 default dashboard matrix"));
            }
        }
        jdbc.update("INSERT INTO access_seed_step (code, applied_at) VALUES (?, now()) ON CONFLICT DO NOTHING",
                STEP_DASHBOARD_ATOMS);
    }

    private static final Map<String, Integer> DASHBOARD_MATRIX_ROLE_INDEX = index();

    private static Map<String, Integer> index() {
        Map<String, Integer> m = new LinkedHashMap<>();
        for (int i = 0; i < MATRIX_ROLES.size(); i++) {
            m.put(MATRIX_ROLES.get(i), i);
        }
        return m;
    }

    /** Atoms of a role from the matrix (dashboard view/named + supporting class atoms); empty for other roles. */
    static Set<Permission> matrixAtoms(String roleCode) {
        Set<Permission> out = EnumSet.noneOf(Permission.class);
        Integer col = DASHBOARD_MATRIX_ROLE_INDEX.get(roleCode);
        if (col == null) {
            return out;
        }
        DASHBOARD_MATRIX.forEach((dashboard, row) -> {
            String level = row.split(" ")[col];
            if (level.equals("A") || level.equals("T")) {
                out.add(Permission.dashboardView(dashboard));
            }
            if (level.equals("A")) {
                out.add(Permission.dashboardNamed(dashboard));
            }
        });
        out.addAll(MATRIX_SUPPORT.getOrDefault(roleCode, Set.of()));
        return out;
    }

    private static Set<Permission> dashboardAtoms() {
        Set<Permission> out = EnumSet.noneOf(Permission.class);
        for (Permission p : Permission.values()) {
            if (p.code().startsWith("stats.dashboard.")) {
                out.add(p);
            }
        }
        return out;
    }

    private static Map<String, String> matrix(String... kv) {
        Map<String, String> m = new LinkedHashMap<>();
        for (int i = 0; i < kv.length; i += 2) {
            if (kv[i + 1].split(" ").length != MATRIX_ROLES.size()) {
                throw new IllegalStateException("matrix row " + kv[i]);
            }
            m.put(kv[i], kv[i + 1]);
        }
        return m;
    }

    static Set<String> allCodes() {
        return Arrays.stream(Permission.values()).map(Permission::code).collect(Collectors.toSet());
    }
}
