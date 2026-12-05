"use client";

import { useQuery } from "@tanstack/react-query";
import { Check, History, RefreshCw } from "lucide-react";
import { useTranslations } from "next-intl";
import { useState } from "react";
import { Button } from "@/components/ui/button";
import { Callout } from "@/components/ui/callout";
import { Card, CardContent, CardDescription, CardHeader, CardTitle } from "@/components/ui/card";
import { Skeleton } from "@/components/ui/skeleton";
import { importApi } from "@/lib/api/endpoints";
import type { ImportOverview, ImportSession } from "@/lib/api/import-types";
import { WIZARD_STEPS, canStartSession, currentStep, jobActive, reachableSteps, shortId, type WizardStep } from "@/lib/import-wizard";
import { useInstant } from "@/lib/use-format";
import { cn } from "@/lib/utils";
import { ApproveStep } from "./import-approve";
import { IMPORT_KEY, ImportStateBadge, Rows } from "./import-common";
import { PlanStep, PreflightCard, PreflightStep } from "./import-plan";
import { CloseSessionButton, ReportStep } from "./import-report";
import { MigrateStep } from "./import-run";
import { NewSessionCard, SourceStep } from "./import-source";
import { AgentNotConnected, ErrorExplanation } from "./shared";

/** Something is queued or running (or waits for a decision): refresh often. */
function busy(d: ImportOverview | undefined): boolean {
  const s = d?.session;
  if (!s) return false;
  return (
    s.state === "MIGRATING" ||
    s.state === "APPROVAL_PENDING" ||
    [s.test, s.snapshot, s.plan, s.migrate, s.cleanup].some((j) => jobActive(j?.state)) ||
    (s.rollback ? jobActive(s.rollback.state) || s.rollback.state === "PENDING_APPROVAL" : false)
  );
}

/**
 * İçe aktarma (rdl-sis, O9; docs/spec/goc.md): plan → approve → migrate → report. The migration tool runs in one-off
 * agent job containers; the source is read once, read-only, into an encrypted snapshot, and Ultra is written only
 * after a four-eyes approval and an automatic backup. Only one session can be open at a time.
 */
export function SystemImport() {
  const t = useTranslations("system.import");
  const tc = useTranslations("system.common");
  const instant = useInstant();
  const overview = useQuery({
    queryKey: IMPORT_KEY,
    queryFn: importApi.overview,
    refetchInterval: (q) => (busy(q.state.data) ? 4_000 : 30_000),
  });
  const d = overview.data;
  // a closed session (or none) allows the next one
  const session = d?.session && !canStartSession(d.session.state) ? d.session : null;

  return (
    <div className="flex flex-col gap-6">
      <div className="flex flex-wrap items-center justify-between gap-3">
        <p className="text-sm text-muted" aria-live="polite">
          {overview.dataUpdatedAt ? tc("updatedAt", { time: instant(overview.dataUpdatedAt) }) : null}
        </p>
        <Button variant="secondary" size="sm" onClick={() => void overview.refetch()} loading={overview.isFetching}>
          <RefreshCw aria-hidden="true" />
          {tc("refresh")}
        </Button>
      </div>
      <Callout variant="info" title={t("introTitle")}>
        <p>{t("intro")}</p>
        <ul className="mt-2 flex list-disc flex-col gap-1 ps-5">
          <li>{t("introReadOnly")}</li>
          <li>{t("introApproval")}</li>
          <li>{t("introBackup")}</li>
        </ul>
      </Callout>

      {overview.isPending ? (
        <div className="flex flex-col gap-4" aria-busy="true">
          <Skeleton className="h-40" />
          <Skeleton className="h-72" />
        </div>
      ) : !d ? (
        <ErrorExplanation error={overview.error} />
      ) : (
        <>
          {overview.isRefetchError ? <ErrorExplanation error={overview.error} variant="warning" /> : null}
          {!d.agentConfigured ? <AgentNotConnected problem={d.agentConfigProblem} /> : null}
          {d.agentError ? <ErrorExplanation error={d.agentError} variant="warning" /> : null}
          {session ? (
            <SessionView key={`${session.id}:${session.state}`} data={d} session={session} />
          ) : (
            <>
              <PreflightCard preflight={d.preflight} />
              <NewSessionCard data={d} />
            </>
          )}
          <HistoryCard data={d} />
        </>
      )}
    </div>
  );
}

/* ---------- open session ---------- */

