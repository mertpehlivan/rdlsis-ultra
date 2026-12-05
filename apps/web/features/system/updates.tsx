"use client";

import { useMutation, useQuery, useQueryClient } from "@tanstack/react-query";
import {
  CalendarClock,
  CheckCircle2,
  CircleAlert,
  Loader2,
  PackageCheck,
  RefreshCw,
  Rocket,
  SearchCheck,
  Server,
  XCircle,
} from "lucide-react";
import { useLocale, useTranslations } from "next-intl";
import { useState, type ReactNode } from "react";
import { Badge } from "@/components/ui/badge";
import { Button } from "@/components/ui/button";
import { Callout } from "@/components/ui/callout";
import { Card, CardContent, CardDescription, CardHeader, CardTitle } from "@/components/ui/card";
import { DataTable, type Column } from "@/components/ui/data-table";
import { EmptyState } from "@/components/ui/empty-state";
import { Skeleton } from "@/components/ui/skeleton";
import { Link } from "@/i18n/navigation";
import { opsApi } from "@/lib/api/endpoints";
import {
  COMPONENTS,
  TERMINAL_JOB_STATES,
  UPDATE_CHECK_NAMES,
  type AgentUpdates,
  type OpsJob,
  type UpdateRelease,
  type UpdateSchedule,
  type UpdatesOverview,
} from "@/lib/api/system-types";
import { compareVersions, pickNotes } from "@/lib/update-window";
import { useInstant } from "@/lib/use-format";
import { ActionError } from "./lock";
import { ActionDialog, AgentNotice, ErrorExplanation, JobStartedNotice, JobStateBadge, OPS_KEY, useOperationLabel } from "./shared";
import { OfflineBundlesCard, UpdateHistoryCard } from "./update-history";
import { RollbackCard, RollbackRequested } from "./update-rollback";
import { UpdateSettingsCard } from "./update-settings";
import { EligibleBadge, SignatureBadge, UPDATES_KEY, WindowLines, useWindowRange } from "./update-shared";

/** Updates (kurulum-yonetimi §6, O5): verified releases, pre-checks, now / maintenance window, rollback, settings, history. */
export function SystemUpdates({ institutionShortName }: { institutionShortName: string | null }) {
  const t = useTranslations("system.updates");
  const tc = useTranslations("system.common");
  const qc = useQueryClient();
  const instant = useInstant();
  const [started, setStarted] = useState<OpsJob | null>(null);
  const [scheduled, setScheduled] = useState<UpdateSchedule | null>(null);
  const [requested, setRequested] = useState<OpsJob | null>(null);
  const [checkedAt, setCheckedAt] = useState<number | null>(null);
  const updates = useQuery({
    queryKey: UPDATES_KEY,
    queryFn: opsApi.updates,
    refetchInterval: (q) => (q.state.data?.updateOpen || q.state.data?.agent?.running ? 10_000 : 60_000),
  });
  const check = useMutation({
    mutationFn: opsApi.checkUpdates,
    onMutate: () => setCheckedAt(null),
    onSuccess: async (data) => {
      qc.setQueryData(UPDATES_KEY, data);
      setCheckedAt(Date.now());
      await qc.invalidateQueries({ queryKey: [...OPS_KEY, "status"] });
    },
  });
  const changed = async () => {
    await qc.invalidateQueries({ queryKey: OPS_KEY });
  };
  const u = updates.data;

  return (
    <div className="flex flex-col gap-6">
      <div className="flex flex-wrap justify-end gap-2">
        <Button variant="secondary" size="sm" onClick={() => void updates.refetch()} loading={updates.isFetching && !check.isPending}>
          <RefreshCw aria-hidden="true" />
          {tc("refresh")}
        </Button>
        {u?.agentConfigured ? (
          <Button size="sm" onClick={() => check.mutate()} loading={check.isPending}>
            <SearchCheck aria-hidden="true" />
            {t("checkNow")}
          </Button>
        ) : null}
      </div>
      <div aria-live="polite" className="contents">
        {check.isPending ? (
          <Callout variant="info" title={t("checkingTitle")}>
            <span className="inline-flex items-start gap-2">
              <Loader2 className="mt-0.5 size-4 shrink-0 motion-safe:animate-spin" aria-hidden="true" />
              {t("checkingBody")}
            </span>
          </Callout>
        ) : checkedAt ? (
          <p className="inline-flex items-center gap-1.5 text-sm text-success">
            <CheckCircle2 className="size-4" aria-hidden="true" />
            {t("checkDone", { time: instant(checkedAt) })}
          </p>
        ) : null}
      </div>
      {check.isError ? <ActionError error={check.error} /> : null}
      {started ? <JobStartedNotice job={started} onDismiss={() => setStarted(null)} /> : null}
      {scheduled ? <ScheduledNotice schedule={scheduled} timeZone={u?.settings.timeZone ?? "UTC"} onDismiss={() => setScheduled(null)} /> : null}
      {requested ? <RollbackRequested job={requested} onDismiss={() => setRequested(null)} /> : null}

      {updates.isPending ? (
        <div className="flex flex-col gap-4" aria-busy="true">
          <Skeleton className="h-32 w-full" />
          <Skeleton className="h-64 w-full" />
        </div>
      ) : updates.isError || !u ? (
        <ErrorExplanation error={updates.error} />
      ) : (
        <>
          <AgentNotice data={u} />
          <OpenNotice u={u} />
          <div className="grid items-start gap-6 xl:grid-cols-2">
            {u.agent ? <CurrentCard u={u} agent={u.agent} /> : null}
            <ScheduleCard u={u} onChanged={changed} />
          </div>
          {u.agent ? (
            <ReleasesCard
              u={u}
              agent={u.agent}
              onStarted={async (job) => {
                setStarted(job);
                await changed();
              }}
              onScheduled={async (s) => {
                setScheduled(s);
                await changed();
              }}
            />
          ) : null}
          {u.agent ? (
            <RollbackCard
              u={u}
              agent={u.agent}
              shortName={institutionShortName}
              onRequested={async (job) => {
                setRequested(job);
                await changed();
              }}
            />
          ) : null}
          <UpdateSettingsCard settings={u.settings} />
          <UpdateHistoryCard u={u} />
          {u.agent ? <OfflineBundlesCard bundles={u.agent.offline ?? []} /> : null}
        </>
      )}
    </div>
  );
}

