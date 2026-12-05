"use client";

import { DatabaseZap, FileUp, KeyRound, Mail, PlugZap, Camera, Settings2 } from "lucide-react";
import { useTranslations } from "next-intl";
import { useId, useState, type ReactNode } from "react";
import { Button } from "@/components/ui/button";
import { Callout } from "@/components/ui/callout";
import { Card, CardContent, CardDescription, CardHeader, CardTitle } from "@/components/ui/card";
import { Input, Textarea } from "@/components/ui/input";
import { Label } from "@/components/ui/label";
import { Select } from "@/components/ui/select";
import { Switch } from "@/components/ui/switch";
import { importApi } from "@/lib/api/endpoints";
import {
  IMPORT_TLS_MODES,
  type ImportJob,
  type ImportOverview,
  type ImportSession,
  type ImportSourceInput,
  type ImportTlsMode,
} from "@/lib/api/import-types";
import { jobActive, sourceProblems, uploadProblem, type SourceField, type SourceForm } from "@/lib/import-wizard";
import { useInstant } from "@/lib/use-format";
import { ImportJobLine, Rows, YesNo, useCount, useImportRefresh } from "./import-common";
import { ActionError } from "./lock";
import { ActionDialog, ReasonField, reasonProblem, useBytes } from "./shared";

/* ---------- source draft ---------- */

export interface SourceDraft extends SourceForm {
  file: File | null;
}

export const EMPTY_SOURCE: SourceDraft = {
  kind: "connection",
  host: "",
  port: "5432",
  database: "",
  username: "",
  password: "",
  tls: "require",
  caPem: "",
  file: null,
};

function draftOf(session: ImportSession): SourceDraft {
  const s = session.source;
  if (!s || s.kind !== "connection") return { ...EMPTY_SOURCE, kind: s?.kind ?? "connection" };
  return {
    ...EMPTY_SOURCE,
    kind: "connection",
    host: s.host ?? "",
    port: s.port ? String(s.port) : "5432",
    database: s.database ?? "",
    username: s.username ?? "",
    tls: (s.tls as ImportTlsMode | null) ?? "require",
  };
}

/** Request body of a connection draft; the password only when typed (write-only, the API keeps a stored one). */
export function sourceInput(d: SourceDraft): ImportSourceInput {
  if (d.kind === "upload") return { kind: "upload" };
  return {
    kind: "connection",
    host: d.host.trim(),
    port: Number(d.port.trim()),
    database: d.database.trim(),
    username: d.username.trim(),
    ...(d.password !== "" ? { password: d.password } : {}),
    tls: d.tls,
    ...(d.caPem.trim() !== "" ? { caPem: d.caPem.trim() } : {}),
  };
}

export function draftValid(d: SourceDraft, passwordStored: boolean, maxUploadBytes: number | null, needFile: boolean): boolean {
  if (d.kind === "upload") return !needFile || uploadProblem(d.file?.size, maxUploadBytes) === null;
  return Object.keys(sourceProblems(d, passwordStored)).length === 0;
}

/* ---------- source fields ---------- */

function FieldError({ id, children }: { id: string; children: ReactNode }) {
  return (
    <p id={id} className="text-xs font-medium text-danger">
      {children}
    </p>
  );
}

