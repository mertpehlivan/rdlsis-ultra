/**
 * DTOs of the F8 operations endpoints: researcher CV extensions (Ş3–Ş5), support desk, anonymous
 * contact form, bulk e-mail, e-mail and notification preferences, notifications and backup status.
 * Read models built with Rows.camel deliver timestamps as ISO text or epoch millis (SqlInstant).
 */
import type { AgentBackups, DrillSummary, ErasureLedger, OffsiteSummary } from "./system-types";
import type { Instant, LocalDate, LocalizedText, SqlInstant, Uuid } from "./types";

/* ---------- CV: contact (Ş4), employment history (Ş3), language skills (Ş5) ---------- */

export interface CvContact {
  phone: string | null;
  office: string | null;
  website: string | null;
  contactPublic: boolean;
}

export type ContactInput = CvContact;

export interface Employment {
  id: Uuid;
  version: number;
  employerName: string;
  employerRor: string | null;
  countryCode: string | null;
  positionTitle: string | null;
  sectorCode: string | null;
  startYear: number | null;
  startMonth: number | null;
  endYear: number | null;
  endMonth: number | null;
  /** T4 gaps (optional so that an older API without them still parses). */
  department?: string | null;
  /** Code of the duty_category list. */
  dutyCategory?: string | null;
  /** Code of the institution_type list. */
  institutionType?: string | null;
  description?: string | null;
  universityStaff?: boolean | null;
}

/** `version` is required when updating an entry (409 stale_version when it is out of date). */
export type EmploymentInput = Omit<Employment, "id" | "version"> & { version?: number };

export const CEFR_LEVELS = ["A1", "A2", "B1", "B2", "C1", "C2"] as const;
export type CefrLevel = (typeof CEFR_LEVELS)[number];
export const LANGUAGE_SKILLS = ["reading", "writing", "speaking", "listening"] as const;
export type LanguageSkillKind = (typeof LANGUAGE_SKILLS)[number];

export interface LanguageSkill {
  id: Uuid;
  version: number;
  languageCode: string;
  nativeSpeaker: boolean;
  reading: CefrLevel | null;
  writing: CefrLevel | null;
  speaking: CefrLevel | null;
  listening: CefrLevel | null;
  examCode: string | null;
  examScore: string | null;
  examDate: LocalDate | null;
  /** Free-text test session, e.g. "Spring 2024" (optional for older APIs). */
  examPeriod?: string | null;
}

/** `version` is required when updating an entry (409 stale_version when it is out of date). */
export type LanguageInput = Omit<LanguageSkill, "id" | "version"> & { version?: number };

/** T4 research area: free text per locale, keywords and an optional OECD FORD code (list research_field). */
export interface ResearchArea {
  id: Uuid;
  version: number;
  area: LocalizedText;
  subArea: LocalizedText | null;
  keywords: string[];
  classificationCode: string | null;
  sortOrder: number;
}

export interface ResearchAreaInput {
  area: LocalizedText;
  subArea: LocalizedText | null;
  keywords: string[];
  classificationCode: string | null;
  sortOrder?: number | null;
  version?: number;
}

/** M7: public profile and section visibility (contact visibility is saved with the contact details). */
export interface PersonVisibility {
  publicProfile: boolean;
  employmentPublic: boolean;
  languagesPublic: boolean;
  researchAreasPublic: boolean;
  contactPublic: boolean;
}

/** PUT …/visibility: null / omitted keeps the stored value. */
export type VisibilityInput = Partial<Omit<PersonVisibility, "contactPublic">>;

export interface PersonCv {
  personId: Uuid;
  contact: CvContact;
  employment: Employment[];
  languageSkills: LanguageSkill[];
  researchAreas?: ResearchArea[];
  visibility?: PersonVisibility;
  /** Content version of the profile photo (first 12 hex digits of its SHA-256); null without a photo. */
  photoVersion?: string | null;
}

/* ---------- support ---------- */

export const TICKET_STATUSES = ["OPEN", "IN_PROGRESS", "WAITING_USER", "RESOLVED", "CLOSED"] as const;
export type TicketStatus = (typeof TICKET_STATUSES)[number];
export const TICKET_PRIORITIES = ["LOW", "NORMAL", "HIGH", "URGENT"] as const;
export type TicketPriority = (typeof TICKET_PRIORITIES)[number];
export type TicketChannel = "PORTAL" | "CONTACT_FORM";
export type MessageAuthorKind = "REQUESTER" | "STAFF" | "SYSTEM";

/** Status changes the server accepts from each status (SupportTicket.TRANSITIONS). */
export const TICKET_TRANSITIONS: Record<TicketStatus, readonly TicketStatus[]> = {
  OPEN: ["IN_PROGRESS", "WAITING_USER", "RESOLVED", "CLOSED"],
  IN_PROGRESS: ["OPEN", "WAITING_USER", "RESOLVED", "CLOSED"],
  WAITING_USER: ["OPEN", "IN_PROGRESS", "RESOLVED", "CLOSED"],
  RESOLVED: ["OPEN", "CLOSED"],
  CLOSED: ["OPEN"],
};

