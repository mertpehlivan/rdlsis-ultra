"use client";

import { useQueries } from "@tanstack/react-query";
import dynamic from "next/dynamic";
import { X } from "lucide-react";
import { useTranslations } from "next-intl";
import { useId, useMemo, useState } from "react";
import { Badge } from "@/components/ui/badge";
import { Button } from "@/components/ui/button";
import { Callout } from "@/components/ui/callout";
import { Card, CardContent, CardDescription, CardHeader, CardTitle } from "@/components/ui/card";
import { Label } from "@/components/ui/label";
import { Select } from "@/components/ui/select";
import { Skeleton } from "@/components/ui/skeleton";
import { useUnitNames } from "@/features/org/units";
import type { DashboardInfo, StatsRow } from "@/lib/api/analytics-types";
import { statsApi } from "@/lib/api/endpoints";
import { useProblemMessage } from "@/lib/use-messages";
import type { BarDatum } from "./charts";
import { useStats } from "./context";
import { ScopedUnitPicker } from "./filter-bar";
import { useStatsFormat } from "./format";
import { MetaLine, useCardQuery } from "./metric-card";
import { buildRequest, cellState, num } from "./model";
import { DefinitionDialog, SuppressionNote } from "./notes";
import { ResultView, ValueCell, type ResultContext } from "./result-view";

const BarChart = dynamic(() => import("./charts").then((m) => m.BarChart), {
  ssr: false,
  loading: () => <Skeleton className="h-48 w-full" />,
});

const MAX_UNITS = 8;

/**
 * P15 · unit comparison (§5.15, §4.3). Two views: the sub-units of a unit in scope (one query
 * grouped by unit, with the institution reference line), or explicitly chosen units — which may lie
 * outside the scope only when the server grants S0 unit-level comparison (K21); the server decides.
 */
export function UnitComparison({ dashboard }: { dashboard: DashboardInfo }) {
  const t = useTranslations("stats.compare");
  const { metrics, metricsLoading } = useStats();
  const available = dashboard.metrics.filter((m) => metrics.has(m.code));
  const [code, setCode] = useState<string | null>(null);
  const [mode, setMode] = useState<"children" | "chosen">("children");
  const metricId = useId();
  const modeId = useId();
  const current = code ?? available[0]?.code ?? null;
  const outOfScopeWidget = dashboard.widgets.includes("outOfScopeS0");

  if (metricsLoading) return <Skeleton className="h-64" />;
  if (available.length === 0) return <Callout>{t("noMetrics")}</Callout>;
  return (
    <Card>
      <CardHeader>
        <CardTitle>{t("title")}</CardTitle>
        <CardDescription>{t("description")}</CardDescription>
      </CardHeader>
      <CardContent className="flex flex-col gap-5">
        <div className="flex flex-wrap items-end gap-4">
          <div className="flex min-w-64 flex-col gap-1.5">
            <Label htmlFor={metricId}>{t("metric")}</Label>
            <Select
              id={metricId}
              value={current ?? undefined}
              onValueChange={setCode}
              options={available.map((m) => ({ value: m.code, label: metrics.get(m.code)?.label ?? m.label }))}
            />
          </div>
          <div className="flex flex-col gap-1.5">
            <Label htmlFor={modeId}>{t("mode")}</Label>
            <Select
              id={modeId}
              className="w-64"
              value={mode}
              onValueChange={(v) => setMode(v === "chosen" ? "chosen" : "children")}
              options={[
                { value: "children", label: t("modeChildren") },
                { value: "chosen", label: t("modeChosen") },
              ]}
            />
          </div>
        </div>
        {current ? (
          mode === "children" ? (
            <ChildrenComparison code={current} />
          ) : (
            <ChosenComparison code={current} allowOutOfScope={outOfScopeWidget} />
          )
        ) : null}
      </CardContent>
    </Card>
  );
}

function referenceValue(rows: StatsRow[] | undefined): number | null {
  if (!rows || rows.length !== 1) return null;
  return cellState(rows[0]!) === "value" ? num(rows[0]!.value) : null;
}

const GROUP = ["unit"];
const REFERENCE = { institutionReference: true } as const;

function ChildrenComparison({ code }: { code: string }) {
  const t = useTranslations("stats.compare");
  const ts = useTranslations("stats");
  const fmt = useStatsFormat();
  const problem = useProblemMessage();
  const { metrics } = useStats();
  const metric = metrics.get(code);
  const { query } = useCardQuery(metric, GROUP, undefined, REFERENCE);
  if (!metric) return null;
  if (query.isPending) return <Skeleton className="h-48" />;
  if (query.error) return <Callout variant="danger">{problem(query.error)}</Callout>;
  const result = query.data!;
  const ctx: ResultContext = {
    code,
    label: result.meta.definition.label,
    unit: result.meta.definition.unit,
    fractional: result.meta.counting === "fractional",
    k: result.meta.k,
  };
  const ref = referenceValue(result.meta.institutionReference);
  const unitRows = result.rows.filter((r) => r.unit !== "UNASSIGNED" || cellState(r) !== "value" || num(r.value) !== 0);
  const ratio = ctx.unit === "RATIO" || ctx.unit === "INDEX" || ctx.unit === "HOURS";
  const bars: BarDatum[] = [...unitRows]
    .sort((a, b) => (num(b.value) ?? -1) - (num(a.value) ?? -1))
    .map((r) => ({
      key: String(r.unit),
      label: fmt.category(r, "unit"),
      value: cellState(r) === "value" ? num(r.value) : null,
      display: fmt.value(r.value, { code, unit: ctx.unit, fractional: ctx.fractional }),
      suppressed: cellState(r) === "suppressed",
    }));
  const refText = ref === null ? null : t("reference", { value: fmt.value(ref, { code, unit: ctx.unit, fractional: ctx.fractional }) });
  return (
    <div className="flex flex-col gap-3">
      <div className="flex flex-wrap items-center gap-2">
        <DefinitionDialog metric={metric} meta={result.meta} />
        {refText ? <Badge variant="danger">{refText}</Badge> : null}
      </div>
      <BarChart
        data={bars}
        summary={t("chartSummary", { metric: ctx.label, count: bars.length })}
        reference={ratio && ref !== null ? { value: ref, label: refText! } : null}
        suppressedLabel={ts("suppressed", { k: ctx.k ?? 10 })}
      />
      {!ratio && ref !== null ? <p className="text-xs text-muted">{t("referenceCountNote")}</p> : null}
      {result.meta.suppressed > 0 ? <SuppressionNote k={result.meta.k} count={result.meta.suppressed} /> : null}
      <ResultView rows={unitRows} ctx={ctx} tableOnly />
      <MetaLine result={result} />
      <p className="text-xs text-muted">{t("bucketNote")}</p>
    </div>
  );
}

