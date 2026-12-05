"use client";

import { TriangleAlert, Undo2 } from "lucide-react";
import { useTranslations } from "next-intl";
import type { ReactNode } from "react";
import { Callout } from "@/components/ui/callout";
import type { DrillResult } from "@/lib/api/system-types";
import { hostActionKey } from "@/lib/update-window";
import { useInstant } from "@/lib/use-format";
import { DrillResultView } from "./backup-drills";
import { useServiceLabel } from "./config-shared";
import { KeyValues, useBytes, useDuration, useSecretLabel, useSecretPurposeLabel } from "./shared";

type Result = Record<string, unknown>;

const str = (v: unknown): string | null => (typeof v === "string" && v !== "" ? v : null);
const num = (v: unknown): number | null => (typeof v === "number" && Number.isFinite(v) ? v : null);
const strings = (v: unknown): string[] => (Array.isArray(v) ? v.filter((x): x is string => typeof x === "string") : []);
const isRecord = (v: unknown): v is Result => typeof v === "object" && v !== null && !Array.isArray(v);

function rest(result: Result, known: readonly string[]): Result {
  return Object.fromEntries(Object.entries(result).filter(([k]) => !known.includes(k)));
}

function Rows({ rows }: { rows: [string, ReactNode][] }) {
  return (
    <dl className="grid gap-x-4 gap-y-1.5 text-sm sm:grid-cols-[auto_1fr]">
      {rows.map(([k, v]) => (
        <div key={k} className="contents">
          <dt className="text-muted">{k}</dt>
          <dd className="break-words">{v}</dd>
        </div>
      ))}
    </dl>
  );
}

function Other({ value }: { value: Result }) {
  const t = useTranslations("system.jobResult");
  if (Object.keys(value).length === 0) return null;
  return (
    <div>
      <p className="mb-1 text-xs font-medium text-muted">{t("other")}</p>
      <KeyValues value={value} />
    </div>
  );
}

const RESTORE_KEYS = ["backup", "targetTime", "keptVolumes", "durationSeconds", "rolledBack"] as const;

function RestoreResult({ result }: { result: Result }) {
  const t = useTranslations("system.jobResult");
  const instant = useInstant();
  const duration = useDuration();
  const kept = strings(result.keptVolumes);
  const target = str(result.targetTime);
  const rows: [string, ReactNode][] = [
    [t("backup"), <span key="b" className="font-mono text-xs">{str(result.backup) ?? "–"}</span>],
    [t("targetTime"), target ? instant(target) : t("targetEnd")],
  ];
  if (num(result.durationSeconds) !== null) rows.push([t("duration"), duration(num(result.durationSeconds))]);
  if (kept.length > 0) {
    rows.push([
      t("keptVolumes"),
      <span key="k" className="flex flex-col gap-1">
        <span className="font-mono text-xs break-all">{kept.join(", ")}</span>
        <span className="text-xs text-muted">{t("keptVolumesHint")}</span>
      </span>,
    ]);
  }
  return (
    <div className="flex flex-col gap-3">
      {result.rolledBack === true ? (
        <Callout variant="warning">
          <span className="inline-flex items-center gap-1.5">
            <Undo2 className="size-4 shrink-0" aria-hidden="true" />
            {t("rolledBack")}
          </span>
        </Callout>
      ) : null}
      <Rows rows={rows} />
      <Other value={rest(result, RESTORE_KEYS)} />
    </div>
  );
}

const OFFSITE_KEYS = ["mode", "backup", "files", "bytes", "durationSeconds", "remote", "retentionDeleted"] as const;

function OffsiteResult({ result }: { result: Result }) {
  const t = useTranslations("system.jobResult");
  const bytes = useBytes();
  const duration = useDuration();
  const mode = str(result.mode);
  const deleted = strings(result.retentionDeleted);
  const rows: [string, ReactNode][] = [];
  if (mode) rows.push([t("mode"), mode === "test" ? t("modeTest") : mode === "copy" ? t("modeCopy") : mode]);
  if (str(result.backup)) rows.push([t("backup"), <span key="b" className="font-mono text-xs">{str(result.backup)}</span>]);
  if (num(result.files) !== null) rows.push([t("files"), num(result.files)]);
  if (num(result.bytes) !== null) rows.push([t("bytes"), bytes(num(result.bytes))]);
  if (num(result.durationSeconds) !== null) rows.push([t("duration"), duration(num(result.durationSeconds))]);
  if (str(result.remote)) rows.push([t("remote"), <span key="r" className="font-mono text-xs break-all">{str(result.remote)}</span>]);
  if (Array.isArray(result.retentionDeleted)) {
    rows.push([
      t("retentionDeleted"),
      deleted.length > 0 ? <span key="d" className="font-mono text-xs break-all">{deleted.join(", ")}</span> : "–",
    ]);
  }
  return (
    <div className="flex flex-col gap-3">
      <Rows rows={rows} />
      <Other value={rest(result, OFFSITE_KEYS)} />
    </div>
  );
}

