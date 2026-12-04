"use client";

import { keepPreviousData, useQuery } from "@tanstack/react-query";
import { Lock, ShieldAlert, Snowflake } from "lucide-react";
import { useFormatter, useTranslations } from "next-intl";
import { useId, useMemo, useState } from "react";
import { Badge } from "@/components/ui/badge";
import { Callout } from "@/components/ui/callout";
import { Select } from "@/components/ui/select";
import { Skeleton } from "@/components/ui/skeleton";
import type { MetricInfo, StatsOptions, StatsResult } from "@/lib/api/analytics-types";
import { statsApi } from "@/lib/api/endpoints";
import { isApiError } from "@/lib/api/errors";
import { useInstant } from "@/lib/use-format";
import { useProblemMessage } from "@/lib/use-messages";
import { cn } from "@/lib/utils";
import { useStats } from "./context";
import { DrillDialog, ExportMenu } from "./drill";
import { useSourceLabel, useStatsFormat } from "./format";
import { buildRequest, categoryKeys, inapplicableFilters, num } from "./model";
import { coverageKind, DataClassBadge, DefinitionDialog, SetExplainer, SuppressionNote } from "./notes";
import { ResultView, type ResultContext } from "./result-view";

const NONE = "_none";
/** Refusals that an MFA-verified session would lift (K36). */
const MFA_CODES = ["class_s1_required", "class_s2_required", "named_level_required", "named_export_not_permitted"] as const;
const ACCESS_CODES = [
  "class_s1_required",
  "class_s2_required",
  "budget_class_required",
  "named_level_required",
  "out_of_scope",
  "stats_not_permitted",
] as const;

export interface MetricCardProps {
  code: string;
  /** Label from the dashboard definition (used until the catalogue answers). */
  fallbackLabel?: string;
  wide?: boolean;
  /** Initial breakdown dimension. */
  groupBy?: string[];
  unit?: string | null;
  extraOptions?: StatsOptions;
  /** Offer a breakdown selector (dimensions the metric allows). */
  breakdown?: boolean;
  className?: string;
  /** 2 directly under the page title (dashboard page), 3 inside a titled section (overview). */
  headingLevel?: 2 | 3;
}

export function useCardQuery(metric: MetricInfo | undefined, groupBy: string[], unit?: string | null, extra?: StatsOptions) {
  const { filters } = useStats();
  const request = useMemo(
    () => (metric ? buildRequest(metric, filters, { groupBy, unit, extraOptions: extra }) : null),
    [metric, filters, groupBy, unit, extra],
  );
  const query = useQuery({
    queryKey: ["stats", "query", request],
    queryFn: () => statsApi.query(request!),
    enabled: !!request,
    placeholderData: keepPreviousData,
    staleTime: 60_000,
  });
  return { request, query };
}

/**
 * A statistics card: value or breakdown, definition, data date, source, coverage, set label,
 * suppression explanation, drill list and export — all from one query object.
 */
