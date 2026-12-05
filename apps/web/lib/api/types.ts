/**
 * Hand-written DTOs for the F0 endpoints (apps/api controllers). Isolated here so an
 * OpenAPI → orval generated client can replace them without touching feature code.
 */

import type { CvContact, Employment, LanguageSkill, PersonVisibility, ResearchArea } from "./ops-types";

export type LocaleCode = "tr" | "en" | "az";
export const LOCALE_CODES: readonly LocaleCode[] = ["tr", "en", "az"];
export type Uuid = string;
/** ISO-8601 instant, e.g. 2026-11-05T10:15:00Z */
export type Instant = string;
/** ISO-8601 local date, e.g. 2026-11-05 */
export type LocalDate = string;

export interface LocalizedText {
  tr: string | null;
  en: string | null;
  az: string | null;
}

export interface Page<T> {
  items: T[];
  page: number;
  size: number;
  total: number;
}

/* ---------- identity / auth ---------- */

export interface GrantView {
  permission: string;
  scopeUnitId: Uuid | null;
}

export interface Me {
  authenticated: boolean;
  id: Uuid | null;
  email: string | null;
  displayName: string | null;
  locale: string | null;
  personId: Uuid | null;
  mfaEnabled: boolean;
  mfaVerified: boolean;
  /** MFA must be set up (privileged permissions, or every account under the `all` MFA policy): banner/redirect. */
  mfaSetupRequired: boolean;
  /** Whether MFA enrolment needs an enrolment token (§9.7); older APIs omit it → fall back to mfaSetupRequired. */
  mfaTokenRequired?: boolean;
  grants: GrantView[];
}

export type AuthenticatedMe = Me & { authenticated: true; id: Uuid; email: string; displayName: string };

export type LoginStatus = "AUTHENTICATED" | "MFA_REQUIRED";

export interface LoginResult {
  status: LoginStatus;
}

export interface LoginRequest {
  email: string;
  password: string;
}

export interface MfaSetup {
  secret: string;
  otpauthUri: string;
}

/** POST /auth/mfa/setup: password re-authentication; privileged accounts also need an enrolment token (M5). */
export interface MfaSetupRequest {
  password: string;
  enrolmentToken?: string | null;
}

/** Administrator-issued one-time MFA enrolment token (shown once). */
export interface MfaEnrolmentToken {
  token: string;
  expiresAt: Instant;
}

export interface TokenPasswordRequest {
  token: string;
  password: string;
}

export interface ChangePasswordRequest {
  currentPassword: string;
  newPassword: string;
}

/* ---------- platform ---------- */

export type RegionProfile = "TR" | "AZ";

export interface SettingsData {
  name: LocalizedText;
  shortName: string | null;
  rorId: string | null;
  countryCode: string;
  regionProfile: RegionProfile;
  defaultLocale: LocaleCode;
  requiredLocales: LocaleCode[];
  fallbackChain: LocaleCode[];
  primaryColor: string | null;
  publicBaseUrl: string | null;
  contactEmail: string | null;
  nameVariants: string[] | null;
  /** Public profile of NEW people (M7); null keeps the stored value. Optional for older APIs. */
  publicProfileDefault?: boolean | null;
}

export interface Institution extends SettingsData {
  logoUrl: string | null;
}

export interface PublicConfig {
  setupCompleted: boolean;
  institution: Institution | null;
  supportedLocales: string[];
  capabilities: Record<string, boolean>;
}

/* ---------- setup ---------- */

export interface SetupStatus {
  completed: boolean;
}

export interface SetupCompleteRequest {
  token: string;
  institution: SettingsData;
  admin: { email: string; displayName: string; password: string };
}

/** Default catalogue installed right after setup (T1); a failure does not undo the setup. */
export interface SetupCatalogueReport {
  region: string;
  installed: number;
  skipped: number;
  failed: string[];
  /** Problem code when the installation failed as a whole (e.g. catalogue_install_failed). */
  error: string | null;
}

