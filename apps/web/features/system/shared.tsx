"use client";

import {
  AlertTriangle,
  Ban,
  CheckCircle2,
  CircleDashed,
  CircleHelp,
  Clock,
  Loader2,
  PlugZap,
  Undo2,
  XCircle,
  type LucideIcon,
} from "lucide-react";
import { useQuery } from "@tanstack/react-query";
import { useFormatter, useTranslations } from "next-intl";
import { useCallback, useEffect, useId, useState, type ReactNode } from "react";
import { Badge, type BadgeProps } from "@/components/ui/badge";
import { Button } from "@/components/ui/button";
import { Callout } from "@/components/ui/callout";
import { DialogContent, Dialog, DialogFooter } from "@/components/ui/dialog";
import { Textarea } from "@/components/ui/input";
import { Label } from "@/components/ui/label";
import { Link } from "@/i18n/navigation";
import { opsApi } from "@/lib/api/endpoints";
import { isApiError } from "@/lib/api/errors";
import type { OpsBase, OpsJob } from "@/lib/api/system-types";
import { OPS_OPERATIONS } from "@/lib/api/system-types";
import { useProblemMessage } from "@/lib/use-messages";
import { cn } from "@/lib/utils";

export const OPS_KEY = ["admin", "ops"] as const;
export const REASON_MIN = 5;
export const REASON_MAX = 1000;
/** Recovery point objective (kurulum-yonetimi §7, BackupFilesView.RPO_TARGET). */
export const RPO_SECONDS = 15 * 60;

/* ---------- labels ---------- */

const OPERATION_KEYS = new Set<string>(OPS_OPERATIONS);

/** "backup.run" → "Yedek alma"; unknown operations keep their code. */
export function useOperationLabel(): (type: string | null | undefined) => string {
  const t = useTranslations("system.operations");
  return useCallback(
    (type) => {
      if (!type) return "";
      return OPERATION_KEYS.has(type) ? t(type.replaceAll(".", "_") as Parameters<typeof t>[0]) : type;
    },
    [t],
  );
}

const STEP_NAMES = ["preflight", "backup", "manifest", "archive", "record", "restart", "health", "switch", "collect", "package"];

export function useStepLabel(): (name: string) => string {
  const t = useTranslations("system.steps");
  return useCallback((name) => (STEP_NAMES.includes(name) ? t(name as Parameters<typeof t>[0]) : name), [t]);
}

/** Human duration ("3 sa 12 dk") from seconds. */
export function useDuration(): (seconds: number | null | undefined) => string {
  const t = useTranslations("system.common");
  return useCallback(
    (seconds) => {
      if (seconds === null || seconds === undefined || !Number.isFinite(seconds)) return t("unknown");
      const s = Math.max(0, Math.round(seconds));
      if (s < 60) return t("durationSeconds", { s });
      const m = Math.floor(s / 60);
      if (m < 60) return t("durationMinutes", { m });
      const h = Math.floor(m / 60);
      if (h < 48) return t("durationHours", { h, m: m % 60 });
      return t("durationDays", { d: Math.floor(h / 24), h: h % 24 });
    },
    [t],
  );
}

/** Byte counts in the largest sensible unit (locale-aware). */
export function useBytes(): (bytes: number | null | undefined) => string {
  const format = useFormatter();
  return useCallback(
    (bytes) => {
      if (bytes === null || bytes === undefined || !Number.isFinite(bytes)) return "–";
      const units = ["byte", "kilobyte", "megabyte", "gigabyte", "terabyte"] as const;
      let value = bytes;
      let i = 0;
      while (value >= 1024 && i < units.length - 1) {
        value /= 1024;
        i++;
      }
      return format.number(value, { style: "unit", unit: units[i], unitDisplay: "short", maximumFractionDigits: i === 0 ? 0 : 1 });
    },
    [format],
  );
}