export function MetricCard({ code, fallbackLabel, wide, groupBy: initialGroupBy, unit, extraOptions, breakdown = true, className, headingLevel = 3 }: MetricCardProps) {
  const Heading = headingLevel === 2 ? "h2" : "h3";
  const t = useTranslations("stats");
  const { metrics, metricsLoading, filters, caps } = useStats();
  const metric = metrics.get(code);
  const [groupBy, setGroupBy] = useState<string[]>(initialGroupBy ?? []);
  const { request, query } = useCardQuery(metric, groupBy, unit, extraOptions);
  const problem = useProblemMessage();
  const headingId = useId();
  const selectId = useId();
  const label = metric?.label ?? fallbackLabel ?? code;

  if (!metric && !metricsLoading) return null;

  const result: StatsResult | undefined = query.data;
  const meta = result?.meta;
  const ctx: ResultContext = {
    code,
    label: meta?.definition.label ?? label,
    unit: meta?.definition.unit ?? metric?.unit,
    fractional: meta?.counting === "fractional",
    k: meta?.k ?? metric?.kThreshold ?? null,
    minCoverage: typeof meta?.minCoverage === "number" ? meta.minCoverage : undefined,
  };
  const singleValue = result && result.rows.length === 1 && categoryKeys(result.rows).length === 0 ? num(result.rows[0]!.value) : null;
  const breakdownDims = (metric?.dimensions ?? []).filter(
    (d) => !metric?.forcedDimensions.includes(d) && d !== "person" && d !== "venue",
  );
  const inapplicable = inapplicableFilters(filters, metric);
  const outOfScope = meta?.outOfScope === true;
  const drillable = !!metric?.drill && metric.dataClass !== "S2" && !outOfScope;
  const exportable = caps.canExport && !outOfScope;
  const errorCode = isApiError(query.error) ? query.error.code : null;

  return (
    <section
      aria-labelledby={headingId}
      aria-busy={query.isFetching || undefined}
      className={cn("flex min-w-0 flex-col gap-3 rounded-lg border border-border bg-surface p-4 shadow-card sm:p-5", wide && "lg:col-span-2", className)}
    >
      <header className="flex flex-col gap-1.5">
        <div className="flex items-start justify-between gap-2">
          <Heading id={headingId} className="font-sans text-sm leading-5 font-semibold text-fg">
            {label}
          </Heading>
          <div className="flex shrink-0 items-center gap-1">
            {metric ? <DataClassBadge cls={metric.dataClass} /> : null}
            {(meta?.definition.set ?? metric?.set) ? <SetExplainer set={(meta?.definition.set ?? metric?.set)!} /> : null}
          </div>
        </div>
        {meta?.frozenPeriod ? (
          <Badge variant="neutral" className="self-start">
            <Snowflake aria-hidden="true" />
            {t("frozenBadge", { code: meta.frozenPeriod })}
          </Badge>
        ) : null}
      </header>

      <div className="min-h-12 flex-1">
        {!metric || (query.isPending && !query.data) ? (
          <Skeleton className={wide ? "h-40" : "h-10 w-32"} />
        ) : query.error ? (
          caps.mfaLocked && errorCode && (MFA_CODES as readonly string[]).includes(errorCode) ? (
            <p className="flex items-start gap-2 text-sm text-muted">
              <ShieldAlert className="mt-0.5 size-4 shrink-0 text-warning" aria-hidden="true" />
              {t("mfaLockedCard")}
            </p>
          ) : errorCode && (ACCESS_CODES as readonly string[]).includes(errorCode) ? (
            <p className="flex items-start gap-2 text-sm text-muted">
              <Lock className="mt-0.5 size-4 shrink-0" aria-hidden="true" />
              {problem(query.error)}
            </p>
          ) : (
            <Callout variant={errorCode === "year_range_required" || errorCode === "source_without_yearly_series" ? "info" : "danger"}>
              {problem(query.error)}
            </Callout>
          )
        ) : result ? (
          <div className={cn("transition-opacity", query.isFetching && "opacity-60")}>
            <ResultView rows={result.rows} ctx={ctx} compact={!wide} />
          </div>
        ) : null}
      </div>

      {meta && meta.suppressed > 0 ? <SuppressionNote k={meta.k} count={meta.suppressed} /> : null}
      {meta && typeof meta.hiddenForCoverage === "number" && meta.hiddenForCoverage > 0 && result && result.rows.length > 1 ? (
        <p className="text-xs text-muted">{t("hiddenForCoverageNote", { count: meta.hiddenForCoverage })}</p>
      ) : null}
      {meta && typeof meta.projectsWithoutBudget === "number" ? (
        <p className="text-xs text-muted">{t("projectsWithoutBudget", { count: meta.projectsWithoutBudget })}</p>
      ) : null}
      {meta && result ? <ResultNotes result={result} /> : null}
      {inapplicable.length > 0 ? (
        <p className="text-xs text-muted">
          {t("filtersNotApplied", { filters: inapplicable.map((f) => t(`filterName.${f as "year"}`)).join(", ") })}
        </p>
      ) : null}

      {meta ? <MetaLine result={result!} /> : null}

      {metric ? (
        <footer className="-mx-1 flex flex-wrap items-center gap-1 border-t border-border pt-2">
          <DefinitionDialog metric={metric} meta={meta} />
          {drillable && request ? <DrillDialog request={request} ctx={ctx} cardValue={singleValue} /> : null}
          {exportable && request ? (
            <ExportMenu
              request={request}
              label={label}
              namedAllowed={caps.canExportNamed && meta?.level === "A" && metric.drill && metric.dataClass !== "S2"}
            />
          ) : null}
          {breakdown && breakdownDims.length > 0 ? (
            <div className="ms-auto flex items-center gap-1.5">
              <label htmlFor={selectId} className="text-xs text-muted">
                {t("breakdown")}
              </label>
              <Select
                id={selectId}
                className="h-7 w-36 text-xs"
                value={groupBy[0] ?? NONE}
                onValueChange={(v) => setGroupBy(v === NONE ? [] : [v])}
                options={[
                  { value: NONE, label: t("breakdownNone") },
                  ...breakdownDims.map((d) => ({ value: d, label: t(`dimension.${d as "year"}`) })),
                ]}
              />
            </div>
          ) : null}
        </footer>
      ) : null}
    </section>
  );
}

const RESULT_NOTES = [
  "rows_not_additive",
  "self_citations_not_provided_by_source",
  "profile_level_values_never_summed",
  "currencies_not_additive_except_converted_values",
] as const;
type ResultNoteCode = (typeof RESULT_NOTES)[number];