export function SourceFields({
  value,
  onChange,
  showErrors,
  passwordStored,
  maxUploadBytes,
  kindLocked = false,
  needFile = true,
}: {
  value: SourceDraft;
  onChange: (next: SourceDraft) => void;
  showErrors: boolean;
  passwordStored: boolean;
  maxUploadBytes: number | null;
  kindLocked?: boolean;
  needFile?: boolean;
}) {
  const t = useTranslations("system.import.source");
  const bytes = useBytes();
  const id = useId();
  const problems = showErrors ? sourceProblems(value, passwordStored) : {};
  const fileProblem = showErrors && needFile && value.kind === "upload" ? uploadProblem(value.file?.size, maxUploadBytes) : null;
  const set = (patch: Partial<SourceDraft>) => onChange({ ...value, ...patch });
  const message = (field: SourceField): string | null => {
    const p = problems[field];
    if (!p) return null;
    if (p === "required") return t("errors.required");
    return field === "host"
      ? t("errors.host")
      : field === "port"
        ? t("errors.port")
        : field === "caPem"
          ? t("errors.caPem")
          : t("errors.name");
  };

  const text = (field: "host" | "port" | "database" | "username", opts: { inputMode?: "numeric"; autoComplete?: string } = {}) => {
    const err = message(field);
    return (
      <div className="flex flex-col gap-1.5">
        <Label htmlFor={`${id}-${field}`} required>
          {t(`fields.${field}`)}
        </Label>
        <Input
          id={`${id}-${field}`}
          value={value[field]}
          onChange={(e) => set({ [field]: e.target.value })}
          inputMode={opts.inputMode}
          autoComplete={opts.autoComplete ?? "off"}
          spellCheck={false}
          aria-required
          aria-invalid={err ? true : undefined}
          aria-describedby={err ? `${id}-${field}-error` : undefined}
        />
        {err ? <FieldError id={`${id}-${field}-error`}>{err}</FieldError> : null}
      </div>
    );
  };

  const passwordError = message("password");
  const caError = message("caPem");

  return (
    <div className="flex flex-col gap-4">
      {!kindLocked ? (
        <fieldset className="flex flex-col gap-2">
          <legend className="mb-1 text-sm font-medium">{t("kindLegend")}</legend>
          {(["connection", "upload"] as const).map((k) => (
            <label key={k} className="flex items-start gap-2 text-sm">
              <input
                type="radio"
                name={`${id}-kind`}
                className="mt-1"
                checked={value.kind === k}
                onChange={() => set({ kind: k })}
              />
              <span className="flex flex-col">
                <span className="font-medium">{t(`kind.${k}`)}</span>
                <span className="text-xs text-muted">{t(`kindHint.${k}`)}</span>
              </span>
            </label>
          ))}
        </fieldset>
      ) : null}

      {value.kind === "connection" ? (
        <>
          <Callout variant="info">{t("readOnlyAdvice")}</Callout>
          <div className="grid gap-4 sm:grid-cols-[1fr_8rem]">
            {text("host")}
            {text("port", { inputMode: "numeric" })}
          </div>
          <div className="grid gap-4 sm:grid-cols-2">
            {text("database")}
            {text("username", { autoComplete: "off" })}
          </div>
          <div className="flex max-w-md flex-col gap-1.5">
            <Label htmlFor={`${id}-password`} required={!passwordStored}>
              {t("fields.password")}
            </Label>
            <Input
              id={`${id}-password`}
              type="password"
              value={value.password}
              onChange={(e) => set({ password: e.target.value })}
              autoComplete="new-password"
              spellCheck={false}
              aria-required={!passwordStored || undefined}
              aria-invalid={passwordError ? true : undefined}
              aria-describedby={`${id}-password-hint${passwordError ? ` ${id}-password-error` : ""}`}
            />
            <p id={`${id}-password-hint`} className="text-xs text-muted">
              {passwordStored ? t("passwordStoredHint") : t("passwordHint")}
            </p>
            {passwordError ? <FieldError id={`${id}-password-error`}>{passwordError}</FieldError> : null}
          </div>
          <div className="flex max-w-md flex-col gap-1.5">
            <Label htmlFor={`${id}-tls`}>{t("fields.tls")}</Label>
            <Select
              id={`${id}-tls`}
              value={value.tls}
              onValueChange={(v) => set({ tls: v })}
              options={IMPORT_TLS_MODES.map((m) => ({ value: m, label: t(`tls.${m}`) }))}
              aria-describedby={`${id}-tls-hint`}
            />
            <p id={`${id}-tls-hint`} className="text-xs text-muted">
              {t(`tlsHint.${value.tls}`)}
            </p>
          </div>
          <div className="flex flex-col gap-1.5">
            <Label htmlFor={`${id}-ca`}>{t("fields.caPem")}</Label>
            <Textarea
              id={`${id}-ca`}
              rows={4}
              className="font-mono text-xs"
              value={value.caPem}
              onChange={(e) => set({ caPem: e.target.value })}
              spellCheck={false}
              placeholder="-----BEGIN CERTIFICATE-----"
              aria-invalid={caError ? true : undefined}
              aria-describedby={`${id}-ca-hint${caError ? ` ${id}-ca-error` : ""}`}
            />
            <p id={`${id}-ca-hint`} className="text-xs text-muted">
              {t("caHint")}
            </p>
            {caError ? <FieldError id={`${id}-ca-error`}>{caError}</FieldError> : null}
          </div>
        </>
      ) : (
        <div className="flex flex-col gap-1.5">
          <Label htmlFor={`${id}-file`} required={needFile}>
            {t("fields.file")}
          </Label>
          <input
            id={`${id}-file`}
            type="file"
            className="text-sm file:me-3 file:rounded-md file:border file:border-border-strong file:bg-surface file:px-3 file:py-1.5 file:text-sm file:font-medium"
            onChange={(e) => set({ file: e.target.files?.[0] ?? null })}
            aria-invalid={fileProblem ? true : undefined}
            aria-describedby={`${id}-file-hint${fileProblem ? ` ${id}-file-error` : ""}`}
          />
          <p id={`${id}-file-hint`} className="text-xs text-muted">
            {maxUploadBytes ? t("fileHint", { max: bytes(maxUploadBytes) }) : t("fileHintNoLimit")}
          </p>
          {value.file ? (
            <p className="text-xs">{t("fileChosen", { name: value.file.name, size: bytes(value.file.size) })}</p>
          ) : null}
          {fileProblem ? (
            <FieldError id={`${id}-file-error`}>
              {fileProblem === "too_large"
                ? t("errors.fileTooLarge", { max: bytes(maxUploadBytes) })
                : fileProblem === "empty"
                  ? t("errors.fileEmpty")
                  : t("errors.fileRequired")}
            </FieldError>
          ) : null}
        </div>
      )}
    </div>
  );
}

