/**
 * Configuration (O3): infrastructure settings document, application settings, settings package and the
 * setup wizard drafts. Contract: docs/spec/agent-protocol.md §5.5, §9.7, §9.8.
 */
import { ACME_CAS, ALL_TLS_MODES, CUSTOM_TLS_MODE, RESOURCE_SERVICES, TLS_MODES } from "@/lib/config-settings";
import type { OpsJob } from "./system-types";
import type { Instant, SettingsData } from "./types";

/* ---------- infrastructure settings document (rdlultra.settings/v1, §5.5) ---------- */

export { ACME_CAS, ALL_TLS_MODES, CUSTOM_TLS_MODE, RESOURCE_SERVICES, TLS_MODES };

export type TlsMode = (typeof TLS_MODES)[number];

export type AcmeCa = (typeof ACME_CAS)[number];

export type ResourceService = (typeof RESOURCE_SERVICES)[number];

export interface ResourceLimit {
  memory: string;
  cpus: number;
}

export interface SiteSettings {
  domain: string;
  additionalDomains: string[];
  ipAccess: boolean;
}

export interface TlsSettings {
  /** acme | internal | external | custom (O6); kept as string so an unknown mode survives a round trip. */
  mode: string;
  acmeEmail: string;
  acmeCa: string;
  acmeDirectory: string;
  acmeCaRoot: string;
  trustedProxies: string[];
  /** O6, mode custom: SHA-256 of the uploaded certificate staged on the host ("" otherwise; absent in older documents). */
  customCertSha256?: string;
  /** O6, mode custom: optional CA root (PEM) the chain is verified against ("" otherwise). */
  customCaRoot?: string;
}

export interface InfraSettings {
  site: SiteSettings;
  tls: TlsSettings;
  proxy: { httpProxy: string; noProxy: string };
  backup: { time: string; retentionDays: number };
  resources: Record<string, ResourceLimit>;
}

/* ---------- render / preview ---------- */

export const RENDER_FILE_ACTIONS = ["create", "update", "delete", "unchanged"] as const;

export interface RenderFile {
  path: string;
  action: string;
  sha256?: string | null;
  diff?: string | null;
}

export interface RenderCheck {
  name: string;
  ok: boolean;
  detail?: string | null;
}

export interface RenderProblem {
  /** Document path, e.g. "site.domain", "resources.api.memory"; empty for caddy_invalid / compose_invalid. */
  field: string;
  code: string;
  detail?: string | null;
}

/** `POST /v1/config/render` verbatim. */
export interface ConfigRender {
  valid: boolean;
  settingsVersion: number;
  baseSha256: string;
  files: RenderFile[];
  services: string[];
  checks: RenderCheck[];
  problems: RenderProblem[];
}

/** `POST config/preview` and `POST setup/site/preview`. */
export interface ConfigPreview {
  version: number;
  render: ConfigRender;
}

/* ---------- versions ---------- */

export const CONFIG_VERSION_STATES = ["INSTALLED", "APPLYING", "APPLIED", "SUPERSEDED", "ROLLED_BACK", "FAILED"] as const;
export const CONFIG_SOURCES = ["install", "panel", "setup", "revert", "import", "adopted"] as const;

export interface ConfigVersion {
  version: number;
  state: string;
  source: string | null;
  reason: string | null;
  createdAt: Instant | null;
  createdByName: string | null;
  appliedAt: Instant | null;
  jobId: string | null;
  jobState: string | null;
  errorCode: string | null;
  revertOf: number | null;
  summary: { domain: string | null; tlsMode: string | null; ipAccess: boolean | null } | null;
  /** Present on `active`, `GET config/history/{version}`. */
  settings?: InfraSettings | null;
}

/** `GET /v1/config` of the agent, verbatim. */
export interface AgentConfig {
  settingsVersion: number;
  source: string;
  appliedAt?: Instant | null;
  jobId?: string | null;
  settings: InfraSettings;
  baseSha256: string;
  host?: { serverIp?: string | null } | null;
  templates?: string | null;
}