function isResultNote(v: unknown): v is ResultNoteCode {
  return typeof v === "string" && (RESULT_NOTES as readonly string[]).includes(v);
}

/**
 * Explanations the server attaches to a result (meta): non-additive rows, self-citation availability,
 * profile values, converted totals and unconverted amounts, reference dates. Developer text is never
 * shown verbatim; only known codes are translated.
 */
function ResultNotes({ result }: { result: StatsResult }) {
  const t = useTranslations("stats");
  const instant = useInstant();
  const format = useFormatter();
  const meta = result.meta;
  const notes: string[] = [];
  if (isResultNote(meta.note)) notes.push(t(`resultNote.${meta.note}`));
  const base = typeof meta.baseCurrency === "string" ? meta.baseCurrency.trim() : null;
  const total = num(meta.totalConverted);
  if (base && total !== null && /^[A-Z]{3}$/.test(base)) {
    notes.push(t("money.total", { amount: format.number(total, { style: "currency", currency: base, maximumFractionDigits: 0 }) }));
  }
  if (Array.isArray(meta.unconverted) && meta.unconverted.length > 0) {
    const items = (meta.unconverted as { currency?: unknown; years?: unknown }[])
      .map((u) => `${String(u.currency ?? "").trim()}${Array.isArray(u.years) && u.years.length ? ` (${u.years.join(", ")})` : ""}`)
      .join("; ");
    notes.push(t("money.unconvertedNote", { items }));
  }
  if (typeof meta.withoutAmount === "number" && meta.withoutAmount > 0) notes.push(t("withoutAmount", { count: meta.withoutAmount }));
  if (typeof meta.foreignCountries === "number") notes.push(t("foreignCountries", { count: meta.foreignCountries }));
  if (typeof meta.referenceDate === "string") notes.push(t("referenceDate", { date: meta.referenceDate }));
  if (typeof meta.profileNote === "string") notes.push(t("profileNote"));
  if (meta.notRanking === true) notes.push(t("notRanking"));
  const computedAt = result.rows.length === 1 ? result.rows[0]!.computedAt : undefined;
  if (typeof computedAt === "string" || typeof computedAt === "number") notes.push(t("computedAt", { date: instant(computedAt) }));
  if (notes.length === 0) return null;
  return (
    <ul className="flex flex-col gap-1 text-xs leading-5 text-muted">
      {notes.map((n, i) => (
        <li key={i}>{n}</li>
      ))}
    </ul>
  );
}

/** Data date, source labels, coverage ratio, counting and visibility level of a result. */
export function MetaLine({ result }: { result: StatsResult }) {
  const t = useTranslations("stats");
  const instant = useInstant();
  const sourceLabel = useSourceLabel();
  const fmt = useStatsFormat();
  const meta = result.meta;
  const code = meta.definition.code;
  const rowCoverage = result.rows.length === 1 ? result.rows[0]!.coverage : undefined;
  const coverage = meta.coverage ?? rowCoverage;
  const coverageOf = coverageKind(meta.coverageOf ?? meta.definition.coverageOf);
  const sources = meta.sources ?? (code.startsWith("cit.") ? [meta.citationSource] : []);
  const items: string[] = [];
  items.push(meta.frozenPeriod ? t("meta.frozen", { code: meta.frozenPeriod }) : meta.dataAsOf ? t("meta.dataAsOf", { date: instant(meta.dataAsOf) }) : t("meta.live"));
  if (sources.length) items.push(t("meta.source", { source: sources.map((s) => sourceLabel(s)).join(", ") }));
  if (code.startsWith("q.")) items.push(t("meta.quartileSource", { source: sourceLabel(meta.quartileSource) }));
  if (coverage !== undefined && coverage !== null) {
    items.push(
      coverageOf
        ? t("meta.coverageOf", { ratio: fmt.percent(coverage), of: t(`coverageOf.${coverageOf}`) })
        : t("meta.coverage", { ratio: fmt.percent(coverage) }),
    );
  }
  if (meta.definition.set) items.push(t("meta.counting", { counting: t(`countingName.${meta.counting}`) }));
  return (
    <p className="flex flex-wrap items-center gap-x-2 gap-y-1 text-xs text-muted">
      {items.map((s, i) => (
        <span key={i}>
          {i > 0 ? <span aria-hidden="true" className="me-2">{"·"}</span> : null}
          {s}
        </span>
      ))}
      {meta.level === "T" ? <Badge variant="outline">{t("meta.levelT")}</Badge> : null}
      {meta.outOfScope ? <Badge variant="warning">{t("meta.outOfScope")}</Badge> : null}
    </p>
  );
}
