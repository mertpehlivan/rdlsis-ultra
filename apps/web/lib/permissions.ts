import type { GrantView, Me } from "@/lib/api/types";

/**
 * Permission atoms known to this client (mirror of net.rdlultra.access.Permission).
 * The value is the message key under `permissions.*` (dots are not allowed in message keys).
 * Codes the server adds later still render (raw code) and land in the "other" area.
 */
export const PERMISSION_KEYS = {
  "platform.settings.manage": "platformSettingsManage",
  "platform.ops.manage": "platformOpsManage",
  "audit.view": "auditView",
  "platform.events.manage": "platformEventsManage",
  "identity.users.manage": "identityUsersManage",
  "access.roles.manage": "accessRolesManage",
  "access.impersonate": "accessImpersonate",
  "org.units.manage": "orgUnitsManage",
  "people.manage": "peopleManage",
  "reference.manage": "referenceManage",
  "forms.manage": "formsManage",
  "i18n.manage": "i18nManage",
  "records.manage": "recordsManage",
  "ingestion.manage": "ingestionManage",
  "publicsite.manage": "publicsiteManage",
  "communication.manage": "communicationManage",
  "support.manage": "supportManage",
  "stats.view": "statsView",
  "stats.level.named": "statsLevelNamed",
  "stats.class.s1": "statsClassS1",
  "stats.class.s1.budget": "statsClassS1Budget",
  "stats.class.s2": "statsClassS2",
  "stats.compare.outofscope.s0": "statsCompareOutOfScope",
  "stats.export": "statsExport",
  "stats.export.named": "statsExportNamed",
  "stats.period.freeze": "statsPeriodFreeze",
  "stats.targets.manage": "statsTargetsManage",
  "stats.dq.remind": "statsDqRemind",
  "reports.run": "reportsRun",
} as const;

export type KnownPermission = keyof typeof PERMISSION_KEYS;
export type PermissionMessageKey = (typeof PERMISSION_KEYS)[KnownPermission];

export function isKnownPermission(code: string): code is KnownPermission {
  return Object.hasOwn(PERMISSION_KEYS, code);
}

export const PERMISSION_AREAS = [
  "system",
  "accounts",
  "masterData",
  "records",
  "publicSite",
  "statistics",
  "other",
] as const;
export type PermissionArea = (typeof PERMISSION_AREAS)[number];

const AREA_BY_PERMISSION: Record<KnownPermission, PermissionArea> = {
  "platform.settings.manage": "system",
  "platform.ops.manage": "system",
  "audit.view": "system",
  "platform.events.manage": "system",
  "identity.users.manage": "accounts",
  "access.roles.manage": "accounts",
  "access.impersonate": "accounts",
  "org.units.manage": "masterData",
  "people.manage": "masterData",
  "reference.manage": "masterData",
  "forms.manage": "masterData",
  "i18n.manage": "masterData",
  "records.manage": "records",
  "ingestion.manage": "records",
  "publicsite.manage": "publicSite",
  "communication.manage": "publicSite",
  "support.manage": "publicSite",
  "stats.view": "statistics",
  "stats.level.named": "statistics",
  "stats.class.s1": "statistics",
  "stats.class.s1.budget": "statistics",
  "stats.class.s2": "statistics",
  "stats.compare.outofscope.s0": "statistics",
  "stats.export": "statistics",
  "stats.export.named": "statistics",
  "stats.period.freeze": "statistics",
  "stats.targets.manage": "statistics",
  "stats.dq.remind": "statistics",
  "reports.run": "statistics",
};

/**
 * Dashboard atoms (istatistik-roller-panolar §4.2, §7): stats.dashboard.pNN.view opens dashboard PNN
 * (aggregate level T); stats.dashboard.pNN.named adds named rows (level A) together with stats.level.named.
 * They are code-defined on the server (P01–P20) and parsed here instead of being listed one by one.
 */
const DASHBOARD_ATOM = /^stats\.dashboard\.p(\d{2})\.(view|named)$/;

export function dashboardAtom(code: string): { dashboard: string; kind: "view" | "named" } | null {
  const m = DASHBOARD_ATOM.exec(code);
  return m ? { dashboard: `P${m[1]}`, kind: m[2] === "named" ? "named" : "view" } : null;
}