export interface SetupResult {
  completed: boolean;
  catalogue: SetupCatalogueReport | null;
  /** One-time MFA enrolment token of the first administrator (shown once). */
  adminMfaEnrolmentToken: string | null;
  /** O3 (§9.8): one-time ticket for summary / job / first-backup (valid 2 h; memory only). */
  finishTicket?: string | null;
  /** Wizard checks (dns, tls, smtp, maw, offsite) as recorded in the draft. */
  checks?: Record<string, { ok: boolean; skipped?: boolean | null; at?: Instant | null; detail?: string | null; jobId?: string | null }> | null;
  siteUrl?: string | null;
  /** config.apply started for the backup policy of the draft (null when unchanged). */
  configJobId?: string | null;
}

/* ---------- user administration ---------- */

export type UserStatus = "INVITED" | "ACTIVE" | "DISABLED";
export const USER_STATUSES: readonly UserStatus[] = ["INVITED", "ACTIVE", "DISABLED"];

export interface AdminUser {
  id: Uuid;
  version: number;
  email: string;
  displayName: string;
  locale: string;
  status: UserStatus;
  personId: Uuid | null;
  mfaEnabled: boolean;
  lastLoginAt: Instant | null;
}

export interface UserSummary {
  id: Uuid;
  email: string;
  displayName: string;
  locale: string;
  status: UserStatus;
  personId: Uuid | null;
  mfaEnabled: boolean;
}

export interface InviteRequest {
  email: string;
  displayName: string;
  locale: LocaleCode;
}

export interface UpdateUserRequest {
  displayName: string;
  locale: string;
  status: UserStatus;
  version: number;
}

export interface BulkStatusRequest {
  ids: Uuid[];
  status: UserStatus;
  reason: string;
}

/* ---------- access ---------- */

export interface PermissionInfo {
  code: string;
  privileged: boolean;
}

export interface Role {
  id: Uuid;
  version: number;
  code: string;
  name: LocalizedText;
  description: LocalizedText | null;
  systemRole: boolean;
  permissions: string[];
}

export interface RoleInput {
  code: string;
  name: LocalizedText;
  description: LocalizedText | null;
  permissions: string[];
}

/** PUT /admin/access/roles/{code}: the code is the path, never part of the body. */
export interface RoleUpdate {
  version?: number;
  name: LocalizedText;
  description: LocalizedText | null;
  permissions: string[];
}

export type AssignmentSource ="MANUAL" | "APPOINTMENT" | "SETUP";

export interface RoleAssignment {
  id: Uuid;
  userId: Uuid;
  roleCode: string;
  scopeUnitId: Uuid | null;
  validFrom: LocalDate;
  validTo: LocalDate | null;
  source: AssignmentSource;
  reason: string | null;
}

export interface AssignmentInput {
  userId: Uuid;
  roleCode: string;
  scopeUnitId: Uuid | null;
  validFrom: LocalDate;
  validTo: LocalDate | null;
  reason: string;
}

/* ---------- audit ---------- */

export interface AuditEvent {
  id: Uuid;
  occurredAt: Instant;
  actorUserId: Uuid | null;
  onBehalfOfUser: Uuid | null;
  action: string;
  entityType: string;
  entityId: string | null;
  subjectPersonId: Uuid | null;
  changes: Record<string, unknown> | null;
  changesErased: boolean;
  reason: string | null;
}

export interface UserRef {
  id: Uuid;
  email: string;
  displayName: string;
}

export interface AuditQuery {
  entityType?: string;
  entityId?: string;
  actor?: Uuid;
  action?: string;
  from?: Instant;
  to?: Instant;
  page?: number;
  size?: number;
}

/* ---------- reference data ---------- */

export interface RefOption {
  code: string;
  label: string;
  parentCode: string | null;
}

export interface RefList {
  code: string;
  version: number;
  name: LocalizedText;
  description: LocalizedText | null;
  hierarchical: boolean;
  systemList: boolean;
}

export interface RefItem {
  listCode: string;
  code: string;
  parentCode: string | null;
  sortOrder: number;
  active: boolean;
  region: RegionProfile | null;
  labels: LocalizedText;
  meta: Record<string, unknown> | null;
}

