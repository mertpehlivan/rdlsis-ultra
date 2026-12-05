/**
 * DTOs of the rdl-sis import wizard (Sistem → İçe aktarma, O9; docs/spec/goc.md). The API passes the migration tool's
 * result.json through verbatim (`Job.result`), so its members are optional: clients ignore unknown fields and tolerate
 * missing sections.
 */
import type { Instant, Uuid } from "./types";

export const IMPORT_STATES = [
  "DRAFT",
  "SNAPSHOT_READY",
  "PLANNED",
  "APPROVAL_PENDING",
  "MIGRATING",
  "MIGRATED",
  "MIGRATE_FAILED",
  "ROLLED_BACK",
  "CLOSED",
] as const;
export type ImportState = (typeof IMPORT_STATES)[number];

export const IMPORT_TLS_MODES = ["disable", "prefer", "require", "verify-full"] as const;
export type ImportTlsMode = (typeof IMPORT_TLS_MODES)[number];

export const IMPORT_BLOCKERS = [
  "no_snapshot",
  "snapshot_failed",
  "plan_missing",
  "plan_stale",
  "plan_failed",
  "unexplained_differences",
  "unresolved_code_gaps",
  "preflight_failed",
  "approval_open",
  "migrate_running",
  "session_closed",
] as const;

export const ISSUE_SEVERITIES = ["UNMAPPABLE", "INCOMPLETE", "DROPPED", "CONFLICT", "WARNING", "INFO"] as const;
export type IssueSeverity = (typeof ISSUE_SEVERITIES)[number];

/** One tool run (ops job record of import.source / import.plan / import.migrate / import.cleanup). */
export interface ImportJob {
  /** Ops job id (job centre, artifact download). */
  id: Uuid;
  agentJobId: string | null;
  state: string;
  errorCode: string | null;
  errorDetail: string | null;
  requestedAt: Instant | null;
  startedAt: Instant | null;
  finishedAt: Instant | null;
  result: ImportResult | null;
}

export interface ImportSource {
  kind: "connection" | "upload";
  host?: string | null;
  port?: number | null;
  database?: string | null;
  username?: string | null;
  tls?: ImportTlsMode | null;
  hasCa?: boolean | null;
  upload?: { name?: string | null; size?: number | null; format?: string | null } | null;
}

export interface ImportOptions {
  locale: "tr" | "en" | "az";
  passwords: "keep" | "invite";
  migrationDate: string | null;
  maintenance: boolean;
  importSmtp: boolean;
}

export interface CodeMapEntry {
  domain: string;
  value: string;
  occurrences: number;
  issueCode: string | null;
  code: string | null;
  skip: boolean;
}

export interface ImportSession {
  id: Uuid;
  state: ImportState | string;
  createdAt: Instant;
  createdByName: string | null;
  source: ImportSource | null;
  passwordStored: boolean;
  options: ImportOptions;
  test: ImportJob | null;
  snapshot: ImportJob | null;
  plan: ImportJob | null;
  migrate: ImportJob | null;
  cleanup: ImportJob | null;
  approval: {
    id: Uuid;
    state: string;
    requestedByName: string | null;
    approvedByName: string | null;
    expiresAt: Instant | null;
  } | null;
  planStale: boolean;
  codeMapVersion: number | null;
  codeMap: CodeMapEntry[];
  unresolvedGaps: number;
  settingsApplied: { smtpAt: Instant | null; mawAt: Instant | null } | null;
  migrateAttempts: number;
  rollback: { id: Uuid; state: string } | null;
  canPlan: boolean;
  canApprove: boolean;
  blockers: string[];
  updatedAt: Instant | null;
}

export interface ImportSessionBrief {
  id: Uuid;
  state: string;
  createdAt: Instant | null;
  createdByName?: string | null;
  updatedAt?: Instant | null;
}

export interface ImportPreflight {
  flywayVersion: string | null;
  catalogueInstalled: boolean;
  publishedForms: number | null;
  target: { people: number; publications: number; records: number; units: number; accounts: number } | null;
  targetEmpty: boolean;
  previousRuns: { runId: string; command: string; status: string; startedAt: Instant | null; finishedAt: Instant | null }[];
  resumable: boolean;
  ok: boolean;
  warnings: string[];
}

