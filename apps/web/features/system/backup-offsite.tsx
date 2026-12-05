"use client";

import { useQuery, useQueryClient } from "@tanstack/react-query";
import { CheckCircle2, CircleDashed, CloudUpload, KeyRound, Loader2, PlugZap, Undo2, XCircle } from "lucide-react";
import { useTranslations } from "next-intl";
import { useId, useState, type ReactNode } from "react";
import { Badge } from "@/components/ui/badge";
import { Button } from "@/components/ui/button";
import { Callout } from "@/components/ui/callout";
import { Card, CardContent, CardDescription, CardHeader, CardTitle } from "@/components/ui/card";
import { Checkbox } from "@/components/ui/checkbox";
import { FieldGroup, FormField } from "@/components/ui/form-field";
import { Input, Textarea } from "@/components/ui/input";
import { Label } from "@/components/ui/label";
import { Skeleton } from "@/components/ui/skeleton";
import { Switch } from "@/components/ui/switch";
import { Link } from "@/i18n/navigation";
import { opsApi } from "@/lib/api/endpoints";
import { isApiError } from "@/lib/api/errors";
import type { BackupStatus } from "@/lib/api/ops-types";
import type { OffsiteInput, OffsiteKind, OffsiteRun, OffsiteSettings, OpsJob } from "@/lib/api/system-types";
import { useInstant } from "@/lib/use-format";
import { cn } from "@/lib/utils";
import { ActionError } from "./lock";
import { ActionDialog, ErrorExplanation, JobStartedNotice, JobStateBadge, OPS_KEY, useExplain } from "./shared";

const ACTIVE = ["QUEUED", "SUBMITTING", "RUNNING", "PENDING_APPROVAL"];

/** Offsite copy state of one backup (list column): text + icon. */
export function OffsiteBadge({ s, backupId }: { s: BackupStatus; backupId: string }) {
  const t = useTranslations("system.backups");
  const instant = useInstant();
  const o = s.offsite;
  const run = o?.copies?.[backupId] ?? null;
  if (!run) {
    if (!o?.configured)
      return (
        <Badge variant="outline">
          <CircleDashed aria-hidden="true" />
          {t("offsiteState.notConfigured")}
        </Badge>
      );
    return (
      <Badge variant="outline">
        <CircleDashed aria-hidden="true" />
        {o.enabled ? t("offsiteState.none") : t("offsiteState.disabled")}
      </Badge>
    );
  }
  const state = run.state ?? "";
  const body =
    state === "SUCCEEDED" ? (
      <Badge variant="success">
        <CheckCircle2 aria-hidden="true" />
        {t("offsiteState.copied")}
      </Badge>
    ) : ACTIVE.includes(state) ? (
      <Badge variant="accent">
        <Loader2 className="motion-safe:animate-spin" aria-hidden="true" />
        {t("offsiteState.running")}
      </Badge>
    ) : (
      <Badge variant="danger">
        <XCircle aria-hidden="true" />
        {t("offsiteState.failed")}
      </Badge>
    );
  return (
    <div className="flex flex-col gap-0.5">
      {run.jobId ? (
        <Link href={`/panel/admin/system/jobs/${run.jobId}`} className="w-fit">
          {body}
        </Link>
      ) : (
        body
      )}
      {state === "SUCCEEDED" && run.finishedAt ? <span className="text-xs text-muted">{instant(run.finishedAt)}</span> : null}
      {state !== "SUCCEEDED" && run.errorCode ? <span className="font-mono text-xs text-danger">{run.errorCode}</span> : null}
    </div>
  );
}

/* ---------- settings form ---------- */

interface FormState {
  enabled: boolean;
  kind: OffsiteKind;
  endpoint: string;
  region: string;
  bucket: string;
  prefix: string;
  pathStyle: boolean;
  host: string;
  port: string;
  username: string;
  path: string;
  hostKey: string;
  retentionDays: string;
  accessKeyId: string;
  secretAccessKey: string;
  password: string;
  privateKey: string;
}

type Field = keyof FormState;
type Problem = "required" | "httpsRequired" | "portInvalid" | "retentionInvalid" | "authRequired" | "serverRejected";

const FIELDS: readonly Field[] = [
  "enabled",
  "kind",
  "endpoint",
  "region",
  "bucket",
  "prefix",
  "pathStyle",
  "host",
  "port",
  "username",
  "path",
  "hostKey",
  "retentionDays",
  "accessKeyId",
  "secretAccessKey",
  "password",
  "privateKey",
];

