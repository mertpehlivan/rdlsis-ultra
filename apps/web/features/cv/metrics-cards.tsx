"use client";

import { useQuery } from "@tanstack/react-query";
import { Calculator } from "lucide-react";
import { useFormatter, useTranslations } from "next-intl";
import { Badge } from "@/components/ui/badge";
import { Callout } from "@/components/ui/callout";
import { Skeleton } from "@/components/ui/skeleton";
import { harvestApi } from "@/lib/api/endpoints";
import type { MetricRow, Uuid } from "@/lib/api/types";
import { useInstant, useLocalDate } from "@/lib/use-format";
import { useProblemMessage } from "@/lib/use-messages";
import { SOURCE_NAMES } from "@/lib/sources";

const METRICS = ["h_index", "citations_total", "works_count", "i10"] as const;
type MetricKey = (typeof METRICS)[number];

export const metricsKey = (personId: Uuid) => ["cv", personId, "metrics"] as const;

/**
 * Bibliometric indicators per source, each with its source and date. Values of different
 * sources are never added up or averaged (coverage differs); computed values are marked.
 */
export function MetricsCards({ personId }: { personId: Uuid }) {
  const t = useTranslations("inbox");
  const tm = useTranslations("inbox.metric");
  const format = useFormatter();
  const instant = useInstant();
  const localDate = useLocalDate();
  const problem = useProblemMessage();
  const metrics = useQuery({ queryKey: metricsKey(personId), queryFn: () => harvestApi.metrics(personId) });

  if (metrics.isPending) {
    return (
      <div className="grid gap-3 sm:grid-cols-2 lg:grid-cols-3" aria-busy="true">
        <Skeleton className="h-36" />
        <Skeleton className="h-36" />
        <Skeleton className="h-36" />
      </div>
    );
  }
  if (metrics.isError) return <Callout variant="danger">{problem(metrics.error)}</Callout>;
  const bySource = new Map<string, MetricRow[]>();
  for (const m of metrics.data) {
    const list = bySource.get(m.source) ?? [];
    list.push(m);
    bySource.set(m.source, list);
  }
  if (bySource.size === 0) return <p className="text-sm text-muted">{t("noMetrics")}</p>;

  return (
    <section aria-labelledby="metrics-title" className="flex flex-col gap-3">
      <div className="flex flex-col gap-1">
        <h2 id="metrics-title" className="font-serif text-lg font-semibold">
          {t("metricsTitle")}
        </h2>
        <p className="text-sm text-muted">{t("metricsNote")}</p>
      </div>
      <ul className="grid gap-3 sm:grid-cols-2 lg:grid-cols-3">
        {[...bySource.entries()].map(([source, rows]) => {
          const observed = rows.map((r) => r.observedAt).filter(Boolean).sort().at(-1);
          const sourceDate = rows.map((r) => r.sourceDate).find(Boolean);
          return (
            <li key={source} className="flex flex-col gap-3 rounded-lg border border-border bg-surface p-4 shadow-card">
              <div className="flex items-baseline justify-between gap-2">
                <span className="font-medium">{SOURCE_NAMES[source] ?? source}</span>
                <span className="text-xs text-muted">
                  {sourceDate ? t("asOf", { date: typeof sourceDate === "string" ? localDate(sourceDate) : instant(sourceDate) }) : observed ? t("observed", { date: instant(observed) }) : ""}
                </span>
              </div>
              <dl className="grid grid-cols-2 gap-3">
                {METRICS.map((key: MetricKey) => {
                  const row = rows.find((r) => r.metric === key);
                  if (!row) return null;
                  const n = Number(row.value);
                  return (
                    <div key={key} className="flex flex-col">
                      <dt className="text-xs text-muted">{tm(key)}</dt>
                      <dd className="flex items-center gap-1 font-serif text-2xl font-semibold tabular-nums">
                        {Number.isFinite(n) ? format.number(n) : String(row.value ?? "—")}
                        {row.computed ? (
                          <Badge variant="outline" className="font-sans" title={t("computedHint")}>
                            <Calculator aria-hidden="true" />
                            {t("computed")}
                          </Badge>
                        ) : null}
                      </dd>
                    </div>
                  );
                })}
              </dl>
            </li>
          );
        })}
      </ul>
    </section>
  );
}
