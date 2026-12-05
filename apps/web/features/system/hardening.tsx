"use client";

import { useQuery, useQueryClient } from "@tanstack/react-query";
import {
  AlertTriangle,
  CheckCircle2,
  CircleDashed,
  CircleHelp,
  FolderX,
  History,
  Play,
  RefreshCw,
  ShieldAlert,
  ShieldCheck,
  Siren,
  Terminal,
  XCircle,
  type LucideIcon,
} from "lucide-react";
import { useTranslations } from "next-intl";
import { useCallback, useId, useState } from "react";
import { Badge, type BadgeProps } from "@/components/ui/badge";
import { Button } from "@/components/ui/button";
import { Callout } from "@/components/ui/callout";
import { Card, CardContent, CardDescription, CardHeader, CardTitle } from "@/components/ui/card";
import { Textarea } from "@/components/ui/input";
import { Label } from "@/components/ui/label";
import { Skeleton } from "@/components/ui/skeleton";
import { Link } from "@/i18n/navigation";
import { opsApi } from "@/lib/api/endpoints";
import type {
  BreakGlassEvent,
  HardeningAcknowledgement,
  HardeningCheck,
  HardeningCounts,
  HardeningHistoryItem,
  HardeningOverview,
  OpsJob,
} from "@/lib/api/system-types";
import {
  ACKNOWLEDGEABLE_CHECK,
  HOST_FACT_CHECKS,
  groupChecks,
  hostFactsStale,
  isKnownCategory,
  isKnownCheck,
} from "@/lib/hardening";
import { useInstant } from "@/lib/use-format";
import { cn } from "@/lib/utils";
import { ActionError } from "./lock";
import { ActionDialog, AgentNotConnected, ErrorExplanation, JobStartedNotice, KeyValues, OPS_KEY, useNow } from "./shared";

export const HARDENING_KEY = [...OPS_KEY, "hardening"] as const;

const NOTE_MAX = 1000;
const STATUSES = ["fail", "warn", "skip", "pass"] as const;
type Status = (typeof STATUSES)[number];
const isStatus = (s: string): s is Status => (STATUSES as readonly string[]).includes(s);

const STATUS_STYLE: Record<Status, { variant: BadgeProps["variant"]; icon: LucideIcon; text: string }> = {
  fail: { variant: "danger", icon: XCircle, text: "text-danger" },
  warn: { variant: "warning", icon: AlertTriangle, text: "text-warning" },
  skip: { variant: "outline", icon: CircleDashed, text: "text-muted" },
  pass: { variant: "success", icon: CheckCircle2, text: "text-success" },
};

/** Localised title of a check (unknown ids keep their code). */
export function useCheckTitle(): (id: string) => string {
  const t = useTranslations("system.hardening.check");
  return useCallback((id) => (isKnownCheck(id) ? t(`${id}.title`) : id), [t]);
}

function StatusBadge({ status }: { status: string }) {
  const t = useTranslations("system.hardening.status");
  if (!isStatus(status)) {
    return (
      <Badge variant="neutral">
        <CircleHelp aria-hidden="true" />
        {status}
      </Badge>
    );
  }
  const style = STATUS_STYLE[status];
  const Icon = style.icon;
  return (
    <Badge variant={style.variant}>
      <Icon aria-hidden="true" />
      {t(status)}
    </Badge>
  );
}

function useOriginLabel(): (origin: string) => string {
  const t = useTranslations("system.hardening.origin");
  return useCallback((origin) => (origin === "user" || origin === "schedule" || origin === "cli" ? t(origin) : origin), [t]);
}

/**
 * Sertleştirme (kurulum-yonetimi §9, O7): the latest hardening audit of the host agent together with the API's own
 * checks, grouped by category with localised titles and remediation; a new audit on demand, the off-server KEK
 * acknowledgement, retention leftovers, the break-glass record and the history of the last runs. The English
 * summaries and facts are shown only as technical detail.
 */
