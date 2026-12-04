"use client";

/**
 * Dependency-free SVG charts for the statistics area (lazy-loaded). Every chart is a picture of
 * a table that is rendered next to it (role="img" + summary here, the data table is the
 * accessible equivalent). Suppressed cells are drawn as hatched placeholders, never as 0.
 */

export interface BarDatum {
  key: string;
  label: string;
  value: number | null;
  display: string;
  suppressed?: boolean;
}

export interface Series {
  key: string;
  label: string;
}

export interface ColumnDatum {
  key: string;
  label: string;
  values: Record<string, number | null>;
}

/** Categorical palette (mid tones readable on light and dark surfaces); first colour = accent. */
const PALETTE = [
  "var(--accent)",
  "#d08a2c",
  "#3f9c7a",
  "#a2559c",
  "#5f7fc4",
  "#c4544f",
  "#7f8a3a",
  "#4aa0b5",
  "#8c6a4f",
  "#6c6f78",
];

export function seriesColour(i: number): string {
  return PALETTE[i % PALETTE.length]!;
}

function Hatch({ id }: { id: string }) {
  return (
    <defs>
      <pattern id={id} width="6" height="6" patternUnits="userSpaceOnUse" patternTransform="rotate(45)">
        <rect width="6" height="6" fill="var(--surface-2)" />
        <line x1="0" y1="0" x2="0" y2="6" stroke="var(--border-strong)" strokeWidth="2" />
      </pattern>
    </defs>
  );
}

/** Horizontal bars (categories), optional reference line (institution value). */
export function BarChart({
  data,
  summary,
  reference,
  suppressedLabel,
}: {
  data: BarDatum[];
  summary: string;
  reference?: { value: number; label: string } | null;
  suppressedLabel: string;
}) {
  const rowH = 26;
  const labelW = 190;
  const valueW = 90;
  const width = 640;
  const plotW = width - labelW - valueW;
  const max = Math.max(1e-9, reference?.value ?? 0, ...data.map((d) => d.value ?? 0));
  const height = data.length * rowH + (reference ? 22 : 6);
  const hatch = `hatch-${data.length}-${Math.round(max)}`;
  const trunc = (s: string) => (s.length > 28 ? `${s.slice(0, 27)}…` : s);
  return (
    <svg viewBox={`0 0 ${width} ${height}`} role="img" aria-label={summary} className="h-auto w-full max-w-3xl text-fg">
      <Hatch id={hatch} />
      {data.map((d, i) => {
        const y = i * rowH + 4;
        const w = d.value === null ? plotW * 0.15 : Math.max(1, (d.value / max) * plotW);
        return (
          <g key={d.key}>
            <title>{`${d.label}: ${d.suppressed ? suppressedLabel : d.display}`}</title>
            <text x={labelW - 8} y={y + rowH / 2} dominantBaseline="middle" textAnchor="end" fontSize="12" fill="currentColor">
              {trunc(d.label)}
            </text>
            <rect
              x={labelW}
              y={y + 3}
              width={w}
              height={rowH - 10}
              rx="3"
              fill={d.value === null ? `url(#${hatch})` : "var(--accent)"}
              opacity={d.value === null ? 1 : 0.85}
            />
            <text
              x={labelW + w + 6}
              y={y + rowH / 2}
              dominantBaseline="middle"
              fontSize="12"
              fill="var(--muted)"
              fontWeight={d.suppressed ? 400 : 600}
            >
              {d.suppressed ? suppressedLabel : d.display}
            </text>
          </g>
        );
      })}
      {reference ? (
        <g>
          <line
            x1={labelW + (reference.value / max) * plotW}
            x2={labelW + (reference.value / max) * plotW}
            y1={0}
            y2={data.length * rowH + 6}
            stroke="var(--danger)"
            strokeWidth="1.5"
            strokeDasharray="4 3"
          />
          <text
            x={Math.min(width - 4, labelW + (reference.value / max) * plotW)}
            y={data.length * rowH + 18}
            textAnchor="end"
            fontSize="11"
            fill="var(--danger)"
          >
            {reference.label}
          </text>
        </g>
      ) : null}
    </svg>
  );
}

