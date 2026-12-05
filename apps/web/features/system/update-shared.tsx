"use client";

import { CheckCircle2, CircleAlert, ShieldAlert, ShieldCheck } from "lucide-react";
import { useFormatter, useTranslations } from "next-intl";
import { useCallback } from "react";
import { Badge } from "@/components/ui/badge";
import type { ReleaseSignature, UpdateWindow } from "@/lib/api/system-types";
import { OPS_KEY } from "./shared";

export const UPDATES_KEY = [...OPS_KEY, "updates"] as const;

/** The browser's IANA zone (these views render only after client-side data arrived, so no hydration mismatch). */
export function browserZone(): string {
  return Intl.DateTimeFormat().resolvedOptions().timeZone;
}

/** "Sunday, 6 December 2026 03:00 – 05:00 (Europe/Istanbul)" in the given zone; the end date only when it differs. */
export function useWindowRange(): (w: UpdateWindow, timeZone: string) => string {
  const t = useTranslations("system.updates");
  const format = useFormatter();
  return useCallback(
    (w, timeZone) => {
      const start = new Date(w.start);
      const end = new Date(w.end);
      if (Number.isNaN(start.getTime()) || Number.isNaN(end.getTime())) return `${w.start} – ${w.end}`;
      let zone = timeZone;
      try {
        new Intl.DateTimeFormat("en", { timeZone: zone });
      } catch {
        zone = "UTC";
      }
      const day = (d: Date) => format.dateTime(d, { dateStyle: "short", timeZone: zone });
      const full = (d: Date) => format.dateTime(d, { dateStyle: "full", timeStyle: "short", timeZone: zone });
      const endText = day(start) === day(end) ? format.dateTime(end, { timeStyle: "short", timeZone: zone }) : full(end);
      return t("windowRange", { start: full(start), end: endText, zone });
    },
    [t, format],
  );
}

/** A maintenance window in the institution's zone and, when it differs, in the browser's zone. */
export function WindowLines({ value: w, timeZone, labelled = true }: { value: UpdateWindow; timeZone: string; labelled?: boolean }) {
  const t = useTranslations("system.updates");
  const range = useWindowRange();
  const local = browserZone();
  return (
    <div className="flex flex-col gap-0.5 text-sm">
      <p className="font-medium">{labelled ? t("nextWindow", { range: range(w, timeZone) }) : range(w, timeZone)}</p>
      {local !== timeZone ? <p className="text-xs text-muted">{t("nextWindowLocal", { range: range(w, local) })}</p> : null}
    </div>
  );
}

/** Signature state as text + icon (never colour alone). */
export function SignatureBadge({ signature }: { signature: ReleaseSignature | null | undefined }) {
  const t = useTranslations("system.updates");
  if (signature?.verified) {
    return (
      <Badge variant="success">
        <ShieldCheck aria-hidden="true" />
        {t("signatureVerified")}
        {signature.tlogEntry ? ` · ${t("signatureTlog")}` : null}
      </Badge>
    );
  }
  return (
    <Badge variant="danger">
      <ShieldAlert aria-hidden="true" />
      {t("signatureNotVerified")}
    </Badge>
  );
}

export function EligibleBadge({ eligible }: { eligible: boolean | null | undefined }) {
  const t = useTranslations("system.updates");
  return eligible ? (
    <Badge variant="success">
      <CheckCircle2 aria-hidden="true" />
      {t("eligible")}
    </Badge>
  ) : (
    <Badge variant="warning">
      <CircleAlert aria-hidden="true" />
      {t("notEligible")}
    </Badge>
  );
}