function initial(s: OffsiteSettings): FormState {
  return {
    enabled: s.enabled ?? false,
    kind: s.kind ?? "s3",
    endpoint: s.s3?.endpoint ?? "",
    region: s.s3?.region ?? "",
    bucket: s.s3?.bucket ?? "",
    prefix: s.s3?.prefix ?? "",
    pathStyle: s.s3?.pathStyle ?? false,
    host: s.sftp?.host ?? "",
    port: String(s.sftp?.port ?? 22),
    username: s.sftp?.username ?? "",
    path: s.sftp?.path ?? "",
    hostKey: s.sftp?.hostKey ?? "",
    retentionDays: String(s.retentionDays ?? 30),
    accessKeyId: "",
    secretAccessKey: "",
    password: "",
    privateKey: "",
  };
}

const isInt = (v: string, min: number, max: number) => /^\d+$/.test(v.trim()) && Number(v) >= min && Number(v) <= max;

function validate(f: FormState, stored: OffsiteSettings["secretsSet"]): Partial<Record<Field, Problem>> {
  const p: Partial<Record<Field, Problem>> = {};
  const empty = (v: string) => v.trim() === "";
  if (f.kind === "s3") {
    if (empty(f.endpoint)) p.endpoint = "required";
    else {
      try {
        if (new URL(f.endpoint.trim()).protocol !== "https:") p.endpoint = "httpsRequired";
      } catch {
        p.endpoint = "httpsRequired";
      }
    }
    if (empty(f.bucket)) p.bucket = "required";
    if (empty(f.accessKeyId) && !stored?.accessKeyId) p.accessKeyId = "required";
    if (empty(f.secretAccessKey) && !stored?.secretAccessKey) p.secretAccessKey = "required";
  } else {
    if (empty(f.host)) p.host = "required";
    if (!isInt(f.port, 1, 65535)) p.port = "portInvalid";
    if (empty(f.username)) p.username = "required";
    if (empty(f.path)) p.path = "required";
    if (empty(f.hostKey)) p.hostKey = "required";
    const auth = !empty(f.password) || !empty(f.privateKey) || stored?.password || stored?.privateKey;
    if (!auth) p.password = "authRequired";
  }
  if (!isInt(f.retentionDays, 1, 3650)) p.retentionDays = "retentionInvalid";
  return p;
}

function toInput(f: FormState, reason: string): OffsiteInput {
  const opt = (v: string) => (v.trim() === "" ? null : v.trim());
  const secrets: NonNullable<OffsiteInput["secrets"]> = {};
  if (f.kind === "s3") {
    if (f.accessKeyId.trim()) secrets.accessKeyId = f.accessKeyId.trim();
    if (f.secretAccessKey) secrets.secretAccessKey = f.secretAccessKey;
  } else {
    if (f.password) secrets.password = f.password;
    if (f.privateKey.trim()) secrets.privateKey = f.privateKey;
  }
  return {
    enabled: f.enabled,
    kind: f.kind,
    ...(f.kind === "s3"
      ? {
          s3: {
            endpoint: f.endpoint.trim(),
            region: opt(f.region),
            bucket: f.bucket.trim(),
            prefix: opt(f.prefix),
            pathStyle: f.pathStyle,
          },
        }
      : {
          sftp: {
            host: f.host.trim(),
            port: Number(f.port),
            username: f.username.trim(),
            path: f.path.trim(),
            hostKey: f.hostKey.trim(),
          },
        }),
    retentionDays: Number(f.retentionDays),
    ...(Object.keys(secrets).length > 0 ? { secrets } : {}),
    reason,
  };
}

/** Field names of a 422 (`errors[].field`, e.g. "s3.endpoint", "secrets.password") mapped to form fields. */
function serverFields(error: unknown): Set<Field> {
  const out = new Set<Field>();
  if (!isApiError(error)) return out;
  const names = error.errors.map((e) => e.field);
  const raw = error.body.errors;
  if (Array.isArray(raw)) {
    for (const e of raw) {
      if (e && typeof e === "object" && typeof (e as { field?: unknown }).field === "string") names.push((e as { field: string }).field);
    }
  }
  for (const name of names) {
    const last = name.split(".").pop() ?? name;
    if ((FIELDS as readonly string[]).includes(last)) out.add(last as Field);
  }
  return out;
}

