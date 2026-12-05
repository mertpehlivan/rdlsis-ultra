"use client";

import { keepPreviousData, useQuery } from "@tanstack/react-query";
import { FileText, History, Link2, ListFilter, Undo2, Users } from "lucide-react";
import { useLocale, useTranslations } from "next-intl";
import { useId, useState } from "react";
import { Badge } from "@/components/ui/badge";
import { Button } from "@/components/ui/button";
import { Callout } from "@/components/ui/callout";
import { Card, CardContent, CardDescription, CardHeader, CardTitle } from "@/components/ui/card";
import { Input } from "@/components/ui/input";
import { Label } from "@/components/ui/label";
import { Select } from "@/components/ui/select";
import { Skeleton } from "@/components/ui/skeleton";
import { Link } from "@/i18n/navigation";
import { importApi, opsApi } from "@/lib/api/endpoints";
import { ISSUE_SEVERITIES, type ImportOverview, type ImportReport, type ImportSession } from "@/lib/api/import-types";
import { issueHref } from "@/lib/import-wizard";
import { useInstant } from "@/lib/use-format";
import { IMPORT_KEY, ReportZipButton, Rows, SeverityBadge, useCount, useImportRefresh, useSeverityLabel } from "./import-common";
import { DiffTable, IssueOverview, PhaseCounts, UnexplainedBanner } from "./import-plan";
import { ActionError } from "./lock";
import { ActionDialog, ErrorExplanation, JobStateBadge, OPS_KEY, ReasonField, reasonProblem } from "./shared";

const PAGE_SIZE = 50;

export function ReportStep({ data, session }: { data: ImportOverview; session: ImportSession }) {
  const t = useTranslations("system.import.report");
  const count = useCount();
  const m = session.migrate;
  const report = useQuery({
    queryKey: [...IMPORT_KEY, "report", session.id, session.updatedAt],
    queryFn: () => importApi.report(session.id),
    enabled: !!m,
  });

  if (!m) return <p className="text-sm text-muted">{t("notMigrated")}</p>;
  if (report.isPending) {
    return (
      <div className="flex flex-col gap-4" aria-busy="true">
        <Skeleton className="h-40" />
        <Skeleton className="h-72" />
      </div>
    );
  }
  if (report.isError) return <ErrorExplanation error={report.error} />;
  const r = report.data;

  return (
    <div className="flex flex-col gap-6">
      <Card>
        <CardHeader>
          <CardTitle className="flex items-center gap-2">
            <FileText className="size-5 text-accent" aria-hidden="true" />
            {t("title")}
          </CardTitle>
          <CardDescription>{t("description")}</CardDescription>
        </CardHeader>
        <CardContent className="flex flex-col gap-4 text-sm">
          <div className="flex flex-wrap items-center gap-2">
            <Badge variant={r.migrated ? "success" : "warning"}>{r.migrated ? t("migrated") : t("notComplete")}</Badge>
            {session.state === "ROLLED_BACK" ? <Badge variant="warning">{t("rolledBack")}</Badge> : null}
          </div>
          {m.state === "SUCCEEDED" || m.state === "FAILED" ? (
            <ReportZipButton job={m} label={t("download")} fallbackName={`rdlultra-import-migrate-${m.agentJobId ?? m.id}.zip`} />
          ) : null}
          <UnexplainedBanner diff={r.diff} />
        </CardContent>
      </Card>

      <div className="grid gap-6 lg:grid-cols-2">
        <AccountsCard report={r} />
        <Card>
          <CardHeader>
            <CardTitle className="flex items-center gap-2">
              <Link2 className="size-5 text-accent" aria-hidden="true" />
              {t("redirectsTitle")}
            </CardTitle>
            <CardDescription>{t("redirectsDescription")}</CardDescription>
          </CardHeader>
          <CardContent className="flex flex-col gap-3 text-sm">
            <p>{t("redirectsCount", { count: r.redirects?.count ?? 0 })}</p>
            {(r.redirects?.sample ?? []).length > 0 ? (
              <ul className="flex flex-col gap-1 font-mono text-xs">
                {(r.redirects?.sample ?? []).map((s) => (
                  <li key={`${s.from}>${s.to}`} className="break-all">
                    {s.from} <span aria-hidden="true">→</span>
                    <span className="sr-only">{t("redirectsTo")}</span> {s.to}
                  </li>
                ))}
              </ul>
            ) : null}
            <div>
              <Button asChild size="sm" variant="secondary">
                <Link href="/panel/admin/publicsite/redirects">{t("redirectsOpen")}</Link>
              </Button>
            </div>
            <h3 className="mt-2 font-medium">{t("baselineTitle")}</h3>
            <p className="text-xs text-muted">{t("baselineDescription")}</p>
            <Rows
              rows={[
                [t("baselineSeeded"), count(r.baseline?.seeded)],
                [t("baselinePeople"), count(r.baseline?.people)],
              ]}
            />
          </CardContent>
        </Card>
      </div>

      <Card>
        <CardHeader>
          <CardTitle>{t("diffTitle")}</CardTitle>
        </CardHeader>
        <CardContent>
          <DiffTable diff={r.diff} />
        </CardContent>
      </Card>
      <Card>
        <CardHeader>
          <CardTitle>{t("countsTitle")}</CardTitle>
        </CardHeader>
        <CardContent className="flex flex-col gap-4">
          <IssueOverview issues={r.issues} />
          <PhaseCounts counts={r.counts} />
        </CardContent>
      </Card>

      <IssuesTable sessionId={session.id} />
      <RollbackCard data={data} session={session} report={r} />
    </div>
  );
}

