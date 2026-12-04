"use client";

import { useQuery, useQueryClient } from "@tanstack/react-query";
import { Activity, RefreshCw, Undo2, UsersRound } from "lucide-react";
import { useTranslations } from "next-intl";
import { useId, useState } from "react";
import { ConfirmDialog } from "@/components/ui/alert-dialog";
import { Badge } from "@/components/ui/badge";
import { Button } from "@/components/ui/button";
import { Callout } from "@/components/ui/callout";
import { Card, CardContent, CardDescription, CardHeader, CardTitle } from "@/components/ui/card";
import { DataTable, type Column } from "@/components/ui/data-table";
import { EmptyState } from "@/components/ui/empty-state";
import { Label } from "@/components/ui/label";
import { Select } from "@/components/ui/select";
import { Skeleton } from "@/components/ui/skeleton";
import { toast } from "@/components/ui/toast";
import { Link } from "@/i18n/navigation";
import { isApiError } from "@/lib/api/errors";
import { mawApi } from "@/lib/api/endpoints";
import type { MawRequestRow } from "@/lib/api/types";
import { useInstant } from "@/lib/use-format";
import { useProblemMessage } from "@/lib/use-messages";
import { shortId } from "@/lib/utils";

const STATUSES = ["ALL", "QUEUED", "RUNNING", "FETCHED", "PROCESSED", "FAILED", "CANCELLED"] as const;
type StatusFilter = (typeof STATUSES)[number];
const VARIANT: Record<string, "accent" | "success" | "danger" | "neutral" | "warning"> = {
  QUEUED: "neutral",
  RUNNING: "accent",
  FETCHED: "accent",
  PROCESSED: "success",
  FAILED: "danger",
  CANCELLED: "warning",
};

function flatEntries(value: unknown, prefix = ""): [string, string][] {
  if (value === null || value === undefined) return [[prefix, "—"]];
  if (typeof value !== "object") return [[prefix, String(value)]];
  if (Array.isArray(value)) return [[prefix, value.map((v) => (typeof v === "object" ? JSON.stringify(v) : String(v))).join(", ")]];
  return Object.entries(value as Record<string, unknown>).flatMap(([k, v]) => flatEntries(v, prefix ? `${prefix}.${k}` : k));
}