export function SystemHardening() {
  const t = useTranslations("system.hardening");
  const tc = useTranslations("system.common");
  const tu = useTranslations("ui");
  const qc = useQueryClient();
  const instant = useInstant();
  const now = useNow(60_000);
  const [started, setStarted] = useState<OpsJob | null>(null);
  const [runOpen, setRunOpen] = useState(false);
  const overview = useQuery({
    queryKey: HARDENING_KEY,
    queryFn: opsApi.hardening,
    // Fast while an audit is open, and for a while after starting one until its result is stored.
    refetchInterval: (q) => {
      const data = q.state.data;
      if (data?.running) return 5_000;
      const waiting = started && data?.latest?.jobId !== started.id && Date.now() - Date.parse(started.requestedAt) < 10 * 60_000;
      return waiting ? 5_000 : 60_000;
    },
  });
  const d = overview.data;
  const running = d?.running ?? null;
  const finished = started && d && !d.running && d.latest?.jobId === started.id;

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
      <Callout variant="info">{t("intro")}</Callout>

      {started ? (
        finished ? (
          <Callout
            variant="success"
            role="status"
            title={t("finishedTitle")}
            action={
              <Button size="sm" variant="ghost" onClick={() => setStarted(null)}>
                {tu("close")}
              </Button>
            }
          >
            {t("finishedBody")}
          </Callout>
        ) : (
          <JobStartedNotice job={started} onDismiss={() => setStarted(null)} />
        )
      ) : null}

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
          {!d.agentConfigured ? <AgentNotConnected /> : null}
          {d.agentError ? <ErrorExplanation error={d.agentError.code} detail={d.agentError.message} variant="warning" /> : null}

          <SummaryCard data={d} running={running} onRun={() => setRunOpen(true)} />
          {d.agentConfigured && hostFactsStale(d.hostFactsAt, now) ? <HostFactsHint at={d.hostFactsAt ?? null} /> : null}
          {d.latest ? <ChecksCard data={d} /> : null}
          <LeftoversCard data={d} />
          <BreakGlassCard events={d.breakGlass ?? []} />
          <HistoryCard history={d.history} />
        </>
      )}

      <ActionDialog
        open={runOpen}
        onOpenChange={setRunOpen}
        title={t("runTitle")}
        description={t("runDescription")}
        reason="optional"
        confirmLabel={t("run")}
        renderError={(e) => <ActionError error={e} />}
        onConfirm={async (reason) => {
          const job = await opsApi.runHardening(reason);
          setStarted(job);
          await qc.invalidateQueries({ queryKey: HARDENING_KEY });
        }}
      >
        <ul className="flex list-disc flex-col gap-1 ps-5 text-sm text-muted">
          <li>{t("runPointReadOnly")}</li>
          <li>{t("runPointPrune")}</li>
          <li>{t("runPointNotify")}</li>
        </ul>
      </ActionDialog>
    </div>
  );
}

/* ---------- summary: counts, last run, run button ---------- */

function SummaryCard({ data, running, onRun }: { data: HardeningOverview; running: string | null; onRun: () => void }) {
  const t = useTranslations("system.hardening");
  const ts = useTranslations("system.hardening.status");
  const tc = useTranslations("system.common");
  const instant = useInstant();
  const origin = useOriginLabel();
  const title = useCheckTitle();
  const latest = data.latest;
  const counts: Partial<HardeningCounts> = latest?.counts ?? {};
  const newFailures = latest?.newFailures ?? [];
  return (
    <Card>
      <CardHeader>
        <CardTitle className="flex items-center gap-2">
          <ShieldCheck className="size-5 text-accent" aria-hidden="true" />
          {t("summaryTitle")}
        </CardTitle>
        <CardDescription>
          {latest ? t("lastRun", { time: instant(latest.ranAt), origin: origin(latest.origin) }) : t("neverRun")}
        </CardDescription>
      </CardHeader>
      <CardContent className="flex flex-col gap-5 text-sm">
        {latest ? (
          <ul className="grid grid-cols-2 gap-3 sm:grid-cols-4" aria-label={t("countsLabel")}>
            {STATUSES.map((s) => {
              const style = STATUS_STYLE[s];
              const Icon = style.icon;
              const n = counts[s] ?? 0;
              return (
                <li key={s} className="flex items-center gap-3 rounded-md border border-border bg-surface-2 p-3">
                  <Icon className={cn("size-5 shrink-0", n > 0 ? style.text : "text-muted")} aria-hidden="true" />
                  <div className="flex flex-col">
                    <span className="text-xl font-semibold tabular-nums">{n}</span>
                    <span className="text-xs text-muted">{ts(s)}</span>
                  </div>
                </li>
              );
            })}
          </ul>
        ) : (
          <p className="text-muted">{t("neverRunBody")}</p>
        )}
        {newFailures.length > 0 ? (
          <Callout variant="danger" title={t("newFailuresTitle", { count: newFailures.length })}>
            <ul className="list-disc ps-5">
              {newFailures.map((id) => (
                <li key={id}>{title(id)}</li>
              ))}
            </ul>
          </Callout>
        ) : null}
        {latest && (latest.agentJobId || latest.jobId) ? (
          <p className="text-xs text-muted">
            {latest.jobId ? (
              <Link href={`/panel/admin/system/jobs/${latest.jobId}`} className="text-accent underline-offset-4 hover:underline">
                {tc("viewJob")}
              </Link>
            ) : (
              <span className="font-mono">{t("agentJob", { id: latest.agentJobId ?? "–" })}</span>
            )}
          </p>
        ) : null}
        {running ? (
          <Callout
            variant="accent"
            title={t("runningTitle")}
            action={
              <Button asChild size="sm" variant="secondary">
                <Link href={`/panel/admin/system/jobs/${running}`}>{tc("viewJob")}</Link>
              </Button>
            }
          >
            {t("runningBody")}
          </Callout>
        ) : null}
        {data.agentConfigured ? (
          <div className="flex flex-col items-start gap-1.5">
            <Button onClick={onRun} disabled={running !== null}>
              <Play aria-hidden="true" />
              {t("run")}
            </Button>
            <p className="text-xs text-muted">{t("runHint")}</p>
          </div>
        ) : null}
      </CardContent>
    </Card>
  );
}

