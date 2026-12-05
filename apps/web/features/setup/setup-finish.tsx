"use client";

import { useQuery } from "@tanstack/react-query";
import { CheckCircle2, CircleDashed, Copy, DatabaseBackup, Library, ListChecks, ShieldAlert, XCircle } from "lucide-react";
import { useLocale, useTranslations } from "next-intl";
import { useState, type ReactNode } from "react";
import { Badge } from "@/components/ui/badge";
import { Button } from "@/components/ui/button";
import { Callout } from "@/components/ui/callout";
import { CardContent } from "@/components/ui/card";
import { toast } from "@/components/ui/toast";
import { JobStateBadge } from "@/features/system/shared";
import { refreshPublicConfig } from "@/lib/actions";
import type { SetupCheck } from "@/lib/api/config-types";
import { setupApi } from "@/lib/api/endpoints";
import { TERMINAL_JOB_STATES } from "@/lib/api/system-types";
import type { SetupResult } from "@/lib/api/types";
import { useProblemMessage } from "@/lib/use-messages";
import { StepFooter, useSetupJob } from "./setup-steps";

/* ---------- 7: catalogue report ---------- */

export function CatalogueStep({ result, next }: { result: SetupResult; next: () => void }) {
  const t = useTranslations("setup");
  const tp = useTranslations("problem");
  const { catalogue } = result;
  return (
    <>
      <CardContent className="flex flex-col gap-6">
        <div className="flex items-center gap-3 rounded-md border border-success/30 bg-success-soft px-4 py-3">
          <CheckCircle2 className="size-5 shrink-0 text-success" aria-hidden="true" />
          <div>
            <p className="font-semibold">{t("doneTitle")}</p>
            <p className="text-sm text-muted">{t("doneBody")}</p>
          </div>
        </div>
        <section aria-labelledby="setup-catalogue" className="flex flex-col gap-2 rounded-md border border-border p-4">
          <h3 id="setup-catalogue" className="flex items-center gap-2 text-sm font-semibold">
            <Library className="size-4 text-muted" aria-hidden="true" />
            {t("catalogueTitle")}
          </h3>
          {!catalogue ? (
            <p className="text-sm text-muted">{t("catalogueMissing")}</p>
          ) : catalogue.error ? (
            <Callout variant="warning">
              <p>{tp("catalogue_install_failed")}</p>
              <p>{t("catalogueError")}</p>
            </Callout>
          ) : (
            <>
              <p className="text-sm text-muted">{t("catalogueRegion", { region: catalogue.region })}</p>
              <p className="text-sm">{t("catalogueSummary", { installed: catalogue.installed, skipped: catalogue.skipped })}</p>
              {catalogue.failed.length > 0 ? (
                <Callout variant="warning">
                  <p className="break-words">{t("catalogueFailed", { codes: catalogue.failed.join(", ") })}</p>
                </Callout>
              ) : null}
            </>
          )}
        </section>
      </CardContent>
      <StepFooter back={<span />}>
        <Button type="button" onClick={next}>
          {t("summary.continue")}
        </Button>
      </StepFooter>
    </>
  );
}

/* ---------- 8: summary, first backup, MFA enrolment token, sign-in ---------- */

const CHECK_ORDER = ["dns", "tls", "smtp", "maw", "offsite"];

