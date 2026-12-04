"use client";

import { useFormatter, useTranslations } from "next-intl";
import { useMemo, useState } from "react";
import { Badge } from "@/components/ui/badge";
import { DataTable, type Column } from "@/components/ui/data-table";
import { useUnitNames } from "@/features/org/units";
import { useRefLabel } from "@/features/reference/ref-options";
import type { StatsRow } from "@/lib/api/analytics-types";
import { useLocalDate } from "@/lib/use-format";
import { useSourceLabel, useStatsFormat } from "./format";
import { categoryKeys, cellState, num } from "./model";
import type { ResultContext } from "./result-view";

const PAGE = 50;

/** Keys never shown as columns (identifiers, wire helpers); labelled keys render through `<key>Label`. */
const HIDDEN = new Set(["work_id", "record_id", "person_id", "unit_id", "public_id", "annualPartial", "baseCurrency", "rates", "missingRateYears"]);
/** Per-source columns of the researcher table (citations / h-index from the set, and the sources' own profile values). */
const PER_SOURCE = /^(citations|h|profileH|profileCitations)([A-Z][A-Z_]*)$/;
const ISO_INSTANT = /^\d{4}-\d{2}-\d{2}(T[\d:.]+Z?)?$/;

/** Whole-row tables (researcher table, teaching load per person, …): every column the metric returns. */
export function isWideTable(code: string, unit: string | undefined, rows: readonly StatsRow[]): boolean {
  if (rows.length === 0) return false;
  if (unit === "MIXED" || code.endsWith(".table")) return true;
  return false;
}

/** Money rows converted into the base currency (rate source, date and unconverted part on every row). */
export function isConvertedMoney(rows: readonly StatsRow[]): boolean {
  return rows.length > 0 && "baseCurrency" in rows[0]! && "convertedAmount" in rows[0]!;
}

function useColumnLabel(ctx: ResultContext) {
  const t = useTranslations("stats");
  const sourceLabel = useSourceLabel();
  return (key: string): string => {
    if (key === "value") return ctx.code === "teach.table" ? t("column.annual") : ctx.label;
    const m = PER_SOURCE.exec(key);
    if (m) return t(`column.${m[1] as "citations"}PerSource`, { source: sourceLabel(m[2]) });
    const has = t.has as (k: string) => boolean;
    if (has(`column.${key}`)) return t(`column.${key}` as "column.works");
    if (has(`dimension.${key}`)) return t(`dimension.${key}` as "dimension.year");
    if (has(`measure.${key}`)) return t(`measure.${key}` as "measure.works");
    return key.replace(/([a-z])([A-Z])/g, "$1 $2");
  };
}

/**
 * Generic rendering of whole-row (named) tables: all columns, labels for codes, client-side paging so
 * long tables (no row limit on the server) stay usable. Rows are the metric's rows unchanged; export
 * goes through the card's export menu with the same request.
 */
export function WideTable({ rows, ctx }: { rows: StatsRow[]; ctx: ResultContext }) {
  const t = useTranslations("stats");
  const tc = useTranslations("common");
  const fmt = useStatsFormat();
  const localDate = useLocalDate();
  const label = useColumnLabel(ctx);
  const titleLabel = useRefLabel("academic_title");
  const positionLabel = useRefLabel("staff_position");
  const schemeLabel = useRefLabel("identifier_scheme");
  const { name: unitName } = useUnitNames();
  const [page, setPage] = useState(0);

  const keys = useMemo(() => {
    const seen = new Set<string>();
    for (const r of rows) for (const k of Object.keys(r)) seen.add(k);
    const out = [...seen].filter((k) => !HIDDEN.has(k) && !(k.endsWith("Label") && seen.has(k.slice(0, -5))));
    // the researcher table repeats the work count as `value`
    return seen.has("works") ? out.filter((k) => k !== "value") : out;
  }, [rows]);

  const render = (r: StatsRow, k: string) => {
    const v = r[k];
    if (k === "value") {
      const state = cellState(r);
      if (state !== "value") return <span className="text-muted">{state === "suppressed" ? t("suppressed", { k: ctx.k ?? 10 }) : "—"}</span>;
      return (
        <span className="tabular-nums">
          {fmt.value(v, { code: ctx.code, unit: ctx.unit === "MIXED" ? undefined : ctx.unit, fractional: ctx.fractional })}
          {r.annualPartial === true ? <span className="ms-1 text-xs text-muted">{t("column.partialYear")}</span> : null}
        </span>
      );
    }
    const server = r[`${k}Label`];
    if (typeof server === "string" && server) return server;
    if (v === null || v === undefined || v === "") return <span className="text-muted">{"—"}</span>;
    if (k === "person") return <span className="font-mono text-xs">{String(v).slice(0, 8)}</span>;
    if (k === "unitId") return unitName(String(v)) || String(v);
    if (k === "title") return titleLabel(String(v));
    if (k === "position") return positionLabel(String(v));
    if (k === "identifiers") return String(v).split(",").filter(Boolean).map(schemeLabel).join(", ");
    if (typeof v === "boolean") return v ? tc("yes") : tc("no");
    if (typeof v === "string" && ISO_INSTANT.test(v)) return <span className="whitespace-nowrap">{localDate(v)}</span>;
    if (categoryKeys([{ [k]: v }]).length > 0) return fmt.category(r, k);
    const n = num(v);
    return n === null ? String(v) : <span className="tabular-nums">{fmt.plain(n)}</span>;
  };

  const columns: Column<StatsRow>[] = keys.map((k) => {
    const numeric = rows.some((r) => typeof r[k] === "number") && k !== "academicYear" && k !== "year";
    return {
      id: k,
      header: label(k),
      className: numeric ? "text-end" : undefined,
      sortValue: (r) => {
        const v = r[k];
        if (typeof r[`${k}Label`] === "string") return String(r[`${k}Label`]);
        const n = num(v);
        return n ?? (v === null || v === undefined ? null : String(v));
      },
      cell: (r) => render(r, k),
    };
  });

  const paged = rows.length > PAGE ? rows.slice(page * PAGE, page * PAGE + PAGE) : rows;
  return (
    <DataTable
      caption={ctx.label}
      columns={columns}
      rows={paged}
      getRowId={(r) => `${String(r.person ?? "")}|${String(r.academicYear ?? "")}|${rows.indexOf(r)}`}
      empty={<p className="px-4 py-6 text-sm text-muted">{t("noData")}</p>}
      pagination={rows.length > PAGE ? { page, size: PAGE, total: rows.length, onPageChange: setPage } : undefined}
    />
  );
}