/** Vertical columns over an ordered axis (years); several series are stacked (counts) or grouped. */
export function ColumnChart({
  data,
  series,
  summary,
  mode = "stacked",
  format,
  integer = false,
}: {
  data: ColumnDatum[];
  series: Series[];
  summary: string;
  mode?: "stacked" | "grouped";
  format: (v: number) => string;
  /** Counts: the axis is rounded to whole numbers. */
  integer?: boolean;
}) {
  const width = 640;
  const height = 240;
  const padL = 44;
  const padB = 28;
  const padT = 10;
  const plotW = width - padL - 8;
  const plotH = height - padB - padT;
  const totals = data.map((d) =>
    mode === "stacked"
      ? series.reduce((s, x) => s + (d.values[x.key] ?? 0), 0)
      : Math.max(0, ...series.map((x) => d.values[x.key] ?? 0)),
  );
  const rawMax = Math.max(1e-9, ...totals);
  const max = integer ? Math.max(4, Math.ceil(rawMax / 4) * 4) : rawMax;
  const step = plotW / Math.max(1, data.length);
  const barW = Math.min(48, step * 0.7);
  const ticks = [0, 0.25, 0.5, 0.75, 1].map((f) => f * max);
  const labelEvery = Math.ceil(data.length / 12);
  return (
    <svg viewBox={`0 0 ${width} ${height}`} role="img" aria-label={summary} className="h-auto max-h-72 w-full text-fg">
      {ticks.map((v, i) => {
        const y = padT + plotH - (v / max) * plotH;
        return (
          <g key={i}>
            <line x1={padL} x2={width - 8} y1={y} y2={y} stroke="var(--border)" strokeWidth="1" />
            <text x={padL - 6} y={y} textAnchor="end" dominantBaseline="middle" fontSize="10" fill="var(--muted)">
              {format(v)}
            </text>
          </g>
        );
      })}
      {data.map((d, i) => {
        const cx = padL + step * i + step / 2;
        let acc = 0;
        return (
          <g key={d.key}>
            <title>{`${d.label}: ${series.map((s) => `${s.label} ${d.values[s.key] === null ? "—" : format(d.values[s.key] ?? 0)}`).join(", ")}`}</title>
            {series.map((s, si) => {
              const v = d.values[s.key] ?? 0;
              if (mode === "stacked") {
                const h = (v / max) * plotH;
                const y = padT + plotH - acc - h;
                acc += h;
                return <rect key={s.key} x={cx - barW / 2} y={y} width={barW} height={Math.max(0, h)} fill={seriesColour(si)} />;
              }
              const w = barW / series.length;
              const h = (v / max) * plotH;
              return (
                <rect
                  key={s.key}
                  x={cx - barW / 2 + si * w}
                  y={padT + plotH - h}
                  width={Math.max(1, w - 1)}
                  height={Math.max(0, h)}
                  fill={seriesColour(si)}
                />
              );
            })}
            {i % labelEvery === 0 ? (
              <text x={cx} y={height - 10} textAnchor="middle" fontSize="11" fill="currentColor">
                {d.label}
              </text>
            ) : null}
          </g>
        );
      })}
    </svg>
  );
}

export function Legend({ series }: { series: Series[] }) {
  if (series.length < 2) return null;
  return (
    <ul className="flex flex-wrap gap-x-4 gap-y-1 text-xs text-muted" aria-hidden="true">
      {series.map((s, i) => (
        <li key={s.key} className="flex items-center gap-1.5">
          <span className="inline-block size-2.5 rounded-sm" style={{ background: seriesColour(i) }} />
          {s.label}
        </li>
      ))}
    </ul>
  );
}

/** Anonymous distribution: merged buckets (≥ 5 people each) with quartile markers. */
export function Histogram({
  buckets,
  q1,
  median,
  q3,
  summary,
  labels,
}: {
  buckets: { from: number; to: number; count: number }[];
  q1?: number;
  median?: number;
  q3?: number;
  summary: string;
  labels: { q1: string; median: string; q3: string };
}) {
  const width = 640;
  const height = 230;
  const padL = 36;
  const padB = 48;
  const padT = 12;
  const plotW = width - padL - 10;
  const plotH = height - padB - padT;
  const lo = 0;
  const hi = 100;
  const x = (v: number) => padL + ((v - lo) / (hi - lo)) * plotW;
  const max = Math.max(1, ...buckets.map((b) => b.count));
  const markers = [
    { v: q1, label: labels.q1, dash: "3 3" },
    { v: median, label: labels.median, dash: undefined },
    { v: q3, label: labels.q3, dash: "3 3" },
  ].filter((m): m is { v: number; label: string; dash: string | undefined } => typeof m.v === "number");
  return (
    <svg viewBox={`0 0 ${width} ${height}`} role="img" aria-label={summary} className="h-auto max-h-80 w-full text-fg">
      <line x1={padL} x2={width - 10} y1={padT + plotH} y2={padT + plotH} stroke="var(--border-strong)" />
      {buckets.map((b) => {
        const h = (b.count / max) * plotH;
        return (
          <g key={`${b.from}-${b.to}`}>
            <title>{`${b.from}–${b.to}: ${b.count}`}</title>
            <rect x={x(b.from) + 1} y={padT + plotH - h} width={Math.max(1, x(b.to) - x(b.from) - 2)} height={h} fill="var(--accent)" opacity="0.8" />
            <text x={(x(b.from) + x(b.to)) / 2} y={padT + plotH - h - 4} textAnchor="middle" fontSize="11" fill="var(--muted)">
              {b.count}
            </text>
          </g>
        );
      })}
      {[0, 20, 40, 60, 80, 100].map((v) => (
        <text key={v} x={x(v)} y={padT + plotH + 14} textAnchor="middle" fontSize="10" fill="var(--muted)">
          {v}
        </text>
      ))}
      {markers.map((m, i) => (
        <g key={m.label}>
          <line x1={x(m.v)} x2={x(m.v)} y1={padT} y2={padT + plotH} stroke="var(--danger)" strokeDasharray={m.dash} />
          <text x={x(m.v) + (i - 1) * 4} y={height - 26 + i * 10} textAnchor={i === 0 ? "end" : i === 2 ? "start" : "middle"} fontSize="10" fill="var(--danger)">
            {m.label}
          </text>
        </g>
      ))}
    </svg>
  );
}

const Charts = { BarChart, ColumnChart, Histogram, Legend };
export default Charts;