/** Plan phase of an operation (capabilities), for "not_implemented" explanations of job records. */
export function useOperationPhase(): (type: string | null | undefined) => string | null {
  const caps = useQuery({ queryKey: [...OPS_KEY, "capabilities"], queryFn: opsApi.capabilities, staleTime: 5 * 60_000 });
  return useCallback(
    (type) => caps.data?.operations.find((o) => o.type === type && !o.implemented)?.phase ?? null,
    [caps.data],
  );
}

/** Seconds between two instants (or until now); null when the start is unknown. */
export function secondsBetween(from: string | null | undefined, to?: string | null): number | null {
  if (!from) return null;
  const a = Date.parse(from);
  const b = to ? Date.parse(to) : Date.now();
  return Number.isNaN(a) || Number.isNaN(b) ? null : Math.max(0, (b - a) / 1000);
}

/** Re-renders every `ms` milliseconds (countdowns, ages). */
export function useNow(ms = 30_000): number {
  const [now, setNow] = useState(() => Date.now());
  useEffect(() => {
    const id = setInterval(() => setNow(Date.now()), ms);
    return () => clearInterval(id);
  }, [ms]);
  return now;
}

/* ---------- state badges (text + icon, never colour alone) ---------- */

const JOB_STATE_KEYS = [
  "QUEUED",
  "RUNNING",
  "SUCCEEDED",
  "FAILED",
  "CANCELLED",
  "ROLLED_BACK",
  "PENDING_APPROVAL",
  "REJECTED",
  "EXPIRED",
  "WITHDRAWN",
  "SUBMITTING",
  "SUBMIT_FAILED",
];

const STATE_STYLE: Record<string, { variant: BadgeProps["variant"]; icon: LucideIcon; spin?: boolean }> = {
  QUEUED: { variant: "neutral", icon: Clock },
  SUBMITTING: { variant: "neutral", icon: Loader2, spin: true },
  RUNNING: { variant: "accent", icon: Loader2, spin: true },
  SUCCEEDED: { variant: "success", icon: CheckCircle2 },
  FAILED: { variant: "danger", icon: XCircle },
  SUBMIT_FAILED: { variant: "danger", icon: XCircle },
  CANCELLED: { variant: "outline", icon: Ban },
  ROLLED_BACK: { variant: "warning", icon: Undo2 },
  PENDING_APPROVAL: { variant: "warning", icon: Clock },
  REJECTED: { variant: "outline", icon: Ban },
  EXPIRED: { variant: "outline", icon: Clock },
  WITHDRAWN: { variant: "outline", icon: Undo2 },
  PENDING: { variant: "neutral", icon: CircleDashed },
  SKIPPED: { variant: "outline", icon: CircleDashed },
};

export function JobStateBadge({ state, className }: { state: string; className?: string }) {
  const t = useTranslations("system.states");
  const style = STATE_STYLE[state] ?? { variant: "neutral" as const, icon: CircleHelp };
  const Icon = style.icon;
  return (
    <Badge variant={style.variant} className={className}>
      <Icon className={cn(style.spin && "motion-safe:animate-spin")} aria-hidden="true" />
      {JOB_STATE_KEYS.includes(state) ? t(state as Parameters<typeof t>[0]) : state}
    </Badge>
  );
}

const STEP_KEYS = ["PENDING", "RUNNING", "SUCCEEDED", "FAILED", "SKIPPED", "CANCELLED"];

export function StepStatusBadge({ status }: { status: string }) {
  const t = useTranslations("system.stepStatus");
  const style = STATE_STYLE[status] ?? { variant: "neutral" as const, icon: CircleHelp };
  const Icon = style.icon;
  return (
    <Badge variant={style.variant}>
      <Icon className={cn(style.spin && "motion-safe:animate-spin")} aria-hidden="true" />
      {STEP_KEYS.includes(status) ? t(status as Parameters<typeof t>[0]) : status}
    </Badge>
  );
}

