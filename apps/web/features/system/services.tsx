"use client";

import { useQuery, useQueryClient } from "@tanstack/react-query";
import { RefreshCw, RotateCcw, ScrollText, Server } from "lucide-react";
import { useFormatter, useTranslations } from "next-intl";
import { useId, useRef, useState } from "react";
import { Button } from "@/components/ui/button";
import { Callout } from "@/components/ui/callout";
import { DataTable, type Column } from "@/components/ui/data-table";
import { EmptyState } from "@/components/ui/empty-state";
import { Label } from "@/components/ui/label";
import { Switch } from "@/components/ui/switch";
import { opsApi } from "@/lib/api/endpoints";
import type { AgentService, OpsJob } from "@/lib/api/system-types";
import { useInstant } from "@/lib/use-format";
import { ActionError } from "./lock";
import { LogViewer } from "./log-viewer";
import { ActionDialog, AgentNotice, ErrorExplanation, HealthBadge, JobStartedNotice, OPS_KEY, imageVersion, useBytes } from "./shared";

/** Services and logs (kurulum-yonetimi §5.5). */
export function SystemServices() {
  const t = useTranslations("system.services");
  const tc = useTranslations("system.common");
  const instant = useInstant();
  const bytes = useBytes();
  const format = useFormatter();
  const qc = useQueryClient();
  const statsId = useId();
  const [stats, setStats] = useState(true);
  const [restart, setRestart] = useState<AgentService | null>(null);
  const [started, setStarted] = useState<OpsJob | null>(null);
  const [logService, setLogService] = useState<string | null>(null);
  const logRef = useRef<HTMLDivElement>(null);

  const services = useQuery({
    queryKey: [...OPS_KEY, "services", stats],
    queryFn: () => opsApi.services(stats),
    refetchInterval: 20_000,
  });
  const data = services.data;
  const restartable = data?.restartable ?? [];
  const names = (data?.services ?? []).map((s) => s.name);

  const columns: Column<AgentService>[] = [
    {
      id: "name",
      header: t("colService"),
      sortValue: (s) => s.name,
      cell: (s) => <span className="font-medium">{s.name}</span>,
    },
    {
      id: "state",
      header: t("colState"),
      cell: (s) => (
        <div className="flex flex-wrap gap-1.5">
          <HealthBadge value={s.state} />
          {s.health && s.health !== "none" ? <HealthBadge value={s.health} /> : null}
        </div>
      ),
    },
    {
      id: "restarts",
      header: t("colRestarts"),
      sortValue: (s) => s.restartCount ?? 0,
      cell: (s) => <span className="tabular-nums">{s.restartCount ?? "–"}</span>,
      hideBelow: "sm",
    },
    {
      id: "cpu",
      header: t("colCpu"),
      hideBelow: "md",
      cell: (s) =>
        s.stats?.cpuPercent !== undefined && s.stats?.cpuPercent !== null
          ? format.number(s.stats.cpuPercent / 100, { style: "percent", maximumFractionDigits: 1 })
          : "–",
    },
    {
      id: "memory",
      header: t("colMemory"),
      hideBelow: "md",
      cell: (s) =>
        s.stats?.memBytes !== undefined && s.stats?.memBytes !== null
          ? s.stats.memLimitBytes
            ? t("memoryOf", { used: bytes(s.stats.memBytes), limit: bytes(s.stats.memLimitBytes) })
            : bytes(s.stats.memBytes)
          : "–",
    },
    {
      id: "started",
      header: t("colStarted"),
      hideBelow: "lg",
      cell: (s) => (s.startedAt ? instant(s.startedAt) : "–"),
    },
    {
      id: "image",
      header: t("colImage"),
      hideBelow: "lg",
      cell: (s) => <span className="font-mono text-xs break-all">{imageVersion(s.image) ?? "–"}</span>,
    },
  ];

  return (
    <div className="flex flex-col gap-6">
      <AgentNotice data={data} />
      {started ? <JobStartedNotice job={started} onDismiss={() => setStarted(null)} /> : null}
      <section aria-labelledby="services-title" className="flex flex-col gap-3">
        <div className="flex flex-wrap items-center justify-between gap-3">
          <h2 id="services-title" className="flex items-center gap-2 font-serif text-xl font-semibold">
            <Server className="size-5 text-accent" aria-hidden="true" />
            {t("tableTitle")}
          </h2>
          <div className="flex flex-wrap items-center gap-3">
            <div className="flex items-center gap-2">
              <Switch id={statsId} checked={stats} onCheckedChange={setStats} aria-describedby={`${statsId}-hint`} />
              <Label htmlFor={statsId}>{t("statsToggle")}</Label>
              <span id={`${statsId}-hint`} className="sr-only">
                {t("statsHint")}
              </span>
            </div>
            <Button variant="secondary" size="sm" onClick={() => void services.refetch()} loading={services.isFetching}>
              <RefreshCw aria-hidden="true" />
              {tc("refresh")}
            </Button>
          </div>
        </div>
        {services.isError ? (
          <ErrorExplanation error={services.error} />
        ) : data && !data.agentConfigured ? null : (
          <DataTable
            caption={t("caption")}
            columns={columns}
            rows={data?.services}
            getRowId={(s) => s.name}
            loading={services.isPending}
            empty={<EmptyState icon={Server} title={t("empty")} description={t("emptyBody")} className="py-8" />}
            rowActions={(s) => (
              <div className="flex justify-end gap-1.5">
                <Button
                  variant="ghost"
                  size="sm"
                  aria-label={t("viewLogsLabel", { service: s.name })}
                  onClick={() => {
                    setLogService(s.name);
                    requestAnimationFrame(() => logRef.current?.scrollIntoView({ behavior: "smooth", block: "start" }));
                  }}
                >
                  <ScrollText aria-hidden="true" />
                  <span className="hidden sm:inline">{t("viewLogs")}</span>
                </Button>
                {restartable.includes(s.name) ? (
                  <Button variant="secondary" size="sm" aria-label={t("restartLabel", { service: s.name })} onClick={() => setRestart(s)}>
                    <RotateCcw aria-hidden="true" />
                    <span className="hidden sm:inline">{t("restart")}</span>
                  </Button>
                ) : null}
              </div>
            )}
          />
        )}
        {data?.agentConfigured ? (
          <p className="text-sm text-muted">{t("restartAllowed", { services: restartable.join(", ") })}</p>
        ) : null}
      </section>

      {data?.agentConfigured ? (
        <div ref={logRef} className="scroll-mt-4">
          <LogViewer key={logService ?? "none"} services={names} service={logService} onServiceChange={setLogService} />
        </div>
      ) : null}

      <ActionDialog
        open={restart !== null}
        onOpenChange={(o) => {
          if (!o) setRestart(null);
        }}
        title={t("restartTitle", { service: restart?.name ?? "" })}
        description={t("restartDescription")}
        reason="required"
        destructive
        confirmLabel={t("restartConfirm")}
        renderError={(e) => <ActionError error={e} />}
        onConfirm={async (reason) => {
          if (!restart) return;
          const job = await opsApi.restart(restart.name, reason ?? "");
          setStarted(job);
          await qc.invalidateQueries({ queryKey: OPS_KEY });
        }}
      />
      {data?.agentConfigured === false ? <Callout variant="info">{t("restartAllowed", { services: restartable.join(", ") })}</Callout> : null}
    </div>
  );
}
