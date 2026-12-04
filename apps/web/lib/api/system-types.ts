/**
 * DTOs of the "Sistem" panel (net.rdlultra.ops, docs/spec/agent-protocol.md §9). The API passes several agent
 * documents through verbatim (`agent`, `agentJob`, service lists), so their members are optional: clients must ignore
 * unknown fields and tolerate missing sections (agent-protocol §1 "Versioning", §5.1 null sections).
 */
import type { Instant, Uuid } from "./types";

/* ---------- common ---------- */

/** Every ops answer says whether a host agent is configured and why not, plus the last agent error code. */
export interface OpsBase {
  agentConfigured: boolean;
  /** base_url_missing | key_missing | key_invalid (only when not configured). */
  agentConfigProblem?: string | null;
  /** Problem code of a failed agent call (agent_unreachable, agent_timeout, …). */
  agentError?: string | null;
}

export const OPS_JOB_STATES = [
  "PENDING_APPROVAL",
  "SUBMITTING",
  "QUEUED",
  "RUNNING",
  "SUCCEEDED",
  "FAILED",
  "CANCELLED",
  "ROLLED_BACK",
  "SUBMIT_FAILED",
  "REJECTED",
  "EXPIRED",
  "WITHDRAWN",
] as const;
export type OpsJobState = (typeof OPS_JOB_STATES)[number];

export const TERMINAL_JOB_STATES: readonly string[] = [
  "SUCCEEDED",
  "FAILED",
  "CANCELLED",
  "ROLLED_BACK",
  "REJECTED",
  "EXPIRED",
  "WITHDRAWN",
  "SUBMIT_FAILED",
];

export const STEP_STATUSES = ["PENDING", "RUNNING", "SUCCEEDED", "FAILED", "SKIPPED", "CANCELLED"] as const;

/** The closed operation list (agent-protocol §5); message keys replace "." with "_". */
export const OPS_OPERATIONS = [
  "status",
  "services.list",
  "service.restart",
  "logs.stream",
  "maintenance.on",
  "maintenance.off",
  "backup.run",
  "backup.list",
  "backup.verify",
  "backup.restore",
  "update.check",
  "update.run",
  "update.rollback",
  "config.render",
  "config.apply",
  "cert.status",
  "cert.upload",
  "secret.rotate",
  "diag.bundle",
  "heartbeat.preview",
] as const;
export type OpsOperationType = (typeof OPS_OPERATIONS)[number];

/** Job types that can appear in the job centre (filter options). */
export const JOB_TYPES = [
  "service.restart",
  "maintenance.on",
  "maintenance.off",
  "backup.run",
  "backup.verify",
  "backup.restore",
  "diag.bundle",
  "update.run",
  "update.rollback",
  "config.apply",
  "cert.upload",
  "secret.rotate",
] as const;

export const COMPONENTS = ["api", "web", "postgres", "valkey", "s3", "caddy", "agent"] as const;
export type Component = (typeof COMPONENTS)[number];

/* ---------- agent documents (verbatim) ---------- */

export interface ServiceStats {
  cpuPercent?: number | null;
  memBytes?: number | null;
  memLimitBytes?: number | null;
}

export interface AgentService {
  name: string;
  container?: string | null;
  image?: string | null;
  state?: string | null;
  health?: string | null;
  restartCount?: number | null;
  startedAt?: Instant | null;
  restartable?: boolean | null;
  stats?: ServiceStats | null;
}

export interface AgentLock {
  jobId?: string | null;
  type?: string | null;
  acquiredAt?: Instant | null;
  heartbeatAt?: Instant | null;
  stale?: boolean | null;
  staleAfterSeconds?: number | null;
  /** Opaque requester of the holder ("user:<uuid>" or "cli:<user>"); the API adds the display name for users. */
  requestedBy?: string | null;
  requestedByName?: string | null;
}

export interface AgentProblem {
  section?: string | null;
  code?: string | null;
  detail?: string | null;
}

export interface AgentStatus {
  agent?: { version?: string | null; startedAt?: Instant | null; uptimeSeconds?: number | null } | null;
  host?: {
    os?: string | null;
    kernel?: string | null;
    dockerVersion?: string | null;
    cpus?: number | null;
    memTotalBytes?: number | null;
  } | null;
  disk?: { path?: string | null; totalBytes?: number | null; freeBytes?: number | null; usedPercent?: number | null } | null;
  services?: AgentService[] | null;
  maintenance?: { enabled?: boolean | null; since?: Instant | null; message?: string | null } | null;
  backup?: {
    latest?: string | null;
    latestAgeSeconds?: number | null;
    latestStatus?: string | null;
    lastFailed?: boolean | null;
    walAgeSeconds?: number | null;
    rpoOk?: boolean | null;
  } | null;
  cert?: { domain?: string | null; notAfter?: Instant | null; daysLeft?: number | null } | null;
  lock?: AgentLock | null;
  jobs?: { running?: string[] | null; failedLast24h?: number | null } | null;
  release?: { version?: string | null; channel?: string | null } | null;
  problems?: AgentProblem[] | null;
}

export interface AgentStep {
  name: string;
  status: string;
  startedAt?: Instant | null;
  finishedAt?: Instant | null;
  detail?: string | null;
}