/** A running / pending update or rollback, with a link to its job (or to approvals). */
function OpenNotice({ u }: { u: UpdatesOverview }) {
  const t = useTranslations("system.updates");
  const to = useTranslations("system.overview");
  const tr = useTranslations("system.restore");
  const tc = useTranslations("system.common");
  const op = useOperationLabel();
  const open = u.history.find((h) => !TERMINAL_JOB_STATES.includes(h.state));
  const running = u.agent?.running ?? null;
  if (!open && !running && !u.updateOpen) return null;
  const pendingApproval = open?.state === "PENDING_APPROVAL";
  const isRunning = !!running || open?.state === "RUNNING";
  return (
    <Callout
      variant={isRunning ? "info" : "warning"}
      title={isRunning ? t("runningTitle") : t("openTitle")}
      action={
        <Button asChild size="sm" variant="secondary">
          {pendingApproval ? (
            <Link href="/panel/admin/system/approvals">{tr("openApprovals")}</Link>
          ) : open ? (
            <Link href={`/panel/admin/system/jobs/${open.id}`}>{tc("viewJob")}</Link>
          ) : (
            <Link href="/panel/admin/system/jobs">{to("openJobs")}</Link>
          )}
        </Button>
      }
    >
      {isRunning ? t("runningBody", { operation: op(running?.type ?? open?.type ?? "update.run") }) : t("openBody")}
    </Callout>
  );
}

function ScheduledNotice({ schedule, timeZone, onDismiss }: { schedule: UpdateSchedule; timeZone: string; onDismiss: () => void }) {
  const t = useTranslations("system.updates");
  const tu = useTranslations("ui");
  const range = useWindowRange();
  return (
    <Callout
      variant="success"
      title={t("scheduledNoticeTitle")}
      action={
        <Button size="sm" variant="ghost" onClick={onDismiss}>
          {tu("close")}
        </Button>
      }
    >
      {t("scheduledNoticeBody", {
        version: schedule.version,
        start: range({ start: schedule.windowStart, end: schedule.windowEnd }, timeZone),
      })}
    </Callout>
  );
}

