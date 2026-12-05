"use client";

import { useQueries } from "@tanstack/react-query";
import { ClipboardCheck, ListChecks, Scale, Waypoints } from "lucide-react";
import { useLocale, useTranslations } from "next-intl";
import { useId, useState, type ReactNode } from "react";
import { Badge } from "@/components/ui/badge";
import { Button } from "@/components/ui/button";
import { Callout } from "@/components/ui/callout";
import { Card, CardContent, CardDescription, CardHeader, CardTitle } from "@/components/ui/card";
import { Select } from "@/components/ui/select";
import { importApi } from "@/lib/api/endpoints";
import {
  ISSUE_SEVERITIES,
  type ImportDiff,
  type ImportPreflight,
  type ImportSession,
  type IssueSummary,
} from "@/lib/api/import-types";
import {
  SKIP,
  codeMapDecisions,
  codeMapDirty,
  differingRows,
  entryChoice,
  gapKey,
  jobActive,
  optionLabel,
  topCodes,
  total,
  undecidedCount,
  unexplainedOf,
} from "@/lib/import-wizard";
import { useInstant } from "@/lib/use-format";
import { IMPORT_KEY, ImportJobLine, ReportZipButton, Rows, SeverityBadge, YesNo, useCount, useImportRefresh } from "./import-common";
import { ActionError } from "./lock";
import { ActionDialog, ReasonField, reasonProblem, useStepLabel } from "./shared";

/* ---------- preflight (the Ultra side) ---------- */

const PREFLIGHT_WARNINGS = ["target_not_empty", "catalogue_missing", "no_published_forms", "previous_run_failed", "flyway_unknown"] as const;
const TARGET_KEYS = ["people", "publications", "records", "units", "accounts"] as const;

export function PreflightCard({ preflight }: { preflight: ImportPreflight | null }) {
  const t = useTranslations("system.import.preflight");
  const count = useCount();
  const instant = useInstant();
  const warning = (w: string) =>
    (PREFLIGHT_WARNINGS as readonly string[]).includes(w) ? t(`warnings.${w as (typeof PREFLIGHT_WARNINGS)[number]}`) : w;
  return (
    <Card>
      <CardHeader>
        <CardTitle className="flex items-center gap-2">
          <ClipboardCheck className="size-5 text-accent" aria-hidden="true" />
          {t("title")}
        </CardTitle>
        <CardDescription>{t("description")}</CardDescription>
      </CardHeader>
      <CardContent className="flex flex-col gap-4 text-sm">
        {!preflight ? (
          <p className="text-muted">{t("unavailable")}</p>
        ) : (
          <>
            <div className="flex flex-wrap items-center gap-2">
              <Badge variant={preflight.ok ? "success" : "danger"}>{preflight.ok ? t("ok") : t("notOk")}</Badge>
              {preflight.resumable ? <Badge variant="warning">{t("resumable")}</Badge> : null}
            </div>
            {!preflight.targetEmpty ? (
              <Callout variant="danger" title={t("notEmptyTitle")}>
                {t("notEmptyBody")}
              </Callout>
            ) : null}
            <Rows
              rows={[
                [t("flywayVersion"), <span key="f" className="font-mono text-xs">{preflight.flywayVersion ?? "–"}</span>],
                [t("catalogue"), <YesNo key="c" value={preflight.catalogueInstalled} />],
                [t("publishedForms"), count(preflight.publishedForms)],
              ]}
            />
            <div>
              <h3 className="mb-2 font-medium">{t("targetTitle")}</h3>
              <ul className="grid gap-2 sm:grid-cols-3 lg:grid-cols-5">
                {TARGET_KEYS.map((k) => (
                  <li key={k} className="flex flex-col rounded-md border border-border p-2">
                    <span className="text-xs text-muted">{t(`target.${k}`)}</span>
                    <span className="text-lg font-semibold tabular-nums">{count(preflight.target?.[k])}</span>
                  </li>
                ))}
              </ul>
            </div>
            {preflight.warnings.length > 0 ? (
              <Callout variant="warning" title={t("warningsTitle")}>
                <ul className="flex list-disc flex-col gap-1 ps-5">
                  {preflight.warnings.map((w) => (
                    <li key={w}>{warning(w)}</li>
                  ))}
                </ul>
              </Callout>
            ) : null}
            {preflight.previousRuns.length > 0 ? (
              <div className="flex flex-col gap-2">
                <h3 className="font-medium">{t("previousRuns")}</h3>
                {preflight.resumable ? <p className="text-xs text-muted">{t("resumableHint")}</p> : null}
                <div className="overflow-x-auto">
                  <table className="w-full text-xs">
                    <caption className="sr-only">{t("previousRuns")}</caption>
                    <thead>
                      <tr className="text-muted">
                        <th scope="col" className="py-1 text-start font-medium">
                          {t("runId")}
                        </th>
                        <th scope="col" className="py-1 text-start font-medium">
                          {t("command")}
                        </th>
                        <th scope="col" className="py-1 text-start font-medium">
                          {t("status")}
                        </th>
                        <th scope="col" className="py-1 text-start font-medium">
                          {t("startedAt")}
                        </th>
                        <th scope="col" className="py-1 text-start font-medium">
                          {t("finishedAt")}
                        </th>
                      </tr>
                    </thead>
                    <tbody>
                      {preflight.previousRuns.map((r) => (
                        <tr key={r.runId} className="border-t border-border">
                          <td className="py-1 font-mono">{r.runId}</td>
                          <td className="py-1 font-mono">{r.command}</td>
                          <td className="py-1 font-mono">{r.status}</td>
                          <td className="py-1">{r.startedAt ? instant(r.startedAt) : "–"}</td>
                          <td className="py-1">{r.finishedAt ? instant(r.finishedAt) : "–"}</td>
                        </tr>
                      ))}
                    </tbody>
                  </table>
                </div>
              </div>
            ) : null}
          </>
        )}
      </CardContent>
    </Card>
  );
}

