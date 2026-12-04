"use client";

import { CheckCircle2, CircleAlert, DatabaseBackup, FileCheck2, HardDrive, Lock, TriangleAlert, Unlock } from "lucide-react";
import { useFormatter, useTranslations } from "next-intl";
import { Badge } from "@/components/ui/badge";
import { Callout } from "@/components/ui/callout";
import { Card, CardContent, CardDescription, CardHeader, CardTitle } from "@/components/ui/card";
import { EmptyState } from "@/components/ui/empty-state";
import { BACKUP_WARNINGS, type BackupStatus } from "@/lib/api/ops-types";
import { useInstant } from "@/lib/use-format";
import { cn } from "@/lib/utils";

type Health = "ok" | "warning" | "critical";
type WarningKey = (typeof BACKUP_WARNINGS)[number];

const CRITICAL: readonly string[] = ["backup_dir_unreadable", "last_backup_failed", "no_base_backup", "wal_archive_stale", "no_wal_archive"];

function isWarningKey(w: string): w is WarningKey {
  return (BACKUP_WARNINGS as readonly string[]).includes(w);
}

function healthOf(s: BackupStatus): Health {
  if (!s.readable || s.warnings.some((w) => CRITICAL.includes(w))) return "critical";
  return s.warnings.length > 0 ? "warning" : "ok";
}

const HEALTH_STYLE: Record<Health, { box: string; icon: typeof CheckCircle2; iconClass: string }> = {
  ok: { box: "border-success/30 bg-success-soft", icon: CheckCircle2, iconClass: "text-success" },
  warning: { box: "border-warning/40 bg-warning-soft", icon: TriangleAlert, iconClass: "text-warning" },
  critical: { box: "border-danger/30 bg-danger-soft", icon: CircleAlert, iconClass: "text-danger" },
};

/** Human duration ("3 h 12 min") from seconds. */
function useDuration() {
  const t = useTranslations("backups");
  return (seconds: number | null | undefined) => {
    if (seconds === null || seconds === undefined) return t("unknown");
    const s = Math.max(0, Math.round(seconds));
    if (s < 60) return t("durationSeconds", { s });
    const m = Math.floor(s / 60);
    if (m < 60) return t("durationMinutes", { m });
    const h = Math.floor(m / 60);
    if (h < 48) return t("durationHours", { h, m: m % 60 });
    return t("durationDays", { d: Math.floor(h / 24), h: h % 24 });
  };
}

