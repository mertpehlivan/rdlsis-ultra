"use client";

import { useQuery } from "@tanstack/react-query";
import { CalendarClock, CheckCircle2, CircleAlert, Clock, HardDrive, PackageCheck, RefreshCw, Server, ShieldCheck, Wrench } from "lucide-react";
import { useTranslations } from "next-intl";
import { Badge } from "@/components/ui/badge";
import { Button } from "@/components/ui/button";
import { Callout } from "@/components/ui/callout";
import { Card, CardContent, CardDescription, CardHeader, CardTitle } from "@/components/ui/card";
import { Skeleton } from "@/components/ui/skeleton";
import { Link } from "@/i18n/navigation";
import { opsApi } from "@/lib/api/endpoints";
import { COMPONENTS, type AgentService, type OpsOperation, type OpsStatus } from "@/lib/api/system-types";
import { useInstant } from "@/lib/use-format";
import { LockHolder } from "./lock";
import {
  AgentNotice,
  ErrorExplanation,
  HealthBadge,
  Meter,
  OPS_KEY,
  RPO_SECONDS,
  imageVersion,
  useBytes,
  useDuration,
  useExplain,
  useOperationLabel,
} from "./shared";
import { browserZone, useWindowRange } from "./update-shared";

/** Section overview (kurulum-yonetimi §5.1). */
export function SystemOverview() {
  const tc = useTranslations("system.common");
  const status = useQuery({ queryKey: [...OPS_KEY, "status"], queryFn: opsApi.status, refetchInterval: 30_000 });
  const instant = useInstant();
  return (
    <div className="flex flex-col gap-6">
      <div className="flex flex-wrap items-center justify-between gap-3">
        <p className="text-sm text-muted" aria-live="polite">
          {status.dataUpdatedAt ? tc("updatedAt", { time: instant(status.dataUpdatedAt) }) : null}
        </p>
        <Button variant="secondary" size="sm" onClick={() => void status.refetch()} loading={status.isFetching}>
          <RefreshCw aria-hidden="true" />
          {tc("refresh")}
        </Button>
      </div>
      {status.isPending ? (
        <div className="grid gap-4 md:grid-cols-2" aria-busy="true">
          <Skeleton className="h-48" />
          <Skeleton className="h-48" />
        </div>
      ) : status.isError ? (
        <ErrorExplanation error={status.error} />
      ) : (
        <OverviewBody s={status.data} />
      )}
    </div>
  );
}

function findService(services: AgentService[], component: string): AgentService | undefined {
  const names = component === "s3" ? ["s3", "minio", "objectstore"] : component === "agent" ? ["ultra-agent", "agent"] : [component];
  return services.find((s) => names.includes(s.name));
}

function OverviewBody({ s }: { s: OpsStatus }) {
  const a = s.agent;
  return (
    <>
      <AgentNotice data={s} />
      {a?.lock ? <LockHolder lock={a.lock} /> : null}
      <div className="grid gap-4 lg:grid-cols-2">
        <ComponentsCard s={s} />
        <WorkCard s={s} />
        <BackupCard s={s} />
        {s.update ? <UpdateCard s={s} /> : null}
        {a ? <HostCard s={s} /> : null}
        {a ? <CertCard s={s} /> : null}
        {a ? <MaintenanceCard s={s} /> : null}
      </div>
      {a?.problems && a.problems.length > 0 ? <ProblemsCard s={s} /> : null}
      <CapabilitiesCard />
    </>
  );
}