export function PreflightStep({ preflight, canContinue, onContinue }: { preflight: ImportPreflight | null; canContinue: boolean; onContinue: () => void }) {
  const t = useTranslations("system.import.preflight");
  return (
    <div className="flex flex-col gap-6">
      <PreflightCard preflight={preflight} />
      {canContinue ? (
        <div>
          <Button onClick={onContinue}>{t("continue")}</Button>
        </div>
      ) : null}
    </div>
  );
}

/* ---------- result summary (plan and report) ---------- */

export function UnexplainedBanner({ diff }: { diff: ImportDiff | null | undefined }) {
  const t = useTranslations("system.import.diff");
  const count = useCount();
  if (!diff) return null;
  const unexplained = diff.unexplained ?? 0;
  return (
    <div
      role="status"
      className={
        unexplained === 0
          ? "flex flex-wrap items-baseline gap-x-3 gap-y-1 rounded-md border border-success/30 bg-success-soft p-4"
          : "flex flex-wrap items-baseline gap-x-3 gap-y-1 rounded-md border border-danger/30 bg-danger-soft p-4"
      }
    >
      <span className={unexplained === 0 ? "text-3xl font-bold text-success tabular-nums" : "text-3xl font-bold text-danger tabular-nums"}>
        {count(unexplained)}
      </span>
      <span className="font-semibold">{t("unexplainedLabel")}</span>
      <span className="basis-full text-sm">{unexplained === 0 ? t("unexplainedZero") : t("unexplainedSome")}</span>
    </div>
  );
}

export function DiffTable({ diff }: { diff: ImportDiff | null | undefined }) {
  const t = useTranslations("system.import.diff");
  const count = useCount();
  const rows = differingRows(diff?.rows);
  return (
    <div className="flex flex-col gap-2">
      <p className="text-sm text-muted">{t("summary", { total: diff?.total ?? 0, differing: rows.length })}</p>
      {rows.length === 0 ? (
        <p className="text-sm">{t("noDifferences")}</p>
      ) : (
        <div className="overflow-x-auto">
          <table className="w-full text-sm">
            <caption className="sr-only">{t("caption")}</caption>
            <thead>
              <tr className="text-xs text-muted">
                <th scope="col" className="py-1.5 text-start font-medium">
                  {t("metric")}
                </th>
                <th scope="col" className="py-1.5 text-end font-medium">
                  {t("rdl")}
                </th>
                <th scope="col" className="py-1.5 text-end font-medium">
                  {t("ultra")}
                </th>
                <th scope="col" className="py-1.5 text-start font-medium ps-4">
                  {t("reasons")}
                </th>
                <th scope="col" className="py-1.5 text-end font-medium">
                  {t("unexplained")}
                </th>
              </tr>
            </thead>
            <tbody>
              {rows.map((r) => {
                const left = unexplainedOf(r);
                return (
                  <tr key={`${r.metric}|${r.dimension ?? ""}`} className="border-t border-border align-top">
                    <td className="py-1.5 font-mono text-xs">
                      {r.metric}
                      {r.dimension ? <span className="text-muted"> · {r.dimension}</span> : null}
                    </td>
                    <td className="py-1.5 text-end tabular-nums">{count(r.rdl)}</td>
                    <td className="py-1.5 text-end tabular-nums">{count(r.ultra)}</td>
                    <td className="py-1.5 ps-4 font-mono text-xs">
                      {Object.entries(r.reasons ?? {}).length === 0
                        ? "–"
                        : Object.entries(r.reasons ?? {})
                            .map(([k, v]) => `${k} ${count(v)}`)
                            .join(", ")}
                    </td>
                    <td className={left > 0 ? "py-1.5 text-end font-semibold text-danger tabular-nums" : "py-1.5 text-end tabular-nums"}>
                      {count(left)}
                    </td>
                  </tr>
                );
              })}
            </tbody>
          </table>
        </div>
      )}
    </div>
  );
}

