"use client";

import { useQuery } from "@tanstack/react-query";
import dynamic from "next/dynamic";
import { EyeOff } from "lucide-react";
import { useTranslations } from "next-intl";
import { Callout } from "@/components/ui/callout";
import { Card, CardContent, CardDescription, CardHeader, CardTitle } from "@/components/ui/card";
import { Skeleton } from "@/components/ui/skeleton";
import { statsApi } from "@/lib/api/endpoints";
import { useProblemMessage } from "@/lib/use-messages";
import { useStats } from "./context";
import { useStatsFormat } from "./format";

const Histogram = dynamic(() => import("./charts").then((m) => m.Histogram), {
  ssr: false,
  loading: () => <Skeleton className="h-48 w-full" />,
});

/**
 * P18 · RDL Newton, anonymous distribution only (K23, K27): histogram, median and quartiles of the
 * scope. No names, no ranks, no individual values; hidden below k (at least 10).
 */
export function NewtonDistributionPanel() {
  const t = useTranslations("stats.newton");
  const fmt = useStatsFormat();
  const problem = useProblemMessage();
  const { filters } = useStats();
  const q = useQuery({
    queryKey: ["stats", "newton", filters.unit],
    queryFn: () => statsApi.newtonDistribution(filters.unit ?? undefined),
  });
  const d = q.data;
  return (
    <Card>
      <CardHeader>
        <CardTitle>{t("title")}</CardTitle>
        <CardDescription>{t("description")}</CardDescription>
      </CardHeader>
      <CardContent className="flex flex-col gap-4">
        <Callout variant="warning" title={t("noticeTitle")}>
          {t("notice")}
        </Callout>
        {q.isPending ? (
          <Skeleton className="h-56" />
        ) : q.error ? (
          <Callout variant="danger">{problem(q.error)}</Callout>
        ) : d?.suppressed ? (
          <div className="flex items-start gap-3 rounded-md border border-border bg-surface-2 p-4 text-sm">
            <EyeOff className="mt-0.5 size-4 shrink-0 text-muted" aria-hidden="true" />
            <p>{t("suppressed", { k: d.k ?? 10 })}</p>
          </div>
        ) : d ? (
          <>
            <dl className="grid grid-cols-2 gap-3 sm:grid-cols-4">
              <Stat label={t("n")} value={fmt.plain(d.n, 0)} />
              <Stat label={t("q1")} value={fmt.plain(d.q1)} />
              <Stat label={t("median")} value={fmt.plain(d.median)} />
              <Stat label={t("q3")} value={fmt.plain(d.q3)} />
            </dl>
            <Histogram
              buckets={d.histogram ?? []}
              q1={d.q1}
              median={d.median}
              q3={d.q3}
              summary={t("chartSummary", { n: d.n ?? 0, median: fmt.plain(d.median) })}
              labels={{ q1: t("q1Short"), median: t("medianShort"), q3: t("q3Short") }}
            />
            <table className="w-full text-sm">
              <caption className="pb-2 text-start text-xs text-muted">{t("tableCaption")}</caption>
              <thead>
                <tr className="border-b border-border text-xs text-muted">
                  <th scope="col" className="py-1.5 text-start">
                    {t("range")}
                  </th>
                  <th scope="col" className="py-1.5 text-end">
                    {t("people")}
                  </th>
                </tr>
              </thead>
              <tbody>
                {(d.histogram ?? []).map((b) => (
                  <tr key={`${b.from}-${b.to}`} className="border-b border-border last:border-0">
                    <td className="py-1.5 tabular-nums">{`${fmt.plain(b.from, 0)}–${fmt.plain(b.to, 0)}`}</td>
                    <td className="py-1.5 text-end tabular-nums">{fmt.plain(b.count, 0)}</td>
                  </tr>
                ))}
              </tbody>
            </table>
            <p className="text-xs text-muted">{t("bucketRule")}</p>
          </>
        ) : null}
      </CardContent>
    </Card>
  );
}

function Stat({ label, value }: { label: string; value: string }) {
  return (
    <div className="flex flex-col rounded-md border border-border p-3">
      <dt className="text-xs text-muted">{label}</dt>
      <dd className="font-serif text-2xl font-semibold tabular-nums">{value}</dd>
    </div>
  );
}
