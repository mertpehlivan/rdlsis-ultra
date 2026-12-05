"use client";

import { useQueryClient } from "@tanstack/react-query";
import { Download } from "lucide-react";
import { useFormatter, useTranslations } from "next-intl";
import { useCallback, useState, type ReactNode } from "react";
import { Badge, type BadgeProps } from "@/components/ui/badge";
import { Button } from "@/components/ui/button";
import { Link } from "@/i18n/navigation";
import { opsApi } from "@/lib/api/endpoints";
import { IMPORT_STATES, ISSUE_SEVERITIES, type ImportJob } from "@/lib/api/import-types";
import { saveDownloadedFile } from "@/lib/download";
import { useInstant } from "@/lib/use-format";
import { ErrorExplanation, JobStateBadge, OPS_KEY } from "./shared";

export const IMPORT_KEY = [...OPS_KEY, "import"] as const;

/** Refetch the wizard (and the rest of the system section: jobs, approvals) after an action. */
export function useImportRefresh(): () => Promise<void> {
  const qc = useQueryClient();
  return useCallback(async () => {
    await qc.invalidateQueries({ queryKey: OPS_KEY });
  }, [qc]);
}

/** Locale-formatted integer ("1.234"); "–" for missing values. */
export function useCount(): (n: unknown) => string {
  const format = useFormatter();
  return useCallback((n) => (typeof n === "number" && Number.isFinite(n) ? format.number(n) : "–"), [format]);
}

const STATE_VARIANT: Record<string, NonNullable<BadgeProps["variant"]>> = {
  DRAFT: "neutral",
  SNAPSHOT_READY: "accent",
  PLANNED: "accent",
  APPROVAL_PENDING: "warning",
  MIGRATING: "accent",
  MIGRATED: "success",
  MIGRATE_FAILED: "danger",
  ROLLED_BACK: "warning",
  CLOSED: "outline",
};

export function ImportStateBadge({ state }: { state: string }) {
  const t = useTranslations("system.import.states");
  const known = (IMPORT_STATES as readonly string[]).includes(state);
  return <Badge variant={STATE_VARIANT[state] ?? "neutral"}>{known ? t(state as (typeof IMPORT_STATES)[number]) : state}</Badge>;
}

const SEVERITY_VARIANT: Record<string, NonNullable<BadgeProps["variant"]>> = {
  UNMAPPABLE: "danger",
  INCOMPLETE: "warning",
  DROPPED: "warning",
  CONFLICT: "danger",
  WARNING: "warning",
  INFO: "neutral",
};

export function useSeverityLabel(): (s: string) => string {
  const t = useTranslations("system.import.severity");
  return useCallback(
    (s) => ((ISSUE_SEVERITIES as readonly string[]).includes(s) ? t(s as (typeof ISSUE_SEVERITIES)[number]) : s),
    [t],
  );
}

export function SeverityBadge({ severity, children }: { severity: string; children?: ReactNode }) {
  const label = useSeverityLabel();
  return (
    <Badge variant={SEVERITY_VARIANT[severity] ?? "neutral"}>
      {label(severity)}
      {children}
    </Badge>
  );
}

/** Yes/no in words with a tone (never colour alone). */
export function YesNo({ value, good = true }: { value: boolean | null | undefined; good?: boolean }) {
  const tc = useTranslations("system.common");
  if (value === null || value === undefined) return <span className="text-muted">–</span>;
  return <Badge variant={value === good ? "success" : "danger"}>{value ? tc("yes") : tc("no")}</Badge>;
}

/** Definition list of label/value rows. */
export function Rows({ rows }: { rows: [string, ReactNode][] }) {
  return (
    <dl className="grid gap-x-4 gap-y-1.5 text-sm sm:grid-cols-[minmax(10rem,auto)_1fr]">
      {rows.map(([k, v]) => (
        <div key={k} className="contents">
          <dt className="text-muted">{k}</dt>
          <dd className="min-w-0 break-words">{v}</dd>
        </div>
      ))}
    </dl>
  );
}

/**
 * One tool run of the session: state, times, link to the job centre and — when it failed — the three-part
 * explanation (the tool's own error code from result.json when the job record has none).
 */
export function ImportJobLine({ job, label, children }: { job: ImportJob; label: string; children?: ReactNode }) {
  const tc = useTranslations("system.common");
  const t = useTranslations("system.import");
  const instant = useInstant();
  const toolError = job.result?.error ?? null;
  const code = job.errorCode ?? toolError?.code ?? null;
  return (
    <div className="flex flex-col gap-2 rounded-md border border-border p-3">
      <div className="flex flex-wrap items-center justify-between gap-2">
        <div className="flex flex-wrap items-center gap-2">
          <span className="font-medium">{label}</span>
          <JobStateBadge state={job.state} />
        </div>
        <div className="flex flex-wrap gap-2">
          {children}
          <Button asChild size="sm" variant="ghost">
            <Link href={`/panel/admin/system/jobs/${job.id}`}>{tc("viewJob")}</Link>
          </Button>
        </div>
      </div>
      <p className="text-xs text-muted">
        {job.startedAt ? t("jobStarted", { time: instant(job.startedAt) }) : job.requestedAt ? t("jobRequested", { time: instant(job.requestedAt) }) : null}
        {job.finishedAt ? ` · ${t("jobFinished", { time: instant(job.finishedAt) })}` : null}
      </p>
      {code ? <ErrorExplanation error={code} detail={job.errorDetail ?? toolError?.detail ?? null} /> : null}
    </div>
  );
}

/** Downloads the zip of a plan or migrate run (job artifact). */
export function ReportZipButton({ job, label, fallbackName }: { job: ImportJob; label: string; fallbackName: string }) {
  const [busy, setBusy] = useState(false);
  const [error, setError] = useState<unknown>(null);
  return (
    <div className="flex flex-col gap-2">
      <div>
        <Button
          size="sm"
          variant="secondary"
          loading={busy}
          onClick={async () => {
            setBusy(true);
            setError(null);
            try {
              const res = await opsApi.artifact(job.id);
              if (res.kind === "file") saveDownloadedFile(res.file, fallbackName);
            } catch (e) {
              setError(e);
            } finally {
              setBusy(false);
            }
          }}
        >
          <Download aria-hidden="true" />
          {label}
        </Button>
      </div>
      {error ? <ErrorExplanation error={error} /> : null}
    </div>
  );
}