function CurrentCard({ u, agent }: { u: UpdatesOverview; agent: AgentUpdates }) {
  const t = useTranslations("system.updates");
  const instant = useInstant();
  const channel = agent.channel ?? u.settings.channel;
  const last = agent.lastUpdate;
  return (
    <Card>
      <CardHeader>
        <CardTitle className="flex items-center gap-2">
          <Server className="size-5 text-accent" aria-hidden="true" />
          {t("currentTitle")}
        </CardTitle>
        <CardDescription>{t("currentDescription")}</CardDescription>
      </CardHeader>
      <CardContent className="flex flex-col gap-4 text-sm">
        <p className="font-serif text-2xl font-semibold">{agent.current ? t("version", { version: agent.current }) : "–"}</p>
        <dl className="grid grid-cols-[auto_1fr] gap-x-4 gap-y-1.5">
          <dt className="text-muted">{t("channelLabel")}</dt>
          <dd>{channel === "stable" || channel === "lts" ? t(`channels.${channel}`) : channel}</dd>
          <dt className="text-muted">{t("arch")}</dt>
          <dd className="font-mono text-xs">{agent.arch ?? "–"}</dd>
          <dt className="text-muted">{t("lastCheck")}</dt>
          <dd>{agent.checkedAt ? instant(agent.checkedAt) : t("neverChecked")}</dd>
          {agent.releasesUrl ? (
            <>
              <dt className="text-muted">{t("releasesUrl")}</dt>
              <dd className="font-mono text-xs break-all">{agent.releasesUrl}</dd>
            </>
          ) : null}
        </dl>
        {agent.checkError?.code ? (
          <ErrorExplanation error={agent.checkError.code} detail={agent.checkError.detail} variant="warning" />
        ) : null}
        {last?.from || last?.to ? (
          <section aria-labelledby="update-last-title" className="flex flex-col gap-1.5 border-t border-border pt-3">
            <h3 id="update-last-title" className="font-medium">
              {t("lastUpdateTitle")}
            </h3>
            <p className="flex flex-wrap items-center gap-2">
              <span>{last.kind === "rollback" ? t("kinds.rollback") : t("kinds.update")}</span>
              <span className="font-mono text-xs">
                {last.from ?? "–"} → {last.to ?? "–"}
              </span>
              {last.state ? <JobStateBadge state={last.state} /> : null}
              {last.at ? <span className="text-muted">{instant(last.at)}</span> : null}
            </p>
            {last.warnings?.includes("agent_not_updated") ? <Callout variant="warning">{t("agentNotUpdated")}</Callout> : null}
          </section>
        ) : null}
      </CardContent>
    </Card>
  );
}

/** The pending maintenance-window schedule with cancel, and earlier schedules. */
function ScheduleCard({ u, onChanged }: { u: UpdatesOverview; onChanged: () => Promise<void> }) {
  const t = useTranslations("system.updates");
  const instant = useInstant();
  const range = useWindowRange();
  const [cancel, setCancel] = useState<UpdateSchedule | null>(null);
  const [cancelled, setCancelled] = useState(false);
  const s = u.scheduled;
  const earlier = u.schedules.filter((x) => x.id !== s?.id);
  const columns: Column<UpdateSchedule>[] = [
    { id: "version", header: t("colVersion"), cell: (x) => <span className="font-mono text-xs">{x.version}</span> },
    {
      id: "window",
      header: t("colWindow"),
      cell: (x) => range({ start: x.windowStart, end: x.windowEnd }, u.settings.timeZone),
    },
    { id: "state", header: t("colState"), cell: (x) => <ScheduleState state={x.state} /> },
    {
      id: "by",
      header: t("colBy"),
      hideBelow: "lg",
      cell: (x) => (
        <div className="flex flex-col gap-0.5">
          <span>{x.requestedByName ?? "–"}</span>
          {x.cancelledAt ? (
            <span className="text-xs text-muted">{t("cancelledBy", { name: x.cancelledByName ?? "–", time: instant(x.cancelledAt) })}</span>
          ) : null}
        </div>
      ),
    },
  ];
  return (
    <Card>
      <CardHeader>
        <CardTitle className="flex items-center gap-2">
          <CalendarClock className="size-5 text-accent" aria-hidden="true" />
          {t("scheduledTitle")}
        </CardTitle>
      </CardHeader>
      <CardContent className="flex flex-col gap-4 text-sm">
        {cancelled && !s ? (
          <p role="status" className="inline-flex items-center gap-1.5 text-success">
            <CheckCircle2 className="size-4" aria-hidden="true" />
            {t("cancelledNotice")}
          </p>
        ) : null}
        {s ? (
          <div className="flex flex-col gap-3">
            <p className="flex flex-wrap items-center gap-2">
              <span className="font-medium">{t("version", { version: s.version })}</span>
              <ScheduleState state={s.state} />
            </p>
            <WindowLines value={{ start: s.windowStart, end: s.windowEnd }} timeZone={u.settings.timeZone} labelled={false} />
            <p className="text-xs text-muted">{t("scheduledBy", { name: s.requestedByName ?? "–", time: instant(s.requestedAt) })}</p>
            {s.reason ? <p className="whitespace-pre-wrap text-muted">{s.reason}</p> : null}
            <div>
              <Button variant="secondary" size="sm" onClick={() => setCancel(s)}>
                <XCircle aria-hidden="true" />
                {t("cancelSchedule")}
              </Button>
            </div>
          </div>
        ) : (
          <p className="text-muted">{t("scheduledNone")}</p>
        )}
        {u.settings.nextWindow && !s ? <WindowLines value={u.settings.nextWindow} timeZone={u.settings.timeZone} /> : null}
        {earlier.length > 0 ? (
          <details>
            <summary className="cursor-pointer font-medium">{t("schedulesTitle")}</summary>
            <div className="mt-2 flex flex-col gap-2">
              <DataTable caption={t("schedulesCaption")} columns={columns} rows={earlier} getRowId={(x) => x.id} empty={null} />
              {earlier.some((x) => x.state === "MISSED") ? <p className="text-xs text-muted">{t("missedHint")}</p> : null}
            </div>
          </details>
        ) : null}
      </CardContent>
      <ActionDialog
        open={cancel !== null}
        onOpenChange={(o) => {
          if (!o) setCancel(null);
        }}
        title={t("cancelTitle")}
        description={t("cancelDescription", { version: cancel?.version ?? "" })}
        reason="required"
        confirmLabel={t("cancelConfirm")}
        renderError={(e) => <ActionError error={e} />}
        onConfirm={async (reason) => {
          if (!cancel) return;
          await opsApi.cancelScheduledUpdate(cancel.id, reason ?? "");
          setCancelled(true);
          await onChanged();
        }}
      />
    </Card>
  );
}

