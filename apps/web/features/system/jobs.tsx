"use client";

import { keepPreviousData, useQuery } from "@tanstack/react-query";
import { ListChecks, RefreshCw } from "lucide-react";
import { useTranslations } from "next-intl";
import { useId, useState } from "react";
import { Badge } from "@/components/ui/badge";
import { Button } from "@/components/ui/button";
import { DataTable, type Column } from "@/components/ui/data-table";
import { EmptyState } from "@/components/ui/empty-state";
import { Label } from "@/components/ui/label";
import { Select } from "@/components/ui/select";
import { Tabs, TabsContent, TabsList, TabsTrigger } from "@/components/ui/tabs";
import { Link } from "@/i18n/navigation";
import { opsApi } from "@/lib/api/endpoints";
import { JOB_TYPES, OPS_JOB_STATES, TERMINAL_JOB_STATES, type AgentJob, type OpsJob } from "@/lib/api/system-types";
import { useInstant } from "@/lib/use-format";
import { AgentNotice, ErrorExplanation, JobStateBadge, OPS_KEY, secondsBetween, useDuration, useOperationLabel } from "./shared";

const SIZE = 20;
const AGENT_STATES = ["QUEUED", "RUNNING", "SUCCEEDED", "FAILED", "CANCELLED", "ROLLED_BACK"] as const;

function useFilterOptions(states: readonly string[]) {
  const t = useTranslations("system.jobs");
  const ts = useTranslations("system.states");
  const op = useOperationLabel();
  return {
    states: [{ value: "all", label: t("all") }, ...states.map((s) => ({ value: s, label: ts(s as Parameters<typeof ts>[0]) }))],
    types: [{ value: "all", label: t("all") }, ...JOB_TYPES.map((j) => ({ value: j, label: op(j) }))],
  };
}

function Filters({
  states,
  state,
  type,
  onState,
  onType,
}: {
  states: readonly string[];
  state: string;
  type: string;
  onState: (v: string) => void;
  onType: (v: string) => void;
}) {
  const t = useTranslations("system.jobs");
  const ids = { state: useId(), type: useId() };
  const options = useFilterOptions(states);
  return (
    <div className="grid gap-3 sm:grid-cols-2 lg:max-w-xl">
      <div className="flex flex-col gap-1.5">
        <Label htmlFor={ids.state}>{t("filterState")}</Label>
        <Select id={ids.state} value={state} onValueChange={onState} options={options.states} />
      </div>
      <div className="flex flex-col gap-1.5">
        <Label htmlFor={ids.type}>{t("filterType")}</Label>
        <Select id={ids.type} value={type} onValueChange={onType} options={options.types} />
      </div>
    </div>
  );
}

/** Job centre (kurulum-yonetimi §5.7): API job records and the agent's own list (incl. break-glass CLI jobs). */
export function SystemJobs() {
  const t = useTranslations("system.jobs");
  return (
    <Tabs defaultValue="records">
      <TabsList>
        <TabsTrigger value="records">{t("tabRecords")}</TabsTrigger>
        <TabsTrigger value="agent">{t("tabAgent")}</TabsTrigger>
      </TabsList>
      <TabsContent value="records">
        <RecordsTab />
      </TabsContent>
      <TabsContent value="agent">
        <AgentTab />
      </TabsContent>
    </Tabs>
  );
}

