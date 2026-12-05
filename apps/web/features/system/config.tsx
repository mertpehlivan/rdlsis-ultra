"use client";

import { useQuery, useQueryClient } from "@tanstack/react-query";
import { AlertTriangle, Network, RotateCcw, ShieldCheck } from "lucide-react";
import { useTranslations } from "next-intl";
import { useMemo, useRef, useState } from "react";
import { Button } from "@/components/ui/button";
import { Callout } from "@/components/ui/callout";
import { Card, CardContent, CardDescription, CardHeader, CardTitle } from "@/components/ui/card";
import { FieldGroup, FormField } from "@/components/ui/form-field";
import { Input } from "@/components/ui/input";
import { Skeleton } from "@/components/ui/skeleton";
import { Link } from "@/i18n/navigation";
import type { ConfigOverview, ConfigPreview, InfraSettings, SettingsPackageApplication } from "@/lib/api/config-types";
import { configApi } from "@/lib/api/endpoints";
import { isApiError } from "@/lib/api/errors";
import {
  RETENTION_MAX,
  RETENTION_MIN,
  groupProblems,
  invalidSettingsErrors,
  sameJson,
  toInfraDocument,
  toInfraForm,
  validateInfra,
  type InfraForm,
} from "@/lib/config-settings";
import { useInstant } from "@/lib/use-format";
import { AppSettingsSection } from "./config-app";
import { ConfigHistoryCard } from "./config-history";
import { SettingsPackCard } from "./config-pack";
import {
  CONFIG_KEY,
  ConfigRun,
  RenderView,
  SiteTlsFields,
  VersionStateBadge,
  useServiceLabel,
  useSettingsProblem,
  useSourceLabel,
  useTlsModeLabel,
} from "./config-shared";
import { ActionError } from "./lock";
import { ActionDialog, AgentNotice, ErrorExplanation, OPS_KEY } from "./shared";


/** A document loaded into the infrastructure form from the history (revert) or an imported package. */
export interface LoadedInfra {
  kind: "version" | "import";
  doc: InfraSettings;
  version?: number;
  revertOf?: number;
  nonce: number;
}

/** Yapılandırma (kurulum-yonetimi §3, agent-protocol §9.7): infrastructure versions and application settings. */
export function SystemConfig() {
  const overview = useQuery({
    queryKey: CONFIG_KEY,
    queryFn: configApi.overview,
    refetchInterval: (q) => (q.state.data?.pending ? 5_000 : false),
  });
  const [loaded, setLoaded] = useState<LoadedInfra | null>(null);
  const [appImport, setAppImport] = useState<{ application: SettingsPackageApplication; nonce: number } | null>(null);
  const [run, setRun] = useState<{ version: number; jobId: string; done: boolean } | null>(null);
  const qc = useQueryClient();
  const infraRef = useRef<HTMLDivElement>(null);

  const loadInfra = (l: Omit<LoadedInfra, "nonce">) => {
    setLoaded({ ...l, nonce: Date.now() });
    requestAnimationFrame(() => infraRef.current?.scrollIntoView({ behavior: "smooth", block: "start" }));
  };

  if (overview.isPending) {
    return (
      <div className="flex flex-col gap-4">
        <Skeleton className="h-32" />
        <Skeleton className="h-96" />
      </div>
    );
  }
  if (overview.isError) {
    return <ErrorExplanation error={overview.error} />;
  }
  const data = overview.data;
  return (
    <div className="flex flex-col gap-8">
      <AgentNotice data={{ agentConfigured: data.agentConfigured, agentError: data.agentError ?? null }} />
      <StatusCard data={data} />
      <div ref={infraRef} className="scroll-mt-20">
        <InfraCard
          key={`${data.active?.version ?? 0}|${loaded?.nonce ?? 0}`}
          data={data}
          loaded={loaded}
          onClearLoaded={() => setLoaded(null)}
          running={run !== null && !run.done}
          onStarted={(r) => {
            setRun({ ...r, done: false });
            setLoaded(null);
          }}
        />
        {run ? (
          <Card className="mt-4">
            <CardContent className="py-5">
              <ConfigRun
                version={run.version}
                jobId={run.jobId}
                onDismiss={() => setRun(null)}
                onFinished={() => {
                  setRun((x) => (x ? { ...x, done: true } : x));
                  void qc.invalidateQueries({ queryKey: OPS_KEY });
                }}
              />
            </CardContent>
          </Card>
        ) : null}
      </div>
      <AppSettingsSection imported={appImport} />
      <SettingsPackCard
        onLoad={(infra, application) => {
          if (infra) loadInfra({ kind: "import", doc: infra });
          if (application) setAppImport({ application, nonce: Date.now() });
        }}
      />
      <ConfigHistoryCard
        activeVersion={data.active?.version ?? null}
        onRevert={(v) => loadInfra({ kind: "version", doc: v.settings as InfraSettings, version: v.version, revertOf: v.version })}
      />
    </div>
  );
}