function ComponentsCard({ s }: { s: OpsStatus }) {
  const t = useTranslations("system.overview");
  const tcomp = useTranslations("system.components");
  const services = s.agent?.services ?? [];
  const rows = COMPONENTS.map((c) => {
    if (c === "agent") {
      const state = !s.agentConfigured ? "unknown" : s.agentReachable ? "reachable" : "unreachable";
      return { c, state, version: s.agent?.agent?.version ?? null };
    }
    const svc = findService(services, c);
    if (svc) {
      const health = svc.health && svc.health !== "none" ? svc.health : svc.state;
      return { c, state: health ?? "unknown", version: imageVersion(svc.image) };
    }
    if (c === "api") return { c, state: "reachable", version: null, self: true };
    return { c, state: s.agentReachable ? "missing" : "unknown", version: null };
  });
  return (
    <Card className="lg:col-span-2">
      <CardHeader>
        <CardTitle>{t("componentsTitle")}</CardTitle>
        <CardDescription>
          {t("componentsDescription")}
          {s.agent?.release?.version ? (
            <span className="mt-1 block">
              {t("release", { version: s.agent.release.version, channel: s.agent.release.channel ?? "–" })}
            </span>
          ) : null}
        </CardDescription>
      </CardHeader>
      <div className="overflow-x-auto">
        <table className="w-full border-collapse text-sm">
          <caption className="sr-only">{t("componentsCaption")}</caption>
          <thead className="bg-surface-2">
            <tr className="border-y border-border">
              <th scope="col" className="px-4 py-2.5 text-start font-medium">
                {t("colComponent")}
              </th>
              <th scope="col" className="px-4 py-2.5 text-start font-medium">
                {t("colState")}
              </th>
              <th scope="col" className="px-4 py-2.5 text-start font-medium">
                {t("colVersion")}
              </th>
            </tr>
          </thead>
          <tbody className="divide-y divide-border">
            {rows.map((r) => (
              <tr key={r.c}>
                <th scope="row" className="px-4 py-2.5 text-start font-medium">
                  {tcomp(r.c)}
                </th>
                <td className="px-4 py-2.5">
                  <div className="flex flex-wrap items-center gap-2">
                    <HealthBadge value={r.state} />
                    {"self" in r && r.self ? <span className="text-xs text-muted">{t("apiSelf")}</span> : null}
                  </div>
                </td>
                <td className="px-4 py-2.5 font-mono text-xs break-all">{r.version ?? "–"}</td>
              </tr>
            ))}
          </tbody>
        </table>
      </div>
    </Card>
  );
}

function WorkCard({ s }: { s: OpsStatus }) {
  const t = useTranslations("system.overview");
  const failed = s.agent?.jobs?.failedLast24h ?? null;
  return (
    <Card>
      <CardHeader>
        <CardTitle className="flex items-center gap-2">
          <Clock className="size-5 text-accent" aria-hidden="true" />
          {t("workTitle")}
        </CardTitle>
      </CardHeader>
      <CardContent className="flex flex-col gap-3 text-sm">
        <p className="flex items-center gap-2">
          {s.pendingApprovals > 0 ? (
            <Badge variant="warning">{s.pendingApprovals}</Badge>
          ) : (
            <CheckCircle2 className="size-4 text-success" aria-hidden="true" />
          )}
          {t("pendingApprovals", { count: s.pendingApprovals })}
        </p>
        <p className="flex items-center gap-2">
          {s.activeJobs > 0 ? (
            <Badge variant="accent">{s.activeJobs}</Badge>
          ) : (
            <CheckCircle2 className="size-4 text-success" aria-hidden="true" />
          )}
          {t("activeJobs", { count: s.activeJobs })}
        </p>
        {failed !== null ? (
          <p className="flex items-center gap-2">
            {failed > 0 ? (
              <CircleAlert className="size-4 text-danger" aria-hidden="true" />
            ) : (
              <CheckCircle2 className="size-4 text-success" aria-hidden="true" />
            )}
            {t("failed24h", { count: failed })}
          </p>
        ) : null}
        <div className="flex flex-wrap gap-2 pt-1">
          <Button asChild size="sm" variant="secondary">
            <Link href="/panel/admin/system/approvals">{t("openApprovals")}</Link>
          </Button>
          <Button asChild size="sm" variant="secondary">
            <Link href="/panel/admin/system/jobs">{t("openJobs")}</Link>
          </Button>
        </div>
      </CardContent>
    </Card>
  );
}