export function IssueOverview({ issues }: { issues: IssueSummary | null | undefined }) {
  const t = useTranslations("system.import.issues");
  const count = useCount();
  const by = issues?.bySeverity ?? {};
  const top = topCodes(issues?.byCode, 10);
  return (
    <div className="flex flex-col gap-3">
      <p className="text-sm text-muted">{t("total", { count: total(by) })}</p>
      <ul className="flex flex-wrap gap-2" aria-label={t("bySeverity")}>
        {ISSUE_SEVERITIES.map((s) => (
          <li key={s}>
            <SeverityBadge severity={s}>
              <span className="tabular-nums">{count(by[s] ?? 0)}</span>
            </SeverityBadge>
          </li>
        ))}
      </ul>
      {top.length > 0 ? (
        <div className="overflow-x-auto">
          <table className="w-full text-sm">
            <caption className="mb-1 text-start text-xs font-medium text-muted">{t("topCodes")}</caption>
            <thead>
              <tr className="text-xs text-muted">
                <th scope="col" className="py-1 text-start font-medium">
                  {t("severity")}
                </th>
                <th scope="col" className="py-1 text-start font-medium">
                  {t("entity")}
                </th>
                <th scope="col" className="py-1 text-start font-medium">
                  {t("code")}
                </th>
                <th scope="col" className="py-1 text-end font-medium">
                  {t("count")}
                </th>
              </tr>
            </thead>
            <tbody>
              {top.map((c) => (
                <tr key={`${c.severity}|${c.entity}|${c.code}`} className="border-t border-border">
                  <td className="py-1">
                    <SeverityBadge severity={c.severity} />
                  </td>
                  <td className="py-1 font-mono text-xs">{c.entity}</td>
                  <td className="py-1 font-mono text-xs break-all">{c.code}</td>
                  <td className="py-1 text-end tabular-nums">{count(c.count)}</td>
                </tr>
              ))}
            </tbody>
          </table>
        </div>
      ) : null}
    </div>
  );
}

/** Counts per phase ({phase: {key: n}}), folded per phase. */
export function PhaseCounts({ counts }: { counts: Record<string, unknown> | null | undefined }) {
  const t = useTranslations("system.import");
  const step = useStepLabel();
  const count = useCount();
  const phases = Object.entries(counts ?? {}).filter(([, v]) => v && typeof v === "object") as [string, Record<string, unknown>][];
  if (phases.length === 0) return <p className="text-sm text-muted">{t("countsEmpty")}</p>;
  return (
    <div className="grid gap-3 md:grid-cols-2">
      {phases.map(([phase, values]) => (
        <details key={phase} className="rounded-md border border-border p-3">
          <summary className="cursor-pointer text-sm font-medium">
            {step(phase, "import.plan")} <span className="text-muted tabular-nums">({count(total(values))})</span>
          </summary>
          <dl className="mt-2 grid grid-cols-[1fr_auto] gap-x-3 gap-y-1 text-xs">
            {Object.entries(values).map(([k, v]) => (
              <div key={k} className="contents">
                <dt className="font-mono break-all">{k}</dt>
                <dd className="text-end tabular-nums">{count(v)}</dd>
              </div>
            ))}
          </dl>
        </details>
      ))}
    </div>
  );
}

/* ---------- plan step ---------- */

