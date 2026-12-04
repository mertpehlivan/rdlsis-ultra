import { Calculator } from "lucide-react";
import { getFormatter, getTranslations } from "next-intl/server";
import { Badge } from "@/components/ui/badge";
import { PERSON_METRICS, sourceName } from "@/lib/sources";
import type { PublicMetric } from "@/lib/public/types";
import { toDate } from "@/lib/public/text";

/**
 * Bibliometric indicators of a researcher, one card per source with its own date. Values of
 * different sources are never added up or averaged (coverage differs); computed values are marked.
 */
export async function MetricCards({ metrics, headingId }: { metrics: PublicMetric[]; headingId: string }) {
  const t = await getTranslations("portal");
  const tm = await getTranslations("inbox.metric");
  const format = await getFormatter();
  const bySource = new Map<string, PublicMetric[]>();
  for (const m of metrics) {
    if (!(PERSON_METRICS as readonly string[]).includes(m.metric)) continue;
    bySource.set(m.source, [...(bySource.get(m.source) ?? []), m]);
  }
  if (bySource.size === 0) return null;
  return (
    <section aria-labelledby={headingId} className="flex flex-col gap-3">
      <div className="flex flex-col gap-1">
        <h2 id={headingId} className="font-serif text-xl font-semibold">
          {t("metricsTitle")}
        </h2>
        <p className="text-sm text-muted">{t("metricsNote")}</p>
      </div>
      <ul className="grid gap-3 sm:grid-cols-2 lg:grid-cols-1">
        {[...bySource.entries()].map(([source, rows]) => {
          const dates = rows.map((r) => toDate(r.asOf)).filter((d): d is Date => d !== null);
          const latest = dates.sort((a, b) => b.getTime() - a.getTime())[0];
          return (
            <li key={source} className="flex flex-col gap-3 rounded-lg border border-border bg-surface p-4 shadow-card">
              <div className="flex flex-wrap items-baseline justify-between gap-2">
                <h3 className="font-sans text-sm font-semibold">{sourceName(source)}</h3>
                {latest ? (
                  <span className="text-xs text-muted">{t("asOf", { date: format.dateTime(latest, { dateStyle: "medium" }) })}</span>
                ) : null}
              </div>
              <dl className="grid grid-cols-2 gap-3">
                {PERSON_METRICS.map((key) => {
                  const row = rows.find((r) => r.metric === key);
                  if (!row) return null;
                  const n = Number(row.value);
                  return (
                    <div key={key} className="flex flex-col">
                      <dt className="text-xs text-muted">{tm(key)}</dt>
                      <dd className="flex flex-wrap items-center gap-1 font-serif text-2xl font-semibold tabular-nums">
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
