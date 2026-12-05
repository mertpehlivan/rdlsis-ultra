"use client";

import { useQuery } from "@tanstack/react-query";
import { CheckCircle2, FileDiff, ServerCog, XCircle } from "lucide-react";
import { useTranslations } from "next-intl";
import { useCallback, useEffect, useId, useRef } from "react";
import { Badge } from "@/components/ui/badge";
import { Button } from "@/components/ui/button";
import { Callout } from "@/components/ui/callout";
import { FieldGroup, FormField } from "@/components/ui/form-field";
import { Input, Textarea } from "@/components/ui/input";
import { Label } from "@/components/ui/label";
import { Select } from "@/components/ui/select";
import { Switch } from "@/components/ui/switch";
import { ACME_CAS, ALL_TLS_MODES, CUSTOM_TLS_MODE, RESOURCE_SERVICES, TLS_MODES, type ConfigRender } from "@/lib/api/config-types";
import { opsApi } from "@/lib/api/endpoints";
import { TERMINAL_JOB_STATES } from "@/lib/api/system-types";
import { formatFingerprint } from "@/lib/cert-secrets";
import { diffLines, diffStats, groupProblems, rollbackCause, type InfraForm } from "@/lib/config-settings";
import { Link } from "@/i18n/navigation";
import { cn } from "@/lib/utils";
import { ErrorExplanation, OPS_KEY, StepStatusBadge, useStepLabel } from "./shared";

export const CONFIG_KEY = [...OPS_KEY, "config"] as const;
export const APP_SETTINGS_KEY = [...OPS_KEY, "settings-app"] as const;

/* ---------- labels ---------- */

const PROBLEM_CODES = ["required", "invalid", "too_many", "out_of_range", "not_allowed", "duplicate", "caddy_invalid", "compose_invalid"];

/** Settings problem code (§5.5) → sentence; an unknown code keeps its code. */
export function useSettingsProblem(): (code: string | null | undefined) => string | undefined {
  const t = useTranslations("system.config.problems");
  return useCallback(
    (code) => {
      if (!code) return undefined;
      return PROBLEM_CODES.includes(code) ? t(code as Parameters<typeof t>[0]) : t("unknown", { code });
    },
    [t],
  );
}

const SITE_FIELD_KEYS: Record<string, string> = {
  "site.domain": "domain",
  "site.additionalDomains": "additionalDomains",
  "site.ipAccess": "ipAccess",
  "tls.mode": "tlsMode",
  "tls.acmeEmail": "acmeEmail",
  "tls.acmeCa": "acmeCa",
  "tls.acmeDirectory": "acmeDirectory",
  "tls.acmeCaRoot": "acmeCaRoot",
  "tls.trustedProxies": "trustedProxies",
  "tls.customCertSha256": "customCert",
  "tls.customCaRoot": "customCaRoot",
  "proxy.httpProxy": "httpProxy",
  "proxy.noProxy": "noProxy",
  "backup.time": "backupTime",
  "backup.retentionDays": "retentionDays",
};

/** Document path → field label ("resources.api.memory" → "API sunucusu için bellek"); unknown paths stay as they are. */
export function useFieldLabel(): (path: string) => string {
  const t = useTranslations("system.config.fields");
  const service = useServiceLabel();
  return useCallback(
    (path) => {
      const key = SITE_FIELD_KEYS[path];
      if (key) return t(key as Parameters<typeof t>[0]);
      const m = /^resources\.([^.]+)\.(memory|cpus)$/.exec(path);
      if (m) return t(m[2] === "memory" ? "memoryLabel" : "cpusLabel", { service: service(m[1]) });
      return path;
    },
    [t, service],
  );
}

export function useServiceLabel(): (name: string) => string {
  const t = useTranslations("system.config.services");
  return useCallback(
    (name) => ((RESOURCE_SERVICES as readonly string[]).includes(name) ? t(name as Parameters<typeof t>[0]) : name),
    [t],
  );
}

export function useTlsModeLabel(): (mode: string | null | undefined) => string {
  const t = useTranslations("system.config.tlsModes");
  return useCallback(
    (mode) => (mode && (ALL_TLS_MODES as readonly string[]).includes(mode) ? t(mode as Parameters<typeof t>[0]) : (mode ?? "–")),
    [t],
  );
}

