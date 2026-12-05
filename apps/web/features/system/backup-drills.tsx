"use client";

import { useQuery, useQueryClient } from "@tanstack/react-query";
import { CalendarClock, CheckCircle2, CircleAlert, FlaskConical, XCircle } from "lucide-react";
import { useTranslations } from "next-intl";
import { useId, useState } from "react";
import { Badge } from "@/components/ui/badge";
import { Button } from "@/components/ui/button";
import { Callout } from "@/components/ui/callout";
import { Card, CardContent, CardDescription, CardHeader, CardTitle } from "@/components/ui/card";
import { DataTable, type Column } from "@/components/ui/data-table";
import { EmptyState } from "@/components/ui/empty-state";
import { FormField } from "@/components/ui/form-field";
import { Input } from "@/components/ui/input";
import { Label } from "@/components/ui/label";
import { Skeleton } from "@/components/ui/skeleton";
import { Switch } from "@/components/ui/switch";
import { Link } from "@/i18n/navigation";
import { opsApi } from "@/lib/api/endpoints";
import type { BackupStatus } from "@/lib/api/ops-types";
import { DRILL_COUNT_KEYS, type DrillResult, type DrillRun, type DrillSchedule } from "@/lib/api/system-types";
import { useInstant } from "@/lib/use-format";
import { ActionError } from "./lock";
import { ActionDialog, ErrorExplanation, JobStateBadge, OPS_KEY, RPO_SECONDS, useDuration, useNow } from "./shared";

/** Recovery time objective of a restore (kurulum-yonetimi §7): two hours. */
export const RTO_SECONDS = 2 * 60 * 60;
const INTERVAL_MIN = 30;
const INTERVAL_MAX = 366;
const INTERVAL_DEFAULT = 91;

/** Pass/fail as text + icon (never colour alone). */
function Verdict({ ok, yes, no }: { ok: boolean | null | undefined; yes: string; no: string }) {
  if (ok === null || ok === undefined) return null;
  return ok ? (
    <Badge variant="success">
      <CheckCircle2 aria-hidden="true" />
      {yes}
    </Badge>
  ) : (
    <Badge variant="danger">
      <XCircle aria-hidden="true" />
      {no}
    </Badge>
  );
}

/** A drill's measurements: RTO vs 2 h, RPO vs 15 min, schema version vs expected, restored record counts. */
export function DrillResultView({ result }: { result: DrillResult }) {
  const t = useTranslations("system.drills");
  const duration = useDuration();
  const instant = useInstant();
  const counts = result.counts ?? {};
  const extraCounts = Object.keys(counts).filter((k) => !(DRILL_COUNT_KEYS as readonly string[]).includes(k));
  return (
    <div className="flex flex-col gap-3 text-sm">
      <Verdict ok={result.passed} yes={t("passed")} no={t("failed")} />
      <dl className="grid gap-x-4 gap-y-2 sm:grid-cols-[auto_1fr]">
        <dt className="text-muted">{t("rto")}</dt>
        <dd className="flex flex-wrap items-center gap-2">
          <span>{t("measured", { value: duration(result.rtoSeconds), target: duration(RTO_SECONDS) })}</span>
          <Verdict ok={result.rtoOk} yes={t("withinTarget")} no={t("outsideTarget")} />
        </dd>
        <dt className="text-muted">{t("rpo")}</dt>
        <dd className="flex flex-wrap items-center gap-2">
          <span>
            {result.rpoSeconds === null || result.rpoSeconds === undefined
              ? t("notMeasured")
              : t("measured", { value: duration(result.rpoSeconds), target: duration(RPO_SECONDS) })}
          </span>
          <Verdict ok={result.rpoOk} yes={t("withinTarget")} no={t("outsideTarget")} />
        </dd>
        <dt className="text-muted">{t("schema")}</dt>
        <dd className="flex flex-wrap items-center gap-2">
          <span className="font-mono text-xs">
            {t("schemaValue", { actual: result.schemaVersion ?? "–", expected: result.expectedSchemaVersion ?? "–" })}
          </span>
          <Verdict ok={result.schemaOk} yes={t("matches")} no={t("mismatch")} />
        </dd>
      </dl>
      {Object.keys(counts).length > 0 ? (
        <div>
          <p className="mb-1 font-medium">{t("counts")}</p>
          <dl className="grid grid-cols-[auto_auto] justify-start gap-x-6 gap-y-1">
            {DRILL_COUNT_KEYS.filter((k) => counts[k] !== undefined).map((k) => (
              <div key={k} className="contents">
                <dt className="text-muted">{t(`countKeys.${k}`)}</dt>
                <dd className="text-end tabular-nums">{counts[k]}</dd>
              </div>
            ))}
            {extraCounts.map((k) => (
              <div key={k} className="contents">
                <dt className="font-mono text-xs text-muted">{k}</dt>
                <dd className="text-end tabular-nums">{counts[k]}</dd>
              </div>
            ))}
          </dl>
        </div>
      ) : null}
      {result.lastWrite ? <p className="text-xs text-muted">{t("lastWrite", { time: instant(result.lastWrite) })}</p> : null}
    </div>
  );
}

