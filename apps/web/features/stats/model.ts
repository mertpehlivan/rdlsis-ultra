import type {
  Counting,
  MetricInfo,
  StatsFilters,
  StatsOptions,
  StatsRequest,
  StatsRow,
  ValueUnit,
  WorkSet,
} from "@/lib/api/analytics-types";

/**
 * Filter state of the statistics area (istatistik-roller-panolar §5 standard filter bar).
 * Persisted in the URL so a view can be bookmarked, shared and reloaded; every card derives its
 * request from it, keeping only the filters its metric accepts (the server rejects the others).
 */
export interface StatsFilterState {
  /** Inclusive year range; null = all years. */
  years: [number, number] | null;
  /** "2024-2025" (teaching metrics) — alternative to the year range. */
  academicYear: string | null;
  unit: string | null;
  type: string | null;
  index: string | null;
  title: string | null;
  position: string | null;
  citationSource: string | null;
  quartileSource: string | null;
  counting: Counting;
  /** null = each metric's own default set. */
  set: WorkSet | null;
  /** Frozen period code; null = live data. */
  period: string | null;
}

export function currentYear(): number {
  return new Date().getFullYear();
}

export function defaultYears(): [number, number] {
  const y = currentYear();
  return [y - 4, y];
}

const CODE = /^[A-Za-z0-9_.:\-]{1,120}$/;
const UUID = /^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$/i;

function code(v: string | null): string | null {
  return v && CODE.test(v) ? v : null;
}

export function parseFilters(params: URLSearchParams): StatsFilterState {
  const y = params.get("y");
  let years: [number, number] | null = defaultYears();
  if (y === "all") years = null;
  else if (y) {
    const m = /^(\d{4})(?:-(\d{4}))?$/.exec(y);
    if (m) {
      const from = Number(m[1]);
      const to = m[2] ? Number(m[2]) : from;
      years = from <= to ? [from, to] : [to, from];
    }
  }
  const ay = params.get("ay");
  const unit = params.get("unit");
  const set = params.get("set");
  return {
    years,
    academicYear: ay && /^\d{4}-\d{4}$/.test(ay) ? ay : null,
    unit: unit && UUID.test(unit) ? unit : null,
    type: code(params.get("type")),
    index: code(params.get("index")),
    title: code(params.get("title")),
    position: code(params.get("position")),
    citationSource: code(params.get("cs")),
    quartileSource: code(params.get("qs")),
    counting: params.get("count") === "fractional" ? "fractional" : "whole",
    set: set === "E1" || set === "E2" || set === "E3" ? set : null,
    period: code(params.get("period")),
  };
}

export function filtersToParams(f: StatsFilterState): URLSearchParams {
  const p = new URLSearchParams();
  const d = defaultYears();
  if (f.years === null) p.set("y", "all");
  else if (f.years[0] !== d[0] || f.years[1] !== d[1]) {
    p.set("y", f.years[0] === f.years[1] ? String(f.years[0]) : `${f.years[0]}-${f.years[1]}`);
  }
  const put = (k: string, v: string | null) => {
    if (v) p.set(k, v);
  };
  put("ay", f.academicYear);
  put("unit", f.unit);
  put("type", f.type);
  put("index", f.index);
  put("title", f.title);
  put("position", f.position);
  put("cs", f.citationSource);
  put("qs", f.quartileSource);
  if (f.counting === "fractional") p.set("count", "fractional");
  put("set", f.set);
  put("period", f.period);
  return p;
}

/** Filter keys of the state that a metric may not accept (shown as "not applied" on the card). */
export function inapplicableFilters(f: StatsFilterState, metric: MetricInfo | undefined): string[] {
  if (!metric) return [];
  const allowed = new Set(metric.filters);
  const out: string[] = [];
  if (f.years && !allowed.has("year")) out.push("year");
  if (f.academicYear && !allowed.has("academicYear")) out.push("academicYear");
  if (f.unit && !allowed.has("unit")) out.push("unit");
  if (f.type && !allowed.has("type")) out.push("type");
  if (f.index && !allowed.has("index")) out.push("index");
  if (f.title && !allowed.has("title")) out.push("title");
  if (f.position && !allowed.has("position")) out.push("position");
  return out;
}

export interface BuildOptions {
  groupBy?: string[];
  /** Overrides the unit of the filter bar (comparison views). */
  unit?: string | null;
  extraOptions?: StatsOptions;
}

/**
 * The query object of a card. Built once and reused verbatim for query, drill (plus page/size)
 * and export (plus format), as the counting contract requires (istatistik §2.11).
 */