export interface RefItemInput {
  code: string;
  parentCode: string | null;
  sortOrder: number;
  active: boolean;
  region: RegionProfile | null;
  labels: LocalizedText;
  meta: Record<string, unknown> | null;
}

/* ---------- organisation ---------- */

export interface OrgUnit {
  id: Uuid;
  version: number;
  publicId: string;
  slug: string;
  code: string | null;
  name: LocalizedText;
  shortName: LocalizedText | null;
  unitType: string;
  parentId: Uuid | null;
  path: string;
  sortOrder: number;
  validFrom: LocalDate | null;
  validTo: LocalDate | null;
  yoksisId: string | null;
  website: string | null;
  email: string | null;
}

export interface UnitInput {
  name: LocalizedText;
  shortName: LocalizedText | null;
  code: string | null;
  sortOrder: number;
  yoksisId: string | null;
  website: string | null;
  email: string | null;
  validFrom: LocalDate | null;
}

/* ---------- people ---------- */

export type PersonStatus = "ACTIVE" | "LEFT" | "ERASED";
export const PERSON_STATUSES: readonly PersonStatus[] = ["ACTIVE", "LEFT", "ERASED"];

export interface PersonRow {
  id: Uuid;
  publicId: string;
  slug: string;
  givenName: string;
  familyName: string;
  email: string | null;
  status: PersonStatus;
  publicProfile: boolean;
  lastUserEditAt: Instant | null;
}

export interface Affiliation {
  id: Uuid;
  unitId: Uuid;
  staffPosition: string;
  primary: boolean;
  ftePercent: number;
  startDate: LocalDate;
  /** The start date was reconstructed (e.g. migrated records without a documented date). */
  startDateEstimated?: boolean;
  endDate: LocalDate | null;
  /** Code of the employment_type list (optional for older APIs). */
  employmentType?: string | null;
  specialty?: string | null;
}

export interface AcademicTitle {
  id: Uuid;
  titleCode: string;
  /** Null when the conferral date is unknown. */
  conferredOn: LocalDate | null;
  field: string | null;
}

export interface Degree {
  id: Uuid;
  levelCode: string;
  field: string | null;
  /** Null when the awarding institution is unknown. */
  institutionName: string | null;
  institutionRor: string | null;
  countryCode: string | null;
  year: number | null;
  thesisTitle: string | null;
  /** T4 gaps (optional for older APIs). */
  facultyName?: string | null;
  departmentName?: string | null;
  startYear?: number | null;
  /** Code of the thesis_status list. */
  thesisStatus?: string | null;
  supervisorName?: string | null;
}

export interface Appointment {
  id: Uuid;
  positionCode: string;
  unitId: Uuid;
  startDate: LocalDate;
  endDate: LocalDate | null;
  acting: boolean;
}

export type IdentifierVerification = "SELF" | "ADMIN" | "SOURCE" | "ORCID_OAUTH";

export interface PersonIdentifier {
  id: Uuid;
  scheme: string;
  value: string;
  verification: IdentifierVerification;
  source: string | null;
}

export interface PersonDetail {
  id: Uuid;
  version: number;
  publicId: string;
  slug: string;
  givenName: string;
  familyName: string;
  patronymic: string | null;
  nameVariants: string[] | null;
  email: string | null;
  gender: string | null;
  birthYear: number | null;
  biography: LocalizedText | null;
  researchInterests: LocalizedText | null;
  status: PersonStatus;
  publicProfile: boolean;
  mawExternalRef: string | null;
  mawResearcherId: number | null;
  affiliations: Affiliation[];
  titles: AcademicTitle[];
  degrees: Degree[];
  appointments: Appointment[];
  identifiers: PersonIdentifier[];
  /** Ş4 contact details (optional so an older API without the field still parses). */
  contact?: CvContact;
  employment?: Employment[];
  languageSkills?: LanguageSkill[];
  researchAreas?: ResearchArea[];
  visibility?: PersonVisibility;
  user: UserSummary | null;
}

