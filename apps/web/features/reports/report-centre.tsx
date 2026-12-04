"use client";

import { useQuery, useQueryClient } from "@tanstack/react-query";
import { CalendarClock, Download, FileSpreadsheet, Play, Snowflake, Trash2, UserRound } from "lucide-react";
import { useSearchParams } from "next/navigation";
import { useTranslations } from "next-intl";
import { useEffect, useMemo, useRef, useState } from "react";
import { ConfirmDialog } from "@/components/ui/alert-dialog";
import { Badge } from "@/components/ui/badge";
import { Button } from "@/components/ui/button";
import { Callout } from "@/components/ui/callout";
import { DataTable, type Column } from "@/components/ui/data-table";
import { EmptyState } from "@/components/ui/empty-state";
import { Skeleton } from "@/components/ui/skeleton";
import { toast } from "@/components/ui/toast";
import { usePathname, useRouter } from "@/i18n/navigation";
import { REPORT_GROUPS, type ReportInfo, type ReportJob, type ReportSubscription } from "@/lib/api/analytics-types";
import { reportsApi } from "@/lib/api/endpoints";
import { saveDownloadedFile } from "@/lib/download";
import { useInstant } from "@/lib/use-format";
import { useProblemMessage } from "@/lib/use-messages";
import { ReportDialog, type ReportDialogMode } from "./report-dialog";
import {
  isActiveJob,
  isReportGroup,
  JOBS_KEY,
  JobStatusBadge,
  SUBSCRIPTIONS_KEY,
  useJobError,
  useReportCatalogue,
  useParamsSummary,
  useScopeLabel,
  UUID_RE,
  VALID_DAYS,
  type ReportCaps,
} from "./shared";

/** Polling interval while a job is queued or running. */
const POLL_MS = 3000;

function useDownload() {
  const t = useTranslations("reports");
  const problem = useProblemMessage();
  const [busy, setBusy] = useState<string | null>(null);
  const download = async (job: Pick<ReportJob, "id" | "reportCode" | "format">) => {
    setBusy(job.id);
    try {
      const file = await reportsApi.download(job.id);
      saveDownloadedFile(file, `${job.reportCode}.${job.format}`);
    } catch (e) {
      toast.error(t("downloadFailed"), problem(e));
    } finally {
      setBusy(null);
    }
  };
  return { busy, download };
}

/**
 * Report centre (istatistik §5): the reports the server allows for this session, grouped as
 * Araştırmacı · Birim · Araştırma ve Çıktı · Resmî; runs (direct download or background job with
 * polling), the job list with `?job=<id>` deep links from notifications and e-mails, and scheduled
 * subscriptions delivered to the subscriber only.
 */
