"use client";

import { useQuery, useQueryClient } from "@tanstack/react-query";
import { CheckCircle2, CircleAlert, DatabaseBackup, FileCheck2, History, Lock, RefreshCw, ShieldCheck, Unlock } from "lucide-react";
import { useLocale, useTranslations } from "next-intl";
import { useId, useState } from "react";
import { Badge, type BadgeProps } from "@/components/ui/badge";
import { Button } from "@/components/ui/button";
import { Callout } from "@/components/ui/callout";
import { Card, CardContent, CardDescription, CardHeader, CardTitle } from "@/components/ui/card";
import { DataTable, type Column } from "@/components/ui/data-table";
import { EmptyState } from "@/components/ui/empty-state";
import { Input } from "@/components/ui/input";
import { Label } from "@/components/ui/label";
import { Skeleton } from "@/components/ui/skeleton";
import { Link } from "@/i18n/navigation";
import { opsApi } from "@/lib/api/endpoints";
import type { BackupStatus } from "@/lib/api/ops-types";
import type { AgentBackup, OpsJob } from "@/lib/api/system-types";
import { useInstant } from "@/lib/use-format";
import { BackupFilesView, BackupsRunbook } from "./backup-files";
import { ActionError } from "./lock";
import {
  ActionDialog,
  AgentNotice,
  ErrorExplanation,
  JobStartedNotice,
  Meter,
  OPS_KEY,
  RPO_SECONDS,
  useBytes,
  useDuration,
} from "./shared";

const STATUSES = ["valid", "unverified", "invalid", "failed", "incomplete"] as const;
type BackupState = (typeof STATUSES)[number];
const STATUS_VARIANT: Record<BackupState, BadgeProps["variant"]> = {
  valid: "success",
  unverified: "warning",
  invalid: "danger",
  failed: "danger",
  incomplete: "danger",
};

function isStatus(s: string | null | undefined): s is BackupState {
  return (STATUSES as readonly string[]).includes(s ?? "");
}

/** Backups (kurulum-yonetimi §7): the agent's list and actions, the read-only directory view and the runbook. */
export function SystemBackups({ institutionShortName }: { institutionShortName: string | null }) {
  const t = useTranslations("system.backups");
  const tc = useTranslations("system.common");
  const tf = useTranslations("backups");
  const qc = useQueryClient();
  const [run, setRun] = useState(false);
  const [verify, setVerify] = useState<AgentBackup | null>(null);
  const [restore, setRestore] = useState<AgentBackup | null>(null);
  const [started, setStarted] = useState<OpsJob | null>(null);
  const [requested, setRequested] = useState<OpsJob | null>(null);
  const backups = useQuery({ queryKey: [...OPS_KEY, "backups"], queryFn: opsApi.backups, refetchInterval: 60_000 });

  const done = async (job: OpsJob) => {
    setStarted(job);
    await qc.invalidateQueries({ queryKey: OPS_KEY });
  };

  return (
    <div className="flex flex-col gap-6">
      <div className="flex flex-wrap justify-end gap-2">
        <Button variant="secondary" size="sm" onClick={() => void backups.refetch()} loading={backups.isFetching}>
          <RefreshCw aria-hidden="true" />
          {tc("refresh")}
        </Button>
        {backups.data?.agentConfigured ? (
          <Button size="sm" onClick={() => setRun(true)}>
            <DatabaseBackup aria-hidden="true" />
            {t("runNow")}
          </Button>
        ) : null}
      </div>
      {started ? <JobStartedNotice job={started} onDismiss={() => setStarted(null)} /> : null}
      {requested ? <RestoreRequested job={requested} onDismiss={() => setRequested(null)} /> : null}

      {backups.isPending ? (
        <div className="flex flex-col gap-4" aria-busy="true">
          <Skeleton className="h-24 w-full" />
          <Skeleton className="h-48 w-full" />
        </div>
      ) : backups.isError ? (
        <ErrorExplanation error={backups.error} />
      ) : (
        <>
          <AgentNotice data={{ ...backups.data, agentConfigured: backups.data.agentConfigured ?? false }} />
          {backups.data.agentConfigured && backups.data.agent ? (
            <AgentBackupsCard s={backups.data} onVerify={setVerify} onRestore={setRestore} />
          ) : null}
          <section aria-labelledby="backup-files-title" className="flex flex-col gap-4">
            <div>
              <h2 id="backup-files-title" className="font-serif text-xl font-semibold">
                {t("filesTitle")}
              </h2>
              <p className="text-sm text-muted">{t("filesDescription")}</p>
            </div>
            {!backups.data.configured ? (
              <Callout variant="info" title={tf("notConfiguredTitle")}>
                {tf("notConfiguredBody")}
              </Callout>
            ) : (
              <BackupFilesView s={backups.data} />
            )}
          </section>
        </>
      )}
      <BackupsRunbook />

      <ActionDialog
        open={run}
        onOpenChange={setRun}
        title={t("runTitle")}
        description={t("runDescription")}
        reason="required"
        confirmLabel={t("runConfirm")}
        renderError={(e) => <ActionError error={e} />}
        onConfirm={async (reason) => done(await opsApi.runBackup(reason ?? ""))}
      />
      <ActionDialog
        open={verify !== null}
        onOpenChange={(o) => {
          if (!o) setVerify(null);
        }}
        title={t("verifyTitle", { backup: verify?.id ?? "" })}
        description={t("verifyDescription")}
        reason="optional"
        confirmLabel={t("verifyConfirm")}
        renderError={(e) => <ActionError error={e} />}
        onConfirm={async (reason) => {
          if (verify) await done(await opsApi.verifyBackup(verify.id, reason));
        }}
      />
      {restore ? (
        <RestoreDialog
          backup={restore}
          shortName={institutionShortName}
          onClose={() => setRestore(null)}
          onRequested={async (job) => {
            setRequested(job);
            await qc.invalidateQueries({ queryKey: OPS_KEY });
          }}
        />
      ) : null}
    </div>
  );
}

