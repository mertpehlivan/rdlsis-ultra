"use client";

import { Copy, KeyRound } from "lucide-react";
import { useFormatter, useTranslations } from "next-intl";
import { useState } from "react";
import { Button } from "@/components/ui/button";
import { Callout } from "@/components/ui/callout";
import { Dialog, DialogContent, DialogFooter } from "@/components/ui/dialog";
import { toast } from "@/components/ui/toast";
import { usersApi } from "@/lib/api/endpoints";
import type { AdminUser, MfaEnrolmentToken } from "@/lib/api/types";
import { useProblemMessage } from "@/lib/use-messages";

/**
 * Administrator-issued MFA enrolment token (M5) for users who cannot receive the e-mailed link. The token is
 * shown once in this dialog and never again; closing the dialog discards it.
 */
export function EnrolmentTokenDialog({ user, onClose }: { user: AdminUser | null; onClose: () => void }) {
  const t = useTranslations("users");
  return (
    <Dialog open={!!user} onOpenChange={(o) => !o && onClose()}>
      {user ? (
        <DialogContent title={t("enrolmentTitle")} description={t("enrolmentDescription", { name: user.displayName })}>
          <Body key={user.id} user={user} onClose={onClose} />
        </DialogContent>
      ) : null}
    </Dialog>
  );
}

function Body({ user, onClose }: { user: AdminUser; onClose: () => void }) {
  const t = useTranslations("users");
  const tc = useTranslations("common");
  const format = useFormatter();
  const problem = useProblemMessage();
  const [issued, setIssued] = useState<MfaEnrolmentToken | null>(null);
  const [pending, setPending] = useState(false);
  const [error, setError] = useState<string | null>(null);

  const issue = async () => {
    setPending(true);
    setError(null);
    try {
      setIssued(await usersApi.mfaEnrolmentToken(user.id));
      toast.success(t("enrolmentIssued"));
    } catch (e) {
      setError(problem(e));
    } finally {
      setPending(false);
    }
  };

  const copy = async () => {
    if (!issued) return;
    try {
      await navigator.clipboard.writeText(issued.token);
      toast.success(tc("copied"));
    } catch {
      // Clipboard unavailable: the token stays visible and selectable.
    }
  };

  return (
    <div className="flex flex-col gap-4">
      {error ? <Callout variant="danger">{error}</Callout> : null}
      {issued ? (
        <>
          <Callout variant="warning">
            {t("enrolmentShownOnce", { date: format.dateTime(new Date(issued.expiresAt), { dateStyle: "medium", timeStyle: "short" }) })}
          </Callout>
          <div className="flex items-center gap-2">
            <code
              aria-label={t("enrolmentTitle")}
              className="min-w-0 flex-1 rounded-md border border-border bg-surface-2 px-3 py-2 font-mono text-sm break-all select-all"
            >
              {issued.token}
            </code>
            <Button variant="secondary" size="icon" onClick={copy} aria-label={tc("copy")}>
              <Copy aria-hidden="true" />
            </Button>
          </div>
        </>
      ) : null}
      <DialogFooter>
        <Button variant="secondary" onClick={onClose}>
          {tc("close")}
        </Button>
        {!issued ? (
          <Button onClick={issue} loading={pending}>
            <KeyRound aria-hidden="true" />
            {t("enrolmentIssue")}
          </Button>
        ) : null}
      </DialogFooter>
    </div>
  );
}