export function ReportCentre({ caps }: { caps: ReportCaps }) {
  const t = useTranslations("reports");
  const problem = useProblemMessage();
  const catalogue = useReportCatalogue();
  const [dialog, setDialog] = useState<{ report: ReportInfo; mode: ReportDialogMode } | null>(null);
  const router = useRouter();
  const pathname = usePathname();
  const params = useSearchParams();
  const raw = params.get("job");
  const deepJob = raw && UUID_RE.test(raw) ? raw : null;

  const titles = useMemo(() => new Map((catalogue.data ?? []).map((r) => [r.code, r.title])), [catalogue.data]);
  const groups = useMemo(() => {
    const list = catalogue.data ?? [];
    const known = REPORT_GROUPS.map((g) => ({ group: g as string, reports: list.filter((r) => r.group === g) }));
    const other = list.filter((r) => !isReportGroup(r.group));
    return [...known, { group: "other", reports: other }].filter((g) => g.reports.length > 0);
  }, [catalogue.data]);

  return (
    <div className="flex flex-col gap-8">
      <JobsSection titles={titles} deepJob={deepJob} />

      <section aria-labelledby="reports-catalogue" className="flex flex-col gap-4">
        <div className="flex flex-col gap-1">
          <h2 id="reports-catalogue" className="font-serif text-xl font-semibold">
            {t("catalogueTitle")}
          </h2>
          <p className="text-sm text-muted">{t("catalogueIntro")}</p>
        </div>
        {catalogue.isPending ? (
          <div className="grid gap-4 md:grid-cols-2" aria-busy="true">
            <Skeleton className="h-40" />
            <Skeleton className="h-40" />
          </div>
        ) : catalogue.isError ? (
          <Callout variant="danger">{problem(catalogue.error)}</Callout>
        ) : groups.length === 0 ? (
          <div className="rounded-lg border border-border bg-surface">
            <EmptyState icon={FileSpreadsheet} title={t("emptyTitle")} description={t("emptyBody")} />
          </div>
        ) : (
          groups.map((g) => (
            <section key={g.group} aria-labelledby={`report-group-${g.group}`} className="flex flex-col gap-3">
              <h3 id={`report-group-${g.group}`} className="text-sm font-semibold tracking-wider text-muted uppercase">
                {isReportGroup(g.group) ? t(`groups.${g.group}`) : t("groups.other")}
              </h3>
              <ul className="grid gap-4 md:grid-cols-2">
                {g.reports.map((r) => (
                  <li key={r.code}>
                    <ReportCard report={r} onOpen={(mode) => setDialog({ report: r, mode })} />
                  </li>
                ))}
              </ul>
            </section>
          ))
        )}
      </section>

      <SubscriptionsSection titles={titles} email={caps.email} />

      {dialog ? (
        <ReportDialog
          report={dialog.report}
          mode={dialog.mode}
          caps={caps}
          onClose={() => setDialog(null)}
          onDone={({ jobId }) => {
            if (jobId) router.replace(`${pathname}?job=${jobId}`, { scroll: false });
          }}
        />
      ) : null}
    </div>
  );
}

function ReportCard({ report, onOpen }: { report: ReportInfo; onOpen: (mode: ReportDialogMode) => void }) {
  const t = useTranslations("reports");
  const scopeLabel = useScopeLabel();
  return (
    <article
      aria-labelledby={`report-${report.code}`}
      className="flex h-full flex-col gap-3 rounded-lg border border-border bg-surface p-4 shadow-card sm:p-5"
    >
      <header className="flex flex-col gap-1.5">
        <div className="flex flex-wrap items-center gap-2">
          <code className="font-mono text-xs text-muted">{report.code}</code>
          {report.frozenPeriodRequired ? (
            <Badge variant="accent">
              <Snowflake aria-hidden="true" />
              {t("frozenOnly")}
            </Badge>
          ) : null}
          {report.selfOnly ? (
            <Badge variant="outline">
              <UserRound aria-hidden="true" />
              {t("selfOnly")}
            </Badge>
          ) : null}
        </div>
        <h4 id={`report-${report.code}`} className="font-serif text-base leading-6 font-semibold">
          {report.title}
        </h4>
      </header>
      <p className="flex-1 text-sm leading-6 text-muted">{report.note}</p>
      <p className="text-xs text-muted">
        {t("scopeLine", { scope: report.selfOnly ? t("scopeSelf") : scopeLabel(report.scope) })}
        {" · "}
        {report.formats.map((f) => f.toUpperCase()).join(", ")}
      </p>
      <div className="flex flex-wrap gap-2">
        <Button size="sm" onClick={() => onOpen("run")}>
          <Play aria-hidden="true" />
          {t("run")}
          <span className="sr-only">{`: ${report.title}`}</span>
        </Button>
        <Button size="sm" variant="secondary" onClick={() => onOpen("subscribe")}>
          <CalendarClock aria-hidden="true" />
          {t("subscribe")}
          <span className="sr-only">{`: ${report.title}`}</span>
        </Button>
      </div>
    </article>
  );
}

/* ---------------------------------------------------------------- jobs */

