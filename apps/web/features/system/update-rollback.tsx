"use client";

import { useQuery } from "@tanstack/react-query";
import { CircleAlert, History } from "lucide-react";
import { useLocale, useTranslations } from "next-intl";
import { useId, useState } from "react";
import { Button } from "@/components/ui/button";
import { Callout } from "@/components/ui/callout";
import { Card, CardContent, CardDescription, CardHeader, CardTitle } from "@/components/ui/card";
import { Input } from "@/components/ui/input";
import { Label } from "@/components/ui/label";
import { Link } from "@/i18n/navigation";
import { opsApi } from "@/lib/api/endpoints";
import { ROLLBACK_REASONS, type AgentUpdates, type OpsJob, type UpdatesOverview } from "@/lib/api/system-types";
import { useInstant } from "@/lib/use-format";
import { ActionError } from "./lock";
import { ActionDialog, JobStartedNotice, OPS_KEY } from "./shared";

type Reason = (typeof ROLLBACK_REASONS)[number];
const isReason = (r: string | null | undefined): r is Reason => (ROLLBACK_REASONS as readonly string[]).includes(r ?? "");

/**
 * Manual rollback (kurulum-yonetimi §6.6): offered by the agent for 7 days after the last successful update; a
 * four-eyes request (K30) with the typed confirmation "GERİ AL <short name>" that the API compares.
 */
export function RollbackCard({
  u,
  agent,
  shortName,
  onRequested,
}: {
  u: UpdatesOverview;
  agent: AgentUpdates;
  shortName: string | null;
  onRequested: (job: OpsJob) => Promise<void>;
}) {
  const t = useTranslations("system.updates");
  const instant = useInstant();
  const [open, setOpen] = useState(false);
  const offer = agent.rollback;
  const reason = offer?.reason ?? null;
  // Nothing to say before the first update.
  if (!offer?.available && (!isReason(reason) || reason === "no_update")) return null;
  const blocked = u.updateOpen || !!agent.running;
  return (
    <Card>
      <CardHeader>
        <CardTitle className="flex items-center gap-2">
          <History className="size-5 text-accent" aria-hidden="true" />
          {t("rollbackTitle")}
        </CardTitle>
        <CardDescription>{t("rollbackDescription")}</CardDescription>
      </CardHeader>
      <CardContent className="flex flex-col gap-3 text-sm">
        {offer?.available && offer.toVersion ? (
          <>
            <p className="font-medium">
              {t("rollbackAvailable", { version: offer.toVersion, until: offer.until ? instant(offer.until) : "–" })}
            </p>
            {offer.mode === "data" ? (
              <Callout variant="warning">{t("rollbackModeData")}</Callout>
            ) : (
              <p className="text-muted">{t("rollbackModeImages")}</p>
            )}
            <div className="flex flex-col items-start gap-2">
              <Button variant="danger" size="sm" disabled={blocked} aria-describedby={blocked ? "rollback-blocked" : undefined} onClick={() => setOpen(true)}>
                <History aria-hidden="true" />
                {t("rollbackAction")}
              </Button>
              {blocked ? (
                <p id="rollback-blocked" className="inline-flex items-start gap-1.5 text-xs text-muted">
                  <CircleAlert className="mt-0.5 size-3.5 shrink-0" aria-hidden="true" />
                  {t("blocked.open")}
                </p>
              ) : null}
            </div>
          </>
        ) : isReason(reason) ? (
          <p className="text-muted">{t(`rollbackReasons.${reason}`)}</p>
        ) : null}
      </CardContent>
      {open && offer?.toVersion ? (
        <RollbackDialog
          toVersion={offer.toVersion}
          current={agent.current ?? "–"}
          mode={offer.mode ?? null}
          shortName={shortName}
          onClose={() => setOpen(false)}
          onRequested={onRequested}
        />
      ) : null}
    </Card>
  );
}

function RollbackDialog({
  toVersion,
  current,
  mode,
  shortName,
  onClose,
  onRequested,
}: {
  toVersion: string;
  current: string;
  mode: string | null;
  shortName: string | null;
  onClose: () => void;
  onRequested: (job: OpsJob) => Promise<void>;
}) {
  const t = useTranslations("system.updates");
  const tr = useTranslations("system.restore");
  const locale = useLocale();
  const id = useId();
  const [typed, setTyped] = useState("");
  const policy = useQuery({ queryKey: [...OPS_KEY, "policy"], queryFn: opsApi.policy });
  const phrase = [t("rollbackConfirmWord"), shortName?.trim()].filter(Boolean).join(" ");
  const norm = (v: string) => v.trim().replace(/\s+/g, " ").toLocaleUpperCase(locale);
  const matches = norm(typed) === norm(phrase);
  return (
    <ActionDialog
      open
      onOpenChange={(o) => {
        if (!o) onClose();
      }}
      size="lg"
      title={t("rollbackDialogTitle", { version: toVersion })}
      description={t("rollbackDialogDescription", { current, version: toVersion })}
      reason="required"
      destructive
      confirmLabel={t("rollbackSubmit")}
      confirmDisabled={!matches}
      renderError={(e) => <ActionError error={e} />}
      onConfirm={async (reason) => {
        const job = await opsApi.requestApproval({
          type: "update.rollback",
          params: { toVersion },
          reason: reason ?? "",
          confirmation: typed,
        });
        await onRequested(job);
      }}
    >
      {mode === "data" ? <Callout variant="warning">{t("rollbackModeData")}</Callout> : null}
      {policy.data ? (
        <Callout variant={policy.data.fourEyes ? "info" : "warning"}>{policy.data.fourEyes ? tr("fourEyesOn") : tr("fourEyesOff")}</Callout>
      ) : null}
      <section aria-labelledby={`${id}-flow`} className="rounded-md border border-border bg-surface-2 p-3 text-sm">
        <h3 id={`${id}-flow`} className="mb-1.5 font-medium">
          {t("rollbackFlowTitle")}
        </h3>
        <ul className="flex list-disc flex-col gap-1 ps-5 text-muted">
          <li>{t("rollbackFlowMaintenance")}</li>
          <li>{t("rollbackFlowImages")}</li>
          {mode === "data" ? <li>{t("rollbackFlowData")}</li> : <li>{t("rollbackModeImages")}</li>}
          <li>{t("rollbackFlowHealth")}</li>
          <li>{t("rollbackFlowApproval")}</li>
        </ul>
      </section>
      <div className="flex flex-col gap-1.5">
        <Label htmlFor={`${id}-confirm`} required>
          {tr("confirmLabel", { phrase })}
        </Label>
        <Input
          id={`${id}-confirm`}
          value={typed}
          autoComplete="off"
          spellCheck={false}
          onChange={(e) => setTyped(e.target.value)}
          aria-invalid={typed !== "" && !matches ? true : undefined}
          aria-describedby={`${id}-confirm-hint`}
        />
        <p id={`${id}-confirm-hint`} className={typed !== "" && !matches ? "text-xs font-medium text-danger" : "text-xs text-muted"}>
          {typed !== "" && !matches ? tr("confirmMismatch") : tr("confirmHint")}
        </p>
      </div>
    </ActionDialog>
  );
}

/** After the request: awaiting a second administrator (link to approvals), or started at once (four-eyes off). */
export function RollbackRequested({ job, onDismiss }: { job: OpsJob; onDismiss: () => void }) {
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
