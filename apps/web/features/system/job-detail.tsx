"use client";

import { useQuery, useQueryClient } from "@tanstack/react-query";
import { ArrowLeft, Ban, Download, ScrollText, Undo2 } from "lucide-react";
import { useFormatter, useTranslations } from "next-intl";
import { useEffect, useRef, useState, type ReactNode } from "react";
import { Button } from "@/components/ui/button";
import { Callout } from "@/components/ui/callout";
import { Card, CardContent, CardHeader, CardTitle } from "@/components/ui/card";
import { Skeleton } from "@/components/ui/skeleton";
import { Link } from "@/i18n/navigation";
import { opsApi, opsStreams } from "@/lib/api/endpoints";
import {
  TERMINAL_JOB_STATES,
  type JobLogLine,
  type OpsJobDetail,
} from "@/lib/api/system-types";
import { saveDownloadedFile } from "@/lib/download";
import { useInstant } from "@/lib/use-format";
import { cn } from "@/lib/utils";
import { JobResult } from "./job-results";
import {
  ActionDialog,
  AgentNotConnected,
  ErrorExplanation,
  JobStateBadge,
  KeyValues,
  OPS_KEY,
  StepStatusBadge,
  secondsBetween,
  useBytes,
  useDuration,
  useOperationLabel,
  useOperationPhase,
  useStepLabel,
} from "./shared";

type LogMode =
  "connecting" | "live" | "reconnecting" | "polling" | "ended" | "error";
const MAX_LINES = 5000;

/**
 * Live job log: SSE with the browser's own Last-Event-ID resume (the API relays `id: <seq>`), long-poll
 * (`?after=&wait=25`) when no stream can be opened. Lines are de-duplicated by sequence number.
 */
function useJobLog(id: string, enabled: boolean, onChange: () => void) {
  const [lines, setLines] = useState<JobLogLine[]>([]);
  const [mode, setMode] = useState<LogMode>("connecting");
  const [error, setError] = useState<unknown>(null);
  const last = useRef(0);
  const notify = useRef(onChange);
  useEffect(() => {
    notify.current = onChange;
  }, [onChange]);

  useEffect(() => {
    if (!enabled) return;
    let stopped = false;
    let es: EventSource | null = null;
    let ctrl: AbortController | null = null;
    let timer: ReturnType<typeof setTimeout> | null = null;
    let opened = false;
    let failures = 0;

    const add = (incoming: JobLogLine[]) => {
      const fresh = incoming
        .filter((l) => typeof l.seq === "number" && l.seq > last.current)
        .sort((a, b) => a.seq - b.seq);
      if (fresh.length === 0) return;
      last.current = fresh[fresh.length - 1]!.seq;
      setLines((prev) => [...prev, ...fresh].slice(-MAX_LINES));
    };

    const poll = async () => {
      setMode("polling");
      while (!stopped) {
        try {
          ctrl = new AbortController();
          const page = await opsApi.jobLogs(id, last.current, 25, ctrl.signal);
          add(page.lines ?? []);
          failures = 0;
          if (page.terminal && (page.lines ?? []).length === 0) {
            setMode("ended");
            notify.current();
            return;
          }
          if ((page.lines ?? []).length > 0) notify.current();
        } catch (e) {
          if (stopped) return;
          if (++failures > 4) {
            setError(e);
            setMode("error");
            return;
          }
          await new Promise((r) => {
            timer = setTimeout(r, 3000);
          });
        }
      }
    };

    const connect = () => {
      es = new EventSource(opsStreams.jobLogs(id, last.current));
      es.onopen = () => {
        opened = true;
        setMode("live");
      };
      es.addEventListener("log", (ev) => {
        try {
          add([JSON.parse((ev as MessageEvent<string>).data) as JobLogLine]);
        } catch {
          // malformed event: skip it
        }
      });
      es.addEventListener("state", () => notify.current());
      es.addEventListener("end", () => {
        es?.close();
        setMode("ended");
        notify.current();
      });
      es.onerror = () => {
        if (stopped || !es) return;
        if (es.readyState === EventSource.CONNECTING) {
          // the browser reconnects by itself and sends Last-Event-ID = last seq
          setMode("reconnecting");
          return;
        }
        es.close();
        if (!opened) void poll();
        else timer = setTimeout(connect, 2000);
      };
    };

    connect();
    return () => {
      stopped = true;
      es?.close();
      ctrl?.abort();
      if (timer) clearTimeout(timer);
    };
  }, [id, enabled]);

  return { lines, mode, error };
}