export interface PersonInput {
  givenName: string;
  familyName: string;
  patronymic: string | null;
  manualVariants: string[] | null;
  email: string | null;
  gender: string | null;
  birthYear: number | null;
  biography: LocalizedText | null;
  researchInterests: LocalizedText | null;
  /** null on creation: the institution's publicProfileDefault applies (M7). */
  publicProfile: boolean | null;
  /** Ş4 contact details travel with the profile; omitting them would clear them. */
  phone: string | null;
  office: string | null;
  website: string | null;
  contactPublic: boolean;
}

export interface PeopleQuery {
  q?: string;
  unitId?: Uuid;
  status?: PersonStatus;
  page: number;
  size: number;
}

export interface PersonOption {
  id: Uuid;
  displayName: string;
  slug: string;
  unitId: Uuid | null;
  unitName: string | null;
  /** First 12 hex chars of the photo hash; null when the person has no photo. */
  photoVersion?: string | null;
}

/* ---------- form engine ---------- */

export const FIELD_TYPES = [
  "text",
  "localized_text",
  "textarea",
  "number",
  "boolean",
  "url",
  "email",
  "date",
  "date_range",
  "year",
  "academic_year",
  "money",
  "doi",
  "isbn",
  "issn",
  "orcid",
  "ref",
  "contributors",
  "person",
  "unit",
  "file",
  "tags",
  "sdg",
  "repeater",
] as const;
export type FieldType = (typeof FIELD_TYPES)[number];

export const CORE_KINDS = [
  "PUBLICATION",
  "PROJECT",
  "INTELLECTUAL_PROPERTY",
  "SUPERVISION",
  "TEACHING",
  "AWARD",
  "ACTIVITY",
] as const;
export type CoreKind = (typeof CORE_KINDS)[number];

export type DatePrecision = "year" | "month" | "day";

export type ConditionValue = string | number | boolean;

export interface Condition {
  field: string;
  values: ConditionValue[] | null;
}

export interface FieldDef {
  key: string;
  type: FieldType;
  label: LocalizedText | null;
  help: LocalizedText | null;
  required: boolean;
  requiredIf: Condition | null;
  visibleIf: Condition | null;
  core: string | null;
  list: string | null;
  multiple: boolean;
  precision: DatePrecision | null;
  allowOngoing: boolean;
  min: number | null;
  max: number | null;
  maxLength: number | null;
  pattern: string | null;
  hidden: boolean;
  fields: FieldDef[];
  /** ref only: the field offers (and the server accepts) only these codes of `list`; null = the whole list. */
  allowedCodes?: string[] | null;
  /** Applied by the server when the visible field is left empty; preselected in the form. */
  default?: unknown;
  /** The field always holds this value: hidden in the form, filled by the server (katalog §6.1). */
  fixedValue?: unknown;
}

export interface FormSection {
  key: string;
  label: LocalizedText | null;
  fields: string[];
}

export interface FormSchema {
  fields: FieldDef[];
  sections: FormSection[];
}

export interface PublishedForm {
  recordTypeCode: string;
  schemaVersion: number;
  schema: FormSchema;
}

export interface RecordTypeView {
  code: string;
  version: number;
  coreKind: CoreKind;
  groupCode: string;
  name: LocalizedText;
  description: LocalizedText | null;
  sortOrder: number;
  active: boolean;
  cardTemplate: Record<string, unknown> | null;
  publishedVersion: number | null;
  /** YÖKSİS export mapping; optional so an older API without the field still parses. */
  yoksisMapping?: Record<string, unknown> | null;
  /** Region the type belongs to (catalogue types); null = every region. */
  region?: RegionProfile | null;
  /** {"publicationTypes": [...], "fallback": bool}: where imported works of each type land. */
  sourceMapping?: SourceMapping | null;
  /** Label of groupCode from the record_group list (null when the group is not in it). */
  groupName?: LocalizedText | null;
  /** Display order of the group (null when unknown). */
  groupSortOrder?: number | null;
}