export function SummaryStep({ result }: { result: SetupResult }) {
  const t = useTranslations("setup");
  const locale = useLocale();
  const problem = useProblemMessage();
  const ticket = result.finishTicket ?? null;
  const summary = useQuery({
    queryKey: ["setup", "summary", ticket],
    queryFn: () => setupApi.summary(ticket as string),
    enabled: ticket !== null,
    retry: false,
    refetchInterval: (q) => {
      const d = q.state.data;
      const open = (s: string | undefined) => s !== undefined && !TERMINAL_JOB_STATES.includes(s);
      return d && (open(d.configJob?.state) || open(d.firstBackup?.state)) ? 5_000 : false;
    },
  });
  const [backupJob, setBackupJob] = useState<string | null>(null);
  const [starting, setStarting] = useState(false);
  const [backupError, setBackupError] = useState<string | null>(null);
  const firstBackupId = backupJob ?? summary.data?.firstBackup?.jobId ?? null;
  const backup = useSetupJob(ticket && firstBackupId ? { ticket } : null, firstBackupId);
  const backupState = backup.data?.state ?? summary.data?.firstBackup?.state ?? (firstBackupId ? "QUEUED" : null);
  const [leaving, setLeaving] = useState(false);

  const checks: Record<string, SetupCheck> = { ...(result.checks ?? {}), ...(summary.data?.checks ?? {}) };
  const names = [...CHECK_ORDER, ...Object.keys(checks).filter((n) => !CHECK_ORDER.includes(n))];
  const siteUrl = summary.data?.siteUrl ?? result.siteUrl ?? null;
  const configJob = summary.data?.configJob ?? (result.configJobId ? { jobId: result.configJobId, state: "QUEUED" } : null);

  const startBackup = async () => {
    if (!ticket) return;
    setStarting(true);
    setBackupError(null);
    try {
      setBackupJob((await setupApi.firstBackup(ticket)).jobId);
    } catch (e) {
      setBackupError(problem(e));
      void summary.refetch();
    } finally {
      setStarting(false);
    }
  };

  /** Refreshes the cached public configuration (setup gate), then loads the sign-in page in full. */
  const toLogin = async () => {
    setLeaving(true);
    await refreshPublicConfig().catch(() => undefined);
    // A full page load on purpose (as in session-expiry.ts): the refreshed route of this page redirects away.
    const target = new URL(`/${locale}/auth/login`, window.location.origin);
    target.searchParams.set("returnTo", "/panel/account/security");
    window.location.assign(target.href);
  };

  return (
    <CardContent className="flex flex-col gap-6">
      <section aria-labelledby="setup-checklist" className="flex flex-col gap-3 rounded-md border border-border p-4">
        <h3 id="setup-checklist" className="flex items-center gap-2 text-sm font-semibold">
          <ListChecks className="size-4 text-muted" aria-hidden="true" />
          {t("summary.checklistTitle")}
        </h3>
        {siteUrl ? <p className="text-sm break-all">{t("summary.siteUrl", { url: siteUrl })}</p> : null}
        <ul className="flex flex-col divide-y divide-border">
          {names.map((n) => (
            <ChecklistRow key={n} name={n} check={checks[n] ?? null} />
          ))}
          {configJob ? (
            <li className="flex flex-wrap items-center justify-between gap-2 py-2 text-sm">
              <span>{t("summary.configJob")}</span>
              <JobStateBadge state={configJob.state} />
            </li>
          ) : null}
        </ul>
        {summary.isError || ticket === null ? <Callout variant="warning">{t("summary.unavailable")}</Callout> : null}
      </section>

      <section aria-labelledby="setup-first-backup" className="flex flex-col gap-3 rounded-md border border-border p-4">
        <h3 id="setup-first-backup" className="flex items-center gap-2 text-sm font-semibold">
          <DatabaseBackup className="size-4 text-muted" aria-hidden="true" />
          {t("summary.firstBackupTitle")}
        </h3>
        <p className="text-sm text-muted">{t("summary.firstBackupBody")}</p>
        {backupState ? (
          <div role="status" className="flex flex-wrap items-center gap-2 text-sm">
            <JobStateBadge state={backupState} />
            {backupState === "SUCCEEDED" ? <span className="text-success">{t("summary.firstBackupDone")}</span> : null}
            {!TERMINAL_JOB_STATES.includes(backupState) ? <span className="text-muted">{t("summary.firstBackupRunning")}</span> : null}
          </div>
        ) : (
          <div>
            <Button type="button" variant="secondary" loading={starting} disabled={ticket === null} onClick={() => void startBackup()}>
              {t("summary.firstBackupRun")}
            </Button>
          </div>
        )}
        {backupState && TERMINAL_JOB_STATES.includes(backupState) && backupState !== "SUCCEEDED" ? (
          <Callout variant="warning">{t("summary.firstBackupFailed")}</Callout>
        ) : null}
        {backupError ? <Callout variant="warning">{backupError}</Callout> : null}
      </section>

      <EnrolmentToken token={result.adminMfaEnrolmentToken} />

      <section aria-labelledby="setup-next" className="flex flex-col gap-2">
        <h3 id="setup-next" className="text-sm font-semibold">
          {t("nextStepsTitle")}
        </h3>
        <ol className="list-decimal space-y-1 ps-5 text-sm leading-6">
          <li>{t("nextStep1")}</li>
          <li>{t("nextStep2")}</li>
          <li>{t("nextStep3")}</li>
        </ol>
      </section>

      <div className="flex justify-center">
        <Button size="lg" onClick={toLogin} loading={leaving}>
          {t("goToMfaSetup")}
        </Button>
      </div>
    </CardContent>
  );
}