function HostFactsHint({ at }: { at: string | null }) {
  const t = useTranslations("system.hardening");
  const instant = useInstant();
  return (
    <Callout variant="warning" title={t("hostFactsTitle")}>
      <p>{at ? t("hostFactsStale", { time: instant(at) }) : t("hostFactsMissing")}</p>
      <p className="mt-1">
        {t("hostFactsBody")} <code className="rounded bg-surface px-1 py-0.5 font-mono text-xs">{"sudo ultra audit"}</code>
      </p>
    </Callout>
  );
}

/* ---------- checks ---------- */

function ChecksCard({ data }: { data: HardeningOverview }) {
  const t = useTranslations("system.hardening");
  const tcat = useTranslations("system.hardening.category");
  const latest = data.latest!;
  const groups = groupChecks(latest.checks ?? []);
  const fresh = new Set(latest.newFailures ?? []);
  return (
    <Card>
      <CardHeader>
        <CardTitle className="flex items-center gap-2">
          <ShieldAlert className="size-5 text-accent" aria-hidden="true" />
          {t("checksTitle")}
        </CardTitle>
        <CardDescription>{t("checksDescription")}</CardDescription>
      </CardHeader>
      <CardContent className="flex flex-col gap-6 text-sm">
        {groups.length === 0 ? <p className="text-muted">{t("checksEmpty")}</p> : null}
        {groups.map((g) => (
          <section key={g.category} aria-labelledby={`hardening-cat-${g.category}`} className="flex flex-col gap-2">
            <h3 id={`hardening-cat-${g.category}`} className="font-semibold">
              {isKnownCategory(g.category) ? tcat(g.category) : g.category}
            </h3>
            <ul className="flex flex-col divide-y divide-border rounded-md border border-border">
              {g.checks.map((c) => (
                <CheckRow key={c.id} check={c} isNew={fresh.has(c.id)} acknowledgements={data.acknowledgements ?? []} />
              ))}
            </ul>
          </section>
        ))}
        {(data.acknowledgements ?? []).length > 0 ? <Acknowledgements items={data.acknowledgements} /> : null}
      </CardContent>
    </Card>
  );
}

