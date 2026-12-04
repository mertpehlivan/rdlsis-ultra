"use client";

import dynamic from "next/dynamic";
import { useTranslations } from "next-intl";
import { useId, useMemo } from "react";
import { DataTable, type Column } from "@/components/ui/data-table";
import { Skeleton } from "@/components/ui/skeleton";
import { Tabs, TabsContent, TabsList, TabsTrigger } from "@/components/ui/tabs";
import type { StatsRow, ValueUnit } from "@/lib/api/analytics-types";
import { cn } from "@/lib/utils";
import type { BarDatum, ColumnDatum, Series } from "./charts";
import { useStatsFormat } from "./format";
import { categoryKeys, cellState, isPercentMetric, isWorkList, measureKeys, num, type CategoryKey, type MeasureKey } from "./model";
import { ConvertedMoney, isConvertedMoney, isWideTable, WideTable } from "./table-view";

const chartLoading = () => <Skeleton className="h-48 w-full" />;
const BarChart = dynamic(() => import("./charts").then((m) => m.BarChart), { ssr: false, loading: chartLoading });
const ColumnChart = dynamic(() => import("./charts").then((m) => m.ColumnChart), { ssr: false, loading: chartLoading });
const Legend = dynamic(() => import("./charts").then((m) => m.Legend), { ssr: false });

export interface ResultContext {
  code: string;
  label: string;
  unit: ValueUnit | undefined;
  fractional: boolean;
  k: number | null;
  minCoverage?: number;
}

const ORDINAL: readonly string[] = ["year", "academicYear"];

/** One cell value, honouring suppression: n < k is never shown as 0 (istatistik §2.12). */
export function ValueCell({ row, ctx, className }: { row: StatsRow; ctx: ResultContext; className?: string }) {
  const t = useTranslations("stats");
  const fmt = useStatsFormat();
  const state = cellState(row);
  if (state === "suppressed") {
    return (
      <span className={cn("inline-flex items-center gap-1 text-muted italic", className)} title={t("suppressedTitle", { k: ctx.k ?? 10 })}>
        {t("suppressed", { k: ctx.k ?? 10 })}
      </span>
    );
  }
  if (state === "hiddenCoverage") {
    return (
      <span className={cn("text-muted italic", className)} title={t("hiddenCoverageTitle")}>
        {t("hiddenCoverage", { min: fmt.percent(ctx.minCoverage ?? 0.5) })}
      </span>
    );
  }
  if (state === "undefined") {
    return (
      <span className={cn("text-muted", className)} title={t("undefinedValue")}>
        {"—"}
        <span className="sr-only">{t("undefinedValue")}</span>
      </span>
    );
  }
  return (
    <span className={className}>
      {fmt.value(row.value, {
        code: ctx.code,
        unit: ctx.unit,
        fractional: ctx.fractional,
        // converted money rows: the value is in the base currency, the row's currency is the original one
        currency: typeof row.baseCurrency === "string" ? row.baseCurrency : typeof row.currency === "string" ? row.currency : null,
      })}
      {row.partial === true ? <span className="ms-1 text-xs text-muted">{t("partialTerm")}</span> : null}
    </span>
  );
}

function rowKey(row: StatsRow, cats: readonly string[], i: number): string {
  return cats.length ? cats.map((c) => String(row[c] ?? "∅")).join("|") : String(i);
}

function useMeasureLabel() {
  const t = useTranslations("stats.measure");
  return (k: MeasureKey) => t(k);
}