const VERSION_STATE_VARIANT: Record<string, "success" | "accent" | "warning" | "danger" | "neutral" | "outline"> = {
  INSTALLED: "neutral",
  APPLYING: "accent",
  APPLIED: "success",
  SUPERSEDED: "outline",
  ROLLED_BACK: "warning",
  FAILED: "danger",
};

export function VersionStateBadge({ state }: { state: string }) {
  const t = useTranslations("system.config.states");
  const known = state in VERSION_STATE_VARIANT;
  return <Badge variant={VERSION_STATE_VARIANT[state] ?? "neutral"}>{known ? t(state as Parameters<typeof t>[0]) : state}</Badge>;
}

const SOURCES = ["install", "panel", "setup", "revert", "import", "adopted", "seed"];

export function useSourceLabel(): (source: string | null | undefined) => string {
  const t = useTranslations("system.config.sources");
  return useCallback((s) => (s && SOURCES.includes(s) ? t(s as Parameters<typeof t>[0]) : (s ?? "–")), [t]);
}

/* ---------- domain & TLS fields (panel and wizard) ---------- */

export type SiteTlsValues = Pick<
  InfraForm,
  "domain" | "additionalDomains" | "ipAccess" | "tlsMode" | "acmeEmail" | "acmeCa" | "acmeDirectory" | "acmeCaRoot" | "trustedProxies"
>;