/* ---------- options ---------- */

export interface OptionsDraft {
  locale: "tr" | "en" | "az";
  passwords: "keep" | "invite";
  migrationDate: string;
  maintenance: boolean;
  importSmtp: boolean;
}

export const DEFAULT_OPTIONS: OptionsDraft = {
  locale: "tr",
  passwords: "keep",
  migrationDate: "",
  maintenance: true,
  importSmtp: true,
};

export function OptionsFields({ value, onChange }: { value: OptionsDraft; onChange: (next: OptionsDraft) => void }) {
  const t = useTranslations("system.import.options");
  const id = useId();
  const set = (patch: Partial<OptionsDraft>) => onChange({ ...value, ...patch });
  return (
    <div className="flex flex-col gap-4">
      <div className="flex max-w-md flex-col gap-1.5">
        <Label htmlFor={`${id}-locale`}>{t("locale")}</Label>
        <Select
          id={`${id}-locale`}
          value={value.locale}
          onValueChange={(v) => set({ locale: v })}
          options={(["tr", "en", "az"] as const).map((l) => ({ value: l, label: t(`locales.${l}`) }))}
          aria-describedby={`${id}-locale-hint`}
        />
        <p id={`${id}-locale-hint`} className="text-xs text-muted">
          {t("localeHint")}
        </p>
      </div>

      <fieldset className="flex flex-col gap-2">
        <legend className="mb-1 text-sm font-medium">{t("passwordsLegend")}</legend>
        {(["keep", "invite"] as const).map((p) => (
          <label key={p} className="flex items-start gap-2 text-sm">
            <input type="radio" name={`${id}-passwords`} className="mt-1" checked={value.passwords === p} onChange={() => set({ passwords: p })} />
            <span className="flex flex-col">
              <span className="font-medium">{t(`passwords.${p}`)}</span>
              <span className="text-xs text-muted">{t(`passwordsHint.${p}`)}</span>
            </span>
          </label>
        ))}
        <Callout variant="info">{t("passwordsNote")}</Callout>
      </fieldset>

      <div className="flex max-w-xs flex-col gap-1.5">
        <Label htmlFor={`${id}-date`}>{t("migrationDate")}</Label>
        <Input
          id={`${id}-date`}
          type="date"
          value={value.migrationDate}
          onChange={(e) => set({ migrationDate: e.target.value })}
          aria-describedby={`${id}-date-hint`}
        />
        <p id={`${id}-date-hint`} className="text-xs text-muted">
          {t("migrationDateHint")}
        </p>
      </div>

      <div className="flex items-start gap-3">
        <Switch id={`${id}-maint`} checked={value.maintenance} onCheckedChange={(v) => set({ maintenance: v })} aria-describedby={`${id}-maint-hint`} />
        <div className="flex flex-col gap-0.5">
          <Label htmlFor={`${id}-maint`}>{t("maintenance")}</Label>
          <p id={`${id}-maint-hint`} className="text-xs text-muted">
            {t("maintenanceHint")}
          </p>
        </div>
      </div>

      <div className="flex items-start gap-3">
        <Switch id={`${id}-smtp`} checked={value.importSmtp} onCheckedChange={(v) => set({ importSmtp: v })} aria-describedby={`${id}-smtp-hint`} />
        <div className="flex flex-col gap-0.5">
          <Label htmlFor={`${id}-smtp`}>{t("importSmtp")}</Label>
          <p id={`${id}-smtp-hint`} className="text-xs text-muted">
            {t("importSmtpHint")}
          </p>
        </div>
      </div>
    </div>
  );
}

function OptionsSummary({ session }: { session: ImportSession }) {
  const t = useTranslations("system.import.options");
  const tc = useTranslations("system.common");
  const o = session.options;
  return (
    <Rows
      rows={[
        [t("locale"), t(`locales.${o.locale}`)],
        [t("passwordsLegend"), t(`passwords.${o.passwords}`)],
        [t("migrationDate"), o.migrationDate ?? t("migrationDateDefault")],
        [t("maintenance"), o.maintenance ? tc("yes") : tc("no")],
        [t("importSmtp"), o.importSmtp ? tc("yes") : tc("no")],
      ]}
    />
  );
}

