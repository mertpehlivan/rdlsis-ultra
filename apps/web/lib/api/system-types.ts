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
  "backup.offsite",
  "backup.download",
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
  // hardening, break-glass MFA reset, migration package (O7)
  "hardening.audit",
  "hardening.latest",
  "admin.reset_mfa",
  "migration.export",
  "migration.import",
  "migration.status",
  // rdl-sis import (O9)
  "import.source",
  "import.plan",
  "import.migrate",
  "import.cleanup",
  "import.upload",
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
  "backup.offsite",
  "diag.bundle",
  "update.run",
  "update.rollback",
  "config.apply",
  "cert.upload",
  "secret.rotate",
  "hardening.audit",
  "migration.export",
  "import.source",
  "import.plan",
  "import.migrate",
  "import.cleanup",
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
  /** When the backup finished: the lower bound of a point-in-time restore from it (O4). */
  completedAt?: Instant | null;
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
  /** O5 (optional for older APIs): pending update, schedule and last check. */
  update?: UpdateStatusSummary | null;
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

/** The K28 heartbeat payload (rdlultra.heartbeat/v1, agent/internal/heartbeat/schema/heartbeat.v1.json). */
export interface HeartbeatPayload {
  schema: "rdlultra.heartbeat/v1";
  installationId: string;
  sentAt: string;
  release: { version: string; agentVersion: string; channel: "stable" | "lts"; updatePending: boolean };
  components: Record<"api" | "web" | "postgres" | "valkey" | "s3" | "caddy" | "agent", string>;
  tls: { mode: "acme" | "internal" | "external" | "custom" | "unknown"; certDaysLeft: number | null };
  backup: { lastSuccessAgeHours: number | null; lastDrillAgeDays: number | null; offsiteConfigured: boolean };
  disk: { usedPercent: number | null };
  settings: { version: number };
  hardening: { pass: number; warn: number; fail: number } | null;
  import: { sessionOpen: boolean };
}

export type HeartbeatAgentState = "enabled" | "disabled" | "awaiting_settings" | "host_disabled";

export type HeartbeatSendResult = "accepted" | "rejected" | "failed" | "refused";

/** GET /admin/ops/heartbeat (O8, K28): the institution's decision, the agent's sending state, the exact payload. */
export interface FleetHeartbeat extends OpsBase {
  schema: "rdlultra.heartbeat/v1";
  /** Institution decision (active infrastructure settings version, fleet.heartbeat); null = not recorded yet. */
  enabled: boolean | null;
  /** Active infrastructure settings version. */
  settingsVersion: number | null;
  /** A settings version that changes the decision is being applied (config.apply job). */
  pending: { version: number; enabled: boolean | null; job: OpsJob | null } | null;
  agent: {
    state: HeartbeatAgentState;
    enabled: boolean;
    /** Read-only in the panel (vendor endpoint: installation / settings document). */
    endpoint: string;
    intervalSeconds: number;
    nextAttemptAt: Instant | null;
  } | null;
  /** The exact bytes that would be sent now: shown verbatim, never re-serialised. */
  payloadText: string | null;
  /** Hex SHA-256 of payloadText (UTF-8). */
  sha256: string | null;
  /** Parsed copy of payloadText, only for the field-by-field explanation. */
  payload: HeartbeatPayload | null;
  schemaValid: boolean | null;
  violations: string[];
  last: {
    at: Instant;
    result: HeartbeatSendResult;
    httpStatus: number | null;
    errorCode: string | null;
    payloadText: string | null;
    sha256: string | null;
  } | null;
  lastSuccessAt: Instant | null;
}

export interface HeartbeatSettingInput {
  enabled: boolean;
  reason: string;
}

/** PUT /admin/ops/heartbeat: a new infrastructure settings version applied by a config.apply job. */
export interface HeartbeatSettingResult {
  unchanged: boolean;
  version: number | null;
  job: OpsJob | null;
}

export interface PolicyInput {
  fourEyes?: boolean;
  reason: string;
}