export function SiteTlsFields({
  value,
  onChange,
  error,
  serverIp,
  disabled,
  customCert,
  certificatesLink,
}: {
  value: SiteTlsValues;
  onChange: (patch: Partial<SiteTlsValues>) => void;
  /** Translated error of a document path, if any. */
  error: (path: string) => string | undefined;
  serverIp: string | null;
  disabled?: boolean;
  /**
   * The uploaded certificate of the active version (mode custom). Only then is "custom" offered: a certificate
   * is uploaded and first applied on the Certificates page, never chosen here.
   */
  customCert?: { sha256: string } | null;
  /** Panel only: point to the Certificates page (upload of an institutional certificate). */
  certificatesLink?: boolean;
}) {
  const t = useTranslations("system.config");
  const ipId = useId();
  const selectable: string[] = customCert ? [...TLS_MODES, CUSTOM_TLS_MODE] : [...TLS_MODES];
  const modes = selectable.includes(value.tlsMode) ? selectable : [...selectable, value.tlsMode];
  const known = (m: string) => (ALL_TLS_MODES as readonly string[]).includes(m);
  const cas = (ACME_CAS as readonly string[]).includes(value.acmeCa) ? [...ACME_CAS] : [...ACME_CAS, value.acmeCa];
  const ip = serverIp ?? "–";
  return (
    <>
      <FieldGroup legend={t("fields.siteLegend")}>
        <div className="grid gap-5 lg:grid-cols-2">
          <FormField label={t("fields.domain")} hint={t("fields.domainHint")} error={error("site.domain")}>
            {(field) => (
              <Input
                {...field}
                value={value.domain}
                disabled={disabled}
                autoComplete="off"
                spellCheck={false}
                inputMode="url"
                onChange={(e) => onChange({ domain: e.target.value })}
              />
            )}
          </FormField>
          <FormField label={t("fields.additionalDomains")} hint={t("fields.additionalDomainsHint")} error={error("site.additionalDomains")}>
            {(field) => (
              <Textarea
                {...field}
                rows={2}
                value={value.additionalDomains}
                disabled={disabled}
                spellCheck={false}
                className="font-mono text-sm"
                onChange={(e) => onChange({ additionalDomains: e.target.value })}
              />
            )}
          </FormField>
        </div>
        <div className="flex items-start gap-3">
          <Switch
            id={ipId}
            checked={value.ipAccess}
            disabled={disabled}
            onCheckedChange={(v) => onChange({ ipAccess: v })}
            aria-describedby={`${ipId}-hint`}
          />
          <div className="flex flex-col gap-0.5">
            <Label htmlFor={ipId}>{t("fields.ipAccess")}</Label>
            <p id={`${ipId}-hint`} className="text-xs text-muted">
              {t("fields.ipAccessHint", { ip })}
            </p>
          </div>
        </div>
      </FieldGroup>

      <FieldGroup legend={t("fields.tlsLegend")}>
        <div className="grid gap-5 lg:grid-cols-2">
          <FormField
            label={t("fields.tlsMode")}
            hint={known(value.tlsMode) ? t(`tlsModeHints.${value.tlsMode as "acme"}`) : undefined}
            error={error("tls.mode")}
            required
          >
            {(field) => (
              <Select
                {...field}
                value={value.tlsMode}
                disabled={disabled}
                onValueChange={(v) => onChange({ tlsMode: v })}
                options={modes.map((m) => ({
                  value: m,
                  label: known(m) ? t(`tlsModes.${m as "acme"}`) : m,
                }))}
              />
            )}
          </FormField>
          {value.tlsMode === "acme" ? (
            <FormField label={t("fields.acmeEmail")} hint={t("fields.acmeEmailHint")} error={error("tls.acmeEmail")} required>
              {(field) => (
                <Input
                  {...field}
                  type="email"
                  value={value.acmeEmail}
                  disabled={disabled}
                  autoComplete="email"
                  onChange={(e) => onChange({ acmeEmail: e.target.value })}
                />
              )}
            </FormField>
          ) : null}
        </div>
        {value.tlsMode === "acme" ? (
          <div className="flex flex-col gap-4">
            <FormField label={t("fields.acmeCa")} error={error("tls.acmeCa")} required className="lg:max-w-[calc(50%-0.625rem)]">
              {(field) => (
                <Select
                  {...field}
                  value={value.acmeCa}
                  disabled={disabled}
                  onValueChange={(v) => onChange({ acmeCa: v })}
                  options={cas.map((c) => ({
                    value: c,
                    label: (ACME_CAS as readonly string[]).includes(c) ? t(`acmeCas.${c as "custom"}`) : c,
                  }))}
                />
              )}
            </FormField>
            {value.acmeCa === "letsencrypt-staging" ? <Callout variant="warning">{t("fields.stagingWarning")}</Callout> : null}
            {value.acmeCa === "custom" ? (
              <div className="grid gap-5 lg:grid-cols-2">
                <FormField label={t("fields.acmeDirectory")} hint={t("fields.acmeDirectoryHint")} error={error("tls.acmeDirectory")} required>
                  {(field) => (
                    <Input
                      {...field}
                      value={value.acmeDirectory}
                      disabled={disabled}
                      inputMode="url"
                      spellCheck={false}
                      onChange={(e) => onChange({ acmeDirectory: e.target.value })}
                    />
                  )}
                </FormField>
                <FormField label={t("fields.acmeCaRoot")} hint={t("fields.acmeCaRootHint")} error={error("tls.acmeCaRoot")}>
                  {(field) => (
                    <Textarea
                      {...field}
                      rows={4}
                      value={value.acmeCaRoot}
                      disabled={disabled}
                      spellCheck={false}
                      className="font-mono text-xs"
                      onChange={(e) => onChange({ acmeCaRoot: e.target.value })}
                    />
                  )}
                </FormField>
              </div>
            ) : null}
          </div>
        ) : null}
        {value.tlsMode === CUSTOM_TLS_MODE ? (
          <div className="flex flex-col gap-1.5 rounded-md border border-border bg-surface-2 px-3 py-2.5 text-sm">
            <p className="font-medium">{t("fields.customCert")}</p>
            <p className="font-mono text-xs break-all text-muted">
              {customCert?.sha256 ? formatFingerprint(customCert.sha256) : t("fields.customCertMissing")}
            </p>
            {error("tls.customCertSha256") ? <p className="text-xs font-medium text-danger">{error("tls.customCertSha256")}</p> : null}
            <p className="text-xs text-muted">
              {t("fields.customCertNote")}{" "}
              <Link href="/panel/admin/system/certificates" className="font-medium text-accent underline-offset-4 hover:underline">
                {t("fields.certificatesLink")}
              </Link>
            </p>
          </div>
        ) : certificatesLink ? (
          <p className="text-xs text-muted">
            {t("fields.uploadNote")}{" "}
            <Link href="/panel/admin/system/certificates" className="font-medium text-accent underline-offset-4 hover:underline">
              {t("fields.certificatesLink")}
            </Link>
          </p>
        ) : null}
        {value.tlsMode === "external" ? (
          <FormField label={t("fields.trustedProxies")} hint={t("fields.trustedProxiesHint")} error={error("tls.trustedProxies")} required>
            {(field) => (
              <Textarea
                {...field}
                rows={3}
                value={value.trustedProxies}
                disabled={disabled}
                spellCheck={false}
                className="font-mono text-sm lg:max-w-[calc(50%-0.625rem)]"
                onChange={(e) => onChange({ trustedProxies: e.target.value })}
              />
            )}
          </FormField>
        ) : null}
      </FieldGroup>
    </>
  );
}

