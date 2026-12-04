"use client";

import { useQuery } from "@tanstack/react-query";
import { ArrowRight, Construction } from "lucide-react";
import { useLocale, useTranslations } from "next-intl";
import { Badge } from "@/components/ui/badge";
import { Callout } from "@/components/ui/callout";
import { EmptyState } from "@/components/ui/empty-state";
import { Skeleton } from "@/components/ui/skeleton";
import { Link } from "@/i18n/navigation";
import type { DashboardInfo } from "@/lib/api/analytics-types";
import { statsApi } from "@/lib/api/endpoints";
import { useProblemMessage } from "@/lib/use-messages";
import { cn } from "@/lib/utils";
import { UnitComparison } from "./comparison";
import { useFilterQuery, useStats } from "./context";
import { FilterBar } from "./filter-bar";
import { MetricCard } from "./metric-card";
import { NewtonDistributionPanel } from "./newton";
import { CitationNote, DoraNote, MoneyNote } from "./notes";
import { TargetsPanel } from "./targets";

/** Metrics whose result is a list or a multi-row breakdown even without forced dimensions. */
const WIDE = new Set([
  "cit.topWorks",
  "pub.byResearcher",
  "teach.weeklyLoad.mean",
  "teach.courses",
  "dq.identifierCoverage",
  "staff.identifierCoverage",
  "cit.sourceComparison",
]);

export function useDashboards() {
  const locale = useLocale();
  return useQuery({ queryKey: ["stats", "dashboards", locale], queryFn: () => statsApi.dashboards(locale), staleTime: 5 * 60_000 });
}

export function DashboardView({ dashboard, nested = false }: { dashboard: DashboardInfo; nested?: boolean }) {
  const t = useTranslations("stats");
  const { metrics, metricsError } = useStats();
  const problem = useProblemMessage();
  const codes = dashboard.metrics.map((m) => m.code);
  const showsQuartiles = codes.some((c) => c.startsWith("q."));
  const showsCitations = codes.some((c) => c.startsWith("cit.") || c.startsWith("impact."));
  const showsMoney = codes.some((c) => c.includes("budget"));
  const isComparison = dashboard.id === "P15";
  const hasNewton = dashboard.widgets.includes("newtonDistribution");
  const hasTargets = dashboard.widgets.includes("targets");
  const targetsOnly = hasTargets && codes.length === 0;
  const filterOnly = hasNewton && codes.length === 0 ? (["unit"] as const) : targetsOnly ? ([] as const) : undefined;

  return (
    <div className="flex flex-col gap-5">
      {filterOnly && filterOnly.length === 0 ? null : (
        <FilterBar only={filterOnly} anyUnit={false} />
      )}
      {dashboard.notImplemented ? (
        <Callout variant="info" title={t("partialTitle")}>
          <span className="inline-flex items-start gap-2">
            <Construction className="mt-1 size-4 shrink-0 text-muted" aria-hidden="true" />
            {t("partialBody")}
          </span>
        </Callout>
      ) : null}
      {dashboard.level === "T" && codes.length > 0 ? <Callout variant="info">{t("levelTNote")}</Callout> : null}
      {metricsError ? <Callout variant="danger">{problem(metricsError)}</Callout> : null}
      {showsQuartiles ? <DoraNote /> : null}
      {showsCitations ? <CitationNote /> : null}
      {showsMoney && codes.some((c) => metrics.has(c) && c.includes("budget")) ? <MoneyNote /> : null}

      {hasNewton ? <NewtonDistributionPanel /> : null}
      {isComparison ? (
        <UnitComparison dashboard={dashboard} />
      ) : codes.length > 0 ? (
        <div className="grid gap-4 sm:grid-cols-2 lg:grid-cols-3 xl:grid-cols-4">
          {dashboard.metrics.map((m) => {
            const info = metrics.get(m.code);
            const wide = WIDE.has(m.code) || (info ? info.forcedDimensions.length > 0 : false);
            return (
              <MetricCard
                headingLevel={nested ? 3 : 2}
                key={m.code}
                code={m.code}
                fallbackLabel={m.label}
                wide={wide}
                className={cn(wide && "sm:col-span-2 lg:col-span-3 xl:col-span-2")}
              />
            );
          })}
        </div>
      ) : !hasNewton && !hasTargets ? (
        <div className="rounded-lg border border-border bg-surface">
          <EmptyState icon={Construction} title={t("emptyDashboardTitle")} description={t("emptyDashboardBody")} />
        </div>
      ) : null}
      {hasTargets ? <TargetsPanel canManage={dashboard.canManageTargets} compact={dashboard.id === "P01"} /> : null}
    </div>
  );
}

/** Index of the dashboards the server opened for this session (P01 landing). */
export function DashboardIndex({ dashboards, current }: { dashboards: DashboardInfo[]; current?: string }) {
  const t = useTranslations("stats");
  const qs = useFilterQuery();
  return (
    <nav aria-label={t("dashboardsNav")}>
      <ul className="grid gap-2 sm:grid-cols-2 lg:grid-cols-4">
        {dashboards
          .filter((d) => d.id !== "P01")
          .map((d) => (
            <li key={d.id}>
              <Link
                href={`/panel/stats/${d.id}${qs ? `?${qs}` : ""}`}
                aria-current={current === d.id ? "page" : undefined}
                className={cn(
                  "group flex h-full items-center gap-3 rounded-md border border-border bg-surface px-3 py-2.5 text-sm transition-colors hover:border-accent/40 hover:bg-accent-soft",
                  current === d.id && "border-accent/50 bg-accent-soft",
                )}
              >
                <span className="font-mono text-xs text-muted">{d.id}</span>
                <span className="flex-1 font-medium">{d.title}</span>
                {d.notImplemented ? (
                  <Badge variant="outline" title={t("partialTitle")}>
                    {t("partialBadge")}
                  </Badge>
                ) : null}
                <ArrowRight className="size-4 text-muted group-hover:text-accent" aria-hidden="true" />
              </Link>
            </li>
          ))}
      </ul>
    </nav>
  );
}

/** Role-aware landing: P01 content as returned by the server, then the other dashboards. */
export function StatsHome() {
  const t = useTranslations("stats");
  const problem = useProblemMessage();
  const dashboards = useDashboards();
  if (dashboards.isPending) return <Skeleton className="h-64" />;
  if (dashboards.error) return <Callout variant="danger">{problem(dashboards.error)}</Callout>;
  const list = dashboards.data;
  if (list.length === 0) {
    return (
      <div className="rounded-lg border border-border bg-surface">
        <EmptyState title={t("noDashboardsTitle")} description={t("noDashboardsBody")} />
      </div>
    );
  }
  const p01 = list.find((d) => d.id === "P01");
  return (
    <div className="flex flex-col gap-8">
      <section aria-labelledby="stats-dashboards" className="flex flex-col gap-3">
        <h2 id="stats-dashboards" className="font-serif text-xl font-semibold">
          {t("dashboardsTitle")}
        </h2>
        <DashboardIndex dashboards={list} />
      </section>
      {p01 ? (
        <section aria-labelledby="stats-overview" className="flex flex-col gap-3">
          <h2 id="stats-overview" className="font-serif text-xl font-semibold">
            {p01.title}
          </h2>
          <DashboardView dashboard={p01} nested />
        </section>
      ) : null}
    </div>
  );
}
