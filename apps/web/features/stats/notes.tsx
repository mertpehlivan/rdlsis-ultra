"use client";

import { Info, Scale } from "lucide-react";
import { useTranslations } from "next-intl";
import type { ReactNode } from "react";
import { Badge } from "@/components/ui/badge";
import { Button } from "@/components/ui/button";
import { Callout } from "@/components/ui/callout";
import { Dialog, DialogContent, DialogTrigger } from "@/components/ui/dialog";
import type { DataClass, MetricInfo, StatsMeta, WorkSet } from "@/lib/api/analytics-types";
import { useSourceLabel, useStatsFormat } from "./format";

const COVERAGE_KINDS = ["open_access", "fwci", "citation_source", "quartile", "citation_percentile", "institution_address"] as const;

export function coverageKind(v: unknown): (typeof COVERAGE_KINDS)[number] | null {
  return typeof v === "string" && (COVERAGE_KINDS as readonly string[]).includes(v)
    ? (v as (typeof COVERAGE_KINDS)[number])
    : null;
}

/** "Why do E1 and E2 differ?" — one click away from every set label (istatistik §2.1). */
export function SetExplainer({ set, trigger }: { set: WorkSet; trigger?: ReactNode }) {
  const t = useTranslations("stats");
  return (
    <Dialog>
      <DialogTrigger asChild>
        {trigger ?? (
          <button type="button" className="rounded-full focus-visible:outline-2 focus-visible:outline-accent">
            <Badge variant="accent" title={t(`setName.${set}`)}>
              {set}
              <span className="sr-only">{t("setWhyLink")}</span>
            </Badge>
          </button>
        )}
      </DialogTrigger>
      <DialogContent title={t("setWhyTitle")} size="lg">
        <div className="flex flex-col gap-4 text-sm leading-6">
          <p>{t("setWhyIntro")}</p>
          <dl className="flex flex-col gap-3">
            {(["E1", "E2", "E3"] as const).map((s) => (
              <div key={s} className="rounded-md border border-border p-3">
                <dt className="font-semibold">
                  {s}
                  {" · "}
                  {t(`setName.${s}`)}
                </dt>
                <dd className="text-muted">{t(`setDescription.${s}`)}</dd>
              </div>
            ))}
          </dl>
          <p>{t("setWhyDifference")}</p>
        </div>
      </DialogContent>
    </Dialog>
  );
}

/** ⓘ How it is calculated: the server definition (presentation metadata, never a client formula). */
export function DefinitionDialog({ metric, meta }: { metric: MetricInfo; meta?: StatsMeta | null }) {
  const t = useTranslations("stats");
  const sourceLabel = useSourceLabel();
  const fmt = useStatsFormat();
  const def = meta?.definition;
  const coverage = coverageKind(def?.coverageOf ?? meta?.coverageOf);
  return (
    <Dialog>
      <DialogTrigger asChild>
        <Button variant="ghost" size="sm" className="h-7 px-2 text-xs text-muted">
          <Info aria-hidden="true" />
          {t("howCalculated")}
          <span className="sr-only">{`: ${metric.label}`}</span>
        </Button>
      </DialogTrigger>
      <DialogContent title={def?.label ?? metric.label} description={t("howCalculated")} size="lg">
        <div className="flex flex-col gap-4 text-sm leading-6">
          <p>{def?.description ?? metric.description}</p>
          <dl className="grid gap-x-6 gap-y-2 sm:grid-cols-2">
            <Item label={t("definition.code")}>
              <code className="font-mono text-xs">{metric.code}</code>
            </Item>
            <Item label={t("definition.dataClass")}>{t(`dataClass.${metric.dataClass}`)}</Item>
            {metric.set ? <Item label={t("definition.set")}>{`${meta?.definition.set ?? metric.set} · ${t(`setName.${(meta?.definition.set ?? metric.set) as WorkSet}`)}`}</Item> : null}
            {meta ? <Item label={t("definition.counting")}>{t(`countingName.${meta.counting}`)}</Item> : null}
            {meta?.sources?.length ? (
              <Item label={t("definition.sources")}>{meta.sources.map((s) => sourceLabel(s)).join(", ")}</Item>
            ) : null}
            {meta && metric.code.startsWith("q.") ? (
              <Item label={t("definition.quartileSource")}>{sourceLabel(meta.quartileSource)}</Item>
            ) : null}
            {coverage ? <Item label={t("definition.coverage")}>{t(`coverageOf.${coverage}`)}</Item> : null}
            {meta?.k ? <Item label={t("definition.k")}>{fmt.plain(meta.k, 0)}</Item> : null}
            <Item label={t("definition.dimensions")}>
              {metric.dimensions.length ? metric.dimensions.map((d) => dimLabel(t, d)).join(", ") : "—"}
            </Item>
          </dl>
          <p className="text-xs text-muted">{t("definition.formulaNote")}</p>
        </div>
      </DialogContent>
    </Dialog>
  );
}

function dimLabel(t: ReturnType<typeof useTranslations<"stats">>, d: string): string {
  return t.has(`dimension.${d}` as "dimension.year") ? t(`dimension.${d}` as "dimension.year") : d;
}

function Item({ label, children }: { label: string; children: ReactNode }) {
  return (
    <div className="flex flex-col">
      <dt className="text-xs text-muted">{label}</dt>
      <dd>{children}</dd>
    </div>
  );
}

export function DataClassBadge({ cls }: { cls: DataClass }) {
  const t = useTranslations("stats");
  if (cls === "S0") return null;
  return (
    <Badge variant={cls === "S2" ? "warning" : "outline"} title={t(`dataClass.${cls}`)}>
      {cls}
    </Badge>
  );
}

/** DORA principle (istatistik §6.4) on every page that shows quartiles or JCI. */
export function DoraNote() {
  const t = useTranslations("stats");
  return (
    <Callout variant="info" title={t("doraTitle")}>
      <span className="inline-flex items-start gap-2">
        <Scale className="mt-1 size-4 shrink-0 text-muted" aria-hidden="true" />
        {t("doraBody")}
      </span>
    </Callout>
  );
}

export function CitationNote() {
  const t = useTranslations("stats");
  return <Callout variant="info">{t("citationNote")}</Callout>;
}

export function MoneyNote() {
  const t = useTranslations("stats");
  return <Callout variant="info">{t("moneyNote")}</Callout>;
}

export function SuppressionNote({ k, count }: { k: number | null; count: number }) {
  const t = useTranslations("stats");
  return (
    <p className="rounded-md border border-warning/40 bg-warning-soft px-3 py-2 text-xs leading-5">
      {t("suppressionNote", { k: k ?? 10, count })}
    </p>
  );
}