/** Drill card (kurulum-yonetimi §7 "Tatbikat takvimi"): schedule, last result and history. */
export function DrillsCard({ s }: { s: BackupStatus }) {
  const t = useTranslations("system.drills");
  const drills = useQuery({ queryKey: [...OPS_KEY, "drills"], queryFn: opsApi.drills, refetchInterval: 60_000 });
  const fallback: DrillSchedule | null = s.drills
    ? {
        enabled: s.drills.enabled ?? false,
        intervalDays: s.drills.intervalDays ?? INTERVAL_DEFAULT,
        lastAt: s.drills.lastAt ?? null,
        nextDueAt: s.drills.nextDueAt ?? null,
      }
    : null;
  const schedule = drills.data?.schedule ?? fallback;
  // Lives here: the form remounts (key) when the saved schedule comes back.
  const [saved, setSaved] = useState(false);
  const items = drills.data?.items ?? [];
  const last = items.find((d) => d.drill) ?? null;

  return (
    <Card>
      <CardHeader>
        <CardTitle className="flex items-center gap-2">
          <FlaskConical className="size-5 text-accent" aria-hidden="true" />
          {t("title")}
        </CardTitle>
        <CardDescription>{t("description")}</CardDescription>
      </CardHeader>
      <CardContent className="flex flex-col gap-6">
        {drills.isPending ? (
          <Skeleton className="h-32 w-full" />
        ) : drills.isError && !schedule ? (
          <ErrorExplanation error={drills.error} variant="warning" />
        ) : (
          <>
            {drills.isError ? <ErrorExplanation error={drills.error} variant="warning" /> : null}
            <div className="grid gap-6 lg:grid-cols-2">
              {schedule ? (
                <ScheduleForm
                  key={`${schedule.updatedAt ?? ""}|${schedule.enabled}|${schedule.intervalDays}`}
                  schedule={schedule}
                  saved={saved}
                  setSaved={setSaved}
                />
              ) : null}
              <section aria-labelledby="drill-last-title" className="flex flex-col gap-2">
                <h3 id="drill-last-title" className="font-medium">
                  {t("lastTitle")}
                </h3>
                {last?.drill ? (
                  <>
                    <p className="text-xs text-muted">
                      <LastLine run={last} />
                    </p>
                    <DrillResultView result={last.drill} />
                  </>
                ) : (
                  <p className="text-sm text-muted">{t("never")}</p>
                )}
              </section>
            </div>
            <DrillHistory items={items} />
          </>
        )}
      </CardContent>
    </Card>
  );
}

function LastLine({ run }: { run: DrillRun }) {
  const t = useTranslations("system.drills");
  const instant = useInstant();
  return (
    <>
      {t("lastAt", { time: instant(run.finishedAt ?? run.requestedAt) })} ·{" "}
      <span className="font-mono">{run.backup ?? "–"}</span> ·{" "}
      <Link href={`/panel/admin/system/jobs/${run.id}`} className="underline underline-offset-2">
        {run.id.slice(0, 8)}
      </Link>
    </>
  );
}