function ScheduleState({ state }: { state: string }) {
  const t = useTranslations("system.updates");
  const known = state === "SCHEDULED" || state === "STARTED" || state === "CANCELLED" || state === "MISSED";
  const variant = state === "SCHEDULED" ? "accent" : state === "STARTED" ? "success" : state === "MISSED" ? "warning" : "outline";
  return <Badge variant={variant}>{known ? t(`scheduleStates.${state}`) : state}</Badge>;
}

type RunBlock = "notEligible" | "prechecks" | "open" | "scheduled" | "noWindow";

/** Verified releases: the newest (or the one chosen), its notes and eligibility, pre-checks, and the two actions. */
function ReleasesCard({
  u,
  agent,
  onStarted,
  onScheduled,
}: {
  u: UpdatesOverview;
  agent: AgentUpdates;
  onStarted: (job: OpsJob) => Promise<void>;
  onScheduled: (s: UpdateSchedule) => Promise<void>;
}) {
  const t = useTranslations("system.updates");
  const instant = useInstant();
  const [selected, setSelected] = useState<string | null>(null);
  const [dialog, setDialog] = useState<"run" | "schedule" | null>(null);
  const releases = [...(agent.available ?? [])].sort((a, b) => compareVersions(b.version, a.version));
  const shown = releases.find((r) => r.version === selected) ?? agent.latest ?? releases[0] ?? null;
  const checks = agent.checks ?? [];
  const prechecksFailed = checks.some((c) => !c.ok);
  const open = u.updateOpen || !!agent.running;
  const runBlock: RunBlock | null = !shown?.eligible
    ? "notEligible"
    : open
      ? "open"
      : u.scheduled
        ? "scheduled"
        : prechecksFailed
          ? "prechecks"
          : null;
  const scheduleBlock: RunBlock | null = !shown?.eligible ? "notEligible" : u.scheduled ? "scheduled" : !u.settings.nextWindow ? "noWindow" : null;

  const columns: Column<UpdateRelease>[] = [
    {
      id: "version",
      header: t("colVersion"),
      sortValue: (r) => r.version,
      cell: (r) => (
        <span className="flex flex-wrap items-center gap-2">
          <span className="font-mono text-xs font-medium">{r.version}</span>
          {r.patch ? <Badge variant="neutral">{t("patch")}</Badge> : null}
        </span>
      ),
    },
    { id: "released", header: t("colReleased"), hideBelow: "md", cell: (r) => (r.releasedAt ? instant(r.releasedAt) : "–") },
    { id: "eligible", header: t("colEligible"), cell: (r) => <EligibleBadge eligible={r.eligible} /> },
    {
      id: "source",
      header: t("colSource"),
      hideBelow: "lg",
      cell: (r) => (r.source === "offline" ? t("offlineSource") : t("onlineSource")),
    },
  ];

  return (
    <Card>
      <CardHeader>
        <CardTitle className="flex items-center gap-2">
          <PackageCheck className="size-5 text-accent" aria-hidden="true" />
          {shown && agent.latest && shown.version !== agent.latest.version ? t("selectedTitle") : t("latestTitle")}
        </CardTitle>
      </CardHeader>
      <CardContent className="flex flex-col gap-6">
        {shown ? (
          <ReleaseDetails release={shown} arch={agent.arch ?? null} />
        ) : !agent.checkedAt ? (
          <EmptyState icon={SearchCheck} title={t("notChecked")} description={t("notCheckedBody")} className="py-6" />
        ) : (
          <EmptyState icon={CheckCircle2} title={t("upToDate")} description={t("upToDateBody")} className="py-6" />
        )}

        {releases.length > 1 ? (
          <section aria-labelledby="update-releases-title" className="flex flex-col gap-2">
            <h3 id="update-releases-title" className="font-medium">
              {t("otherReleasesTitle")}
            </h3>
            <DataTable
              caption={t("releasesCaption")}
              columns={columns}
              rows={releases}
              getRowId={(r) => r.version}
              empty={null}
              rowActions={(r) =>
                r.version === shown?.version ? (
                  <span className="text-xs text-muted">{t("shown")}</span>
                ) : (
                  <Button
                    size="sm"
                    variant="secondary"
                    aria-label={t("showReleaseLabel", { version: r.version })}
                    onClick={() => setSelected(r.version)}
                  >
                    {t("showRelease")}
                  </Button>
                )
              }
            />
          </section>
        ) : null}

        <PreChecks agent={agent} />

        {shown ? (
          <section aria-labelledby="update-actions-title" className="flex flex-col gap-3 border-t border-border pt-4">
            <h3 id="update-actions-title" className="font-medium">
              {t("actionsTitle")}
            </h3>
            <div className="grid gap-4 md:grid-cols-2">
              <ActionWithReason
                id="update-run"
                label={t("runNow")}
                icon={<Rocket aria-hidden="true" />}
                block={runBlock}
                onClick={() => setDialog("run")}
                primary
              />
              <ActionWithReason
                id="update-schedule"
                label={t("scheduleWindow")}
                icon={<CalendarClock aria-hidden="true" />}
                block={scheduleBlock}
                onClick={() => setDialog("schedule")}
              >
                {u.settings.nextWindow ? <WindowLines value={u.settings.nextWindow} timeZone={u.settings.timeZone} /> : null}
                {u.settings.inWindow ? <p className="text-xs text-muted">{t("inWindow")}</p> : null}
              </ActionWithReason>
            </div>
          </section>
        ) : null}
      </CardContent>

      {shown ? (
        <>
          <ActionDialog
            open={dialog === "run"}
            onOpenChange={(o) => {
              if (!o) setDialog(null);
            }}
            size="lg"
            title={t("runTitle", { version: shown.version })}
            description={t("runDescription", { current: agent.current ?? "–" })}
            reason="required"
            confirmLabel={t("runConfirm")}
            renderError={(e) => <ActionError error={e} />}
            onConfirm={async (reason) => {
              await onStarted(await opsApi.runUpdate(shown.version, reason ?? ""));
            }}
          >
            <MigrationNotes release={shown} />
            <UpdateFlow />
          </ActionDialog>
          <ActionDialog
            open={dialog === "schedule"}
            onOpenChange={(o) => {
              if (!o) setDialog(null);
            }}
            size="lg"
            title={t("scheduleTitle", { version: shown.version })}
            description={t("scheduleDescription")}
            reason="required"
            confirmLabel={t("scheduleConfirm")}
            renderError={(e) => <ActionError error={e} />}
            onConfirm={async (reason) => {
              await onScheduled(await opsApi.scheduleUpdate(shown.version, reason ?? ""));
            }}
          >
            {u.settings.nextWindow ? <WindowLines value={u.settings.nextWindow} timeZone={u.settings.timeZone} /> : null}
            <Callout variant="info">{t("scheduleChecksNote")}</Callout>
            <MigrationNotes release={shown} />
            <UpdateFlow />
          </ActionDialog>
        </>
      ) : null}
    </Card>
  );
}

