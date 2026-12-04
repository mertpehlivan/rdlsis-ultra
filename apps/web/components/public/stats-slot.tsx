import { getFormatter, getTranslations } from "next-intl/server";
import { Container } from "@/components/public/section";
import { publicStats } from "@/lib/public/api";
import { toDate } from "@/lib/public/text";

/*
 * ───────────────────────────── STATISTICS SLOT (home page) ─────────────────────────────
 * Renders GET /api/v1/public/stats (PersonalStatsService.publicStats, level P: only public and
 * approved records, institution-wide, no names):
 *   { counters: { researchers, publications, projects, units, sdgWorks },
 *     publicationTrend: { metric, label, rows: [{ year, value }] },
 *     quartiles: { metric, label, rows: [{ quartile, value, share, proxyYear }] },
 *     rules, dataAsOf }
 * Server-rendered and cached with the other portal reads (ISR, PUBLIC_REVALIDATE); no client JS.
 * Tolerant by design: unknown or malformed parts are skipped, nothing renders without counters.
 * Removable: delete this file and its <StatsSlot/> usage in app/[locale]/(public)/page.tsx.
 * ────────────────────────────────────────────────────────────────────────────────────────
 */

const KNOWN_COUNTERS = ["researchers", "publications", "projects", "units", "sdgWorks"] as const;
type CounterKey = (typeof KNOWN_COUNTERS)[number];
const QUARTILE_KEYS = ["Q1", "Q2", "Q3", "Q4", "NONE", "NOT_IN_SOURCE", "UNCLASSIFIED"] as const;
type QuartileKey = (typeof QUARTILE_KEYS)[number];
const QUARTILE_COLOURS: Record<QuartileKey, string> = {
  Q1: "var(--accent)",
  Q2: "#5f7fc4",
  Q3: "#d08a2c",
  Q4: "#c4544f",
  NONE: "#8a8d94",
  NOT_IN_SOURCE: "#b3b5ba",
  UNCLASSIFIED: "#d4d5d8",
};

function asRecord(v: unknown): Record<string, unknown> | null {
  return v && typeof v === "object" && !Array.isArray(v) ? (v as Record<string, unknown>) : null;
}

function toNumber(v: unknown): number | null {
  const n = typeof v === "number" ? v : typeof v === "string" ? Number(v) : NaN;
  return Number.isFinite(n) ? n : null;
}

function rowsOf(v: unknown): Record<string, unknown>[] {
  const rows = asRecord(v)?.rows;
  return Array.isArray(rows) ? rows.flatMap((r) => (asRecord(r) ? [r as Record<string, unknown>] : [])) : [];
}

function counters(body: Record<string, unknown>): { key: CounterKey; value: number }[] {
  const record = asRecord(body.counters);
  if (!record) return [];
  return KNOWN_COUNTERS.flatMap((key) => {
    const value = toNumber(record[key]);
    return value !== null && value >= 0 ? [{ key, value }] : [];
  });
}

/** Server-side SVG of the publication trend (accessible name + visually hidden table). */
function TrendChart({ points, summary, format }: { points: { year: number; value: number }[]; summary: string; format: (n: number) => string }) {
  const width = 560;
  const height = 160;
  const padB = 22;
  const padT = 18;
  const max = Math.max(1, ...points.map((p) => p.value));
  const step = width / Math.max(1, points.length);
  const barW = Math.min(36, step * 0.62);
  return (
    <svg viewBox={`0 0 ${width} ${height}`} role="img" aria-label={summary} className="h-auto w-full text-fg">
      <line x1="0" x2={width} y1={height - padB} y2={height - padB} stroke="var(--border-strong)" />
      {points.map((p, i) => {
        const h = (p.value / max) * (height - padB - padT);
        const cx = step * i + step / 2;
        return (
          <g key={p.year}>
            <rect x={cx - barW / 2} y={height - padB - h} width={barW} height={h} rx="2" fill="var(--accent)" opacity="0.85" />
            {p.value > 0 ? (
              <text x={cx} y={height - padB - h - 4} textAnchor="middle" fontSize="10" fill="var(--muted)">
                {format(p.value)}
              </text>
            ) : null}
            <text x={cx} y={height - 6} textAnchor="middle" fontSize="10" fill="currentColor">
              {p.year}
            </text>
          </g>
        );
      })}
    </svg>
  );
}