const HEALTH_KEYS = [
  "healthy",
  "unhealthy",
  "starting",
  "none",
  "running",
  "exited",
  "restarting",
  "paused",
  "created",
  "dead",
  "removing",
  "missing",
  "reachable",
  "unreachable",
  "unknown",
];

const HEALTH_STYLE: Record<string, { variant: BadgeProps["variant"]; icon: LucideIcon }> = {
  healthy: { variant: "success", icon: CheckCircle2 },
  running: { variant: "success", icon: CheckCircle2 },
  reachable: { variant: "success", icon: CheckCircle2 },
  starting: { variant: "warning", icon: Loader2 },
  restarting: { variant: "warning", icon: Loader2 },
  created: { variant: "warning", icon: CircleDashed },
  paused: { variant: "warning", icon: CircleDashed },
  unhealthy: { variant: "danger", icon: AlertTriangle },
  exited: { variant: "danger", icon: XCircle },
  dead: { variant: "danger", icon: XCircle },
  missing: { variant: "danger", icon: XCircle },
  unreachable: { variant: "danger", icon: PlugZap },
  removing: { variant: "warning", icon: CircleDashed },
  none: { variant: "outline", icon: CircleDashed },
  unknown: { variant: "outline", icon: CircleHelp },
};

/** A container/component state (running, healthy, …) as text + icon. */
export function HealthBadge({ value }: { value: string | null | undefined }) {
  const t = useTranslations("system.health");
  const v = (value ?? "unknown").toLowerCase();
  const style = HEALTH_STYLE[v] ?? HEALTH_STYLE.unknown!;
  const Icon = style.icon;
  return (
    <Badge variant={style.variant}>
      <Icon aria-hidden="true" />
      {HEALTH_KEYS.includes(v) ? t(v as Parameters<typeof t>[0]) : v}
    </Badge>
  );
}

/* ---------- three-part error explanation (kurulum-yonetimi §1.2) ---------- */

export const EXPLAINED_CODES = [
  "agent_not_configured",
  "agent_unreachable",
  "agent_timeout",
  "agent_auth_failed",
  "agent_internal",
  "agent_bad_response",
  "agent_error",
  "docker_unavailable",
  "service_not_restartable",
  "reason_required",
  "reason_too_long",
  "message_too_long",
  "note_too_long",
  "invalid_backup_id",
  "invalid_params",
  "lock_held",
  "lock_not_stale",
  "lock_not_held",
  "job_terminal",
  "job_not_submitted",
  "not_implemented",
  "not_four_eyes_operation",
  "four_eyes_same_user",
  "approval_expired",
  "approval_not_pending",
  "approval_required",
  "mfa_required",
  "invalid_service",
  "invalid_identifier",
  "invalid_decision",
  "idempotency_conflict",
  "not_found",
  "forbidden",
  "too_many_requests",
  "network_error",
  "nonce_cache_full",
  "shutting_down",
  "submit_interrupted",
  "failed",
  "internal",
  "interrupted",
  "lock_broken",
  "rolled_back",
  "not_configured",
  "disk_full",
  "backup_invalid",
  "invalid_backup",
  "unknown_operation",
] as const;

export interface Explanation {
  code: string;
  title: string;
  what: string;
  did: string;
  todo: string;
}

/** Problem code (or ApiError) → what happened / what the system did / what you need to do. */
export function useExplain(): (source: unknown, extra?: { phase?: string | null; allowed?: string[] | null }) => Explanation {
  const t = useTranslations("system.errors");
  const tc = useTranslations("system.common");
  const problem = useProblemMessage();
  return useCallback(
    (source, extra) => {
      let code = typeof source === "string" ? source : "unknown";
      let phase = extra?.phase ?? null;
      let allowed = extra?.allowed ?? null;
      if (isApiError(source)) {
        code = source.rawCode;
        if (typeof source.body.phase === "string") phase = source.body.phase;
        if (Array.isArray(source.body.allowed)) allowed = source.body.allowed.map(String);
      }
      if ((EXPLAINED_CODES as readonly string[]).includes(code)) {
        type K = Parameters<typeof t>[0];
        const values = { phase: phase ?? tc("unknown"), allowed: (allowed ?? ["api", "web", "valkey", "caddy"]).join(", ") };
        return {
          code,
          title: t(`${code}.title` as K),
          what: t(`${code}.what` as K, values),
          did: t(`${code}.did` as K),
          todo: t(`${code}.todo` as K, values),
        };
      }
      return {
        code,
        title: t("generic.title"),
        what: t("generic.what", { message: isApiError(source) ? problem(source) : code }),
        did: t("generic.did"),
        todo: t("generic.todo"),
      };
    },
    [t, tc, problem],
  );
}

