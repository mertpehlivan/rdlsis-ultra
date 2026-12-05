"use client";

import { useQuery } from "@tanstack/react-query";
import {
  ArrowRight,
  BarChart3,
  BookOpenText,
  Check,
  Circle,
  FilePlus2,
  Files,
  GitPullRequestArrow,
  Inbox,
  type LucideIcon,
} from "lucide-react";
import { useLocale, useTranslations } from "next-intl";
import { useMemo } from "react";
import { BANNER_PATTERN } from "@/components/public/profile/banner-pattern";
import { AcademicAvatar } from "@/components/public/academic-avatar";
import { Badge } from "@/components/ui/badge";
import { Button } from "@/components/ui/button";
import { Card, CardContent, CardDescription, CardHeader, CardTitle } from "@/components/ui/card";
import { Skeleton } from "@/components/ui/skeleton";
import { publicationTitle, recordTitle } from "@/features/cv/content";
import { cvTypeHref } from "@/features/cv/cv-paths";
import { useGroupLabel } from "@/features/forms/labels";
import { useRecordTypes } from "@/features/forms/types-query";
import { Link } from "@/i18n/navigation";
import { cvApi, inboxApi, publicationsApi, recordsApi } from "@/lib/api/endpoints";
import type { Uuid } from "@/lib/api/types";
import { resolveText } from "@/lib/localized";
import { useHydrated } from "@/lib/use-hydrated";
import { cn } from "@/lib/utils";

const CV = "/panel/cv";
const RECENT = 6;
type CheckKey = "photo" | "researchAreas" | "employment" | "works" | "publicProfile" | "mfa";

interface RecentItem {
  id: Uuid;
  code: string;
  text: string;
  lang?: string;
  year: number | null;
  updatedAt: string;
}

/**
 * Researcher home: who you are (photo, profile completeness), what waits for you (source inbox, join requests),
 * what you touched last and what you have (records by section). Every query shares its key with the CV pages, so
 * moving on to the CV reuses the data. Shared data is read only after hydration (see useHydrated).
 */