function AccountsCard({ report }: { report: ImportReport }) {
  const t = useTranslations("system.import.report");
  const count = useCount();
  const a = report.accounts;
  return (
    <Card>
      <CardHeader>
        <CardTitle className="flex items-center gap-2">
          <Users className="size-5 text-accent" aria-hidden="true" />
          {t("accountsTitle")}
        </CardTitle>
        <CardDescription>{t("accountsDescription")}</CardDescription>
      </CardHeader>
      <CardContent className="flex flex-col gap-3 text-sm">
        <Rows
          rows={[
            [t("accountsActive"), count(a?.active)],
            [t("accountsPasswordsKept"), count(a?.passwordsKept)],
            [t("accountsInvited"), count(a?.invited)],
            [t("accountsDisabled"), count(a?.disabled)],
          ]}
        />
        {(a?.invited ?? 0) > 0 ? <Callout variant="info">{t("invitedNote")}</Callout> : null}
        <div className="flex flex-wrap gap-2">
          <Button asChild size="sm" variant="secondary">
            <Link href="/panel/admin/users">{t("openUsers")}</Link>
          </Button>
          <Button asChild size="sm" variant="ghost">
            <Link href="/panel/admin/system/config">{t("openMail")}</Link>
          </Button>
        </div>
      </CardContent>
    </Card>
  );
}

/* ---------- issues (paged) ---------- */

const ALL = "all";

