"use client";

import { useQuery, useQueryClient } from "@tanstack/react-query";
import {
  Bot,
  CircleAlert,
  Database,
  History,
  KeyRound,
  Mail,
  PlugZap,
  RefreshCw,
  RotateCw,
  ShieldCheck,
  type LucideIcon,
} from "lucide-react";
import { useLocale, useTranslations } from "next-intl";
import { useId, useState, type ReactNode } from "react";
import { Badge } from "@/components/ui/badge";
import { Button } from "@/components/ui/button";
import { Callout } from "@/components/ui/callout";
import { Card, CardContent, CardDescription, CardHeader, CardTitle } from "@/components/ui/card";
import { FormField } from "@/components/ui/form-field";
import { Input } from "@/components/ui/input";
import { Label } from "@/components/ui/label";
import { Skeleton } from "@/components/ui/skeleton";
import { Link } from "@/i18n/navigation";
import type { MailTestResult, MawTestResult } from "@/lib/api/config-types";
import { configApi, opsApi } from "@/lib/api/endpoints";
import {
  SECRET_KINDS,
  TERMINAL_JOB_STATES,
  type KekInfo,
  type OpsJob,
  type SecretItem,
  type SecretKind,
  type SecretsOverview,
} from "@/lib/api/system-types";
import { confirmationPhrase, matchConfirmation } from "@/lib/cert-secrets";
import { isEmailAddress } from "@/lib/config-settings";
import { useInstant } from "@/lib/use-format";
import { MailTestOutcome, MawTestOutcome, mailErrors, mailFormFrom, mailPayload, mawErrors, mawFormFrom, mawPayload } from "./config-app";
import { APP_SETTINGS_KEY } from "./config-shared";
import { ActionError } from "./lock";
import {
  ActionDialog,
  AgentNotice,
  ErrorExplanation,
  JobStartedNotice,
  JobStateBadge,
  OPS_KEY,
  useSecretLabel,
  useSecretPurposeLabel,
} from "./shared";
import { RollbackRequested } from "./update-rollback";

export const SECRETS_KEY = [...OPS_KEY, "secrets"] as const;

const ICONS: Record<SecretKind, LucideIcon> = { smtp: Mail, maw: PlugZap, db: Database, agent: Bot, kek: KeyRound };

const isKind = (k: string): k is SecretKind => (SECRET_KINDS as readonly string[]).includes(k);

/** A job of the item is queued/running (not merely awaiting approval). */
function isOpen(item: SecretItem): boolean {
  return !!item.openJob && !TERMINAL_JOB_STATES.includes(item.openJob.state) && item.openJob.state !== "PENDING_APPROVAL";
}

/**
 * Sırlar (kurulum-yonetimi §8, O6): when each secret was last rotated and by whom, open rotation jobs and pending
 * approvals, and the rotation itself — SMTP password and MAW key through the application settings (write-only),
 * the database password and the agent key as host-agent jobs, the key-encryption key (KEK) with four-eyes approval
 * and a typed confirmation. Values are never shown.
 */
