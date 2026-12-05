"use client";

import { useQuery, useQueryClient } from "@tanstack/react-query";
import { CheckCircle2, Mail, PlugZap, Settings2, XCircle } from "lucide-react";
import { useTranslations } from "next-intl";
import { useId, useState, type ReactNode } from "react";
import { Badge } from "@/components/ui/badge";
import { Button } from "@/components/ui/button";
import { Callout } from "@/components/ui/callout";
import { Card, CardContent, CardDescription, CardHeader, CardTitle } from "@/components/ui/card";
import { Checkbox } from "@/components/ui/checkbox";
import { FormField } from "@/components/ui/form-field";
import { Input } from "@/components/ui/input";
import { Label } from "@/components/ui/label";
import { Select } from "@/components/ui/select";
import { Skeleton } from "@/components/ui/skeleton";
import {
  MAIL_SECURITIES,
  MFA_POLICIES,
  type GeneralSettings,
  type MailInput,
  type MailSecurity,
  type MailSettings,
  type MailTestResult,
  type MawInput,
  type MawSettings,
  type MawTestResult,
  type MfaPolicy,
  type SettingsPackageApplication,
} from "@/lib/api/config-types";
import { configApi } from "@/lib/api/endpoints";
import { isEmailAddress, isMailFrom } from "@/lib/config-settings";
import { useInstant } from "@/lib/use-format";
import { APP_SETTINGS_KEY, useSourceLabel } from "./config-shared";
import { ActionError } from "./lock";
import { ActionDialog, ErrorExplanation } from "./shared";

type AppError = "required" | "portInvalid" | "fromInvalid" | "urlInvalid" | "emailInvalid" | "sessionInvalid";

const isInt = (v: string, min: number, max: number) => /^\d+$/.test(v.trim()) && Number(v) >= min && Number(v) <= max;

