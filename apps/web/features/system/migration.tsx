"use client";

import { useMutation, useQuery, useQueryClient } from "@tanstack/react-query";
import { CheckCircle2, CircleAlert, Download, PackageOpen, RefreshCw, ServerCog, Truck } from "lucide-react";
import { useLocale, useTranslations } from "next-intl";
import { useId, useState, type ReactNode } from "react";
import { Button } from "@/components/ui/button";
import { Callout } from "@/components/ui/callout";
import { Card, CardContent, CardDescription, CardHeader, CardTitle } from "@/components/ui/card";
import { Input } from "@/components/ui/input";
import { Label } from "@/components/ui/label";
import { Skeleton } from "@/components/ui/skeleton";
import { Link } from "@/i18n/navigation";
import { opsApi } from "@/lib/api/endpoints";
import { TERMINAL_JOB_STATES, type MigrationOverview, type OpsJob } from "@/lib/api/system-types";
import { confirmationPhrase, matchConfirmation } from "@/lib/cert-secrets";
import { saveDownloadedFile } from "@/lib/download";
import { PASSPHRASE_MIN, artifactAvailable, passphraseProblem, passphraseStrength, type PassphraseStrength } from "@/lib/hardening";
import { useInstant } from "@/lib/use-format";
import { sha256Hex } from "./diagnostics";
import { ActionError } from "./lock";
import {
  AgentNotConnected,
  ErrorExplanation,
  JobStateBadge,
  Meter,
  OPS_KEY,
  ReasonField,
  reasonProblem,
  useBytes,
  useNow,
} from "./shared";
import { RollbackRequested } from "./update-rollback";

export const MIGRATION_KEY = [...OPS_KEY, "migration"] as const;

/** Packages up to this size are checked against their SHA-256 in the browser; larger ones by the administrator. */
const VERIFY_MAX_BYTES = 256 * 1024 * 1024;
const DEFAULT_TTL_HOURS = 24;

/**
 * Taşınma (kurulum-yonetimi §8, O7): the migration package that moves the whole installation to a new server. The
 * export is a four-eyes operation with a typed confirmation and a passphrase that only travels with the request
 * (never stored in the browser); the finished package can be downloaded for 24 hours. Restoring happens on the new
 * server with the installer.
 */
export function SystemMigration() {
  const t = useTranslations("system.migration");
  const tc = useTranslations("system.common");
  const qc = useQueryClient();
  const instant = useInstant();
  const [requested, setRequested] = useState<OpsJob | null>(null);
  const overview = useQuery({
    queryKey: MIGRATION_KEY,
    queryFn: opsApi.migration,
    refetchInterval: (q) => {
      const d = q.state.data;
      if (!d) return 60_000;
      return d.exports.some((j) => !TERMINAL_JOB_STATES.includes(j.state) && j.state !== "PENDING_APPROVAL") ? 5_000 : d.open ? 20_000 : 60_000;
    },
  });
  const d = overview.data;

  return (
    <div className="flex flex-col gap-6">
      <div className="flex flex-wrap items-center justify-between gap-3">
        <p className="text-sm text-muted" aria-live="polite">
          {overview.dataUpdatedAt ? tc("updatedAt", { time: instant(overview.dataUpdatedAt) }) : null}
        </p>
        <Button variant="secondary" size="sm" onClick={() => void overview.refetch()} loading={overview.isFetching}>
          <RefreshCw aria-hidden="true" />
          {tc("refresh")}
        </Button>
      </div>
      <Callout variant="info">{t("intro")}</Callout>
      {requested ? <RollbackRequested job={requested} onDismiss={() => setRequested(null)} /> : null}

      {overview.isPending ? (
        <div className="flex flex-col gap-4" aria-busy="true">
          <Skeleton className="h-40" />
          <Skeleton className="h-72" />
        </div>
      ) : !d ? (
        <ErrorExplanation error={overview.error} />
      ) : (
        <>
          {overview.isRefetchError ? <ErrorExplanation error={overview.error} variant="warning" /> : null}
          {!d.agentConfigured ? <AgentNotConnected /> : null}
          {d.agentError ? <ErrorExplanation error={d.agentError.code} detail={d.agentError.message} variant="warning" /> : null}
          {d.agent?.imported ? <ImportedCard imported={d.agent.imported} /> : null}
          {d.agent?.pending ? (
            <Callout variant="info" title={t("pendingTitle")}>
              <PlainValues value={d.agent.pending} />
            </Callout>
          ) : null}
          <ContentsCard />
          <ExportCard
            data={d}
            onRequested={async (job) => {
              setRequested(job);
              await qc.invalidateQueries({ queryKey: OPS_KEY });
            }}
          />
          <ExportsCard data={d} />
          <RestoreCard />
        </>
      )}
    </div>
  );
}