/* ---------- render (preview) ---------- */

const CHECK_NAMES = ["schema", "caddy", "compose"];
const FILE_ACTION_VARIANT: Record<string, "success" | "accent" | "danger" | "outline"> = {
  create: "success",
  update: "accent",
  delete: "danger",
  unchanged: "outline",
};

/** Checks, problems (field-mapped), services and per-file unified diffs of a render. Nothing has been written. */
export function RenderView({ render }: { render: ConfigRender }) {
  const t = useTranslations("system.config.preview");
  const tc = useTranslations("system.config");
  const problemText = useSettingsProblem();
  const fieldLabel = useFieldLabel();
  const service = useServiceLabel();
  const { byField, general } = groupProblems(render.problems);
  const changed = render.files.filter((f) => f.action !== "unchanged");
  const unchanged = render.files.filter((f) => f.action === "unchanged");
  const actionLabel = (a: string) => (a in FILE_ACTION_VARIANT ? t(`actions.${a as "create"}`) : a);

  return (
    <div className="flex flex-col gap-5">
      {!render.valid ? <Callout variant="danger">{t("invalid")}</Callout> : null}

      <section aria-labelledby="render-checks" className="flex flex-col gap-2">
        <h3 id="render-checks" className="text-sm font-semibold">
          {t("checksTitle")}
        </h3>
        <ul className="flex flex-col gap-2">
          {render.checks.map((c) => (
            <li key={c.name} className="flex flex-col gap-1 rounded-md border border-border px-3 py-2 text-sm">
              <div className="flex flex-wrap items-center justify-between gap-2">
                <span>{CHECK_NAMES.includes(c.name) ? t(`checks.${c.name as "schema"}`) : c.name}</span>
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
              </div>
              {c.detail ? (
                c.detail === "docker_unavailable" ? (
                  <p className="text-xs text-muted">{t("dockerUnavailable")}</p>
                ) : (
                  <pre className="max-h-40 overflow-auto rounded border border-border bg-surface-2 px-2 py-1 font-mono text-xs whitespace-pre-wrap break-all">
                    {c.detail}
                  </pre>
                )
              ) : null}
            </li>
          ))}
        </ul>
      </section>

      {render.problems.length > 0 ? (
        <section aria-labelledby="render-problems" className="flex flex-col gap-2">
          <h3 id="render-problems" className="text-sm font-semibold">
            {t("problemsTitle")}
          </h3>
          <ul className="flex flex-col gap-1.5 text-sm">
            {Object.entries(byField).map(([field, list]) =>
              list.map((p, i) => (
                <li key={`${field}-${i}`} className="rounded-md border border-danger/30 bg-danger-soft px-3 py-2">
                  <span className="font-medium">{fieldLabel(field)}</span>: {problemText(p.code)}
                  {p.detail ? <span className="block font-mono text-xs text-muted">{p.detail}</span> : null}
                </li>
              )),
            )}
            {general.map((p, i) => (
              <li key={`general-${i}`} className="rounded-md border border-danger/30 bg-danger-soft px-3 py-2">
                <span className="font-medium">{t("general")}</span>: {problemText(p.code)}
                {p.detail ? (
                  <pre className="mt-1 max-h-40 overflow-auto font-mono text-xs whitespace-pre-wrap break-all text-muted">{p.detail}</pre>
                ) : null}
              </li>
            ))}
          </ul>
        </section>
      ) : null}

      <section aria-labelledby="render-services" className="flex flex-col gap-2">
        <h3 id="render-services" className="flex items-center gap-2 text-sm font-semibold">
          <ServerCog className="size-4 text-muted" aria-hidden="true" />
          {t("servicesTitle")}
        </h3>
        {render.services.length === 0 ? (
          <p className="text-sm text-muted">{t("servicesNone")}</p>
        ) : (
          <>
            <ul className="flex flex-wrap gap-1.5">
              {render.services.map((s) => (
                <li key={s}>
                  <Badge variant="warning">{service(s)}</Badge>
                </li>
              ))}
            </ul>
            <p className="text-xs text-muted">{t("servicesNote")}</p>
          </>
        )}
      </section>

      <section aria-labelledby="render-files" className="flex flex-col gap-2">
        <h3 id="render-files" className="flex items-center gap-2 text-sm font-semibold">
          <FileDiff className="size-4 text-muted" aria-hidden="true" />
          {t("filesTitle")}
        </h3>
        {changed.length === 0 ? <p className="text-sm text-muted">{t("noFileChanges")}</p> : <p className="text-xs text-muted">{t("diffLegend")}</p>}
        <ul className="flex flex-col gap-3">
          {changed.map((f) => {
            const stats = diffStats(f.diff);
            return (
              <li key={f.path} className="flex flex-col gap-1.5">
                <div className="flex flex-wrap items-center gap-2 text-sm">
                  <code className="font-mono">{f.path}</code>
                  <Badge variant={FILE_ACTION_VARIANT[f.action] ?? "neutral"}>{actionLabel(f.action)}</Badge>
                  {f.diff ? (
                    <span className="font-mono text-xs text-muted">
                      <span className="text-success">{`+${stats.added}`}</span> <span className="text-danger">{`−${stats.removed}`}</span>
                    </span>
                  ) : null}
                </div>
                {f.diff ? <DiffView diff={f.diff} label={t("diffLabel", { path: f.path })} /> : null}
              </li>
            );
          })}
        </ul>
        {unchanged.length > 0 ? (
          <p className="text-xs text-muted">
            {tc("preview.actions.unchanged")}:{" "}
            {unchanged.map((f, i) => (
              <span key={f.path}>
                {i > 0 ? ", " : null}
                <code className="font-mono">{f.path}</code>
              </span>
            ))}
          </p>
        ) : null}
      </section>
    </div>
  );
}