/* ---------- active version, drift, pending ---------- */

function StatusCard({ data }: { data: ConfigOverview }) {
  const t = useTranslations("system.config.status");
  const tc = useTranslations("system.common");
  const tls = useTlsModeLabel();
  const source = useSourceLabel();
  const instant = useInstant();
  const active = data.active;
  const serverIp = data.host?.serverIp ?? data.agent?.host?.serverIp ?? null;
  const summary = active?.summary ?? null;
  const doc = active?.settings ?? null;
  const domain = summary?.domain ?? doc?.site.domain ?? "";
  const mode = summary?.tlsMode ?? doc?.tls.mode ?? null;
  const ipAccess = summary?.ipAccess ?? doc?.site.ipAccess ?? null;
  return (
    <Card>
      <CardHeader>
        <CardTitle className="flex flex-wrap items-center gap-2">
          <ShieldCheck className="size-5 text-accent" aria-hidden="true" />
          {t("title")}
          {active ? (
            <>
              <span className="font-mono text-base text-muted">{t("version", { version: active.version })}</span>
              <VersionStateBadge state={active.state} />
            </>
          ) : null}
        </CardTitle>
      </CardHeader>
      <CardContent className="flex flex-col gap-4">
        {!active ? <p className="text-sm text-muted">{t("none")}</p> : null}
        <dl className="grid gap-x-6 gap-y-3 text-sm sm:grid-cols-2 lg:grid-cols-3">
          <div>
            <dt className="text-xs text-muted">{t("domain")}</dt>
            <dd className="font-mono break-all">{domain || t("noDomain")}</dd>
          </div>
          <div>
            <dt className="text-xs text-muted">{t("tls")}</dt>
            <dd>{tls(mode)}</dd>
          </div>
          <div>
            <dt className="text-xs text-muted">{t("ipAccess")}</dt>
            <dd>{ipAccess === null ? "–" : ipAccess ? tc("yes") : tc("no")}</dd>
          </div>
          <div>
            <dt className="text-xs text-muted">{t("serverIp")}</dt>
            <dd className="font-mono">{serverIp ?? "–"}</dd>
          </div>
          {active ? (
            <>
              <div>
                <dt className="text-xs text-muted">{t("appliedAt")}</dt>
                <dd>{active.appliedAt ? instant(active.appliedAt) : "–"}</dd>
              </div>
              <div>
                <dt className="text-xs text-muted">{t("source")}</dt>
                <dd>{source(active.source)}</dd>
              </div>
            </>
          ) : null}
        </dl>
        {data.drift && active ? (
          <Callout variant="warning">{t("drift", { agentVersion: data.agent?.settingsVersion ?? "–", version: active.version })}</Callout>
        ) : null}
        {data.pending ? (
          <Callout
            variant="accent"
            action={
              data.pending.jobId ? (
                <Button asChild size="sm" variant="secondary">
                  <Link href={`/panel/admin/system/jobs/${data.pending.jobId}`}>{tc("viewJob")}</Link>
                </Button>
              ) : undefined
            }
          >
            {t("pending", { version: data.pending.version })}
          </Callout>
        ) : null}
      </CardContent>
    </Card>
  );
}

/* ---------- infrastructure form → preview → apply ---------- */

