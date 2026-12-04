"use client";

import { MailCheck, ShieldCheck } from "lucide-react";
import { useTranslations } from "next-intl";
import { useEffect, useRef, useState } from "react";
import { Button } from "@/components/ui/button";
import { Callout } from "@/components/ui/callout";
import { contactApi } from "@/lib/api/endpoints";
import { isApiError } from "@/lib/api/errors";
import { useProblemMessage } from "@/lib/use-messages";

/**
 * Landing page of the verification link. Verification needs an explicit click so that mail
 * scanners fetching the link cannot verify a message on the sender's behalf.
 */
export function ContactVerify({ token }: { token: string }) {
  const t = useTranslations("contact");
  const problem = useProblemMessage();
  const [pending, setPending] = useState(false);
  const [error, setError] = useState<string | null>(null);
  const [reference, setReference] = useState<string | null>(null);
  const doneRef = useRef<HTMLHeadingElement>(null);

  useEffect(() => {
    if (reference) doneRef.current?.focus();
  }, [reference]);

  const verify = async () => {
    setPending(true);
    setError(null);
    try {
      const r = await contactApi.verify(token);
      setReference(r.reference);
    } catch (e) {
      if (isApiError(e) && (e.code === "invalid_verification_token" || e.code === "verification_expired")) {
        setError(e.code === "verification_expired" ? t("verifyExpired") : t("verifyInvalid"));
      } else {
        setError(problem(e));
      }
    } finally {
      setPending(false);
    }
  };

  if (reference) {
    return (
      <section role="status" aria-labelledby="verify-done" className="flex flex-col gap-3 rounded-lg border border-success/30 bg-success-soft p-6">
        <div className="flex items-start gap-3">
          <MailCheck className="mt-1 size-6 shrink-0 text-success" aria-hidden="true" />
          <div className="flex flex-col gap-2">
            <h2 id="verify-done" ref={doneRef} tabIndex={-1} className="font-serif text-xl font-semibold outline-none">
              {t("verifiedTitle")}
            </h2>
            <p className="leading-7">{t("verifiedBody", { reference })}</p>
            <p className="text-sm text-muted">{t("verifiedHint")}</p>
          </div>
        </div>
      </section>
    );
  }

  return (
    <div className="flex flex-col gap-4 rounded-lg border border-border bg-surface p-6 shadow-card">
      <div className="flex items-start gap-3">
        <ShieldCheck className="mt-1 size-6 shrink-0 text-accent" aria-hidden="true" />
        <p className="leading-7">{t("verifyLead")}</p>
      </div>
      {error ? <Callout variant="danger">{error}</Callout> : null}
      <div>
        <Button onClick={verify} loading={pending}>
          {t("verifyButton")}
        </Button>
      </div>
    </div>
  );
}