function ChosenComparison({ code, allowOutOfScope }: { code: string; allowOutOfScope: boolean }) {
  const t = useTranslations("stats.compare");
  const fmt = useStatsFormat();
  const problem = useProblemMessage();
  const { metrics, filters, caps } = useStats();
  const { name } = useUnitNames();
  const metric = metrics.get(code);
  const [units, setUnits] = useState<string[]>([]);
  const pickerId = useId();
  const anyUnit = allowOutOfScope && caps.compareOutOfScope && metric?.dataClass === "S0";
  const requests = useMemo(
    () =>
      metric
        ? // first row: same metric and filters without a unit = the caller's whole scope (institution when institution-wide)
          [null, ...units].map((u) => buildRequest(metric, filters, { unit: u, groupBy: [] }))
        : [],
    [metric, filters, units],
  );
  const results = useQueries({
    queries: requests.map((r) => ({
      queryKey: ["stats", "query", r],
      queryFn: () => statsApi.query(r),
      staleTime: 60_000,
    })),
  });
  if (!metric) return null;
  const ctx: ResultContext = { code, label: metric.label, unit: metric.unit, fractional: filters.counting === "fractional", k: metric.kThreshold };
  return (
    <div className="flex flex-col gap-4">
      <div className="flex flex-col gap-1.5">
        <Label htmlFor={pickerId}>{t("addUnit")}</Label>
        <ScopedUnitPicker
          id={pickerId}
          value={null}
          onChange={(id) => {
            if (id && !units.includes(id) && units.length < MAX_UNITS) setUnits([...units, id]);
          }}
          scope={anyUnit ? null : caps.scopeUnits}
          placeholder={t("addUnitPlaceholder")}
        />
        <p className="text-xs text-muted">{anyUnit ? t("outOfScopeAllowed") : t("scopeOnly")}</p>
      </div>
      <table className="w-full text-sm">
        <caption className="sr-only">{t("tableCaption", { metric: metric.label })}</caption>
        <thead>
          <tr className="border-b border-border text-start text-xs text-muted uppercase">
            <th scope="col" className="py-2 text-start">
              {t("unit")}
            </th>
            <th scope="col" className="py-2 text-end">
              {metric.label}
            </th>
            <th scope="col" className="py-2 text-end">
              <span className="sr-only">{t("actions")}</span>
            </th>
          </tr>
        </thead>
        <tbody>
          {requests.map((r, i) => {
            const res = results[i];
            const unitId = i === 0 ? null : units[i - 1]!;
            const rows = res?.data?.rows ?? [];
            const single = rows.length === 1 ? rows[0]! : null;
            return (
              <tr key={unitId ?? "institution"} className="border-b border-border last:border-0">
                <th scope="row" className="py-2 text-start font-medium">
                  {unitId ? name(unitId) : caps.scopeUnits === null ? t("institutionRow") : t("scopeRow")}
                  {res?.data?.meta.outOfScope ? (
                    <Badge variant="warning" className="ms-2">
                      {t("outOfScopeBadge")}
                    </Badge>
                  ) : null}
                </th>
                <td className="py-2 text-end tabular-nums">
                  {res?.isPending ? (
                    <Skeleton className="ms-auto h-4 w-16" />
                  ) : res?.error ? (
                    <span className="text-xs text-danger">{problem(res.error)}</span>
                  ) : single ? (
                    <ValueCell row={single} ctx={{ ...ctx, k: res?.data?.meta.k ?? ctx.k }} />
                  ) : rows.length > 1 ? (
                    <span className="text-xs text-muted">{t("multiRow", { count: rows.length })}</span>
                  ) : (
                    fmt.value(null, ctx)
                  )}
                </td>
                <td className="py-2 text-end">
                  {unitId ? (
                    <Button variant="ghost" size="icon-sm" aria-label={t("remove", { unit: name(unitId) })} onClick={() => setUnits(units.filter((u) => u !== unitId))}>
                      <X aria-hidden="true" />
                    </Button>
                  ) : null}
                </td>
              </tr>
            );
          })}
        </tbody>
      </table>
      {units.length === 0 ? <p className="text-sm text-muted">{t("chooseHint")}</p> : null}
    </div>
  );
}