/** An action button that, when blocked, is disabled and says why (aria-describedby). */
function ActionWithReason({
  id,
  label,
  icon,
  block,
  onClick,
  primary,
  children,
}: {
  id: string;
  label: string;
  icon: ReactNode;
  block: RunBlock | null;
  onClick: () => void;
  primary?: boolean;
  children?: ReactNode;
}) {
  const t = useTranslations("system.updates");
  const hintId = `${id}-blocked`;
  return (
    <div className="flex flex-col items-start gap-2">
      <Button variant={primary ? "primary" : "secondary"} disabled={block !== null} aria-describedby={block ? hintId : undefined} onClick={onClick}>
        {icon}
        {label}
      </Button>
      {children}
      {block ? (
        <p id={hintId} className="inline-flex items-start gap-1.5 text-xs text-muted">
          <CircleAlert className="mt-0.5 size-3.5 shrink-0" aria-hidden="true" />
          {t(`blocked.${block}`)}
        </p>
      ) : null}
    </div>
  );
}

function ReleaseDetails({ release: r, arch }: { release: UpdateRelease; arch: string | null }) {
  const t = useTranslations("system.updates");
  const tcomp = useTranslations("system.components");
  const instant = useInstant();
  const locale = useLocale();
  const notes = pickNotes(r.changelog, locale);
  const changed = r.changed ?? [];
  const images = Object.entries(r.images ?? {});
  const component = (c: string) => ((COMPONENTS as readonly string[]).includes(c) ? tcomp(c as (typeof COMPONENTS)[number]) : c);
  return (
    <div className="flex flex-col gap-4 text-sm">
      <div className="flex flex-wrap items-center gap-2">
        <p className="font-serif text-2xl font-semibold">{t("version", { version: r.version })}</p>
        {r.patch ? <Badge variant="neutral">{t("patch")}</Badge> : null}
        {r.source === "offline" ? <Badge variant="outline">{t("offlineSource")}</Badge> : null}
        <EligibleBadge eligible={r.eligible} />
        <SignatureBadge signature={r.signature} />
      </div>
      <dl className="grid grid-cols-[auto_1fr] gap-x-4 gap-y-1.5">
        <dt className="text-muted">{t("releasedAt")}</dt>
        <dd>{r.releasedAt ? instant(r.releasedAt) : "–"}</dd>
        {r.minFromVersion ? (
          <>
            <dt className="text-muted">{t("minFrom")}</dt>
            <dd className="font-mono text-xs">{r.minFromVersion}</dd>
          </>
        ) : null}
        {r.channel ? (
          <>
            <dt className="text-muted">{t("channelLabel")}</dt>
            <dd>{r.channel === "stable" || r.channel === "lts" ? t(`channels.${r.channel}`) : r.channel}</dd>
          </>
        ) : null}
      </dl>
      {!r.eligible ? (
        <Callout variant="warning" title={t("notEligible")}>
          <IneligibleText reason={r.ineligibleReason ?? null} min={r.minFromVersion ?? "–"} arch={arch ?? "–"} />
        </Callout>
      ) : null}
      <MigrationNotes release={r} />
      <section aria-labelledby="update-changelog-title" className="flex flex-col gap-1.5">
        <h3 id="update-changelog-title" className="font-medium">
          {t("changelogTitle")}
        </h3>
        {notes.text ? (
          <>
            <div lang={notes.lang ?? undefined} className="rounded-md border border-border bg-surface-2 p-3 whitespace-pre-wrap">
              {notes.text}
            </div>
            {notes.fallback ? <p className="text-xs text-muted">{t("notesFallback")}</p> : null}
          </>
        ) : (
          <p className="text-muted">{t("changelogEmpty")}</p>
        )}
      </section>
      <section aria-labelledby="update-changed-title" className="flex flex-col gap-1.5">
        <h3 id="update-changed-title" className="font-medium">
          {t("changedTitle")}
        </h3>
        {changed.length > 0 ? (
          <ul className="flex flex-wrap gap-1.5">
            {changed.map((c) => (
              <li key={c}>
                <Badge variant="outline">{component(c)}</Badge>
              </li>
            ))}
          </ul>
        ) : (
          <p className="text-muted">{t("changedNone")}</p>
        )}
      </section>
      {images.length > 0 ? (
        <details>
          <summary className="cursor-pointer font-medium">{t("imagesTitle")}</summary>
          <dl className="mt-2 grid gap-x-4 gap-y-1 sm:grid-cols-[minmax(6rem,auto)_1fr]">
            {images.map(([name, ref]) => (
              <div key={name} className="contents">
                <dt className="text-muted">{component(name)}</dt>
                <dd className="font-mono text-xs break-all">{ref}</dd>
              </div>
            ))}
          </dl>
        </details>
      ) : null}
      <p className="text-xs text-muted">{t("signatureHint")}</p>
    </div>
  );
}