export function SystemJobDetail({ id }: { id: string }) {
  const t = useTranslations("system.job");
  const tc = useTranslations("system.common");
  const op = useOperationLabel();
  const instant = useInstant();
  const phaseOf = useOperationPhase();
  const qc = useQueryClient();
  const job = useQuery({
    queryKey: [...OPS_KEY, "job", id],
    queryFn: () => opsApi.job(id),
    refetchInterval: (q) =>
      q.state.data && TERMINAL_JOB_STATES.includes(q.state.data.state)
        ? false
        : 3000,
  });

  if (job.isPending) {
    return (
      <div className="flex flex-col gap-4" aria-busy="true">
        <Skeleton className="h-32" />
        <Skeleton className="h-64" />
      </div>
    );
  }
  if (job.isError) {
    return (
      <div className="flex flex-col gap-4">
        <BackLink />
        <ErrorExplanation error={job.error} />
      </div>
    );
  }
  const j = job.data;
  const terminal = TERMINAL_JOB_STATES.includes(j.state);

  return (
    <div className="flex flex-col gap-6">
      <div className="flex flex-wrap items-center justify-between gap-3">
        <BackLink />
        <JobActions
          job={j}
          onDone={() => void qc.invalidateQueries({ queryKey: OPS_KEY })}
        />
      </div>
      <div className="flex flex-wrap items-center gap-3">
        <h2 className="font-serif text-xl font-semibold">{op(j.type, j.params)}</h2>
        <JobStateBadge state={j.state} />
      </div>
      {!terminal && j.state !== "PENDING_APPROVAL" ? (
        <Callout variant="info">{t("safeToLeave")}</Callout>
      ) : null}
      {j.cancelRequestedAt && !terminal ? (
        <Callout variant="warning">
          {t("cancelRequestedAt", { time: instant(j.cancelRequestedAt) })}
        </Callout>
      ) : null}
      {j.errorCode ? (
        <section aria-label={t("failedTitle")}>
          <ErrorExplanation
            error={j.errorCode}
            detail={j.errorDetail}
            phase={j.phase ?? phaseOf(j.type)}
            operation={j.type}
            variant={j.state === "ROLLED_BACK" ? "warning" : "danger"}
          />
        </section>
      ) : null}
      {!j.agentConfigured ? <AgentNotConnected /> : null}
      {j.agentError ? (
        <ErrorExplanation error={j.agentError} variant="warning" />
      ) : null}
      <div className="grid gap-6 lg:grid-cols-2">
        <Summary j={j} />
        <Steps j={j} />
      </div>
      {j.artifact ? <Artifact j={j} /> : null}
      <JobLog j={j} onChange={() => void job.refetch()} />
      <p className="text-xs text-muted">
        {tc("updatedAt", { time: instant(job.dataUpdatedAt) })}
      </p>
    </div>
  );
}

function BackLink() {
  const t = useTranslations("system.job");
  return (
    <Button asChild variant="ghost" size="sm">
      <Link href="/panel/admin/system/jobs">
        <ArrowLeft aria-hidden="true" className="rtl:rotate-180" />
        {t("back")}
      </Link>
    </Button>
  );
}

function JobActions({
  job,
  onDone,
}: {
  job: OpsJobDetail;
  onDone: () => void;
}) {
  const t = useTranslations("system.job");
  const [open, setOpen] = useState(false);
  const pendingApproval = job.state === "PENDING_APPROVAL";
  const cancellable =
    pendingApproval || job.state === "QUEUED" || job.state === "RUNNING";
  if (!cancellable || (!pendingApproval && job.cancelRequestedAt)) return null;
  return (
    <>
      <Button variant="danger" size="sm" onClick={() => setOpen(true)}>
        {pendingApproval ? (
          <Undo2 aria-hidden="true" />
        ) : (
          <Ban aria-hidden="true" />
        )}
        {pendingApproval ? t("withdraw") : t("cancel")}
      </Button>
      <ActionDialog
        open={open}
        onOpenChange={setOpen}
        title={pendingApproval ? t("withdrawTitle") : t("cancelTitle")}
        description={
          pendingApproval ? t("withdrawDescription") : t("cancelDescription")
        }
        reason="required"
        destructive
        confirmLabel={pendingApproval ? t("withdraw") : t("cancel")}
        onConfirm={async (reason) => {
          await opsApi.cancel(job.id, reason ?? "");
          onDone();
        }}
      />
    </>
  );
}