const UPDATE_KEYS = [
  "kind",
  "from",
  "to",
  "backup",
  "schemaBefore",
  "schemaAfter",
  "keptVolume",
  "agentUpdated",
  "warnings",
  "hostActionRequired",
  "durationSeconds",
] as const;
const KNOWN_WARNINGS = ["agent_not_updated", "rehearsal_skipped"] as const;

/** update.run / update.rollback: versions, pre-update backup, schema, kept database, warnings and host actions. */
function UpdateResult({ result }: { result: Result }) {
  const t = useTranslations("system.jobResult");
  const tc = useTranslations("system.common");
  const duration = useDuration();
  const kind = str(result.kind);
  const warnings = strings(result.warnings);
  const actions = strings(result.hostActionRequired);
  const rows: [string, ReactNode][] = [];
  if (kind) rows.push([t("kind"), kind === "rollback" ? t("kindRollback") : kind === "update" ? t("kindUpdate") : kind]);
  if (str(result.from) || str(result.to)) {
    rows.push([t("versions"), <span key="v" className="font-mono text-xs">{`${str(result.from) ?? "–"} → ${str(result.to) ?? "–"}`}</span>]);
  }
  if (str(result.backup)) rows.push([t("preBackup"), <span key="b" className="font-mono text-xs">{str(result.backup)}</span>]);
  if (str(result.schemaBefore) || str(result.schemaAfter)) {
    rows.push([
      t("schema"),
      <span key="s" className="font-mono text-xs">{`${str(result.schemaBefore) ?? "–"} → ${str(result.schemaAfter) ?? "–"}`}</span>,
    ]);
  }
  if (str(result.keptVolume)) {
    rows.push([
      t("keptVolume"),
      <span key="k" className="flex flex-col gap-1">
        <span className="font-mono text-xs break-all">{str(result.keptVolume)}</span>
        <span className="text-xs text-muted">{t("keptVolumeHint")}</span>
      </span>,
    ]);
  }
  if (typeof result.agentUpdated === "boolean") rows.push([t("agentUpdated"), result.agentUpdated ? tc("yes") : tc("no")]);
  if (num(result.durationSeconds) !== null) rows.push([t("duration"), duration(num(result.durationSeconds))]);
  return (
    <div className="flex flex-col gap-3">
      {actions.length > 0 ? (
        <Callout variant="warning" title={t("hostActionTitle")}>
          <ul className="flex list-disc flex-col gap-1 ps-5">
            {actions.map((a) => {
              const key = hostActionKey(a);
              return <li key={a}>{key ? t(`hostActions.${key}`) : <span className="font-mono text-xs">{a}</span>}</li>;
            })}
          </ul>
          <p className="mt-2">{t("hostActionBody")}</p>
        </Callout>
      ) : null}
      {warnings.length > 0 ? (
        <Callout variant="warning" title={t("warningsTitle")}>
          <ul className="flex list-disc flex-col gap-1 ps-5">
            {warnings.map((w) => (
              <li key={w}>
                {(KNOWN_WARNINGS as readonly string[]).includes(w) ? (
                  t(`warnings.${w as (typeof KNOWN_WARNINGS)[number]}`)
                ) : (
                  <span className="inline-flex items-start gap-1.5">
                    <TriangleAlert className="mt-0.5 size-3.5 shrink-0" aria-hidden="true" />
                    <span className="font-mono text-xs break-all">{w}</span>
                  </span>
                )}
              </li>
            ))}
          </ul>
        </Callout>
      ) : null}
      <Rows rows={rows} />
      <Other value={rest(result, UPDATE_KEYS)} />
    </div>
  );
}

const SECRET_KEYS = [
  "secret",
  "durationSeconds",
  "restarted",
  "oldKeyId",
  "newKeyId",
  "oldKid",
  "newKid",
  "counts",
  "ledger",
  "macGraceUntil",
  "historyEntries",
  "warnings",
  "rolledBack",
  "cause",
] as const;
const RESEAL_COLUMNS = ["resealed", "current", "shredded", "unreadable"] as const;