function ChecklistRow({ name, check }: { name: string; check: SetupCheck | null }) {
  const t = useTranslations("setup.summary");
  const label = CHECK_ORDER.includes(name) ? t(`checks.${name as "dns"}`) : name;
  let badge: ReactNode;
  if (!check) {
    badge = (
      <Badge variant="outline">
        <CircleDashed aria-hidden="true" />
        {t("states.notRun")}
      </Badge>
    );
  } else if (check.skipped) {
    badge = (
      <Badge variant="outline">
        <CircleDashed aria-hidden="true" />
        {t("states.skipped")}
      </Badge>
    );
  } else if (check.ok) {
    badge = (
      <Badge variant="success">
        <CheckCircle2 aria-hidden="true" />
        {t("states.ok")}
      </Badge>
    );
  } else {
    badge = (
      <Badge variant="danger">
        <XCircle aria-hidden="true" />
        {t("states.failed")}
      </Badge>
    );
  }
  return (
    <li className="flex flex-col gap-1 py-2 text-sm">
      <div className="flex flex-wrap items-center justify-between gap-2">
        <span>{label}</span>
        {badge}
      </div>
      {check && !check.ok && !check.skipped && check.detail ? <span className="font-mono text-xs break-all text-muted">{check.detail}</span> : null}
    </li>
  );
}

/** The first administrator's one-time MFA enrolment token (memory only; shown once). */
function EnrolmentToken({ token }: { token: string | null }) {
  const t = useTranslations("setup");
  const tc = useTranslations("common");
  const copy = async () => {
    if (!token) return;
    try {
      await navigator.clipboard.writeText(token);
      toast.success(tc("copied"));
    } catch {
      // Clipboard unavailable: the token stays visible and selectable.
    }
  };
  return (
    <section aria-labelledby="setup-enrolment" className="flex flex-col gap-3 rounded-md border border-warning/40 bg-warning-soft p-4">
      <h3 id="setup-enrolment" className="flex items-center gap-2 text-sm font-semibold">
        <ShieldAlert className="size-4 text-warning" aria-hidden="true" />
        {t("enrolmentTitle")}
      </h3>
      {token ? (
        <>
          <p className="text-sm leading-6">{t("enrolmentWarning")}</p>
          <div className="flex flex-col gap-1.5">
            <p id="setup-enrolment-label" className="text-xs font-medium text-muted">
              {t("enrolmentLabel")}
            </p>
            <div className="flex items-center gap-2">
              <code
                aria-labelledby="setup-enrolment-label"
                className="min-w-0 flex-1 rounded-md border border-border bg-surface px-3 py-2 font-mono text-sm break-all select-all"
              >
                {token}
              </code>
              <Button variant="secondary" size="icon" onClick={copy} aria-label={t("copyToken")}>
                <Copy aria-hidden="true" />
              </Button>
            </div>
          </div>
        </>
      ) : (
        <p className="text-sm leading-6">{t("enrolmentMissing")}</p>
      )}
    </section>
  );
}
