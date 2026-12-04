"use client";

import { useQuery, useQueryClient } from "@tanstack/react-query";
import { AlertCircle, CheckCircle2, CircleDashed, Loader2, RefreshCcwDot } from "lucide-react";
import { useTranslations } from "next-intl";
import { useState } from "react";
import { Badge } from "@/components/ui/badge";
import { Button } from "@/components/ui/button";
import { Callout } from "@/components/ui/callout";
import { Card, CardContent, CardDescription, CardHeader, CardTitle } from "@/components/ui/card";
import { Skeleton } from "@/components/ui/skeleton";
import { toast } from "@/components/ui/toast";
import { Link } from "@/i18n/navigation";
import { isApiError } from "@/lib/api/errors";
import { harvestApi } from "@/lib/api/endpoints";
import type { HarvestRequestRow, Uuid } from "@/lib/api/types";
import { SOURCE_NAMES } from "@/lib/sources";
import { useInstant } from "@/lib/use-format";
import { useProblemMessage } from "@/lib/use-messages";

const ACTIVE = new Set(["QUEUED", "RUNNING", "FETCHED"]);
const KNOWN_STATUS = new Set(["QUEUED", "RUNNING", "FETCHED", "PROCESSED", "FAILED", "CANCELLED"]);
const KNOWN_JOB = new Set(["queued", "claimed", "running", "waiting_agent", "deferred", "done", "failed", "skipped", "cancelled"]);


interface Job {
  source?: string;
  status?: string;
  progress?: { pct?: number; text?: string } | null;
  works?: number | null;
  error?: { code?: string; message?: string } | string | null;
}

function parseJobs(row: HarvestRequestRow | undefined): Job[] {
  const jobs = row?.progress?.jobs;
  return Array.isArray(jobs) ? (jobs as Job[]) : [];
}

export const harvestKey = (personId: Uuid) => ["cv", personId, "harvest"] as const;

/**
 * "Update from sources" + the status of the latest request; polls every 15 s while a request
 * is active (queued, running at the source, or fetched and waiting to be processed).
 */