function IneligibleText({ reason, min, arch }: { reason: string | null; min: string; arch: string }) {
  const t = useTranslations("system.updates");
  switch (reason) {
    case "not_newer":
      return <>{t("ineligible.not_newer")}</>;
    case "version_window":
      return <>{t("ineligible.version_window")}</>;
    case "min_from":
      return <>{t("ineligible.min_from", { min })}</>;
    case "platform":
      return <>{t("ineligible.platform", { arch })}</>;
    case "current_unknown":
      return <>{t("ineligible.current_unknown")}</>;
    default:
      return <>{t("blocked.notEligible")}</>;
  }
}

/** Migration notes of a release (warning callout), in the UI language; nothing when empty. */
function MigrationNotes({ release }: { release: UpdateRelease }) {
  const t = useTranslations("system.updates");
  const locale = useLocale();
  const notes = pickNotes(release.migrationNotes, locale);
  if (!notes.text) return null;
  return (
    <Callout variant="warning" title={t("migrationTitle")}>
      <div lang={notes.lang ?? undefined} className="whitespace-pre-wrap">
        {notes.text}
      </div>
      {notes.fallback ? <p className="mt-1 text-xs">{t("notesFallback")}</p> : null}
    </Callout>
  );
}

function UpdateFlow() {
  const t = useTranslations("system.updates");
  return (
    <section aria-labelledby="update-flow-title" className="rounded-md border border-border bg-surface-2 p-3 text-sm">
      <h3 id="update-flow-title" className="mb-1.5 font-medium">
        {t("flowTitle")}
      </h3>
      <ul className="flex list-disc flex-col gap-1 ps-5 text-muted">
        <li>{t("flowBackup")}</li>
        <li>{t("flowRehearsal")}</li>
        <li>{t("flowMaintenance")}</li>
        <li>{t("flowSwap")}</li>
        <li>{t("flowHealth")}</li>
        <li>{t("flowRollback")}</li>
      </ul>
    </section>
  );
}