export function SystemSecrets() {
  const t = useTranslations("system.secrets");
  const tc = useTranslations("system.common");
  const tu = useTranslations("ui");
  const qc = useQueryClient();
  const instant = useInstant();
  const secretLabel = useSecretLabel();
  const [started, setStarted] = useState<OpsJob | null>(null);
  const [requested, setRequested] = useState<OpsJob | null>(null);
  const [saved, setSaved] = useState<SecretKind | null>(null);
  const secrets = useQuery({
    queryKey: SECRETS_KEY,
    queryFn: opsApi.secrets,
    // A database password rotation restarts the API once: keep asking while a job is open.
    refetchInterval: (q) => {
      const items = q.state.data?.items ?? [];
      if (items.some(isOpen)) return 5_000;
      if (items.some((i) => i.pendingApproval || i.openJob)) return 30_000;
      return 60_000;
    },
  });
  const changed = async () => {
    await qc.invalidateQueries({ queryKey: OPS_KEY });
  };
  const d = secrets.data;
  const items = d ? [...d.items].sort((a, b) => SECRET_KINDS.indexOf(a.kind as SecretKind) - SECRET_KINDS.indexOf(b.kind as SecretKind)) : [];
  const anyOpen = items.some(isOpen);

  return (
    <div className="flex flex-col gap-6">
      <div className="flex flex-wrap items-center justify-between gap-3">
        <p className="text-sm text-muted" aria-live="polite">
          {secrets.dataUpdatedAt ? tc("updatedAt", { time: instant(secrets.dataUpdatedAt) }) : null}
        </p>
        <Button variant="secondary" size="sm" onClick={() => void secrets.refetch()} loading={secrets.isFetching}>
          <RefreshCw aria-hidden="true" />
          {tc("refresh")}
        </Button>
      </div>
      <Callout variant="info">{t("intro")}</Callout>
      {started ? <JobStartedNotice job={started} onDismiss={() => setStarted(null)} /> : null}
      {requested ? <RollbackRequested job={requested} onDismiss={() => setRequested(null)} /> : null}
      {saved ? (
        <Callout
          variant="success"
          title={t("savedTitle", { secret: secretLabel(saved) })}
          action={
            <Button size="sm" variant="ghost" onClick={() => setSaved(null)}>
              {tu("close")}
            </Button>
          }
        >
          {t("savedBody")}
        </Callout>
      ) : null}

      {secrets.isPending ? (
        <div className="grid gap-4 lg:grid-cols-2" aria-busy="true">
          <Skeleton className="h-56" />
          <Skeleton className="h-56" />
        </div>
      ) : !d ? (
        <ErrorExplanation error={secrets.error} />
      ) : (
        <>
          {secrets.isRefetchError ? (
            anyOpen ? (
              <Callout variant="info" title={t("unavailableTitle")}>
                {t("unavailableBody")}
              </Callout>
            ) : (
              <ErrorExplanation error={secrets.error} variant="warning" />
            )
          ) : null}
          <AgentNotice data={d} />
          <div className="grid items-start gap-4 lg:grid-cols-2">
            {items.map((item) => (
              <SecretCard
                key={item.kind}
                item={item}
                data={d}
                onStarted={async (job) => {
                  setStarted(job);
                  await changed();
                }}
                onRequested={async (job) => {
                  setRequested(job);
                  await changed();
                }}
                onSaved={async (kind) => {
                  setSaved(kind);
                  await changed();
                }}
              />
            ))}
          </div>
          {d.kek ? <KekCard kek={d.kek} /> : null}
        </>
      )}
    </div>
  );
}

/* ---------- one secret ---------- */