function ScheduleForm({
  schedule,
  saved,
  setSaved,
}: {
  schedule: DrillSchedule;
  saved: boolean;
  setSaved: (v: boolean) => void;
}) {
  const t = useTranslations("system.drills");
  const instant = useInstant();
  const qc = useQueryClient();
  const [enabled, setEnabled] = useState(schedule.enabled);
  const [interval, setIntervalDays] = useState(String(schedule.intervalDays || INTERVAL_DEFAULT));
  const [confirm, setConfirm] = useState(false);
  const n = Number(interval);
  const intervalOk = /^\d+$/.test(interval.trim()) && n >= INTERVAL_MIN && n <= INTERVAL_MAX;
  const dirty = enabled !== schedule.enabled || (intervalOk && n !== schedule.intervalDays);
  const now = useNow(60_000);
  const switchId = useId();
  const overdue = schedule.nextDueAt ? Date.parse(schedule.nextDueAt) < now : false;

  return (
    <section aria-labelledby="drill-schedule-title" className="flex flex-col gap-4">
      <h3 id="drill-schedule-title" className="flex items-center gap-2 font-medium">
        <CalendarClock className="size-4 text-muted" aria-hidden="true" />
        {t("scheduleTitle")}
      </h3>
      <form
        className="flex flex-col gap-4"
        onSubmit={(e) => {
          e.preventDefault();
          if (intervalOk) setConfirm(true);
        }}
      >
        <div className="flex items-start gap-3">
          <Switch
            id={switchId}
            checked={enabled}
            onCheckedChange={(v) => {
              setEnabled(v);
              setSaved(false);
            }}
            aria-describedby={`${switchId}-hint`}
          />
          <div className="flex flex-col gap-0.5">
            <Label htmlFor={switchId}>{t("scheduleEnabled")}</Label>
            <p id={`${switchId}-hint`} className="text-xs text-muted">
              {t("scheduleEnabledHint")}
            </p>
          </div>
        </div>
        <FormField
          label={t("intervalLabel")}
          hint={t("intervalHint")}
          error={!intervalOk ? t("intervalInvalid") : undefined}
          required
        >
          {(field) => (
            <Input
              {...field}
              type="number"
              inputMode="numeric"
              min={INTERVAL_MIN}
              max={INTERVAL_MAX}
              step={1}
              className="max-w-32"
              value={interval}
              onChange={(e) => {
                setIntervalDays(e.target.value);
                setSaved(false);
              }}
            />
          )}
        </FormField>
        <div className="flex flex-wrap items-center gap-3">
          <Button type="submit" size="sm" disabled={!dirty || !intervalOk}>
            {t("save")}
          </Button>
          {saved ? (
            <p role="status" className="inline-flex items-center gap-1.5 text-sm text-success">
              <CheckCircle2 className="size-4" aria-hidden="true" />
              {t("saved")}
            </p>
          ) : null}
        </div>
      </form>
      <div className="flex flex-col gap-1 text-sm">
        {schedule.lastAt ? <p>{t("lastAt", { time: instant(schedule.lastAt) })}</p> : <p className="text-muted">{t("never")}</p>}
        {schedule.enabled && schedule.nextDueAt ? (
          overdue ? (
            <p className="inline-flex items-center gap-1.5 font-medium text-warning">
              <CircleAlert className="size-4" aria-hidden="true" />
              {t("overdue", { time: instant(schedule.nextDueAt) })}
            </p>
          ) : (
            <p>{t("nextDue", { time: instant(schedule.nextDueAt) })}</p>
          )
        ) : null}
      </div>
      {!schedule.enabled ? <Callout variant="info">{t("disabledNote")}</Callout> : null}
      <ActionDialog
        open={confirm}
        onOpenChange={setConfirm}
        title={t("saveTitle")}
        description={t("saveDescription")}
        reason="required"
        confirmLabel={t("save")}
        renderError={(e) => <ActionError error={e} />}
        onConfirm={async (reason) => {
          await opsApi.updateDrillSchedule({ enabled, intervalDays: n, reason: reason ?? "" });
          setSaved(true);
          await qc.invalidateQueries({ queryKey: OPS_KEY });
        }}
      />
    </section>
  );
}

function DrillHistory({ items }: { items: DrillRun[] }) {
  const t = useTranslations("system.drills");
  const instant = useInstant();
  const duration = useDuration();
  const columns: Column<DrillRun>[] = [
    {
      id: "when",
      header: t("colWhen"),
      sortValue: (d) => d.requestedAt ?? "",
      cell: (d) => (
        <Link href={`/panel/admin/system/jobs/${d.id}`} className="underline underline-offset-2">
          {instant(d.finishedAt ?? d.requestedAt) || d.id.slice(0, 8)}
        </Link>
      ),
    },
    { id: "backup", header: t("colBackup"), hideBelow: "md", cell: (d) => <span className="font-mono text-xs">{d.backup ?? "–"}</span> },
    {
      id: "trigger",
      header: t("colTrigger"),
      hideBelow: "lg",
      cell: (d) => (d.trigger === "schedule" ? t("triggerSchedule") : t("triggerUser", { name: d.requestedByName ?? "–" })),
    },
    { id: "state", header: t("colState"), cell: (d) => <JobStateBadge state={d.state} /> },
    {
      id: "result",
      header: t("colResult"),
      cell: (d) =>
        d.drill ? (
          <div className="flex flex-wrap items-center gap-2">
            <Verdict ok={d.drill.passed} yes={t("passed")} no={t("failed")} />
            <span className="text-xs text-muted">
              {t("rto")}: {duration(d.drill.rtoSeconds)}
            </span>
          </div>
        ) : d.errorCode ? (
          <span className="font-mono text-xs text-danger">{d.errorCode}</span>
        ) : (
          "–"
        ),
    },
  ];
  return (
    <section aria-labelledby="drill-history-title" className="flex flex-col gap-2">
      <h3 id="drill-history-title" className="font-medium">
        {t("historyTitle")}
      </h3>
      <DataTable
        caption={t("historyCaption")}
        columns={columns}
        rows={items}
        getRowId={(d) => d.id}
        empty={<EmptyState icon={FlaskConical} title={t("historyEmpty")} description={t("historyEmptyBody")} className="py-6" />}
      />
    </section>
  );
}