function BackupCard({ s }: { s: OpsStatus }) {
  const t = useTranslations("system.overview");
  const tb = useTranslations("system.backups.status");
  const duration = useDuration();
  const ab = s.agent?.backup;
  const latest = ab?.latest || s.backupFiles.latest;
  const latestAge = ab?.latest ? (ab.latestAgeSeconds ?? null) : s.backupFiles.latestAgeSeconds;
  const wal = ab?.walAgeSeconds ?? s.backupFiles.walAgeSeconds;
  const within = wal !== null && wal !== undefined && wal <= RPO_SECONDS;
  const rpoText =
    wal === null || wal === undefined
      ? t("rpoUnknown")
      : within
        ? t("rpoWithin", { duration: duration(wal) })
        : t("rpoOutside", { duration: duration(wal) });
  const status = ab?.latestStatus;
  const known = status === "valid" || status === "unverified" || status === "invalid" || status === "failed" || status === "incomplete";
  return (
    <Card>
      <CardHeader>
        <CardTitle className="flex items-center gap-2">
          <ShieldCheck className="size-5 text-accent" aria-hidden="true" />
          {t("backupTitle")}
        </CardTitle>
      </CardHeader>
      <CardContent className="flex flex-col gap-4 text-sm">
        <div>
          <p className="text-muted">{t("latestBackup")}</p>
          {latest ? (
            <p className="flex flex-wrap items-center gap-2 font-medium">
              <span className="font-mono text-xs">{latest}</span>
              {latestAge !== null && latestAge !== undefined ? <span>{duration(latestAge)}</span> : null}
              {known ? <Badge variant={status === "valid" ? "success" : "warning"}>{tb(status)}</Badge> : null}
            </p>
          ) : (
            <p className="font-medium">{t("noBackup")}</p>
          )}
        </div>
        <div className="flex flex-col gap-2">
          <p className="text-muted">
            {t("walTitle")} · {t("rpoTarget", { minutes: RPO_SECONDS / 60 })}
          </p>
          <Meter
            label={t("rpoMeter")}
            value={wal ?? RPO_SECONDS}
            max={RPO_SECONDS}
            valueText={rpoText}
            tone={wal === null || wal === undefined ? "neutral" : !within ? "danger" : wal > RPO_SECONDS * 0.66 ? "warning" : "success"}
          />
          <p className={wal === null || wal === undefined ? "text-muted" : within ? "font-medium text-success" : "font-medium text-danger"}>
            {within ? (
              <CheckCircle2 className="me-1 inline size-4 align-text-bottom" aria-hidden="true" />
            ) : (
              <CircleAlert className="me-1 inline size-4 align-text-bottom" aria-hidden="true" />
            )}
            {rpoText}
          </p>
        </div>
        <div>
          <Button asChild size="sm" variant="secondary">
            <Link href="/panel/admin/system/backups">{t("viewBackups")}</Link>
          </Button>
        </div>
      </CardContent>
    </Card>
  );
}

/** "Bekleyen güncelleme" (kurulum-yonetimi §5.1): installable release, schedule, last check. */
function UpdateCard({ s }: { s: OpsStatus }) {
  const t = useTranslations("system.overview");
  const tu = useTranslations("system.updates");
  const instant = useInstant();
  const explain = useExplain();
  const range = useWindowRange();
  const u = s.update!;
  const channel = u.channel === "stable" || u.channel === "lts" ? tu(`channels.${u.channel}`) : u.channel;
  return (
    <Card>
      <CardHeader>
        <CardTitle className="flex items-center gap-2">
          <PackageCheck className="size-5 text-accent" aria-hidden="true" />
          {t("updateTitle")}
        </CardTitle>
      </CardHeader>
      <CardContent className="flex flex-col gap-3 text-sm">
        {u.updateOpen ? (
          <p className="flex items-center gap-2 font-medium">
            <Clock className="size-4 text-accent" aria-hidden="true" />
            {t("updateOpen")}
          </p>
        ) : null}
        {u.scheduled ? (
          <p className="flex items-start gap-2">
            <CalendarClock className="mt-0.5 size-4 shrink-0 text-accent" aria-hidden="true" />
            {t("updateScheduled", { version: u.scheduled.version, start: range({ start: u.scheduled.windowStart, end: u.scheduled.windowEnd }, browserZone()) })}
          </p>
        ) : null}
        {u.lastCheckError ? (
          <p className="flex items-start gap-2 text-warning">
            <CircleAlert className="mt-0.5 size-4 shrink-0" aria-hidden="true" />
            {t("updateCheckFailed", { problem: explain(u.lastCheckError).title })}
          </p>
        ) : !u.lastCheckAt ? (
          <p className="text-muted">{t("updateNotChecked")}</p>
        ) : u.latestVersion && u.latestEligible ? (
          <p className="flex items-center gap-2">
            <Badge variant="accent">{u.latestVersion}</Badge>
            <span className="font-medium">{t("updateReady", { version: u.latestVersion })}</span>
          </p>
        ) : u.latestVersion ? (
          <p className="flex items-start gap-2">
            <CircleAlert className="mt-0.5 size-4 shrink-0 text-warning" aria-hidden="true" />
            {t("updateNotEligible", { version: u.latestVersion })}
          </p>
        ) : (
          <p className="flex items-center gap-2">
            <CheckCircle2 className="size-4 text-success" aria-hidden="true" />
            {t("updateUpToDate")}
          </p>
        )}
        {u.lastCheckAt ? <p className="text-xs text-muted">{t("updateLastCheck", { time: instant(u.lastCheckAt) })}</p> : null}
        <p className="text-xs text-muted">{t("updateSettings", { channel, auto: u.autoUpdate ? t("autoOn") : t("autoOff") })}</p>
        <div>
          <Button asChild size="sm" variant="secondary">
            <Link href="/panel/admin/system/updates">{t("viewUpdates")}</Link>
          </Button>
        </div>
      </CardContent>
    </Card>
  );
}