export function ResearcherOverview({ personId, name, mfaEnabled }: { personId: Uuid; name: string; mfaEnabled: boolean }) {
  const t = useTranslations("panel.researcher");
  const locale = useLocale();
  const hydrated = useHydrated();
  const groupLabel = useGroupLabel();
  const types = useRecordTypes();
  const cv = useQuery({ queryKey: ["cv", personId, "profile"], queryFn: () => cvApi.mine() });
  const pubs = useQuery({ queryKey: ["cv", personId, "publications"], queryFn: () => publicationsApi.list(personId) });
  const recs = useQuery({ queryKey: ["cv", personId, "records"], queryFn: () => recordsApi.list(personId) });
  const inbox = useQuery({ queryKey: ["cv", personId, "inbox"], queryFn: () => inboxApi.list(personId) });
  const pubJoin = useQuery({
    queryKey: ["join", personId, "pub", "incoming"],
    queryFn: () => publicationsApi.joinRequests(personId, "incoming"),
  });
  const recJoin = useQuery({
    queryKey: ["join", personId, "rec", "incoming"],
    queryFn: () => recordsApi.joinRequests(personId, "incoming"),
  });

  const ready = (q: { data?: unknown }) => hydrated && q.data !== undefined;
  const pubItems = useMemo(() => (hydrated ? (pubs.data?.items ?? []) : []), [hydrated, pubs.data]);
  const recItems = useMemo(() => (hydrated ? (recs.data?.items ?? []) : []), [hydrated, recs.data]);
  const typeList = hydrated ? types.data : undefined;
  const typeName = (code: string) => resolveText(typeList?.find((x) => x.code === code)?.name, locale) || code;

  const recent: RecentItem[] = useMemo(
    () =>
      [
        ...pubItems.map((p) => ({ id: p.id, code: p.recordTypeCode, ...publicationTitle(p, locale), year: p.year, updatedAt: p.updatedAt })),
        ...recItems.map((r) => ({ id: r.id, code: r.recordTypeCode, ...recordTitle(r, locale), year: null, updatedAt: r.updatedAt })),
      ]
        .sort((a, b) => b.updatedAt.localeCompare(a.updatedAt))
        .slice(0, RECENT),
    [pubItems, recItems, locale],
  );

  const byGroup = useMemo(() => {
    const groupOf = new Map((typeList ?? []).map((x) => [x.code, x.groupCode]));
    const counts = new Map<string, number>();
    for (const code of [...pubItems.map((p) => p.recordTypeCode), ...recItems.map((r) => r.recordTypeCode)]) {
      const g = groupOf.get(code);
      if (g) counts.set(g, (counts.get(g) ?? 0) + 1);
    }
    return [...counts.entries()].sort((a, b) => b[1] - a[1]);
  }, [typeList, pubItems, recItems]);
  const maxGroup = byGroup[0]?.[1] ?? 0;

  const profile = hydrated ? cv.data : undefined;
  const checklist: { key: CheckKey; done: boolean; href: string }[] = profile
    ? [
        { key: "photo", done: !!profile.photoVersion, href: CV },
        { key: "researchAreas", done: (profile.researchAreas?.length ?? 0) > 0, href: CV },
        { key: "employment", done: profile.employment.length > 0, href: CV },
        { key: "works", done: pubItems.length + recItems.length > 0, href: CV },
        { key: "publicProfile", done: !!profile.visibility?.publicProfile, href: CV },
        { key: "mfa", done: mfaEnabled, href: "/panel/account/security" },
      ]
    : [];
  const done = checklist.filter((c) => c.done).length;
  const percent = checklist.length ? Math.round((done / checklist.length) * 100) : 0;

  const pending = inbox.data?.length ?? 0;
  const joins = (pubJoin.data?.length ?? 0) + (recJoin.data?.length ?? 0);
  const worksReady = ready(pubs) && ready(recs);

  return (
    <div className="flex flex-col gap-6">
      {/* who you are: institution-coloured banner like the public profile (rdl-sis) */}
      <Card className="overflow-hidden border-0">
        <div className="relative bg-brand text-brand-fg [--accent-fg:var(--brand)] [--accent:var(--brand-fg)]">
          <div
            className="pointer-events-none absolute inset-0 opacity-[0.05]"
            style={{ backgroundImage: BANNER_PATTERN }}
            aria-hidden="true"
          />
          <div className="relative flex flex-col gap-5 p-6 sm:flex-row sm:items-center">
            {!ready(cv) ? (
              <Skeleton className="size-20 shrink-0 rounded-full bg-brand-fg/15" />
            ) : profile?.photoVersion ? (
              // eslint-disable-next-line @next/next/no-img-element -- API-served photo behind the session cookie
              <img
                src={cvApi.photoUrl(personId, profile.photoVersion)}
                alt=""
                className="size-20 shrink-0 rounded-full border-2 border-brand-fg/25 object-cover shadow-overlay"
              />
            ) : (
              <AcademicAvatar className="size-20 border-2 border-brand-fg/25 bg-brand-fg/10 text-brand-fg/80 shadow-overlay" />
            )}
            <div className="flex min-w-0 flex-1 flex-col gap-2">
              <p className="text-xs font-semibold tracking-wider text-brand-fg/70 uppercase">{t("eyebrow")}</p>
              <h2 className="font-serif text-2xl leading-tight font-bold">{name}</h2>
              {checklist.length ? (
                <div className="flex max-w-md flex-col gap-1.5">
                  <div className="flex items-center justify-between text-xs text-brand-fg/75">
                    <span>{t("completeness")}</span>
                    <span className="font-semibold text-brand-fg tabular-nums">{percent}%</span>
                  </div>
                  <div
                    className="h-2 overflow-hidden rounded-full bg-brand-fg/15"
                    role="progressbar"
                    aria-label={t("completeness")}
                    aria-valuemin={0}
                    aria-valuemax={100}
                    aria-valuenow={percent}
                  >
                    <div className="h-full rounded-full bg-brand-fg transition-[width]" style={{ width: `${percent}%` }} />
                  </div>
                </div>
              ) : (
                <Skeleton className="h-6 max-w-md bg-brand-fg/15" />
              )}
            </div>
            <div className="flex flex-wrap gap-2 sm:flex-col sm:items-stretch">
              <Button asChild>
                <Link href={CV}>
                  <FilePlus2 aria-hidden="true" />
                  {t("addRecord")}
                </Link>
              </Button>
              <Button asChild variant="secondary" className="border-brand-fg/30 bg-transparent text-brand-fg hover:bg-brand-fg/10">
                <Link href="/panel/me/stats">
                  <BarChart3 aria-hidden="true" />
                  {t("myStats")}
                </Link>
              </Button>
            </div>
          </div>
        </div>
      </Card>

      {/* what you have, what waits */}
      <ul className="grid gap-4 sm:grid-cols-2 xl:grid-cols-4">
        <StatTile icon={BookOpenText} label={t("publications")} value={ready(pubs) ? pubItems.length : null} href={CV} />
        <StatTile icon={Files} label={t("otherRecords")} value={ready(recs) ? recItems.length : null} href={CV} />
        <StatTile
          icon={Inbox}
          label={t("inbox")}
          hint={t("inboxHint")}
          value={ready(inbox) ? pending : null}
          href={`${CV}/inbox`}
          highlight={pending > 0}
        />
        <StatTile
          icon={GitPullRequestArrow}
          label={t("joinRequests")}
          hint={t("joinRequestsHint")}
          value={ready(pubJoin) && ready(recJoin) ? joins : null}
          href={`${CV}/join-requests`}
          highlight={joins > 0}
        />
      </ul>

      <div className="grid gap-6 lg:grid-cols-3">
        {/* what you touched last */}
        <Card className="lg:col-span-2">
          <CardHeader className="flex flex-row items-start justify-between gap-4">
            <div className="flex flex-col gap-1">
              <CardTitle>{t("recentTitle")}</CardTitle>
              <CardDescription>{t("recentDescription")}</CardDescription>
            </div>
            <Button asChild variant="ghost" size="sm">
              <Link href={CV}>
                {t("allRecords")}
                <ArrowRight aria-hidden="true" />
              </Link>
            </Button>
          </CardHeader>
          <CardContent>
            {!worksReady ? (
              <div className="flex flex-col gap-3">
                {Array.from({ length: 4 }, (_, i) => (
                  <Skeleton key={i} className="h-12" />
                ))}
              </div>
            ) : recent.length === 0 ? (
              <div className="flex flex-col items-start gap-3 rounded-md border border-dashed border-border p-5">
                <p className="text-sm text-muted">{t("recentEmpty")}</p>
                <Button asChild variant="secondary" size="sm">
                  <Link href={CV}>{t("addRecord")}</Link>
                </Button>
              </div>
            ) : (
              <ul className="flex flex-col divide-y divide-border">
                {recent.map((r) => (
                  <li key={r.id}>
                    <Link
                      href={`${cvTypeHref(CV, r.code)}?edit=${encodeURIComponent(r.id)}`}
                      className="group flex items-center gap-3 py-3 first:pt-0 last:pb-0"
                    >
                      <span className="flex min-w-0 flex-1 flex-col gap-0.5">
                        <span lang={r.lang} className="truncate text-sm font-medium group-hover:text-accent">
                          {r.text}
                        </span>
                        <span className="text-xs text-muted">
                          {typeName(r.code)}
                          {r.year ? ` · ${r.year}` : ""}
                        </span>
                      </span>
                      <ArrowRight className="size-4 shrink-0 text-muted group-hover:text-accent" aria-hidden="true" />
                    </Link>
                  </li>
                ))}
              </ul>
            )}
          </CardContent>
        </Card>

        {/* what to do next */}
        <Card>
          <CardHeader>
            <CardTitle>{t("checklistTitle")}</CardTitle>
            <CardDescription>{t("checklistDescription", { done, total: checklist.length || 6 })}</CardDescription>
          </CardHeader>
          <CardContent>
            {checklist.length === 0 ? (
              <div className="flex flex-col gap-3">
                {Array.from({ length: 6 }, (_, i) => (
                  <Skeleton key={i} className="h-6" />
                ))}
              </div>
            ) : (
              <ul className="flex flex-col gap-1">
                {checklist.map((c) => (
                  <li key={c.key}>
                    <Link href={c.href} className="flex items-center gap-3 rounded-md px-2 py-1.5 text-sm transition-colors hover:bg-surface-2">
                      {c.done ? (
                        <span className="flex size-5 shrink-0 items-center justify-center rounded-full bg-success text-surface">
                          <Check className="size-3.5" aria-hidden="true" />
                        </span>
                      ) : (
                        <Circle className="size-5 shrink-0 text-border-strong" aria-hidden="true" />
                      )}
                      <span className={cn("flex-1", c.done && "text-muted line-through decoration-border-strong")}>{t(`check.${c.key}`)}</span>
                      <span className="sr-only">{c.done ? t("checkDone") : t("checkOpen")}</span>
                    </Link>
                  </li>
                ))}
              </ul>
            )}
          </CardContent>
        </Card>
      </div>

      {/* what you have, by section (only once there is something to show) */}
      {worksReady && typeList && byGroup.length > 0 ? (
        <Card>
          <CardHeader>
            <CardTitle>{t("distributionTitle")}</CardTitle>
            <CardDescription>{t("distributionDescription")}</CardDescription>
          </CardHeader>
          <CardContent>
            <ul className="grid gap-x-8 gap-y-3 md:grid-cols-2">
              {byGroup.map(([group, count]) => (
                <li key={group} className="flex flex-col gap-1.5">
                  <div className="flex items-baseline justify-between gap-3 text-sm">
                    <span className="truncate">{groupLabel(group)}</span>
                    <Badge variant="accent" className="tabular-nums">
                      {count}
                    </Badge>
                  </div>
                  <div className="h-1.5 overflow-hidden rounded-full bg-surface-2" aria-hidden="true">
                    <div className="h-full rounded-full bg-accent/70" style={{ width: `${Math.max(6, (count / maxGroup) * 100)}%` }} />
                  </div>
                </li>
              ))}
            </ul>
          </CardContent>
        </Card>
      ) : null}
    </div>
  );
}