/** GET /forms/groups: record-type groups in display order (record_group reference list, admin-editable). */
export interface RecordGroup {
  code: string;
  name: LocalizedText;
  sortOrder: number;
}

/**
 * An old rdl-sis category that is not a storage type of its own but is still offered by its old name in the
 * "add record" menu (katalog §2.2): it opens `type` (or a chooser of types) with presets and an open section.
 */
export interface LegacyAlias {
  category: string;
  /** Menu group of the shortcut; defaults to the group of the owning type. */
  group?: string | null;
  name: LocalizedText;
  preset?: Record<string, unknown> | null;
  openSection?: string | null;
  /** Record-type codes to choose from (e.g. the five intellectual-property types). */
  chooser?: string[] | null;
}

export interface SourceMapping {
  publicationTypes?: string[];
  fallback?: boolean;
  legacyAliases?: LegacyAlias[];
  [key: string]: unknown;
}

export interface RecordTypeInput {
  groupCode: string;
  name: LocalizedText;
  description: LocalizedText | null;
  sortOrder: number;
  active: boolean;
  cardTemplate: Record<string, unknown> | null;
  /** null or omitted keeps the stored value (the API never clears these from a partial editor). */
  region?: RegionProfile | null;
  yoksisMapping?: Record<string, unknown> | null;
  sourceMapping?: SourceMapping | null;
}

export type TransformOpName = "rename" | "map" | "default" | "drop";

export interface TransformOp {
  op: TransformOpName;
  from?: string | null;
  to?: string | null;
  field?: string | null;
  mapping?: Record<string, unknown> | null;
  value?: unknown;
}

export type DefinitionStatus = "DRAFT" | "PUBLISHED" | "RETIRED";

export interface FormDefinition {
  id: Uuid;
  version: number;
  recordTypeCode: string;
  schemaVersion: number;
  status: DefinitionStatus;
  schema: FormSchema;
  transforms: TransformOp[] | null;
  changeNote: string | null;
  publishedAt: Instant | null;
  publishedBy: Uuid | null;
}

export interface SchemaProblem {
  path: string;
  code: string;
}

export interface CheckResult {
  schemaErrors: SchemaProblem[];
  compatibilityProblems: SchemaProblem[];
  recordsToMigrate: number;
}

export interface CatalogEntry {
  code: string;
  coreKind: CoreKind;
  groupCode: string;
  name: LocalizedText;
  description: LocalizedText | null;
  sortOrder: number;
  region: RegionProfile | null;
}

export interface InstallReport {
  installed: string[];
  skipped: string[];
  failures: Record<string, unknown>;
  referenceLists: string[];
}

/** .rdlpack content; opaque except for the parts the import wizard shows. */
export interface FormPack {
  payload: {
    format: number;
    minAppVersion: string | null;
    exportedAt: Instant | null;
    sourceInstitution: string | null;
    recordTypes: { code: string; coreKind: CoreKind; name: LocalizedText; schemaVersion: number }[];
    referenceLists: { code: string; items: unknown[] }[];
  };
  checksum: string;
}

export type PackTypeState = "NEW" | "SAME" | "DIFFERENT" | "CORE_KIND_CONFLICT";
export type TypeDecision = "SKIP" | "IMPORT_AS_DRAFT";
export type ListDecision = "SKIP" | "ADD_MISSING" | "ADD_AND_UPDATE_LABELS";

export interface PackAnalysis {
  checksumValid: boolean;
  formatSupported: boolean;
  types: { code: string; state: PackTypeState; incomingVersion: number }[];
  lists: { code: string; listExists: boolean; newItems: number; changedLabels: number }[];
}

export interface ImportResult {
  importedTypesAsDrafts: number;
  referenceListsTouched: number;
}

/* ---------- records (CV) ---------- */

