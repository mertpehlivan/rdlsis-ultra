package net.rdlultra.access;

import java.util.Arrays;
import java.util.Optional;

/**
 * Permission atoms. Code-defined (they gate code paths); roles are DB-defined sets of these
 * atoms and are editable by administrators. {@code privileged} atoms require MFA.
 * Statistics atoms follow docs/spec/istatistik-roller-panolar.md §7.
 */
public enum Permission {

    // platform & system
    PLATFORM_SETTINGS_MANAGE("platform.settings.manage", true),
    AUDIT_VIEW("audit.view", true),
    USERS_MANAGE("identity.users.manage", true),
    ROLES_MANAGE("access.roles.manage", true),
    IMPERSONATE("access.impersonate", true),
    EVENTS_MANAGE("platform.events.manage", true),
    /** System operations through the host agent (kurulum-yonetimi.md §2, §10): status, restart, backups, approvals. */
    PLATFORM_OPS_MANAGE("platform.ops.manage", true),

    // master data
    ORG_UNITS_MANAGE("org.units.manage", true),
    PEOPLE_MANAGE("people.manage", true),
    REFERENCE_MANAGE("reference.manage", true),
    FORMS_MANAGE("forms.manage", true),
    TRANSLATIONS_MANAGE("i18n.manage", true),

    // scholarly records
    RECORDS_MANAGE("records.manage", true),
    INGESTION_MANAGE("ingestion.manage", true),

    // public site & communication
    PUBLICSITE_MANAGE("publicsite.manage", true),
    COMMUNICATION_MANAGE("communication.manage", true),
    SUPPORT_MANAGE("support.manage", false),

    // statistics (scope-aware). Security review L11: named rows (A level), named exports and S1 (institution-internal)
    // data are personal or confidential data in bulk — privileged, i.e. only in an MFA-verified session.
    STATS_VIEW("stats.view", false),
    STATS_NAMED("stats.level.named", true),
    STATS_CLASS_S1("stats.class.s1", true),
    STATS_BUDGET("stats.class.s1.budget", false),
    STATS_CLASS_S2("stats.class.s2", true),
    STATS_COMPARE_OUT_OF_SCOPE("stats.compare.outofscope.s0", false),
    STATS_EXPORT("stats.export", false),
    STATS_EXPORT_NAMED("stats.export.named", true),
    STATS_PERIOD_FREEZE("stats.period.freeze", true),
    STATS_TARGETS_MANAGE("stats.targets.manage", false),
    STATS_DQ_REMIND("stats.dq.remind", false),
    REPORTS_RUN("reports.run", false),

    // dashboard atoms (istatistik-roller-panolar.md §4.2, §7): view = the dashboard is visible (aggregate level T);
    // named = named rows (level A) on that dashboard, effective only together with stats.level.named in scope
    STATS_DASHBOARD_P01_VIEW("stats.dashboard.p01.view", false),
    STATS_DASHBOARD_P01_NAMED("stats.dashboard.p01.named", false),
    STATS_DASHBOARD_P02_VIEW("stats.dashboard.p02.view", false),
    STATS_DASHBOARD_P02_NAMED("stats.dashboard.p02.named", false),
    STATS_DASHBOARD_P03_VIEW("stats.dashboard.p03.view", false),
    STATS_DASHBOARD_P03_NAMED("stats.dashboard.p03.named", false),
    STATS_DASHBOARD_P04_VIEW("stats.dashboard.p04.view", false),
    STATS_DASHBOARD_P04_NAMED("stats.dashboard.p04.named", false),
    STATS_DASHBOARD_P05_VIEW("stats.dashboard.p05.view", false),
    STATS_DASHBOARD_P05_NAMED("stats.dashboard.p05.named", false),
    STATS_DASHBOARD_P06_VIEW("stats.dashboard.p06.view", false),
    STATS_DASHBOARD_P06_NAMED("stats.dashboard.p06.named", false),
    STATS_DASHBOARD_P07_VIEW("stats.dashboard.p07.view", false),
    STATS_DASHBOARD_P07_NAMED("stats.dashboard.p07.named", false),
    STATS_DASHBOARD_P08_VIEW("stats.dashboard.p08.view", false),
    STATS_DASHBOARD_P08_NAMED("stats.dashboard.p08.named", false),
    STATS_DASHBOARD_P09_VIEW("stats.dashboard.p09.view", false),
    STATS_DASHBOARD_P09_NAMED("stats.dashboard.p09.named", false),
    STATS_DASHBOARD_P10_VIEW("stats.dashboard.p10.view", false),
    STATS_DASHBOARD_P10_NAMED("stats.dashboard.p10.named", false),
    STATS_DASHBOARD_P11_VIEW("stats.dashboard.p11.view", false),
    STATS_DASHBOARD_P11_NAMED("stats.dashboard.p11.named", false),
    STATS_DASHBOARD_P12_VIEW("stats.dashboard.p12.view", false),
    STATS_DASHBOARD_P12_NAMED("stats.dashboard.p12.named", false),
    STATS_DASHBOARD_P13_VIEW("stats.dashboard.p13.view", false),
    STATS_DASHBOARD_P13_NAMED("stats.dashboard.p13.named", false),
    STATS_DASHBOARD_P14_VIEW("stats.dashboard.p14.view", false),
    STATS_DASHBOARD_P14_NAMED("stats.dashboard.p14.named", false),
    STATS_DASHBOARD_P15_VIEW("stats.dashboard.p15.view", false),
    STATS_DASHBOARD_P15_NAMED("stats.dashboard.p15.named", false),
    STATS_DASHBOARD_P16_VIEW("stats.dashboard.p16.view", false),
    STATS_DASHBOARD_P16_NAMED("stats.dashboard.p16.named", false),
    STATS_DASHBOARD_P17_VIEW("stats.dashboard.p17.view", false),
    STATS_DASHBOARD_P17_NAMED("stats.dashboard.p17.named", false),
    STATS_DASHBOARD_P18_VIEW("stats.dashboard.p18.view", false),
    STATS_DASHBOARD_P18_NAMED("stats.dashboard.p18.named", false),
    STATS_DASHBOARD_P19_VIEW("stats.dashboard.p19.view", false),
    STATS_DASHBOARD_P19_NAMED("stats.dashboard.p19.named", false),
    STATS_DASHBOARD_P20_VIEW("stats.dashboard.p20.view", false),
    STATS_DASHBOARD_P20_NAMED("stats.dashboard.p20.named", false);

    private final String code;
    private final boolean privileged;

    Permission(String code, boolean privileged) {
        this.code = code;
        this.privileged = privileged;
    }

    public String code() {
        return code;
    }

    public boolean privileged() {
        return privileged;
    }

    /** View atom of dashboard {@code P01}…{@code P20}. */
    public static Permission dashboardView(String dashboardId) {
        return valueOf("STATS_DASHBOARD_" + dashboardId.toUpperCase(java.util.Locale.ROOT) + "_VIEW");
    }

    /** Named-level atom of dashboard {@code P01}…{@code P20}. */
    public static Permission dashboardNamed(String dashboardId) {
        return valueOf("STATS_DASHBOARD_" + dashboardId.toUpperCase(java.util.Locale.ROOT) + "_NAMED");
    }

    public static Optional<Permission> fromCode(String code) {
        return Arrays.stream(values()).filter(p -> p.code.equals(code)).findFirst();
    }
}