function SecretCard({
  item,
  data,
  onStarted,
  onRequested,
  onSaved,
}: {
  item: SecretItem;
  data: SecretsOverview;
  onStarted: (job: OpsJob) => Promise<void>;
  onRequested: (job: OpsJob) => Promise<void>;
  onSaved: (kind: SecretKind) => Promise<void>;
}) {
  const t = useTranslations("system.secrets");
  const tc = useTranslations("system.common");
  const tr = useTranslations("system.restore");
  const instant = useInstant();
  const secretLabel = useSecretLabel();
  const [open, setOpen] = useState(false);
  const kind = item.kind;
  const known = isKind(kind);
  const Icon = known ? ICONS[kind] : KeyRound;
  const openJob = item.openJob && !TERMINAL_JOB_STATES.includes(item.openJob.state) ? item.openJob : null;
  const pending = item.pendingApproval ?? null;
  const viaJob = item.method === "job";
  const blockedReason = !known
    ? null
    : pending || openJob?.state === "PENDING_APPROVAL"
      ? t("blocked.pending")
      : openJob
        ? t("blocked.open")
        : viaJob && !data.agentConfigured
          ? t("blocked.agent")
          : null;
  const last = item.lastJob ?? null;

  const rows: [string, ReactNode][] = [
    [
      t("lastRotated"),
      item.lastRotatedAt ? (
        <span key="lr">
          {instant(item.lastRotatedAt)}
          {item.lastRotatedByName ? <span className="text-muted"> · {t("by", { name: item.lastRotatedByName })}</span> : null}
        </span>
      ) : (
        <span key="lr" className="text-muted">
          {t("neverRotated")}
        </span>
      ),
    ],
    [t("method"), viaJob ? t("methods.job") : item.method === "settings" ? t("methods.settings") : item.method],
  ];
  if (item.keyId) rows.push([t("keyId"), <code key="kid" className="font-mono text-xs break-all">{item.keyId}</code>]);
  if (last) {
    rows.push([
      t("lastJob"),
      <span key="lj" className="inline-flex flex-wrap items-center gap-2">
        <JobStateBadge state={last.state} />
        {last.finishedAt ? <span className="text-muted">{instant(last.finishedAt)}</span> : null}
        {last.errorCode ? <code className="font-mono text-xs text-muted">{last.errorCode}</code> : null}
        <Link href={`/panel/admin/system/jobs/${last.id}`} className="text-accent underline-offset-4 hover:underline">
          {tc("viewJob")}
        </Link>
      </span>,
    ]);
  }

  return (
    <Card>
      <CardHeader>
        <CardTitle className="flex flex-wrap items-center gap-2">
          <Icon className="size-5 text-accent" aria-hidden="true" />
          {secretLabel(kind)}
          {item.configured ? <Badge variant="success">{t("configured")}</Badge> : <Badge variant="outline">{t("notConfigured")}</Badge>}
          {item.fourEyes ? <Badge variant="warning">{t("fourEyes")}</Badge> : null}
        </CardTitle>
        {known ? <CardDescription>{t(`kinds.${kind}.description`)}</CardDescription> : null}
      </CardHeader>
      <CardContent className="flex flex-col gap-4 text-sm">
        <dl className="grid gap-x-4 gap-y-1.5 sm:grid-cols-[minmax(8rem,auto)_1fr]">
          {rows.map(([k, v]) => (
            <div key={k} className="contents">
              <dt className="text-muted">{k}</dt>
              <dd className="min-w-0 break-words">{v}</dd>
            </div>
          ))}
        </dl>
        {pending ? (
          <Callout
            variant="warning"
            title={tr("pendingTitle")}
            action={
              <Button asChild size="sm" variant="secondary">
                <Link href="/panel/admin/system/approvals">{tr("openApprovals")}</Link>
              </Button>
            }
          >
            {t("pendingBody", {
              name: pending.requestedByName ?? "–",
              time: pending.requestedAt ? instant(pending.requestedAt) : "–",
              expires: pending.expiresAt ? instant(pending.expiresAt) : "–",
            })}
          </Callout>
        ) : openJob ? (
          <Callout
            variant={openJob.state === "RUNNING" ? "accent" : "info"}
            title={t("openTitle")}
            action={
              <Button asChild size="sm" variant="secondary">
                <Link href={`/panel/admin/system/jobs/${openJob.id}`}>{tc("viewJob")}</Link>
              </Button>
            }
          >
            <span className="inline-flex flex-wrap items-center gap-2">
              <JobStateBadge state={openJob.state} />
              {openJob.requestedAt ? t("openSince", { time: instant(openJob.requestedAt) }) : null}
            </span>
            {kind === "db" ? <p className="mt-1">{t("rotate.db.during")}</p> : null}
          </Callout>
        ) : null}
        {known ? (
          <div className="flex flex-col items-start gap-2">
            <Button
              variant={kind === "kek" || kind === "db" ? "danger" : "secondary"}
              size="sm"
              disabled={blockedReason !== null}
              aria-describedby={blockedReason ? `secret-${kind}-blocked` : undefined}
              onClick={() => setOpen(true)}
            >
              <RotateCw aria-hidden="true" />
              {t(`kinds.${kind}.action`)}
            </Button>
            {blockedReason ? (
              <p id={`secret-${kind}-blocked`} className="inline-flex items-start gap-1.5 text-xs text-muted">
                <CircleAlert className="mt-0.5 size-3.5 shrink-0" aria-hidden="true" />
                {blockedReason}
              </p>
            ) : null}
          </div>
        ) : null}
      </CardContent>
      {open && (kind === "smtp" || kind === "maw") ? (
        <SettingsSecretDialog kind={kind} onClose={() => setOpen(false)} onSaved={onSaved} />
      ) : null}
      {open && (kind === "db" || kind === "agent") ? <JobSecretDialog kind={kind} onClose={() => setOpen(false)} onStarted={onStarted} /> : null}
      {open && kind === "kek" ? <KekDialog data={data} onClose={() => setOpen(false)} onRequested={onRequested} /> : null}
    </Card>
  );
}