export function HarvestCard({ personId, identifiersHref, onFinished }: { personId: Uuid; identifiersHref: string | null; onFinished: () => void }) {
  const t = useTranslations("inbox");
  const ts = useTranslations("inbox.harvestStatus");
  const tj = useTranslations("inbox.jobStatus");
  const instant = useInstant();
  const problem = useProblemMessage();
  const queryClient = useQueryClient();
  const [pending, setPending] = useState(false);
  const [error, setError] = useState<{ code: string; text: string } | null>(null);
  const status = useQuery({
    queryKey: harvestKey(personId),
    queryFn: async () => {
      const rows = await harvestApi.status(personId);
      const latest = rows[0];
      if (latest && !ACTIVE.has(latest.status)) onFinished();
      return rows;
    },
    refetchInterval: (q) => (q.state.data?.[0] && ACTIVE.has(q.state.data[0].status) ? 15_000 : false),
  });
  const latest = status.data?.[0];
  const active = !!latest && ACTIVE.has(latest.status);
  const jobs = parseJobs(latest);

  const request = async () => {
    setPending(true);
    setError(null);
    try {
      await harvestApi.request(personId);
      toast.success(t("harvestRequested"));
      await queryClient.invalidateQueries({ queryKey: harvestKey(personId) });
    } catch (e) {
      setError({ code: isApiError(e) ? e.code : "unknown", text: problem(e) });
    } finally {
      setPending(false);
    }
  };

  return (
    <Card>
      <CardHeader className="sm:flex-row sm:items-start sm:justify-between sm:gap-4">
        <div className="flex flex-col gap-1">
          <CardTitle>{t("harvestTitle")}</CardTitle>
          <CardDescription>{t("harvestDescription")}</CardDescription>
        </div>
        <Button onClick={request} loading={pending} disabled={active}>
          <RefreshCcwDot aria-hidden="true" />
          {t("harvestAction")}
        </Button>
      </CardHeader>
      <CardContent className="flex flex-col gap-4">
        {error ? (
          <Callout
            variant={error.code.startsWith("maw_") ? "warning" : "danger"}
            action={
              error.code === "no_supported_identifier" && identifiersHref ? (
                <Button asChild variant="secondary" size="sm">
                  <Link href={identifiersHref}>{t("goToIdentifiers")}</Link>
                </Button>
              ) : undefined
            }
          >
            {error.text}
            {error.code === "no_supported_identifier" && !identifiersHref ? ` ${t("askAdminIdentifiers")}` : ""}
          </Callout>
        ) : null}
        {status.isPending ? (
          <Skeleton className="h-16 w-full" />
        ) : status.isError ? (
          <Callout variant="danger">{problem(status.error)}</Callout>
        ) : !latest ? (
          <p className="text-sm text-muted">{t("harvestNever")}</p>
        ) : (
          <div className="flex flex-col gap-3" aria-live="polite">
            <div className="flex flex-wrap items-center gap-2 text-sm">
              {active ? (
                <Loader2 className="size-4 animate-spin text-accent" aria-hidden="true" />
              ) : latest.status === "FAILED" ? (
                <AlertCircle className="size-4 text-danger" aria-hidden="true" />
              ) : (
                <CheckCircle2 className="size-4 text-success" aria-hidden="true" />
              )}
              <span className="font-medium">{KNOWN_STATUS.has(latest.status) ? ts(latest.status as "QUEUED") : latest.status}</span>
              <span className="text-muted">{t("requestedAt", { time: instant(latest.requestedAt ?? latest.createdAt) })}</span>
              {active ? <Badge variant="outline">{t("polling")}</Badge> : null}
            </div>
            {latest.error ? <p className="text-sm text-danger">{t("harvestError")}</p> : null}
            {jobs.length > 0 ? (
              <ul className="grid gap-2 sm:grid-cols-2">
                {jobs.map((j, i) => {
                  const pct = typeof j.progress?.pct === "number" ? Math.max(0, Math.min(100, j.progress.pct)) : null;
                  const errCode = typeof j.error === "object" && j.error ? j.error.code : typeof j.error === "string" ? j.error : null;
                  const jobStatus = j.status ?? "";
                  return (
                    <li key={`${j.source}-${i}`} className="flex flex-col gap-1.5 rounded-md border border-border p-3">
                      <div className="flex items-center justify-between gap-2 text-sm">
                        <span className="font-medium">{SOURCE_NAMES[j.source ?? ""] ?? j.source ?? "—"}</span>
                        <Badge variant={jobStatus === "done" ? "success" : jobStatus === "failed" ? "danger" : jobStatus === "skipped" ? "outline" : "accent"}>
                          {jobStatus === "done" ? <CheckCircle2 aria-hidden="true" /> : jobStatus === "running" ? <Loader2 className="animate-spin" aria-hidden="true" /> : <CircleDashed aria-hidden="true" />}
                          {KNOWN_JOB.has(jobStatus) ? tj(jobStatus as "queued") : jobStatus}
                        </Badge>
                      </div>
                      {pct !== null && jobStatus !== "done" ? (
                        <div className="h-1.5 w-full overflow-hidden rounded-full bg-surface-3" role="progressbar" aria-valuenow={pct} aria-valuemin={0} aria-valuemax={100} aria-label={SOURCE_NAMES[j.source ?? ""] ?? j.source}>
                          <div className="h-full bg-accent transition-all" style={{ width: `${pct}%` }} />
                        </div>
                      ) : null}
                      <p className="text-xs text-muted">
                        {typeof j.works === "number" ? t("works", { count: j.works }) : null}
                        {errCode ? ` ${t("jobError", { code: errCode })}` : ""}
                      </p>
                    </li>
                  );
                })}
              </ul>
            ) : null}
          </div>
        )}
      </CardContent>
    </Card>
  );
}
