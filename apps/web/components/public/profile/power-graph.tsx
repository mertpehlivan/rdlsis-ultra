"use client";

import { useLocale, useTranslations } from "next-intl";
import { useState } from "react";
import type { PowerIndex, PowerPoint } from "@/lib/public/types";

/** Index colours (rdl-sis "Yayın Gücü Grafiği"); works without a listed index are grey. */
const INDEX_COLOURS: Record<PowerIndex | "OTHER", string> = {
  SCIE: "#ef6b6b",
  SSCI: "#5b9bf0",
  AHCI: "#b57cf2",
  ESCI: "#f0b429",
  SCOPUS: "#2fbf8a",
  TRDIZIN: "#14a6a0",
  OTHER: "#94a3b8",
};
const INDEX_LABELS: Record<PowerIndex, string> = {
  SCIE: "SCI/SCI-E",
  SSCI: "SSCI",
  AHCI: "AHCI",
  ESCI: "ESCI",
  SCOPUS: "Scopus",
  TRDIZIN: "TR Dizin",
};
const ORDER: (PowerIndex | "OTHER")[] = [
  "SCIE",
  "SSCI",
  "AHCI",
  "ESCI",
  "SCOPUS",
  "TRDIZIN",
  "OTHER",
];
/** Row of a quartile on the y axis: Q1 at the top, works without a quartile at the bottom. */
const Q_ROW: Record<string, number> = { Q1: 4, Q2: 3, Q3: 2, Q4: 1 };

const W = 680;
const H = 300;
const PAD_L = 56;
const PAD_R = 16;
const PAD_T = 16;
const PAD_B = 32;

/**
 * Publication power graph: every public work as a bubble — year (x) × journal quartile (y) × citations (size),
 * coloured by its strongest index. Up-right, large bubbles are recent, high-impact, much-cited works. Each bubble
 * links to its work page; the same facts are in the bubble's title for screen readers.
 */