/* ---------- SMTP password, MAW key: the application settings save (write-only) ---------- */

function SettingsSecretDialog({
  kind,
  onClose,
  onSaved,
}: {
  kind: "smtp" | "maw";
  onClose: () => void;
  onSaved: (kind: SecretKind) => Promise<void>;
}) {
  const t = useTranslations("system.secrets");
  const tm = useTranslations("system.config.app");
  const qc = useQueryClient();
  const app = useQuery({ queryKey: APP_SETTINGS_KEY, queryFn: configApi.app });
  const [value, setValue] = useState("");
  const [to, setTo] = useState("");
  const [testing, setTesting] = useState(false);
  const [mailTest, setMailTest] = useState<MailTestResult | null>(null);
  const [mawTest, setMawTest] = useState<MawTestResult | null>(null);
  const [testError, setTestError] = useState<unknown>(null);

  const mailForm = app.data ? { ...mailFormFrom(app.data.mail), password: value } : null;
  const mawForm = app.data ? { ...mawFormFrom(app.data.maw), apiKey: value } : null;
  const incomplete =
    kind === "smtp" ? !mailForm || Object.keys(mailErrors(mailForm)).length > 0 : !mawForm || Object.keys(mawErrors(mawForm)).length > 0;
  const empty = value.trim() === "";
  const toInvalid = to.trim() !== "" && !isEmailAddress(to.trim());

  const runTest = async () => {
    if (empty || incomplete) return;
    setTesting(true);
    setMailTest(null);
    setMawTest(null);
    setTestError(null);
    try {
      if (kind === "smtp" && mailForm) setMailTest(await configApi.testMail(to.trim(), mailPayload(mailForm)));
      else if (mawForm) setMawTest(await configApi.testMaw(mawPayload(mawForm)));
    } catch (e) {
      setTestError(e);
    } finally {
      setTesting(false);
    }
  };

  return (
    <ActionDialog
      open
      onOpenChange={(o) => {
        if (!o) onClose();
      }}
      size="lg"
      title={t(`kinds.${kind}.dialogTitle`)}
      description={t(`rotate.${kind}.description`)}
      reason="required"
      confirmLabel={t("rotate.save")}
      confirmDisabled={empty || incomplete || app.isPending}
      renderError={(e) => <ActionError error={e} />}
      onConfirm={async (reason) => {
        if (kind === "smtp" && mailForm) await configApi.saveMail({ ...mailPayload(mailForm), reason });
        else if (kind === "maw" && mawForm) await configApi.saveMaw({ ...mawPayload(mawForm), reason });
        setValue("");
        await qc.invalidateQueries({ queryKey: APP_SETTINGS_KEY });
        await onSaved(kind);
      }}
    >
      <ul className="flex list-disc flex-col gap-1 ps-5 text-sm text-muted">
        <li>{t("rotate.writeOnly")}</li>
        <li>{t(`rotate.${kind}.effect`)}</li>
      </ul>
      {app.isError ? <ErrorExplanation error={app.error} variant="warning" /> : null}
      {app.data && incomplete ? (
        <Callout variant="warning">
          {t(`rotate.${kind}.incomplete`)}{" "}
          <Link href="/panel/admin/system/config" className="font-medium text-accent underline-offset-4 hover:underline">
            {t("configLink")}
          </Link>
        </Callout>
      ) : null}
      {app.data && kind === "smtp" ? (
        <p className="text-xs text-muted">
          {t("rotate.smtp.current", { host: app.data.mail.host ?? "–", username: app.data.mail.username || "–" })}
        </p>
      ) : null}
      {app.data && kind === "maw" ? <p className="text-xs text-muted">{t("rotate.maw.current", { url: app.data.maw.baseUrl ?? "–" })}</p> : null}
      <FormField label={kind === "smtp" ? t("rotate.smtp.newValue") : t("rotate.maw.newValue")} hint={t("rotate.newValueHint")} required>
        {(field) => (
          <Input
            {...field}
            type="password"
            value={value}
            autoComplete="new-password"
            spellCheck={false}
            onChange={(e) => {
              setValue(e.target.value);
              setMailTest(null);
              setMawTest(null);
            }}
          />
        )}
      </FormField>
      <section aria-label={t("rotate.testTitle")} className="flex flex-col gap-2 rounded-md border border-border p-3">
        <p className="text-sm font-medium">{t("rotate.testTitle")}</p>
        <p className="text-xs text-muted">{t("rotate.testHint")}</p>
        {kind === "smtp" ? (
          <FormField label={tm("mail.testTo")} error={toInvalid ? tm("emailInvalid") : undefined}>
            {(field) => <Input {...field} type="email" value={to} autoComplete="email" onChange={(e) => setTo(e.target.value)} />}
          </FormField>
        ) : null}
        <div>
          <Button
            type="button"
            variant="secondary"
            size="sm"
            loading={testing}
            disabled={empty || incomplete || (kind === "smtp" && (to.trim() === "" || toInvalid))}
            onClick={() => void runTest()}
          >
            {kind === "smtp" ? tm("mail.test") : tm("maw.test")}
          </Button>
        </div>
        {mailTest ? <MailTestOutcome result={mailTest} /> : null}
        {mawTest ? <MawTestOutcome result={mawTest} /> : null}
        {testError ? <ErrorExplanation error={testError} variant="warning" /> : null}
      </section>
    </ActionDialog>
  );
}