export function PlanStep({ session, onContinue }: { session: ImportSession; onContinue: () => void }) {
  const t = useTranslations("system.import.plan");
  const refresh = useImportRefresh();
  const [open, setOpen] = useState(false);
  const busy = [session.test, session.snapshot, session.plan, session.migrate].some((j) => jobActive(j?.state));
  const plan = session.plan;
  const r = plan?.result ?? null;
  const finished = plan && (plan.state === "SUCCEEDED" || plan.state === "FAILED");

  return (
    <div className="flex flex-col gap-6">
      <Card>
        <CardHeader>
          <CardTitle className="flex items-center gap-2">
            <ListChecks className="size-5 text-accent" aria-hidden="true" />
            {t("title")}
          </CardTitle>
          <CardDescription>{t("description")}</CardDescription>
        </CardHeader>
        <CardContent className="flex flex-col gap-4 text-sm">
          {session.planStale ? <Callout variant="warning">{t("stale")}</Callout> : null}
          <div className="flex flex-wrap gap-2">
            <Button disabled={busy || !session.canPlan} onClick={() => setOpen(true)}>
              {plan ? t("rerun") : t("run")}
            </Button>
          </div>
          {!session.canPlan && !busy ? <p className="text-xs text-muted">{t("cannotPlan")}</p> : null}
          {plan ? (
            <ImportJobLine job={plan} label={t("job")}>
              {finished ? (
                <ReportZipButton job={plan} label={t("download")} fallbackName={`rdlultra-import-plan-${plan.agentJobId ?? plan.id}.zip`} />
              ) : null}
            </ImportJobLine>
          ) : null}
          {(r?.blocking ?? []).length > 0 ? (
            <Callout variant="danger" title={t("blockingTitle")}>
              <ul className="flex list-disc flex-col gap-1 ps-5 font-mono text-xs">
                {(r?.blocking ?? []).map((b) => (
                  <li key={b}>{b}</li>
                ))}
              </ul>
            </Callout>
          ) : null}
        </CardContent>
      </Card>

      {r && (r.diff || r.issues || r.counts) ? (
        <>
          <Card>
            <CardHeader>
              <CardTitle className="flex items-center gap-2">
                <Scale className="size-5 text-accent" aria-hidden="true" />
                {t("diffTitle")}
              </CardTitle>
              <CardDescription>{t("diffDescription")}</CardDescription>
            </CardHeader>
            <CardContent className="flex flex-col gap-4">
              <UnexplainedBanner diff={r.diff} />
              <DiffTable diff={r.diff} />
            </CardContent>
          </Card>
          <Card>
            <CardHeader>
              <CardTitle>{t("issuesTitle")}</CardTitle>
              <CardDescription>{t("issuesDescription")}</CardDescription>
            </CardHeader>
            <CardContent>
              <IssueOverview issues={r.issues} />
            </CardContent>
          </Card>
          <Card>
            <CardHeader>
              <CardTitle>{t("countsTitle")}</CardTitle>
            </CardHeader>
            <CardContent>
              <PhaseCounts counts={r.counts} />
            </CardContent>
          </Card>
        </>
      ) : null}

      {session.codeMap.length > 0 ? <CodeMapCard session={session} disabled={busy} /> : null}

      {session.canApprove ? (
        <div>
          <Button onClick={onContinue}>{t("continue")}</Button>
        </div>
      ) : null}

      <ActionDialog
        open={open}
        onOpenChange={setOpen}
        title={t("runTitle")}
        description={t("runDescription")}
        reason="optional"
        confirmLabel={plan ? t("rerun") : t("run")}
        renderError={(e) => <ActionError error={e} />}
        onConfirm={async (reason) => {
          await importApi.plan(session.id, reason);
          await refresh();
        }}
      />
    </div>
  );
}

/* ---------- code gaps ---------- */

