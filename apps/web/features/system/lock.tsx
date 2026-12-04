"use client";

import { useQuery, useQueryClient } from "@tanstack/react-query";
import { LockKeyhole } from "lucide-react";
import { useTranslations } from "next-intl";
import { useState } from "react";
import { Button } from "@/components/ui/button";
import { Callout } from "@/components/ui/callout";
import { Link } from "@/i18n/navigation";
import { isApiError } from "@/lib/api/errors";
import { opsApi } from "@/lib/api/endpoints";
import type { AgentLock } from "@/lib/api/system-types";
import { useInstant } from "@/lib/use-format";
import { ActionDialog, ErrorExplanation, OPS_KEY, useOperationLabel } from "./shared";

function lockOf(error: unknown): AgentLock | null {
  if (!isApiError(error) || error.rawCode !== "lock_held") return null;
  const lock = error.body.lock;
  return lock && typeof lock === "object" ? (lock as AgentLock) : null;
}

/** Error rendering for system actions: lock_held shows who holds the lock (and the stale-lock break). */
export function ActionError({ error }: { error: unknown }) {
  const lock = lockOf(error);
  return (
    <ErrorExplanation error={error}>{lock ? <LockHolder lock={lock} className="mt-3" /> : null}</ErrorExplanation>
  );
}

/**
 * Who holds the operations lock and since when (API job record, or the agent's own job list for break-glass CLI
 * jobs), and — only while the lock is stale — "break stale lock" with a written reason (agent-protocol §4).
 */
export function LockHolder({ lock, className }: { lock: AgentLock; className?: string }) {
  const t = useTranslations("system.lock");
  const instant = useInstant();
  const op = useOperationLabel();
  const qc = useQueryClient();
  const [open, setOpen] = useState(false);
  const [notStale, setNotStale] = useState(false);
  const [broken, setBroken] = useState<boolean | null>(null);

  const holder = useQuery({
    queryKey: [...OPS_KEY, "lock-holder", lock.jobId],
    enabled: !!lock.jobId,
    staleTime: 30_000,
    queryFn: async () => {
      for (const state of ["RUNNING", "QUEUED"]) {
        const page = await opsApi.jobs({ state, page: 0, size: 100 });
        const hit = page.items.find((j) => j.agentJobId === lock.jobId);
        if (hit) return { kind: "record" as const, id: hit.id, name: hit.requestedByName };
      }
      const agent = await opsApi.agentJobs({ limit: 100 }).catch(() => null);
      const job = agent?.jobs.find((j) => j.id === lock.jobId);
      return { kind: job?.source === "cli" ? ("cli" as const) : ("unknown" as const), id: null, name: null };
    },
  });

  const who =
    holder.data?.kind === "record"
      ? (holder.data.name ?? lock.requestedByName ?? t("holderUnknown"))
      : lock.requestedByName
        ? lock.requestedByName
        : holder.data?.kind === "cli" || lock.requestedBy?.startsWith("cli:")
          ? t("holderCli")
          : t("holderUnknown");
  const canBreak = lock.stale !== false && !notStale && broken !== true;

  return (
    <div className={className}>
      <div className="rounded-md border border-border bg-surface p-3 text-sm text-fg">
        <p className="flex items-center gap-2 font-medium">
          <LockKeyhole className="size-4 text-warning" aria-hidden="true" />
          {t("title")}
        </p>
        <p className="mt-1 text-muted">{t("body", { operation: op(lock.type) || "–" })}</p>
        <dl className="mt-2 grid gap-x-4 gap-y-1 sm:grid-cols-[auto_1fr]">
          <dt className="text-muted">{t("holder")}</dt>
          <dd>{holder.isPending && lock.jobId ? "…" : who}</dd>
          {lock.jobId ? (
            <>
              <dt className="text-muted">{t("job")}</dt>
              <dd className="font-mono text-xs break-all">
                {holder.data?.kind === "record" && holder.data.id ? (
                  <Link href={`/panel/admin/system/jobs/${holder.data.id}`} className="text-accent underline-offset-4 hover:underline">
                    {lock.jobId}
                  </Link>
                ) : (
                  lock.jobId
                )}
              </dd>
            </>
          ) : null}
          {lock.acquiredAt ? (
            <>
              <dt className="text-muted">{t("acquiredAt")}</dt>
              <dd>{instant(lock.acquiredAt)}</dd>
            </>
          ) : null}
          {lock.heartbeatAt ? (
            <>
              <dt className="text-muted">{t("heartbeatAt")}</dt>
              <dd>{instant(lock.heartbeatAt)}</dd>
            </>
          ) : null}
        </dl>
        <p className="mt-2">{lock.stale ? t("stale") : t("active")}</p>
        {canBreak ? (
          <Button variant="danger" size="sm" className="mt-3" onClick={() => setOpen(true)}>
            {t("breakAction")}
          </Button>
        ) : null}
      </div>
      {notStale ? <ErrorExplanation error="lock_not_stale" variant="warning" className="mt-3" /> : null}
      {broken !== null ? (
        <Callout variant={broken ? "success" : "info"} className="mt-3">
          {broken ? t("broken") : t("notBroken")}
        </Callout>
      ) : null}
      <ActionDialog
        open={open}
        onOpenChange={setOpen}
        title={t("breakTitle")}
        description={t("breakDescription")}
        reason="required"
        destructive
        confirmLabel={t("breakConfirm")}
        onConfirm={async (reason) => {
          try {
            const res = await opsApi.breakLock(reason ?? "");
            setBroken(Boolean(res.broken));
            await qc.invalidateQueries({ queryKey: OPS_KEY });
          } catch (e) {
            if (isApiError(e) && e.rawCode === "lock_not_stale") {
              setNotStale(true);
              return;
            }
            if (isApiError(e) && (e.rawCode === "lock_not_held" || e.rawCode === "not_found")) {
              // the agent holds no lock any more (released in the meantime)
              setBroken(false);
              await qc.invalidateQueries({ queryKey: OPS_KEY });
              return;
            }
            throw e;
          }
        }}
      />
    </div>
  );
}