export function buildRequest(metric: MetricInfo, f: StatsFilterState, opts: BuildOptions = {}): StatsRequest {
  const allowed = new Set(metric.filters);
  const filters: StatsFilters = {};
  if (f.years && allowed.has("year")) filters.year = f.years;
  if (f.academicYear && allowed.has("academicYear")) filters.academicYear = f.academicYear;
  const unit = opts.unit === undefined ? f.unit : opts.unit;
  if (unit && allowed.has("unit")) filters.unit = unit;
  if (f.type && allowed.has("type")) filters.type = [f.type];
  if (f.index && allowed.has("index")) filters.index = [f.index];
  if (f.title && allowed.has("title")) filters.title = [f.title];
  if (f.position && allowed.has("position")) filters.position = [f.position];

  const options: StatsOptions = { counting: f.counting };
  if (metric.set && f.set) options.set = f.set;
  if (f.citationSource) options.citationSource = f.citationSource;
  if (f.quartileSource) options.quartileSource = f.quartileSource;
  if (f.period) options.period = f.period;
  Object.assign(options, opts.extraOptions);
  const groupBy = (opts.groupBy ?? []).filter((g) => metric.dimensions.includes(g) && !metric.forcedDimensions.includes(g));
  return { metric: metric.code, filters, groupBy, options };
}

/* ---------- rows ---------- */

/** Keys that identify a row (dimension codes and discriminators), in display order. */
export const CATEGORY_KEYS = [
  "year",
  "academicYear",
  "semester",
  "unit",
  "title",
  "position",
  "type",
  "subType",
  "group",
  "funderClass",
  "funder",
  "grantor",
  "collaboration",
  "scope",
  "office",
  "status",
  "role",
  "language",
  "oa",
  "index",
  "bestIndex",
  "quartile",
  "sdg",
  "venue",
  "keyword",
  "country",
  "person",
  "gender",
  "ageBand",
  "abroad",
  "degreeLevel",
  "adminPosition",
  "studentOrigin",
  "scheme",
  "source",
  "currency",
] as const;
export type CategoryKey = (typeof CATEGORY_KEYS)[number];

/** Secondary measures shown as extra table columns when present. */
export const MEASURE_KEYS = [
  "numerator",
  "denominator",
  "share",
  "coverage",
  "works",
  "covered",
  "citations",
  "perWork",
  "staff",
  "persons",
  "courses",
  "withIdentifier",
  "total",
  "projects",
  "proxyYear",
  "international",
  "known",
  "records",
  "citationsTotal",
  "students",
  "match",
  "explained",
  "noOverview",
  "unexplainedWorks",
  "pendingInbox",
  "rejected",
  "manualOnly",
  "excludedByRule",
  "mergePending",
] as const;
export type MeasureKey = (typeof MEASURE_KEYS)[number];

export function isWorkList(rows: readonly StatsRow[]): boolean {
  return rows.length > 0 && "work_id" in rows[0]!;
}

export function categoryKeys(rows: readonly StatsRow[]): CategoryKey[] {
  const present = new Set<string>();
  for (const r of rows) for (const k of Object.keys(r)) present.add(k);
  // a row with person also carries the work title in work lists; categories only for aggregates
  return CATEGORY_KEYS.filter((k) => present.has(k));
}

export function measureKeys(rows: readonly StatsRow[]): MeasureKey[] {
  const present = new Set<string>();
  for (const r of rows) for (const k of Object.keys(r)) if (r[k] !== null && r[k] !== undefined) present.add(k);
  return MEASURE_KEYS.filter((k) => present.has(k));
}

export function num(v: unknown): number | null {
  if (typeof v === "number") return Number.isFinite(v) ? v : null;
  if (typeof v === "string" && v.trim() !== "") {
    const n = Number(v);
    return Number.isFinite(n) ? n : null;
  }
  return null;
}

/** A cell the server suppressed (S2, n < k) or hid (coverage below threshold): never rendered as 0. */
export function cellState(row: StatsRow): "suppressed" | "hiddenCoverage" | "undefined" | "value" {
  if (row.suppressed === true) return "suppressed";
  if (row.hidden === "coverage_below_threshold") return "hiddenCoverage";
  if (row.value === null || row.value === undefined) return "undefined";
  return "value";
}

/** RATIO metrics that are shares (rendered as percentages); other ratios are plain numbers. */
export function isPercentMetric(code: string, unit: ValueUnit | undefined): boolean {
  if (unit !== "RATIO") return false;
  return /(share|coverage|aboveOne|authorship|identifierCoverage)/i.test(code);
}

export const UUID_RE = UUID;