function CodeMapCard({ session, disabled }: { session: ImportSession; disabled: boolean }) {
  const t = useTranslations("system.import.codeMap");
  const locale = useLocale();
  const count = useCount();
  const id = useId();
  const refresh = useImportRefresh();
  const [picks, setPicks] = useState<Record<string, string>>({});
  const [reason, setReason] = useState("");
  const [touched, setTouched] = useState(false);
  const [pending, setPending] = useState(false);
  const [error, setError] = useState<unknown>(null);
  const entries = session.codeMap;
  const domains = [...new Set(entries.map((e) => e.domain))];
  const options = useQueries({
    queries: domains.map((d) => ({
      queryKey: [...IMPORT_KEY, "ref-options", d],
      queryFn: () => importApi.refOptions(d),
      staleTime: 10 * 60_000,
    })),
  });
  const byDomain = new Map(domains.map((d, i) => [d, options[i]]));
  const dirty = codeMapDirty(entries, picks);
  const undecided = undecidedCount(entries, picks);

  const save = async () => {
    setTouched(true);
    if (!dirty || reasonProblem(reason, "optional")) return;
    setPending(true);
    setError(null);
    try {
      await importApi.saveCodeMap(session.id, codeMapDecisions(entries, picks), reason.trim() || null);
      setPicks({});
      setReason("");
      setTouched(false);
      await refresh();
    } catch (e) {
      setError(e);
    } finally {
      setPending(false);
    }
  };

  return (
    <Card>
      <CardHeader>
        <CardTitle className="flex items-center gap-2">
          <Waypoints className="size-5 text-accent" aria-hidden="true" />
          {t("title")}
        </CardTitle>
        <CardDescription>{t("description")}</CardDescription>
      </CardHeader>
      <CardContent>
        <form
          className="flex flex-col gap-4 text-sm"
          onSubmit={(e) => {
            e.preventDefault();
            void save();
          }}
        >
          <p className={undecided > 0 ? "font-medium text-warning" : "text-success"} role="status">
            {undecided > 0 ? t("undecided", { count: undecided }) : t("allDecided")}
          </p>
          <div className="overflow-x-auto">
            <table className="w-full text-sm">
              <caption className="sr-only">{t("title")}</caption>
              <thead>
                <tr className="text-xs text-muted">
                  <th scope="col" className="py-1.5 text-start font-medium">
                    {t("domain")}
                  </th>
                  <th scope="col" className="py-1.5 text-start font-medium">
                    {t("value")}
                  </th>
                  <th scope="col" className="py-1.5 text-end font-medium">
                    {t("occurrences")}
                  </th>
                  <th scope="col" className="py-1.5 text-start font-medium ps-4">
                    {t("decision")}
                  </th>
                </tr>
              </thead>
              <tbody>
                {entries.map((e, i) => {
                  const key = gapKey(e);
                  const q = byDomain.get(e.domain);
                  const value = picks[key] ?? entryChoice(e);
                  const items = q?.data?.items ?? [];
                  const selectOptions: { value: string; label: ReactNode }[] = [
                    { value: SKIP, label: t("skip") },
                    ...items.map((it) => ({ value: it.code, label: `${optionLabel(it.labels, locale, it.code)} (${it.code})` })),
                  ];
                  // a stored code the list no longer offers stays visible
                  if (value !== "" && value !== SKIP && !items.some((it) => it.code === value)) {
                    selectOptions.push({ value, label: value });
                  }
                  return (
                    <tr key={key} className="border-t border-border align-top">
                      <td className="py-2 font-mono text-xs">{e.domain}</td>
                      <td className="py-2">
                        <span className="font-medium">{e.value}</span>
                        {e.issueCode ? <span className="block font-mono text-xs text-muted">{e.issueCode}</span> : null}
                      </td>
                      <td className="py-2 text-end tabular-nums">{count(e.occurrences)}</td>
                      <td className="min-w-64 py-2 ps-4">
                        {q?.isError ? (
                          <p className="text-xs text-danger">{t("optionsFailed")}</p>
                        ) : (
                          <Select
                            id={`${id}-gap-${i}`}
                            value={value === "" ? undefined : value}
                            onValueChange={(v) => setPicks((p) => ({ ...p, [key]: v }))}
                            options={selectOptions}
                            placeholder={q?.isPending ? t("loadingOptions") : t("choose")}
                            disabled={disabled || q?.isPending}
                            aria-label={t("decisionFor", { domain: e.domain, value: e.value })}
                          />
                        )}
                      </td>
                    </tr>
                  );
                })}
              </tbody>
            </table>
          </div>
          <Callout variant="info">{t("staleNote")}</Callout>
          <ReasonField value={reason} onChange={setReason} mode="optional" showError={touched} />
          {error ? <ActionError error={error} /> : null}
          <div className="flex flex-wrap gap-2">
            <Button type="submit" loading={pending} disabled={!dirty || disabled}>
              {t("save")}
            </Button>
            {dirty ? (
              <Button type="button" variant="ghost" disabled={pending} onClick={() => setPicks({})}>
                {t("reset")}
              </Button>
            ) : null}
          </div>
        </form>
      </CardContent>
    </Card>
  );
}