/* ---------- what the package is ---------- */

function ContentsCard() {
  const t = useTranslations("system.migration");
  return (
    <Card>
      <CardHeader>
        <CardTitle className="flex items-center gap-2">
          <PackageOpen className="size-5 text-accent" aria-hidden="true" />
          {t("contentsTitle")}
        </CardTitle>
        <CardDescription>{t("contentsDescription")}</CardDescription>
      </CardHeader>
      <CardContent className="flex flex-col gap-4 text-sm">
        <ul className="flex list-disc flex-col gap-1 ps-5">
          <li>{t("contentsBackup")}</li>
          <li>{t("contentsConfig")}</li>
          <li>{t("contentsKeys")}</li>
          <li>{t("contentsCerts")}</li>
          <li>{t("contentsLedger")}</li>
        </ul>
        <Callout variant="warning" title={t("safetyTitle")}>
          <ul className="flex list-disc flex-col gap-1 ps-5">
            <li>{t("safetyEncrypted")}</li>
            <li>{t("safetyPassphrase")}</li>
            <li>{t("safetyDelete")}</li>
          </ul>
        </Callout>
      </CardContent>
    </Card>
  );
}

/* ---------- export request (four-eyes) ---------- */

const STRENGTH_TONE: Record<PassphraseStrength, "success" | "warning" | "danger" | "neutral"> = {
  empty: "neutral",
  weak: "danger",
  fair: "warning",
  good: "success",
  strong: "success",
};
const STRENGTH_VALUE: Record<PassphraseStrength, number> = { empty: 0, weak: 1, fair: 2, good: 3, strong: 4 };