function CheckRow({
  check,
  isNew,
  acknowledgements,
}: {
  check: HardeningCheck;
  isNew: boolean;
  acknowledgements: HardeningAcknowledgement[];
}) {
  const t = useTranslations("system.hardening");
  const tch = useTranslations("system.hardening.check");
  const instant = useInstant();
  const title = useCheckTitle();
  const [ackOpen, setAckOpen] = useState(false);
  const facts = check.facts ?? null;
  const needsFix = check.status === "warn" || check.status === "fail";
  const acknowledgeable =
    check.id === ACKNOWLEDGEABLE_CHECK && check.status === "warn" && facts !== null && facts.acknowledgeable === true;
  const acknowledgedAt = typeof facts?.acknowledgedAt === "string" ? facts.acknowledgedAt : null;
  const lastAck = check.id === ACKNOWLEDGEABLE_CHECK ? acknowledgements.find((a) => a.checkId === check.id) : undefined;
  return (
    <li className={cn("flex flex-col gap-2 p-3", isNew && "bg-danger-soft")}>
      <div className="flex flex-wrap items-center gap-2">
        <StatusBadge status={check.status} />
        <span className="font-medium">{title(check.id)}</span>
        {isNew ? (
          <Badge variant="danger">
            <Siren aria-hidden="true" />
            {t("newBadge")}
          </Badge>
        ) : null}
      </div>
      {needsFix ? <p className="text-muted">{isKnownCheck(check.id) ? tch(`${check.id}.fix`) : (check.remediation ?? check.summary)}</p> : null}
      {check.status === "skip" && HOST_FACT_CHECKS.includes(check.id) ? <p className="text-muted">{t("skippedHostFacts")}</p> : null}
      {check.id === ACKNOWLEDGEABLE_CHECK && (acknowledgedAt || (check.status === "pass" && lastAck)) ? (
        <p className="text-xs text-muted">
          {t("ack.acknowledged", {
            name: lastAck?.acknowledgedByName ?? "–",
            time: instant(acknowledgedAt ?? lastAck?.acknowledgedAt ?? null) || "–",
          })}
        </p>
      ) : null}
      {acknowledgeable ? (
        <div>
          <Button size="sm" variant="secondary" onClick={() => setAckOpen(true)}>
            <CheckCircle2 aria-hidden="true" />
            {t("ack.action")}
          </Button>
        </div>
      ) : null}
      <details>
        <summary className="cursor-pointer text-xs font-medium text-muted">{t("technical")}</summary>
        <dl className="mt-2 flex flex-col gap-2 text-xs">
          <div>
            <dt className="text-muted">{t("technicalSummary")}</dt>
            <dd className="font-mono break-words">{check.summary || "–"}</dd>
          </div>
          {check.remediation ? (
            <div>
              <dt className="text-muted">{t("technicalRemediation")}</dt>
              <dd className="font-mono break-words">{check.remediation}</dd>
            </div>
          ) : null}
          {facts && Object.keys(facts).length > 0 ? (
            <div>
              <dt className="text-muted">{t("technicalFacts")}</dt>
              <dd>
                <pre
                  tabIndex={0}
                  className="mt-1 max-h-60 overflow-auto rounded border border-border bg-surface-2 p-2 font-mono text-xs whitespace-pre-wrap break-all"
                >
                  {JSON.stringify(facts, null, 2)}
                </pre>
              </dd>
            </div>
          ) : null}
          <div>
            <dt className="text-muted">{t("technicalSource")}</dt>
            <dd className="font-mono">
              {check.id} · {check.source === "agent" ? t("source.agent") : check.source === "api" ? t("source.api") : check.source}
            </dd>
          </div>
        </dl>
      </details>
      {ackOpen ? <AcknowledgeDialog onClose={() => setAckOpen(false)} /> : null}
    </li>
  );
}

function AcknowledgeDialog({ onClose }: { onClose: () => void }) {
  const t = useTranslations("system.hardening.ack");
  const qc = useQueryClient();
  const id = useId();
  const [note, setNote] = useState("");
  const tooLong = note.trim().length > NOTE_MAX;
  return (
    <ActionDialog
      open
      onOpenChange={(o) => {
        if (!o) onClose();
      }}
      title={t("title")}
      description={t("description")}
      reason="none"
      confirmLabel={t("confirm")}
      confirmDisabled={tooLong}
      onConfirm={async () => {
        const next = await opsApi.acknowledgeHardening("kek_offsite", note.trim() || null);
        // The answer omits the break-glass list: keep the cached one.
        qc.setQueryData<HardeningOverview>(HARDENING_KEY, (prev) => ({ ...next, breakGlass: next.breakGlass ?? prev?.breakGlass }));
        await qc.invalidateQueries({ queryKey: HARDENING_KEY });
      }}
    >
      <ul className="flex list-disc flex-col gap-1 ps-5 text-sm text-muted">
        <li>
          {t("pointFiles")} <code className="font-mono text-xs">{"secrets/kek.b64"}</code>,{" "}
          <code className="font-mono text-xs">{"secrets/kek_history.json"}</code>
        </li>
        <li>{t("pointWhere")}</li>
        <li>{t("pointRotation")}</li>
      </ul>
      <div className="flex flex-col gap-1.5">
        <Label htmlFor={id}>{t("noteLabel")}</Label>
        <Textarea
          id={id}
          value={note}
          onChange={(e) => setNote(e.target.value)}
          rows={3}
          aria-invalid={tooLong || undefined}
          aria-describedby={`${id}-hint`}
        />
        <p id={`${id}-hint`} className={tooLong ? "text-xs font-medium text-danger" : "text-xs text-muted"}>
          {tooLong ? t("noteTooLong") : t("noteHint")}
        </p>
      </div>
    </ActionDialog>
  );
}