function InfraCard({
  data,
  loaded,
  onClearLoaded,
  running,
  onStarted,
}: {
  data: ConfigOverview;
  loaded: LoadedInfra | null;
  onClearLoaded: () => void;
  running: boolean;
  onStarted: (run: { version: number; jobId: string }) => void;
}) {
  const t = useTranslations("system.config");
  const problemText = useSettingsProblem();
  const qc = useQueryClient();
  const defaults = data.defaults;
  const activeDoc = data.active?.settings ?? data.agent?.settings ?? defaults;
  const baseline = useMemo(() => toInfraDocument(toInfraForm(activeDoc), defaults), [activeDoc, defaults]);
  const [form, setForm] = useState<InfraForm>(() => toInfraForm(loaded?.doc ?? activeDoc));
  const [showErrors, setShowErrors] = useState(false);
  const [server, setServer] = useState<Record<string, string>>({});
  const [preview, setPreview] = useState<{ result: ConfigPreview; doc: InfraSettings } | null>(null);
  const [validating, setValidating] = useState(false);
  const [error, setError] = useState<unknown>(null);
  const serverIp = data.host?.serverIp ?? data.agent?.host?.serverIp ?? null;

  const doc = toInfraDocument(form, defaults);
  const clientErrors = validateInfra(doc);
  const invalid = Object.keys(clientErrors).length > 0;
  const dirty = !sameJson(doc, baseline);
  const blocked = !data.agentConfigured || data.pending !== null || running;

  const patch = (p: Partial<InfraForm>) => {
    setForm((f) => ({ ...f, ...p }));
    setError(null);
    // A server problem disappears once its field is edited.
    const keys = Object.keys(p);
    setServer((s) => {
      const next = { ...s };
      for (const path of Object.keys(next)) if (keys.some((k) => pathOfFormKey(k) === path)) delete next[path];
      return next;
    });
  };
  const setResource = (svc: string, part: "memory" | "cpus", value: string) => {
    setForm((f) => ({ ...f, resources: { ...f.resources, [svc]: { ...f.resources[svc], [part]: value } } }));
    setServer((s) => {
      const next = { ...s };
      delete next[`resources.${svc}.${part}`];
      return next;
    });
  };
  const fieldError = (path: string) => server[path] ?? (showErrors ? problemText(clientErrors[path]) : undefined);

  const validate = async () => {
    setShowErrors(true);
    setError(null);
    if (invalid) return;
    setValidating(true);
    try {
      const result = await configApi.preview(doc);
      const { byField } = groupProblems(result.render.problems);
      setServer(Object.fromEntries(Object.entries(byField).map(([f, list]) => [f, problemText(list[0].code) ?? list[0].code])));
      setPreview({ result, doc });
    } catch (e) {
      if (isApiError(e) && e.rawCode === "invalid_settings") {
        const errs = invalidSettingsErrors(e.body);
        setServer(Object.fromEntries(Object.entries(errs).map(([f, m]) => [f, t("problems.serverMessage", { message: m })])));
      }
      setError(e);
    } finally {
      setValidating(false);
    }
  };

  const service = useServiceLabel();
  const ver = preview?.result.version ?? 0;

  return (
    <Card>
      <CardHeader>
        <CardTitle className="flex items-center gap-2">
          <Network className="size-5 text-accent" aria-hidden="true" />
          {t("infra.title")}
        </CardTitle>
        <CardDescription>{t("infra.description")}</CardDescription>
      </CardHeader>
      <CardContent className="flex flex-col gap-6">
        {loaded ? (
          <Callout
            variant="accent"
            action={
              <Button size="sm" variant="ghost" onClick={onClearLoaded}>
                {t("infra.discard")}
              </Button>
            }
          >
            {loaded.kind === "version" ? t("infra.loadedVersion", { version: loaded.version ?? "–" }) : t("infra.loadedImport")}
          </Callout>
        ) : null}
        {!data.agentConfigured ? <Callout variant="warning">{t("infra.agentRequired")}</Callout> : null}

        <form
          className="flex flex-col gap-6"
          noValidate
          onSubmit={(e) => {
            e.preventDefault();
            void validate();
          }}
        >
          <SiteTlsFields
            value={form}
            onChange={patch}
            error={fieldError}
            serverIp={serverIp}
            disabled={running}
            customCert={form.customCertSha256 ? { sha256: form.customCertSha256 } : null}
            certificatesLink
          />

          <FieldGroup legend={t("fields.proxyLegend")}>
            <div className="grid gap-5 lg:grid-cols-2">
              <FormField label={t("fields.httpProxy")} hint={t("fields.httpProxyHint")} error={fieldError("proxy.httpProxy")}>
                {(field) => (
                  <Input
                    {...field}
                    value={form.httpProxy}
                    inputMode="url"
                    spellCheck={false}
                    autoComplete="off"
                    onChange={(e) => patch({ httpProxy: e.target.value })}
                  />
                )}
              </FormField>
              <FormField label={t("fields.noProxy")} hint={t("fields.noProxyHint")} error={fieldError("proxy.noProxy")}>
                {(field) => (
                  <Input {...field} value={form.noProxy} spellCheck={false} autoComplete="off" onChange={(e) => patch({ noProxy: e.target.value })} />
                )}
              </FormField>
            </div>
          </FieldGroup>

          <FieldGroup legend={t("fields.backupLegend")}>
            <div className="grid gap-5 sm:grid-cols-2 lg:max-w-2xl">
              <FormField label={t("fields.backupTime")} hint={t("fields.backupTimeHint")} error={fieldError("backup.time")} required>
                {(field) => (
                  <Input {...field} type="time" step={60} value={form.backupTime} onChange={(e) => patch({ backupTime: e.target.value })} />
                )}
              </FormField>
              <FormField label={t("fields.retentionDays")} hint={t("fields.retentionHint")} error={fieldError("backup.retentionDays")} required>
                {(field) => (
                  <Input
                    {...field}
                    type="number"
                    inputMode="numeric"
                    min={RETENTION_MIN}
                    max={RETENTION_MAX}
                    step={1}
                    value={form.retentionDays}
                    onChange={(e) => patch({ retentionDays: e.target.value })}
                  />
                )}
              </FormField>
            </div>
            <p className="text-sm text-muted">
              {t("fields.offsiteNote")}{" "}
              <Link href="/panel/admin/system/backups#offsite" className="font-medium text-accent underline-offset-4 hover:underline">
                {t("fields.offsiteLink")}
              </Link>
            </p>
          </FieldGroup>

          <FieldGroup legend={t("fields.resourcesLegend")}>
            <p className="text-xs leading-5 text-muted">{t("fields.resourcesHint")}</p>
            <div className="overflow-x-auto">
              <table className="w-full min-w-[36rem] text-sm">
                <thead>
                  <tr className="border-b border-border text-start text-xs text-muted">
                    <th scope="col" className="py-2 pe-3 text-start font-medium">
                      {t("fields.service")}
                    </th>
                    <th scope="col" className="py-2 pe-3 text-start font-medium">
                      {t("fields.memory")}
                    </th>
                    <th scope="col" className="py-2 text-start font-medium">
                      {t("fields.cpus")}
                    </th>
                  </tr>
                </thead>
                <tbody>
                  {Object.entries(form.resources).map(([svc, r]) => {
                    const def = defaults.resources?.[svc];
                    const memErr = fieldError(`resources.${svc}.memory`);
                    const cpuErr = fieldError(`resources.${svc}.cpus`);
                    return (
                      <tr key={svc} className="border-b border-border align-top last:border-0">
                        <th scope="row" className="py-2 pe-3 text-start font-normal">
                          {service(svc)}
                        </th>
                        <td className="py-2 pe-3">
                          <ResourceInput
                            label={t("fields.memoryLabel", { service: service(svc) })}
                            value={r.memory}
                            placeholder={def?.memory ?? ""}
                            hint={def ? t("fields.defaultValue", { value: def.memory }) : undefined}
                            error={memErr}
                            onChange={(v) => setResource(svc, "memory", v)}
                          />
                        </td>
                        <td className="py-2">
                          <ResourceInput
                            label={t("fields.cpusLabel", { service: service(svc) })}
                            value={r.cpus}
                            placeholder={def ? String(def.cpus) : ""}
                            hint={def ? t("fields.defaultValue", { value: String(def.cpus) }) : undefined}
                            error={cpuErr}
                            inputMode="decimal"
                            onChange={(v) => setResource(svc, "cpus", v)}
                          />
                        </td>
                      </tr>
                    );
                  })}
                </tbody>
              </table>
            </div>
            <div>
              <Button
                type="button"
                size="sm"
                variant="ghost"
                onClick={() => setForm((f) => ({ ...f, resources: toInfraForm(defaults).resources }))}
              >
                <RotateCcw aria-hidden="true" />
                {t("infra.resetDefaults")}
              </Button>
            </div>
          </FieldGroup>

          {showErrors && invalid ? (
            <Callout variant="danger" role="alert">
              {t("infra.formInvalid")}
            </Callout>
          ) : null}
          {error ? <ActionError error={error} /> : null}

          <div className="flex flex-wrap items-center gap-3">
            <Button type="submit" loading={validating} disabled={blocked}>
              {t("infra.validate")}
            </Button>
            {dirty ? (
              <Button
                type="button"
                variant="secondary"
                disabled={validating || running}
                onClick={() => {
                  setForm(toInfraForm(activeDoc));
                  setServer({});
                  setShowErrors(false);
                  setError(null);
                  onClearLoaded();
                }}
              >
                {t("infra.discard")}
              </Button>
            ) : null}
            <p role="status" className="text-sm text-muted">
              {validating ? t("infra.validating") : dirty ? t("infra.dirty") : t("infra.noChanges")}
            </p>
          </div>
        </form>

      </CardContent>

      <ActionDialog
        open={preview !== null}
        onOpenChange={(open) => {
          if (!open) setPreview(null);
        }}
        size="xl"
        title={t("preview.title", { version: ver })}
        description={t("preview.description")}
        reason="required"
        confirmLabel={t("preview.apply")}
        confirmDisabled={!preview?.result.render.valid}
        renderError={(e) => <ActionError error={e} />}
        onConfirm={async (reason) => {
          if (!preview) return;
          const res = await configApi.apply({
            settings: preview.doc,
            expectSha256: preview.result.render.baseSha256,
            reason: reason ?? "",
            ...(loaded?.revertOf !== undefined ? { revertOf: loaded.revertOf } : {}),
          });
          setPreview(null);
          onStarted({ version: res.version, jobId: res.job.id });
          void qc.invalidateQueries({ queryKey: OPS_KEY });
        }}
      >
        {preview ? <RenderView render={preview.result.render} /> : null}
        {preview?.result.render.valid ? (
          <Callout variant="info">
            <p>{t("preview.applyNote")}</p>
            {loaded?.revertOf !== undefined ? <p className="mt-1">{t("preview.revertNote", { version: loaded.revertOf })}</p> : null}
          </Callout>
        ) : null}
      </ActionDialog>
    </Card>
  );
}