function JobsSection({ titles, deepJob }: { titles: Map<string, string>; deepJob: string | null }) {
  const t = useTranslations("reports");
  const problem = useProblemMessage();
  const instant = useInstant();
  const jobError = useJobError();
  const { busy, download } = useDownload();
  const jobs = useQuery({
    queryKey: JOBS_KEY,
    queryFn: reportsApi.jobs,
    refetchInterval: (q) => (q.state.data?.some(isActiveJob) ? POLL_MS : false),
  });
  const title = (code: string) => titles.get(code) ?? code;
  const paramsSummary = useParamsSummary();
  const target = deepJob ? jobs.data?.find((j) => j.id === deepJob) : undefined;

  const columns: Column<ReportJob>[] = [
    {
      id: "report",
      header: t("colReport"),
      cell: (j) => (
        <span className="flex min-w-0 flex-col">
          <span className="font-medium">{title(j.reportCode)}</span>
          <span className="font-mono text-xs text-muted">
            {j.reportCode} · {j.format.toUpperCase()} · {j.locale}
          </span>
          {paramsSummary(j.params) ? <span className="text-xs break-words text-muted">{paramsSummary(j.params)}</span> : null}
        </span>
      ),
    },
    {
      id: "status",
      header: t("colStatus"),
      cell: (j) => (
        <span className="flex flex-col items-start gap-1">
          <JobStatusBadge status={j.status} />
          {j.status === "FAILED" ? <span className="text-xs text-danger">{jobError(j.error)}</span> : null}
          {j.background && j.status !== "FAILED" ? <span className="text-xs text-muted">{t("backgroundJob")}</span> : null}
        </span>
      ),
    },
    {
      id: "created",
      header: t("colCreated"),
      hideBelow: "md",
      sortValue: (j) => String(j.createdAt),
      cell: (j) => <span className="whitespace-nowrap">{instant(j.createdAt)}</span>,
    },
    {
      id: "expires",
      header: t("colExpires"),
      hideBelow: "lg",
      cell: (j) => <span className="whitespace-nowrap text-muted">{instant(j.expiresAt)}</span>,
    },
  ];

  return (
    <section aria-labelledby="reports-jobs" className="flex flex-col gap-3">
      <div className="flex flex-col gap-1">
        <h2 id="reports-jobs" className="font-serif text-xl font-semibold">
          {t("jobsTitle")}
        </h2>
        <p className="text-sm text-muted">{t("jobsIntro", { days: VALID_DAYS })}</p>
      </div>
      {deepJob ? (
        <DeepLinkNotice
          job={target}
          loading={jobs.isPending}
          title={target ? title(target.reportCode) : ""}
          busy={busy === deepJob}
          onDownload={() => target && void download(target)}
          error={target?.status === "FAILED" ? jobError(target.error) : null}
        />
      ) : null}
      {jobs.isError ? <Callout variant="danger">{problem(jobs.error)}</Callout> : null}
      <DataTable
        caption={t("jobsTitle")}
        columns={columns}
        rows={jobs.data}
        loading={jobs.isPending}
        getRowId={(j) => j.id}
        empty={<p className="px-4 py-6 text-sm text-muted">{t("jobsEmpty")}</p>}
        rowActions={(j) =>
          j.status === "DONE" ? (
            <Button variant="ghost" size="sm" onClick={() => void download(j)} loading={busy === j.id}>
              <Download aria-hidden="true" />
              {t("download")}
              <span className="sr-only">{`: ${title(j.reportCode)}`}</span>
            </Button>
          ) : null
        }
      />
    </section>
  );
}

/** Target of `/panel/reports?job=<id>` (notification and e-mail links). */
function DeepLinkNotice({
  job,
  loading,
  title,
  busy,
  error,
  onDownload,
}: {
  job: ReportJob | undefined;
  loading: boolean;
  title: string;
  busy: boolean;
  error: string | null;
  onDownload: () => void;
}) {
  const t = useTranslations("reports");
  const ref = useRef<HTMLDivElement>(null);
  const found = !!job;
  useEffect(() => {
    if (found) ref.current?.focus();
  }, [found]);
  if (loading) return <Skeleton className="h-16" />;
  return (
    <div ref={ref} tabIndex={-1} aria-live="polite" className="outline-none">
      {!job ? (
        <Callout variant="warning" title={t("deepMissingTitle")}>
          {t("deepMissingBody", { days: VALID_DAYS })}
        </Callout>
      ) : job.status === "DONE" ? (
        <Callout
          variant="success"
          title={t("deepReadyTitle", { title })}
          action={
            <Button size="sm" onClick={onDownload} loading={busy}>
              <Download aria-hidden="true" />
              {t("download")}
            </Button>
          }
        >
          {t("deepReadyBody")}
        </Callout>
      ) : job.status === "FAILED" ? (
        <Callout variant="danger" title={t("deepFailedTitle", { title })}>
          {error}
        </Callout>
      ) : (
        <Callout variant="info" title={t("deepRunningTitle", { title })}>
          {t("deepRunningBody")}
        </Callout>
      )}
    </div>
  );
}