function AgentBackupsCard({
  s,
  onVerify,
  onRestore,
}: {
  s: BackupStatus;
  onVerify: (b: AgentBackup) => void;
  onRestore: (b: AgentBackup) => void;
}) {
  const t = useTranslations("system.backups");
  const to = useTranslations("system.overview");
  const instant = useInstant();
  const bytes = useBytes();
  const duration = useDuration();
  const agent = s.agent ?? {};
  const rows = agent.backups ?? [];
  const wal = agent.wal?.ageSeconds ?? null;
  const within = wal !== null && wal <= RPO_SECONDS;
  const rpoText =
    wal === null ? to("rpoUnknown") : within ? to("rpoWithin", { duration: duration(wal) }) : to("rpoOutside", { duration: duration(wal) });

  const columns: Column<AgentBackup>[] = [
    {
      id: "backup",
      header: t("colBackup"),
      sortValue: (b) => b.id,
      cell: (b) => (
        <div className="flex flex-col gap-0.5">
          <span className="font-medium">{b.createdAt ? instant(b.createdAt) : b.id}</span>
          <span className="flex flex-wrap items-center gap-2 font-mono text-xs text-muted">
            {b.id}
            {b.id === agent.latest ? <Badge variant="accent">{to("latestBackup")}</Badge> : null}
          </span>
        </div>
      ),
    },
    {
      id: "status",
      header: t("colStatus"),
      cell: (b) => (
        <div className="flex flex-col gap-1">
          {isStatus(b.status) ? (
            <Badge variant={STATUS_VARIANT[b.status]}>
              {b.status === "valid" ? <CheckCircle2 aria-hidden="true" /> : <CircleAlert aria-hidden="true" />}
              {t(`status.${b.status}`)}
            </Badge>
          ) : (
            <Badge variant="outline">{b.status ?? "–"}</Badge>
          )}
          {b.problems && b.problems.length > 0 ? (
            <span className="text-xs text-danger">{t("problems", { problems: b.problems.join(", ") })}</span>
          ) : null}
        </div>
      ),
    },
    {
      id: "size",
      header: t("colSize"),
      sortValue: (b) => b.sizeBytes ?? 0,
      className: "whitespace-nowrap",
      cell: (b) => bytes(b.sizeBytes),
      hideBelow: "sm",
    },
    {
      id: "encryption",
      header: t("colEncryption"),
      hideBelow: "md",
      cell: (b) =>
        b.encryption === "none" || !b.encryption ? (
          <span className="inline-flex items-center gap-1.5 text-muted">
            <Unlock className="size-4" aria-hidden="true" />
            {t("encryption.none")}
          </span>
        ) : (
          <span className="inline-flex items-center gap-1.5">
            <Lock className="size-4 text-success" aria-hidden="true" />
            {b.encryption === "age" ? t("encryption.age") : t("encryption.legacy")}
          </span>
        ),
    },
    {
      id: "manifest",
      header: t("colManifest"),
      hideBelow: "lg",
      cell: (b) =>
        b.manifest === "missing" ? (
          <span className="inline-flex items-center gap-1.5 text-danger">
            <CircleAlert className="size-4" aria-hidden="true" />
            {t("manifest.missing")}
          </span>
        ) : b.manifestAuthenticated ? (
          <span className="inline-flex items-center gap-1.5 text-success">
            <FileCheck2 className="size-4" aria-hidden="true" />
            {t("manifest.authenticated")}
          </span>
        ) : (
          <span className="inline-flex items-center gap-1.5 text-warning">
            <CircleAlert className="size-4" aria-hidden="true" />
            {t("manifest.present")}
          </span>
        ),
    },
    { id: "schema", header: t("colSchema"), hideBelow: "lg", cell: (b) => <span className="font-mono text-xs">{b.schemaVersion ?? "–"}</span> },
    { id: "verified", header: t("colVerified"), hideBelow: "lg", cell: (b) => (b.verifiedAt ? instant(b.verifiedAt) : "–") },
  ];

  return (
    <Card>
      <CardHeader>
        <CardTitle className="flex items-center gap-2">
          <ShieldCheck className="size-5 text-accent" aria-hidden="true" />
          {t("agentTitle")}
        </CardTitle>
        <CardDescription>{t("agentDescription")}</CardDescription>
      </CardHeader>
      <CardContent className="flex flex-col gap-4">
        <div className="flex flex-col gap-2 text-sm">
          <p className="font-medium">
            {t("walTitle")} · {to("rpoTarget", { minutes: RPO_SECONDS / 60 })}
          </p>
          <Meter
            label={to("rpoMeter")}
            value={wal ?? RPO_SECONDS}
            max={RPO_SECONDS}
            valueText={rpoText}
            tone={wal === null ? "neutral" : !within ? "danger" : wal > RPO_SECONDS * 0.66 ? "warning" : "success"}
          />
          <p className={wal === null ? "text-muted" : within ? "font-medium text-success" : "font-medium text-danger"}>{rpoText}</p>
          {agent.wal?.newest ? <p className="text-xs text-muted">{t("walNewest", { time: instant(agent.wal.newest) })}</p> : null}
        </div>
        <DataTable
          caption={t("caption")}
          columns={columns}
          rows={rows}
          getRowId={(b) => b.id}
          empty={<EmptyState icon={DatabaseBackup} title={t("emptyAgent")} description={t("emptyAgentBody")} className="py-8" />}
          rowActions={(b) => (
            <div className="flex justify-end gap-1.5">
              <Button variant="secondary" size="sm" aria-label={t("verifyLabel", { backup: b.id })} onClick={() => onVerify(b)}>
                <FileCheck2 aria-hidden="true" />
                <span className="hidden sm:inline">{t("verify")}</span>
              </Button>
              <Button variant="secondary" size="sm" aria-label={t("restoreLabel", { backup: b.id })} onClick={() => onRestore(b)}>
                <History aria-hidden="true" />
                <span className="hidden sm:inline">{t("restore")}</span>
              </Button>
            </div>
          )}
        />
        <details className="text-sm">
          <summary className="cursor-pointer font-medium">{t("legend")}</summary>
          <ul className="mt-2 flex flex-col gap-1">
            {STATUSES.map((st) => (
              <li key={st} className="flex flex-wrap items-center gap-2">
                <Badge variant={STATUS_VARIANT[st]}>{t(`status.${st}`)}</Badge>
                <span className="text-muted">{t(`statusHelp.${st}`)}</span>
              </li>
            ))}
          </ul>
        </details>
      </CardContent>
    </Card>
  );
}

