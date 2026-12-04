"use client";

import { MailCheck, MailX } from "lucide-react";
import { useTranslations } from "next-intl";
import { useState } from "react";
import { Button } from "@/components/ui/button";
import { Callout } from "@/components/ui/callout";
import { emailPreferencesApi } from "@/lib/api/endpoints";
import { useProblemMessage } from "@/lib/use-messages";

/** Explicit confirmation (link scanners must not unsubscribe anyone by merely fetching the page). */
export function UnsubscribeConfirm({ token, alreadyDone }: { token: string; alreadyDone: boolean }) {
  const t = useTranslations("unsubscribe");
  const problem = useProblemMessage();
  const [done, setDone] = useState(alreadyDone);
  const [pending, setPending] = useState(false);
  const [error, setError] = useState<string | null>(null);

  const confirm = async () => {
    setPending(true);
    setError(null);
    try {
      await emailPreferencesApi.unsubscribe(token);
      setDone(true);
    } catch (e) {
      setError(problem(e));
    } finally {
      setPending(false);
    }
  };

  if (done) {
    return (
      <div role="status" className="flex flex-col gap-3">
        <Callout variant="success" title={alreadyDone ? t("alreadyTitle") : t("doneTitle")}>
          {t("doneBody")}
        </Callout>
        <p className="flex items-start gap-2 text-sm text-muted">
          <MailCheck className="mt-0.5 size-4 shrink-0" aria-hidden="true" />
          {t("serviceMailNote")}
        </p>
      </div>
    );
  }

  return (
    <div className="flex flex-col gap-4">
      {error ? <Callout variant="danger">{error}</Callout> : null}
      <p className="flex items-start gap-2 text-sm text-muted">
        <MailCheck className="mt-0.5 size-4 shrink-0" aria-hidden="true" />
        {t("serviceMailNote")}
      </p>
      <div>
        <Button onClick={confirm} loading={pending}>
          <MailX aria-hidden="true" />
          {t("confirm")}
        </Button>
      </div>
    </div>
  );
}
