"use client";

import { useQuery } from "@tanstack/react-query";
import { ShieldCheck } from "lucide-react";
import { useLocale, useTranslations } from "next-intl";
import { useId, useState } from "react";
import { Button } from "@/components/ui/button";
import { Callout } from "@/components/ui/callout";
import { Card, CardContent, CardDescription, CardHeader, CardTitle } from "@/components/ui/card";
import { Input } from "@/components/ui/input";
import { Label } from "@/components/ui/label";
import { Link } from "@/i18n/navigation";
import { opsApi } from "@/lib/api/endpoints";
import { IMPORT_BLOCKERS, type ImportOverview, type ImportSession } from "@/lib/api/import-types";
import { confirmationPhrase, matchConfirmation } from "@/lib/cert-secrets";
import { useInstant } from "@/lib/use-format";
import { Rows, useImportRefresh } from "./import-common";
import { ActionError } from "./lock";
import { JobStateBadge, OPS_KEY, ReasonField, reasonProblem } from "./shared";

export function useBlockerLabel(): (code: string) => string {
  const t = useTranslations("system.import.blockers");
  return (code) => ((IMPORT_BLOCKERS as readonly string[]).includes(code) ? t(code as (typeof IMPORT_BLOCKERS)[number]) : code);
}

export function BlockerList({ blockers }: { blockers: string[] }) {
  const t = useTranslations("system.import.approve");
  const label = useBlockerLabel();
  if (blockers.length === 0) {
    return (
      <Callout variant="success" role="status">
        {t("noBlockers")}
      </Callout>
    );
  }
  return (
    <Callout variant="danger" title={t("blockersTitle")}>
      <ul className="flex list-disc flex-col gap-1 ps-5">
        {blockers.map((b) => (
          <li key={b}>{label(b)}</li>
        ))}
      </ul>
    </Callout>
  );
}

/**
 * Migration request: four-eyes (K30) through the approvals centre, with a typed confirmation
 * ("İÇE AKTAR <short name>"; also accepted in English and Azerbaijani). Once approved, the agent takes a backup
 * first, then writes Ultra.
 */
export function ApproveStep({ data, session }: { data: ImportOverview; session: ImportSession }) {
  const t = useTranslations("system.import.approve");
  const tr = useTranslations("system.restore");
  const instant = useInstant();
  const locale = useLocale();
  const id = useId();
  const refresh = useImportRefresh();
  const policy = useQuery({ queryKey: [...OPS_KEY, "policy"], queryFn: opsApi.policy });
  const [reason, setReason] = useState("");
  const [typed, setTyped] = useState("");
  const [touched, setTouched] = useState(false);
  const [pending, setPending] = useState(false);
  const [error, setError] = useState<unknown>(null);
  const words = data.confirmation ?? [];
  const phrase = confirmationPhrase(words, locale, data.shortName);
  const matched = matchConfirmation(typed, words, data.shortName, locale);
  const fourEyes = policy.data?.fourEyes ?? true;
  const approval = session.approval;
  const waiting = approval?.state === "PENDING_APPROVAL";
  const confirmError =
    typed.trim() !== "" && matched === null ? tr("confirmMismatch") : touched && typed.trim() === "" ? t("confirmRequired") : null;

  const submit = async () => {
    setTouched(true);
    if (!session.canApprove || reasonProblem(reason, "required") || matched === null || phrase === "") return;
    setPending(true);
    setError(null);
    try {
      await opsApi.requestApproval({
        type: "import.migrate",
        params: { session: session.id },
        reason: reason.trim(),
        // the canonical phrase the typed text matched; the API compares it again
        confirmation: matched,
      });
      setReason("");
      setTyped("");
      setTouched(false);
      await refresh();
    } catch (e) {
      setError(e);
    } finally {
      setPending(false);
    }
  };

  return (
    <div className="flex flex-col gap-6">
      <BlockerList blockers={session.blockers} />

      {approval ? (
        <Callout
          variant={waiting ? "warning" : "info"}
          title={waiting ? tr("pendingTitle") : t("lastApproval")}
          action={
            <div className="flex flex-wrap gap-2">
              <Button asChild size="sm" variant="secondary">
                <Link href="/panel/admin/system/approvals">{tr("openApprovals")}</Link>
              </Button>
              <Button asChild size="sm" variant="ghost">
                <Link href={`/panel/admin/system/jobs/${approval.id}`}>{t("viewRequest")}</Link>
              </Button>
            </div>
          }
        >
          <Rows
            rows={[
              [t("approvalState"), <JobStateBadge key="s" state={approval.state} />],
              [t("requestedBy"), approval.requestedByName ?? "–"],
              ...(approval.approvedByName ? ([[t("approvedBy"), approval.approvedByName]] as [string, string][]) : []),
              ...(waiting && approval.expiresAt ? ([[t("expiresAt"), instant(approval.expiresAt)]] as [string, string][]) : []),
            ]}
          />
          {waiting ? <p className="mt-2">{t("waitingBody")}</p> : null}
        </Callout>
      ) : null}

      {!waiting ? (
        <Card>
          <CardHeader>
            <CardTitle className="flex items-center gap-2">
              <ShieldCheck className="size-5 text-accent" aria-hidden="true" />
              {t("title")}
            </CardTitle>
            <CardDescription>{t("description")}</CardDescription>
          </CardHeader>
          <CardContent>
            <form
              className="flex flex-col gap-4 text-sm"
              onSubmit={(e) => {
                e.preventDefault();
                void submit();
              }}
            >
              <section className="rounded-md border border-border bg-surface-2 p-3">
                <h3 className="mb-1.5 font-medium">{t("whatHappensTitle")}</h3>
                <ul className="flex list-disc flex-col gap-1 ps-5">
                  <li>{fourEyes ? t("fourEyes") : t("fourEyesOff")}</li>
                  <li>{t("backupFirst")}</li>
                  <li>{session.options.maintenance ? t("maintenanceOn") : t("maintenanceOff")}</li>
                  <li>{session.options.passwords === "invite" ? t("passwordsInvite") : t("passwordsKeep")}</li>
                  <li>{t("rollbackNote")}</li>
                  <li>{t("mfaNote")}</li>
                </ul>
              </section>
              <ReasonField value={reason} onChange={setReason} mode="required" showError={touched} />
              <div className="flex max-w-md flex-col gap-1.5">
                <Label htmlFor={`${id}-confirm`} required>
                  {tr("confirmLabel", { phrase: phrase || "–" })}
                </Label>
                <Input
                  id={`${id}-confirm`}
                  value={typed}
                  autoComplete="off"
                  spellCheck={false}
                  onChange={(e) => setTyped(e.target.value)}
                  aria-required
                  aria-invalid={confirmError ? true : undefined}
                  aria-describedby={`${id}-confirm-hint`}
                />
                <p id={`${id}-confirm-hint`} className={confirmError ? "text-xs font-medium text-danger" : "text-xs text-muted"}>
                  {confirmError ?? t("confirmHint")}
                </p>
              </div>
              {error ? <ActionError error={error} /> : null}
              <div>
                <Button type="submit" variant="danger" loading={pending} disabled={!session.canApprove}>
                  {fourEyes ? t("submit") : t("submitDirect")}
                </Button>
              </div>
              {!session.canApprove ? <p className="text-xs text-muted">{t("cannotApprove")}</p> : null}
            </form>
          </CardContent>
        </Card>
      ) : null}
    </div>
  );
}