/** `GET config`. */
export interface ConfigOverview {
  agentConfigured: boolean;
  agentError?: string | null;
  active: ConfigVersion | null;
  agent: AgentConfig | null;
  drift: boolean;
  pending: ConfigVersion | null;
  defaults: InfraSettings;
  host: { serverIp: string | null } | null;
}

export interface ConfigApplyInput {
  settings: InfraSettings;
  expectSha256: string;
  reason: string;
  revertOf?: number;
}

/** `202 POST config/apply`. */
export interface ConfigApplyResult {
  version: number;
  job: OpsJob;
}

export interface ConfigHistoryPage {
  items: ConfigVersion[];
  page: number;
  size: number;
  total: number;
}

/** `result` of a `config.apply` job (§5.5): success or rollback. */
export interface ConfigApplyJobResult {
  settingsVersion?: number | null;
  files?: string[] | null;
  services?: string[] | null;
  probes?: { url: string; ok: boolean; detail?: string | null }[] | null;
  durationSeconds?: number | null;
  rolledBack?: boolean | null;
  cause?: string | null;
  restoredVersion?: number | null;
}

/* ---------- application settings (§9.7) ---------- */

export const MAIL_SECURITIES = ["starttls", "tls", "none"] as const;
export type MailSecurity = (typeof MAIL_SECURITIES)[number];

export const MFA_POLICIES = ["privileged", "all"] as const;
export type MfaPolicy = (typeof MFA_POLICIES)[number];

interface SettingMeta {
  version?: number | null;
  updatedAt?: Instant | null;
  updatedByName?: string | null;
  source?: string | null;
}

export interface MailSettings extends SettingMeta {
  host: string | null;
  port: number | null;
  security: string | null;
  username: string | null;
  from: string | null;
  passwordSet: boolean;
}

export interface MawSettings extends SettingMeta {
  baseUrl: string | null;
  apiKeySet: boolean;
}

export interface GeneralSettings extends SettingMeta {
  publicBaseUrl: string | null;
  sessionIdleMinutes: number | null;
  mfaPolicy: string | null;
}

/** `GET settings/app`. */
export interface AppSettings {
  mail: MailSettings;
  maw: MawSettings;
  general: GeneralSettings;
  /** The current site address (https://domain or https://serverIp). */
  siteUrl: string | null;
}

/** `password` absent/null = keep the stored one, "" = remove it. */
export interface MailInput {
  host: string;
  port: number;
  security: MailSecurity;
  username?: string | null;
  password?: string | null;
  from: string;
  reason?: string | null;
}

export interface MawInput {
  baseUrl: string;
  /** Absent/null = keep, "" = remove. */
  apiKey?: string | null;
  reason?: string | null;
}

export interface GeneralInput {
  publicBaseUrl: string;
  sessionIdleMinutes: number;
  mfaPolicy: MfaPolicy;
  reason?: string | null;
}

export interface MailTestResult {
  ok: boolean;
  code: string;
  detail?: string | null;
  durationMs?: number | null;
}

export interface MawTestResult {
  ok: boolean;
  code: string;
  status?: string | null;
  schemaVersion?: string | number | null;
  detail?: string | null;
  durationMs?: number | null;
}

/* ---------- settings package (§9.7) ---------- */

export interface SettingsPackageApplication {
  mail?: { host?: string | null; port?: number | null; security?: string | null; username?: string | null; from?: string | null } | null;
  maw?: { baseUrl?: string | null } | null;
  general?: { publicBaseUrl?: string | null; sessionIdleMinutes?: number | null; mfaPolicy?: string | null } | null;
}

export interface SettingsPackage {
  payload: {
    format: number;
    kind: string;
    minAppVersion?: string | null;
    exportedAt?: Instant | null;
    sourceInstitution?: string | null;
    infrastructure?: InfraSettings | null;
    application?: SettingsPackageApplication | null;
    secretsExcluded?: string[] | null;
  };
  checksum: string;
}

