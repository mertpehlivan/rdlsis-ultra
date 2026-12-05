"use client";

import { useLocale } from "next-intl";
import { ColumnChart, Legend, type Series } from "@/features/stats/charts";

/**
 * Year columns for the public profile. A client wrapper because the chart takes a number formatter,
 * which cannot cross the server/client boundary.
 */
export function YearColumns({
  rows,
  series,
  summary,
}: {
  rows: { year: number; values: Record<string, number> }[];
  series: Series[];
  summary: string;
}) {
  const locale = useLocale();
  const nf = new Intl.NumberFormat(locale);
  return (
    <div className="flex flex-col gap-3">
      <ColumnChart
        data={rows.map((r) => ({
          key: String(r.year),
          label: String(r.year),
          values: r.values,
        }))}
        series={series}
        summary={summary}
        format={(v) => nf.format(v)}
        integer
      />
      <Legend series={series} />
    </div>
  );
}