/* ---------- database password, agent key: host-agent jobs ---------- */

function JobSecretDialog({
  kind,
  onClose,
  onStarted,
}: {
  kind: "db" | "agent";
  onClose: () => void;
  onStarted: (job: OpsJob) => Promise<void>;
}) {
  const t = useTranslations("system.secrets");
  const id = useId();
  return (
    <ActionDialog
      open
      onOpenChange={(o) => {
        if (!o) onClose();
      }}
      size="lg"
      title={t(`kinds.${kind}.dialogTitle`)}
      description={t(`rotate.${kind}.description`)}
      reason="required"
      destructive={kind === "db"}
      confirmLabel={t("rotate.start")}
      renderError={(e) => <ActionError error={e} />}
      onConfirm={async (reason) => {
        const job = await opsApi.rotateSecret(kind, reason ?? "");
        await onStarted(job);
      }}
    >
      <section aria-labelledby={`${id}-flow`} className="rounded-md border border-border bg-surface-2 p-3 text-sm">
        <h3 id={`${id}-flow`} className="mb-1.5 font-medium">
          {t("rotate.flowTitle")}
        </h3>
        <ul className="flex list-disc flex-col gap-1 ps-5 text-muted">
          {kind === "db" ? (
            <>
              <li>{t("rotate.db.flowNew")}</li>
              <li>{t("rotate.db.flowRestart")}</li>
              <li>{t("rotate.db.flowRevert")}</li>
              <li>{t("rotate.db.flowOld")}</li>
            </>
          ) : (
            <>
              <li>{t("rotate.agent.flowNew")}</li>
              <li>{t("rotate.agent.flowOverlap")}</li>
              <li>{t("rotate.agent.flowRetire")}</li>
            </>
          )}
        </ul>
      </section>
      {kind === "db" ? <Callout variant="warning">{t("rotate.db.during")}</Callout> : null}
    </ActionDialog>
  );
}

/* ---------- KEK: four-eyes, typed confirmation ---------- */