export function areaOf(code: string): PermissionArea {
  if (isKnownPermission(code)) return AREA_BY_PERMISSION[code];
  return dashboardAtom(code) ? "statistics" : "other";
}

export const PERMISSION = {
  settings: "platform.settings.manage",
  /** System operations (backups, agent jobs, approvals): privileged, MFA-verified session. */
  ops: "platform.ops.manage",
  users: "identity.users.manage",
  roles: "access.roles.manage",
  audit: "audit.view",
  units: "org.units.manage",
  people: "people.manage",
  reference: "reference.manage",
  forms: "forms.manage",
  ingestion: "ingestion.manage",
  publicsite: "publicsite.manage",
  communication: "communication.manage",
  support: "support.manage",
  statsView: "stats.view",
  statsFreeze: "stats.period.freeze",
  reports: "reports.run",
} as const satisfies Record<string, KnownPermission>;

export function hasPermission(me: Pick<Me, "grants"> | null | undefined, code: string): boolean {
  return !!me?.grants.some((g: GrantView) => g.permission === code);
}

/** True when the permission is granted without a unit scope (institution-wide). */
export function hasInstitutionWide(me: Pick<Me, "grants"> | null | undefined, code: string): boolean {
  return !!me?.grants.some((g: GrantView) => g.permission === code && g.scopeUnitId === null);
}

/* ---------- panel navigation ---------- */

export type NavIcon =
  | "overview"
  | "cv"
  | "inbox"
  | "account"
  | "security"
  | "institution"
  | "users"
  | "roles"
  | "audit"
  | "units"
  | "people"
  | "reference"
  | "forms"
  | "maw"
  | "cmsPages"
  | "redirects"
  | "stats"
  | "myStats"
  | "analytics"
  | "periods"
  | "reports"
  | "exchangeRates"
  | "support"
  | "notificationPrefs"
  | "joinRequests"
  | "supportDesk"
  | "campaigns"
  | "backups"
  | "systemOverview"
  | "systemServices"
  | "systemMaintenance"
  | "systemDiagnostics"
  | "systemJobs"
  | "systemApprovals";

export interface NavItem {
  href: string;
  labelKey: NavIcon;
  icon: NavIcon;
  permission?: KnownPermission;
  /** Shown only when the account is linked to a person record. */
  requiresPerson?: boolean;
  /** Also shown, without `permission`, to accounts linked to a person record (e.g. the own academic CV report). */
  orPerson?: boolean;
  /** Lists the CV record types (grouped) under the item in the sidebar; kept only for accounts linked to a person. */
  recordTypes?: boolean;
}

export interface NavSection {
  key: "personal" | "statistics" | "administration" | "system" | "masterData" | "integrations" | "publicSite" | "services";
  items: NavItem[];
}

export const ADMIN_SECTIONS: readonly NavSection["key"][] = [
  "statistics",
  "administration",
  "system",
  "masterData",
  "integrations",
  "publicSite",
  "services",
];