/** secret.rotate (O6): db (restarted services), agent (key ids), kek (per-purpose re-seal counts, ledger, grace). */
function SecretRotateResult({ result }: { result: Result }) {
  const t = useTranslations("system.jobResult.secret");
  const tr = useTranslations("system.jobResult");
  const instant = useInstant();
  const duration = useDuration();
  const secretLabel = useSecretLabel();
  const purpose = useSecretPurposeLabel();
  const service = useServiceLabel();
  const secret = str(result.secret);
  const restarted = strings(result.restarted);
  const warnings = strings(result.warnings);
  const counts = isRecord(result.counts) ? Object.entries(result.counts).filter((e): e is [string, Result] => isRecord(e[1])) : [];
  const ledger = isRecord(result.ledger) ? result.ledger : null;
  const graceUntil = str(result.macGraceUntil);
  const rows: [string, ReactNode][] = [];
  if (secret) rows.push([t("secret"), secretLabel(secret)]);
  if (restarted.length > 0) rows.push([t("restarted"), restarted.map(service).join(", ")]);
  if (str(result.oldKeyId) || str(result.newKeyId)) {
    rows.push([t("keyIds"), <span key="k" className="font-mono text-xs">{`${str(result.oldKeyId) ?? "–"} → ${str(result.newKeyId) ?? "–"}`}</span>]);
  }
  if (str(result.oldKid) || str(result.newKid)) {
    rows.push([t("kids"), <span key="kid" className="font-mono text-xs">{`${str(result.oldKid) ?? "–"} → ${str(result.newKid) ?? "–"}`}</span>]);
  }
  if (graceUntil) rows.push([t("macGraceUntil"), instant(graceUntil)]);
  if (num(result.historyEntries) !== null) rows.push([t("historyEntries"), num(result.historyEntries)]);
  if (ledger && (num(ledger.entries) !== null || num(ledger.rechained) !== null)) {
    rows.push([t("ledger"), t("ledgerValue", { entries: num(ledger.entries) ?? 0, rechained: num(ledger.rechained) ?? 0 })]);
  }
  if (num(result.durationSeconds) !== null) rows.push([tr("duration"), duration(num(result.durationSeconds))]);
  return (
    <div className="flex flex-col gap-3">
      {result.rolledBack === true ? (
        <Callout variant="warning" title={t("rolledBackTitle")}>
          <p>{t("rolledBackBody")}</p>
          {str(result.cause) ? <p className="mt-1 font-mono text-xs break-all">{t("cause", { cause: str(result.cause) ?? "" })}</p> : null}
        </Callout>
      ) : null}
      {warnings.length > 0 ? (
        <Callout variant="warning" title={tr("warningsTitle")}>
          <ul className="flex list-disc flex-col gap-1 ps-5">
            {warnings.map((w) => (
              <li key={w} className="font-mono text-xs break-all">
                {w}
              </li>
            ))}
          </ul>
        </Callout>
      ) : null}
      {rows.length > 0 ? <Rows rows={rows} /> : null}
      {counts.length > 0 ? (
        <div className="overflow-x-auto">
          <table className="w-full min-w-[32rem] text-sm">
            <caption className="mb-1 text-start text-xs font-medium text-muted">{t("countsCaption")}</caption>
            <thead>
              <tr className="border-b border-border text-xs text-muted">
                <th scope="col" className="py-1.5 pe-3 text-start font-medium">
                  {t("purpose")}
                </th>
                {RESEAL_COLUMNS.map((c) => (
                  <th key={c} scope="col" className="py-1.5 pe-3 text-end font-medium">
                    {t(`columns.${c}`)}
                  </th>
                ))}
              </tr>
            </thead>
            <tbody>
              {counts.map(([p, c]) => (
                <tr key={p} className="border-b border-border last:border-0">
                  <th scope="row" className="py-1.5 pe-3 text-start font-normal">
                    {purpose(p)}
                  </th>
                  {RESEAL_COLUMNS.map((col) => (
                    <td key={col} className={col === "unreadable" && (num(c[col]) ?? 0) > 0 ? "py-1.5 pe-3 text-end font-medium text-danger tabular-nums" : "py-1.5 pe-3 text-end tabular-nums"}>
                      {num(c[col]) ?? "–"}
                    </td>
                  ))}
                </tr>
              ))}
            </tbody>
          </table>
        </div>
      ) : null}
      <Other value={rest(result, SECRET_KEYS)} />
    </div>
  );
}

/** Known result shapes (restore, drill, offsite, update, secret rotation) rendered readably; anything else as key/values. */
export function JobResult({ type, result }: { type: string; result: Result }) {
  if (type === "backup.restore") return <RestoreResult result={result} />;
  if (type === "secret.rotate") return <SecretRotateResult result={result} />;
  if (type === "backup.offsite") return <OffsiteResult result={result} />;
  if (type === "update.run" || type === "update.rollback") return <UpdateResult result={result} />;
  if (type === "backup.verify" && isRecord(result.drill)) {
    return (
      <div className="flex flex-col gap-3">
        <DrillResultView result={result.drill as DrillResult} />
        <Other value={rest(result, ["drill"])} />
      </div>
    );
  }
  return <KeyValues value={result} />;
}