export interface ErrorExplanationProps {
  /** An ApiError, or a problem / job error code. */
  error: unknown;
  /** Redacted English detail (job errorDetail), shown under "Details". */
  detail?: string | null;
  phase?: string | null;
  variant?: "danger" | "warning" | "info";
  className?: string;
  /** Extra content inside the callout (e.g. the lock holder). */
  children?: ReactNode;
}

export function ErrorExplanation({ error, detail, phase, variant = "danger", className, children }: ErrorExplanationProps) {
  const t = useTranslations("system.common");
  const explain = useExplain();
  const e = explain(error, { phase });
  return (
    <Callout variant={variant} title={e.title} className={className}>
      <dl className="mt-1 flex flex-col gap-2 text-fg">
        <div>
          <dt className="font-medium">{t("whatHappened")}</dt>
          <dd className="text-muted">{e.what}</dd>
        </div>
        <div>
          <dt className="font-medium">{t("whatSystemDid")}</dt>
          <dd className="text-muted">{e.did}</dd>
        </div>
        <div>
          <dt className="font-medium">{t("whatToDo")}</dt>
          <dd className="text-muted">{e.todo}</dd>
        </div>
      </dl>
      {children}
      {detail ? (
        <details className="mt-2">
          <summary className="cursor-pointer text-sm font-medium text-fg">{t("details")}</summary>
          <p className="mt-1 text-xs text-muted">{t("technicalDetail")}</p>
          <pre
            tabIndex={0}
            className="mt-1 max-h-48 overflow-auto rounded border border-border bg-surface px-2 py-1 font-mono text-xs whitespace-pre-wrap break-all text-fg"
          >
            {detail}
          </pre>
        </details>
      ) : null}
      <p className="mt-2 font-mono text-xs text-muted">{t("errorCode", { code: e.code })}</p>
    </Callout>
  );
}

/** "Host agent not connected": what it means and where to look; never a broken page. */
export function AgentNotConnected({ problem, className }: { problem?: string | null; className?: string }) {
  const t = useTranslations("system.agent");
  const tc = useTranslations("system.common");
  const known = problem === "base_url_missing" || problem === "key_missing" || problem === "key_invalid";
  return (
    <Callout variant="info" title={t("notConfiguredTitle")} className={className}>
      <dl className="mt-1 flex flex-col gap-2 text-fg">
        <div>
          <dt className="font-medium">{tc("whatHappened")}</dt>
          <dd className="text-muted">{t("notConfiguredWhat")}</dd>
        </div>
        <div>
          <dt className="font-medium">{tc("whatSystemDid")}</dt>
          <dd className="text-muted">{t("notConfiguredDid")}</dd>
        </div>
        <div>
          <dt className="font-medium">{tc("whatToDo")}</dt>
          <dd className="text-muted">{t("notConfiguredTodo")}</dd>
        </div>
      </dl>
      {known ? <p className="mt-2 text-xs text-muted">{t("configProblem", { problem: t(`problems.${problem}`) })}</p> : null}
    </Callout>
  );
}

/** Agent state of an ops answer: not configured, or the last agent error (unreachable, auth …). */
export function AgentNotice({ data, className }: { data: OpsBase | undefined; className?: string }) {
  if (!data) return null;
  if (!data.agentConfigured) return <AgentNotConnected problem={data.agentConfigProblem} className={className} />;
  if (data.agentError) return <ErrorExplanation error={data.agentError} variant="warning" className={className} />;
  return null;
}