export function PowerGraph({ points }: { points: PowerPoint[] }) {
  const t = useTranslations("portal.profile");
  const locale = useLocale();
  const nf = new Intl.NumberFormat(locale);
  const [hover, setHover] = useState<number | null>(null);

  const years = points.map((p) => p.year);
  const minYear = Math.min(...years) - 1;
  const maxYear = Math.max(...years) + 1;
  const plotW = W - PAD_L - PAD_R;
  const plotH = H - PAD_T - PAD_B;
  const x = (year: number) =>
    PAD_L + ((year - minYear) / Math.max(1, maxYear - minYear)) * plotW;
  const y = (row: number) => PAD_T + plotH - ((row + 0.5) / 5) * plotH;
  const maxCit = Math.max(1, ...points.map((p) => p.citations));
  const radius = (c: number) => 5 + Math.sqrt(c / maxCit) * 17;
  const yearStep = Math.max(1, Math.ceil((maxYear - minYear) / 12));

  // works sharing a year and quartile are fanned out sideways so none hides another
  const groups = new Map<string, number[]>();
  points.forEach((p, i) => {
    const key = `${p.year}:${p.quartile ?? "-"}`;
    groups.set(key, [...(groups.get(key) ?? []), i]);
  });
  const offset = new Map<number, number>();
  for (const members of groups.values()) {
    members.forEach((i, k) =>
      offset.set(i, (k - (members.length - 1) / 2) * 9),
    );
  }

  const placed = points.map((p, i) => ({
    p,
    cx: x(p.year) + (offset.get(i) ?? 0),
    cy: y(p.quartile ? Q_ROW[p.quartile]! : 0),
    r: radius(p.citations),
    colour: INDEX_COLOURS[p.index ?? "OTHER"],
  }));
  // big bubbles first so small ones stay on top and reachable
  const drawOrder = placed
    .map((d, i) => ({ d, i }))
    .sort((a, b) => b.d.r - a.d.r);
  const present = ORDER.filter((k) =>
    points.some((p) => (p.index ?? "OTHER") === k),
  );
  const indexLabel = (k: PowerIndex | "OTHER") =>
    k === "OTHER" ? t("powerOther") : INDEX_LABELS[k];
  const active = hover === null ? null : placed[hover];

  return (
    <div className="flex flex-col gap-3">
      <div className="relative">
        <svg
          viewBox={`0 0 ${W} ${H}`}
          role="img"
          aria-label={t("powerSummary", { count: points.length })}
          className="h-auto w-full text-fg"
        >
          {[4, 3, 2, 1, 0].map((row) => (
            <g key={row}>
              <line
                x1={PAD_L}
                x2={W - PAD_R}
                y1={y(row)}
                y2={y(row)}
                stroke="var(--border)"
                strokeDasharray="3 3"
              />
              <text
                x={PAD_L - 10}
                y={y(row)}
                textAnchor="end"
                dominantBaseline="middle"
                fontSize="12"
                fontWeight="600"
                fill="currentColor"
              >
                {row === 0 ? t("powerOther") : `Q${5 - row}`}
              </text>
            </g>
          ))}
          {Array.from({ length: maxYear - minYear + 1 }, (_, k) => minYear + k)
            .filter((yr) => (yr - minYear) % yearStep === 0)
            .map((yr) => (
              <text
                key={yr}
                x={x(yr)}
                y={H - 10}
                textAnchor="middle"
                fontSize="11"
                fill="var(--muted)"
              >
                {yr}
              </text>
            ))}
          {drawOrder.map(({ d, i }) => (
            <a
              key={d.p.publicId}
              href={`/${locale}/publications/${d.p.publicId}`}
              onMouseEnter={() => setHover(i)}
              onMouseLeave={() => setHover(null)}
              onFocus={() => setHover(i)}
              onBlur={() => setHover(null)}
            >
              <title>
                {`${d.p.title ?? ""} — ${d.p.year}, ${d.p.quartile ?? t("powerOther")}, ${indexLabel(d.p.index ?? "OTHER")}, ${t("powerCitationsCount", { count: d.p.citations })}`}
              </title>
              <circle
                cx={d.cx}
                cy={d.cy}
                r={d.r}
                fill={d.colour}
                fillOpacity={hover === i ? 0.95 : 0.65}
                stroke={d.colour}
                strokeWidth={hover === i ? 2.5 : 1}
              />
            </a>
          ))}
        </svg>
        {active ? (
          <div
            className="pointer-events-none absolute z-10 w-64 -translate-x-1/2 rounded-lg border border-border bg-surface p-3 text-xs shadow-overlay"
            style={{
              left: `${(active.cx / W) * 100}%`,
              top: `${((active.cy + active.r + 6) / H) * 100}%`,
            }}
            aria-hidden="true"
          >
            <p className="mb-2 line-clamp-3 font-semibold text-fg">
              {active.p.title}
            </p>
            <dl className="grid grid-cols-[auto_1fr] gap-x-3 gap-y-1 text-muted">
              <dt>{t("powerYear")}</dt>
              <dd className="text-fg tabular-nums">{active.p.year}</dd>
              <dt>{t("powerQuartile")}</dt>
              <dd className="font-semibold text-fg">
                {active.p.quartile ?? "—"}
              </dd>
              <dt>{t("powerIndex")}</dt>
              <dd className="font-semibold" style={{ color: active.colour }}>
                {indexLabel(active.p.index ?? "OTHER")}
              </dd>
              <dt>{t("powerCitations")}</dt>
              <dd className="font-semibold text-fg tabular-nums">
                {nf.format(active.p.citations)}
              </dd>
            </dl>
          </div>
        ) : null}
      </div>
      <ul
        className="flex flex-wrap justify-center gap-x-4 gap-y-1.5 text-xs font-semibold text-muted"
        aria-hidden="true"
      >
        {present.map((k) => (
          <li key={k} className="flex items-center gap-1.5">
            <span
              className="inline-block size-2.5 rounded-full"
              style={{ background: INDEX_COLOURS[k] }}
            />
            {indexLabel(k)}
          </li>
        ))}
      </ul>
      <p className="mx-auto w-fit rounded-md border border-border bg-surface-2 px-3 py-1.5 text-center text-xs text-muted italic">
        {t("powerNote")}
      </p>
    </div>
  );
}