function Acknowledgements({ items }: { items: HardeningAcknowledgement[] }) {
  const t = useTranslations("system.hardening.ack");
  const instant = useInstant();
  const title = useCheckTitle();
  return (
    <section aria-labelledby="hardening-acks" className="flex flex-col gap-2">
      <h3 id="hardening-acks" className="font-semibold">
        {t("listTitle")}
      </h3>
      <ul className="flex flex-col gap-2">
        {items.map((a) => (
          <li key={`${a.checkId}-${a.subject}`} className="flex flex-col gap-0.5 rounded-md border border-border p-3">
            <span className="font-medium">{title(a.checkId)}</span>
            <span className="text-muted">
              {t("acknowledged", { name: a.acknowledgedByName ?? "–", time: instant(a.acknowledgedAt) || "–" })}
            </span>
            {a.note ? <span className="whitespace-pre-wrap">{a.note}</span> : null}
            <span className="font-mono text-xs break-all text-muted">{a.subject}</span>
          </li>
        ))}
      </ul>
    </section>
  );
}

/* ---------- leftovers ---------- */

function LeftoversCard({ data }: { data: HardeningOverview }) {
  const t = useTranslations("system.hardening.leftovers");
  const keyCopies = data.leftovers?.keyCopies ?? [];
  const snapshots = data.leftovers?.secretSnapshots ?? [];
  const prune = data.prune && Object.keys(data.prune).length > 0 ? data.prune : null;
  if (!data.leftovers && !prune) return null;
  const list = (id: string, label: string, paths: string[]) => (
    <section aria-labelledby={id} className="flex flex-col gap-1.5">
      <h3 id={id} className="font-medium">
        {label}
      </h3>
      {paths.length === 0 ? (
        <p className="text-muted">{t("none")}</p>
      ) : (
        <ul className="flex flex-col gap-0.5">
          {paths.map((p) => (
            <li key={p} className="font-mono text-xs break-all">
              {p}
            </li>
          ))}
        </ul>
      )}
    </section>
  );
  return (
    <Card>
      <CardHeader>
        <CardTitle className="flex items-center gap-2">
          <FolderX className="size-5 text-accent" aria-hidden="true" />
          {t("title")}
        </CardTitle>
        <CardDescription>{t("description")}</CardDescription>
      </CardHeader>
      <CardContent className="flex flex-col gap-4 text-sm">
        {list("leftovers-keys", t("keyCopies"), keyCopies)}
        {list("leftovers-secrets", t("secretSnapshots"), snapshots)}
        {prune ? (
          <details>
            <summary className="cursor-pointer text-xs font-medium text-muted">{t("pruneTitle")}</summary>
            <div className="mt-2">
              <KeyValues value={prune} />
            </div>
          </details>
        ) : null}
      </CardContent>
    </Card>
  );
}

/* ---------- break-glass record ---------- */