export type Visibility = "PUBLIC" | "INSTITUTION" | "PRIVATE";
export const VISIBILITIES: readonly Visibility[] = ["PUBLIC", "INSTITUTION", "PRIVATE"];
export type Provenance = "MAW" | "MANUAL" | "ADMIN";
export type InstitutionMatch = "UNKNOWN" | "MATCHED" | "NOT_MATCHED" | "CONFIRMED" | "REJECTED";
export type RelationKind =
  | "VERSION_OF"
  | "CORRECTION_OF"
  | "RETRACTION_OF"
  | "PART_OF"
  | "DATA_FOR"
  | "TRANSLATION_OF";
export const RELATION_KINDS: readonly RelationKind[] = [
  "VERSION_OF",
  "CORRECTION_OF",
  "RETRACTION_OF",
  "PART_OF",
  "DATA_FOR",
  "TRANSLATION_OF",
];

/** Content text: {lang: original language, <iso code>: text, translationSource?: {...}}. */
export type ContentText = Record<string, unknown>;

export interface PublicationContributor {
  position: number;
  name: string;
  personId: Uuid | null;
  orcid: string | null;
  role: string | null;
  corresponding: boolean;
  confirmed: boolean;
  institutionMatch: InstitutionMatch;
}

export interface Publication {
  id: Uuid;
  publicId: string;
  version: number;
  recordTypeCode: string;
  schemaVersion: number;
  publicationType: string | null;
  title: ContentText | null;
  year: number | null;
  venue: string | null;
  data: Record<string, unknown>;
  contributors: PublicationContributor[];
  identifiers: { scheme: string; value: string }[];
  relations: { fromId: Uuid; toId: Uuid; kind: RelationKind }[];
  visibility: Visibility;
  source: string;
  retracted: boolean;
  provenance: Record<string, Provenance> | null;
  createdAt: Instant;
  updatedAt: Instant;
}

/* ---------- publication source data (MAW values, editable) ---------- */

export type SourceIdScheme = "wos" | "scopus" | "pmid" | "openalex";
export type SourceCitationKey = "WOS" | "SCOPUS" | "TRDIZIN" | "OPENALEX" | "SCHOLAR";
export type SourceQuartileKey = "JCR" | "SJR" | "SCOPUS_CITESCORE" | "TRDIZIN";
/** Citing-work categories of the academic incentive regulation (ATIF rows of its activity table). */
export type IncentiveCitationCategory =
  | "WOS_JOURNAL"
  | "FIELD_INDEX_JOURNAL"
  | "OTHER_INTL_JOURNAL"
  | "ULAKBIM_JOURNAL"
  | "INTL_BOOK"
  | "NATIONAL_BOOK";

export interface SourceCitation {
  citations: number | null;
  /** WoS only: citations in all Web of Science databases. */
  citationsAlt?: number | null;
}

export interface SourceQuartile {
  quartile: string | null;
  metricYear: number | null;
  value: number | null;
}

/** Values MAW delivers beyond the record form; the server marks the ones entered or corrected by hand. */
export interface SourceData {
  identifiers: Partial<Record<SourceIdScheme, string>>;
  citations: Partial<Record<SourceCitationKey, SourceCitation>>;
  quartiles: Partial<Record<SourceQuartileKey, SourceQuartile>>;
  indexes: string[];
  fwci: number | null;
  /** 0–1 (share of works cited less). */
  citationPercentile: number | null;
  authorCount: number | null;
  countries: string[] | null;
  /** Citing year ("2024") → incentive category → citations; entered by hand (MAW has no such breakdown). */
  incentiveCitations: Record<string, Partial<Record<IncentiveCitationCategory, number>>> | null;
}

export interface SourceDataView {
  version: number;
  fromMaw: boolean;
  syncedAt: Instant | null;
  current: SourceData;
  /** Last MAW values (null before the first sync or for works entered by hand). */
  source: SourceData | null;
  /** key ("citations.WOS", "quartile.JCR", "id.wos", "indexes", "fwci", …) → origin */
  provenance: Record<string, Provenance>;
  /** Index claims made in the record form ("Tarandığı dizinler"); edited there. */
  formIndexes: string[];
}

export interface RecordParticipant {
  position: number;
  name: string;
  personId: Uuid | null;
  orcid: string | null;
  role: string | null;
  confirmed: boolean;
}

