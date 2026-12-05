import {
  BarChart3,
  BookOpenText,
  BriefcaseBusiness,
  ChevronDown,
  Contact,
  Award,
  Database,
  FlaskConical,
  FolderKanban,
  FolderOpen,
  GraduationCap,
  Languages,
  Landmark,
  Lightbulb,
  Palette,
  ShieldCheck,
  Microscope,
  LayoutDashboard,
  ScrollText,
  type LucideIcon,
} from "lucide-react";
import { getFormatter, getTranslations } from "next-intl/server";
import { Fragment, type ReactNode } from "react";
import { Link } from "@/i18n/navigation";
import type { PublicRecordType } from "@/lib/public/types";
import { cn } from "@/lib/utils";

export const PROFILE_TABS = [
  "overview",
  "stats",
  "publications",
  "cv",
  "employment",
  "areas",
  "interests",
  "languages",
  "contact",
  "records",
] as const;
export type ProfileTab = (typeof PROFILE_TABS)[number];

export function profileTab(value: string | string[] | undefined): ProfileTab {
  const v = Array.isArray(value) ? value[0] : value;
  return (PROFILE_TABS as readonly string[]).includes(v ?? "")
    ? (v as ProfileTab)
    : "overview";
}

/** Locale-less link to a tab of the profile; the overview is the bare profile URL. */
export function profileTabHref(path: string, tab: ProfileTab): string {
  return tab === "overview" ? path : `${path}?tab=${tab}`;
}

/** Locale-less link to one CV record type of the profile. */
export function profileRecordsHref(path: string, type: string): string {
  return `${path}?tab=records&type=${encodeURIComponent(type)}`;
}

/** A row under a section: a publication type or a CV section. */
export interface ProfileSubItem {
  key: string;
  label: string;
  /** Locale-less link. */
  href: string;
  count?: number;
}

const ICONS: Record<ProfileTab, LucideIcon> = {
  overview: LayoutDashboard,
  stats: BarChart3,
  publications: BookOpenText,
  cv: ScrollText,
  employment: BriefcaseBusiness,
  areas: Microscope,
  interests: Lightbulb,
  languages: Languages,
  contact: Contact,
  records: ScrollText,
};

/** Icons of the record groups (record_group reference list); a group added by an institution gets a folder. */
const GROUP_ICONS: Record<string, LucideIcon> = {
  projects: FolderKanban,
  intellectual_property: ShieldCheck,
  scientific_activities: FlaskConical,
  achievements: Award,
  scientific_data: Database,
  art_works: Palette,
  institutional_reputation: Landmark,
  education: GraduationCap,
  professional_experience: BriefcaseBusiness,
};

/**
 * Section menu of the public profile, drawn like the panel sidebar a signed-in user sees: uppercase group headings,
 * the same items (icon, accent bar and tint on the current one) and spacing. "Statistics" is its own group at the
 * top, then the profile sections with counts. Plain links (?tab=…) so every section is crawlable and works without
 * script.
 */