/* ---------- new session ---------- */

export function NewSessionCard({ data }: { data: ImportOverview }) {
  const t = useTranslations("system.import.create");
  const refresh = useImportRefresh();
  const [source, setSource] = useState<SourceDraft>(EMPTY_SOURCE);
  const [options, setOptions] = useState<OptionsDraft>(DEFAULT_OPTIONS);
  const [reason, setReason] = useState("");
  const [touched, setTouched] = useState(false);
  const [pending, setPending] = useState(false);
  const [progress, setProgress] = useState<number | null>(null);
  const [error, setError] = useState<unknown>(null);
  const max = data.maxUploadBytes ?? null;

  const submit = async () => {
    setTouched(true);
    if (!draftValid(source, false, max, true) || reasonProblem(reason, "optional")) return;
    setPending(true);
    setError(null);
    try {
      const session = await importApi.create({
        source: sourceInput(source),
        options: {
          locale: options.locale,
          passwords: options.passwords,
          ...(options.migrationDate ? { migrationDate: options.migrationDate } : {}),
          maintenance: options.maintenance,
          importSmtp: options.importSmtp,
        },
        ...(reason.trim() ? { reason: reason.trim() } : {}),
      });
      if (source.kind === "upload" && source.file) {
        setProgress(0);
        await importApi.upload(session.id, source.file, (sent, totalBytes) => setProgress(totalBytes > 0 ? sent / totalBytes : 0));
      }
      setSource(EMPTY_SOURCE);
      setReason("");
      setTouched(false);
      await refresh();
    } catch (e) {
      setError(e);
      // the session may exist already (e.g. the upload failed): show it
      await refresh();
    } finally {
      // the source password never stays in the browser
      setSource((s) => ({ ...s, password: "" }));
      setPending(false);
      setProgress(null);
    }
  };

  return (
    <Card>
      <CardHeader>
        <CardTitle className="flex items-center gap-2">
          <DatabaseZap className="size-5 text-accent" aria-hidden="true" />
          {t("title")}
        </CardTitle>
        <CardDescription>{t("description")}</CardDescription>
      </CardHeader>
      <CardContent>
        {!data.agentConfigured ? (
          <p className="text-sm text-muted">{t("needsAgent")}</p>
        ) : (
          <form
            className="flex flex-col gap-6"
            onSubmit={(e) => {
              e.preventDefault();
              void submit();
            }}
          >
            <section className="flex flex-col gap-3">
              <h3 className="font-semibold">{t("sourceTitle")}</h3>
              <SourceFields value={source} onChange={setSource} showErrors={touched} passwordStored={false} maxUploadBytes={max} />
            </section>
            <section className="flex flex-col gap-3">
              <h3 className="font-semibold">{t("optionsTitle")}</h3>
              <OptionsFields value={options} onChange={setOptions} />
            </section>
            <ReasonField value={reason} onChange={setReason} mode="optional" showError={touched} />
            {progress !== null ? <UploadProgress value={progress} /> : null}
            {error ? <ActionError error={error} /> : null}
            <div>
              <Button type="submit" loading={pending}>
                {t("submit")}
              </Button>
            </div>
          </form>
        )}
      </CardContent>
    </Card>
  );
}

function UploadProgress({ value }: { value: number }) {
  const t = useTranslations("system.import.source");
  const pct = Math.round(Math.min(Math.max(value, 0), 1) * 100);
  return (
    <div className="flex flex-col gap-1" role="status">
      <div
        role="progressbar"
        aria-label={t("uploading")}
        aria-valuemin={0}
        aria-valuemax={100}
        aria-valuenow={pct}
        className="h-2 w-full overflow-hidden rounded-full bg-surface-2"
      >
        <div className="h-full rounded-full bg-accent" style={{ width: `${Math.max(pct, 2)}%` }} />
      </div>
      <p className="text-xs text-muted">{t("uploadProgress", { percent: pct })}</p>
    </div>
  );
}

/* ---------- source step of an open session ---------- */

const EDITABLE = ["DRAFT", "SNAPSHOT_READY", "PLANNED"];