/** Read-only view of the backup directory mounted into the API (F8 fields; works without the host agent). */
export function BackupFilesView({ s }: { s: BackupStatus }) {
  const t = useTranslations("backups");
  const instant = useInstant();
  const duration = useDuration();
  const format = useFormatter();
  const health = healthOf(s);
  const style = HEALTH_STYLE[health];
  const HealthIcon = style.icon;
  const wal = s.wal;
  const walAge = wal?.newestAgeSeconds ?? null;
  const ratio = walAge === null ? 1 : Math.min(walAge / s.rpoTargetSeconds, 1);
  const rpoMinutes = Math.round(s.rpoTargetSeconds / 60);
  const baseStale = s.warnings.includes("base_backup_stale");

  return (
    <>
      <section
        role="status"
        aria-labelledby="backup-health"
        className={cn("flex items-start gap-4 rounded-lg border p-5", style.box)}
      >
        <HealthIcon className={cn("mt-0.5 size-6 shrink-0", style.iconClass)} aria-hidden="true" />
        <div className="flex flex-col gap-1">
          <h2 id="backup-health" className="font-serif text-lg font-semibold">
            {t(`health.${health}`)}
          </h2>
          <p className="text-sm text-muted">{t(`healthBody.${health}`)}</p>
          {s.warnings.length > 0 ? (
            <ul className="mt-2 flex list-disc flex-col gap-1 ps-5 text-sm">
              {s.warnings.map((w) => (
                <li key={w}>{isWarningKey(w) ? t(`warnings.${w}`) : w}</li>
              ))}
            </ul>
          ) : null}
        </div>
      </section>

      {!s.readable ? null : (
        <div className="grid gap-4 md:grid-cols-3">
          <Card>
            <CardHeader>
              <CardDescription>{t("latestBackup")}</CardDescription>
              <CardTitle className="text-lg">{s.latestAt ? instant(s.latestAt) : t("none")}</CardTitle>
            </CardHeader>
            <CardContent className="flex flex-wrap items-center gap-2 text-sm">
              {s.latestAgeSeconds !== null ? <span className="text-muted">{t("ago", { duration: duration(s.latestAgeSeconds) })}</span> : null}
              {baseStale ? <Badge variant="warning">{t("stale")}</Badge> : s.latestAt ? <Badge variant="success">{t("fresh")}</Badge> : null}
            </CardContent>
          </Card>
          <Card>
            <CardHeader>
              <CardDescription>{t("lastRun")}</CardDescription>
              <CardTitle className="flex items-center gap-2 text-lg">
                {s.lastRunFailed ? (
                  <>
                    <CircleAlert className="size-5 text-danger" aria-hidden="true" />
                    {t("lastRunFailed")}
                  </>
                ) : (
                  <>
                    <CheckCircle2 className="size-5 text-success" aria-hidden="true" />
                    {t("lastRunOk")}
                  </>
                )}
              </CardTitle>
            </CardHeader>
            <CardContent className="text-sm text-muted">
              {s.lastRunFailed && s.lastFailedAt ? t("failedAt", { at: instant(s.lastFailedAt) }) : t("lastRunHint")}
            </CardContent>
          </Card>
          <Card>
            <CardHeader>
              <CardDescription>{t("rpoTitle", { minutes: rpoMinutes })}</CardDescription>
              <CardTitle className="flex items-center gap-2 text-lg">
                {wal?.withinRpo ? (
                  <CheckCircle2 className="size-5 text-success" aria-hidden="true" />
                ) : (
                  <CircleAlert className="size-5 text-danger" aria-hidden="true" />
                )}
                {walAge === null ? t("noWal") : t("walAge", { duration: duration(walAge) })}
              </CardTitle>
            </CardHeader>
            <CardContent className="flex flex-col gap-2">
              <div
                role="meter"
                aria-label={t("rpoMeterLabel")}
                aria-valuemin={0}
                aria-valuemax={s.rpoTargetSeconds}
                aria-valuenow={Math.min(walAge ?? s.rpoTargetSeconds, s.rpoTargetSeconds)}
                aria-valuetext={wal?.withinRpo ? t("withinRpo", { minutes: rpoMinutes }) : t("outsideRpo", { minutes: rpoMinutes })}
                className="h-2 w-full overflow-hidden rounded-full bg-surface-2"
              >
                <div
                  className={cn("h-full rounded-full", wal?.withinRpo ? (ratio > 0.66 ? "bg-warning" : "bg-success") : "bg-danger")}
                  style={{ width: `${Math.max(ratio * 100, 4)}%` }}
                />
              </div>
              <p className={cn("text-sm font-medium", wal?.withinRpo ? "text-success" : "text-danger")}>
                {wal?.withinRpo ? t("withinRpo", { minutes: rpoMinutes }) : t("outsideRpo", { minutes: rpoMinutes })}
              </p>
              {wal ? (
                <p className="text-xs text-muted">
                  {t("walSegments", { count: wal.segments })}
                  {wal.newestSegment ? <span className="block font-mono break-all">{wal.newestSegment}</span> : null}
                </p>
              ) : null}
            </CardContent>
          </Card>
        </div>
      )}

      {s.readable ? (
        <Card>
          <CardHeader>
            <CardTitle>{t("baseBackups")}</CardTitle>
            <CardDescription>{t("baseBackupsDescription")}</CardDescription>
          </CardHeader>
          {s.baseBackups.length === 0 ? (
            <CardContent>
              <EmptyState icon={DatabaseBackup} title={t("noBackups")} description={t("noBackupsBody")} className="py-6" />
            </CardContent>
          ) : (
            <div className="overflow-x-auto">
              <table className="w-full border-collapse text-sm tabular-nums">
                <caption className="sr-only">{t("baseBackups")}</caption>
                <thead className="bg-surface-2">
                  <tr className="border-y border-border">
                    <th scope="col" className="px-4 py-2.5 text-start font-medium">
                      {t("colTakenAt")}
                    </th>
                    <th scope="col" className="px-4 py-2.5 text-end font-medium">
                      {t("colSize")}
                    </th>
                    <th scope="col" className="hidden px-4 py-2.5 text-end font-medium sm:table-cell">
                      {t("colFiles")}
                    </th>
                    <th scope="col" className="px-4 py-2.5 text-start font-medium">
                      {t("colManifest")}
                    </th>
                    <th scope="col" className="px-4 py-2.5 text-start font-medium">
                      {t("colEncrypted")}
                    </th>
                    <th scope="col" className="hidden px-4 py-2.5 text-start font-medium md:table-cell">
                      {t("colSchema")}
                    </th>
                  </tr>
                </thead>
                <tbody className="divide-y divide-border">
                  {s.baseBackups.map((b) => (
                    <tr key={b.timestamp} className={b.timestamp === s.latest ? "bg-accent-soft/40" : undefined}>
                      <td className="px-4 py-3">
                        <div className="flex flex-col gap-0.5">
                          <span className="font-medium">{b.takenAt ? instant(b.takenAt) : b.timestamp}</span>
                          <span className="flex items-center gap-2 font-mono text-xs text-muted">
                            {b.timestamp}
                            {b.timestamp === s.latest ? <Badge variant="accent">{t("latestTag")}</Badge> : null}
                          </span>
                        </div>
                      </td>
                      <td className="px-4 py-3 text-end whitespace-nowrap">{format.number(b.sizeBytes / 1024 / 1024, { style: "unit", unit: "megabyte", maximumFractionDigits: 1 })}
                      </td>
                      <td className="hidden px-4 py-3 text-end sm:table-cell">{format.number(b.files)}</td>
                      <td className="px-4 py-3">
                        {b.manifestPresent ? (
                          <span className="inline-flex items-center gap-1.5 text-success">
                            <FileCheck2 className="size-4" aria-hidden="true" />
                            {t("manifestOk")}
                          </span>
                        ) : (
                          <span className="inline-flex items-center gap-1.5 text-danger">
                            <CircleAlert className="size-4" aria-hidden="true" />
                            {t("manifestMissing")}
                          </span>
                        )}
                      </td>
                      <td className="px-4 py-3">
                        {b.encrypted ? (
                          <span className="inline-flex items-center gap-1.5">
                            <Lock className="size-4 text-success" aria-hidden="true" />
                            {t("encryptedYes")}
                          </span>
                        ) : (
                          <span className="inline-flex items-center gap-1.5 text-muted">
                            <Unlock className="size-4" aria-hidden="true" />
                            {t("encryptedNo")}
                          </span>
                        )}
                      </td>
                      <td className="hidden px-4 py-3 font-mono text-xs md:table-cell">{b.schemaVersion ?? "–"}</td>
                    </tr>
                  ))}
                </tbody>
              </table>
            </div>
          )}
        </Card>
      ) : null}
    </>
  );
}