/** Generic rendering of a query result: single value, compact list, chart + table, or work list. */
export function ResultView({
  rows,
  ctx,
  compact = false,
  tableOnly = false,
}: {
  rows: StatsRow[];
  ctx: ResultContext;
  compact?: boolean;
  /** Render only the data table (the caller draws its own chart). */
  tableOnly?: boolean;
}) {
  const t = useTranslations("stats");
  const fmt = useStatsFormat();
  const measureLabel = useMeasureLabel();
  const tabsId = useId();
  const cats = useMemo(() => categoryKeys(rows), [rows]);
  const measures = useMemo(() => measureKeys(rows), [rows]);

  if (rows.length === 0) {
    return <p className="py-4 text-sm text-muted">{t("noData")}</p>;
  }
  if (isWorkList(rows)) return <WorkRows rows={rows} ctx={ctx} />;
  if (isConvertedMoney(rows)) return <ConvertedMoney rows={rows} ctx={ctx} />;
  if (isWideTable(ctx.code, ctx.unit, rows)) return <WideTable rows={rows} ctx={ctx} />;

  if (cats.length === 0) {
    const r = rows[0]!;
    return (
      <div className="flex flex-col gap-1">
        <p className="font-serif text-3xl leading-tight font-semibold tabular-nums [overflow-wrap:anywhere]">
          <ValueCell row={r} ctx={ctx} />
        </p>
        <SecondaryMeasures row={r} measures={measures} label={measureLabel} />
      </div>
    );
  }

  const pct = isPercentMetric(ctx.code, ctx.unit);
  const formatNumber = (v: number) =>
    fmt.value(v, { code: ctx.code, unit: ctx.unit, fractional: ctx.fractional });

  if (compact && cats.length === 1 && rows.length <= 8) {
    const key = cats[0]!;
    return (
      <dl className="flex flex-col divide-y divide-border text-sm">
        {rows.map((r, i) => (
          <div key={rowKey(r, cats, i)} className="flex items-baseline justify-between gap-3 py-1.5">
            <dt className="min-w-0 truncate text-muted" title={fmt.category(r, key)}>
              {fmt.category(r, key)}
            </dt>
            <dd className="shrink-0 font-semibold tabular-nums">
              <ValueCell row={r} ctx={ctx} />
            </dd>
          </div>
        ))}
      </dl>
    );
  }

  const columns: Column<StatsRow>[] = [
    ...cats.map(
      (c: CategoryKey): Column<StatsRow> => ({
        id: c,
        header: t(`dimension.${c}`),
        sortValue: (r) => (ORDINAL.includes(c) ? (num(r[c]) ?? String(r[c] ?? "")) : fmt.category(r, c)),
        cell: (r) => <span className="font-medium">{fmt.category(r, c)}</span>,
      }),
    ),
    {
      id: "value",
      header: ctx.label,
      className: "text-end",
      sortValue: (r) => (cellState(r) === "value" ? num(r.value) : null),
      cell: (r) => <ValueCell row={r} ctx={ctx} className="tabular-nums" />,
    },
    ...measures.map(
      (m): Column<StatsRow> => ({
        id: m,
        header: measureLabel(m),
        className: "text-end",
        hideBelow: "md",
        sortValue: (r) => num(r[m]),
        cell: (r) => (
          <span className="text-muted tabular-nums">
            {m === "share" || m === "coverage" ? fmt.percent(r[m]) : fmt.plain(r[m])}
          </span>
        ),
      }),
    ),
  ];

  const display = (r: StatsRow) =>
    fmt.value(r.value, { code: ctx.code, unit: ctx.unit, fractional: ctx.fractional, currency: null });
  const chart = chartFor(rows, cats, ctx, fmt.category, pct, display);
  const table = (
    <DataTable
      caption={ctx.label}
      columns={columns}
      rows={rows}
      getRowId={(r) => rowKey(r, cats, rows.indexOf(r))}
      empty={<p className="px-4 py-6 text-sm text-muted">{t("noData")}</p>}
    />
  );
  if (!chart || tableOnly) return table;

  const summary = t("chartSummary", { metric: ctx.label, count: rows.length });
  return (
    <Tabs defaultValue="chart" id={tabsId}>
      <TabsList aria-label={t("viewLabel")}>
        <TabsTrigger value="chart">{t("viewChart")}</TabsTrigger>
        <TabsTrigger value="table">{t("viewTable")}</TabsTrigger>
      </TabsList>
      <TabsContent value="chart" className="flex flex-col gap-2">
        {chart.kind === "bar" ? (
          <BarChart data={chart.bars} summary={summary} suppressedLabel={t("suppressed", { k: ctx.k ?? 10 })} />
        ) : (
          <>
            <ColumnChart
              data={chart.columns}
              series={chart.series}
              summary={summary}
              mode={chart.stacked ? "stacked" : "grouped"}
              format={formatNumber}
              integer={chart.integer}
            />
            <Legend series={chart.series} />
          </>
        )}
        <p className="text-xs text-muted">{t("chartTableHint")}</p>
      </TabsContent>
      <TabsContent value="table">{table}</TabsContent>
    </Tabs>
  );
}

