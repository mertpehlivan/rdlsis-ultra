"use client";

import { useQuery } from "@tanstack/react-query";
import { Calculator, EyeOff, Info } from "lucide-react";
import { useLocale, useTranslations } from "next-intl";
import { Badge } from "@/components/ui/badge";
import { Button } from "@/components/ui/button";
import { Callout } from "@/components/ui/callout";
import { Card, CardContent, CardDescription, CardHeader, CardTitle } from "@/components/ui/card";
import { Skeleton } from "@/components/ui/skeleton";
import { Tabs, TabsContent, TabsList, TabsTrigger } from "@/components/ui/tabs";
import { Link } from "@/i18n/navigation";
import type { ComputedMetric, MyNewton, MyPosition, MyStats, SourceProfile, ValueUnit } from "@/lib/api/analytics-types";
import { statsApi } from "@/lib/api/endpoints";
import { useInstant } from "@/lib/use-format";
import { useProblemMessage } from "@/lib/use-messages";
import { useSourceLabel, useStatsFormat } from "./format";
import { DoraNote, SetExplainer } from "./notes";
import { ResultView, type ResultContext } from "./result-view";

const PROFILE_METRICS = ["h_index", "citations_total", "works_count", "i10"] as const;
const POSITION_CATEGORIES = ["TOP", "ABOVE", "TYPICAL", "BELOW", "COMMON_ZERO"] as const;
const INDICATORS = ["publications5y", "q1q2_5y", "citations", "hIndex", "projects5y"] as const;
const GROUPS = ["department", "faculty", "institution"] as const;

/** "İstatistiklerim" (level K, roller §5.20): the person's own E3 statistics, position and RDL Newton score. */
export function MyStatsView() {
  const t = useTranslations("stats.mine");
  const locale = useLocale();
  const problem = useProblemMessage();
  const q = useQuery({ queryKey: ["stats", "mine", locale], queryFn: () => statsApi.mine(locale) });
  if (q.isPending) {
    return (
      <div className="grid gap-4 md:grid-cols-2">
        <Skeleton className="h-40" />
        <Skeleton className="h-40" />
        <Skeleton className="h-64 md:col-span-2" />
      </div>
    );
  }
  if (q.error) return <Callout variant="danger">{problem(q.error)}</Callout>;
  const d = q.data;
  return (
    <div className="flex flex-col gap-6">
      <Callout variant="accent" title={t("setTitle")}>
        <span className="inline-flex flex-wrap items-center gap-2">
          {t("setBody")}
          <SetExplainer set="E3" />
        </span>
      </Callout>
      <SourceProfiles profiles={d.sourceProfiles} />
      <div className="grid gap-4 lg:grid-cols-2">
        <MetricBlock m={d.publicationsByYear} unit="WORKS" wide />
        <MetricBlock m={d.publicationsByType} unit="WORKS" />
        <MetricBlock m={d.venues} unit="WORKS" />
        <MetricBlock m={d.authorship} unit="RATIO" />
        <MetricBlock m={d.openAccess} unit="RATIO" />
        <MetricBlock m={d.fwci} unit="RATIO" />
        <MetricBlock m={d.sdg} unit="WORKS" />
      </div>
      <Citations data={d} />
      <PositionCard position={d.position} />
      <NewtonCard newton={d.newton} />
      <DataQualityCard data={d} />
    </div>
  );
}

function SourceProfiles({ profiles }: { profiles: SourceProfile[] }) {
  const t = useTranslations("stats.mine");
  const tm = useTranslations("stats.profileMetric");
  const sourceLabel = useSourceLabel();
  const fmt = useStatsFormat();
  const instant = useInstant();
  return (
    <section aria-labelledby="mine-profiles" className="flex flex-col gap-3">
      <div className="flex flex-col gap-1">
        <h2 id="mine-profiles" className="font-serif text-xl font-semibold">
          {t("profilesTitle")}
        </h2>
        <p className="text-sm text-muted">{t("profilesNote")}</p>
      </div>
      {profiles.length === 0 ? (
        <p className="rounded-lg border border-border bg-surface p-4 text-sm text-muted">{t("profilesEmpty")}</p>
      ) : (
        <ul className="grid gap-3 sm:grid-cols-2 lg:grid-cols-3">
          {profiles.map((p) => (
            <li key={p.source} className="flex flex-col gap-3 rounded-lg border border-border bg-surface p-4 shadow-card">
              <div className="flex flex-wrap items-baseline justify-between gap-2">
                <h3 className="text-sm font-semibold">{sourceLabel(p.source)}</h3>
                {p.dataDate ? <span className="text-xs text-muted">{t("dataDate", { date: instant(p.dataDate) })}</span> : null}
              </div>
              <dl className="grid grid-cols-2 gap-3">
                {PROFILE_METRICS.filter((k) => k in p.metrics).map((k) => (
                  <div key={k} className="flex flex-col">
                    <dt className="text-xs text-muted">{tm(k)}</dt>
                    <dd className="font-serif text-2xl font-semibold tabular-nums">{fmt.plain(p.metrics[k], 0)}</dd>
                  </div>
                ))}
              </dl>
              {p.computedByMaw ? (
                <Badge variant="outline" className="self-start" title={t("computedHint")}>
                  <Calculator aria-hidden="true" />
                  {t("computed")}
                </Badge>
              ) : null}
            </li>
          ))}
        </ul>
      )}
    </section>
  );
}