function KekDialog({
  data,
  onClose,
  onRequested,
}: {
  data: SecretsOverview;
  onClose: () => void;
  onRequested: (job: OpsJob) => Promise<void>;
}) {
  const t = useTranslations("system.secrets");
  const tr = useTranslations("system.restore");
  const locale = useLocale();
  const id = useId();
  const [typed, setTyped] = useState("");
  const words = data.confirmation?.kek ?? [];
  const shortName = data.institutionShortName;
  const phrase = confirmationPhrase(words, locale, shortName);
  const matched = matchConfirmation(typed, words, shortName, locale);
  const fourEyes = data.policy?.fourEyes ?? true;
  const graceDays = data.kek?.macGraceDays ?? 90;
  return (
    <ActionDialog
      open
      onOpenChange={(o) => {
        if (!o) onClose();
      }}
      size="lg"
      title={t("kinds.kek.dialogTitle")}
      description={t("rotate.kek.description")}
      reason="required"
      destructive
      confirmLabel={fourEyes ? t("rotate.kek.submit") : t("rotate.start")}
      confirmDisabled={matched === null || phrase === ""}
      renderError={(e) => <ActionError error={e} />}
      onConfirm={async (reason) => {
        const job = await opsApi.requestApproval({
          type: "secret.rotate",
          params: { secret: "kek" },
          reason: reason ?? "",
          // The canonical phrase the typed text matched (case and blanks normalised); the API compares it again.
          confirmation: matched ?? typed,
        });
        await onRequested(job);
      }}
    >
      <Callout variant={fourEyes ? "info" : "warning"}>{fourEyes ? tr("fourEyesOn") : tr("fourEyesOff")}</Callout>
      <section aria-labelledby={`${id}-flow`} className="rounded-md border border-border bg-surface-2 p-3 text-sm">
        <h3 id={`${id}-flow`} className="mb-1.5 font-medium">
          {t("rotate.flowTitle")}
        </h3>
        <ul className="flex list-disc flex-col gap-1 ps-5 text-muted">
          <li>{t("rotate.kek.flowBackup")}</li>
          <li>{t("rotate.kek.flowReseal")}</li>
          <li>{t("rotate.kek.flowErased")}</li>
          <li>{t("rotate.kek.flowHistory")}</li>
          <li>{t("rotate.kek.flowLinks", { days: graceDays })}</li>
          <li>{t("rotate.kek.flowApproval")}</li>
        </ul>
      </section>
      <div className="flex flex-col gap-1.5">
        <Label htmlFor={`${id}-confirm`} required>
          {tr("confirmLabel", { phrase: phrase || "–" })}
        </Label>
        <Input
          id={`${id}-confirm`}
          value={typed}
          autoComplete="off"
          spellCheck={false}
          onChange={(e) => setTyped(e.target.value)}
          aria-invalid={typed !== "" && matched === null ? true : undefined}
          aria-describedby={`${id}-confirm-hint`}
        />
        <p id={`${id}-confirm-hint`} className={typed !== "" && matched === null ? "text-xs font-medium text-danger" : "text-xs text-muted"}>
          {typed !== "" && matched === null ? tr("confirmMismatch") : t("rotate.kek.confirmHint")}
        </p>
      </div>
    </ActionDialog>
  );
}

/* ---------- KEK details ---------- */