/** Restore = four-eyes request (K30) with a typed confirmation ("GERİ YÜKLE <short name>"). */
function RestoreDialog({
  backup,
  shortName,
  onClose,
  onRequested,
}: {
  backup: AgentBackup;
  shortName: string | null;
  onClose: () => void;
  onRequested: (job: OpsJob) => Promise<void>;
}) {
  const t = useTranslations("system.restore");
  const locale = useLocale();
  const ids = { target: useId(), confirm: useId() };
  const [target, setTarget] = useState("");
  const [typed, setTyped] = useState("");
  const caps = useQuery({ queryKey: [...OPS_KEY, "capabilities"], queryFn: opsApi.capabilities, staleTime: 5 * 60_000 });
  const policy = useQuery({ queryKey: [...OPS_KEY, "policy"], queryFn: opsApi.policy });
  const op = caps.data?.operations.find((o) => o.type === "backup.restore");
  const phrase = [t("confirmWord"), shortName?.trim()].filter(Boolean).join(" ");
  const norm = (v: string) => v.trim().replace(/\s+/g, " ").toLocaleUpperCase(locale);
  const matches = norm(typed) === norm(phrase);
  const targetIso = target ? new Date(target) : null;
  const targetOk = !target || (targetIso !== null && !Number.isNaN(targetIso.getTime()));
  const zone = Intl.DateTimeFormat().resolvedOptions().timeZone;

  return (
    <ActionDialog
      open
      onOpenChange={(o) => {
        if (!o) onClose();
      }}
      size="lg"
      title={t("title")}
      description={t("description", { backup: backup.id })}
      reason="required"
      destructive
      confirmLabel={t("submit")}
      confirmDisabled={!matches || !targetOk}
      renderError={(e) => <ActionError error={e} />}
      onConfirm={async (reason) => {
        const params: Record<string, unknown> = { backup: backup.id };
        if (target && targetIso) params.targetTime = targetIso.toISOString();
        const job = await opsApi.requestApproval({ type: "backup.restore", params, reason: reason ?? "" });
        await onRequested(job);
      }}
    >
      {op && !op.implemented ? <Callout variant="warning">{t("notYet", { phase: op.phase })}</Callout> : null}
      {policy.data ? (
        <Callout variant={policy.data.fourEyes ? "info" : "warning"}>
          {policy.data.fourEyes ? t("fourEyesOn") : t("fourEyesOff")}
        </Callout>
      ) : null}
      <div className="flex flex-col gap-1.5">
        <Label htmlFor={ids.target}>{t("targetTime")}</Label>
        <Input
          id={ids.target}
          type="datetime-local"
          value={target}
          onChange={(e) => setTarget(e.target.value)}
          aria-invalid={!targetOk || undefined}
          aria-describedby={`${ids.target}-hint`}
        />
        <p id={`${ids.target}-hint`} className="text-xs text-muted">
          {targetOk ? t("targetTimeHint", { zone }) : t("targetInvalid")}
        </p>
      </div>
      <div className="flex flex-col gap-1.5">
        <Label htmlFor={ids.confirm} required>
          {t("confirmLabel", { phrase })}
        </Label>
        <Input
          id={ids.confirm}
          value={typed}
          autoComplete="off"
          spellCheck={false}
          onChange={(e) => setTyped(e.target.value)}
          aria-invalid={typed !== "" && !matches ? true : undefined}
          aria-describedby={`${ids.confirm}-hint`}
        />
        <p id={`${ids.confirm}-hint`} className={typed !== "" && !matches ? "text-xs font-medium text-danger" : "text-xs text-muted"}>
          {typed !== "" && !matches ? t("confirmMismatch") : t("confirmHint")}
        </p>
      </div>
    </ActionDialog>
  );
}

function RestoreRequested({ job, onDismiss }: { job: OpsJob; onDismiss: () => void }) {
  const t = useTranslations("system.restore");
  const instant = useInstant();
  if (job.state !== "PENDING_APPROVAL") return <JobStartedNotice job={job} onDismiss={onDismiss} />;
  return (
    <Callout
      variant="warning"
      title={t("pendingTitle")}
      action={
        <Button asChild size="sm" variant="secondary">
          <Link href="/panel/admin/system/approvals">{t("openApprovals")}</Link>
        </Button>
      }
    >
      {t("pendingBody", { expires: job.expiresAt ? instant(job.expiresAt) : "–" })}
    </Callout>
  );
}