/** Offsite copy card: settings (S3 or SFTP), write-read test, last test. Secrets are write-only. */
export function OffsiteCard({ s }: { s: BackupStatus }) {
  const t = useTranslations("system.offsite");
  const settings = useQuery({ queryKey: [...OPS_KEY, "offsite"], queryFn: opsApi.offsite });
  const summary = s.offsite;
  const configured = settings.data?.configured ?? summary?.configured ?? false;
  const enabled = settings.data?.enabled ?? summary?.enabled ?? false;
  const kind = settings.data?.kind ?? summary?.kind ?? null;
  // Lives here: the form remounts (key) when the saved settings come back.
  const [saved, setSaved] = useState(false);

  return (
    <Card id="offsite" className="scroll-mt-20">
      <CardHeader>
        <CardTitle className="flex items-center gap-2">
          <CloudUpload className="size-5 text-accent" aria-hidden="true" />
          {t("title")}
        </CardTitle>
        <CardDescription>{t("description")}</CardDescription>
      </CardHeader>
      <CardContent className="flex flex-col gap-6">
        <p
          className={cn(
            "inline-flex items-center gap-2 text-sm font-medium",
            configured && enabled ? "text-success" : "text-warning",
          )}
        >
          {configured && enabled ? (
            <CheckCircle2 className="size-4 shrink-0" aria-hidden="true" />
          ) : (
            <PlugZap className="size-4 shrink-0" aria-hidden="true" />
          )}
          {!configured ? t("stateNone") : enabled ? t("stateOn", { kind: kind ? t(`kindShort.${kind}`) : "–" }) : t("stateOff")}
        </p>
        {settings.isPending ? (
          <Skeleton className="h-64 w-full" />
        ) : settings.isError ? (
          <ErrorExplanation error={settings.error} variant="warning" />
        ) : (
          <OffsiteForm
            key={settings.data.updatedAt ?? "new"}
            settings={settings.data}
            lastTest={settings.data.lastTest ?? summary?.lastTest ?? null}
            saved={saved}
            setSaved={setSaved}
          />
        )}
      </CardContent>
    </Card>
  );
}