function Summary({ j }: { j: OpsJobDetail }) {
  const t = useTranslations("system.job");
  const instant = useInstant();
  const duration = useDuration();
  const rows: [string, ReactNode][] = [
    [t("requestedBy"), j.requestedByName ?? "–"],
    [t("requestedAt"), instant(j.requestedAt)],
  ];
  if (j.reason)
    rows.push([
      t("reason"),
      <span key="r" className="whitespace-pre-wrap">
        {j.reason}
      </span>,
    ]);
  if (j.approvalMode) {
    rows.push([
      t("approval"),
      j.approvalMode === "single"
        ? t("approvalSingle")
        : t("approvalFourEyes", { name: j.approvedByName ?? "–" }),
    ]);
  }
  if (j.decidedByName && j.approvalMode !== "single")
    rows.push([t("decidedBy"), `${j.decidedByName} · ${instant(j.decidedAt)}`]);
  if (j.decisionNote) rows.push([t("decisionNote"), j.decisionNote]);
  if (j.expiresAt && j.state === "PENDING_APPROVAL")
    rows.push([t("expiresAt"), instant(j.expiresAt)]);
  if (j.submittedAt) rows.push([t("submittedAt"), instant(j.submittedAt)]);
  if (j.startedAt) rows.push([t("startedAt"), instant(j.startedAt)]);
  if (j.finishedAt) rows.push([t("finishedAt"), instant(j.finishedAt)]);
  if (j.startedAt)
    rows.push([
      t("duration"),
      duration(secondsBetween(j.startedAt, j.finishedAt)),
    ]);
  if (j.agentJobId)
    rows.push([
      t("agentJobId"),
      <span key="a" className="font-mono text-xs break-all">
        {j.agentJobId}
      </span>,
    ]);
  return (
    <Card>
      <CardHeader>
        <CardTitle>{t("summary")}</CardTitle>
      </CardHeader>
      <CardContent className="flex flex-col gap-4 text-sm">
        <dl className="grid gap-x-4 gap-y-2 sm:grid-cols-[auto_1fr]">
          {rows.map(([k, v]) => (
            <div key={k} className="contents">
              <dt className="text-muted">{k}</dt>
              <dd className="break-words">{v}</dd>
            </div>
          ))}
        </dl>
        {j.params && Object.keys(j.params).length > 0 ? (
          <div>
            <p className="mb-1 font-medium">{t("params")}</p>
            <KeyValues value={j.params} />
          </div>
        ) : null}
        {j.result && Object.keys(j.result).length > 0 ? (
          <div>
            <p className="mb-1 font-medium">{t("result")}</p>
            <JobResult type={j.type} result={j.result} />
          </div>
        ) : null}
      </CardContent>
    </Card>
  );
}

export function Steps({ j }: { j: OpsJobDetail }) {
  const t = useTranslations("system.job");
  const step = useStepLabel();
  const instant = useInstant();
  const steps = j.agentJob?.steps ?? null;
  return (
    <Card>
      <CardHeader>
        <CardTitle>{t("stepsTitle")}</CardTitle>
      </CardHeader>
      <CardContent className="text-sm">
        {steps === null ? (
          <p className="text-muted">
            {j.agentJobId ? t("stepsUnavailable") : t("logNotSubmitted")}
          </p>
        ) : steps.length === 0 ? (
          <p className="text-muted">{t("stepsEmpty")}</p>
        ) : (
          <ol className="flex flex-col gap-3">
            {steps.map((s, i) => (
              <li
                key={`${s.name}-${i}`}
                className="flex flex-col gap-1 border-s-2 border-border ps-3"
              >
                <div className="flex flex-wrap items-center gap-2">
                  <span className="font-medium">{step(s.name, j.type)}</span>
                  <StepStatusBadge status={s.status} />
                </div>
                <p className="text-xs text-muted">
                  {s.startedAt ? instant(s.startedAt) : "–"}
                  {s.finishedAt ? ` → ${instant(s.finishedAt)}` : null}
                </p>
                {s.detail ? (
                  <p className="text-xs break-words">{s.detail}</p>
                ) : null}
              </li>
            ))}
          </ol>
        )}
      </CardContent>
    </Card>
  );
}