export function SourceStep({ data, session, onContinue }: { data: ImportOverview; session: ImportSession; onContinue: () => void }) {
  const t = useTranslations("system.import.source");
  const bytes = useBytes();
  const busy = [session.test, session.snapshot, session.plan, session.migrate].some((j) => jobActive(j?.state));
  const editable = EDITABLE.includes(session.state);
  const s = session.source;
  const [editing, setEditing] = useState(false);
  const [action, setAction] = useState<"test" | "snapshot" | null>(null);
  const refresh = useImportRefresh();
  const snapshotOk = session.snapshot?.state === "SUCCEEDED";

  return (
    <div className="flex flex-col gap-6">
      <Card>
        <CardHeader>
          <CardTitle className="flex items-center gap-2">
            <DatabaseZap className="size-5 text-accent" aria-hidden="true" />
            {t("title")}
          </CardTitle>
          <CardDescription>{t("description")}</CardDescription>
        </CardHeader>
        <CardContent className="flex flex-col gap-4 text-sm">
          {s?.kind === "upload" ? (
            <Rows
              rows={[
                [t("kindLabel"), t("kind.upload")],
                [t("fields.file"), s.upload?.name ?? t("noFileYet")],
                [t("size"), s.upload ? bytes(s.upload.size) : "–"],
                [t("format"), s.upload?.format ?? "–"],
              ]}
            />
          ) : s ? (
            <Rows
              rows={[
                [t("kindLabel"), t("kind.connection")],
                [t("address"), <span key="a" className="font-mono text-xs">{`${s.host ?? "–"}:${s.port ?? "–"}/${s.database ?? "–"}`}</span>],
                [t("fields.username"), <span key="u" className="font-mono text-xs">{s.username ?? "–"}</span>],
                [t("fields.tls"), s.tls ? t(`tls.${s.tls}`) : "–"],
                [t("fields.caPem"), s.hasCa ? t("caStored") : t("caNone")],
                [t("fields.password"), session.passwordStored ? t("passwordStored") : t("passwordMissing")],
              ]}
            />
          ) : null}
          {editable && !busy && !editing ? (
            <div className="flex flex-wrap gap-2">
              <Button size="sm" variant="secondary" onClick={() => setEditing(true)}>
                {s?.kind === "upload" ? t("replaceFile") : t("edit")}
              </Button>
            </div>
          ) : null}
          {editing ? (
            <EditSource
              data={data}
              session={session}
              onDone={async () => {
                setEditing(false);
                await refresh();
              }}
              onCancel={() => setEditing(false)}
            />
          ) : null}
          {snapshotOk && editable ? <p className="text-xs text-muted">{t("resnapshotNote")}</p> : null}
        </CardContent>
      </Card>

      <Card>
        <CardHeader>
          <CardTitle className="flex items-center gap-2">
            <Settings2 className="size-5 text-accent" aria-hidden="true" />
            {t("optionsTitle")}
          </CardTitle>
          <CardDescription>{t("optionsDescription")}</CardDescription>
        </CardHeader>
        <CardContent className="text-sm">
          <OptionsSummary session={session} />
        </CardContent>
      </Card>

      <Card>
        <CardHeader>
          <CardTitle className="flex items-center gap-2">
            <PlugZap className="size-5 text-accent" aria-hidden="true" />
            {t("checksTitle")}
          </CardTitle>
          <CardDescription>{t("checksDescription")}</CardDescription>
        </CardHeader>
        <CardContent className="flex flex-col gap-4 text-sm">
          <div className="flex flex-wrap gap-2">
            {s?.kind !== "upload" ? (
              <Button variant="secondary" disabled={busy || !editable || !data.agentConfigured} onClick={() => setAction("test")}>
                <PlugZap aria-hidden="true" />
                {t("test")}
              </Button>
            ) : null}
            <Button
              disabled={busy || !editable || !data.agentConfigured || (s?.kind === "upload" && !s.upload)}
              onClick={() => setAction("snapshot")}
            >
              <Camera aria-hidden="true" />
              {snapshotOk ? t("resnapshot") : t("snapshot")}
            </Button>
          </div>
          {busy ? <p className="text-xs text-muted">{t("busy")}</p> : null}
          {session.test ? <CheckResult job={session.test} label={t("testJob")} /> : null}
          {session.snapshot ? <CheckResult job={session.snapshot} label={t("snapshotJob")} /> : null}
          {snapshotOk ? (
            <div>
              <Button onClick={onContinue}>{t("continue")}</Button>
            </div>
          ) : null}
        </CardContent>
      </Card>

      {snapshotOk ? <SettingsCard session={session} /> : null}

      <ActionDialog
        open={action !== null}
        onOpenChange={(o) => {
          if (!o) setAction(null);
        }}
        title={action === "test" ? t("testTitle") : t("snapshotTitle")}
        description={action === "test" ? t("testDescription") : t("snapshotDescription")}
        reason="optional"
        confirmLabel={action === "test" ? t("test") : t("snapshot")}
        renderError={(e) => <ActionError error={e} />}
        onConfirm={async (reason) => {
          if (action === "test") await importApi.test(session.id, reason);
          else await importApi.snapshot(session.id, reason);
          await refresh();
        }}
      />
    </div>
  );
}