function ExportCard({ data, onRequested }: { data: MigrationOverview; onRequested: (job: OpsJob) => Promise<void> }) {
  const t = useTranslations("system.migration");
  const tr = useTranslations("system.restore");
  const tc = useTranslations("system.common");
  const locale = useLocale();
  const id = useId();
  const [reason, setReason] = useState("");
  const [passphrase, setPassphrase] = useState("");
  const [repeat, setRepeat] = useState("");
  const [typed, setTyped] = useState("");
  const [touched, setTouched] = useState(false);
  const [pending, setPending] = useState(false);
  const [error, setError] = useState<unknown>(null);
  const policy = useQuery({ queryKey: [...OPS_KEY, "policy"], queryFn: opsApi.policy });

  const min = data.passphraseMin > 0 ? data.passphraseMin : PASSPHRASE_MIN;
  const words = data.confirmation ?? [];
  const phrase = confirmationPhrase(words, locale, data.shortName);
  const matched = matchConfirmation(typed, words, data.shortName, locale);
  const problem = passphraseProblem(passphrase, repeat, min);
  const strength = passphraseStrength(passphrase, min);
  const fourEyes = policy.data?.fourEyes ?? true;
  const open = data.open ? data.exports.find((j) => j.id === data.open) ?? null : null;

  const passError =
    touched && problem && problem !== "mismatch"
      ? problem === "required"
        ? t("passphraseRequired")
        : problem === "short"
          ? t("passphraseShort", { min })
          : t("passphraseLong")
      : null;
  const repeatError = touched && problem === "mismatch" ? t("passphraseMismatch") : null;
  const confirmError =
    typed.trim() !== "" && matched === null ? tr("confirmMismatch") : touched && typed.trim() === "" ? t("confirmRequired") : null;

  const submit = async () => {
    setTouched(true);
    if (reasonProblem(reason, "required") || problem || matched === null || phrase === "") return;
    setPending(true);
    setError(null);
    try {
      const job = await opsApi.requestApproval({
        type: "migration.export",
        reason: reason.trim(),
        // The canonical phrase the typed text matched (case and blanks normalised); the API compares it again.
        confirmation: matched,
        passphrase,
      });
      setReason("");
      setTyped("");
      setTouched(false);
      await onRequested(job);
    } catch (e) {
      setError(e);
    } finally {
      // The passphrase is never kept in the browser: cleared after every attempt.
      setPassphrase("");
      setRepeat("");
      setPending(false);
    }
  };

  return (
    <Card>
      <CardHeader>
        <CardTitle className="flex items-center gap-2">
          <Truck className="size-5 text-accent" aria-hidden="true" />
          {t("exportTitle")}
        </CardTitle>
        <CardDescription>{t("exportDescription")}</CardDescription>
      </CardHeader>
      <CardContent className="flex flex-col gap-4 text-sm">
        {!data.agentConfigured ? (
          <p className="text-muted">{t("exportNeedsAgent")}</p>
        ) : data.open ? (
          <Callout
            variant="warning"
            title={open?.state === "PENDING_APPROVAL" || !open ? tr("pendingTitle") : t("openTitle")}
            action={
              <div className="flex flex-wrap gap-2">
                {open?.state === "PENDING_APPROVAL" || !open ? (
                  <Button asChild size="sm" variant="secondary">
                    <Link href="/panel/admin/system/approvals">{tr("openApprovals")}</Link>
                  </Button>
                ) : null}
                <Button asChild size="sm" variant="ghost">
                  <Link href={`/panel/admin/system/jobs/${data.open}`}>{tc("viewJob")}</Link>
                </Button>
              </div>
            }
          >
            {t("openBody")}
          </Callout>
        ) : (
          <form
            className="flex flex-col gap-4"
            onSubmit={(e) => {
              e.preventDefault();
              void submit();
            }}
          >
            <Callout variant={fourEyes ? "info" : "warning"}>{fourEyes ? tr("fourEyesOn") : tr("fourEyesOff")}</Callout>
            <ReasonField value={reason} onChange={setReason} mode="required" showError={touched} />

            <div className="flex max-w-md flex-col gap-1.5">
              <Label htmlFor={`${id}-pass`} required>
                {t("passphrase")}
              </Label>
              <Input
                id={`${id}-pass`}
                type="password"
                value={passphrase}
                autoComplete="new-password"
                spellCheck={false}
                onChange={(e) => setPassphrase(e.target.value)}
                aria-required
                aria-invalid={passError ? true : undefined}
                aria-describedby={`${id}-pass-hint ${id}-pass-strength${passError ? ` ${id}-pass-error` : ""}`}
              />
              <p id={`${id}-pass-hint`} className="text-xs text-muted">
                {t("passphraseHint", { min })}
              </p>
              {passphrase !== "" ? (
                <div className="flex flex-col gap-1">
                  <Meter
                    label={t("strengthLabel")}
                    value={STRENGTH_VALUE[strength]}
                    max={4}
                    valueText={t(`strength.${strength}`)}
                    tone={STRENGTH_TONE[strength]}
                  />
                  <p id={`${id}-pass-strength`} className="text-xs text-muted" aria-live="polite">
                    {t("strengthValue", { value: t(`strength.${strength}`) })}
                  </p>
                </div>
              ) : (
                <span id={`${id}-pass-strength`} className="sr-only" />
              )}
              {passError ? (
                <p id={`${id}-pass-error`} className="text-xs font-medium text-danger">
                  {passError}
                </p>
              ) : null}
            </div>

            <div className="flex max-w-md flex-col gap-1.5">
              <Label htmlFor={`${id}-repeat`} required>
                {t("passphraseRepeat")}
              </Label>
              <Input
                id={`${id}-repeat`}
                type="password"
                value={repeat}
                autoComplete="new-password"
                spellCheck={false}
                onChange={(e) => setRepeat(e.target.value)}
                aria-required
                aria-invalid={repeatError ? true : undefined}
                aria-describedby={repeatError ? `${id}-repeat-error` : undefined}
              />
              {repeatError ? (
                <p id={`${id}-repeat-error`} className="text-xs font-medium text-danger">
                  {repeatError}
                </p>
              ) : null}
            </div>

            <div className="flex max-w-md flex-col gap-1.5">
              <Label htmlFor={`${id}-confirm`} required>
                {tr("confirmLabel", { phrase: phrase || "–" })}
              </Label>
              <Input
                id={`${id}-confirm`}
                value={typed}
                autoComplete="off"
                spellCheck={false}
                onChange={(e) => setTyped(e.target.value)}
                aria-required
                aria-invalid={confirmError ? true : undefined}
                aria-describedby={`${id}-confirm-hint`}
              />
              <p id={`${id}-confirm-hint`} className={confirmError ? "text-xs font-medium text-danger" : "text-xs text-muted"}>
                {confirmError ?? t("confirmHint")}
              </p>
            </div>

            {error ? <ActionError error={error} /> : null}
            <div>
              <Button type="submit" variant="danger" loading={pending}>
                {fourEyes ? t("submit") : t("submitDirect")}
              </Button>
            </div>
          </form>
        )}
      </CardContent>
    </Card>
  );
}

