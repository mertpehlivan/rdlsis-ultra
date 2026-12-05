"use client";

import { useMutation, useQuery, useQueryClient } from "@tanstack/react-query";
import {
  BadgeCheck,
  CheckCircle2,
  FileKey2,
  FileUp,
  Globe,
  Loader2,
  RefreshCw,
  SearchCheck,
  ShieldAlert,
  ShieldCheck,
  ShieldX,
  TriangleAlert,
  XCircle,
  type LucideIcon,
} from "lucide-react";
import { useTranslations } from "next-intl";
import { useId, useRef, useState, type ChangeEvent, type ReactNode, type RefObject } from "react";
import { Badge, type BadgeProps } from "@/components/ui/badge";
import { Button } from "@/components/ui/button";
import { Callout } from "@/components/ui/callout";
import { Card, CardContent, CardDescription, CardHeader, CardTitle } from "@/components/ui/card";
import { FormField } from "@/components/ui/form-field";
import { Textarea } from "@/components/ui/input";
import { Skeleton } from "@/components/ui/skeleton";
import { Link } from "@/i18n/navigation";
import type { ConfigPreview, InfraSettings } from "@/lib/api/config-types";
import { configApi, opsApi } from "@/lib/api/endpoints";
import {
  CERT_TARGET_KINDS,
  CERT_UPLOAD_PROBLEMS,
  CERT_UPLOAD_WARNINGS,
  type CertInfo,
  type CertTarget,
  type CertUploadFinding,
  type CertUploadResult,
  type CertsOverview,
} from "@/lib/api/system-types";
import {
  certTone,
  certUploadProblems,
  customTlsDocument,
  formatFingerprint,
  pemLabels,
  type CertTone,
  type PemFieldProblem,
} from "@/lib/cert-secrets";
import { useInstant } from "@/lib/use-format";
import { cn } from "@/lib/utils";
import { CONFIG_KEY, ConfigRun, RenderView, useTlsModeLabel } from "./config-shared";
import { ActionError } from "./lock";
import { ActionDialog, AgentNotice, ErrorExplanation, OPS_KEY } from "./shared";

export const CERTS_KEY = [...OPS_KEY, "certs"] as const;

/** Upper bound of a PEM text read from a file (the host agent refuses larger uploads with too_large). */
const MAX_PEM_FILE_BYTES = 256 * 1024;

/**
 * Sertifika (kurulum-yonetimi §3.3, O6): the configured TLS mode and addresses, the host agent's live probe per
 * address (issuer, validity, SANs, chain and name checks), the installed institutional certificate, and the upload
 * of a certificate chain + private key that is validated and staged on the host, then applied as a configuration
 * version (preview → reason → config.apply with the health gate and automatic rollback).
 */