/** Form key → document path (to clear a server problem when its field is edited). */
function pathOfFormKey(key: string): string {
  const map: Record<string, string> = {
    domain: "site.domain",
    additionalDomains: "site.additionalDomains",
    ipAccess: "site.ipAccess",
    tlsMode: "tls.mode",
    acmeEmail: "tls.acmeEmail",
    acmeCa: "tls.acmeCa",
    acmeDirectory: "tls.acmeDirectory",
    acmeCaRoot: "tls.acmeCaRoot",
    trustedProxies: "tls.trustedProxies",
    httpProxy: "proxy.httpProxy",
    noProxy: "proxy.noProxy",
    backupTime: "backup.time",
    retentionDays: "backup.retentionDays",
  };
  return map[key] ?? key;
}

function ResourceInput({
  label,
  value,
  placeholder,
  hint,
  error,
  inputMode,
  onChange,
}: {
  label: string;
  value: string;
  placeholder: string;
  hint?: string;
  error?: string;
  inputMode?: "decimal";
  onChange: (v: string) => void;
}) {
  return (
    <div className="flex flex-col gap-1">
      <Input
        aria-label={label}
        aria-invalid={error ? true : undefined}
        value={value}
        placeholder={placeholder}
        inputMode={inputMode}
        spellCheck={false}
        autoComplete="off"
        className="h-9 max-w-40 font-mono"
        onChange={(e) => onChange(e.target.value)}
      />
      {hint ? <span className="text-xs text-muted">{hint}</span> : null}
      {error ? (
        <span className="flex items-center gap-1 text-xs font-medium text-danger">
          <AlertTriangle className="size-3.5" aria-hidden="true" />
          {error}
        </span>
      ) : null}
    </div>
  );
}