/* ---------- export jobs and the download ---------- */

function ExportsCard({ data }: { data: MigrationOverview }) {
  const t = useTranslations("system.migration");
  const td = useTranslations("system.diagnostics");
  const tc = useTranslations("system.common");
  const instant = useInstant();
  const bytes = useBytes();
  const now = useNow(60_000);
  const ttl = data.agent?.artifactTtlHours ?? DEFAULT_TTL_HOURS;
  const [check, setCheck] = useState<{ id: string; ok: boolean | null } | null>(null);
  const [downloadError, setDownloadError] = useState<unknown>(null);
  const download = useMutation({
    mutationFn: async (job: OpsJob) => {
      setDownloadError(null);
      setCheck(null);
      const res = await opsApi.artifact(job.id);
      if (res.kind !== "file") return;
      const expected = res.headers.get("X-Artifact-Sha256") ?? job.artifact?.sha256 ?? null;
      if (expected && res.file.blob.size <= VERIFY_MAX_BYTES) {
        setCheck({ id: job.id, ok: expected === (await sha256Hex(res.file.blob)) });
      } else {
        setCheck({ id: job.id, ok: null });
      }
      saveDownloadedFile(res.file, job.artifact?.name ?? `rdlultra-migration-${job.id}.ultra`);
    },
    onError: setDownloadError,
  });

  return (
    <Card>
      <CardHeader>
        <CardTitle className="flex items-center gap-2">
          <Download className="size-5 text-accent" aria-hidden="true" />
          {t("exportsTitle")}
        </CardTitle>
        <CardDescription>{t("exportsDescription", { hours: ttl })}</CardDescription>
      </CardHeader>
      <CardContent className="flex flex-col gap-3 text-sm">
        {data.exports.length === 0 ? (
          <p className="text-muted">{t("exportsEmpty")}</p>
        ) : (
          <ul className="flex flex-col divide-y divide-border rounded-md border border-border">
            {data.exports.map((j) => {
              const available = j.state === "SUCCEEDED" && !!j.artifact && artifactAvailable(j.finishedAt, ttl, now);
              return (
                <li key={j.id} className="flex flex-col gap-2 p-3">
                  <div className="flex flex-wrap items-center justify-between gap-2">
                    <div className="flex flex-wrap items-center gap-2">
                      <span className="font-medium">{instant(j.requestedAt)}</span>
                      <JobStateBadge state={j.state} />
                    </div>
                    <div className="flex flex-wrap gap-2">
                      <Button asChild size="sm" variant="ghost">
                        <Link href={`/panel/admin/system/jobs/${j.id}`}>{tc("viewJob")}</Link>
                      </Button>
                      {available ? (
                        <Button
                          size="sm"
                          variant="secondary"
                          aria-label={t("downloadLabel", { time: instant(j.requestedAt) })}
                          loading={download.isPending && download.variables?.id === j.id}
                          onClick={() => download.mutate(j)}
                        >
                          <Download aria-hidden="true" />
                          {t("download")}
                        </Button>
                      ) : null}
                    </div>
                  </div>
                  <dl className="grid gap-x-4 gap-y-1 text-xs sm:grid-cols-[auto_1fr]">
                    <dt className="text-muted">{t("requestedBy")}</dt>
                    <dd>{j.requestedByName ?? "–"}</dd>
                    {j.approvedByName ? (
                      <>
                        <dt className="text-muted">{t("approvedBy")}</dt>
                        <dd>{j.approvedByName}</dd>
                      </>
                    ) : null}
                    {j.state === "PENDING_APPROVAL" && j.expiresAt ? (
                      <>
                        <dt className="text-muted">{t("approvalExpires")}</dt>
                        <dd>{instant(j.expiresAt)}</dd>
                      </>
                    ) : null}
                    {j.artifact?.name ? (
                      <>
                        <dt className="text-muted">{td("colFile")}</dt>
                        <dd className="font-mono break-all">{j.artifact.name}</dd>
                      </>
                    ) : null}
                    {j.artifact ? (
                      <>
                        <dt className="text-muted">{td("size")}</dt>
                        <dd>{bytes(j.artifact.size)}</dd>
                        <dt className="text-muted">{td("sha256")}</dt>
                        <dd className="font-mono break-all">{j.artifact.sha256 ?? "–"}</dd>
                      </>
                    ) : null}
                  </dl>
                  {j.state === "SUCCEEDED" && j.artifact && !available ? <p className="text-xs text-muted">{t("expired", { hours: ttl })}</p> : null}
                  {check?.id === j.id ? (
                    check.ok === null ? (
                      <p className="text-xs text-muted" role="status">
                        {t("verifyManually")} <code className="font-mono">{"sha256sum"}</code>
                      </p>
                    ) : (
                      <p className={check.ok ? "flex items-center gap-1.5 text-success" : "flex items-center gap-1.5 text-danger"} role="status">
                        {check.ok ? <CheckCircle2 className="size-4" aria-hidden="true" /> : <CircleAlert className="size-4" aria-hidden="true" />}
                        {check.ok ? td("verified") : td("mismatch")}
                      </p>
                    )
                  ) : null}
                  {j.errorCode ? <ErrorExplanation error={j.errorCode} detail={j.errorDetail} /> : null}
                </li>
              );
            })}
          </ul>
        )}
        {downloadError ? <ErrorExplanation error={downloadError} /> : null}
      </CardContent>
    </Card>
  );
}