/** Count tile: icon and label on one row (same height in every tile), so the numbers line up across the row. */
function StatTile({
  icon: Icon,
  label,
  hint,
  value,
  href,
  highlight = false,
}: {
  icon: LucideIcon;
  label: string;
  hint?: string;
  value: number | null;
  href: string;
  highlight?: boolean;
}) {
  return (
    <li>
      <Link
        href={href}
        className={cn(
          "group flex h-full flex-col gap-3 rounded-lg border bg-surface p-4 shadow-card transition-colors hover:border-accent/40",
          highlight ? "border-accent/50" : "border-border",
        )}
      >
        <span className="flex items-center gap-3">
          <span
            className={cn(
              "flex size-9 shrink-0 items-center justify-center rounded-md",
              highlight ? "bg-accent text-accent-fg" : "bg-accent-soft text-accent",
            )}
          >
            <Icon className="size-4" aria-hidden="true" />
          </span>
          <span className="truncate text-sm font-medium text-muted group-hover:text-fg">{label}</span>
        </span>
        {value === null ? (
          <Skeleton className="h-9 w-14" />
        ) : (
          <span className="font-serif text-4xl leading-none font-semibold tabular-nums">{value}</span>
        )}
        {hint ? <span className="text-xs leading-snug text-muted">{hint}</span> : null}
      </Link>
    </li>
  );
}
