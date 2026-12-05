/**
 * Pure helpers of the rdl-sis import wizard (Sistem → İçe aktarma, O9): wizard step of a session state, source form
 * checks, code-map decisions, difference rows and issue links. Kept free of React and of extension-less imports so
 * that `node --test` can load it directly (lib/import-wizard.test.mjs).
 */
import type { CodeMapDecision, CodeMapEntry, DiffRow, ImportTlsMode } from "./api/import-types";

export const WIZARD_STEPS = ["source", "preflight", "plan", "approve", "migrate", "report"] as const;
export type WizardStep = (typeof WIZARD_STEPS)[number];

/** Ops job states after which nothing changes any more (same list as system-types TERMINAL_JOB_STATES). */
const TERMINAL = ["SUCCEEDED", "FAILED", "CANCELLED", "ROLLED_BACK", "REJECTED", "EXPIRED", "WITHDRAWN", "SUBMIT_FAILED"];

/** A session job that is queued or running (an approval that waits for the second administrator is not). */
export function jobActive(state: string | null | undefined): boolean {
  return !!state && state !== "PENDING_APPROVAL" && !TERMINAL.includes(state);
}

/** The step a session in this state is at (what the wizard opens). */
export function currentStep(state: string, canApprove = false): WizardStep {
  switch (state) {
    case "DRAFT":
      return "source";
    case "SNAPSHOT_READY":
      return "preflight";
    case "PLANNED":
      return canApprove ? "approve" : "plan";
    case "APPROVAL_PENDING":
      return "approve";
    case "MIGRATING":
    case "MIGRATE_FAILED":
      return "migrate";
    default:
      return "report";
  }
}

const FURTHEST: Record<string, WizardStep> = {
  DRAFT: "source",
  SNAPSHOT_READY: "plan",
  PLANNED: "approve",
  APPROVAL_PENDING: "approve",
  MIGRATING: "migrate",
  MIGRATE_FAILED: "migrate",
  MIGRATED: "report",
  ROLLED_BACK: "report",
  CLOSED: "report",
};

/** Steps the administrator may open: every step up to the furthest one; the read-only preflight always. */
export function reachableSteps(state: string): WizardStep[] {
  const last = WIZARD_STEPS.indexOf(FURTHEST[state] ?? "source");
  return WIZARD_STEPS.filter((s, i) => i <= last || s === "preflight");
}

/** No new session while one is open (only a closed session — or none — allows the next one). */
export function canStartSession(state: string | null | undefined): boolean {
  return !state || state === "CLOSED";
}

/** First block of a UUID, enough to tell sessions apart on screen. */
export function shortId(id: string | null | undefined): string {
  return (id ?? "").split("-")[0] ?? "";
}

/* ---------- source form ---------- */

export interface SourceForm {
  kind: "connection" | "upload";
  host: string;
  port: string;
  database: string;
  username: string;
  password: string;
  tls: ImportTlsMode;
  caPem: string;
}

export type SourceField = "host" | "port" | "database" | "username" | "password" | "caPem";
export type SourceProblem = "required" | "invalid";