function ctxFor(m: ComputedMetric, unit: ValueUnit): ResultContext {
  return { code: m.metric, label: m.label, unit, fractional: false, k: null };
}

function MetricBlock({ m, unit, wide }: { m: ComputedMetric; unit: ValueUnit; wide?: boolean }) {
  const t = useTranslations("stats.mine");
  const sources = Array.isArray(m.meta?.sources) ? (m.meta.sources as string[]) : [];
  const sourceLabel = useSourceLabel();
  return (
    <Card className={wide ? "lg:col-span-2" : undefined}>
      <CardHeader>
        <CardTitle className="text-base">{m.label}</CardTitle>
        {sources.length ? <CardDescription>{t("source", { source: sources.map(sourceLabel).join(", ") })}</CardDescription> : null}
      </CardHeader>
      <CardContent>
        <ResultView rows={m.rows} ctx={ctxFor(m, unit)} compact={!wide} />
      </CardContent>
    </Card>
  );
}

/** Two separate concepts in separate tabs (istatistik §2.6): received in year vs. by publication year. */
function Citations({ data }: { data: MyStats }) {
  const t = useTranslations("stats.mine");
  const sourceLabel = useSourceLabel();
  const received = Object.entries(data.citationsReceivedByYear ?? {});
  const cohortSources = Array.isArray(data.citationsByPublicationYear.meta?.sources)
    ? (data.citationsByPublicationYear.meta!.sources as string[])
    : [];
  return (
    <Card>
      <CardHeader>
        <CardTitle>{t("citationsTitle")}</CardTitle>
        <CardDescription>{t("citationsNote")}</CardDescription>
      </CardHeader>
      <CardContent className="flex flex-col gap-4">
        <Tabs defaultValue="received">
          <TabsList aria-label={t("citationsTitle")}>
            <TabsTrigger value="received">{t("tabReceived")}</TabsTrigger>
            <TabsTrigger value="cohort">{t("tabCohort")}</TabsTrigger>
            <TabsTrigger value="sources">{t("tabSources")}</TabsTrigger>
          </TabsList>
          <TabsContent value="received" className="flex flex-col gap-4">
            <p className="text-sm text-muted">{t("receivedExplain")}</p>
            {received.map(([src, m]) => (
              <div key={src} className="flex flex-col gap-2">
                <h3 className="text-sm font-semibold">{sourceLabel(src)}</h3>
                <ResultView rows={m.rows} ctx={ctxFor(m, "CITATIONS")} />
              </div>
            ))}
          </TabsContent>
          <TabsContent value="cohort" className="flex flex-col gap-2">
            <p className="text-sm text-muted">
              {t("cohortExplain")}
              {cohortSources.length ? ` ${t("source", { source: cohortSources.map(sourceLabel).join(", ") })}` : null}
            </p>
            <ResultView rows={data.citationsByPublicationYear.rows} ctx={ctxFor(data.citationsByPublicationYear, "CITATIONS")} />
          </TabsContent>
          <TabsContent value="sources" className="flex flex-col gap-2">
            <p className="text-sm text-muted">{t("sourcesExplain")}</p>
            <ResultView rows={data.citationsBySource.rows} ctx={ctxFor(data.citationsBySource, "CITATIONS")} />
          </TabsContent>
        </Tabs>
      </CardContent>
    </Card>
  );
}