function Artifact({ j }: { j: OpsJobDetail }) {
  const t = useTranslations("system.job");
  const td = useTranslations("system.diagnostics");
  const bytes = useBytes();
  const [busy, setBusy] = useState(false);
  const [error, setError] = useState<unknown>(null);
  const a = j.artifact!;
  return (
    <Card>
      <CardHeader>
        <CardTitle>{t("artifactTitle")}</CardTitle>
      </CardHeader>
      <CardContent className="flex flex-col gap-3 text-sm">
        <dl className="grid gap-x-4 gap-y-1 sm:grid-cols-[auto_1fr]">
          <dt className="text-muted">{td("colFile")}</dt>
          <dd className="font-mono text-xs break-all">{a.name ?? "–"}</dd>
          <dt className="text-muted">{td("size")}</dt>
          <dd>{bytes(a.size)}</dd>
          <dt className="text-muted">{td("sha256")}</dt>
          <dd className="font-mono text-xs break-all">{a.sha256 ?? "–"}</dd>
        </dl>
        {/* Failed updates carry the automatic diagnostic bundle too. */}
        {TERMINAL_JOB_STATES.includes(j.state) ? (
          <div>
            <Button
              size="sm"
              variant="secondary"
              loading={busy}
              onClick={async () => {
                setBusy(true);
                setError(null);
                try {
                  const res = await opsApi.artifact(j.id);
                  if (res.kind === "file")
                    saveDownloadedFile(
                      res.file,
                      a.name ?? `rdlultra-${j.agentJobId ?? j.id}.zip`,
                    );
                } catch (e) {
                  setError(e);
                } finally {
                  setBusy(false);
                }
              }}
            >
              <Download aria-hidden="true" />
              {td("download")}
            </Button>
          </div>
        ) : null}
        {error ? <ErrorExplanation error={error} /> : null}
      </CardContent>
    </Card>
  );
}

export function JobLog({ j, onChange }: { j: OpsJobDetail; onChange: () => void }) {
  const t = useTranslations("system.job");
  const format = useFormatter();
  const ta = useTranslations("system.agent");
  const step = useStepLabel();
  const enabled = !!j.agentJobId && j.agentConfigured;
  const { lines, mode, error } = useJobLog(j.id, enabled, onChange);
  const box = useRef<HTMLDivElement>(null);
  useEffect(() => {
    if (box.current) box.current.scrollTop = box.current.scrollHeight;
  }, [lines]);
  const time = (ts: string | null | undefined) => {
    if (!ts) return "";
    const d = new Date(ts);
    return Number.isNaN(d.getTime())
      ? ts
      : format.dateTime(d, {
          hour: "2-digit",
          minute: "2-digit",
          second: "2-digit",
        });
  };
  const status = !j.agentConfigured
    ? ta("notConfiguredTitle")
    : !j.agentJobId
      ? t("logNotSubmitted")
      : mode === "live"
        ? t("logLive")
        : mode === "ended"
          ? t("logEnded")
          : mode === "polling" || mode === "reconnecting"
            ? t("logPolling")
            : null;
  return (
    <Card>
      <CardHeader>
        <CardTitle className="flex flex-wrap items-center gap-2">
          <ScrollText className="size-5 text-accent" aria-hidden="true" />
          {t("logTitle")}
          {status ? (
            <span className="text-sm font-normal text-muted">{status}</span>
          ) : null}
        </CardTitle>
      </CardHeader>
      {enabled ? (
        <CardContent className="flex flex-col gap-3">
          {mode === "error" && error ? (
            <ErrorExplanation error={error} />
          ) : null}
          {enabled ? (
            <div
              ref={box}
              role="log"
              aria-live="off"
              aria-label={t("logRegion")}
              tabIndex={0}
              className="max-h-96 min-h-24 overflow-auto rounded-md border border-border bg-surface-2 p-2 font-mono text-xs leading-5"
            >
              {lines.length === 0 ? (
                <p className="p-2 text-muted">{t("logEmpty")}</p>
              ) : (
                lines.map((l) => (
                  <div
                    key={l.seq}
                    className={cn(
                      "flex gap-2 whitespace-pre-wrap break-all",
                      l.level === "error" && "text-danger",
                      l.level === "warn" && "text-warning",
                    )}
                  >
                    <span className="shrink-0 text-muted select-none">
                      {time(l.ts)}
                    </span>
                    {l.step ? (
                      <span className="shrink-0 text-muted select-none">
                        {step(l.step, j.type)}
                      </span>
                    ) : null}
                    <span>{l.msg ?? ""}</span>
                  </div>
                ))
              )}
            </div>
          ) : null}
        </CardContent>
      ) : null}
    </Card>
  );
}