function OffsiteForm({
  settings,
  lastTest,
  saved,
  setSaved,
}: {
  settings: OffsiteSettings;
  lastTest: OffsiteRun | null;
  saved: boolean;
  setSaved: (v: boolean) => void;
}) {
  const t = useTranslations("system.offsite");
  const instant = useInstant();
  const qc = useQueryClient();
  const ids = { enabled: useId(), kind: useId(), pathStyle: useId() };
  const [f, setF] = useState<FormState>(() => initial(settings));
  const [touched, setTouched] = useState(false);
  const [rejected, setRejected] = useState<Set<Field>>(new Set());
  const [confirm, setConfirm] = useState(false);
  const [testing, setTesting] = useState(false);
  const [started, setStarted] = useState<OpsJob | null>(null);
  const stored = settings.secretsSet ?? {};
  const problems = validate(f, stored);
  const invalid = Object.keys(problems).length > 0;
  const base = initial(settings);
  const dirty = FIELDS.some((k) => f[k] !== base[k]);

  const set = <K extends Field>(k: K, v: FormState[K]) => {
    setF((prev) => ({ ...prev, [k]: v }));
    setSaved(false);
    if (rejected.has(k)) setRejected((prev) => new Set([...prev].filter((x) => x !== k)));
  };
  const error = (k: Field): string | undefined => {
    const p = touched ? problems[k] : undefined;
    if (p) return t(p);
    return rejected.has(k) ? t("serverRejected") : undefined;
  };
  const text = (k: Field, label: string, opts: { required?: boolean; hint?: ReactNode; className?: string } = {}) => (
    <FormField label={label} hint={opts.hint} error={error(k)} required={opts.required} className={opts.className}>
      {(field) => (
        <Input {...field} value={f[k] as string} autoComplete="off" spellCheck={false} onChange={(e) => set(k, e.target.value)} />
      )}
    </FormField>
  );
  const secret = (k: "accessKeyId" | "secretAccessKey" | "password", label: string, required: boolean) => (
    <FormField
      label={
        <span className="inline-flex flex-wrap items-center gap-2">
          {label}
          {stored[k] ? (
            <Badge variant="success">
              <KeyRound aria-hidden="true" />
              {t("storedBadge")}
            </Badge>
          ) : null}
        </span>
      }
      hint={stored[k] ? t("secretStored") : t("secretNotStored")}
      error={error(k)}
      required={required && !stored[k]}
    >
      {(field) => (
        <Input
          {...field}
          type="password"
          value={f[k]}
          autoComplete="new-password"
          spellCheck={false}
          onChange={(e) => set(k, e.target.value)}
        />
      )}
    </FormField>
  );

  return (
    <div className="flex flex-col gap-6">
      {started ? <JobStartedNotice job={started} onDismiss={() => setStarted(null)} /> : null}
      <form
        className="flex flex-col gap-5"
        noValidate
        onSubmit={(e) => {
          e.preventDefault();
          setTouched(true);
          if (!invalid) setConfirm(true);
        }}
      >
        <div className="flex items-start gap-3">
          <Switch id={ids.enabled} checked={f.enabled} onCheckedChange={(v) => set("enabled", v)} aria-describedby={`${ids.enabled}-hint`} />
          <div className="flex flex-col gap-0.5">
            <Label htmlFor={ids.enabled}>{t("enabled")}</Label>
            <p id={`${ids.enabled}-hint`} className="text-xs text-muted">
              {t("enabledHint")}
            </p>
          </div>
        </div>

        <FieldGroup legend={t("kindLabel")} required>
          {(["s3", "sftp"] as const).map((k) => (
            <label key={k} className="flex items-center gap-2 text-sm">
              <input
                type="radio"
                name={ids.kind}
                value={k}
                checked={f.kind === k}
                onChange={() => set("kind", k)}
                className="size-4 accent-[var(--accent)]"
              />
              {t(`kind.${k}`)}
            </label>
          ))}
        </FieldGroup>

        {f.kind === "s3" ? (
          <div className="grid gap-4 md:grid-cols-2">
            {text("endpoint", t("s3Endpoint"), { required: true, hint: t("s3EndpointHint"), className: "md:col-span-2" })}
            {text("bucket", t("s3Bucket"), { required: true })}
            {text("region", t("s3Region"))}
            {text("prefix", t("s3Prefix"), { hint: t("s3PrefixHint"), className: "md:col-span-2" })}
            <div className="flex items-center gap-2 md:col-span-2">
              <Checkbox id={ids.pathStyle} checked={f.pathStyle} onCheckedChange={(v) => set("pathStyle", v === true)} />
              <Label htmlFor={ids.pathStyle}>{t("s3PathStyle")}</Label>
            </div>
            {secret("accessKeyId", t("s3AccessKeyId"), true)}
            {secret("secretAccessKey", t("s3SecretAccessKey"), true)}
          </div>
        ) : (
          <div className="grid gap-4 md:grid-cols-2">
            {text("host", t("sftpHost"), { required: true })}
            <FormField label={t("sftpPort")} error={error("port")} required>
              {(field) => (
                <Input
                  {...field}
                  type="number"
                  inputMode="numeric"
                  min={1}
                  max={65535}
                  className="max-w-32"
                  value={f.port}
                  onChange={(e) => set("port", e.target.value)}
                />
              )}
            </FormField>
            {text("username", t("sftpUsername"), { required: true })}
            {text("path", t("sftpPath"), { required: true })}
            <FormField label={t("sftpHostKey")} hint={t("sftpHostKeyHint")} error={error("hostKey")} required className="md:col-span-2">
              {(field) => (
                <Textarea
                  {...field}
                  rows={2}
                  className="font-mono text-xs"
                  autoComplete="off"
                  spellCheck={false}
                  value={f.hostKey}
                  onChange={(e) => set("hostKey", e.target.value)}
                />
              )}
            </FormField>
            <p className="text-sm text-muted md:col-span-2">{t("sftpAuthHint")}</p>
            {secret("password", t("sftpPassword"), false)}
            <FormField
              label={
                <span className="inline-flex flex-wrap items-center gap-2">
                  {t("sftpPrivateKey")}
                  {stored.privateKey ? (
                    <Badge variant="success">
                      <KeyRound aria-hidden="true" />
                      {t("storedBadge")}
                    </Badge>
                  ) : null}
                </span>
              }
              hint={stored.privateKey ? t("secretStored") : t("secretNotStored")}
              error={error("privateKey")}
            >
              {(field) => (
                <Textarea
                  {...field}
                  rows={4}
                  className="font-mono text-xs"
                  autoComplete="off"
                  spellCheck={false}
                  value={f.privateKey}
                  onChange={(e) => set("privateKey", e.target.value)}
                />
              )}
            </FormField>
          </div>
        )}

        <FormField label={t("retentionDays")} hint={t("retentionHint")} error={error("retentionDays")} required>
          {(field) => (
            <Input
              {...field}
              type="number"
              inputMode="numeric"
              min={1}
              max={3650}
              className="max-w-32"
              value={f.retentionDays}
              onChange={(e) => set("retentionDays", e.target.value)}
            />
          )}
        </FormField>

        <Callout variant="info">{t("secretsNote")}</Callout>
        {touched && invalid ? (
          <p role="alert" className="text-sm font-medium text-danger">
            {t("formInvalid")}
          </p>
        ) : null}
        <div className="flex flex-wrap items-center gap-3">
          <Button type="submit" size="sm" disabled={!dirty}>
            {t("save")}
          </Button>
          {dirty ? (
            <Button
              type="button"
              size="sm"
              variant="ghost"
              onClick={() => {
                setF(base);
                setTouched(false);
                setRejected(new Set());
              }}
            >
              <Undo2 aria-hidden="true" />
              {t("reset")}
            </Button>
          ) : null}
          {dirty ? <p className="text-sm text-warning">{t("dirty")}</p> : null}
          {saved ? (
            <p role="status" className="inline-flex items-center gap-1.5 text-sm text-success">
              <CheckCircle2 className="size-4" aria-hidden="true" />
              {t("saved")}
            </p>
          ) : null}
        </div>
        {settings.updatedAt ? (
          <p className="text-xs text-muted">{t("updated", { time: instant(settings.updatedAt), name: settings.updatedByName ?? "–" })}</p>
        ) : null}
      </form>

      <section aria-labelledby="offsite-test-title" className="flex flex-col gap-2 border-t border-border pt-4">
        <h3 id="offsite-test-title" className="font-medium">
          {t("lastTest")}
        </h3>
        <LastTest run={lastTest} />
        <div className="flex flex-wrap items-center gap-3">
          <Button
            size="sm"
            variant="secondary"
            disabled={!settings.configured || dirty}
            aria-describedby={dirty ? "offsite-test-hint" : undefined}
            onClick={() => setTesting(true)}
          >
            <PlugZap aria-hidden="true" />
            {t("test")}
          </Button>
          {dirty ? (
            <p id="offsite-test-hint" className="text-xs text-muted">
              {t("testNeedsSave")}
            </p>
          ) : null}
        </div>
      </section>

      <ActionDialog
        open={confirm}
        onOpenChange={setConfirm}
        title={t("saveTitle")}
        description={t("saveDescription")}
        reason="required"
        confirmLabel={t("save")}
        renderError={(e) => <ActionError error={e} />}
        onConfirm={async (reason) => {
          try {
            await opsApi.updateOffsite(toInput(f, reason ?? ""));
          } catch (e) {
            setRejected(serverFields(e));
            throw e;
          }
          setSaved(true);
          await qc.invalidateQueries({ queryKey: OPS_KEY });
        }}
      />
      <ActionDialog
        open={testing}
        onOpenChange={setTesting}
        title={t("testTitle")}
        description={t("testDescription")}
        reason="optional"
        confirmLabel={t("testConfirm")}
        renderError={(e) => <ActionError error={e} />}
        onConfirm={async (reason) => {
          setStarted(await opsApi.testOffsite(reason));
          await qc.invalidateQueries({ queryKey: OPS_KEY });
        }}
      />
    </div>
  );
}

function LastTest({ run }: { run: OffsiteRun | null }) {
  const t = useTranslations("system.offsite");
  const instant = useInstant();
  const explain = useExplain();
  if (!run?.state) return <p className="text-sm text-muted">{t("lastTestNever")}</p>;
  return (
    <div className="flex flex-wrap items-center gap-2 text-sm">
      {run.jobId ? (
        <Link href={`/panel/admin/system/jobs/${run.jobId}`}>
          <JobStateBadge state={run.state} />
        </Link>
      ) : (
        <JobStateBadge state={run.state} />
      )}
      {run.finishedAt ? <span className="text-muted">{instant(run.finishedAt)}</span> : null}
      {run.errorCode ? <span className="text-danger">{explain(run.errorCode).title}</span> : null}
    </div>
  );
}