/* ---------- restoring on the new server ---------- */

function Command({ children }: { children: ReactNode }) {
  return (
    <pre tabIndex={0} className="overflow-x-auto rounded-md border border-border bg-surface-2 p-3 font-mono text-xs">
      {children}
    </pre>
  );
}

function RestoreCard() {
  const t = useTranslations("system.migration");
  return (
    <Card>
      <CardHeader>
        <CardTitle className="flex items-center gap-2">
          <ServerCog className="size-5 text-accent" aria-hidden="true" />
          {t("restoreTitle")}
        </CardTitle>
        <CardDescription>{t("restoreDescription")}</CardDescription>
      </CardHeader>
      <CardContent className="flex flex-col gap-4 text-sm">
        <ol className="flex list-decimal flex-col gap-3 ps-5">
          <li className="flex flex-col gap-1.5">
            <span>{t("restoreStepCopy")}</span>
          </li>
          <li className="flex flex-col gap-1.5">
            <span>{t("restoreStepRun")}</span>
            <Command>{"sudo bash install.sh --restore paket.ultra [--domain yeni.alan.adi]"}</Command>
            <span className="text-muted">{t("restoreStepPassphrase")}</span>
            <Command>{"--passphrase-file /root/paket.parola\n--passphrase-stdin"}</Command>
          </li>
          <li>{t("restoreStepVersion")}</li>
          <li>{t("restoreStepDomain")}</li>
        </ol>
        <Callout variant="danger" title={t("afterTitle")}>
          <ul className="flex list-disc flex-col gap-1 ps-5">
            <li>{t("afterShutdown")}</li>
            <li>{t("afterDns")}</li>
            <li>{t("afterDelete")}</li>
          </ul>
        </Callout>
      </CardContent>
    </Card>
  );
}