function RecordsTab() {
  const t = useTranslations("system.jobs");
  const tc = useTranslations("system.common");
  const op = useOperationLabel();
  const instant = useInstant();
  const duration = useDuration();
  const [state, setState] = useState("all");
  const [type, setType] = useState("all");
  const [page, setPage] = useState(0);
  const jobs = useQuery({
    queryKey: [...OPS_KEY, "jobs", { state, type, page }],
    queryFn: () => opsApi.jobs({ state: state === "all" ? undefined : state, type: type === "all" ? undefined : type, page, size: SIZE }),
    placeholderData: keepPreviousData,
    refetchInterval: (q) => (q.state.data?.items.some((j) => !TERMINAL_JOB_STATES.includes(j.state)) ? 5000 : 30_000),
  });

  const columns: Column<OpsJob>[] = [
    {
      id: "operation",
      header: t("colOperation"),
      cell: (j) => (
        <Link
          href={`/panel/admin/system/jobs/${j.id}`}
          className="font-medium text-accent underline-offset-4 hover:underline"
          aria-label={t("openLabel", { operation: op(j.type, j.params) })}
        >
          {op(j.type, j.params)}
        </Link>
      ),
    },
    {
      id: "state",
      header: t("colState"),
      cell: (j) => (
        <div className="flex flex-wrap gap-1.5">
          <JobStateBadge state={j.state} />
          {j.cancelRequestedAt && !TERMINAL_JOB_STATES.includes(j.state) ? <Badge variant="outline">{t("cancelRequested")}</Badge> : null}
        </div>
      ),
    },
    { id: "by", header: t("colRequestedBy"), hideBelow: "sm", cell: (j) => j.requestedByName ?? "–" },
    { id: "at", header: t("colRequestedAt"), hideBelow: "md", cell: (j) => instant(j.requestedAt) },
    {
      id: "duration",
      header: t("colDuration"),
      hideBelow: "lg",
      cell: (j) => (j.startedAt ? duration(secondsBetween(j.startedAt, j.finishedAt)) : "–"),
    },
  ];

  return (
    <div className="flex flex-col gap-4">
      <AgentNotice data={jobs.data} />
      <div className="flex flex-wrap items-end justify-between gap-3">
        <Filters
          states={OPS_JOB_STATES}
          state={state}
          type={type}
          onState={(v) => {
            setState(v);
            setPage(0);
          }}
          onType={(v) => {
            setType(v);
            setPage(0);
          }}
        />
        <Button variant="secondary" size="sm" onClick={() => void jobs.refetch()} loading={jobs.isFetching}>
          <RefreshCw aria-hidden="true" />
          {tc("refresh")}
        </Button>
      </div>
      {jobs.isError ? (
        <ErrorExplanation error={jobs.error} />
      ) : (
        <DataTable
          caption={t("caption")}
          columns={columns}
          rows={jobs.data?.items}
          getRowId={(j) => j.id}
          loading={jobs.isPending}
          empty={<EmptyState icon={ListChecks} title={t("empty")} description={t("emptyBody")} className="py-8" />}
          pagination={jobs.data ? { page, size: SIZE, total: jobs.data.total, onPageChange: setPage } : undefined}
        />
      )}
    </div>
  );
}

function AgentTab() {
  const t = useTranslations("system.jobs");
  const tc = useTranslations("system.common");
  const op = useOperationLabel();
  const instant = useInstant();
  const duration = useDuration();
  const [state, setState] = useState("all");
  const [type, setType] = useState("all");
  const [limit, setLimit] = useState(50);
  const jobs = useQuery({
    queryKey: [...OPS_KEY, "agent-jobs", { state, type, limit }],
    queryFn: () => opsApi.agentJobs({ state: state === "all" ? undefined : state, type: type === "all" ? undefined : type, limit }),
    placeholderData: keepPreviousData,
    retry: false,
  });
  const source = (s: string | null | undefined) => (s === "panel" ? t("source.panel") : s === "cli" ? t("source.cli") : t("source.other"));

  const columns: Column<AgentJob>[] = [
    {
      id: "operation",
      header: t("colOperation"),
      cell: (j) => (
        <div className="flex flex-col">
          <span className="font-medium">{op(j.type, j.params)}</span>
          <span className="font-mono text-xs text-muted break-all">{j.id}</span>
        </div>
      ),
    },
    { id: "state", header: t("colState"), cell: (j) => <JobStateBadge state={j.state} /> },
    {
      id: "source",
      header: t("colSource"),
      hideBelow: "sm",
      cell: (j) => <Badge variant={j.source === "cli" ? "warning" : "neutral"}>{source(j.source)}</Badge>,
    },
    { id: "at", header: t("colRequestedAt"), hideBelow: "md", cell: (j) => (j.createdAt ? instant(j.createdAt) : "–") },
    {
      id: "duration",
      header: t("colDuration"),
      hideBelow: "lg",
      cell: (j) => (j.startedAt ? duration(secondsBetween(j.startedAt, j.finishedAt)) : "–"),
    },
  ];

  return (
    <div className="flex flex-col gap-4">
      <p className="text-sm text-muted">{t("agentHint")}</p>
      <div className="flex flex-wrap items-end justify-between gap-3">
        <Filters states={AGENT_STATES} state={state} type={type} onState={setState} onType={setType} />
        <Button variant="secondary" size="sm" onClick={() => void jobs.refetch()} loading={jobs.isFetching}>
          <RefreshCw aria-hidden="true" />
          {tc("refresh")}
        </Button>
      </div>
      {jobs.isError ? (
        <ErrorExplanation error={jobs.error} variant="warning" />
      ) : (
        <>
          <DataTable
            caption={t("agentCaption")}
            columns={columns}
            rows={jobs.data?.jobs}
            getRowId={(j) => j.id}
            loading={jobs.isPending}
            empty={<EmptyState icon={ListChecks} title={t("empty")} description={t("emptyBody")} className="py-8" />}
          />
          {jobs.data && jobs.data.jobs.length >= limit && limit < 200 ? (
            <div>
              <Button variant="secondary" size="sm" onClick={() => setLimit((l) => Math.min(l * 2, 200))} loading={jobs.isFetching}>
                {t("loadMore")}
              </Button>
            </div>
          ) : null}
        </>
      )}
    </div>
  );
}