export interface ApprovalRequestInput {
  type: "backup.restore" | "update.rollback" | "secret.rotate" | "migration.export" | "import.migrate";
  params?: Record<string, unknown>;
  reason: string;
  /** The typed confirmation phrase, exactly as entered (the API compares it; backup.restore). */
  confirmation?: string;
  /** migration.export only: the package passphrase (sealed with the request, never echoed). */
  passphrase?: string;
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

/* ---------- backups: offsite copy, drills, download, erasure ledger (O4) ---------- */

/** Latest ops job of an offsite action (test or copy of one backup). */
export interface OffsiteRun {
  /** Ops job state (RUNNING, SUCCEEDED, FAILED, …). */
  state?: string | null;
  jobId?: Uuid | null;
  finishedAt?: Instant | null;
  errorCode?: string | null;
}

export type OffsiteKind = "s3" | "sftp";

/** `GET backups` → offsite: summary of the offsite target and the copy state per backup id. */
export interface OffsiteSummary {
  configured?: boolean | null;
  enabled?: boolean | null;
  kind?: OffsiteKind | null;
  lastTest?: OffsiteRun | null;
  copies?: Record<string, OffsiteRun> | null;
}

export interface DrillSummary {
  enabled?: boolean | null;
  intervalDays?: number | null;
  lastAt?: Instant | null;
  lastPassed?: boolean | null;
  nextDueAt?: Instant | null;
}

/** KVKK erasure ledger kept outside the database; erasures are re-applied after a restore. */
export interface ErasureLedger {
  available?: boolean | null;
  entries?: number | null;
  erasures?: number | null;
  verified?: boolean | null;
  lastEntryAt?: Instant | null;
  problem?: string | null;
}

export const DRILL_COUNT_KEYS = ["institutions", "people", "publications", "records", "auditEvents"] as const;

export interface DrillResult {
  passed?: boolean | null;
  rtoSeconds?: number | null;
  rtoOk?: boolean | null;
  rpoSeconds?: number | null;
  rpoOk?: boolean | null;
  schemaVersion?: string | null;
  expectedSchemaVersion?: string | null;
  schemaOk?: boolean | null;
  counts?: Record<string, number> | null;
  lastWrite?: Instant | null;
}

export interface DrillRun {
  /** Ops job id. */
  id: Uuid;
  backup?: string | null;
  state: string;
  trigger?: "user" | "schedule" | string | null;
  requestedAt?: Instant | null;
  finishedAt?: Instant | null;
  requestedByName?: string | null;
  errorCode?: string | null;
  drill?: DrillResult | null;
}

export interface DrillSchedule {
  enabled: boolean;
  intervalDays: number;
  updatedAt?: Instant | null;
  lastAt?: Instant | null;
  nextDueAt?: Instant | null;
}

export interface DrillList {
  schedule?: DrillSchedule | null;
  items?: DrillRun[] | null;
}

export interface DrillScheduleInput {
  enabled: boolean;
  intervalDays: number;
  reason: string;
}

export interface OffsiteS3 {
  endpoint?: string | null;
  region?: string | null;
  bucket?: string | null;
  prefix?: string | null;
  pathStyle?: boolean | null;
}

export interface OffsiteSftp {
  host?: string | null;
  port?: number | null;
  username?: string | null;
  path?: string | null;
  hostKey?: string | null;
}

export interface OffsiteSecretsSet {
  accessKeyId?: boolean | null;
  secretAccessKey?: boolean | null;
  password?: boolean | null;
  privateKey?: boolean | null;
}

/** `GET backups/offsite`. Secrets are write-only: only whether each is stored (`secretsSet`). */
export interface OffsiteSettings {
  configured?: boolean | null;
  enabled?: boolean | null;
  kind?: OffsiteKind | null;
  s3?: OffsiteS3 | null;
  sftp?: OffsiteSftp | null;
  retentionDays?: number | null;
  secretsSet?: OffsiteSecretsSet | null;
  updatedAt?: Instant | null;
  updatedByName?: string | null;
  lastTest?: OffsiteRun | null;
}

/** `PUT backups/offsite`; an omitted secret keeps the stored value. */
export interface OffsiteInput {
  enabled: boolean;
  kind: OffsiteKind;
  s3?: OffsiteS3;
  sftp?: OffsiteSftp;
  retentionDays: number;
  secrets?: { accessKeyId?: string; secretAccessKey?: string; password?: string; privateKey?: string };
  reason: string;
}

/** `POST backups/{id}/download-link` → a single-use same-origin path, valid for 15 minutes. */
export interface DownloadLink {
  url: string;
  expiresAt: Instant;
  backup?: string | null;
}

/* ---------- updates (O5, kurulum-yonetimi §6) ---------- */

export const UPDATE_CHANNELS = ["stable", "lts"] as const;
export type UpdateChannel = (typeof UPDATE_CHANNELS)[number];

/** Release notes per UI language (may be empty strings). */
export interface ReleaseNotes {
  tr?: string | null;
  en?: string | null;
  az?: string | null;
}

export interface ReleaseSignature {
  verified?: boolean | null;
  keySha256?: string | null;
  transparencyLog?: boolean | null;
  tlogEntry?: boolean | null;
  tlogIntegratedTime?: string | null;
  keyMatchesManifest?: boolean | null;
}

export const INELIGIBLE_REASONS = ["not_newer", "version_window", "min_from", "platform", "current_unknown"] as const;

/** A verified release the host agent offers (GET /v1/updates `available[]`, `latest`). */
export interface UpdateRelease {
  version: string;
  channel?: string | null;
  releasedAt?: string | null;
  minFromVersion?: string | null;
  eligible?: boolean | null;
  ineligibleReason?: string | null;
  /** Same major.minor as the installed release (x.y.Z). */
  patch?: boolean | null;
  changelog?: ReleaseNotes | null;
  migrationNotes?: ReleaseNotes | null;
  /** Component → "ref@sha256:…". */
  images?: Record<string, string> | null;
  /** Components whose image changes. */
  changed?: string[] | null;
  signature?: ReleaseSignature | null;
  source?: "online" | "offline" | string | null;
  bundle?: string | null;
}

/** A file in /opt/rdlultra/updates. */
export interface OfflineBundle {
  file: string;
  size?: number | null;
  version?: string | null;
  valid?: boolean | null;
  error?: string | null;
}

export const UPDATE_CHECK_NAMES = ["last_backup", "disk", "no_running_jobs", "docker"] as const;

export interface UpdatePreCheck {
  name: string;
  ok: boolean;
  detail?: string | null;
}

/** The agent's record of the last finished update or rollback. */
export interface UpdateRecord {
  jobId?: string | null;
  kind?: "update" | "rollback" | string | null;
  from?: string | null;
  to?: string | null;
  state?: string | null;
  at?: Instant | null;
  agentUpdated?: boolean | null;
  warnings?: string[] | null;
}

export const ROLLBACK_REASONS = ["no_update", "expired", "version_changed", "snapshot_missing"] as const;

/** Manual rollback offer: the last successful update, for 7 days. */
export interface RollbackOffer {
  available?: boolean | null;
  toVersion?: string | null;
  fromJob?: string | null;
  until?: Instant | null;
  /** images = only images change; data = the pre-update database copy is restored. */
  mode?: "images" | "data" | string | null;
  reason?: string | null;
}

/** The host agent's verified view (GET /v1/updates verbatim). */
export interface AgentUpdates {
  current?: string | null;
  channel?: string | null;
  arch?: string | null;
  checkedAt?: Instant | null;
  checkError?: { code?: string | null; detail?: string | null } | null;
  available?: UpdateRelease[] | null;
  latest?: UpdateRelease | null;
  offline?: OfflineBundle[] | null;
  checks?: UpdatePreCheck[] | null;
  lastUpdate?: UpdateRecord | null;
  rollback?: RollbackOffer | null;
  releasesUrl?: string | null;
  running?: { jobId?: string | null; type?: string | null } | null;
}

export interface UpdateWindow {
  start: Instant;
  end: Instant;
}

export interface UpdateSettings {
  channel: UpdateChannel | string;
  autoUpdate: boolean;
  /** ISO day of week: 1 = Monday … 7 = Sunday. */
  windowDay: number;
  /** "HH:MM" in `timeZone`. */
  windowStart: string;
  windowMinutes: number;
  /** IANA zone of the institution. */
  timeZone: string;
  nextWindow: UpdateWindow | null;
  inWindow: boolean;
  lastCheckAt: Instant | null;
  lastCheckError: string | null;
  latestVersion: string | null;
  latestEligible: boolean | null;
  updatedAt: Instant | null;
  updatedByName: string | null;
}

export const SCHEDULE_STATES = ["SCHEDULED", "STARTED", "CANCELLED", "MISSED"] as const;

export interface UpdateSchedule {
  id: Uuid;
  version: string;
  windowStart: Instant;
  windowEnd: Instant;
  state: string;
  reason: string | null;
  requestedBy: Uuid | null;
  requestedByName: string | null;
  requestedAt: Instant;
  cancelledByName: string | null;
  cancelledAt: Instant | null;
  cancelReason: string | null;
  jobId: Uuid | null;
}

/** An update.run / update.rollback ops job. */
export interface UpdateHistoryItem {
  id: Uuid;
  type: "update.run" | "update.rollback" | string;
  params: { version?: string; toVersion?: string; window?: UpdateWindow; patchOnly?: boolean } | null;
  state: string;
  /** user | schedule | adopted */
  origin: string | null;
  reason: string | null;
  requestedAt: Instant | null;
  startedAt: Instant | null;
  finishedAt: Instant | null;
  errorCode: string | null;
  result: Record<string, unknown> | null;
  hasArtifact: boolean | null;
  requestedByName: string | null;
  approvedByName: string | null;
  approvalMode: string | null;
}

/** `GET updates` and `POST updates/check`. */
export interface UpdatesOverview extends OpsBase {
  agent: AgentUpdates | null;
  settings: UpdateSettings;
  scheduled: UpdateSchedule | null;
  schedules: UpdateSchedule[];
  history: UpdateHistoryItem[];
  /** An update or rollback is awaiting approval, queued or running. */
  updateOpen: boolean;
}

/** `PUT updates/settings`: omitted members keep their value. */
export interface UpdateSettingsInput {
  channel?: UpdateChannel;
  autoUpdate?: boolean;
  windowDay?: number;
  windowStart?: string;
  windowMinutes?: number;
  timeZone?: string;
  reason: string;
}

/** `GET status` → update: the overview card "Bekleyen güncelleme". */
export interface UpdateStatusSummary {
  channel: string;
  autoUpdate: boolean;
  lastCheckAt: Instant | null;
  lastCheckError: string | null;
  latestVersion: string | null;
  latestEligible: boolean | null;
  scheduled: UpdateSchedule | null;
  updateOpen: boolean;
}

/* ---------- certificates (O6, kurulum-yonetimi §3.3) ---------- */

/** A certificate as the host agent parsed it (served leaf, installed custom certificate, uploaded candidate). */
export interface CertInfo {
  sha256?: string | null;
  subject?: string | null;
  issuer?: string | null;
  serial?: string | null;
  notBefore?: Instant | null;
  notAfter?: Instant | null;
  daysLeft?: number | null;
  sans?: string[] | null;
  /** ECDSA | RSA | Ed25519 */
  keyType?: string | null;
  keyBits?: number | null;
  chainLength?: number | null;
  selfSigned?: boolean | null;
}

export interface CertChainEntry {
  subject?: string | null;
  issuer?: string | null;
  notAfter?: Instant | null;
}

export const CERT_TARGET_KINDS = ["domain", "additional", "ip"] as const;

/** One address the agent probed (TLS handshake against the local Caddy). */
export interface CertTarget {
  name: string;
  kind?: string | null;
  ok?: boolean | null;
  error?: string | null;
  leaf?: CertInfo | null;
  chain?: CertChainEntry[] | null;
  chainOk?: boolean | null;
  /** "ok" or the openssl verify text. */
  chainDetail?: string | null;
  nameOk?: boolean | null;
}

/** `GET /v1/certs` of the agent, verbatim. */
export interface AgentCertStatus {
  checkedAt?: Instant | null;
  mode?: string | null;
  targets?: CertTarget[] | null;
  /** The installed custom certificate (mode custom), else null. */
  installed?: CertInfo | null;
  /** stuck = ACME mode and the served certificate is not being renewed. */
  acme?: { stuck?: boolean | null; detail?: string | null } | null;
}

export interface CertSiteSettings {
  domain: string;
  additionalDomains: string[];
  ipAccess: boolean;
  tlsMode: string;
  acmeCa?: string | null;
  customCertSha256?: string | null;
  customCaRootSet?: boolean | null;
}

/** `GET certs` and `POST certs/check`. */
export interface CertsOverview extends OpsBase {
  activeVersion: number | null;
  settings: CertSiteSettings | null;
  /** null when the agent cannot be asked. */
  status: AgentCertStatus | null;
  lastCheck: { at: Instant | null; error: string | null } | null;
  /** Notification thresholds in days, descending (30, 14, 7, 1). */
  thresholds: number[] | null;
  /** Smallest daysLeft over the targets, null if unknown. */
  daysLeft: number | null;
  renewalStuck: boolean;
}

export interface CertUploadInput {
  certPem: string;
  /** Write-only: staged on the host, never returned or shown again. */
  keyPem: string;
  caRootPem?: string;
  reason?: string | null;
}

export const CERT_UPLOAD_PROBLEMS = [
  "cert_missing",
  "cert_invalid",
  "key_missing",
  "key_invalid",
  "key_encrypted",
  "key_mismatch",
  "key_weak",
  "key_unsupported",
  "chain_order",
  "cert_expired",
  "cert_not_yet_valid",
  "san_mismatch",
  "not_server_cert",
  "ca_root_invalid",
  "too_large",
] as const;

export const CERT_UPLOAD_WARNINGS = ["chain_untrusted", "expires_soon", "self_signed"] as const;

export interface CertUploadFinding {
  code: string;
  /** English diagnostic. */
  detail?: string | null;
}

/** `POST certs/upload`: validation result; when ok the certificate is staged on the host. */
export interface CertUploadResult {
  ok: boolean;
  problems?: CertUploadFinding[] | null;
  warnings?: CertUploadFinding[] | null;
  cert?: CertInfo | null;
  domains?: string[] | null;
}

/* ---------- secrets (O6, kurulum-yonetimi §8) ---------- */

export const SECRET_KINDS = ["smtp", "maw", "db", "agent", "kek"] as const;
export type SecretKind = (typeof SECRET_KINDS)[number];

export interface SecretJobRef {
  id: Uuid;
  state: string;
  finishedAt?: Instant | null;
  requestedAt?: Instant | null;
  errorCode?: string | null;
}

export interface SecretItem {
  kind: SecretKind | string;
  configured: boolean;
  /** settings = saved through the application settings; job = a secret.rotate job of the host agent. */
  method: "settings" | "job" | string;
  fourEyes: boolean;
  /** null = not rotated since installation. */
  lastRotatedAt: Instant | null;
  lastRotatedByName: string | null;
  lastJob?: SecretJobRef | null;
  openJob?: SecretJobRef | null;
  /** agent: "k-…", kek: the current key id. */
  keyId?: string | null;
  pendingApproval?: { id: Uuid; requestedByName: string | null; requestedAt: Instant | null; expiresAt: Instant | null } | null;
}

export const SECRET_PURPOSES = [
  "app-setting-mail",
  "app-setting-maw",
  "setup-draft",
  "ops-offsite",
  "mfa-secret",
  "person-data-key",
  "support-tracking-token",
  "erasure-ledger",
] as const;

export interface KekValueCount {
  purpose: string;
  total: number;
  /** Sealed with the current key. */
  current: number;
  /** Sealed with another (older) key. */
  other: number;
  /** Erased persons' keys (crypto-shredded). */
  shredded: number;
}

export interface KekInfo {
  currentKid: string | null;
  sealingKid: string | null;
  nextKid: string | null;
  retired: { kid: string; retiredAt: Instant | null }[] | null;
  macGraceDays: number | null;
  values: KekValueCount[] | null;
}

/** `GET secrets`. */
export interface SecretsOverview extends OpsBase {
  policy: { fourEyes: boolean; operators: number } | null;
  items: SecretItem[];
  kek: KekInfo | null;
  /** Typed confirmation words per operation (tr, en, az). */
  confirmation: { kek?: string[] | null } | null;
  institutionShortName: string | null;
}

/* ---------- hardening audit, break-glass record, migration package (O7) ---------- */

/** Error of an agent call in the O7 answers ({code, message}; the other ops answers send the code only). */
export interface AgentCallError {
  code: string;
  message?: string | null;
}

export const HARDENING_STATUSES = ["fail", "warn", "skip", "pass"] as const;
export type HardeningStatus = (typeof HARDENING_STATUSES)[number];

export type HardeningOrigin = "user" | "schedule" | "cli";

export interface HardeningCounts {
  pass: number;
  warn: number;
  fail: number;
  skip: number;
}

export interface HardeningCheck {
  id: string;
  category: string;
  status: HardeningStatus | string;
  /** English, technical. */
  summary: string;
  facts?: Record<string, unknown> | null;
  /** English, technical. */
  remediation?: string | null;
  source: "agent" | "api" | string;
}

export interface HardeningRun {
  id: Uuid;
  ranAt: Instant;
  origin: HardeningOrigin | string;
  jobId: Uuid | null;
  agentJobId: string | null;
  newFailures: string[];
  counts: HardeningCounts;
  checks: HardeningCheck[];
}

export interface HardeningHistoryItem {
  id: Uuid;
  ranAt: Instant;
  origin: HardeningOrigin | string;
  counts: Partial<HardeningCounts> | null;
  newFailures: string[] | null;
}

export interface HardeningAcknowledgement {
  checkId: string;
  subject: string;
  acknowledgedAt: Instant | null;
  note: string | null;
  acknowledgedByName: string | null;
}

export interface BreakGlassEvent {
  id: Uuid;
  kind: "MFA_RESET" | string;
  occurredAt: Instant | null;
  actor: string | null;
  jobId: string | null;
  reason: string | null;
  notifiedAt: Instant | null;
  targetName: string | null;
}

/** `GET hardening` (break-glass list included; the acknowledge answer omits it). */
export interface HardeningOverview {
  agentConfigured: boolean;
  agentError?: AgentCallError | null;
  latest: HardeningRun | null;
  history: HardeningHistoryItem[];
  leftovers?: { keyCopies?: string[] | null; secretSnapshots?: string[] | null } | null;
  prune?: Record<string, unknown> | null;
  /** When `sudo ultra audit` last collected the host facts (ssh, firewall, host ports, clock). */
  hostFactsAt?: Instant | null;
  /** Ops job id of an open audit. */
  running: Uuid | null;
  acknowledgements: HardeningAcknowledgement[];
  breakGlass?: BreakGlassEvent[];
}

/** `GET migration`. */
export interface MigrationOverview {
  agentConfigured: boolean;
  agentError?: AgentCallError | null;
  agent?: {
    /** Present when this installation was itself restored from a package. */
    imported?: Record<string, unknown> | null;
    pending?: Record<string, unknown> | null;
    artifactTtlHours?: number | null;
  } | null;
  exports: OpsJob[];
  /** Ops job id of an open export request. */
  open: Uuid | null;
  /** Typed confirmation words (tr, en, az). */
  confirmation: string[];
  passphraseMin: number;
  shortName: string | null;
}