function SessionView({ data, session }: { data: ImportOverview; session: ImportSession }) {
  const t = useTranslations("system.import");
  const instant = useInstant();
  const current = currentStep(session.state, session.canApprove);
  const reachable = reachableSteps(session.state);
  const [view, setView] = useState<WizardStep>(current);
  const go = (s: WizardStep) => {
    setView(s);
    if (typeof window !== "undefined") window.scrollTo({ top: 0, behavior: "smooth" });
  };

  return (
    <div className="flex flex-col gap-6">
      <Card>
        <CardHeader>
          <div className="flex flex-wrap items-start justify-between gap-3">
            <div className="flex flex-col gap-1.5">
              <CardTitle className="flex flex-wrap items-center gap-2">
                {t("sessionTitle", { id: shortId(session.id) })}
                <ImportStateBadge state={session.state} />
              </CardTitle>
              <CardDescription>{t(`stateHint.${stateHintKey(session.state)}`)}</CardDescription>
            </div>
            <CloseSessionButton session={session} />
          </div>
        </CardHeader>
        <CardContent className="flex flex-col gap-4 text-sm">
          <Rows
            rows={[
              [t("createdBy"), session.createdByName ?? "–"],
              [t("createdAt"), instant(session.createdAt)],
              ...(session.updatedAt ? ([[t("updatedAt"), instant(session.updatedAt)]] as [string, string][]) : []),
            ]}
          />
          <Stepper view={view} current={current} reachable={reachable} onSelect={go} />
        </CardContent>
      </Card>

      <section aria-labelledby="import-step-heading" className="flex flex-col gap-4">
        <h2 id="import-step-heading" className="font-serif text-xl font-semibold">
          {t(`wizard.${view}`)}
        </h2>
        {view === "source" ? <SourceStep data={data} session={session} onContinue={() => go("preflight")} /> : null}
        {view === "preflight" ? (
          <PreflightStep preflight={data.preflight} canContinue={reachable.includes("plan")} onContinue={() => go("plan")} />
        ) : null}
        {view === "plan" ? <PlanStep session={session} onContinue={() => go("approve")} /> : null}
        {view === "approve" ? <ApproveStep data={data} session={session} /> : null}
        {view === "migrate" ? <MigrateStep session={session} onContinue={() => go("report")} /> : null}
        {view === "report" ? <ReportStep data={data} session={session} /> : null}
      </section>
    </div>
  );
}

const STATE_HINTS = ["DRAFT", "SNAPSHOT_READY", "PLANNED", "APPROVAL_PENDING", "MIGRATING", "MIGRATED", "MIGRATE_FAILED", "ROLLED_BACK"] as const;
function stateHintKey(state: string): (typeof STATE_HINTS)[number] | "other" {
  return (STATE_HINTS as readonly string[]).includes(state) ? (state as (typeof STATE_HINTS)[number]) : "other";
}

function Stepper({
  view,
  current,
  reachable,
  onSelect,
}: {
  view: WizardStep;
  current: WizardStep;
  reachable: WizardStep[];
  onSelect: (s: WizardStep) => void;
}) {
  const t = useTranslations("system.import");
  const currentIndex = WIZARD_STEPS.indexOf(current);
  return (
    <nav aria-label={t("stepperLabel")}>
      <ol className="flex flex-wrap gap-2">
        {WIZARD_STEPS.map((s, i) => {
          const open = reachable.includes(s);
          const done = i < currentIndex && s !== "preflight";
          const label = t(`wizard.${s}`);
          return (
            <li key={s}>
              <button
                type="button"
                disabled={!open}
                onClick={() => onSelect(s)}
                aria-current={view === s ? "step" : undefined}
                aria-label={done ? t("stepDone", { step: label }) : s === current ? t("stepCurrent", { step: label }) : label}
                className={cn(
                  "inline-flex h-9 items-center gap-2 rounded-md border px-3 text-sm font-medium transition-colors disabled:cursor-not-allowed disabled:opacity-50",
                  view === s ? "border-accent/40 bg-accent-soft text-accent" : "border-border bg-surface text-fg hover:bg-surface-2",
                )}
              >
                <span
                  aria-hidden="true"
                  className={cn(
                    "inline-flex size-5 items-center justify-center rounded-full border text-xs tabular-nums",
                    done ? "border-success bg-success-soft text-success" : s === current ? "border-accent text-accent" : "border-border-strong text-muted",
                  )}
                >
                  {done ? <Check className="size-3" /> : i + 1}
                </span>
                {label}
              </button>
            </li>
          );
        })}
      </ol>
    </nav>
  );
}

/* ---------- earlier sessions ---------- */

function HistoryCard({ data }: { data: ImportOverview }) {
  const t = useTranslations("system.import.history");
  const instant = useInstant();
  const items = data.history ?? [];
  return (
    <Card>
      <CardHeader>
        <CardTitle className="flex items-center gap-2">
          <History className="size-5 text-accent" aria-hidden="true" />
          {t("title")}
        </CardTitle>
        <CardDescription>{t("description")}</CardDescription>
      </CardHeader>
      <CardContent className="text-sm">
        {items.length === 0 ? (
          <p className="text-muted">{t("empty")}</p>
        ) : (
          <ul className="flex flex-col divide-y divide-border rounded-md border border-border">
            {items.map((h) => (
              <li key={h.id} className="flex flex-wrap items-center justify-between gap-2 p-3">
                <div className="flex flex-wrap items-center gap-2">
                  <span className="font-mono text-xs">{shortId(h.id)}</span>
                  <ImportStateBadge state={h.state} />
                </div>
                <span className="text-xs text-muted">
                  {h.createdAt ? instant(h.createdAt) : "–"}
                  {h.createdByName ? ` · ${h.createdByName}` : null}
                </span>
              </li>
            ))}
          </ul>
        )}
      </CardContent>
    </Card>
  );
}