const LINE_CLASS = {
  add: "bg-success-soft text-success",
  del: "bg-danger-soft text-danger",
  hunk: "text-accent",
  meta: "text-muted",
  context: "",
} as const;

/** Unified diff with +/- colouring; the +/- markers stay in the text (colour is not the only cue). */
export function DiffView({ diff, label }: { diff: string; label: string }) {
  const lines = diffLines(diff);
  return (
    <pre
      tabIndex={0}
      aria-label={label}
      className="max-h-80 overflow-auto rounded-md border border-border bg-surface-2 py-1 font-mono text-xs leading-5"
    >
      {lines.map((l, i) => (
        <span key={i} className={cn("block px-3 whitespace-pre", LINE_CLASS[l.kind])}>
          {l.text === "" ? " " : l.text}
        </span>
      ))}
    </pre>
  );
}

/* ---------- config.apply progress and result ---------- */

export interface ConfigJobState {
  state: string;
  steps: { name: string; status: string }[];
  errorCode: string | null;
  errorDetail: string | null;
  result: Record<string, unknown> | null;
}

const CAUSES = ["health_gate_failed", "recreate_failed", "interrupted"];

/** Progress (steps) and outcome of a config.apply job: applied / rolled back (with cause) / failed. */
export function ConfigJobView({ version, job, className }: { version: number | null; job: ConfigJobState; className?: string }) {
  const t = useTranslations("system.config.run");
  const step = useStepLabel();
  const terminal = TERMINAL_JOB_STATES.includes(job.state);
  const v = version ?? "–";
  const result = job.result ?? {};
  const probes = Array.isArray(result.probes) ? (result.probes as { url?: string; ok?: boolean; detail?: string | null }[]) : [];
  const cause = rollbackCause(job.result, job.errorDetail);
  const restored = typeof result.restoredVersion === "number" ? result.restoredVersion : null;

  return (
    <div className={cn("flex flex-col gap-4", className)} aria-live="polite">
      {!terminal ? (
        <Callout variant="accent" title={t("title", { version: v })}>
          {t("body")}
        </Callout>
      ) : job.state === "SUCCEEDED" ? (
        <Callout variant="success" title={t("succeededTitle", { version: v })}>
          {t("succeededBody")}
        </Callout>
      ) : job.state === "ROLLED_BACK" ? (
        <Callout variant="warning" title={t("rolledBackTitle")}>
          <p>{t("rolledBackBody")}</p>
          <p>{t("cause", { cause: cause && CAUSES.includes(cause) ? t(`causes.${cause as "interrupted"}`) : (cause ?? t("causes.unknown")) })}</p>
          {restored !== null ? <p>{t("restored", { version: restored })}</p> : null}
          {job.errorDetail ? (
            <pre className="mt-2 max-h-40 overflow-auto rounded border border-border bg-surface px-2 py-1 font-mono text-xs whitespace-pre-wrap break-all">
              {job.errorDetail}
            </pre>
          ) : null}
        </Callout>
      ) : (
        <div className="flex flex-col gap-2">
          <p className="text-sm font-semibold text-danger">{t("failedTitle")}</p>
          <ErrorExplanation error={job.errorCode ?? job.state.toLowerCase()} detail={job.errorDetail} />
        </div>
      )}

      {job.steps.length > 0 ? (
        <section className="flex flex-col gap-2">
          <h3 className="text-sm font-semibold">{t("stepsTitle")}</h3>
          <ol className="flex flex-col gap-1.5">
            {job.steps.map((s) => (
              <li key={s.name} className="flex items-center justify-between gap-3 rounded-md border border-border px-3 py-1.5 text-sm">
                <span>{step(s.name)}</span>
                <StepStatusBadge status={s.status} />
              </li>
            ))}
          </ol>
        </section>
      ) : null}

      {probes.length > 0 ? (
        <section className="flex flex-col gap-2">
          <h3 className="text-sm font-semibold">{t("probesTitle")}</h3>
          <ul className="flex flex-col gap-1 text-sm">
            {probes.map((p, i) => (
              <li key={`${p.url ?? ""}-${i}`} className="flex flex-wrap items-center gap-2">
                {p.ok ? <CheckCircle2 className="size-4 text-success" aria-hidden="true" /> : <XCircle className="size-4 text-danger" aria-hidden="true" />}
                <code className="font-mono text-xs break-all">{p.url}</code>
                {p.detail ? <span className="text-xs text-muted">{p.detail}</span> : null}
              </li>
            ))}
          </ul>
        </section>
      ) : null}
    </div>
  );
}