export function MawAdmin() {
  const t = useTranslations("maw");
  const ts = useTranslations("inbox.harvestStatus");
  const instant = useInstant();
  const problem = useProblemMessage();
  const queryClient = useQueryClient();
  const statusId = useId();
  const [status, setStatus] = useState<StatusFilter>("ALL");
  const [registerOpen, setRegisterOpen] = useState(false);
  const [registerResult, setRegisterResult] = useState<Record<string, unknown> | null>(null);
  const [undoing, setUndoing] = useState<string | null>(null);

  const health = useQuery({ queryKey: ["admin", "maw", "health"], queryFn: mawApi.health, retry: false });
  const requests = useQuery({
    queryKey: ["admin", "maw", "requests", status],
    queryFn: () => mawApi.requests(status === "ALL" ? undefined : status),
    refetchInterval: 30_000,
  });

  const statusLabel = (s: string) => (STATUSES.includes(s as StatusFilter) && s !== "ALL" ? ts(s as "QUEUED") : s);

  const columns: Column<MawRequestRow>[] = [
    {
      id: "updated",
      header: t("colUpdated"),
      sortValue: (r) => String(r.updatedAt ?? ""),
      cell: (r) => <span className="whitespace-nowrap">{instant(r.updatedAt)}</span>,
    },
    {
      id: "person",
      header: t("colPerson"),
      cell: (r) => (
        <Link href={`/panel/admin/people/${r.personId}`} className="font-mono text-xs text-accent hover:underline" title={r.personId}>
          {shortId(r.personId)}
        </Link>
      ),
    },
    {
      id: "status",
      header: t("colStatus"),
      sortValue: (r) => r.status,
      cell: (r) => <Badge variant={VARIANT[r.status] ?? "neutral"}>{statusLabel(r.status)}</Badge>,
    },
    { id: "priority", header: t("colPriority"), hideBelow: "md", cell: (r) => r.priority ?? "—" },
    { id: "attempts", header: t("colAttempts"), hideBelow: "lg", sortValue: (r) => r.processAttempts ?? 0, cell: (r) => r.processAttempts ?? 0 },
    {
      id: "batch",
      header: t("colBatch"),
      hideBelow: "md",
      cell: (r) => (r.batchId ? <code className="font-mono text-xs" title={r.batchId}>{shortId(r.batchId)}</code> : <span className="text-muted">{"—"}</span>),
    },
    {
      id: "error",
      header: t("colError"),
      hideBelow: "lg",
      cell: (r) => (r.error ? <span className="line-clamp-2 text-xs text-danger">{r.error}</span> : null),
    },
  ];

  const healthError = health.error;
  return (
    <div className="flex flex-col gap-6">
      <div className="grid gap-6 lg:grid-cols-2">
        <Card>
          <CardHeader className="sm:flex-row sm:items-start sm:justify-between sm:gap-4">
            <div className="flex flex-col gap-1">
              <CardTitle className="flex items-center gap-2">
                <Activity className="size-4 text-muted" aria-hidden="true" />
                {t("healthTitle")}
              </CardTitle>
              <CardDescription>{t("healthDescription")}</CardDescription>
            </div>
            <Button variant="ghost" size="sm" onClick={() => health.refetch()} loading={health.isFetching}>
              <RefreshCw aria-hidden="true" />
              {t("refresh")}
            </Button>
          </CardHeader>
          <CardContent>
            {health.isPending ? (
              <Skeleton className="h-24" />
            ) : healthError ? (
              <Callout variant={isApiError(healthError) && healthError.code.startsWith("maw_") ? "warning" : "danger"} title={t("healthDown")}>
                {problem(healthError)}
              </Callout>
            ) : (
              <dl className="grid gap-x-6 gap-y-2 text-sm sm:grid-cols-2">
                <div className="flex items-center gap-2 sm:col-span-2">
                  <Badge variant="success">{t("healthUp")}</Badge>
                </div>
                {flatEntries(health.data).map(([k, v]) => (
                  <div key={k} className="flex min-w-0 flex-col">
                    <dt className="font-mono text-xs text-muted">{k}</dt>
                    <dd className="truncate" title={v}>
                      {v}
                    </dd>
                  </div>
                ))}
              </dl>
            )}
          </CardContent>
        </Card>

        <Card>
          <CardHeader>
            <CardTitle className="flex items-center gap-2">
              <UsersRound className="size-4 text-muted" aria-hidden="true" />
              {t("registerTitle")}
            </CardTitle>
            <CardDescription>{t("registerDescription")}</CardDescription>
          </CardHeader>
          <CardContent className="flex flex-col gap-4">
            <div>
              <Button onClick={() => setRegisterOpen(true)}>{t("registerAction")}</Button>
            </div>
            {registerResult ? (
              <Callout variant="success" title={t("registerDone")}>
                <dl className="grid gap-x-4 gap-y-1 text-xs sm:grid-cols-2">
                  {flatEntries(registerResult).map(([k, v]) => (
                    <div key={k} className="flex gap-2">
                      <dt className="font-mono text-muted">{k}</dt>
                      <dd className="truncate">{v}</dd>
                    </div>
                  ))}
                </dl>
              </Callout>
            ) : null}
          </CardContent>
        </Card>
      </div>

      <section className="flex flex-col gap-3" aria-labelledby={`${statusId}-title`}>
        <div className="flex flex-col gap-3 sm:flex-row sm:items-end sm:justify-between">
          <div className="flex flex-col gap-1">
            <h2 id={`${statusId}-title`} className="font-serif text-lg font-semibold">
              {t("requestsTitle")}
            </h2>
            <p className="text-sm text-muted">{t("requestsDescription")}</p>
          </div>
          <div className="flex w-full max-w-xs flex-col gap-1.5">
            <Label htmlFor={statusId}>{t("statusFilter")}</Label>
            <Select<StatusFilter>
              id={statusId}
              value={status}
              onValueChange={setStatus}
              options={STATUSES.map((s) => ({ value: s, label: s === "ALL" ? t("allStatuses") : statusLabel(s) }))}
            />
          </div>
        </div>
        {requests.isError ? <Callout variant="danger">{problem(requests.error)}</Callout> : null}
        <DataTable
          caption={t("requestsCaption")}
          columns={columns}
          rows={requests.data}
          getRowId={(r) => r.id}
          loading={requests.isPending}
          empty={<EmptyState icon={Activity} title={t("requestsEmpty")} />}
          rowActions={(r) =>
            r.batchId ? (
              <Button variant="ghost" size="icon-sm" aria-label={t("undoBatchFor", { batch: shortId(r.batchId) })} onClick={() => setUndoing(r.batchId)}>
                <Undo2 aria-hidden="true" />
              </Button>
            ) : null
          }
        />
      </section>

      <ConfirmDialog
        open={registerOpen}
        onOpenChange={setRegisterOpen}
        title={t("registerTitle")}
        description={t("registerConfirm")}
        confirmLabel={t("registerAction")}
        onConfirm={async () => {
          const result = await mawApi.register();
          setRegisterResult(result);
          toast.success(t("registerDone"));
          await queryClient.invalidateQueries({ queryKey: ["admin", "maw"] });
        }}
      />
      <ConfirmDialog
        open={!!undoing}
        onOpenChange={(o) => !o && setUndoing(null)}
        title={t("undoTitle")}
        description={undoing ? t("undoDescription", { batch: shortId(undoing) }) : ""}
        confirmLabel={t("undoConfirm")}
        destructive
        requireReason
        onConfirm={async (reason) => {
          if (!undoing) return;
          const result = await mawApi.undoBatch(undoing, reason);
          toast.success(t("undone", { count: result.undone }));
          await queryClient.invalidateQueries({ queryKey: ["admin", "maw", "requests"] });
        }}
      />
    </div>
  );
}