function PositionCard({ position }: { position: MyPosition }) {
  const t = useTranslations("stats.mine");
  const fmt = useStatsFormat();
  return (
    <Card>
      <CardHeader>
        <CardTitle>{t("positionTitle")}</CardTitle>
        <CardDescription>{t("positionNote")}</CardDescription>
      </CardHeader>
      <CardContent className="flex flex-col gap-4">
        <DoraNote />
        {!position.available ? (
          <p className="text-sm text-muted">{t("positionUnavailable")}</p>
        ) : (
          <>
            {position.peerRule ? (
              <p className="text-xs text-muted">{position.peerRule === "research_assistants_only" ? t("peerRuleRa") : t("peerRuleOthers")}</p>
            ) : null}
            <div className="overflow-x-auto">
              <table className="w-full text-sm">
                <caption className="sr-only">{t("positionTitle")}</caption>
                <thead>
                  <tr className="border-b border-border text-xs text-muted">
                    <th scope="col" className="py-2 text-start">
                      {t("indicator")}
                    </th>
                    {GROUPS.filter((g) => position.positions?.some((p) => p.group === g)).map((g) => (
                      <th key={g} scope="col" className="py-2 text-start">
                        {t(`group.${g}`)}
                      </th>
                    ))}
                  </tr>
                </thead>
                <tbody>
                  {INDICATORS.map((ind) => (
                    <tr key={ind} className="border-b border-border last:border-0">
                      <th scope="row" className="py-2 pe-3 text-start font-medium">
                        {t(`indicatorName.${ind}`)}
                      </th>
                      {GROUPS.filter((g) => position.positions?.some((p) => p.group === g)).map((g) => {
                        const p = position.positions?.find((x) => x.group === g && x.indicator === ind);
                        if (!p) return <td key={g}>{"—"}</td>;
                        if (p.suppressed) {
                          return (
                            <td key={g} className="py-2 text-xs text-muted italic">
                              <span className="inline-flex items-center gap-1">
                                <EyeOff className="size-3" aria-hidden="true" />
                                {t("groupBelowK")}
                              </span>
                            </td>
                          );
                        }
                        const cat = (POSITION_CATEGORIES as readonly string[]).includes(p.category ?? "")
                          ? (p.category as (typeof POSITION_CATEGORIES)[number])
                          : null;
                        return (
                          <td key={g} className="py-2 align-top">
                            <div className="flex flex-col gap-0.5">
                              {cat ? <Badge variant={cat === "TOP" || cat === "ABOVE" ? "success" : "neutral"}>{t(`category.${cat}`)}</Badge> : null}
                              <span className="text-xs text-muted">
                                {t("positionDetail", {
                                  value: fmt.plain(p.value),
                                  median: fmt.plain(p.median),
                                  percentile: fmt.plain(p.percentile, 0),
                                  peers: fmt.plain(p.peers, 0),
                                })}
                              </span>
                            </div>
                          </td>
                        );
                      })}
                    </tr>
                  ))}
                </tbody>
              </table>
            </div>
            <details className="text-xs text-muted">
              <summary className="cursor-pointer">{t("categoryHelpTitle")}</summary>
              <ul className="mt-2 flex list-disc flex-col gap-1 ps-5">
                {POSITION_CATEGORIES.map((c) => (
                  <li key={c}>{`${t(`category.${c}`)}: ${t(`categoryHelp.${c}`)}`}</li>
                ))}
              </ul>
            </details>
          </>
        )}
      </CardContent>
    </Card>
  );
}

const NEWTON_PARTS = ["education", "publication", "project", "invention", "reputation"] as const;

function NewtonCard({ newton }: { newton: MyNewton | null }) {
  const t = useTranslations("stats.mine");
  const tn = useTranslations("stats.newtonComponent");
  const fmt = useStatsFormat();
  const instant = useInstant();
  return (
    <Card>
      <CardHeader>
        <CardTitle>{t("newtonTitle")}</CardTitle>
        <CardDescription>{t("newtonNote")}</CardDescription>
      </CardHeader>
      <CardContent className="flex flex-col gap-4">
        <Callout variant="warning">{t("newtonNotice")}</Callout>
        {!newton ? (
          <p className="text-sm text-muted">{t("newtonNone")}</p>
        ) : (
          <>
            <div className="flex flex-wrap items-baseline gap-3">
              <p className="font-serif text-4xl font-semibold tabular-nums">{fmt.plain(newton.score, 1)}</p>
              <p className="text-sm text-muted">{t("newtonScale")}</p>
            </div>
            <p className="text-xs text-muted">
              {t("newtonComputed", { date: instant(newton.computedAt), version: String(newton.configVersion) })}
            </p>
            <table className="w-full text-sm">
              <caption className="sr-only">{t("newtonTitle")}</caption>
              <thead>
                <tr className="border-b border-border text-xs text-muted">
                  <th scope="col" className="py-1.5 text-start">
                    {t("component")}
                  </th>
                  <th scope="col" className="py-1.5 text-end">
                    {t("raw")}
                  </th>
                  <th scope="col" className="py-1.5 text-end">
                    {t("normalized")}
                  </th>
                  <th scope="col" className="py-1.5 text-end">
                    {t("weight")}
                  </th>
                </tr>
              </thead>
              <tbody>
                {NEWTON_PARTS.map((k) => {
                  const c = newton.components[k] as Record<string, unknown> | undefined;
                  if (!c) return null;
                  return (
                    <tr key={k} className="border-b border-border last:border-0">
                      <th scope="row" className="py-1.5 text-start font-medium">
                        {tn(k)}
                      </th>
                      <td className="py-1.5 text-end tabular-nums">{fmt.plain(c.raw)}</td>
                      <td className="py-1.5 text-end tabular-nums">{fmt.percent(c.normalized)}</td>
                      <td className="py-1.5 text-end tabular-nums">{fmt.plain(c.weight)}</td>
                    </tr>
                  );
                })}
              </tbody>
            </table>
            <p className="flex items-start gap-2 text-xs text-muted">
              <Info className="mt-0.5 size-3.5 shrink-0" aria-hidden="true" />
              {t("newtonExplain")}
            </p>
          </>
        )}
      </CardContent>
    </Card>
  );
}