/** Polls the config.apply job until it ends; shows steps and the outcome (also used by the Certificates page). */
export function ConfigRun({
  version,
  jobId,
  onDismiss,
  onFinished,
}: {
  version: number;
  jobId: string;
  onDismiss: () => void;
  onFinished: () => void;
}) {
  const t = useTranslations("system.config");
  const tc = useTranslations("system.common");
  const job = useQuery({
    queryKey: [...OPS_KEY, "config-job", jobId],
    queryFn: () => opsApi.job(jobId),
    refetchInterval: (q) => (q.state.data && TERMINAL_JOB_STATES.includes(q.state.data.state) ? false : 3_000),
  });
  const state = job.data?.state ?? "QUEUED";
  const terminal = TERMINAL_JOB_STATES.includes(state);
  const finished = useRef(false);
  useEffect(() => {
    if (terminal && !finished.current) {
      finished.current = true;
      onFinished();
    }
  }, [terminal, onFinished]);
  return (
    <div className="flex flex-col gap-3">
      <ConfigJobView
        version={version}
        job={{
          state,
          steps: (job.data?.agentJob?.steps ?? []).map((s) => ({ name: s.name, status: s.status })),
          errorCode: job.data?.errorCode ?? null,
          errorDetail: job.data?.errorDetail ?? null,
          result: job.data?.result ?? null,
        }}
      />
      {job.isError ? <ErrorExplanation error={job.error} variant="warning" /> : null}
      <div className="flex flex-wrap gap-2">
        <Button asChild size="sm" variant="secondary">
          <Link href={`/panel/admin/system/jobs/${jobId}`}>{tc("viewJob")}</Link>
        </Button>
        {terminal ? (
          <Button size="sm" variant="ghost" onClick={onDismiss}>
            {t("run.dismiss")}
          </Button>
        ) : null}
      </div>
    </div>
  );
}