function EditSource({
  data,
  session,
  onDone,
  onCancel,
}: {
  data: ImportOverview;
  session: ImportSession;
  onDone: () => Promise<void>;
  onCancel: () => void;
}) {
  const t = useTranslations("system.import.source");
  const tu = useTranslations("common");
  const [draft, setDraft] = useState<SourceDraft>(() => draftOf(session));
  const [touched, setTouched] = useState(false);
  const [pending, setPending] = useState(false);
  const [progress, setProgress] = useState<number | null>(null);
  const [error, setError] = useState<unknown>(null);
  const max = data.maxUploadBytes ?? null;

  const submit = async () => {
    setTouched(true);
    if (!draftValid(draft, session.passwordStored, max, true)) return;
    setPending(true);
    setError(null);
    try {
      // a connection is saved with PUT source; switching to an upload first records the kind, then sends the file
      if (draft.kind === "connection" || session.source?.kind !== "upload") {
        await importApi.updateSource(session.id, sourceInput(draft));
      }
      if (draft.kind === "upload" && draft.file) {
        setProgress(0);
        await importApi.upload(session.id, draft.file, (sent, totalBytes) => setProgress(totalBytes > 0 ? sent / totalBytes : 0));
      }
      await onDone();
    } catch (e) {
      setError(e);
    } finally {
      setDraft((d) => ({ ...d, password: "" }));
      setPending(false);
      setProgress(null);
    }
  };

  return (
    <form
      className="flex flex-col gap-4 rounded-md border border-border p-4"
      onSubmit={(e) => {
        e.preventDefault();
        void submit();
      }}
    >
      <SourceFields
        value={draft}
        onChange={setDraft}
        showErrors={touched}
        passwordStored={session.passwordStored}
        maxUploadBytes={max}
      />
      {progress !== null ? <UploadProgress value={progress} /> : null}
      {error ? <ActionError error={error} /> : null}
      <div className="flex flex-wrap gap-2">
        <Button type="submit" loading={pending}>
          {draft.kind === "upload" ? (
            <>
              <FileUp aria-hidden="true" />
              {t("uploadSubmit")}
            </>
          ) : (
            t("save")
          )}
        </Button>
        <Button type="button" variant="ghost" disabled={pending} onClick={onCancel}>
          {tu("cancel")}
        </Button>
      </div>
    </form>
  );
}

/* ---------- check / snapshot result ---------- */

const SCHEMA_TONE: Record<string, "success" | "warning" | "danger"> = {
  supported: "success",
  older: "warning",
  newer: "warning",
  unknown: "warning",
  not_rdlsis: "danger",
};
const SCHEMA_STATUSES = ["supported", "older", "newer", "unknown", "not_rdlsis"] as const;
const CHECK_WARNINGS = ["role_has_write_privileges", "schema_newer", "schema_older", "schema_unknown", "role_superuser", "write_not_rejected"] as const;

