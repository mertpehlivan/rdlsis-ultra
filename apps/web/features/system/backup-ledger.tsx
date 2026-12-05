"use client";

import { BookLock, CheckCircle2, CircleAlert } from "lucide-react";
import { useFormatter, useTranslations } from "next-intl";
import { Callout } from "@/components/ui/callout";
import { Card, CardContent, CardDescription, CardHeader, CardTitle } from "@/components/ui/card";
import type { BackupStatus } from "@/lib/api/ops-types";
import { useInstant } from "@/lib/use-format";

/** KVKK erasure ledger (kurulum-yonetimi §7 "KVKK"): state, and how long erased data can stay in backups. */
export function ErasureLedgerCard({ s }: { s: BackupStatus }) {
  const t = useTranslations("system.erasureLedger");
  const tc = useTranslations("system.common");
  const instant = useInstant();
  const format = useFormatter();
  const l = s.erasureLedger;
  if (!l) return null;
  const num = (n: number | null | undefined) => (n === null || n === undefined ? "–" : format.number(n));
  const retention = s.retentionDays ?? null;

  return (
    <Card>
      <CardHeader>
        <CardTitle className="flex items-center gap-2">
          <BookLock className="size-5 text-accent" aria-hidden="true" />
          {t("title")}
        </CardTitle>
        <CardDescription>{t("description")}</CardDescription>
      </CardHeader>
      <CardContent className="flex flex-col gap-4 text-sm">
        {l.available === false ? (
          <Callout variant="warning">
            <span className="flex flex-col gap-1">
              <span>{t("unavailable")}</span>
              {l.problem ? <span className="font-mono text-xs">{t("problem", { problem: l.problem })}</span> : null}
            </span>
          </Callout>
        ) : (
          <dl className="grid gap-x-6 gap-y-2 sm:grid-cols-[auto_1fr]">
            <dt className="text-muted">{t("entries")}</dt>
            <dd className="tabular-nums">{num(l.entries)}</dd>
            <dt className="text-muted">{t("erasures")}</dt>
            <dd className="tabular-nums">{num(l.erasures)}</dd>
            <dt className="text-muted">{t("integrity")}</dt>
            <dd>
              {l.verified === null || l.verified === undefined ? (
                tc("unknown")
              ) : l.verified ? (
                <span className="inline-flex items-center gap-1.5 text-success">
                  <CheckCircle2 className="size-4" aria-hidden="true" />
                  {t("verified")}
                </span>
              ) : (
                <span className="inline-flex items-center gap-1.5 font-medium text-danger">
                  <CircleAlert className="size-4" aria-hidden="true" />
                  {t("notVerified")}
                </span>
              )}
            </dd>
            <dt className="text-muted">{t("lastEntry")}</dt>
            <dd>{l.lastEntryAt ? instant(l.lastEntryAt) : "–"}</dd>
          </dl>
        )}
        {l.available !== false && l.problem ? <p className="font-mono text-xs text-warning">{t("problem", { problem: l.problem })}</p> : null}
        <p className="text-muted">{retention ? t("retention", { days: retention }) : t("retentionUnknown")}</p>
      </CardContent>
    </Card>
  );
}