/** Server-side recovery commands (K33 fallback path while restore is not available from the panel). */
export function BackupsRunbook() {
  const t = useTranslations("backups.runbook");
  const steps = [
    { title: t("drillTitle"), body: t("drillBody"), command: "infra/backup/drill.sh" },
    { title: t("restoreTitle"), body: t("restoreBody"), command: 'infra/backup/restore.sh latest "2026-11-05 14:30:00+00"' },
    { title: t("manualTitle"), body: t("manualBody"), command: "infra/backup/backup.sh" },
  ];
  return (
    <Card>
      <CardHeader>
        <div className="flex items-start gap-3">
          <HardDrive className="mt-0.5 size-5 shrink-0 text-accent" aria-hidden="true" />
          <div className="flex flex-col gap-1">
            <CardTitle>{t("title")}</CardTitle>
            <CardDescription>{t("description")}</CardDescription>
          </div>
        </div>
      </CardHeader>
      <CardContent className="flex flex-col gap-5">
        {steps.map((s) => (
          <div key={s.command} className="flex flex-col gap-1.5">
            <h3 className="text-sm font-semibold">{s.title}</h3>
            <p className="text-sm text-muted">{s.body}</p>
            {/* Focusable so keyboard users can scroll a command wider than the screen (axe scrollable-region-focusable). */}
            <pre
              tabIndex={0}
              aria-label={s.title}
              className="overflow-x-auto rounded-md border border-border bg-surface-2 px-3 py-2 font-mono text-xs"
            >
              <code>{s.command}</code>
            </pre>
          </div>
        ))}
        <Callout variant="warning">{t("offsite")}</Callout>
      </CardContent>
    </Card>
  );
}
