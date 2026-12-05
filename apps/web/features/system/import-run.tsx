"use client";

import { useQuery } from "@tanstack/react-query";
import { Play, RotateCcw } from "lucide-react";
import { useTranslations } from "next-intl";
import { useState, type ReactNode } from "react";
import { Button } from "@/components/ui/button";
import { Callout } from "@/components/ui/callout";
import { Card, CardContent, CardDescription, CardHeader, CardTitle } from "@/components/ui/card";
import { Skeleton } from "@/components/ui/skeleton";
import { Link } from "@/i18n/navigation";
import { importApi, opsApi } from "@/lib/api/endpoints";
import type { ImportSession } from "@/lib/api/import-types";
import { TERMINAL_JOB_STATES } from "@/lib/api/system-types";
import { ImportJobLine, Rows, useImportRefresh } from "./import-common";
import { JobLog, Steps } from "./job-detail";
import { ActionError } from "./lock";
import { ActionDialog, ErrorExplanation, OPS_KEY } from "./shared";

/**
 * Migration progress: the job centre's own step list and live log (SSE with long-poll fallback) of the
 * import.migrate job; "resume" after a failure continues from the last finished phase with the same approval.
 */
export function MigrateStep({ session, onContinue }: { session: ImportSession; onContinue: () => void }) {
  const t = useTranslations("system.import.migrate");
  const tc = useTranslations("system.common");
  const refresh = useImportRefresh();
  const [resumeOpen, setResumeOpen] = useState(false);
  const m = session.migrate;
  const job = useQuery({
    queryKey: [...OPS_KEY, "job", m?.id ?? "none"],
    queryFn: () => opsApi.job(m!.id),
    enabled: !!m,
    refetchInterval: (q) => (q.state.data && TERMINAL_JOB_STATES.includes(q.state.data.state) ? false : 3000),
  });
  const failed = session.state === "MIGRATE_FAILED";

  if (!m) {
    return (
      <Card>
        <CardHeader>
          <CardTitle className="flex items-center gap-2">
            <Play className="size-5 text-accent" aria-hidden="true" />
            {t("title")}
          </CardTitle>
        </CardHeader>
        <CardContent className="text-sm text-muted">{t("notStarted")}</CardContent>
      </Card>
    );
  }

  return (
    <div className="flex flex-col gap-6">
      <Card>
        <CardHeader>
          <CardTitle className="flex items-center gap-2">
            <Play className="size-5 text-accent" aria-hidden="true" />
            {t("title")}
          </CardTitle>
          <CardDescription>{t("description")}</CardDescription>
        </CardHeader>
        <CardContent className="flex flex-col gap-4 text-sm">
          {session.state === "MIGRATING" ? <Callout variant="info">{t("running")}</Callout> : null}
          <ImportJobLine job={m} label={t("job")} />
          <Rows
            rows={[
              [t("attempts"), String(session.migrateAttempts ?? 1)],
              [t("maintenance"), session.options.maintenance ? tc("yes") : tc("no")],
              ...(m.result?.backupId ? ([[t("backup"), <span key="b" className="font-mono text-xs break-all">{m.result.backupId}</span>]] as [string, ReactNode][]) : []),
            ]}
          />
          {m.result?.maintenance && m.result.maintenance.turnedOn && !m.result.maintenance.turnedOff ? (
            <Callout variant="warning">
              {t("maintenanceStillOn")}{" "}
              <Link href="/panel/admin/system/maintenance" className="font-medium text-accent underline-offset-4 hover:underline">
                {t("maintenanceLink")}
              </Link>
            </Callout>
          ) : null}
          {failed ? (
            <Callout
              variant="danger"
              title={t("failedTitle")}
              action={
                <Button size="sm" onClick={() => setResumeOpen(true)}>
                  <RotateCcw aria-hidden="true" />
                  {t("resume")}
                </Button>
              }
            >
              {t("failedBody")}
            </Callout>
          ) : null}
          {session.state === "MIGRATED" ? (
            <Callout variant="success" title={t("doneTitle")} action={<Button size="sm" onClick={onContinue}>{t("toReport")}</Button>}>
              {t("doneBody")}
            </Callout>
          ) : null}
        </CardContent>
      </Card>

      {job.isPending ? (
        <Skeleton className="h-64" />
      ) : job.isError ? (
        <ErrorExplanation error={job.error} />
      ) : (
        <>
          <Steps j={job.data} />
          <JobLog j={job.data} onChange={() => void job.refetch()} />
        </>
      )}

      <ActionDialog
        open={resumeOpen}
        onOpenChange={setResumeOpen}
        title={t("resumeTitle")}
        description={t("resumeDescription")}
        reason="required"
        confirmLabel={t("resume")}
        renderError={(e) => <ActionError error={e} />}
        onConfirm={async (reason) => {
          await importApi.resume(session.id, reason ?? "");
          await refresh();
        }}
      />
    </div>
  );
}