/* ---------- reason field and action dialog ---------- */

export type ReasonMode = "required" | "optional" | "none";

export function reasonProblem(reason: string, mode: ReasonMode): "short" | "long" | null {
  if (mode === "none") return null;
  const r = reason.trim();
  if (r.length === 0 && mode === "optional") return null;
  if ([...r].length < REASON_MIN) return "short";
  if (r.length > REASON_MAX) return "long";
  return null;
}

export function ReasonField({
  value,
  onChange,
  mode,
  showError,
}: {
  value: string;
  onChange: (v: string) => void;
  mode: Exclude<ReasonMode, "none">;
  showError: boolean;
}) {
  const t = useTranslations("system.common");
  const id = useId();
  const issue = reasonProblem(value, mode);
  const error = showError && issue ? (issue === "short" ? t("reasonTooShort") : t("reasonTooLong")) : null;
  return (
    <div className="flex flex-col gap-1.5">
      <Label htmlFor={id} required={mode === "required"}>
        {t("reasonLabel")}
      </Label>
      <Textarea
        id={id}
        value={value}
        onChange={(e) => onChange(e.target.value)}
        rows={3}
        aria-required={mode === "required" || undefined}
        aria-invalid={error ? true : undefined}
        aria-describedby={`${id}-hint ${id}-count${error ? ` ${id}-error` : ""}`}
      />
      <div className="flex flex-wrap items-start justify-between gap-2 text-xs text-muted">
        <p id={`${id}-hint`}>{mode === "required" ? t("reasonHint") : t("reasonOptionalHint")}</p>
        <p id={`${id}-count`} className="tabular-nums">
          {t("reasonCount", { count: value.trim().length })}
        </p>
      </div>
      {error ? (
        <p id={`${id}-error`} className="text-xs font-medium text-danger">
          {error}
        </p>
      ) : null}
    </div>
  );
}

export interface ActionDialogProps {
  open: boolean;
  onOpenChange: (open: boolean) => void;
  title: ReactNode;
  description?: ReactNode;
  children?: ReactNode;
  reason: ReasonMode;
  confirmLabel: ReactNode;
  destructive?: boolean;
  confirmDisabled?: boolean;
  /** Resolve to close; throw to keep the dialog open with the three-part explanation. */
  onConfirm: (reason: string | null) => Promise<void>;
  /** Extra rendering for an error (e.g. lock holder with "break stale lock"). */
  renderError?: (error: unknown) => ReactNode;
  size?: "sm" | "md" | "lg";
}

/** Dialog for system actions: written reason (5–1000), consequences, three-part errors. */
export function ActionDialog({
  open,
  onOpenChange,
  title,
  description,
  children,
  reason: mode,
  confirmLabel,
  destructive,
  confirmDisabled,
  onConfirm,
  renderError,
  size = "md",
}: ActionDialogProps) {
  const tc = useTranslations("common");
  const [reason, setReason] = useState("");
  const [touched, setTouched] = useState(false);
  const [pending, setPending] = useState(false);
  const [error, setError] = useState<unknown>(null);

  const change = (next: boolean) => {
    if (pending) return;
    if (!next) {
      setReason("");
      setTouched(false);
      setError(null);
    }
    onOpenChange(next);
  };

  const submit = async () => {
    setTouched(true);
    if (reasonProblem(reason, mode)) return;
    setPending(true);
    setError(null);
    try {
      const r = reason.trim();
      await onConfirm(mode === "none" || r === "" ? null : r);
      setReason("");
      setTouched(false);
      onOpenChange(false);
    } catch (e) {
      setError(e);
    } finally {
      setPending(false);
    }
  };

  return (
    <Dialog open={open} onOpenChange={change}>
      <DialogContent title={title} description={description} size={size}>
        <form
          className="flex flex-col gap-4"
          onSubmit={(e) => {
            e.preventDefault();
            void submit();
          }}
        >
          {children}
          {mode !== "none" ? <ReasonField value={reason} onChange={setReason} mode={mode} showError={touched} /> : null}
          {error ? (renderError?.(error) ?? <ErrorExplanation error={error} />) : null}
          <DialogFooter className="mt-2">
            <Button type="button" variant="secondary" disabled={pending} onClick={() => change(false)}>
              {tc("cancel")}
            </Button>
            <Button type="submit" variant={destructive ? "danger" : "primary"} loading={pending} disabled={confirmDisabled}>
              {confirmLabel}
            </Button>
          </DialogFooter>
        </form>
      </DialogContent>
    </Dialog>
  );
}