function HostCard({ s }: { s: OpsStatus }) {
  const t = useTranslations("system.overview");
  const bytes = useBytes();
  const duration = useDuration();
  const h = s.agent?.host;
  const d = s.agent?.disk;
  const used = d?.usedPercent ?? null;
  return (
    <Card>
      <CardHeader>
        <CardTitle className="flex items-center gap-2">
          <Server className="size-5 text-accent" aria-hidden="true" />
          {t("hostTitle")}
        </CardTitle>
      </CardHeader>
      <CardContent className="flex flex-col gap-4 text-sm">
        <dl className="grid grid-cols-[auto_1fr] gap-x-4 gap-y-1.5">
          <dt className="text-muted">{t("os")}</dt>
          <dd className="break-words">{h?.os ?? "–"}</dd>
          <dt className="text-muted">{t("kernel")}</dt>
          <dd className="font-mono text-xs break-all">{h?.kernel ?? "–"}</dd>
          <dt className="text-muted">{t("docker")}</dt>
          <dd>{h?.dockerVersion ?? "–"}</dd>
          <dt className="text-muted">{t("cpus")}</dt>
          <dd>{h?.cpus ?? "–"}</dd>
          <dt className="text-muted">{t("memory")}</dt>
          <dd>{bytes(h?.memTotalBytes)}</dd>
          <dt className="text-muted">{t("uptime")}</dt>
          <dd>{duration(s.agent?.agent?.uptimeSeconds)}</dd>
        </dl>
        <div className="flex flex-col gap-2">
          <p className="flex items-center gap-2 font-medium">
            <HardDrive className="size-4 text-muted" aria-hidden="true" />
            {t("diskTitle")}
            {used !== null ? <span className="font-normal">{t("diskUsed", { percent: Math.round(used) })}</span> : null}
          </p>
          {used !== null ? (
            <Meter
              label={t("diskMeter")}
              value={used}
              max={100}
              valueText={t("diskUsed", { percent: Math.round(used) })}
              tone={used >= 90 ? "danger" : used >= 80 ? "warning" : "success"}
            />
          ) : null}
          {d?.totalBytes ? <p className="text-muted">{t("diskFree", { free: bytes(d.freeBytes), total: bytes(d.totalBytes) })}</p> : null}
          {used !== null && used >= 80 ? <Callout variant="warning">{t("diskHigh")}</Callout> : null}
        </div>
      </CardContent>
    </Card>
  );
}

function CertCard({ s }: { s: OpsStatus }) {
  const t = useTranslations("system.overview");
  const instant = useInstant();
  const c = s.agent?.cert;
  const days = c?.daysLeft ?? null;
  return (
    <Card>
      <CardHeader>
        <CardTitle className="flex items-center gap-2">
          <ShieldCheck className="size-5 text-accent" aria-hidden="true" />
          {t("certTitle")}
        </CardTitle>
      </CardHeader>
      <CardContent className="flex flex-col gap-3 text-sm">
        {!c ? (
          <p className="text-muted">{t("certNone")}</p>
        ) : (
          <>
            <dl className="grid grid-cols-[auto_1fr] gap-x-4 gap-y-1.5">
              <dt className="text-muted">{t("certDomain")}</dt>
              <dd className="break-all">{c.domain ?? "–"}</dd>
              <dt className="text-muted">{t("certExpires")}</dt>
              <dd>{c.notAfter ? instant(c.notAfter) : "–"}</dd>
            </dl>
            {days !== null ? (
              <p className="flex items-center gap-2">
                <Badge variant={days < 0 ? "danger" : days <= 7 ? "danger" : days <= 30 ? "warning" : "success"}>
                  {days < 0 ? t("certExpired") : t("certDaysLeft", { days })}
                </Badge>
              </p>
            ) : null}
            {days !== null && days <= 30 ? <Callout variant={days <= 7 ? "danger" : "warning"}>{t("certSoon")}</Callout> : null}
          </>
        )}
        <div>
          <Button asChild size="sm" variant="secondary">
            <Link href="/panel/admin/system/certificates">{t("viewCertificates")}</Link>
          </Button>
        </div>
      </CardContent>
    </Card>
  );
}