interface RateUsed {
  year: number;
  rate: number | string;
  source: string | null;
  date: string | null;
}

/**
 * Base-currency equivalents (prj.budget.tryEquivalent, scholarship amounts): every currency stays its
 * own row with the original amount, the converted part at the rate of each year (source and date shown)
 * and the unconverted part with the years that have no rate. Nothing is guessed or dropped.
 */
export function ConvertedMoney({ rows, ctx }: { rows: StatsRow[]; ctx: ResultContext }) {
  const t = useTranslations("stats");
  const format = useFormatter();
  const fmt = useStatsFormat();
  const localDate = useLocalDate();
  const cats = categoryKeys(rows).filter((c) => c !== "currency");
  const money = (v: unknown, currency: unknown) => {
    const n = num(v);
    if (n === null) return "—";
    return typeof currency === "string" && /^[A-Z]{3}$/.test(currency.trim())
      ? format.number(n, { style: "currency", currency: currency.trim(), maximumFractionDigits: 0 })
      : format.number(n, { maximumFractionDigits: 2 });
  };

  const columns: Column<StatsRow>[] = [
    ...cats.map(
      (c): Column<StatsRow> => ({
        id: c,
        header: t(`dimension.${c as "year"}`),
        sortValue: (r) => fmt.category(r, c),
        cell: (r) => <span className="font-medium">{fmt.category(r, c)}</span>,
      }),
    ),
    {
      id: "currency",
      header: t("dimension.currency"),
      sortValue: (r) => String(r.currency ?? ""),
      cell: (r) => <span className="font-mono">{String(r.currency ?? "").trim()}</span>,
    },
    {
      id: "amount",
      header: t("money.original"),
      className: "text-end",
      sortValue: (r) => num(r.amount),
      cell: (r) => <span className="tabular-nums">{money(r.amount, r.currency)}</span>,
    },
    {
      id: "converted",
      header: t("money.converted", { base: String(rows[0]?.baseCurrency ?? "") }),
      className: "text-end",
      sortValue: (r) => num(r.convertedAmount),
      cell: (r) => <span className="font-semibold tabular-nums">{money(r.convertedAmount, r.baseCurrency)}</span>,
    },
    {
      id: "unconverted",
      header: t("money.unconverted"),
      className: "text-end",
      sortValue: (r) => num(r.unconvertedAmount),
      cell: (r) => {
        const n = num(r.unconvertedAmount);
        const years = Array.isArray(r.missingRateYears) ? (r.missingRateYears as unknown[]).map(String) : [];
        return n && n > 0 ? (
          <span className="flex flex-col items-end gap-0.5">
            <span className="tabular-nums text-warning">{money(n, r.currency)}</span>
            {years.length ? <Badge variant="warning">{t("money.noRate", { years: years.join(", ") })}</Badge> : null}
          </span>
        ) : (
          <span className="text-muted">{"—"}</span>
        );
      },
    },
    {
      id: "rates",
      header: t("money.rates"),
      hideBelow: "md",
      cell: (r) => {
        const used = Array.isArray(r.rates) ? (r.rates as RateUsed[]) : [];
        const cur = String(r.currency ?? "").trim();
        const base = String(r.baseCurrency ?? "").trim();
        if (cur === base) return <span className="text-xs text-muted">{t("money.baseRow")}</span>;
        if (used.length === 0) return <span className="text-xs text-muted">{"—"}</span>;
        return (
          <ul className="flex flex-col gap-0.5 text-xs">
            {used.map((u) => (
              <li key={u.year}>
                {t("money.rateLine", {
                  year: String(u.year),
                  currency: cur,
                  rate: format.number(num(u.rate) ?? 0, { maximumFractionDigits: 6 }),
                  base,
                })}
                <span className="block text-muted">{[u.source, u.date ? localDate(u.date) : null].filter(Boolean).join(" · ")}</span>
              </li>
            ))}
          </ul>
        );
      },
    },
  ];
  return (
    <DataTable
      caption={ctx.label}
      columns={columns}
      rows={rows}
      getRowId={(r) => [...cats.map((c) => String(r[c] ?? "")), String(r.currency ?? "")].join("|")}
      empty={<p className="px-4 py-6 text-sm text-muted">{t("noData")}</p>}
    />
  );
}