export interface TicketMessage {
  id: Uuid;
  createdAt: Instant;
  authorKind: MessageAuthorKind;
  /** Staff views only. */
  authorUserId: Uuid | null;
  internal: boolean;
  body: string;
}

export interface TicketView {
  id: Uuid;
  reference: string;
  channel: TicketChannel;
  status: TicketStatus;
  priority: TicketPriority;
  categoryCode: string;
  subject: string;
  body: string;
  requesterName: string | null;
  /** Staff views only. */
  requesterEmail: string | null;
  requesterUserId: Uuid | null;
  assigneeUserId: Uuid | null;
  /** Staff views only: display name of the assignee. */
  assigneeName?: string | null;
  createdAt: Instant;
  updatedAt: Instant | null;
  slaDueAt: Instant | null;
  /** Staff views only (always false for requesters). */
  overdue: boolean;
  firstResponseAt: Instant | null;
  resolvedAt: Instant | null;
  closedAt: Instant | null;
  messages: TicketMessage[];
}

export interface TicketRow {
  id: Uuid;
  reference: string;
  status: TicketStatus;
  categoryCode: string;
  subject: string;
  createdAt: Instant;
  updatedAt: Instant | null;
}

export interface StaffTicketRow {
  id: Uuid;
  reference: string;
  channel: TicketChannel;
  status: TicketStatus;
  priority: TicketPriority;
  categoryCode: string;
  subject: string;
  requesterName: string | null;
  requesterEmail: string | null;
  assigneeUserId: Uuid | null;
  assigneeName?: string | null;
  createdAt: SqlInstant;
  updatedAt: SqlInstant | null;
  slaDueAt: SqlInstant | null;
  firstResponseAt: SqlInstant | null;
  overdue: boolean;
}

/** Support desk colleague (GET /admin/support/staff). */
export interface SupportStaffMember {
  id: Uuid;
  displayName: string;
}

/** Contact-form category of the institution (GET /public/contact/categories). */
export interface SupportCategory {
  code: string;
  label: string;
}

export interface StaffTicketQuery {
  status?: TicketStatus;
  /** "me", "none" or a user id. */
  assignee?: string;
  category?: string;
  overdue?: boolean;
  q?: string;
  page: number;
  size: number;
}

export interface ContactToken {
  token: string;
  issuedAt: Instant;
  minSeconds: number;
  maxSeconds: number;
}

export interface ContactRequest {
  token: string;
  /** Honeypot: always empty when a person fills the form. */
  website: string;
  name: string | null;
  email: string;
  categoryCode: string | null;
  subject: string;
  body: string;
  locale: string;
}

/* ---------- bulk e-mail ---------- */

export const CAMPAIGN_STATUSES = ["DRAFT", "SCHEDULED", "SENDING", "SENT", "CANCELLED"] as const;
export type CampaignStatus = (typeof CAMPAIGN_STATUSES)[number];
export const AUDIENCE_PERSON_STATUSES = ["ACTIVE", "LEFT"] as const;

export interface Audience {
  unitIds: Uuid[] | null;
  staffPositions: string[] | null;
  academicTitles: string[] | null;
  roles: string[] | null;
  personStatuses: string[] | null;
  hasAccount: boolean | null;
  hasOrcid: boolean | null;
}

export interface AudienceSampleRow {
  personId: Uuid;
  email: string;
  locale: string | null;
  name: string;
  hasAccount: boolean;
}

export interface AudiencePreview {
  count: number;
  sample: AudienceSampleRow[];
}

export const CAMPAIGN_METRICS = ["total", "pending", "queued", "sent", "failed", "skipped", "cancelled"] as const;
export type CampaignMetric = (typeof CAMPAIGN_METRICS)[number];

export interface Campaign {
  id: Uuid;
  version: number;
  name: string;
  category: string;
  status: CampaignStatus;
  subject: LocalizedText;
  bodyText: LocalizedText;
  bodyHtml: LocalizedText | null;
  audience: Audience;
  ratePerMinute: number | null;
  effectiveRatePerMinute: number;
  scheduledAt: Instant | null;
  startedAt: Instant | null;
  finishedAt: Instant | null;
  recipientsTotal: number | null;
  createdAt: Instant;
  /** Delivery counts (list and detail views). */
  metrics: Partial<Record<CampaignMetric, number>> | null;
}

export interface CampaignInput {
  name: string;
  subject: LocalizedText;
  bodyText: LocalizedText;
  bodyHtml: LocalizedText | null;
  audience: Audience;
  ratePerMinute: number | null;
}

export const RECIPIENT_STATUSES = ["PENDING", "QUEUED", "SKIPPED", "CANCELLED"] as const;
export type RecipientStatus = (typeof RECIPIENT_STATUSES)[number];