function PreChecks({ agent }: { agent: AgentUpdates }) {
  const t = useTranslations("system.updates");
  const checks = agent.checks ?? [];
  const known = (n: string): n is (typeof UPDATE_CHECK_NAMES)[number] => (UPDATE_CHECK_NAMES as readonly string[]).includes(n);
  return (
    <section aria-labelledby="update-checks-title" className="flex flex-col gap-2 text-sm">
      <h3 id="update-checks-title" className="font-medium">
        {t("checksTitle")}
      </h3>
      <p className="text-xs text-muted">{t("checksDescription")}</p>
      {checks.length === 0 ? (
        <p className="text-muted">{t("checksEmpty")}</p>
      ) : (
        <ul className="flex flex-col divide-y divide-border rounded-md border border-border">
          {checks.map((c) => (
            <li key={c.name} className="flex flex-wrap items-start justify-between gap-2 px-3 py-2">
              <div className="flex min-w-0 flex-col gap-0.5">
                <span className="font-medium">{known(c.name) ? t(`checks.${c.name}.label`) : c.name}</span>
                {known(c.name) ? <span className="text-xs text-muted">{t(`checks.${c.name}.hint`)}</span> : null}
                {c.detail ? <span className="font-mono text-xs break-all text-muted">{c.detail}</span> : null}
              </div>
              {c.ok ? (
                <Badge variant="success">
                  <CheckCircle2 aria-hidden="true" />
                  {t("checkOk")}
                </Badge>
              ) : (
                <Badge variant="danger">
                  <XCircle aria-hidden="true" />
                  {t("checkFailed")}
                </Badge>
              )}
            </li>
          ))}
        </ul>
      )}
    </section>
  );
}
