import type { PublicMetric } from "./types";

/** Sources always shown in the profile metrics bar (as in rdl-sis), even without data. */
export const BAR_SOURCES = ["WOS", "SCOPUS", "SCHOLAR"] as const;
const SOURCE_ORDER = ["WOS", "SCOPUS", "SCHOLAR", "TRDIZIN", "OPENALEX", "CROSSREF"];

function num(value: PublicMetric["value"]): number | null {
  const n = typeof value === "number" ? value : Number(value);
  return value === null || value === "" || !Number.isFinite(n) ? null : n;
}

/** Value of one indicator of one source, or null. */
export function metricValue(metrics: PublicMetric[], source: string, metric: string): number | null {
  const row = metrics.find((m) => m.source.toUpperCase() === source && m.metric === metric);
  return row ? num(row.value) : null;
}

/** Highest value of an indicator and the source that reported it; values are never summed across sources. */
export function bestOf(metrics: PublicMetric[], metric: string): { value: number; source: string } | null {
  let best: { value: number; source: string } | null = null;
  for (const m of metrics) {
    if (m.metric !== metric) continue;
    const v = num(m.value);
    if (v !== null && (best === null || v > best.value)) best = { value: v, source: m.source.toUpperCase() };
  }
  return best;
}

/** Sources with at least one indicator, in a stable order (well-known sources first). */
export function sourcesWithData(metrics: PublicMetric[]): string[] {
  const set = new Set(metrics.filter((m) => num(m.value) !== null).map((m) => m.source.toUpperCase()));
  return sortSources([...set]);
}

export function sortSources(sources: string[]): string[] {
  const rank = (s: string) => {
    const i = SOURCE_ORDER.indexOf(s);
    return i === -1 ? SOURCE_ORDER.length : i;
  };
  return [...sources].sort((a, b) => rank(a) - rank(b) || a.localeCompare(b));
}

/** National index added to the bar when it has data; other sources stay in the statistics table. */
const BAR_OPTIONAL = ["TRDIZIN"];

/** Bar sources: the fixed three plus TR Dizin when it has data (keeps the strip readable). */
export function barSources(metrics: PublicMetric[]): string[] {
  const extra = sourcesWithData(metrics).filter((s) => BAR_OPTIONAL.includes(s));
  return [...BAR_SOURCES, ...extra];
}