/** "Job started" confirmation with a link to the job centre (operations run on the server). */
export function JobStartedNotice({ job, onDismiss }: { job: OpsJob; onDismiss?: () => void }) {
  const t = useTranslations("system.common");
  const tu = useTranslations("ui");
  const op = useOperationLabel();
  return (
    <Callout
      variant="success"
      title={t("jobStartedTitle", { operation: op(job.type) })}
      action={
        <div className="flex flex-wrap gap-2">
          <Button asChild size="sm" variant="secondary">
            <Link href={`/panel/admin/system/jobs/${job.id}`}>{t("viewJob")}</Link>
          </Button>
          {onDismiss ? (
            <Button size="sm" variant="ghost" onClick={onDismiss}>
              {tu("close")}
            </Button>
          ) : null}
        </div>
      }
    >
      {t("jobStartedBody")}
    </Callout>
  );
}

/** Meter with the value always spelled out in text (not colour alone). */
export function Meter({
  label,
  value,
  max,
  valueText,
  tone,
}: {
  label: string;
  value: number;
  max: number;
  valueText: string;
  tone: "success" | "warning" | "danger" | "neutral";
}) {
  const ratio = max > 0 ? Math.min(Math.max(value / max, 0), 1) : 0;
  const bar = { success: "bg-success", warning: "bg-warning", danger: "bg-danger", neutral: "bg-border-strong" }[tone];
  return (
    <div
      role="meter"
      aria-label={label}
      aria-valuemin={0}
      aria-valuemax={max}
      aria-valuenow={Math.min(Math.max(value, 0), max)}
      aria-valuetext={valueText}
      className="h-2 w-full overflow-hidden rounded-full bg-surface-2"
    >
      <div className={cn("h-full rounded-full", bar)} style={{ width: `${Math.max(ratio * 100, 3)}%` }} />
    </div>
  );
}

/** Short version from an image reference: "…/api:1.4.2@sha256:…" → "1.4.2"; digest only → "sha256:1a2b3c4d". */
export function imageVersion(image: string | null | undefined): string | null {
  if (!image) return null;
  const [ref, digest] = image.split("@");
  const lastSlash = ref?.lastIndexOf("/") ?? -1;
  const nameTag = ref?.slice(lastSlash + 1) ?? "";
  const colon = nameTag.indexOf(":");
  if (colon >= 0) return nameTag.slice(colon + 1);
  return digest ? digest.slice(0, 15) : null;
}

/** Plain rendering of a result/params object: primitives as text, nested values as JSON text. */
export function KeyValues({ value }: { value: Record<string, unknown> | null | undefined }) {
  if (!value || Object.keys(value).length === 0) return <span className="text-muted">–</span>;
  return (
    <dl className="grid gap-x-4 gap-y-1 text-sm sm:grid-cols-[minmax(8rem,auto)_1fr]">
      {Object.entries(value).map(([k, v]) => (
        <div key={k} className="contents">
          <dt className="font-mono text-xs text-muted">{k}</dt>
          <dd className="font-mono text-xs break-all">
            {v === null || v === undefined ? "–" : typeof v === "object" ? JSON.stringify(v) : String(v)}
          </dd>
        </div>
      ))}
    </dl>
  );
}