export function SystemCertificates() {
  const t = useTranslations("system.certificates");
  const tc = useTranslations("system.common");
  const qc = useQueryClient();
  const instant = useInstant();
  const [run, setRun] = useState<{ version: number; jobId: string; done: boolean } | null>(null);
  const [checkedAt, setCheckedAt] = useState<number | null>(null);
  const certs = useQuery({
    queryKey: CERTS_KEY,
    queryFn: opsApi.certs,
    refetchInterval: run && !run.done ? 10_000 : 60_000,
  });
  const check = useMutation({
    mutationFn: opsApi.checkCerts,
    onMutate: () => setCheckedAt(null),
    onSuccess: async (data) => {
      qc.setQueryData(CERTS_KEY, data);
      setCheckedAt(Date.now());
      await qc.invalidateQueries({ queryKey: [...OPS_KEY, "status"] });
    },
  });
  const c = certs.data;

  return (
    <div className="flex flex-col gap-6">
      <div className="flex flex-wrap items-center justify-between gap-3">
        <p className="text-sm text-muted" aria-live="polite">
          {certs.dataUpdatedAt ? tc("updatedAt", { time: instant(certs.dataUpdatedAt) }) : null}
        </p>
        <div className="flex flex-wrap gap-2">
          <Button variant="secondary" size="sm" onClick={() => void certs.refetch()} loading={certs.isFetching && !check.isPending}>
            <RefreshCw aria-hidden="true" />
            {tc("refresh")}
          </Button>
          {c?.agentConfigured ? (
            <Button size="sm" onClick={() => check.mutate()} loading={check.isPending}>
              <SearchCheck aria-hidden="true" />
              {t("checkNow")}
            </Button>
          ) : null}
        </div>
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

      {certs.isPending ? (
        <div className="flex flex-col gap-4" aria-busy="true">
          <Skeleton className="h-40 w-full" />
          <Skeleton className="h-64 w-full" />
        </div>
      ) : certs.isError || !c ? (
        <ErrorExplanation error={certs.error} />
      ) : (
        <>
          <AgentNotice data={c} />
          {c.renewalStuck || c.status?.acme?.stuck ? (
            <Callout variant="danger" title={t("stuckTitle")}>
              <p>{t("stuckBody")}</p>
              {c.status?.acme?.detail ? (
                <pre className="mt-2 max-h-40 overflow-auto rounded border border-border bg-surface px-2 py-1 font-mono text-xs whitespace-pre-wrap break-all">
                  {c.status.acme.detail}
                </pre>
              ) : null}
            </Callout>
          ) : null}
          {c.lastCheck?.error ? <ErrorExplanation error={c.lastCheck.error} variant="warning" /> : null}
          <div className="grid items-start gap-6 xl:grid-cols-2">
            <SettingsCard c={c} />
            {c.status?.installed ? <InstalledCard cert={c.status.installed} thresholds={c.thresholds} /> : null}
          </div>
          <TargetsCard c={c} />
          <UploadCard
            c={c}
            running={run !== null && !run.done}
            onStarted={(r) => {
              setRun({ ...r, done: false });
              void qc.invalidateQueries({ queryKey: OPS_KEY });
            }}
          />
          {run ? (
            <Card>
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
        </>
      )}
    </div>
  );
}

/* ---------- small pieces ---------- */

const TONE_STYLE: Record<CertTone, { variant: BadgeProps["variant"]; icon: LucideIcon }> = {
  ok: { variant: "success", icon: ShieldCheck },
  notice: { variant: "accent", icon: ShieldCheck },
  warning: { variant: "warning", icon: ShieldAlert },
  critical: { variant: "danger", icon: ShieldAlert },
  expired: { variant: "danger", icon: ShieldX },
  unknown: { variant: "outline", icon: ShieldAlert },
};

/** Remaining validity as text and icon, coloured by the notification thresholds (30 / 14 / 7 / 1 days). */
export function DaysLeftBadge({ days, thresholds }: { days: number | null | undefined; thresholds?: readonly number[] | null }) {
  const t = useTranslations("system.certificates");
  const tone = certTone(days, thresholds);
  const style = TONE_STYLE[tone];
  const Icon = style.icon;
  return (
    <Badge variant={style.variant}>
      <Icon aria-hidden="true" />
      {tone === "unknown" ? t("daysUnknown") : tone === "expired" ? t("expired") : t("daysLeft", { days: days ?? 0 })}
    </Badge>
  );
}

function CheckBadge({ ok, okLabel, failLabel }: { ok: boolean | null | undefined; okLabel: string; failLabel: string }) {
  const tc = useTranslations("system.common");
  if (ok === null || ok === undefined) {
    return <Badge variant="outline">{tc("unknown")}</Badge>;
  }
  return ok ? (
    <Badge variant="success">
      <CheckCircle2 aria-hidden="true" />
      {okLabel}
    </Badge>
  ) : (
    <Badge variant="danger">
      <XCircle aria-hidden="true" />
      {failLabel}
    </Badge>
  );
}

function Rows({ rows }: { rows: [string, ReactNode][] }) {
  return (
    <dl className="grid gap-x-4 gap-y-1.5 text-sm sm:grid-cols-[minmax(9rem,auto)_1fr]">
      {rows.map(([k, v]) => (
        <div key={k} className="contents">
          <dt className="text-muted">{k}</dt>
          <dd className="min-w-0 break-words">{v}</dd>
        </div>
      ))}
    </dl>
  );
}

/** Subject, issuer, validity, SANs, key and fingerprint of a certificate. */
function CertDetails({ cert, thresholds }: { cert: CertInfo; thresholds?: readonly number[] | null }) {
  const t = useTranslations("system.certificates.cert");
  const tc = useTranslations("system.common");
  const instant = useInstant();
  const sans = cert.sans ?? [];
  const rows: [string, ReactNode][] = [
    [t("subject"), <span key="s" className="font-mono text-xs break-all">{cert.subject || "–"}</span>],
    [t("issuer"), <span key="i" className="font-mono text-xs break-all">{cert.issuer || "–"}</span>],
    [t("notBefore"), cert.notBefore ? instant(cert.notBefore) : "–"],
    [
      t("notAfter"),
      <span key="na" className="inline-flex flex-wrap items-center gap-2">
        {cert.notAfter ? instant(cert.notAfter) : "–"}
        <DaysLeftBadge days={cert.daysLeft} thresholds={thresholds} />
      </span>,
    ],
    [
      t("sans"),
      sans.length > 0 ? (
        <ul key="sans" className="flex flex-wrap gap-1.5">
          {sans.map((n) => (
            <li key={n}>
              <code className="rounded border border-border bg-surface-2 px-1.5 py-0.5 font-mono text-xs">{n}</code>
            </li>
          ))}
        </ul>
      ) : (
        "–"
      ),
    ],
  ];
  if (cert.keyType) rows.push([t("key"), cert.keyBits ? t("keyValue", { type: cert.keyType, bits: cert.keyBits }) : cert.keyType]);
  if (typeof cert.chainLength === "number") rows.push([t("chainLength"), cert.chainLength]);
  if (typeof cert.selfSigned === "boolean") rows.push([t("selfSigned"), cert.selfSigned ? tc("yes") : tc("no")]);
  if (cert.serial) rows.push([t("serial"), <span key="sn" className="font-mono text-xs break-all">{cert.serial}</span>]);
  if (cert.sha256) {
    rows.push([t("fingerprint"), <span key="fp" className="font-mono text-xs break-all">{formatFingerprint(cert.sha256)}</span>]);
  }
  return <Rows rows={rows} />;
}

/* ---------- configured mode and addresses ---------- */

function SettingsCard({ c }: { c: CertsOverview }) {
  const t = useTranslations("system.certificates");
  const tm = useTranslations("system.config");
  const tc = useTranslations("system.common");
  const tls = useTlsModeLabel();
  const instant = useInstant();
  const s = c.settings;
  const checkedAt = c.status?.checkedAt ?? c.lastCheck?.at ?? null;
  const acmeCa = s?.acmeCa ?? "";
  const rows: [string, ReactNode][] = [
    [t("settings.mode"), s ? tls(s.tlsMode) : "–"],
    [t("settings.domain"), <span key="d" className="font-mono text-xs break-all">{s?.domain || t("settings.noDomain")}</span>],
  ];
  if (s && s.additionalDomains.length > 0) {
    rows.push([t("settings.additionalDomains"), <span key="ad" className="font-mono text-xs break-all">{s.additionalDomains.join(", ")}</span>]);
  }
  rows.push([t("settings.ipAccess"), s ? (s.ipAccess ? tc("yes") : tc("no")) : "–"]);
  if (s?.tlsMode === "acme" && acmeCa) {
    rows.push([
      t("settings.acmeCa"),
      ["letsencrypt", "letsencrypt-staging", "custom"].includes(acmeCa) ? tm(`acmeCas.${acmeCa as "custom"}`) : acmeCa,
    ]);
  }
  if (s?.tlsMode === "custom") {
    rows.push([t("settings.caRoot"), s.customCaRootSet ? t("settings.caRootSet") : t("settings.caRootNotSet")]);
  }
  if (c.activeVersion !== null && c.activeVersion !== undefined) rows.push([t("settings.version"), c.activeVersion]);
  rows.push([t("settings.lastCheck"), checkedAt ? instant(checkedAt) : t("settings.neverChecked")]);
  rows.push([t("settings.shortest"), <DaysLeftBadge key="dl" days={c.daysLeft} thresholds={c.thresholds} />]);
  return (
    <Card>
      <CardHeader>
        <CardTitle className="flex items-center gap-2">
          <ShieldCheck className="size-5 text-accent" aria-hidden="true" />
          {t("settings.title")}
        </CardTitle>
        <CardDescription>{t("settings.description")}</CardDescription>
      </CardHeader>
      <CardContent className="flex flex-col gap-4 text-sm">
        <Rows rows={rows} />
        <p className="text-xs text-muted">{t("settings.thresholds", { list: (c.thresholds ?? [30, 14, 7, 1]).join(", ") })}</p>
        <Callout variant="info">
          {t("settings.modeNote")}{" "}
          <Link href="/panel/admin/system/config" className="font-medium text-accent underline-offset-4 hover:underline">
            {t("settings.configLink")}
          </Link>
        </Callout>
      </CardContent>
    </Card>
  );
}

/* ---------- live status per address ---------- */

function TargetsCard({ c }: { c: CertsOverview }) {
  const t = useTranslations("system.certificates");
  const targets = c.status?.targets ?? [];
  return (
    <Card>
      <CardHeader>
        <CardTitle className="flex items-center gap-2">
          <Globe className="size-5 text-accent" aria-hidden="true" />
          {t("targets.title")}
        </CardTitle>
        <CardDescription>{t("targets.description")}</CardDescription>
      </CardHeader>
      <CardContent className="flex flex-col gap-4">
        {!c.status ? (
          <p className="text-sm text-muted">{t("targets.unavailable")}</p>
        ) : targets.length === 0 ? (
          <p className="text-sm text-muted">{t("targets.none")}</p>
        ) : (
          <ul className="flex flex-col gap-4">
            {targets.map((target) => (
              <TargetItem key={`${target.kind ?? ""}-${target.name}`} target={target} thresholds={c.thresholds} />
            ))}
          </ul>
        )}
      </CardContent>
    </Card>
  );
}

function TargetItem({ target, thresholds }: { target: CertTarget; thresholds: number[] | null }) {
  const t = useTranslations("system.certificates.targets");
  const tc = useTranslations("system.common");
  const instant = useInstant();
  const id = useId();
  const kind = target.kind && (CERT_TARGET_KINDS as readonly string[]).includes(target.kind) ? t(`kinds.${target.kind as "domain"}`) : target.kind;
  const chain = target.chain ?? [];
  const chainDetail = target.chainDetail && target.chainDetail !== "ok" ? target.chainDetail : null;
  return (
    <li aria-labelledby={`${id}-name`} className="flex flex-col gap-3 rounded-md border border-border p-4">
      <div className="flex flex-wrap items-center gap-2">
        <h3 id={`${id}-name`} className="font-mono text-sm font-semibold break-all">
          {target.name}
        </h3>
        {kind ? <Badge variant="outline">{kind}</Badge> : null}
        <CheckBadge ok={target.ok} okLabel={t("reachable")} failLabel={t("unreachable")} />
        {target.leaf ? <DaysLeftBadge days={target.leaf.daysLeft} thresholds={thresholds} /> : null}
      </div>
      {target.error ? (
        <p className="flex items-start gap-1.5 text-sm text-danger">
          <TriangleAlert className="mt-0.5 size-4 shrink-0" aria-hidden="true" />
          <span className="font-mono text-xs break-all">{target.error}</span>
        </p>
      ) : null}
      {target.leaf ? (
        <>
          <div className="flex flex-wrap gap-2 text-sm">
            <span className="inline-flex items-center gap-1.5">
              {t("chain")}: <CheckBadge ok={target.chainOk} okLabel={t("chainOk")} failLabel={t("chainFailed")} />
            </span>
            <span className="inline-flex items-center gap-1.5">
              {t("name")}: <CheckBadge ok={target.nameOk} okLabel={t("nameOk")} failLabel={t("nameFailed")} />
            </span>
          </div>
          {target.chainOk === false ? <p className="text-xs text-muted">{t("chainFailedHint")}</p> : null}
          {target.nameOk === false ? <p className="text-xs text-muted">{t("nameFailedHint")}</p> : null}
          <CertDetails cert={target.leaf} thresholds={thresholds} />
          {chain.length > 0 || chainDetail ? (
            <details className="text-sm">
              <summary className="cursor-pointer font-medium">{t("chainDetails", { count: chain.length })}</summary>
              {chain.length > 0 ? (
                <ol className="mt-2 flex flex-col gap-2">
                  {chain.map((e, i) => (
                    <li key={`${e.subject ?? ""}-${i}`} className="rounded-md border border-border bg-surface-2 px-3 py-2">
                      <p className="font-mono text-xs break-all">{e.subject || "–"}</p>
                      <p className="text-xs text-muted">
                        {t("issuedBy", { issuer: e.issuer || "–" })}
                        {e.notAfter ? ` · ${t("validUntil", { time: instant(e.notAfter) })}` : ""}
                      </p>
                    </li>
                  ))}
                </ol>
              ) : null}
              {chainDetail ? (
                <>
                  <p className="mt-2 text-xs text-muted">{tc("technicalDetail")}</p>
                  <pre className="mt-1 max-h-40 overflow-auto rounded border border-border bg-surface-2 px-2 py-1 font-mono text-xs whitespace-pre-wrap break-all">
                    {chainDetail}
                  </pre>
                </>
              ) : null}
            </details>
          ) : null}
        </>
      ) : null}
    </li>
  );
}

/* ---------- installed institutional certificate ---------- */

function InstalledCard({ cert, thresholds }: { cert: CertInfo; thresholds: number[] | null }) {
  const t = useTranslations("system.certificates");
  return (
    <Card>
      <CardHeader>
        <CardTitle className="flex items-center gap-2">
          <BadgeCheck className="size-5 text-accent" aria-hidden="true" />
          {t("installed.title")}
        </CardTitle>
        <CardDescription>{t("installed.description")}</CardDescription>
      </CardHeader>
      <CardContent className="flex flex-col gap-3 text-sm">
        <CertDetails cert={cert} thresholds={thresholds} />
        {cert.selfSigned ? <Callout variant="warning">{t("warnings.self_signed")}</Callout> : null}
      </CardContent>
    </Card>
  );
}

/* ---------- upload → validation → preview → apply ---------- */

type Field = "certPem" | "keyPem" | "caRootPem";

function UploadCard({
  c,
  running,
  onStarted,
}: {
  c: CertsOverview;
  running: boolean;
  onStarted: (run: { version: number; jobId: string }) => void;
}) {
  const t = useTranslations("system.certificates.upload");
  const qc = useQueryClient();
  const [certPem, setCertPem] = useState("");
  const [keyPem, setKeyPem] = useState("");
  const [caRootPem, setCaRootPem] = useState("");
  const [touched, setTouched] = useState(false);
  const [uploading, setUploading] = useState(false);
  const [error, setError] = useState<unknown>(null);
  const [fileError, setFileError] = useState<Field | null>(null);
  const [result, setResult] = useState<{ res: CertUploadResult; caRootPem: string } | null>(null);
  const [previewing, setPreviewing] = useState(false);
  const [preview, setPreview] = useState<{ result: ConfigPreview; doc: InfraSettings } | null>(null);
  const [previewError, setPreviewError] = useState<unknown>(null);
  const keyFileRef = useRef<HTMLInputElement>(null);

  const problems = certUploadProblems({ certPem, keyPem, caRootPem });
  const invalid = Object.keys(problems).length > 0;
  const noDomain = !c.settings?.domain;
  const blocked = !c.agentConfigured || running;
  const problemText = (p: PemFieldProblem | undefined) => (touched && p ? t(`fieldProblems.${p}`) : undefined);

  const readFile = async (e: ChangeEvent<HTMLInputElement>, field: Field) => {
    const input = e.target;
    const file = input.files?.[0];
    setFileError(null);
    if (!file) return;
    try {
      if (file.size > MAX_PEM_FILE_BYTES) throw new Error("too_large");
      const text = await file.text();
      if (field === "certPem") setCertPem(text);
      else if (field === "keyPem") setKeyPem(text);
      else setCaRootPem(text);
      setResult(null);
    } catch {
      setFileError(field);
    } finally {
      // The key never stays attached to the form; the certificate fields can be picked again.
      input.value = "";
    }
  };

  const validate = async () => {
    setTouched(true);
    setError(null);
    setPreviewError(null);
    if (invalid || blocked) return;
    setUploading(true);
    const ca = caRootPem.trim();
    try {
      const res = await opsApi.uploadCert({ certPem: certPem.trim(), keyPem: keyPem.trim(), ...(ca ? { caRootPem: ca } : {}) });
      setResult({ res, caRootPem: ca });
    } catch (e) {
      setResult(null);
      setError(e);
    } finally {
      // Write-only: the private key is cleared once the host has it (or the attempt failed).
      setKeyPem("");
      if (keyFileRef.current) keyFileRef.current.value = "";
      setTouched(false);
      setUploading(false);
    }
  };

  const openPreview = async () => {
    const cert = result?.res.cert;
    if (!result?.res.ok || !cert?.sha256) return;
    setPreviewing(true);
    setPreviewError(null);
    try {
      const overview = await qc.fetchQuery({ queryKey: CONFIG_KEY, queryFn: configApi.overview, staleTime: 0 });
      const active = overview.active?.settings ?? overview.agent?.settings ?? null;
      // Explained as the corresponding problem codes (another version is being applied / no document yet).
      if (overview.pending || !active) {
        setPreviewError(overview.pending ? "config_apply_running" : "not_configured");
        return;
      }
      const doc = customTlsDocument(active, cert.sha256, result.caRootPem);
      const res = await configApi.preview(doc);
      setPreview({ result: res, doc });
    } catch (e) {
      setPreviewError(e);
    } finally {
      setPreviewing(false);
    }
  };

  return (
    <Card>
      <CardHeader>
        <CardTitle className="flex items-center gap-2">
          <FileUp className="size-5 text-accent" aria-hidden="true" />
          {t("title")}
        </CardTitle>
        <CardDescription>{t("description")}</CardDescription>
      </CardHeader>
      <CardContent className="flex flex-col gap-5">
        <section aria-labelledby="cert-upload-flow" className="rounded-md border border-border bg-surface-2 p-3 text-sm">
          <h3 id="cert-upload-flow" className="mb-1.5 font-medium">
            {t("flowTitle")}
          </h3>
          <ol className="flex list-decimal flex-col gap-1 ps-5 text-muted">
            <li>{t("flowValidate")}</li>
            <li>{t("flowPreview")}</li>
            <li>{t("flowApply")}</li>
            <li>{t("flowRollback")}</li>
          </ol>
        </section>
        {!c.agentConfigured ? <Callout variant="warning">{t("agentRequired")}</Callout> : null}
        {noDomain ? (
          <Callout variant="warning">
            {t("noDomain")}{" "}
            <Link href="/panel/admin/system/config" className="font-medium text-accent underline-offset-4 hover:underline">
              {t("configLink")}
            </Link>
          </Callout>
        ) : null}

        <form
          className="flex flex-col gap-5"
          noValidate
          onSubmit={(e) => {
            e.preventDefault();
            void validate();
          }}
        >
          <PemField
            label={t("certLabel")}
            hint={t("certHint")}
            value={certPem}
            onChange={(v) => {
              setCertPem(v);
              setResult(null);
            }}
            onFile={(e) => void readFile(e, "certPem")}
            fileLabel={t("certFile")}
            error={problemText(problems.certPem) ?? (fileError === "certPem" ? t("fileError") : undefined)}
            required
            disabled={uploading}
          />
          <PemField
            label={t("keyLabel")}
            hint={t("keyHint")}
            value={keyPem}
            onChange={(v) => {
              setKeyPem(v);
              setResult(null);
            }}
            onFile={(e) => void readFile(e, "keyPem")}
            fileLabel={t("keyFile")}
            fileRef={keyFileRef}
            error={problemText(problems.keyPem) ?? (fileError === "keyPem" ? t("fileError") : undefined)}
            required
            secret
            disabled={uploading}
          />
          <PemField
            label={t("caLabel")}
            hint={t("caHint")}
            value={caRootPem}
            onChange={(v) => {
              setCaRootPem(v);
              setResult(null);
            }}
            onFile={(e) => void readFile(e, "caRootPem")}
            fileLabel={t("caFile")}
            error={problemText(problems.caRootPem) ?? (fileError === "caRootPem" ? t("fileError") : undefined)}
            disabled={uploading}
          />
          {error ? <ActionError error={error} /> : null}
          <div className="flex flex-wrap items-center gap-3">
            <Button type="submit" loading={uploading} disabled={blocked}>
              <FileKey2 aria-hidden="true" />
              {t("validate")}
            </Button>
            <p role="status" className="text-sm text-muted">
              {uploading ? t("validating") : null}
            </p>
          </div>
        </form>

        {result ? (
          <ValidationResult
            result={result.res}
            thresholds={c.thresholds}
            action={
              result.res.ok && result.res.cert?.sha256 ? (
                <div className="flex flex-col gap-3">
                  {previewError ? <ActionError error={previewError} /> : null}
                  <div>
                    <Button type="button" loading={previewing} disabled={blocked || noDomain} onClick={() => void openPreview()}>
                      {t("preview")}
                    </Button>
                  </div>
                </div>
              ) : null
            }
          />
        ) : null}
      </CardContent>

      <ActionDialog
        open={preview !== null}
        onOpenChange={(open) => {
          if (!open) setPreview(null);
        }}
        size="xl"
        title={t("previewTitle", { version: preview?.result.version ?? 0 })}
        description={t("previewDescription")}
        reason="required"
        confirmLabel={t("apply")}
        confirmDisabled={!preview?.result.render.valid}
        renderError={(e) => <ActionError error={e} />}
        onConfirm={async (reason) => {
          if (!preview) return;
          const res = await configApi.apply({
            settings: preview.doc,
            expectSha256: preview.result.render.baseSha256,
            reason: reason ?? "",
          });
          setPreview(null);
          setResult(null);
          setCertPem("");
          setCaRootPem("");
          onStarted({ version: res.version, jobId: res.job.id });
        }}
      >
        {preview ? <RenderView render={preview.result.render} /> : null}
        {preview?.result.render.valid ? (
          <Callout variant="info">
            <p>{t("applyNote")}</p>
            <p className="mt-1">{t("keyDiffNote")}</p>
          </Callout>
        ) : null}
      </ActionDialog>
    </Card>
  );
}

function PemField({
  label,
  hint,
  value,
  onChange,
  onFile,
  fileLabel,
  fileRef,
  error,
  required,
  secret,
  disabled,
}: {
  label: string;
  hint: string;
  value: string;
  onChange: (v: string) => void;
  onFile: (e: ChangeEvent<HTMLInputElement>) => void;
  fileLabel: string;
  fileRef?: RefObject<HTMLInputElement | null>;
  error?: string;
  required?: boolean;
  /** The private key: masked on screen, never echoed back. */
  secret?: boolean;
  disabled?: boolean;
}) {
  const t = useTranslations("system.certificates.upload");
  const fileId = useId();
  const labels = pemLabels(value);
  return (
    <div className="flex flex-col gap-2">
      <FormField label={label} hint={hint} error={error} required={required}>
        {(field) => (
          <Textarea
            {...field}
            rows={secret ? 4 : 6}
            value={value}
            disabled={disabled}
            spellCheck={false}
            autoComplete="off"
            autoCorrect="off"
            autoCapitalize="off"
            data-1p-ignore={secret ? true : undefined}
            className={cn("font-mono text-xs", secret && "[-webkit-text-security:disc]")}
            placeholder={secret ? "-----BEGIN PRIVATE KEY-----" : "-----BEGIN CERTIFICATE-----"}
            onChange={(e) => onChange(e.target.value)}
          />
        )}
      </FormField>
      <div className="flex flex-wrap items-center gap-3">
        <label htmlFor={fileId} className="text-xs font-medium text-muted">
          {fileLabel}
        </label>
        <input
          id={fileId}
          ref={fileRef}
          type="file"
          accept=".pem,.crt,.cer,.key,.txt,application/x-pem-file"
          disabled={disabled}
          onChange={onFile}
          className="block text-xs file:me-3 file:rounded-md file:border file:border-border-strong file:bg-surface file:px-3 file:py-1.5 file:text-xs file:font-medium file:text-fg hover:file:bg-surface-2"
        />
        {labels.length > 0 ? (
          <span className="text-xs text-muted" aria-live="polite">
            {t("blocksFound", { list: labels.join(", ") })}
          </span>
        ) : null}
      </div>
    </div>
  );
}

/** Outcome of the host's validation: problems (blocking), warnings, the parsed certificate and the domains it must cover. */
function ValidationResult({ result, thresholds, action }: { result: CertUploadResult; thresholds: number[] | null; action: ReactNode }) {
  const t = useTranslations("system.certificates");
  const problems = result.problems ?? [];
  const warnings = result.warnings ?? [];
  const domains = result.domains ?? [];
  const findingText = (kind: "problems" | "warnings", f: CertUploadFinding): string => {
    const known = kind === "problems" ? (CERT_UPLOAD_PROBLEMS as readonly string[]) : (CERT_UPLOAD_WARNINGS as readonly string[]);
    if (!known.includes(f.code)) return t("unknownFinding", { code: f.code });
    return kind === "problems" ? t(`problems.${f.code as "cert_missing"}`) : t(`warnings.${f.code as "self_signed"}`);
  };
  return (
    <section aria-labelledby="cert-validation-title" aria-live="polite" className="flex flex-col gap-4 border-t border-border pt-5">
      <h3 id="cert-validation-title" className="text-base font-semibold">
        {t("upload.resultTitle")}
      </h3>
      {result.ok ? (
        <Callout variant="success" title={t("upload.okTitle")}>
          {t("upload.okBody")}
        </Callout>
      ) : (
        <Callout variant="danger" title={t("upload.failedTitle")}>
          {t("upload.failedBody")}
        </Callout>
      )}
      {problems.length > 0 ? (
        <Findings title={t("upload.problemsTitle")} tone="danger" items={problems.map((f) => ({ f, text: findingText("problems", f) }))} />
      ) : null}
      {warnings.length > 0 ? (
        <Findings title={t("upload.warningsTitle")} tone="warning" items={warnings.map((f) => ({ f, text: findingText("warnings", f) }))} />
      ) : null}
      {result.cert ? (
        <div className="flex flex-col gap-2">
          <h4 className="text-sm font-semibold">{t("upload.certTitle")}</h4>
          <CertDetails cert={result.cert} thresholds={thresholds} />
        </div>
      ) : null}
      {domains.length > 0 ? (
        <p className="text-sm">
          <span className="text-muted">{t("upload.domains")}</span>{" "}
          <span className="font-mono text-xs break-all">{domains.join(", ")}</span>
        </p>
      ) : null}
      {action}
    </section>
  );
}

function Findings({
  title,
  tone,
  items,
}: {
  title: string;
  tone: "danger" | "warning";
  items: { f: CertUploadFinding; text: string }[];
}) {
  const tc = useTranslations("system.common");
  return (
    <div className="flex flex-col gap-2">
      <h4 className="text-sm font-semibold">{title}</h4>
      <ul className="flex flex-col gap-1.5 text-sm">
        {items.map(({ f, text }, i) => (
          <li
            key={`${f.code}-${i}`}
            className={cn(
              "rounded-md border px-3 py-2",
              tone === "danger" ? "border-danger/30 bg-danger-soft" : "border-warning/40 bg-warning-soft",
            )}
          >
            <p>{text}</p>
            {f.detail ? (
              <details className="mt-1">
                <summary className="cursor-pointer text-xs font-medium">{tc("details")}</summary>
                <p className="mt-1 font-mono text-xs break-all text-muted">{f.detail}</p>
              </details>
            ) : null}
            <p className="mt-1 font-mono text-xs text-muted">{tc("errorCode", { code: f.code })}</p>
          </li>
        ))}
      </ul>
    </div>
  );
}