function BreakGlassCard({ events }: { events: BreakGlassEvent[] }) {
  const t = useTranslations("system.hardening.breakGlass");
  const instant = useInstant();
  return (
    <Card>
      <CardHeader>
        <CardTitle className="flex items-center gap-2">
          <Terminal className="size-5 text-accent" aria-hidden="true" />
          {t("title")}
        </CardTitle>
        <CardDescription>{t("description")}</CardDescription>
      </CardHeader>
      <CardContent className="text-sm">
        {events.length === 0 ? (
          <p className="text-muted">{t("empty")}</p>
        ) : (
          <div className="overflow-x-auto">
            <table className="w-full min-w-[44rem] text-sm">
              <caption className="sr-only">{t("title")}</caption>
              <thead>
                <tr className="border-b border-border text-xs text-muted">
                  <th scope="col" className="py-1.5 pe-3 text-start font-medium">
                    {t("colTime")}
                  </th>
                  <th scope="col" className="py-1.5 pe-3 text-start font-medium">
                    {t("colKind")}
                  </th>
                  <th scope="col" className="py-1.5 pe-3 text-start font-medium">
                    {t("colTarget")}
                  </th>
                  <th scope="col" className="py-1.5 pe-3 text-start font-medium">
                    {t("colActor")}
                  </th>
                  <th scope="col" className="py-1.5 pe-3 text-start font-medium">
                    {t("colJob")}
                  </th>
                  <th scope="col" className="py-1.5 text-start font-medium">
                    {t("colReason")}
                  </th>
                </tr>
              </thead>
              <tbody>
                {events.map((e) => (
                  <tr key={e.id} className="border-b border-border align-top last:border-0">
                    <td className="py-1.5 pe-3 whitespace-nowrap">
                      {instant(e.occurredAt) || "–"}
                      {e.notifiedAt ? <span className="block text-xs text-muted">{t("notified", { time: instant(e.notifiedAt) })}</span> : null}
                    </td>
                    <td className="py-1.5 pe-3">
                      <Badge variant="warning">{e.kind === "MFA_RESET" ? t("kind.MFA_RESET") : e.kind}</Badge>
                    </td>
                    <td className="py-1.5 pe-3">{e.targetName ?? "–"}</td>
                    <td className="py-1.5 pe-3 font-mono text-xs break-all">{e.actor ?? "–"}</td>
                    <td className="py-1.5 pe-3 font-mono text-xs break-all">{e.jobId ?? "–"}</td>
                    <td className="py-1.5 whitespace-pre-wrap">{e.reason ?? "–"}</td>
                  </tr>
                ))}
              </tbody>
            </table>
          </div>
        )}
      </CardContent>
    </Card>
  );
}

/* ---------- history ---------- */

function HistoryCard({ history }: { history: HardeningHistoryItem[] }) {
  const t = useTranslations("system.hardening.history");
  const instant = useInstant();
  const origin = useOriginLabel();
  const title = useCheckTitle();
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
        {history.length === 0 ? (
          <p className="text-muted">{t("empty")}</p>
        ) : (
          <div className="overflow-x-auto">
            <table className="w-full min-w-[40rem] text-sm">
              <caption className="sr-only">{t("title")}</caption>
              <thead>
                <tr className="border-b border-border text-xs text-muted">
                  <th scope="col" className="py-1.5 pe-3 text-start font-medium">
                    {t("colDate")}
                  </th>
                  <th scope="col" className="py-1.5 pe-3 text-start font-medium">
                    {t("colOrigin")}
                  </th>
                  <th scope="col" className="py-1.5 pe-3 text-end font-medium">
                    {t("colFail")}
                  </th>
                  <th scope="col" className="py-1.5 pe-3 text-end font-medium">
                    {t("colWarn")}
                  </th>
                  <th scope="col" className="py-1.5 pe-3 text-end font-medium">
                    {t("colSkip")}
                  </th>
                  <th scope="col" className="py-1.5 pe-3 text-end font-medium">
                    {t("colPass")}
                  </th>
                  <th scope="col" className="py-1.5 text-start font-medium">
                    {t("colNewFailures")}
                  </th>
                </tr>
              </thead>
              <tbody>
                {history.map((h) => {
                  const c = h.counts ?? {};
                  const fresh = h.newFailures ?? [];
                  return (
                    <tr key={h.id} className="border-b border-border align-top last:border-0">
                      <th scope="row" className="py-1.5 pe-3 text-start font-normal whitespace-nowrap">
                        {instant(h.ranAt)}
                      </th>
                      <td className="py-1.5 pe-3">{origin(h.origin)}</td>
                      <td className={cn("py-1.5 pe-3 text-end tabular-nums", (c.fail ?? 0) > 0 && "font-medium text-danger")}>{c.fail ?? 0}</td>
                      <td className={cn("py-1.5 pe-3 text-end tabular-nums", (c.warn ?? 0) > 0 && "text-warning")}>{c.warn ?? 0}</td>
                      <td className="py-1.5 pe-3 text-end tabular-nums">{c.skip ?? 0}</td>
                      <td className="py-1.5 pe-3 text-end tabular-nums">{c.pass ?? 0}</td>
                      <td className="py-1.5">{fresh.length === 0 ? "–" : fresh.map(title).join(", ")}</td>
                    </tr>
                  );
                })}
              </tbody>
            </table>
          </div>
        )}
      </CardContent>
    </Card>
  );
}