/** `GET import`. */
export interface ImportOverview {
  agentConfigured: boolean;
  agentConfigProblem?: string | null;
  agentError?: string | null;
  session: ImportSession | null;
  preflight: ImportPreflight | null;
  history: ImportSessionBrief[];
  /** Typed confirmation words (tr, en, az). */
  confirmation: string[];
  shortName: string | null;
  maxUploadBytes: number | null;
}

/* ---------- result.json (check-source / snapshot / plan / migrate) ---------- */

export interface DiffRow {
  metric: string;
  dimension?: string | null;
  rdl: number;
  ultra: number;
  reasons?: Record<string, number> | null;
}

export interface ImportDiff {
  rows?: DiffRow[] | null;
  total?: number | null;
  unexplained?: number | null;
}

export interface IssueSummary {
  bySeverity?: Partial<Record<IssueSeverity, number>> | null;
  byCode?: { severity: string; entity: string; code: string; count: number }[] | null;
}

export interface ImportResult {
  ok?: boolean;
  command?: string;
  error?: { code?: string | null; detail?: string | null } | null;
  warnings?: string[] | null;
  // check-source / snapshot
  readOnly?: boolean | null;
  writeRejected?: boolean | null;
  server?: string | null;
  schema?: { flyway?: boolean; versions?: string[]; max?: string | null; supported?: string | null; status?: string | null } | null;
  role?: { name?: string | null; superuser?: boolean | null; writePrivileges?: boolean | null } | null;
  counts?: Record<string, unknown> | null;
  smtp?: { present?: boolean; host?: string | null; port?: number | null; username?: string | null; auth?: boolean; startTls?: boolean } | null;
  snapshot?: { bytes?: number | null; sha256?: string | null; fingerprint?: string | null; createdAt?: Instant | null } | null;
  // plan / migrate
  runId?: string | null;
  fingerprint?: string | null;
  blocking?: string[] | null;
  issues?: IssueSummary | null;
  codeGaps?: { domain: string; value: string; occurrences: number; issueCode?: string | null; decided?: boolean }[] | null;
  codeMapApplied?: number | null;
  diff?: ImportDiff | null;
  coverage?: Record<string, unknown> | null;
  backupId?: string | null;
  maintenance?: { turnedOn?: boolean; turnedOff?: boolean } | null;
}

/* ---------- inputs ---------- */

export type ImportSourceInput =
  | {
      kind: "connection";
      host: string;
      port: number;
      database: string;
      username: string;
      /** Write-only; left out when an already stored password is kept. */
      password?: string;
      tls: ImportTlsMode;
      caPem?: string;
    }
  | { kind: "upload" };

export interface ImportSessionInput {
  source: ImportSourceInput;
  options: { locale: string; passwords: "keep" | "invite"; migrationDate?: string; maintenance: boolean; importSmtp: boolean };
  reason?: string;
}

export interface CodeMapDecision {
  domain: string;
  value: string;
  code?: string;
  skip?: boolean;
}

export interface RefOptions {
  list: string;
  items: { code: string; labels: Partial<Record<"tr" | "en" | "az", string>> }[];
}

export interface ImportIssue {
  phase: string;
  severity: string;
  entity: string;
  oldId: string | null;
  field: string | null;
  code: string;
  raw: string | null;
  detail: string | null;
  link: { kind: string; id: string; personId?: string | null } | null;
}

export interface ImportIssuePage {
  items: ImportIssue[];
  total: number;
  page: number;
  size: number;
}

export interface ImportReport {
  migrated: boolean;
  counts: Record<string, Record<string, number>> | null;
  issues: IssueSummary | null;
  diff: ImportDiff | null;
  redirects: { count: number; sample: { from: string; to: string }[] } | null;
  baseline: { seeded: number; people: number } | null;
  accounts: { invited: number; active: number; disabled: number; passwordsKept: number } | null;
  backupId: string | null;
  rollback: {
    available: boolean;
    backup: string | null;
    /** End of the pre-migration backup: the restore stops there instead of replaying the migration's WAL. */
    targetTime: Instant | null;
    approval: { id: Uuid; state: string; requestedByName?: string | null; expiresAt?: Instant | null } | null;
  } | null;
}