function IssuesTable({ sessionId }: { sessionId: string }) {
  const t = useTranslations("system.import.report");
  const ti = useTranslations("system.import.issues");
  const severityLabel = useSeverityLabel();
  const id = useId();
  const [severity, setSeverity] = useState<string>(ALL);
  const [codeInput, setCodeInput] = useState("");
  const [code, setCode] = useState("");
  const [page, setPage] = useState(0);
  const issues = useQuery({
    queryKey: [...IMPORT_KEY, "issues", sessionId, severity, code, page],
    queryFn: () =>
      importApi.issues(sessionId, { severity: severity === ALL ? undefined : severity, code: code || undefined, page, size: PAGE_SIZE }),
    placeholderData: keepPreviousData,
  });
  const d = issues.data;
  const pages = d ? Math.max(Math.ceil(d.total / (d.size || PAGE_SIZE)), 1) : 1;

  return (
    <Card>
      <CardHeader>
        <CardTitle className="flex items-center gap-2">
          <ListFilter className="size-5 text-accent" aria-hidden="true" />
          {t("issuesTitle")}
        </CardTitle>
        <CardDescription>{t("issuesDescription")}</CardDescription>
      </CardHeader>
      <CardContent className="flex flex-col gap-4 text-sm">
        <form
          className="flex flex-wrap items-end gap-3"
          onSubmit={(e) => {
            e.preventDefault();
            setCode(codeInput.trim());
            setPage(0);
          }}
        >
          <div className="flex w-52 flex-col gap-1.5">
            <Label htmlFor={`${id}-sev`}>{ti("severity")}</Label>
            <Select
              id={`${id}-sev`}
              value={severity}
              onValueChange={(v) => {
                setSeverity(v);
                setPage(0);
              }}
              options={[{ value: ALL, label: t("allSeverities") }, ...ISSUE_SEVERITIES.map((s) => ({ value: s, label: severityLabel(s) }))]}
            />
          </div>
          <div className="flex w-64 flex-col gap-1.5">
            <Label htmlFor={`${id}-code`}>{ti("code")}</Label>
            <Input id={`${id}-code`} value={codeInput} onChange={(e) => setCodeInput(e.target.value)} spellCheck={false} className="font-mono" />
          </div>
          <Button type="submit" variant="secondary">
            {t("filter")}
          </Button>
        </form>

        {issues.isPending ? (
          <Skeleton className="h-40" />
        ) : issues.isError ? (
          <ErrorExplanation error={issues.error} />
        ) : d && d.items.length === 0 ? (
          <p className="text-muted">{t("issuesEmpty")}</p>
        ) : d ? (
          <>
            <div className="overflow-x-auto" aria-busy={issues.isFetching || undefined}>
              <table className="w-full text-sm">
                <caption className="sr-only">{t("issuesTitle")}</caption>
                <thead>
                  <tr className="text-xs text-muted">
                    <th scope="col" className="py-1.5 text-start font-medium">
                      {ti("severity")}
                    </th>
                    <th scope="col" className="py-1.5 text-start font-medium">
                      {ti("entity")}
                    </th>
                    <th scope="col" className="py-1.5 text-start font-medium">
                      {ti("code")}
                    </th>
                    <th scope="col" className="py-1.5 text-start font-medium">
                      {t("colDetail")}
                    </th>
                    <th scope="col" className="py-1.5 text-start font-medium">
                      {t("colRecord")}
                    </th>
                  </tr>
                </thead>
                <tbody>
                  {d.items.map((it, i) => {
                    const href = issueHref(it.link);
                    return (
                      <tr key={`${d.page}-${i}`} className="border-t border-border align-top">
                        <td className="py-2">
                          <SeverityBadge severity={it.severity} />
                        </td>
                        <td className="py-2 font-mono text-xs">
                          {it.entity}
                          {it.oldId ? <span className="block text-muted">#{it.oldId}</span> : null}
                        </td>
                        <td className="py-2 font-mono text-xs break-all">
                          {it.code}
                          {it.field ? <span className="block text-muted">{it.field}</span> : null}
                        </td>
                        <td className="py-2 text-xs break-words">
                          {it.detail ?? "–"}
                          {it.raw ? <span className="mt-0.5 block font-mono text-muted break-all">{it.raw}</span> : null}
                        </td>
                        <td className="py-2 text-xs">
                          {href ? (
                            <Link href={href} className="font-medium text-accent underline-offset-4 hover:underline">
                              {t("openRecord")}
                            </Link>
                          ) : (
                            "–"
                          )}
                        </td>
                      </tr>
                    );
                  })}
                </tbody>
              </table>
            </div>
            <nav className="flex flex-wrap items-center justify-between gap-2" aria-label={t("pagination")}>
              <p className="text-xs text-muted">{t("pageInfo", { page: d.page + 1, pages, total: d.total })}</p>
              <div className="flex gap-2">
                <Button size="sm" variant="secondary" disabled={page === 0} onClick={() => setPage((p) => Math.max(p - 1, 0))}>
                  {t("previous")}
                </Button>
                <Button size="sm" variant="secondary" disabled={page + 1 >= pages} onClick={() => setPage((p) => p + 1)}>
                  {t("next")}
                </Button>
              </div>
            </nav>
          </>
        ) : null}
      </CardContent>
    </Card>
  );
}

/* ---------- rollback = backup.restore of the pre-migration backup (four-eyes) ---------- */

function RollbackCard({ data, session, report }: { data: ImportOverview; session: ImportSession; report: ImportReport }) {
  const t = useTranslations("system.import.rollback");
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
  const rb = report.rollback;
  const backup = rb?.backup ?? report.backupId ?? null;
  const targetTime = rb?.targetTime ?? null;
  const request = session.rollback ?? (rb?.approval ? { id: rb.approval.id, state: rb.approval.state } : null);
  const phrase = [tr("confirmWord"), data.shortName?.trim()].filter(Boolean).join(" ");
  const norm = (v: string) => v.trim().replace(/\s+/g, " ").toLocaleUpperCase(locale);
  const matches = typed.trim() !== "" && norm(typed) === norm(phrase);
  const fourEyes = policy.data?.fourEyes ?? true;
  const open = request && (request.state === "PENDING_APPROVAL" || !["REJECTED", "EXPIRED", "WITHDRAWN", "CANCELLED", "FAILED", "SUBMIT_FAILED"].includes(request.state));

  const submit = async () => {
    setTouched(true);
    if (!backup || !targetTime || reasonProblem(reason, "required") || !matches) return;
    setPending(true);
    setError(null);
    try {
      await opsApi.requestApproval({ type: "backup.restore", params: { backup, targetTime }, reason: reason.trim(), confirmation: typed });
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
    <Card>
      <CardHeader>
        <CardTitle className="flex items-center gap-2">
          <Undo2 className="size-5 text-accent" aria-hidden="true" />
          {t("title")}
        </CardTitle>
        <CardDescription>{t("description")}</CardDescription>
      </CardHeader>
      <CardContent className="flex flex-col gap-4 text-sm">
        {backup ? (
          <Rows
            rows={[
              [t("backup"), <span key="b" className="font-mono text-xs break-all">{backup}</span>],
              ...(targetTime ? [[t("point"), instant(targetTime)] as [string, string]] : []),
            ]}
          />
        ) : null}
        {request ? (
          <Callout
            variant={open ? "warning" : "info"}
            title={t("requestTitle")}
            action={
              <div className="flex flex-wrap gap-2">
                <Button asChild size="sm" variant="secondary">
                  <Link href="/panel/admin/system/approvals">{tr("openApprovals")}</Link>
                </Button>
                <Button asChild size="sm" variant="ghost">
                  <Link href={`/panel/admin/system/jobs/${request.id}`}>{t("viewJob")}</Link>
                </Button>
              </div>
            }
          >
            <span className="flex flex-wrap items-center gap-2">
              <JobStateBadge state={request.state} />
              {rb?.approval?.expiresAt && request.state === "PENDING_APPROVAL" ? t("expires", { time: instant(rb.approval.expiresAt) }) : null}
            </span>
          </Callout>
        ) : null}
        {session.state === "ROLLED_BACK" ? (
          <Callout variant="success">{t("done")}</Callout>
        ) : !rb?.available || !backup || !targetTime ? (
          <p className="text-muted">{t("unavailable")}</p>
        ) : open ? null : (
          <form
            className="flex flex-col gap-4"
            onSubmit={(e) => {
              e.preventDefault();
              void submit();
            }}
          >
            <Callout variant="warning" title={t("consequencesTitle")}>
              <ul className="flex list-disc flex-col gap-1 ps-5">
                <li>{t("consequenceData")}</li>
                <li>{t("consequenceAfter")}</li>
                <li>{fourEyes ? tr("fourEyesOn") : tr("fourEyesOff")}</li>
              </ul>
            </Callout>
            <ReasonField value={reason} onChange={setReason} mode="required" showError={touched} />
            <div className="flex max-w-md flex-col gap-1.5">
              <Label htmlFor={`${id}-confirm`} required>
                {tr("confirmLabel", { phrase })}
              </Label>
              <Input
                id={`${id}-confirm`}
                value={typed}
                autoComplete="off"
                spellCheck={false}
                onChange={(e) => setTyped(e.target.value)}
                aria-required
                aria-invalid={typed !== "" && !matches ? true : undefined}
                aria-describedby={`${id}-confirm-hint`}
              />
              <p id={`${id}-confirm-hint`} className={typed !== "" && !matches ? "text-xs font-medium text-danger" : "text-xs text-muted"}>
                {typed !== "" && !matches ? tr("confirmMismatch") : tr("confirmHint")}
              </p>
            </div>
            {error ? <ActionError error={error} /> : null}
            <div>
              <Button type="submit" variant="danger" loading={pending} disabled={!matches}>
                {t("submit")}
              </Button>
            </div>
          </form>
        )}
      </CardContent>
    </Card>
  );
}

/* ---------- close the session ---------- */

export function CloseSessionButton({ session, variant = "secondary" }: { session: ImportSession; variant?: "secondary" | "danger" }) {
  const t = useTranslations("system.import.close");
  const refresh = useImportRefresh();
  const [open, setOpen] = useState(false);
  if (session.state === "CLOSED" || session.state === "MIGRATING") return null;
  return (
    <>
      <Button size="sm" variant={variant} onClick={() => setOpen(true)}>
        <History aria-hidden="true" />
        {t("button")}
      </Button>
      <ActionDialog
        open={open}
        onOpenChange={setOpen}
        title={t("title")}
        description={t("description")}
        reason="required"
        destructive={session.state !== "MIGRATED" && session.state !== "ROLLED_BACK"}
        confirmLabel={t("confirm")}
        renderError={(e) => <ActionError error={e} />}
        onConfirm={async (reason) => {
          await importApi.close(session.id, reason ?? "");
          await refresh();
        }}
      >
        <ul className="flex list-disc flex-col gap-1 ps-5 text-sm">
          <li>{t("consequenceCleanup")}</li>
          <li>{t("consequenceSecrets")}</li>
          <li>{session.state === "MIGRATED" ? t("consequenceKeep") : t("consequenceNoData")}</li>
        </ul>
      </ActionDialog>
    </>
  );
}