const HOST = /^[A-Za-z0-9]([A-Za-z0-9.-]{0,252})$|^\[?[0-9A-Fa-f:.]+\]?$/;
const PG_NAME = /^[^\s"\\]{1,63}$/;

/**
 * Problems of a connection form. The password may stay empty when one is already stored for the session (it is
 * write-only: the API keeps the stored one). A CA certificate is optional but must be PEM when given.
 */
export function sourceProblems(form: SourceForm, passwordStored: boolean): Partial<Record<SourceField, SourceProblem>> {
  if (form.kind !== "connection") return {};
  const out: Partial<Record<SourceField, SourceProblem>> = {};
  const host = form.host.trim();
  if (host === "") out.host = "required";
  else if (!HOST.test(host)) out.host = "invalid";
  const port = form.port.trim();
  if (port === "") out.port = "required";
  else if (!/^\d{1,5}$/.test(port) || Number(port) < 1 || Number(port) > 65535) out.port = "invalid";
  if (form.database.trim() === "") out.database = "required";
  else if (!PG_NAME.test(form.database.trim())) out.database = "invalid";
  if (form.username.trim() === "") out.username = "required";
  else if (!PG_NAME.test(form.username.trim())) out.username = "invalid";
  if (form.password === "" && !passwordStored) out.password = "required";
  const ca = form.caPem.trim();
  if (ca !== "" && !/^-----BEGIN CERTIFICATE-----[\s\S]+-----END CERTIFICATE-----$/.test(ca)) out.caPem = "invalid";
  return out;
}

/** Problem of a chosen dump file against the server's limit (null limit = no limit known). */
export function uploadProblem(size: number | null | undefined, max: number | null | undefined): "required" | "empty" | "too_large" | null {
  if (size === null || size === undefined) return "required";
  if (size <= 0) return "empty";
  if (max && max > 0 && size > max) return "too_large";
  return null;
}

/* ---------- code map ---------- */

/** Select value that means "leave unmapped" (the value is dropped with an issue instead of mapped to a code). */
export const SKIP = "__skip__";

export const gapKey = (e: { domain: string; value: string }): string => `${e.domain}\u0000${e.value}`;

/** Current choice of a code-map entry: its code, SKIP, or "" when undecided. */
export function entryChoice(e: Pick<CodeMapEntry, "code" | "skip">): string {
  return e.skip ? SKIP : (e.code ?? "");
}

/** Decisions for PUT code-map: every decided entry, with the administrator's picks laid over the stored ones. */
export function codeMapDecisions(entries: readonly CodeMapEntry[], picks: Readonly<Record<string, string>>): CodeMapDecision[] {
  const out: CodeMapDecision[] = [];
  for (const e of entries) {
    const choice = picks[gapKey(e)] ?? entryChoice(e);
    if (choice === SKIP) out.push({ domain: e.domain, value: e.value, skip: true });
    else if (choice !== "") out.push({ domain: e.domain, value: e.value, code: choice });
  }
  return out;
}

/** Whether a pick differs from what the session stores. */
export function codeMapDirty(entries: readonly CodeMapEntry[], picks: Readonly<Record<string, string>>): boolean {
  return entries.some((e) => {
    const p = picks[gapKey(e)];
    return p !== undefined && p !== entryChoice(e);
  });
}

/** Entries still without a decision after the picks. */
export function undecidedCount(entries: readonly CodeMapEntry[], picks: Readonly<Record<string, string>>): number {
  return entries.filter((e) => (picks[gapKey(e)] ?? entryChoice(e)) === "").length;
}

/* ---------- plan and report ---------- */

/** Only the rows where rdl-sis and Ultra differ, largest difference first. */
export function differingRows(rows: readonly DiffRow[] | null | undefined): DiffRow[] {
  return (rows ?? [])
    .filter((r) => Number(r.rdl) !== Number(r.ultra))
    .sort((a, b) => Math.abs(b.rdl - b.ultra) - Math.abs(a.rdl - a.ultra) || a.metric.localeCompare(b.metric));
}

/** Difference of a row that no reason code explains. */
export function unexplainedOf(row: DiffRow): number {
  const explained = Object.values(row.reasons ?? {}).reduce((s, n) => s + (Number(n) || 0), 0);
  return Math.max(Math.abs(row.rdl - row.ultra) - explained, 0);
}

/** The most frequent issue codes. */
export function topCodes<T extends { count: number; code: string }>(byCode: readonly T[] | null | undefined, n = 10): T[] {
  return [...(byCode ?? [])].sort((a, b) => b.count - a.count || a.code.localeCompare(b.code)).slice(0, n);
}

/** Sum of numeric values (counts by severity, counts of a phase). */
export function total(values: Record<string, unknown> | null | undefined): number {
  return Object.values(values ?? {}).reduce<number>((s, v) => s + (typeof v === "number" ? v : 0), 0);
}

/** Label of a reference option in the UI language (tr fallback, then the code). */
export function optionLabel(labels: Partial<Record<string, string>> | null | undefined, locale: string, code: string): string {
  return labels?.[locale]?.trim() || labels?.tr?.trim() || labels?.en?.trim() || code;
}

/**
 * Panel address of an imported record named in an issue. People and units have admin pages; a CV record or
 * publication opens its owner's CV when the API names the owner; accounts open the user list.
 */
export function issueHref(link: { kind: string; id: string; personId?: string | null } | null | undefined): string | null {
  if (!link?.id) return null;
  const id = encodeURIComponent(link.id);
  switch (link.kind) {
    case "person":
    case "profile":
      return `/panel/admin/people/${id}`;
    case "record":
    case "publication":
      return link.personId ? `/panel/admin/people/${encodeURIComponent(link.personId)}/cv` : null;
    case "unit":
      return "/panel/admin/units";
    case "user":
    case "account":
      return "/panel/admin/users";
    case "redirect":
      return "/panel/admin/publicsite/redirects";
    default:
      return null;
  }
}