export async function StatsSlot({ locale }: { locale: string }) {
  const body = await publicStats(locale);
  if (!body) return null;
  const items = counters(body);
  if (items.length === 0) return null;
  const t = await getTranslations("portal.stats");
  const format = await getFormatter();
  const asOf = typeof body.dataAsOf === "string" ? toDate(body.dataAsOf.replace(" ", "T").replace(/([+-]\d{2})$/, "$1:00")) : null;
  const num = (n: number) => format.number(n);

  const trend = rowsOf(body.publicationTrend)
    .map((r) => ({ year: toNumber(r.year), value: toNumber(r.value) }))
    .filter((p): p is { year: number; value: number } => p.year !== null && p.value !== null)
    .sort((a, b) => a.year - b.year);
  const quartiles = rowsOf(body.quartiles)
    .map((r) => ({ key: String(r.quartile) as QuartileKey, value: toNumber(r.value) ?? 0, share: toNumber(r.share) }))
    .filter((q) => (QUARTILE_KEYS as readonly string[]).includes(q.key) && q.value > 0);
  const quartileTotal = quartiles.reduce((s, q) => s + q.value, 0);

  return (
    <Container className="pt-10">
      <section aria-labelledby="stats-title" className="flex flex-col gap-4">
        <div className="flex flex-wrap items-baseline justify-between gap-2">
          <h2 id="stats-title" className="font-serif text-xl font-semibold">
            {t("title")}
          </h2>
          {asOf ? <p className="text-xs text-muted">{t("asOf", { date: format.dateTime(asOf, { dateStyle: "medium" }) })}</p> : null}
        </div>
        <dl className="grid grid-cols-2 gap-3 sm:grid-cols-3 lg:grid-cols-5">
          {items.map(({ key, value }) => (
            <div key={key} className="flex flex-col gap-1 rounded-lg border border-border bg-surface p-4 shadow-card">
              <dt className="text-sm text-muted">{t(key)}</dt>
              <dd className="font-serif text-3xl font-semibold tabular-nums">{num(value)}</dd>
            </div>
          ))}
        </dl>
        {trend.length > 1 || quartileTotal > 0 ? (
          <div className="grid gap-4 lg:grid-cols-2">
            {trend.length > 1 ? (
              <figure className="flex flex-col gap-2 rounded-lg border border-border bg-surface p-4 shadow-card">
                <figcaption className="text-sm font-semibold">{t("trendTitle")}</figcaption>
                <TrendChart
                  points={trend}
                  format={num}
                  summary={t("trendSummary", { from: trend[0]!.year, to: trend[trend.length - 1]!.year })}
                />
                <table className="sr-only">
                  <caption>{t("trendTitle")}</caption>
                  <tbody>
                    {trend.map((p) => (
                      <tr key={p.year}>
                        <th scope="row">{p.year}</th>
                        <td>{num(p.value)}</td>
                      </tr>
                    ))}
                  </tbody>
                </table>
              </figure>
            ) : null}
            {quartileTotal > 0 ? (
              <figure className="flex flex-col gap-3 rounded-lg border border-border bg-surface p-4 shadow-card">
                <figcaption className="text-sm font-semibold">{t("quartilesTitle")}</figcaption>
                <div className="flex h-4 w-full overflow-hidden rounded" aria-hidden="true">
                  {quartiles.map((q) => (
                    <span key={q.key} style={{ width: `${(q.value / quartileTotal) * 100}%`, background: QUARTILE_COLOURS[q.key] }} />
                  ))}
                </div>
                <ul className="grid grid-cols-2 gap-x-4 gap-y-1 text-sm sm:grid-cols-3">
                  {quartiles.map((q) => (
                    <li key={q.key} className="flex items-center gap-2">
                      <span aria-hidden="true" className="inline-block size-2.5 shrink-0 rounded-sm" style={{ background: QUARTILE_COLOURS[q.key] }} />
                      <span className="text-muted">{t(`quartile.${q.key}`)}</span>
                      <span className="ms-auto font-medium tabular-nums">
                        {num(q.value)}
                        {q.share !== null ? (
                          <span className="ms-1 text-xs text-muted">{`(${format.number(q.share, { style: "percent", maximumFractionDigits: 0 })})`}</span>
                        ) : null}
                      </span>
                    </li>
                  ))}
                </ul>
                <p className="text-xs text-muted">{t("quartilesNote")}</p>
              </figure>
            ) : null}
          </div>
        ) : null}
        <p className="text-xs text-muted">{t("note")}</p>
      </section>
    </Container>
  );
}