/* ---------------------------------------------------------------- subscriptions */

function SubscriptionsSection({ titles, email }: { titles: Map<string, string>; email: string }) {
  const t = useTranslations("reports");
  const tl = useTranslations("locale");
  const problem = useProblemMessage();
  const instant = useInstant();
  const queryClient = useQueryClient();
  const subs = useQuery({ queryKey: SUBSCRIPTIONS_KEY, queryFn: reportsApi.subscriptions });
  const [removing, setRemoving] = useState<ReportSubscription | null>(null);
  const active = useMemo(() => (subs.data ?? []).filter((s) => s.active), [subs.data]);
  const title = (code: string) => titles.get(code) ?? code;
  const frequency = (f: string) => (f === "WEEKLY" || f === "MONTHLY" ? t(`frequencyName.${f}`) : f);
  const localeName = (l: string) => (l === "tr" || l === "en" || l === "az" ? tl(l) : l);

  const columns: Column<ReportSubscription>[] = [
    {
      id: "report",
      header: t("colReport"),
      cell: (s) => (
        <span className="flex min-w-0 flex-col">
          <span className="font-medium">{title(s.reportCode)}</span>
          <span className="text-xs text-muted">
            {s.format.toUpperCase()} · {localeName(s.locale)}
            {s.params.period ? ` · ${t("frozenShort", { code: s.params.period })}` : ""}
          </span>
        </span>
      ),
    },
    { id: "frequency", header: t("frequency"), cell: (s) => frequency(s.frequency) },
    {
      id: "next",
      header: t("colNextRun"),
      hideBelow: "md",
      cell: (s) => <span className="whitespace-nowrap">{instant(s.nextRunAt)}</span>,
    },
    {
      id: "last",
      header: t("colLastRun"),
      hideBelow: "lg",
      cell: (s) => <span className="whitespace-nowrap text-muted">{s.lastRunAt ? instant(s.lastRunAt) : t("neverRun")}</span>,
    },
  ];

  return (
    <section aria-labelledby="reports-subscriptions" className="flex flex-col gap-3">
      <div className="flex flex-col gap-1">
        <h2 id="reports-subscriptions" className="font-serif text-xl font-semibold">
          {t("subscriptionsTitle")}
        </h2>
        <p className="text-sm text-muted">{t("subscriptionsIntro", { email })}</p>
      </div>
      {subs.isError ? <Callout variant="danger">{problem(subs.error)}</Callout> : null}
      <DataTable
        caption={t("subscriptionsTitle")}
        columns={columns}
        rows={subs.isPending ? undefined : active}
        loading={subs.isPending}
        getRowId={(s) => s.id}
        empty={<p className="px-4 py-6 text-sm text-muted">{t("subscriptionsEmpty")}</p>}
        rowActions={(s) => (
          <Button variant="ghost" size="sm" onClick={() => setRemoving(s)}>
            <Trash2 aria-hidden="true" />
            {t("unsubscribe")}
            <span className="sr-only">{`: ${title(s.reportCode)}`}</span>
          </Button>
        )}
      />
      <ConfirmDialog
        open={removing !== null}
        onOpenChange={(o) => !o && setRemoving(null)}
        title={t("unsubscribeTitle")}
        description={t("unsubscribeBody", { title: removing ? title(removing.reportCode) : "" })}
        confirmLabel={t("unsubscribe")}
        destructive
        onConfirm={async () => {
          await reportsApi.unsubscribe(removing!.id);
          toast.success(t("unsubscribed"));
          await queryClient.invalidateQueries({ queryKey: SUBSCRIPTIONS_KEY });
        }}
      />
    </section>
  );
}