function KekCard({ kek }: { kek: KekInfo }) {
  const t = useTranslations("system.secrets.kek");
  const instant = useInstant();
  const purpose = useSecretPurposeLabel();
  const retired = kek.retired ?? [];
  const values = kek.values ?? [];
  const resealing = !!kek.sealingKid && !!kek.currentKid && kek.sealingKid !== kek.currentKid;
  const rows: [string, ReactNode][] = [
    [t("currentKid"), <code key="c" className="font-mono text-xs">{kek.currentKid ?? "–"}</code>],
    [t("sealingKid"), <code key="s" className="font-mono text-xs">{kek.sealingKid ?? "–"}</code>],
    [t("nextKid"), kek.nextKid ? <code key="n" className="font-mono text-xs">{kek.nextKid}</code> : t("noNextKid")],
    [t("macGrace"), kek.macGraceDays !== null ? t("macGraceValue", { days: kek.macGraceDays }) : "–"],
  ];
  return (
    <Card>
      <CardHeader>
        <CardTitle className="flex items-center gap-2">
          <ShieldCheck className="size-5 text-accent" aria-hidden="true" />
          {t("title")}
        </CardTitle>
        <CardDescription>{t("description")}</CardDescription>
      </CardHeader>
      <CardContent className="flex flex-col gap-5 text-sm">
        <dl className="grid gap-x-4 gap-y-1.5 sm:grid-cols-[minmax(10rem,auto)_1fr]">
          {rows.map(([k, v]) => (
            <div key={k} className="contents">
              <dt className="text-muted">{k}</dt>
              <dd className="min-w-0 break-words">{v}</dd>
            </div>
          ))}
        </dl>
        {resealing ? <Callout variant="accent">{t("resealing")}</Callout> : null}

        <section aria-labelledby="kek-values" className="flex flex-col gap-2">
          <h3 id="kek-values" className="font-semibold">
            {t("valuesTitle")}
          </h3>
          {values.length === 0 ? (
            <p className="text-muted">{t("valuesNone")}</p>
          ) : (
            <div className="overflow-x-auto">
              <table className="w-full min-w-[34rem] text-sm">
                <caption className="sr-only">{t("valuesTitle")}</caption>
                <thead>
                  <tr className="border-b border-border text-xs text-muted">
                    <th scope="col" className="py-1.5 pe-3 text-start font-medium">
                      {t("colPurpose")}
                    </th>
                    <th scope="col" className="py-1.5 pe-3 text-end font-medium">
                      {t("colTotal")}
                    </th>
                    <th scope="col" className="py-1.5 pe-3 text-end font-medium">
                      {t("colCurrent")}
                    </th>
                    <th scope="col" className="py-1.5 pe-3 text-end font-medium">
                      {t("colOther")}
                    </th>
                    <th scope="col" className="py-1.5 text-end font-medium">
                      {t("colShredded")}
                    </th>
                  </tr>
                </thead>
                <tbody>
                  {values.map((v) => (
                    <tr key={v.purpose} className="border-b border-border last:border-0">
                      <th scope="row" className="py-1.5 pe-3 text-start font-normal">
                        {purpose(v.purpose)}
                      </th>
                      <td className="py-1.5 pe-3 text-end tabular-nums">{v.total}</td>
                      <td className="py-1.5 pe-3 text-end tabular-nums">{v.current}</td>
                      <td className={v.other > 0 ? "py-1.5 pe-3 text-end font-medium text-warning tabular-nums" : "py-1.5 pe-3 text-end tabular-nums"}>
                        {v.other}
                      </td>
                      <td className="py-1.5 text-end tabular-nums">{v.shredded}</td>
                    </tr>
                  ))}
                </tbody>
              </table>
            </div>
          )}
          <p className="text-xs text-muted">{t("valuesHint")}</p>
        </section>

        <section aria-labelledby="kek-retired" className="flex flex-col gap-2">
          <h3 id="kek-retired" className="flex items-center gap-2 font-semibold">
            <History className="size-4 text-muted" aria-hidden="true" />
            {t("retiredTitle")}
          </h3>
          {retired.length === 0 ? (
            <p className="text-muted">{t("retiredNone")}</p>
          ) : (
            <ul className="flex flex-col gap-1">
              {retired.map((r) => (
                <li key={r.kid} className="flex flex-wrap items-center gap-2">
                  <code className="font-mono text-xs">{r.kid}</code>
                  {r.retiredAt ? <span className="text-muted">{t("retiredAt", { time: instant(r.retiredAt) })}</span> : null}
                </li>
              ))}
            </ul>
          )}
          <p className="text-xs text-muted">{t("retiredHint")}</p>
        </section>
      </CardContent>
    </Card>
  );
}