export interface CampaignRecipient {
  id: Uuid;
  email: string;
  locale: string | null;
  givenName: string | null;
  familyName: string | null;
  status: RecipientStatus;
  /** Outbox state once queued: PENDING, SENT, FAILED… */
  delivery: string | null;
  attempts: number | null;
  sentAt: SqlInstant | null;
  queuedAt: SqlInstant | null;
}

/* ---------- e-mail preferences ---------- */

export const MAIL_CATEGORIES = ["announcements", "notifications", "digest", "statistics"] as const;
export type MailCategory = (typeof MAIL_CATEGORIES)[number];

export interface EmailPreferences {
  email: string;
  subscribed: Partial<Record<MailCategory, boolean>>;
}

export interface UnsubscribeInfo {
  /** Masked address (a***@example.org). */
  email: string;
  /** A category or "all". */
  category: string;
  unsubscribed: boolean;
}

/* ---------- notifications ---------- */

export const NOTIFICATION_TYPES = [
  "INBOX_PENDING",
  "COAUTHOR_CONFIRMATION",
  "PARTICIPANT_CONFIRMATION",
  "HARVEST_FINISHED",
  "HARVEST_FAILED",
  "SUPPORT_REPLY",
  "SUPPORT_ASSIGNED",
  "SUPPORT_NEW_TICKET",
  "SUPPORT_REQUESTER_REPLIED",
  "REPORT_READY",
  "JOIN_REQUEST",
  "OPS_JOB_DONE",
  "OPS_JOB_FAILED",
  "OPS_APPROVAL_REQUESTED",
  "OPS_UPDATE_AVAILABLE",
  "OPS_CERT_EXPIRING",
  "OPS_CERT_RENEWAL_STUCK",
  "OPS_HARDENING_FAILED",
  "OPS_BREAK_GLASS",
] as const;
export type NotificationType = (typeof NOTIFICATION_TYPES)[number];

export interface NotificationItem {
  id: Uuid;
  type: string;
  payload: Record<string, unknown> | null;
  /** Locale-less panel path chosen by the server (e.g. "/panel/support/{id}"), or null. */
  link: string | null;
  createdAt: SqlInstant;
  readAt: SqlInstant | null;
  /** Server-rendered sentence in the account language (fallback). */
  text: string | null;
}

export interface NotificationPage {
  items: NotificationItem[];
  page: number;
  size: number;
  total: number;
  unread: number;
}

export interface NotificationChannel {
  inApp: boolean;
  email: boolean;
}

export const DIGEST_OPTIONS = ["DAILY", "WEEKLY", "OFF"] as const;
export type DigestOption = (typeof DIGEST_OPTIONS)[number];
export const STATS_DIGEST_OPTIONS = ["MONTHLY", "OFF"] as const;
export type StatsDigestOption = (typeof STATS_DIGEST_OPTIONS)[number];

export interface NotificationPreferences {
  types: Record<string, NotificationChannel>;
  digest: DigestOption;
  statsDigest: StatsDigestOption;
}

/* ---------- backups ---------- */

export interface BaseBackup {
  timestamp: string;
  takenAt: Instant | null;
  sizeBytes: number;
  files: number;
  manifestPresent: boolean;
  encrypted: boolean;
  schemaVersion: string | null;
}

export interface WalStatus {
  segments: number;
  newestSegment: string | null;
  newestAt: Instant | null;
  newestAgeSeconds: number | null;
  withinRpo: boolean;
}

export const BACKUP_WARNINGS = [
  "backup_dir_unreadable",
  "last_backup_failed",
  "no_base_backup",
  "base_backup_stale",
  "latest_manifest_missing",
  "no_wal_archive",
  "wal_archive_stale",
] as const;

export interface BackupStatus {
  configured: boolean;
  readable: boolean;
  latest: string | null;
  latestAt: Instant | null;
  latestAgeSeconds: number | null;
  lastRunFailed: boolean;
  lastFailedAt: Instant | null;
  baseBackups: BaseBackup[];
  wal: WalStatus | null;
  rpoTargetSeconds: number;
  warnings: string[];
  /** Ops module (optional for older APIs): host agent configured, its configuration problem / last error. */
  agentConfigured?: boolean;
  agentConfigProblem?: string | null;
  agentError?: string | null;
  /** The host agent's authoritative list (GET /v1/backups verbatim). */
  agent?: AgentBackups | null;
  /** O4 (optional for older APIs): offsite target summary and copy state per backup. */
  offsite?: OffsiteSummary | null;
  /** O4: automatic restore drill schedule and the last result. */
  drills?: DrillSummary | null;
  /** O4: KVKK erasure ledger outside the database. */
  erasureLedger?: ErasureLedger | null;
  /** Backup retention in days (BACKUP_RETENTION_DAYS), if the API reports it; bounds how long erased data stays in backups. */
  retentionDays?: number | null;
}