export async function ProfileNav({
  path,
  active,
  tabs,
  publicationCount,
  publicationTypes = [],
  activeType = null,
  recordTypes = [],
  activeRecordType = null,
}: {
  path: string;
  active: ProfileTab;
  /** Tabs that have content for this researcher (statistics excluded, it is always shown). */
  tabs: ProfileTab[];
  publicationCount: number;
  /** Publication types with counts, listed under "Publications" (each opens the list filtered to it). */
  publicationTypes?: ProfileSubItem[];
  /** Type the publication list is filtered to, if any. */
  activeType?: string | null;
  /** CV record types with public records, shown as record groups that open downward to their types. */
  recordTypes?: PublicRecordType[];
  /** Record type on screen, if any (its group starts open). */
  activeRecordType?: string | null;
}) {
  const [t, tp, format] = await Promise.all([
    getTranslations("portal"),
    getTranslations("portal.profile"),
    getFormatter(),
  ]);
  const label: Record<ProfileTab, string> = {
    overview: tp("tabOverview"),
    stats: tp("tabStats"),
    publications: tp("tabPublications"),
    cv: tp("tabCv"),
    employment: t("employmentTitle"),
    areas: tp("areasTitle"),
    interests: t("researchInterests"),
    languages: t("languagesTitle"),
    contact: tp("tabContact"),
    records: tp("navRecords"),
  };

  const children: Partial<Record<ProfileTab, ProfileSubItem[]>> = {
    publications: publicationTypes,
  };

  // Always-open sub-tree under a section, drawn like the panel's CV tree: guide line, light rows, accent-filled
  // current row.
  const subTree = (items: ProfileSubItem[], currentKey: string | null) => (
    <ul className="ms-5 mt-0.5 mb-1 flex flex-col gap-0.5 border-s border-border ps-2">
      {items.map((sub) => {
        const current = sub.key === currentKey;
        return (
          <li key={sub.key}>
            <Link
              href={sub.href}
              scroll={false}
              aria-current={current ? "page" : undefined}
              className={cn(
                "flex items-center gap-2 rounded-md px-2 py-1.5 text-[13px] leading-snug transition-colors",
                current
                  ? "bg-accent font-semibold text-accent-fg shadow-card"
                  : "text-muted hover:bg-surface-2 hover:text-fg",
              )}
            >
              <span className="min-w-0 flex-1 truncate">{sub.label}</span>
              {sub.count !== undefined ? (
                <span
                  className={cn(
                    "text-[0.6875rem] tabular-nums",
                    current ? "text-accent-fg/80" : "text-muted",
                  )}
                >
                  {format.number(sub.count)}
                </span>
              ) : null}
            </Link>
          </li>
        );
      })}
    </ul>
  );

  const badge = (n: number) => (
    <span className="rounded-md bg-surface-2 px-1.5 py-0.5 text-[0.625rem] font-bold text-muted tabular-nums">
      {format.number(n)}
    </span>
  );
  const chevron = (
    <ChevronDown
      className="size-4 shrink-0 text-muted transition-transform group-open/rg:rotate-180"
      aria-hidden="true"
    />
  );

  const item = (tab: ProfileTab) => {
    const Icon = ICONS[tab];
    // the section row is current only when no sub-row of it is (a filtered publication list marks its type)
    const current = tab === active && !(tab === "publications" && activeType);
    const subs = children[tab] ?? [];
    const rowClass = cn(
      "flex items-center gap-3 rounded-e-md border-s-[3px] px-3 py-2 text-sm transition-colors",
      current
        ? "border-accent bg-accent-soft font-semibold text-accent"
        : "border-transparent text-fg/80 hover:bg-surface-2 hover:text-fg",
    );
    const content = (
      <>
        <Icon
          className={cn(
            "size-4 shrink-0",
            current ? "text-accent" : "text-muted",
          )}
          aria-hidden="true"
        />
        <span className="min-w-0 flex-1 truncate">{label[tab]}</span>
      </>
    );
    const count = tab === "publications" ? badge(publicationCount) : null;
    if (subs.length === 0) {
      return (
        <li key={tab}>
          <Link
            href={profileTabHref(path, tab)}
            scroll={false}
            aria-current={current ? "page" : undefined}
            className={rowClass}
          >
            {content}
            {count}
          </Link>
        </li>
      );
    }
    // a section with sub-rows (publication types) starts closed and opens downward; open on its own page
    return (
      <li key={tab}>
        <details open={tab === active} className="group/rg">
          <summary
            className={cn(
              rowClass,
              "cursor-pointer list-none [&::-webkit-details-marker]:hidden",
            )}
          >
            <Link
              href={profileTabHref(path, tab)}
              scroll={false}
              aria-current={current ? "page" : undefined}
              className="flex min-w-0 flex-1 items-center gap-3"
            >
              {content}
            </Link>
            {count}
            {chevron}
          </summary>
          {subTree(subs, active === tab ? activeType : null)}
        </details>
      </li>
    );
  };

  const group = (
    heading: string,
    items: ProfileTab[],
    /** Rows placed right after the publications row (the CV record groups). */
    afterPublications: ReactNode = null,
  ) => (
    <div className="flex flex-col gap-1">
      <p className="px-3 pb-1 text-[0.6875rem] font-bold tracking-[0.08em] text-muted uppercase">
        {heading}
      </p>
      <ul className="flex flex-col gap-0.5">
        {items.map((tab) =>
          tab === "publications" ? (
            <Fragment key={tab}>
              {item(tab)}
              {afterPublications}
            </Fragment>
          ) : (
            item(tab)
          ),
        )}
      </ul>
    </div>
  );

  // record groups in menu order (the API sends types sorted by group, then type)
  const recordGroups: {
    code: string;
    name: string;
    types: PublicRecordType[];
  }[] = [];
  for (const type of recordTypes) {
    const last = recordGroups.at(-1);
    if (last?.code === type.group) last.types.push(type);
    else
      recordGroups.push({
        code: type.group,
        name: type.groupName ?? type.group,
        types: [type],
      });
  }

  // Each record group is a row of its own and opens downward to its types, like the panel's CV tree. Native <details>: works without script,
  // and the group holding the type on screen starts open.
  const recordGroup = (g: (typeof recordGroups)[number]) => {
    const open =
      active === "records" && g.types.some((x) => x.code === activeRecordType);
    const Icon = GROUP_ICONS[g.code] ?? FolderOpen;
    return (
      <li key={g.code}>
        <details open={open} className="group/rg">
          <summary
            className={cn(
              "flex cursor-pointer list-none items-center gap-3 rounded-e-md border-s-[3px] border-transparent px-3 py-2 text-sm transition-colors hover:bg-surface-2 hover:text-fg [&::-webkit-details-marker]:hidden",
              open ? "font-semibold text-fg" : "text-fg/80",
            )}
          >
            <Icon
              className={cn(
                "size-4 shrink-0",
                open ? "text-accent" : "text-muted",
              )}
              aria-hidden="true"
            />
            <span className="min-w-0 flex-1 truncate">{g.name}</span>
            {badge(g.types.reduce((sum, x) => sum + x.count, 0))}
            {chevron}
          </summary>
          {subTree(
            g.types.map((x) => ({
              key: x.code,
              label: x.name ?? x.code,
              count: x.count,
              href: profileRecordsHref(path, x.code),
            })),
            active === "records" ? activeRecordType : null,
          )}
        </details>
      </li>
    );
  };

  return (
    <nav aria-label={tp("navLabel")} className="flex flex-col gap-6 px-3 py-5">
      {group(tp("navStats"), ["stats"])}
      {group(
        tp("navProfile"),
        tabs.filter((t) => t !== "stats" && t !== "records"),
        recordGroups.map(recordGroup),
      )}
    </nav>
  );
}