function DataQualityCard({ data }: { data: MyStats }) {
  const t = useTranslations("stats.mine");
  const instant = useInstant();
  const dq = data.dataQuality ?? {};
  const items: { key: "unknownYearWorks" | "pendingInbox" | "unmatchedWorks" | "removedWorks" | "retractedWorks"; v: number | undefined }[] = [
    { key: "pendingInbox", v: dq.pendingInbox },
    { key: "unknownYearWorks", v: dq.unknownYearWorks },
    { key: "unmatchedWorks", v: dq.unmatchedWorks },
    { key: "removedWorks", v: dq.removedWorks },
    { key: "retractedWorks", v: dq.retractedWorks },
  ];
  return (
    <Card>
      <CardHeader className="sm:flex-row sm:items-start sm:justify-between">
        <div className="flex flex-col gap-1">
          <CardTitle>{t("dqTitle")}</CardTitle>
          <CardDescription>{t("dqNote")}</CardDescription>
        </div>
        <div className="flex gap-2">
          <Button asChild variant="secondary" size="sm">
            <Link href="/panel/cv/inbox">{t("openInbox")}</Link>
          </Button>
          <Button asChild variant="secondary" size="sm">
            <Link href="/panel/cv">{t("openCv")}</Link>
          </Button>
        </div>
      </CardHeader>
      <CardContent>
        <dl className="grid gap-3 sm:grid-cols-3">
          <div className="flex flex-col">
            <dt className="text-xs text-muted">{t("dq.identifiers")}</dt>
            <dd className="text-sm">{dq.identifiers ? dq.identifiers.split(",").join(", ") : t("dq.none")}</dd>
          </div>
          {items.map((i) => (
            <div key={i.key} className="flex flex-col">
              <dt className="text-xs text-muted">{t(`dq.${i.key}`)}</dt>
              <dd className="font-serif text-xl font-semibold tabular-nums">{i.v ?? 0}</dd>
            </div>
          ))}
          <div className="flex flex-col">
            <dt className="text-xs text-muted">{t("dq.lastUserEditAt")}</dt>
            <dd className="text-sm">{dq.lastUserEditAt ? instant(dq.lastUserEditAt) : t("dq.never")}</dd>
          </div>
        </dl>
        {data.metricHistory.length > 0 ? (
          <details className="mt-4 text-sm">
            <summary className="cursor-pointer font-medium">{t("historyTitle", { count: data.metricHistory.length })}</summary>
            <HistoryTable data={data} />
          </details>
        ) : null}
      </CardContent>
    </Card>
  );
}

function HistoryTable({ data }: { data: MyStats }) {
  const t = useTranslations("stats.mine");
  const tm = useTranslations("stats.profileMetric");
  const sourceLabel = useSourceLabel();
  const instant = useInstant();
  const fmt = useStatsFormat();
  const label = (m: string) => ((PROFILE_METRICS as readonly string[]).includes(m) ? tm(m as (typeof PROFILE_METRICS)[number]) : m);
  return (
    <table className="mt-2 w-full text-sm">
      <caption className="sr-only">{t("historyTitle", { count: data.metricHistory.length })}</caption>
      <thead>
        <tr className="border-b border-border text-xs text-muted">
          <th scope="col" className="py-1.5 text-start">
            {t("historySource")}
          </th>
          <th scope="col" className="py-1.5 text-start">
            {t("historyMetric")}
          </th>
          <th scope="col" className="py-1.5 text-end">
            {t("historyValue")}
          </th>
          <th scope="col" className="py-1.5 text-end">
            {t("historyDate")}
          </th>
        </tr>
      </thead>
      <tbody>
        {data.metricHistory.slice(-60).map((h, i) => (
          <tr key={i} className="border-b border-border last:border-0">
            <td className="py-1.5">{sourceLabel(h.source)}</td>
            <td className="py-1.5">{label(h.metric)}</td>
            <td className="py-1.5 text-end tabular-nums">{fmt.plain(h.value)}</td>
            <td className="py-1.5 text-end text-xs text-muted">{instant(h.observedAt)}</td>
          </tr>
        ))}
      </tbody>
    </table>
  );
}