export interface AgentJob {
  id: string;
  type: string;
  state: string;
  destructive?: boolean;
  params?: Record<string, unknown> | null;
  source?: string | null;
  requestedBy?: string | null;
  /** Added by the API for "user:<uuid>" actors. */
  requestedByName?: string | null;
  approvedByName?: string | null;
  reason?: string | null;
  approvedBy?: string | null;
  approvalMode?: string | null;
  createdAt?: Instant | null;
  startedAt?: Instant | null;
  finishedAt?: Instant | null;
  steps?: AgentStep[] | null;
  lastSeq?: number | null;
  cancel?: { requestedBy?: string; reason?: string; requestedAt?: Instant } | null;
  result?: Record<string, unknown> | null;
  error?: { code?: string | null; detail?: string | null } | null;
  artifact?: JobArtifact | null;
}

export interface JobArtifact {
  name?: string | null;
  size?: number | null;
  sha256?: string | null;
}

export interface AgentBackup {
  id: string;
  createdAt?: Instant | null;
  sizeBytes?: number | null;
  encryption?: string | null;
  manifest?: string | null;
  manifestAuthenticated?: boolean | null;
  schemaVersion?: string | null;
  status?: string | null;
  verifiedAt?: Instant | null;
  problems?: string[] | null;
}

export interface AgentBackups {
  latest?: string | null;
  wal?: { newest?: string | null; ageSeconds?: number | null; segments?: number | null } | null;
  backups?: AgentBackup[] | null;
}

/* ---------- API answers ---------- */

export interface OpsPolicy {
  fourEyes: boolean;
  heartbeatEnabled: boolean;
  updatedAt: Instant | null;
  /** Number of people holding platform.ops.manage. */
  operators: number;
}

export interface OpsStatus extends OpsBase {
  agentReachable: boolean;
  agent: AgentStatus | null;
  backupFiles: {
    configured: boolean;
    latest: string | null;
    latestAgeSeconds: number | null;
    walAgeSeconds: number | null;
    warnings: string[];
  };
  pendingApprovals: number;
  activeJobs: number;
  policy: OpsPolicy;
}

export interface OpsOperation {
  type: string;
  kind: string;
  destructive: boolean;
  fourEyes: boolean;
  /** Four-eyes only for one parameter value, "param=value" (secret.rotate: "secret=kek"). */
  fourEyesWhen?: string | null;
  implemented: boolean;
  phase: string;
}

export interface OpsCapabilities extends OpsBase {
  source: "agent" | "static";
  operations: OpsOperation[];
}

export interface OpsServices extends OpsBase {
  restartable: string[];
  services: AgentService[];
}

export interface ServiceLogLine {
  ts?: string | null;
  stream?: string | null;
  line?: string | null;
}

export interface ServiceLogTail {
  service?: string;
  lines: ServiceLogLine[];
}

/** API job record (ops_job, V24). */
export interface OpsJob {
  id: Uuid;
  type: string;
  params: Record<string, unknown> | null;
  reason: string | null;
  state: string;
  fourEyes: boolean;
  approvalMode: string | null;
  requestedBy: Uuid;
  requestedByName: string | null;
  requestedAt: Instant;
  approvedBy: Uuid | null;
  approvedByName: string | null;
  decidedBy: Uuid | null;
  decidedByName: string | null;
  decidedAt: Instant | null;
  decisionNote: string | null;
  expiresAt: Instant | null;
  agentJobId: string | null;
  errorCode: string | null;
  errorDetail: string | null;
  /** Plan phase recorded with a not_implemented failure (V26). */
  phase?: string | null;
  result: Record<string, unknown> | null;
  artifact: JobArtifact | null;
  cancelRequestedBy: Uuid | null;
  cancelRequestedAt: Instant | null;
  submittedAt: Instant | null;
  startedAt: Instant | null;
  finishedAt: Instant | null;
  updatedAt: Instant | null;
}

export interface OpsJobDetail extends OpsJob {
  agentConfigured: boolean;
  agentError: string | null;
  agentJob: AgentJob | null;
}

export interface OpsJobPage extends OpsBase {
  items: OpsJob[];
  page: number;
  size: number;
  total: number;
}

export interface ApprovalPage extends OpsJobPage {
  policy: OpsPolicy;
}

export interface JobLogLine {
  seq: number;
  ts?: string | null;
  level?: string | null;
  step?: string | null;
  msg?: string | null;
}

export interface JobLogPage {
  lines: JobLogLine[];
  nextAfter: number;
  state?: string | null;
  terminal: boolean;
}

export interface AgentJobList {
  jobs: AgentJob[];
}

export interface HeartbeatPreview extends OpsBase {
  /** Institution's decision (K28), stored by the API. */
  enabled: boolean;
  /** The agent's own flag; null without an agent answer. */
  agentEnabled: boolean | null;
  endpoint: string | null;
  payload: unknown;
  schemaValid: boolean | null;
  violations: string[];
}

export interface PolicyInput {
  fourEyes?: boolean;
  heartbeatEnabled?: boolean;
  reason: string;
}

export interface ApprovalRequestInput {
  type: "backup.restore" | "update.rollback" | "secret.rotate";
  params: Record<string, unknown>;
  reason: string;
}

export interface JobQuery {
  state?: string;
  type?: string;
  page: number;
  size: number;
}

export interface AgentJobQuery {
  state?: string;
  type?: string;
  limit?: number;
  before?: string;
}