export function CheckResult({ job, label }: { job: ImportJob; label: string }) {
  const t = useTranslations("system.import.check");
  const tc = useTranslations("system.common");
  const bytes = useBytes();
  const count = useCount();
  const instant = useInstant();
  const r = job.result;
  const status = r?.schema?.status ?? null;
  const counts = Object.entries(r?.counts ?? {});
  const warning = (w: string) => ((CHECK_WARNINGS as readonly string[]).includes(w) ? t(`warnings.${w as (typeof CHECK_WARNINGS)[number]}`) : w);

  return (
    <div className="flex flex-col gap-3">
      <ImportJobLine job={job} label={label} />
      {r && (r.server || r.schema || r.role || r.snapshot) ? (
        <div className="flex flex-col gap-3 rounded-md border border-border p-3">
          <Rows
            rows={[
              ...(r.server ? ([[t("server"), r.server]] as [string, ReactNode][]) : []),
              [t("readOnly"), <YesNo key="ro" value={r.readOnly} />],
              [t("writeRejected"), <YesNo key="wr" value={r.writeRejected} />],
              [
                t("schema"),
                status ? (
                  <span key="s" className="flex flex-wrap items-center gap-2">
                    <span
                      className={
                        SCHEMA_TONE[status] === "success" ? "font-medium text-success" : SCHEMA_TONE[status] === "danger" ? "font-medium text-danger" : "font-medium text-warning"
                      }
                    >
                      {(SCHEMA_STATUSES as readonly string[]).includes(status) ? t(`schemaStatus.${status as (typeof SCHEMA_STATUSES)[number]}`) : status}
                    </span>
                    <span className="text-xs text-muted">{t("schemaVersions", { max: r.schema?.max ?? "–", supported: r.schema?.supported ?? "–" })}</span>
                  </span>
                ) : (
                  "–"
                ),
              ],
              [
                t("role"),
                r.role ? (
                  <span key="r" className="flex flex-wrap items-center gap-2">
                    <span className="font-mono text-xs">{r.role.name ?? "–"}</span>
                    {r.role.superuser ? <span className="text-xs font-medium text-danger">{t("superuser")}</span> : null}
                    {r.role.writePrivileges ? <span className="text-xs font-medium text-warning">{t("writePrivileges")}</span> : null}
                  </span>
                ) : (
                  "–"
                ),
              ],
              [
                t("smtp"),
                r.smtp ? (
                  r.smtp.present ? (
                    <span key="m" className="flex items-center gap-1.5">
                      <Mail className="size-4 text-accent" aria-hidden="true" />
                      {t("smtpFound", { host: r.smtp.host ?? "–", port: r.smtp.port ?? "–" })}
                    </span>
                  ) : (
                    t("smtpNone")
                  )
                ) : (
                  "–"
                ),
              ],
              ...(r.snapshot
                ? ([
                    [t("snapshotSize"), bytes(r.snapshot.bytes)],
                    [t("snapshotAt"), r.snapshot.createdAt ? instant(r.snapshot.createdAt) : "–"],
                    [t("fingerprint"), <span key="f" className="font-mono text-xs break-all">{r.snapshot.fingerprint ?? "–"}</span>],
                    [t("sha256"), <span key="h" className="font-mono text-xs break-all">{r.snapshot.sha256 ?? "–"}</span>],
                  ] as [string, ReactNode][])
                : []),
            ]}
          />
          {r.readOnly === false || r.writeRejected === false ? <Callout variant="warning">{t("notReadOnly")}</Callout> : null}
          {(r.warnings ?? []).length > 0 ? (
            <Callout variant="warning" title={t("warningsTitle")}>
              <ul className="flex list-disc flex-col gap-1 ps-5">
                {(r.warnings ?? []).map((w) => (
                  <li key={w}>{warning(w)}</li>
                ))}
              </ul>
            </Callout>
          ) : null}
          {counts.length > 0 ? (
            <details>
              <summary className="cursor-pointer text-sm font-medium">{t("countsTitle", { count: counts.length })}</summary>
              <table className="mt-2 w-full max-w-lg text-xs">
                <caption className="sr-only">{t("countsTitle", { count: counts.length })}</caption>
                <thead>
                  <tr className="text-start text-muted">
                    <th scope="col" className="py-1 text-start font-medium">
                      {t("table")}
                    </th>
                    <th scope="col" className="py-1 text-end font-medium">
                      {t("rows")}
                    </th>
                  </tr>
                </thead>
                <tbody>
                  {counts.map(([k, v]) => (
                    <tr key={k} className="border-t border-border">
                      <td className="py-1 font-mono">{k}</td>
                      <td className="py-1 text-end tabular-nums">{count(v)}</td>
                    </tr>
                  ))}
                </tbody>
              </table>
            </details>
          ) : null}
          {r.ok === false && !job.errorCode && !r.error ? <p className="text-xs text-danger">{tc("unknown")}</p> : null}
        </div>
      ) : null}
    </div>
  );
}

/* ---------- settings import (SMTP from rdl-sis, MAW) ---------- */