function MaintenanceCard({ s }: { s: OpsStatus }) {
  const t = useTranslations("system.overview");
  const instant = useInstant();
  const m = s.agent?.maintenance;
  return (
    <Card>
      <CardHeader>
        <CardTitle className="flex items-center gap-2">
          <Wrench className="size-5 text-accent" aria-hidden="true" />
          {t("maintenanceTitle")}
        </CardTitle>
      </CardHeader>
      <CardContent className="flex flex-col gap-2 text-sm">
        <p className="flex items-center gap-2">
          <Badge variant={m?.enabled ? "warning" : "success"}>{m?.enabled ? t("maintenanceOn") : t("maintenanceOff")}</Badge>
        </p>
        {m?.enabled && m.since ? <p className="text-muted">{t("maintenanceSince", { time: instant(m.since) })}</p> : null}
      </CardContent>
    </Card>
  );
}

function ProblemsCard({ s }: { s: OpsStatus }) {
  const t = useTranslations("system.overview");
  const explainKnown = useTranslations("system.errors");
  const problems = s.agent?.problems ?? [];
  return (
    <Callout variant="warning" title={t("problemsTitle")}>
      <p>{t("problemsBody")}</p>
      <ul className="mt-1 list-disc ps-5">
        {problems.map((p, i) => (
          <li key={`${p.section}-${i}`}>
            {t("problemSection", {
              section: p.section ?? "–",
              problem: p.code === "docker_unavailable" ? explainKnown("docker_unavailable.title") : (p.code ?? "–"),
            })}
          </li>
        ))}
      </ul>
    </Callout>
  );
}

function CapabilitiesCard() {
  const t = useTranslations("system.overview");
  const op = useOperationLabel();
  const caps = useQuery({ queryKey: [...OPS_KEY, "capabilities"], queryFn: opsApi.capabilities, staleTime: 5 * 60_000 });
  if (caps.isPending) return <Skeleton className="h-40" />;
  if (caps.isError) return <ErrorExplanation error={caps.error} />;
  const visible = caps.data.operations.filter((o) => o.kind !== "query" || o.type === "heartbeat.preview");
  const now = visible.filter((o) => o.implemented);
  const later = visible.filter((o) => !o.implemented);
  const item = (o: OpsOperation) => (
    <li key={o.type} className="flex flex-wrap items-center gap-x-2 gap-y-1">
      <span className="font-medium">{op(o.type)}</span>
      {!o.implemented ? <Badge variant="outline">{t("comingInPhase", { phase: o.phase })}</Badge> : null}
      {o.fourEyes ? <Badge variant="warning">{t("fourEyesTag")}</Badge> : null}
      {o.destructive && o.implemented ? <Badge variant="neutral">{t("destructiveTag")}</Badge> : null}
    </li>
  );
  return (
    <Card>
      <CardHeader>
        <CardTitle>{t("capabilitiesTitle")}</CardTitle>
        <CardDescription>
          {t("capabilitiesDescription")}
          {caps.data.source === "static" ? <span className="mt-1 block">{t("capabilitiesStatic")}</span> : null}
        </CardDescription>
      </CardHeader>
      <CardContent className="grid gap-6 text-sm md:grid-cols-2">
        <section aria-labelledby="caps-now">
          <h3 id="caps-now" className="mb-2 flex items-center gap-2 font-semibold">
            <CheckCircle2 className="size-4 text-success" aria-hidden="true" />
            {t("availableNow")}
          </h3>
          <ul className="flex flex-col gap-1.5">{now.map(item)}</ul>
        </section>
        <section aria-labelledby="caps-later">
          <h3 id="caps-later" className="mb-2 flex items-center gap-2 font-semibold">
            <Clock className="size-4 text-muted" aria-hidden="true" />
            {t("comingLater")}
          </h3>
          <ul className="flex flex-col gap-1.5">{later.map(item)}</ul>
        </section>
      </CardContent>
    </Card>
  );
}