export const PANEL_NAV: NavSection[] = [
  {
    key: "personal",
    items: [
      { href: "/panel", labelKey: "overview", icon: "overview" },
      { href: "/panel/cv", labelKey: "cv", icon: "cv", recordTypes: true },
      { href: "/panel/cv/inbox", labelKey: "inbox", icon: "inbox" },
      { href: "/panel/cv/join-requests", labelKey: "joinRequests", icon: "joinRequests", requiresPerson: true },
      { href: "/panel/me/stats", labelKey: "myStats", icon: "myStats", requiresPerson: true },
      { href: "/panel/support", labelKey: "support", icon: "support" },
      { href: "/panel/account", labelKey: "account", icon: "account" },
      { href: "/panel/account/notifications", labelKey: "notificationPrefs", icon: "notificationPrefs" },
      { href: "/panel/account/security", labelKey: "security", icon: "security" },
    ],
  },
  {
    key: "statistics",
    items: [
      { href: "/panel/stats", labelKey: "stats", icon: "stats", permission: PERMISSION.statsView },
      // Report centre: unit and official reports need reports.run (+ stats.view); the own academic CV only a person link.
      { href: "/panel/reports", labelKey: "reports", icon: "reports", permission: PERMISSION.reports, orPerson: true },
      { href: "/panel/admin/analytics", labelKey: "analytics", icon: "analytics", permission: PERMISSION.settings },
      {
        href: "/panel/admin/analytics/exchange-rates",
        labelKey: "exchangeRates",
        icon: "exchangeRates",
        permission: PERMISSION.settings,
      },
      { href: "/panel/admin/analytics/periods", labelKey: "periods", icon: "periods", permission: PERMISSION.statsFreeze },
    ],
  },
  {
    key: "masterData",
    items: [
      { href: "/panel/admin/units", labelKey: "units", icon: "units", permission: PERMISSION.units },
      { href: "/panel/admin/people", labelKey: "people", icon: "people", permission: PERMISSION.people },
      { href: "/panel/admin/reference", labelKey: "reference", icon: "reference", permission: PERMISSION.reference },
      { href: "/panel/admin/forms", labelKey: "forms", icon: "forms", permission: PERMISSION.forms },
    ],
  },
  {
    key: "integrations",
    items: [{ href: "/panel/admin/integrations/maw", labelKey: "maw", icon: "maw", permission: PERMISSION.ingestion }],
  },
  {
    key: "publicSite",
    items: [
      { href: "/panel/admin/publicsite/pages", labelKey: "cmsPages", icon: "cmsPages", permission: PERMISSION.publicsite },
      { href: "/panel/admin/publicsite/redirects", labelKey: "redirects", icon: "redirects", permission: PERMISSION.publicsite },
    ],
  },
  {
    key: "services",
    items: [
      { href: "/panel/admin/support", labelKey: "supportDesk", icon: "supportDesk", permission: PERMISSION.support },
      { href: "/panel/admin/communication", labelKey: "campaigns", icon: "campaigns", permission: PERMISSION.communication },
    ],
  },
  {
    key: "administration",
    items: [
      { href: "/panel/admin/institution", labelKey: "institution", icon: "institution", permission: PERMISSION.settings },
      { href: "/panel/admin/users", labelKey: "users", icon: "users", permission: PERMISSION.users },
      { href: "/panel/admin/roles", labelKey: "roles", icon: "roles", permission: PERMISSION.roles },
      { href: "/panel/admin/audit", labelKey: "audit", icon: "audit", permission: PERMISSION.audit },
    ],
  },
  {
    // System operations (kurulum-yonetimi §5): host agent, backups, jobs and four-eyes approvals.
    key: "system",
    items: [
      { href: "/panel/admin/system", labelKey: "systemOverview", icon: "systemOverview", permission: PERMISSION.ops },
      { href: "/panel/admin/system/services", labelKey: "systemServices", icon: "systemServices", permission: PERMISSION.ops },
      {
        href: "/panel/admin/system/maintenance",
        labelKey: "systemMaintenance",
        icon: "systemMaintenance",
        permission: PERMISSION.ops,
      },
      { href: "/panel/admin/system/backups", labelKey: "backups", icon: "backups", permission: PERMISSION.ops },
      {
        href: "/panel/admin/system/diagnostics",
        labelKey: "systemDiagnostics",
        icon: "systemDiagnostics",
        permission: PERMISSION.ops,
      },
      { href: "/panel/admin/system/jobs", labelKey: "systemJobs", icon: "systemJobs", permission: PERMISSION.ops },
      { href: "/panel/admin/system/approvals", labelKey: "systemApprovals", icon: "systemApprovals", permission: PERMISSION.ops },
    ],
  },
];

/** Navigation filtered by the user's grants (and person link); empty sections are dropped. */
export function navFor(me: Pick<Me, "grants"> & Partial<Pick<Me, "personId">>): NavSection[] {
  return PANEL_NAV.map((s) => ({
    ...s,
    items: s.items
      .filter(
        (i) =>
          (!i.permission || hasPermission(me, i.permission) || (!!i.orPerson && !!me.personId)) &&
          (!i.requiresPerson || !!me.personId),
      )
      .map((i) => (i.recordTypes && !me.personId ? { ...i, recordTypes: false } : i)),
  })).filter((s) => s.items.length > 0);
}

/** Unit ids of the user's grants of a permission; null = institution-wide; [] = not granted. */
export function scopeUnitsOf(me: Pick<Me, "grants"> | null | undefined, code: string): string[] | null {
  const grants = (me?.grants ?? []).filter((g) => g.permission === code);
  if (grants.some((g) => g.scopeUnitId === null)) return null;
  return [...new Set(grants.map((g) => g.scopeUnitId).filter((id): id is string => id !== null))];
}