/** `POST config/import` — nothing is saved. */
export interface ConfigImportAnalysis {
  checksumValid: boolean;
  formatSupported: boolean;
  infrastructure: InfraSettings | null;
  application: SettingsPackageApplication | null;
  warnings: string[] | null;
}

/* ---------- setup wizard (§9.8) ---------- */

/** Wizard steps: 0 token · 1 institution · 2 domain & TLS · 3 e-mail · 4 MAW · 5 backup · 6 admin · 7 catalogue · 8 summary. */
export const SETUP_LAST_DRAFT_STEP = 6;
export const SETUP_SECTIONS = ["institution", "site", "mail", "maw", "backup", "offsite"] as const;
export type SetupSection = (typeof SETUP_SECTIONS)[number];
/** Sections that may be marked skipped. */
export const SETUP_SKIPPABLE: readonly SetupSection[] = ["mail", "maw", "offsite"];

export interface SetupCheck {
  ok: boolean;
  skipped?: boolean | null;
  at?: Instant | null;
  detail?: string | null;
  jobId?: string | null;
}

export interface SetupOffsiteDraft {
  kind: "s3" | "sftp";
  s3?: { endpoint?: string; region?: string; bucket?: string; prefix?: string; pathStyle?: boolean } | null;
  sftp?: { host?: string; port?: number; username?: string; path?: string; hostKey?: string } | null;
  retentionDays: number;
  /** Write-only (sealed on the server); never returned. */
  secrets?: { accessKeyId?: string; secretAccessKey?: string; password?: string; privateKey?: string };
  /** Returned instead of the secrets. */
  secretsSet?: { accessKeyId?: boolean; secretAccessKey?: boolean; password?: boolean; privateKey?: boolean } | null;
}

export interface SetupDraftData {
  institution?: SettingsData | null;
  site?: { site: SiteSettings; tls: TlsSettings } | null;
  mail?: {
    host?: string | null;
    port?: number | null;
    security?: string | null;
    username?: string | null;
    from?: string | null;
    /** Write-only. */
    password?: string | null;
    passwordSet?: boolean | null;
  } | null;
  maw?: { baseUrl?: string | null; apiKey?: string | null; apiKeySet?: boolean | null } | null;
  backup?: { time: string; retentionDays: number; offsite?: SetupOffsiteDraft | null } | null;
}

/** `POST setup/draft` and `PUT setup/draft`. */
export interface SetupDraft {
  step: number;
  skipped: string[];
  data: SetupDraftData;
  checks: Record<string, SetupCheck>;
  host: { serverIp: string | null; siteUrl: string | null; agentConfigured: boolean } | null;
  infra: { version: number; settings: InfraSettings } | null;
}

export interface SetupDraftUpdate {
  token: string;
  step: number;
  section?: SetupSection;
  /** Keyed like the `data` of the answer: `{ [section]: value }`. */
  data?: SetupDraftData;
  skip?: boolean;
}

export interface RorItem {
  id: string;
  name: string;
  names?: { tr?: string | null; en?: string | null; az?: string | null } | null;
  acronym?: string | null;
  country?: string | null;
}

export interface DnsCheckResult {
  domain: string;
  addresses: string[];
  /** The server address and the address the browser used (one or several). */
  expected: string[] | string | null;
  matches: boolean;
}

/** `POST setup/job` (only jobs of origin setup). */
export interface SetupJob {
  id: string;
  type: string;
  state: string;
  steps: { name: string; status: string }[] | null;
  errorCode: string | null;
  errorDetail: string | null;
  result: Record<string, unknown> | null;
}

export interface SetupSummary {
  checks: Record<string, SetupCheck>;
  siteUrl: string | null;
  firstBackup: { jobId: string; state: string } | null;
  configJob: { jobId: string; state: string } | null;
}