export interface CvRecord {
  id: Uuid;
  publicId: string;
  version: number;
  recordTypeCode: string;
  coreKind: CoreKind;
  schemaVersion: number;
  data: Record<string, unknown>;
  participants: RecordParticipant[];
  visibility: Visibility;
  source: string;
  createdAt: Instant;
  updatedAt: Instant;
}

/** POST …/{id}/claim (H1): 200 CLAIMED when the slot matches by name or ORCID, 202 PENDING otherwise. */
export interface ClaimOutcome {
  status: "CLAIMED" | "PENDING";
  requestId: Uuid | null;
  matchedBy: "name" | "orcid" | null;
}

export type JoinRequestStatus = "PENDING" | "APPROVED" | "REJECTED";
export type JoinDirection = "incoming" | "outgoing";

export interface PublicationJoinRequest {
  id: Uuid;
  createdAt: Instant;
  /** Null for an outgoing request on a work the caller cannot read. */
  publicationId: Uuid | null;
  personId: Uuid;
  personName: string | null;
  position: number | null;
  status: JoinRequestStatus;
  title: ContentText | null;
}

export interface RecordJoinRequest {
  id: Uuid;
  createdAt: Instant;
  recordId: Uuid | null;
  personId: Uuid;
  personName: string | null;
  position: number | null;
  status: JoinRequestStatus;
}

/* ---------- ingestion (MAW) ---------- */

export type RejectReason = "NOT_MINE" | "DUPLICATE" | "WRONG_DATA" | "OTHER";
export const REJECT_REASONS: readonly RejectReason[] = ["NOT_MINE", "DUPLICATE", "WRONG_DATA", "OTHER"];

export interface SourceAuthor {
  name: string;
  position: number | null;
  orcid: string | null;
  corresponding: boolean;
  affiliation: string | null;
  owner: boolean;
}

export interface SourcePublication {
  mawPublicationId: number | null;
  publicationType: string | null;
  title: ContentText | null;
  year: number | null;
  publicationDate: string | null;
  venue: string | null;
  doi: string | null;
  authors: SourceAuthor[] | null;
  openAccess: string | null;
  retracted: boolean;
}

export interface InboxCandidate {
  id: Uuid;
  mawPublicationId: number;
  status: string;
  matchedPublication: Uuid | null;
  publication: SourcePublication;
  ownerFlagged: boolean;
  reasons: string[] | null;
  createdAt: Instant;
}

/** SQL timestamp columns (serialised as ISO text or epoch millis). */
export type SqlInstant = Instant | number;

/** Ingestion read models: camelCase keys, JSON columns already parsed (Rows.camel on the API). */
export interface RejectedMatch {
  id: Uuid;
  mawPublicationId: number | null;
  doi: string | null;
  reason: RejectReason;
  note: string | null;
  createdAt: SqlInstant;
}

/** Harvest progress as reported by MAW: {status, jobs: [...], summary}. */
export interface HarvestProgress {
  status?: string;
  jobs?: unknown;
  summary?: unknown;
  [key: string]: unknown;
}

export interface HarvestRequestRow {
  id: Uuid;
  status: string;
  priority: string | null;
  requestedAt: SqlInstant | null;
  mawFinishedAt: SqlInstant | null;
  progress: HarvestProgress | null;
  summary: Record<string, unknown> | null;
  error: string | null;
  createdAt: SqlInstant;
  updatedAt: SqlInstant | null;
}

export interface MetricRow {
  source: string;
  metric: string;
  value: number | string | null;
  computed: boolean;
  observedAt: SqlInstant | null;
  sourceDate: SqlInstant | string | null;
}

export interface MawRequestRow {
  id: Uuid;
  personId: Uuid;
  mawRequestId: number | null;
  status: string;
  priority: string | null;
  requestedAt: SqlInstant | null;
  processAttempts: number | null;
  error: string | null;
  batchId: Uuid | null;
  summary: Record<string, unknown> | null;
  updatedAt: SqlInstant | null;
}