/** http(s) URL with a host (MAW and the public base URL; https in production, http for local development). */
export function isWebUrl(value: string): boolean {
  if (!/^https?:\/\//i.test(value.trim())) return false;
  try {
    return new URL(value.trim()).hostname !== "";
  } catch {
    return false;
  }
}

/* ---------- e-mail ---------- */

export interface MailForm {
  host: string;
  port: string;
  security: MailSecurity;
  username: string;
  password: string;
  removePassword: boolean;
  from: string;
}

export function mailFormFrom(s: Partial<Pick<MailSettings, "host" | "port" | "security" | "username" | "from">> | null | undefined): MailForm {
  const security = (MAIL_SECURITIES as readonly string[]).includes(s?.security ?? "") ? (s?.security as MailSecurity) : "starttls";
  return {
    host: s?.host ?? "",
    port: s?.port ? String(s.port) : security === "tls" ? "465" : "587",
    security,
    username: s?.username ?? "",
    password: "",
    removePassword: false,
    from: s?.from ?? "",
  };
}

export function mailErrors(f: MailForm): Partial<Record<keyof MailForm, AppError>> {
  const e: Partial<Record<keyof MailForm, AppError>> = {};
  if (f.host.trim() === "") e.host = "required";
  if (!isInt(f.port, 1, 65535)) e.port = "portInvalid";
  if (f.from.trim() === "") e.from = "required";
  else if (!isMailFrom(f.from)) e.from = "fromInvalid";
  return e;
}

/** Form → PUT body; an empty password keeps the stored one, "remove" sends "". */
export function mailPayload(f: MailForm): Omit<MailInput, "reason"> {
  return {
    host: f.host.trim(),
    port: Number(f.port),
    security: f.security,
    username: f.username.trim() || null,
    ...(f.removePassword ? { password: "" } : f.password ? { password: f.password } : {}),
    from: f.from.trim(),
  };
}

/** Host, port, security, user, password (write-only) and sender; shared by the panel and the setup wizard. */
export function MailFields({
  value,
  onChange,
  errors,
  passwordSet,
}: {
  value: MailForm;
  onChange: (patch: Partial<MailForm>) => void;
  errors: Partial<Record<keyof MailForm, string>>;
  passwordSet: boolean;
}) {
  const t = useTranslations("system.config.app");
  const removeId = useId();
  return (
    <div className="flex flex-col gap-5">
      <div className="grid gap-5 sm:grid-cols-[minmax(0,1fr)_8rem] lg:grid-cols-[minmax(0,2fr)_8rem_minmax(0,1.5fr)]">
        <FormField label={t("mail.host")} error={errors.host} required>
          {(field) => (
            <Input {...field} value={value.host} autoComplete="off" spellCheck={false} onChange={(e) => onChange({ host: e.target.value })} />
          )}
        </FormField>
        <FormField label={t("mail.port")} error={errors.port} required>
          {(field) => (
            <Input
              {...field}
              type="number"
              inputMode="numeric"
              min={1}
              max={65535}
              value={value.port}
              onChange={(e) => onChange({ port: e.target.value })}
            />
          )}
        </FormField>
        <FormField label={t("mail.security")} required className="sm:col-span-2 lg:col-span-1">
          {(field) => (
            <Select<MailSecurity>
              {...field}
              value={value.security}
              onValueChange={(v) => onChange({ security: v })}
              options={MAIL_SECURITIES.map((s) => ({ value: s, label: t(`mail.securities.${s}`) }))}
            />
          )}
        </FormField>
      </div>
      <div className="grid gap-5 lg:grid-cols-2">
        <FormField label={t("mail.username")} error={errors.username}>
          {(field) => (
            <Input {...field} value={value.username} autoComplete="off" spellCheck={false} onChange={(e) => onChange({ username: e.target.value })} />
          )}
        </FormField>
        <SecretField
          label={t("mail.password")}
          value={value.password}
          stored={passwordSet}
          removed={value.removePassword}
          onChange={(v) => onChange({ password: v, removePassword: false })}
        />
      </div>
      {passwordSet ? (
        <div className="flex items-center gap-2">
          <Checkbox
            id={removeId}
            checked={value.removePassword}
            onCheckedChange={(v) => onChange({ removePassword: v === true, password: "" })}
          />
          <Label htmlFor={removeId} className="font-normal">
            {t("mail.removePassword")}
          </Label>
        </div>
      ) : null}
      <FormField label={t("mail.from")} hint={t("mail.fromHint")} error={errors.from} required className="lg:max-w-[calc(50%-0.625rem)]">
        {(field) => <Input {...field} value={value.from} autoComplete="off" onChange={(e) => onChange({ from: e.target.value })} />}
      </FormField>
    </div>
  );
}

/** Write-only secret input: never prefilled; says whether a value is stored. */
export function SecretField({
  label,
  value,
  stored,
  removed,
  onChange,
}: {
  label: string;
  value: string;
  stored: boolean;
  removed?: boolean;
  onChange: (v: string) => void;
}) {
  const t = useTranslations("system.config.app");
  return (
    <FormField
      label={
        <span className="inline-flex items-center gap-2">
          {label}
          {stored && !removed ? <Badge variant="success">{t("storedBadge")}</Badge> : null}
        </span>
      }
      hint={stored ? t("secretStored") : t("secretNotStored")}
    >
      {(field) => (
        <Input
          {...field}
          type="password"
          value={value}
          disabled={removed}
          autoComplete="new-password"
          spellCheck={false}
          onChange={(e) => onChange(e.target.value)}
        />
      )}
    </FormField>
  );
}

/* ---------- MAW ---------- */

export interface MawForm {
  baseUrl: string;
  apiKey: string;
  removeApiKey: boolean;
}

export function mawFormFrom(s: Partial<Pick<MawSettings, "baseUrl">> | null | undefined): MawForm {
  return { baseUrl: s?.baseUrl ?? "", apiKey: "", removeApiKey: false };
}

export function mawErrors(f: MawForm): Partial<Record<keyof MawForm, AppError>> {
  const e: Partial<Record<keyof MawForm, AppError>> = {};
  if (f.baseUrl.trim() === "") e.baseUrl = "required";
  else if (!isWebUrl(f.baseUrl)) e.baseUrl = "urlInvalid";
  return e;
}

export function mawPayload(f: MawForm): Omit<MawInput, "reason"> {
  return {
    baseUrl: f.baseUrl.trim(),
    ...(f.removeApiKey ? { apiKey: "" } : f.apiKey ? { apiKey: f.apiKey } : {}),
  };
}

export function MawFields({
  value,
  onChange,
  errors,
  apiKeySet,
}: {
  value: MawForm;
  onChange: (patch: Partial<MawForm>) => void;
  errors: Partial<Record<keyof MawForm, string>>;
  apiKeySet: boolean;
}) {
  const t = useTranslations("system.config.app");
  const removeId = useId();
  return (
    <div className="flex flex-col gap-5">
      <div className="grid gap-5 lg:grid-cols-2">
        <FormField label={t("maw.baseUrl")} hint={t("maw.baseUrlHint")} error={errors.baseUrl} required>
          {(field) => (
            <Input
              {...field}
              value={value.baseUrl}
              inputMode="url"
              autoComplete="off"
              spellCheck={false}
              onChange={(e) => onChange({ baseUrl: e.target.value })}
            />
          )}
        </FormField>
        <SecretField
          label={t("maw.apiKey")}
          value={value.apiKey}
          stored={apiKeySet}
          removed={value.removeApiKey}
          onChange={(v) => onChange({ apiKey: v, removeApiKey: false })}
        />
      </div>
      {apiKeySet ? (
        <div className="flex items-center gap-2">
          <Checkbox id={removeId} checked={value.removeApiKey} onCheckedChange={(v) => onChange({ removeApiKey: v === true, apiKey: "" })} />
          <Label htmlFor={removeId} className="font-normal">
            {t("maw.removeApiKey")}
          </Label>
        </div>
      ) : null}
    </div>
  );
}

/* ---------- test results ---------- */

const MAIL_CODES = ["ok", "smtp_connect_failed", "smtp_auth_failed", "smtp_tls_failed", "smtp_rejected", "smtp_timeout", "invalid_settings"];
const MAW_CODES = ["ok", "maw_unreachable", "maw_unauthorized", "maw_error", "maw_schema_unsupported", "invalid_settings"];

export function MailTestOutcome({ result }: { result: MailTestResult }) {
  const t = useTranslations("system.config.app.mail");
  const reason = MAIL_CODES.includes(result.code) ? t(`codes.${result.code as "ok"}`) : result.code;
  return (
    <TestOutcome ok={result.ok} detail={result.detail}>
      {result.ok ? t("testOk", { ms: result.durationMs ?? 0 }) : t("testFailed", { reason })}
    </TestOutcome>
  );
}

export function MawTestOutcome({ result }: { result: MawTestResult }) {
  const t = useTranslations("system.config.app.maw");
  const reason = MAW_CODES.includes(result.code) ? t(`codes.${result.code as "ok"}`) : result.code;
  return (
    <TestOutcome ok={result.ok} detail={result.detail}>
      {result.ok
        ? t("testOk", { status: result.status ?? "–", schema: String(result.schemaVersion ?? "–"), ms: result.durationMs ?? 0 })
        : t("testFailed", { reason })}
    </TestOutcome>
  );
}

function TestOutcome({ ok, detail, children }: { ok: boolean; detail?: string | null; children: ReactNode }) {
  return (
    <div role="status" className="flex flex-col gap-1">
      <p className={ok ? "inline-flex items-center gap-1.5 text-sm text-success" : "inline-flex items-center gap-1.5 text-sm text-danger"}>
        {ok ? <CheckCircle2 className="size-4 shrink-0" aria-hidden="true" /> : <XCircle className="size-4 shrink-0" aria-hidden="true" />}
        {children}
      </p>
      {!ok && detail ? <p className="font-mono text-xs break-all text-muted">{detail}</p> : null}
    </div>
  );
}

/* ---------- panel section ---------- */

/** E-posta, MAW and Genel: each saved on its own (reason optional), effective at once; tests use the form values. */
export function AppSettingsSection({ imported }: { imported: { application: SettingsPackageApplication; nonce: number } | null }) {
  const t = useTranslations("system.config.app");
  const app = useQuery({ queryKey: APP_SETTINGS_KEY, queryFn: configApi.app });
  const [saved, setSaved] = useState<string | null>(null);
  if (app.isPending) return <Skeleton className="h-96" />;
  if (app.isError) return <ErrorExplanation error={app.error} />;
  const data = app.data;
  const imp = imported?.application ?? null;
  const n = imported?.nonce ?? 0;
  return (
    <section aria-labelledby="app-settings-title" className="flex flex-col gap-4">
      <div className="flex flex-col gap-1">
        <h2 id="app-settings-title" className="font-serif text-xl font-semibold">
          {t("title")}
        </h2>
        <p className="max-w-3xl text-sm text-muted">{t("description")}</p>
      </div>
      <MailCard
        key={`mail|${data.mail.version ?? ""}|${data.mail.updatedAt ?? ""}|${imp?.mail ? n : 0}`}
        settings={data.mail}
        imported={imp?.mail ?? null}
        saved={saved === "mail"}
        setSaved={(v) => setSaved(v ? "mail" : null)}
      />
      <MawCard
        key={`maw|${data.maw.version ?? ""}|${data.maw.updatedAt ?? ""}|${imp?.maw ? n : 0}`}
        settings={data.maw}
        imported={imp?.maw ?? null}
        saved={saved === "maw"}
        setSaved={(v) => setSaved(v ? "maw" : null)}
      />
      <GeneralCard
        key={`general|${data.general.version ?? ""}|${data.general.updatedAt ?? ""}|${imp?.general ? n : 0}`}
        settings={data.general}
        siteUrl={data.siteUrl}
        imported={imp?.general ?? null}
        saved={saved === "general"}
        setSaved={(v) => setSaved(v ? "general" : null)}
      />
    </section>
  );
}

interface CardProps<S, I> {
  settings: S;
  imported: I | null;
  saved: boolean;
  setSaved: (v: boolean) => void;
}

function SectionFooter({
  saved,
  dirty,
  meta,
  children,
}: {
  saved: boolean;
  dirty: boolean;
  meta: { updatedAt?: string | null; updatedByName?: string | null; source?: string | null };
  children: ReactNode;
}) {
  const t = useTranslations("system.config.app");
  const instant = useInstant();
  const source = useSourceLabel();
  return (
    <div className="flex flex-wrap items-center gap-3">
      {children}
      {saved && !dirty ? (
        <p role="status" className="inline-flex items-center gap-1.5 text-sm text-success">
          <CheckCircle2 className="size-4" aria-hidden="true" />
          {t("saved")}
        </p>
      ) : dirty ? (
        <p role="status" className="text-sm text-muted">
          {t("dirty")}
        </p>
      ) : null}
      <p className="text-xs text-muted">
        {meta.updatedAt ? t("updated", { time: instant(meta.updatedAt), name: meta.updatedByName ?? "–" }) : null}
        {meta.updatedAt && meta.source ? " · " : null}
        {meta.source ? t("sourceLine", { source: source(meta.source) }) : null}
      </p>
    </div>
  );
}

function MailCard({ settings, imported, saved, setSaved }: CardProps<MailSettings, NonNullable<SettingsPackageApplication["mail"]>>) {
  const t = useTranslations("system.config.app");
  const qc = useQueryClient();
  const base = mailFormFrom(settings);
  const [f, setF] = useState<MailForm>(() => (imported ? { ...mailFormFrom({ ...settings, ...stripNulls(imported) }) } : base));
  const [touched, setTouched] = useState(false);
  const [confirm, setConfirm] = useState(false);
  const [to, setTo] = useState("");
  const [testTouched, setTestTouched] = useState(false);
  const [testing, setTesting] = useState(false);
  const [test, setTest] = useState<MailTestResult | null>(null);
  const [testError, setTestError] = useState<unknown>(null);
  const errors = mailErrors(f);
  const invalid = Object.keys(errors).length > 0;
  const dirty = JSON.stringify(f) !== JSON.stringify(base);
  const shown = touched ? Object.fromEntries(Object.entries(errors).map(([k, v]) => [k, t(v)])) : {};
  const toInvalid = to.trim() !== "" && !isEmailAddress(to.trim());

  const runTest = async () => {
    setTouched(true);
    setTestTouched(true);
    if (invalid || to.trim() === "" || toInvalid) return;
    setTesting(true);
    setTest(null);
    setTestError(null);
    try {
      setTest(await configApi.testMail(to.trim(), mailPayload(f)));
    } catch (e) {
      setTestError(e);
    } finally {
      setTesting(false);
    }
  };

  return (
    <Card>
      <CardHeader>
        <CardTitle className="flex items-center gap-2">
          <Mail className="size-5 text-accent" aria-hidden="true" />
          {t("mail.title")}
        </CardTitle>
        <CardDescription>{t("mail.description")}</CardDescription>
      </CardHeader>
      <CardContent>
        <form
          className="flex flex-col gap-5"
          noValidate
          onSubmit={(e) => {
            e.preventDefault();
            setTouched(true);
            if (!invalid && dirty) setConfirm(true);
          }}
        >
          {imported ? <Callout variant="accent">{t("loadedImport")}</Callout> : null}
          <MailFields
            value={f}
            onChange={(p) => {
              setF((x) => ({ ...x, ...p }));
              setSaved(false);
            }}
            errors={shown}
            passwordSet={settings.passwordSet}
          />
          <SectionFooter saved={saved} dirty={dirty} meta={settings}>
            <Button type="submit" size="sm" disabled={!dirty}>
              {t("save")}
            </Button>
          </SectionFooter>
        </form>
        <div className="mt-6 flex flex-col gap-3 border-t border-border pt-5">
          <div className="flex flex-wrap items-end gap-3">
            <FormField
              label={t("mail.testTo")}
              hint={t("mail.testHint")}
              error={testTouched && to.trim() === "" ? t("required") : toInvalid ? t("emailInvalid") : undefined}
              className="min-w-64 flex-1 lg:max-w-md"
            >
              {(field) => <Input {...field} type="email" value={to} autoComplete="email" onChange={(e) => setTo(e.target.value)} />}
            </FormField>
            <Button type="button" variant="secondary" size="sm" loading={testing} onClick={runTest} className="mb-6">
              {t("mail.test")}
            </Button>
          </div>
          {test ? <MailTestOutcome result={test} /> : null}
          {testError ? <ErrorExplanation error={testError} variant="warning" /> : null}
        </div>
      </CardContent>
      <ActionDialog
        open={confirm}
        onOpenChange={setConfirm}
        title={t("saveTitle", { section: t("sectionNames.mail") })}
        description={t("saveDescription")}
        reason="optional"
        confirmLabel={t("save")}
        renderError={(e) => <ActionError error={e} />}
        onConfirm={async (reason) => {
          await configApi.saveMail({ ...mailPayload(f), reason });
          setSaved(true);
          await qc.invalidateQueries({ queryKey: APP_SETTINGS_KEY });
        }}
      />
    </Card>
  );
}

function MawCard({ settings, imported, saved, setSaved }: CardProps<MawSettings, NonNullable<SettingsPackageApplication["maw"]>>) {
  const t = useTranslations("system.config.app");
  const qc = useQueryClient();
  const base = mawFormFrom(settings);
  const [f, setF] = useState<MawForm>(() => (imported ? mawFormFrom({ baseUrl: imported.baseUrl ?? settings.baseUrl }) : base));
  const [touched, setTouched] = useState(false);
  const [confirm, setConfirm] = useState(false);
  const [testing, setTesting] = useState(false);
  const [test, setTest] = useState<MawTestResult | null>(null);
  const [testError, setTestError] = useState<unknown>(null);
  const errors = mawErrors(f);
  const invalid = Object.keys(errors).length > 0;
  const dirty = JSON.stringify(f) !== JSON.stringify(base);
  const shown = touched ? Object.fromEntries(Object.entries(errors).map(([k, v]) => [k, t(v)])) : {};

  const runTest = async () => {
    setTouched(true);
    if (invalid) return;
    setTesting(true);
    setTest(null);
    setTestError(null);
    try {
      setTest(await configApi.testMaw(mawPayload(f)));
    } catch (e) {
      setTestError(e);
    } finally {
      setTesting(false);
    }
  };

  return (
    <Card>
      <CardHeader>
        <CardTitle className="flex items-center gap-2">
          <PlugZap className="size-5 text-accent" aria-hidden="true" />
          {t("maw.title")}
        </CardTitle>
        <CardDescription>{t("maw.description")}</CardDescription>
      </CardHeader>
      <CardContent>
        <form
          className="flex flex-col gap-5"
          noValidate
          onSubmit={(e) => {
            e.preventDefault();
            setTouched(true);
            if (!invalid && dirty) setConfirm(true);
          }}
        >
          {imported ? <Callout variant="accent">{t("loadedImport")}</Callout> : null}
          <MawFields
            value={f}
            onChange={(p) => {
              setF((x) => ({ ...x, ...p }));
              setSaved(false);
            }}
            errors={shown}
            apiKeySet={settings.apiKeySet}
          />
          <SectionFooter saved={saved} dirty={dirty} meta={settings}>
            <Button type="submit" size="sm" disabled={!dirty}>
              {t("save")}
            </Button>
            <Button type="button" size="sm" variant="secondary" loading={testing} onClick={runTest}>
              {t("maw.test")}
            </Button>
          </SectionFooter>
          <p className="text-xs text-muted">{t("maw.testHint")}</p>
          {test ? <MawTestOutcome result={test} /> : null}
          {testError ? <ErrorExplanation error={testError} variant="warning" /> : null}
        </form>
      </CardContent>
      <ActionDialog
        open={confirm}
        onOpenChange={setConfirm}
        title={t("saveTitle", { section: t("sectionNames.maw") })}
        description={t("saveDescription")}
        reason="optional"
        confirmLabel={t("save")}
        renderError={(e) => <ActionError error={e} />}
        onConfirm={async (reason) => {
          await configApi.saveMaw({ ...mawPayload(f), reason });
          setSaved(true);
          await qc.invalidateQueries({ queryKey: APP_SETTINGS_KEY });
        }}
      />
    </Card>
  );
}

interface GeneralForm {
  publicBaseUrl: string;
  sessionIdleMinutes: string;
  mfaPolicy: MfaPolicy;
}

function generalFormFrom(s: Partial<Pick<GeneralSettings, "publicBaseUrl" | "sessionIdleMinutes" | "mfaPolicy">>): GeneralForm {
  return {
    publicBaseUrl: s.publicBaseUrl ?? "",
    sessionIdleMinutes: s.sessionIdleMinutes ? String(s.sessionIdleMinutes) : "",
    mfaPolicy: s.mfaPolicy === "all" ? "all" : "privileged",
  };
}

function GeneralCard({
  settings,
  siteUrl,
  imported,
  saved,
  setSaved,
}: CardProps<GeneralSettings, NonNullable<SettingsPackageApplication["general"]>> & { siteUrl: string | null }) {
  const t = useTranslations("system.config.app");
  const qc = useQueryClient();
  const base = generalFormFrom(settings);
  const [f, setF] = useState<GeneralForm>(() => (imported ? generalFormFrom({ ...settings, ...stripNulls(imported) }) : base));
  const [touched, setTouched] = useState(false);
  const [confirm, setConfirm] = useState(false);
  const errors: Partial<Record<keyof GeneralForm, AppError>> = {};
  if (f.publicBaseUrl.trim() === "") errors.publicBaseUrl = "required";
  else if (!isWebUrl(f.publicBaseUrl)) errors.publicBaseUrl = "urlInvalid";
  if (!isInt(f.sessionIdleMinutes, 15, 1440)) errors.sessionIdleMinutes = "sessionInvalid";
  const invalid = Object.keys(errors).length > 0;
  const dirty = JSON.stringify(f) !== JSON.stringify(base);
  const err = (k: keyof GeneralForm) => (touched && errors[k] ? t(errors[k]) : undefined);
  const set = (p: Partial<GeneralForm>) => {
    setF((x) => ({ ...x, ...p }));
    setSaved(false);
  };
  const site = siteUrl?.replace(/\/+$/, "") ?? null;

  return (
    <Card>
      <CardHeader>
        <CardTitle className="flex items-center gap-2">
          <Settings2 className="size-5 text-accent" aria-hidden="true" />
          {t("general.title")}
        </CardTitle>
        <CardDescription>{t("general.description")}</CardDescription>
      </CardHeader>
      <CardContent>
        <form
          className="flex flex-col gap-5"
          noValidate
          onSubmit={(e) => {
            e.preventDefault();
            setTouched(true);
            if (!invalid && dirty) setConfirm(true);
          }}
        >
          {imported ? <Callout variant="accent">{t("loadedImport")}</Callout> : null}
          <div className="grid gap-5 lg:grid-cols-[minmax(0,2fr)_minmax(0,1fr)]">
            <div className="flex flex-col gap-2">
              <FormField label={t("general.publicBaseUrl")} hint={t("general.publicBaseUrlHint")} error={err("publicBaseUrl")} required>
                {(field) => (
                  <Input
                    {...field}
                    value={f.publicBaseUrl}
                    inputMode="url"
                    spellCheck={false}
                    autoComplete="off"
                    onChange={(e) => set({ publicBaseUrl: e.target.value })}
                  />
                )}
              </FormField>
              {site && site !== f.publicBaseUrl.trim().replace(/\/+$/, "") ? (
                <div>
                  <Button type="button" size="sm" variant="ghost" onClick={() => set({ publicBaseUrl: site })}>
                    {t("general.useSiteUrl", { url: site })}
                  </Button>
                </div>
              ) : null}
            </div>
            <FormField label={t("general.sessionIdle")} hint={t("general.sessionIdleHint")} error={err("sessionIdleMinutes")} required>
              {(field) => (
                <Input
                  {...field}
                  type="number"
                  inputMode="numeric"
                  min={15}
                  max={1440}
                  step={1}
                  value={f.sessionIdleMinutes}
                  onChange={(e) => set({ sessionIdleMinutes: e.target.value })}
                />
              )}
            </FormField>
          </div>
          <FormField label={t("general.mfaPolicy")} hint={t("general.mfaPolicyHint")} required className="lg:max-w-xl">
            {(field) => (
              <Select<MfaPolicy>
                {...field}
                value={f.mfaPolicy}
                onValueChange={(v) => set({ mfaPolicy: v })}
                options={MFA_POLICIES.map((p) => ({ value: p, label: t(`general.mfaPolicies.${p}`) }))}
              />
            )}
          </FormField>
          {f.mfaPolicy === "all" && base.mfaPolicy !== "all" ? <Callout variant="warning">{t("general.mfaAllWarning")}</Callout> : null}
          <SectionFooter saved={saved} dirty={dirty} meta={settings}>
            <Button type="submit" size="sm" disabled={!dirty}>
              {t("save")}
            </Button>
          </SectionFooter>
        </form>
      </CardContent>
      <ActionDialog
        open={confirm}
        onOpenChange={setConfirm}
        title={t("saveTitle", { section: t("sectionNames.general") })}
        description={t("saveDescription")}
        reason="optional"
        confirmLabel={t("save")}
        renderError={(e) => <ActionError error={e} />}
        onConfirm={async (reason) => {
          await configApi.saveGeneral({
            publicBaseUrl: f.publicBaseUrl.trim(),
            sessionIdleMinutes: Number(f.sessionIdleMinutes),
            mfaPolicy: f.mfaPolicy,
            reason,
          });
          setSaved(true);
          await qc.invalidateQueries({ queryKey: APP_SETTINGS_KEY });
        }}
      >
        {f.mfaPolicy === "all" && base.mfaPolicy !== "all" ? <Callout variant="warning">{t("general.mfaAllWarning")}</Callout> : null}
      </ActionDialog>
    </Card>
  );
}

/** Drops null members so they do not overwrite stored values when merging an imported section. */
function stripNulls<T extends object>(o: T): { [K in keyof T]?: NonNullable<T[K]> } {
  return Object.fromEntries(Object.entries(o).filter(([, v]) => v !== null && v !== undefined)) as { [K in keyof T]?: NonNullable<T[K]> };
}