export function SettingsCard({ session }: { session: ImportSession }) {
  const t = useTranslations("system.import.settings");
  const instant = useInstant();
  const id = useId();
  const refresh = useImportRefresh();
  const smtp = session.snapshot?.result?.smtp ?? null;
  const [applySmtp, setApplySmtp] = useState(!!smtp?.present && session.options.importSmtp);
  const [smtpFrom, setSmtpFrom] = useState("");
  const [mawUrl, setMawUrl] = useState("");
  const [mawKey, setMawKey] = useState("");
  const [reason, setReason] = useState("");
  const [touched, setTouched] = useState(false);
  const [pending, setPending] = useState(false);
  const [error, setError] = useState<unknown>(null);
  const [done, setDone] = useState(false);
  const maw = mawUrl.trim() !== "" || mawKey !== "";
  const mawProblem = maw && (mawUrl.trim() === "" || mawKey === "" || !/^https:\/\/\S+$/i.test(mawUrl.trim()));
  const nothing = !applySmtp && !maw;
  // rdl-sis kept no sender address; its SMTP user name is often not one (empty = rdl-sis user name or current sender)
  const fromProblem = applySmtp && smtpFrom.trim() !== "" && !/^[^\s@]+@[^\s@]+$/.test(smtpFrom.trim().replace(/^.*<([^>]+)>$/, "$1"));

  const submit = async () => {
    setTouched(true);
    if (nothing || mawProblem || fromProblem || reasonProblem(reason, "required")) return;
    setPending(true);
    setError(null);
    setDone(false);
    try {
      await importApi.applySettings(session.id, {
        smtp: applySmtp,
        ...(applySmtp && smtpFrom.trim() !== "" ? { smtpFrom: smtpFrom.trim() } : {}),
        ...(maw ? { maw: { baseUrl: mawUrl.trim(), apiKey: mawKey } } : {}),
        reason: reason.trim(),
      });
      setReason("");
      setMawUrl("");
      setTouched(false);
      setDone(true);
      await refresh();
    } catch (e) {
      setError(e);
    } finally {
      // the MAW key is write-only: never kept in the browser
      setMawKey("");
      setPending(false);
    }
  };

  return (
    <Card>
      <CardHeader>
        <CardTitle className="flex items-center gap-2">
          <KeyRound className="size-5 text-accent" aria-hidden="true" />
          {t("title")}
        </CardTitle>
        <CardDescription>{t("description")}</CardDescription>
      </CardHeader>
      <CardContent>
        <form
          className="flex flex-col gap-4 text-sm"
          onSubmit={(e) => {
            e.preventDefault();
            void submit();
          }}
        >
          {session.settingsApplied?.smtpAt || session.settingsApplied?.mawAt ? (
            <Rows
              rows={[
                ...(session.settingsApplied.smtpAt ? ([[t("smtpAppliedAt"), instant(session.settingsApplied.smtpAt)]] as [string, ReactNode][]) : []),
                ...(session.settingsApplied.mawAt ? ([[t("mawAppliedAt"), instant(session.settingsApplied.mawAt)]] as [string, ReactNode][]) : []),
              ]}
            />
          ) : null}
          <div className="flex items-start gap-3">
            <Switch
              id={`${id}-smtp`}
              checked={applySmtp}
              disabled={!smtp?.present}
              onCheckedChange={setApplySmtp}
              aria-describedby={`${id}-smtp-hint`}
            />
            <div className="flex flex-col gap-0.5">
              <Label htmlFor={`${id}-smtp`}>{t("smtp")}</Label>
              <p id={`${id}-smtp-hint`} className="text-xs text-muted">
                {smtp?.present ? t("smtpHint", { host: smtp.host ?? "–" }) : t("smtpMissing")}
              </p>
            </div>
          </div>
          {applySmtp ? (
            <div className="flex max-w-md flex-col gap-1.5">
              <Label htmlFor={`${id}-smtp-from`}>{t("smtpFrom")}</Label>
              <Input
                id={`${id}-smtp-from`}
                type="text"
                value={smtpFrom}
                onChange={(e) => setSmtpFrom(e.target.value)}
                autoComplete="off"
                spellCheck={false}
                aria-invalid={touched && fromProblem ? true : undefined}
                aria-describedby={`${id}-smtp-from-hint`}
              />
              <p id={`${id}-smtp-from-hint`} className="text-xs text-muted">
                {t("smtpFromHint")}
              </p>
              {touched && fromProblem ? <p className="text-xs font-medium text-danger">{t("smtpFromInvalid")}</p> : null}
            </div>
          ) : null}
          <fieldset className="flex flex-col gap-3">
            <legend className="mb-1 font-medium">{t("mawLegend")}</legend>
            <p className="text-xs text-muted">{t("mawHint")}</p>
            <div className="flex max-w-md flex-col gap-1.5">
              <Label htmlFor={`${id}-maw-url`}>{t("mawUrl")}</Label>
              <Input
                id={`${id}-maw-url`}
                type="url"
                value={mawUrl}
                onChange={(e) => setMawUrl(e.target.value)}
                autoComplete="off"
                spellCheck={false}
                placeholder="https://"
                aria-invalid={touched && mawProblem ? true : undefined}
              />
            </div>
            <div className="flex max-w-md flex-col gap-1.5">
              <Label htmlFor={`${id}-maw-key`}>{t("mawKey")}</Label>
              <Input
                id={`${id}-maw-key`}
                type="password"
                value={mawKey}
                onChange={(e) => setMawKey(e.target.value)}
                autoComplete="new-password"
                spellCheck={false}
                aria-invalid={touched && mawProblem ? true : undefined}
                aria-describedby={`${id}-maw-key-hint`}
              />
              <p id={`${id}-maw-key-hint`} className="text-xs text-muted">
                {t("mawKeyHint")}
              </p>
            </div>
            {touched && mawProblem ? <p className="text-xs font-medium text-danger">{t("mawInvalid")}</p> : null}
          </fieldset>
          <ReasonField value={reason} onChange={setReason} mode="required" showError={touched} />
          {touched && nothing ? <p className="text-xs font-medium text-danger">{t("nothing")}</p> : null}
          {error ? <ActionError error={error} /> : null}
          {done ? (
            <Callout variant="success" role="status">
              {t("applied")}
            </Callout>
          ) : null}
          <div>
            <Button type="submit" variant="secondary" loading={pending}>
              {t("submit")}
            </Button>
          </div>
        </form>
      </CardContent>
    </Card>
  );
}