/* ---------- this installation came from a package ---------- */

const IMPORTED_KEYS = ["importedAt", "sourceVersion", "backupId", "domain", "sourceDomain"] as const;
const ISO_TIME = /^\d{4}-\d{2}-\d{2}T\d{2}:\d{2}/;

function useValueText(): (v: unknown) => string {
  const instant = useInstant();
  return (v) => {
    if (v === null || v === undefined || v === "") return "–";
    if (typeof v === "string") return ISO_TIME.test(v) ? instant(v) : v;
    if (typeof v === "object") return JSON.stringify(v);
    return String(v);
  };
}

function ImportedCard({ imported }: { imported: Record<string, unknown> }) {
  const t = useTranslations("system.migration.imported");
  const text = useValueText();
  const label = (k: string) => ((IMPORTED_KEYS as readonly string[]).includes(k) ? t(`fields.${k as (typeof IMPORTED_KEYS)[number]}`) : k);
  const entries = [
    ...IMPORTED_KEYS.filter((k) => k in imported).map((k) => [k, imported[k]] as const),
    ...Object.entries(imported).filter(([k]) => !(IMPORTED_KEYS as readonly string[]).includes(k)),
  ];
  return (
    <Card>
      <CardHeader>
        <CardTitle className="flex items-center gap-2">
          <PackageOpen className="size-5 text-accent" aria-hidden="true" />
          {t("title")}
        </CardTitle>
        <CardDescription>{t("description")}</CardDescription>
      </CardHeader>
      <CardContent className="text-sm">
        <dl className="grid gap-x-4 gap-y-1.5 sm:grid-cols-[minmax(10rem,auto)_1fr]">
          {entries.map(([k, v]) => (
            <div key={k} className="contents">
              <dt className={(IMPORTED_KEYS as readonly string[]).includes(k) ? "text-muted" : "font-mono text-xs text-muted"}>{label(k)}</dt>
              <dd className="min-w-0 break-words">{text(v)}</dd>
            </div>
          ))}
        </dl>
      </CardContent>
    </Card>
  );
}

function PlainValues({ value }: { value: Record<string, unknown> }) {
  const text = useValueText();
  return (
    <dl className="mt-1 grid gap-x-4 gap-y-1 text-xs sm:grid-cols-[auto_1fr]">
      {Object.entries(value).map(([k, v]) => (
        <div key={k} className="contents">
          <dt className="font-mono text-muted">{k}</dt>
          <dd className="font-mono break-all">{text(v)}</dd>
        </div>
      ))}
    </dl>
  );
}