type ChartSpec =
  | { kind: "bar"; bars: BarDatum[] }
  | { kind: "columns"; columns: ColumnDatum[]; series: Series[]; stacked: boolean; integer: boolean };

function chartFor(
  rows: StatsRow[],
  cats: CategoryKey[],
  ctx: ResultContext,
  label: (r: StatsRow, k: string) => string,
  pct: boolean,
  display: (r: StatsRow) => string,
): ChartSpec | null {
  if (rows.length < 2 || cats.length > 2 || ctx.unit === "MONEY") return null;
  const axis = cats.find((c) => ORDINAL.includes(c));
  const additive = !pct && ctx.unit !== "RATIO" && ctx.unit !== "INDEX" && ctx.unit !== "HOURS";
  if (axis) {
    const other = cats.find((c) => c !== axis);
    // non-additive breakdowns (index, SDG: one work in several rows) are never stacked
    const stacked = additive && other !== "index" && other !== "sdg";
    const seriesMap = new Map<string, Series>();
    const cols = new Map<string, ColumnDatum>();
    for (const r of rows) {
      const x = String(r[axis] ?? "");
      const sKey = other ? String(r[other] ?? "") : "value";
      if (!seriesMap.has(sKey)) seriesMap.set(sKey, { key: sKey, label: other ? label(r, other) : ctx.label });
      const col = cols.get(x) ?? { key: x, label: x, values: {} };
      col.values[sKey] = cellState(r) === "value" ? num(r.value) : null;
      cols.set(x, col);
    }
    const series = [...seriesMap.values()];
    if (series.length > 10) return null;
    // counts: a year without rows is a real zero (distinct works per year), so the axis has no gaps
    if (additive && axis === "year") {
      const years = [...cols.keys()].map(Number).filter(Number.isInteger);
      for (let y = Math.min(...years); y <= Math.max(...years); y++) {
        if (!cols.has(String(y))) {
          cols.set(String(y), { key: String(y), label: String(y), values: Object.fromEntries(series.map((x) => [x.key, 0])) });
        }
      }
    }
    const columns = [...cols.values()].sort((a, b) => a.key.localeCompare(b.key, undefined, { numeric: true }));
    return { kind: "columns", columns, series, stacked, integer: additive && !ctx.fractional };
  }
  if (cats.length !== 1) return null;
  const c = cats[0]!;
  const bars: BarDatum[] = rows.slice(0, 25).map((r, i) => {
    const state = cellState(r);
    return {
      key: `${String(r[c] ?? "")}-${i}`,
      label: label(r, c),
      value: state === "value" ? num(r.value) : null,
      display: state === "value" ? display(r) : "—",
      suppressed: state === "suppressed",
    };
  });
  return { kind: "bar", bars };
}

function SecondaryMeasures({
  row,
  measures,
  label,
}: {
  row: StatsRow;
  measures: MeasureKey[];
  label: (k: MeasureKey) => string;
}) {
  const fmt = useStatsFormat();
  const shown = measures.filter((m) => m !== "coverage");
  if (shown.length === 0) return null;
  return (
    <dl className="flex flex-wrap gap-x-4 gap-y-1 text-xs text-muted">
      {shown.map((m) => (
        <div key={m} className="flex gap-1">
          <dt>{label(m)}</dt>
          <dd className="font-medium text-fg tabular-nums">{m === "share" ? fmt.percent(row[m]) : fmt.plain(row[m])}</dd>
        </div>
      ))}
    </dl>
  );
}

/** Works returned as rows (e.g. most cited works): a list of works, not a ranking of people. */
function WorkRows({ rows, ctx }: { rows: StatsRow[]; ctx: ResultContext }) {
  const t = useTranslations("stats");
  return (
    <ol className="flex flex-col divide-y divide-border text-sm">
      {rows.map((r, i) => (
        <li key={String(r.work_id ?? i)} className="flex items-start justify-between gap-3 py-2">
          <div className="min-w-0">
            <p className="line-clamp-2 font-medium">{typeof r.title === "string" ? r.title : t("untitled")}</p>
            <p className="text-xs text-muted">
              {[r.year, r.venue_name, r.internalAuthors].filter((x) => x !== null && x !== undefined && x !== "").join(" · ")}
            </p>
          </div>
          <span className="shrink-0 font-semibold tabular-nums">
            <ValueCell row={r} ctx={ctx} />
          </span>
        </li>
      ))}
    </ol>
  );
}
