import type { CmsPage, CmsPageInput, UrlRedirect } from "@/lib/public/types";
import type {
  AnalyticsSettingsData,
  DashboardInfo,
  DrillResult,
  ExchangeRateInput,
  ExchangeRateTable,
  FreezeRequest,
  MetricAdminRow,
  MetricInfo,
  MetricMetaAdmin,
  MetricMetaInput,
  MyStats,
  NewtonConfig,
  NewtonConfigInput,
  NewtonDistribution,
  ReconcileReport,
  ReportInfo,
  ReportJob,
  ReportRunRequest,
  ReportSubscription,
  ReportSubscriptionInput,
  StatsPeriod,
  StatsRequest,
  StatsResult,
  StatsTarget,
  TargetInput,
} from "./analytics-types";
import { api, apiDownload, apiFileOrJson, buildQuery, type DownloadedFile } from "./client";
import type {
  Audience,
  AudiencePreview,
  BackupStatus,
  Campaign,
  CampaignInput,
  CampaignRecipient,
  ContactInput,
  ContactRequest,
  ContactToken,
  CvContact,
  EmailPreferences,
  Employment,
  EmploymentInput,
  LanguageInput,
  LanguageSkill,
  NotificationPage,
  NotificationPreferences,
  PersonCv,
  PersonVisibility,
  ResearchArea,
  ResearchAreaInput,
  StaffTicketQuery,
  StaffTicketRow,
  SupportCategory,
  SupportStaffMember,
  TicketPriority,
  TicketRow,
  TicketStatus,
  TicketView,
  VisibilityInput,
} from "./ops-types";
import type {
  AgentJobList,
  AgentJobQuery,
  ApprovalPage,
  ApprovalRequestInput,
  HeartbeatPreview,
  JobLogPage,
  JobQuery,
  OpsBase,
  OpsCapabilities,
  OpsJob,
  OpsJobDetail,
  OpsJobPage,
  OpsPolicy,
  OpsServices,
  OpsStatus,
  PolicyInput,
  ServiceLogTail,
} from "./system-types";
import type {
  AdminUser,
  AssignmentInput,
  AuditEvent,
  AuditQuery,
  BulkStatusRequest,
  CatalogEntry,
  ChangePasswordRequest,
  ClaimOutcome,
  CheckResult,
  CvRecord,
  FormDefinition,
  FormPack,
  FormSchema,
  HarvestRequestRow,
  ImportResult,
  InboxCandidate,
  InstallReport,
  Institution,
  InviteRequest,
  JoinDirection,
  ListDecision,
  LoginRequest,
  LoginResult,
  MawRequestRow,
  Me,
  MetricRow,
  MfaEnrolmentToken,
  MfaSetup,
  MfaSetupRequest,
  OrgUnit,
  PackAnalysis,
  Page,
  PeopleQuery,
  PermissionInfo,
  PersonDetail,
  PersonInput,
  PersonOption,
  PersonRow,
  PersonStatus,
  Publication,
  PublicConfig,
  PublicationJoinRequest,
  PublishedForm,
  RecordGroup,
  RecordJoinRequest,
  RecordTypeInput,
  RecordTypeView,
  RefItem,
  RefItemInput,
  RefList,
  RefOption,
  RejectedMatch,
  RejectReason,
  RelationKind,
  Role,
  RoleAssignment,
  RoleInput,
  RoleUpdate,
  SettingsData,
  SetupCompleteRequest,
  SetupResult,
  SetupStatus,
  TokenPasswordRequest,
  TransformOp,
  TypeDecision,
  UnitInput,
  UpdateUserRequest,
  UserRef,
  UserSummary,
  Uuid,
  CoreKind,
  Visibility,
} from "./types";

/** Every endpoint in one place, so a generated client can replace this module wholesale. */

const enc = encodeURIComponent;

export const authApi = {
  me: () => api<Me>("/api/v1/auth/me"),
  login: (body: LoginRequest) => api<LoginResult>("/api/v1/auth/login", { method: "POST", json: body }),
  verifyMfa: (code: string) => api<LoginResult>("/api/v1/auth/mfa/verify", { method: "POST", json: { code } }),
  logout: () => api("/api/v1/auth/logout", { method: "POST" }),
  forgotPassword: (email: string) => api("/api/v1/auth/password/forgot", { method: "POST", json: { email } }),
  resetPassword: (body: TokenPasswordRequest) => api("/api/v1/auth/password/reset", { method: "POST", json: body }),
  acceptInvitation: (body: TokenPasswordRequest) =>
    api("/api/v1/auth/invitation/accept", { method: "POST", json: body }),
  changePassword: (body: ChangePasswordRequest) =>
    api("/api/v1/auth/password/change", { method: "POST", json: body }),
  mfaSetup: (body: MfaSetupRequest) => api<MfaSetup>("/api/v1/auth/mfa/setup", { method: "POST", json: body }),
  /** E-mails a one-time enrolment link to the account address (202). */
  mfaEnrolmentToken: (password: string) =>
    api("/api/v1/auth/mfa/enrolment-token", { method: "POST", json: { password } }),
  mfaEnable: (code: string) => api<LoginResult>("/api/v1/auth/mfa/enable", { method: "POST", json: { code } }),
  setPreferences: (locale: string) => api("/api/v1/auth/me/preferences", { method: "PUT", json: { locale } }),
};

export const setupApi = {
  status: () => api<SetupStatus>("/api/v1/setup/status"),
  verifyToken: (token: string) =>
    api<{ valid: boolean }>("/api/v1/setup/verify-token", { method: "POST", json: { token } }),
  complete: (body: SetupCompleteRequest) => api<SetupResult>("/api/v1/setup/complete", { method: "POST", json: body }),
};

export const publicApi = {
  config: () => api<PublicConfig>("/api/v1/public/config"),
};

export const institutionApi = {
  get: () => api<SettingsData>("/api/v1/admin/institution"),
  update: (body: SettingsData) => api<Institution>("/api/v1/admin/institution", { method: "PUT", json: body }),
};

export const usersApi = {
  list: (params: { q?: string; page: number; size: number }) =>
    api<Page<AdminUser>>("/api/v1/admin/users", { query: params }),
  /** id → name for audit and assignment screens (at most 200 ids per call). */
  lookup: (ids: Uuid[]) => api<UserRef[]>("/api/v1/admin/users/lookup", { query: { ids: ids.join(",") } }),
  invite: (body: InviteRequest) => api<UserSummary>("/api/v1/admin/users/invite", { method: "POST", json: body }),
  update: (id: Uuid, body: UpdateUserRequest) =>
    api<AdminUser>(`/api/v1/admin/users/${enc(id)}`, { method: "PUT", json: body }),
  bulkStatus: (body: BulkStatusRequest) =>
    api<{ updated: number }>("/api/v1/admin/users/bulk-status", { method: "POST", json: body }),
  resetMfa: (id: Uuid, reason: string) =>
    api(`/api/v1/admin/users/${enc(id)}/reset-mfa`, { method: "POST", json: { reason } }),
  sendResetLink: (id: Uuid) => api(`/api/v1/admin/users/${enc(id)}/send-reset-link`, { method: "POST" }),
  /** One-time MFA enrolment token for users who cannot receive the e-mailed link (shown once). */
  mfaEnrolmentToken: (id: Uuid) =>
    api<MfaEnrolmentToken>(`/api/v1/admin/users/${enc(id)}/mfa-enrolment-token`, { method: "POST" }),
};

export const accessApi = {
  permissions: () => api<PermissionInfo[]>("/api/v1/admin/access/permissions"),
  roles: () => api<Role[]>("/api/v1/admin/access/roles"),
  createRole: (body: RoleInput) => api<Role>("/api/v1/admin/access/roles", { method: "POST", json: body }),
  updateRole: (code: string, body: RoleUpdate) =>
    api<Role>(`/api/v1/admin/access/roles/${enc(code)}`, { method: "PUT", json: body }),
  assignments: (userId: Uuid) => api<RoleAssignment[]>("/api/v1/admin/access/assignments", { query: { userId } }),
  assign: (body: AssignmentInput) =>
    api<RoleAssignment>("/api/v1/admin/access/assignments", { method: "POST", json: body }),
  endAssignment: (id: Uuid, lastDay: string, reason: string) =>
    api(`/api/v1/admin/access/assignments/${enc(id)}/end`, { method: "POST", json: { lastDay, reason } }),
};

export const auditApi = {
  search: (query: AuditQuery) => api<Page<AuditEvent>>("/api/v1/admin/audit", { query: { ...query } }),
};

/* ---------- reference data ---------- */

export const refApi = {
  /** Active options of a list with labels resolved for the locale (any signed-in user). */
  options: (list: string, locale: string, q?: string) =>
    api<RefOption[]>(`/api/v1/ref/${enc(list)}`, { query: { locale, q } }),
};

export const referenceAdminApi = {
  lists: () => api<RefList[]>("/api/v1/admin/reference"),
  items: (list: string) => api<RefItem[]>(`/api/v1/admin/reference/${enc(list)}/items`),
  upsert: (list: string, body: RefItemInput) =>
    api<RefItem>(`/api/v1/admin/reference/${enc(list)}/items`, { method: "PUT", json: body }),
  deactivate: (list: string, code: string) =>
    api(`/api/v1/admin/reference/${enc(list)}/items/${enc(code)}/deactivate`, { method: "POST" }),
};

/* ---------- organisation ---------- */

export const orgApi = {
  units: () => api<OrgUnit[]>("/api/v1/org/units"),
  create: (body: { unitType: string; parentId: Uuid | null; unit: UnitInput }) =>
    api<OrgUnit>("/api/v1/org/units", { method: "POST", json: body }),
  update: (id: Uuid, version: number, unit: UnitInput) =>
    api<OrgUnit>(`/api/v1/org/units/${enc(id)}`, { method: "PUT", json: { version, unit } }),
  move: (id: Uuid, newParentId: Uuid, reason: string) =>
    api(`/api/v1/org/units/${enc(id)}/move`, { method: "POST", json: { newParentId, reason } }),
  deactivate: (id: Uuid, lastDay: string, reason: string) =>
    api(`/api/v1/org/units/${enc(id)}/deactivate`, { method: "POST", json: { lastDay, reason } }),
  merge: (id: Uuid, targetId: Uuid, effectiveDate: string, note: string) =>
    api(`/api/v1/org/units/${enc(id)}/merge`, { method: "POST", json: { targetId, effectiveDate, note } }),
};

/* ---------- people ---------- */

const person = (id: Uuid) => `/api/v1/admin/people/${enc(id)}`;

export const peopleApi = {
  list: (query: PeopleQuery) => api<Page<PersonRow>>("/api/v1/admin/people", { query: { ...query } }),
  create: (body: { person: PersonInput; unitId: Uuid; staffPosition: string; startDate: string }) =>
    api<PersonDetail>("/api/v1/admin/people", { method: "POST", json: body }),
  get: (id: Uuid) => api<PersonDetail>(person(id)),
  update: (id: Uuid, version: number, body: PersonInput) =>
    api<PersonDetail>(person(id), { method: "PUT", json: { version, person: body } }),
  setStatus: (id: Uuid, status: Exclude<PersonStatus, "ERASED">, reason: string) =>
    api(`${person(id)}/status`, { method: "POST", json: { status, reason } }),
  erase: (id: Uuid, reason: string) => api(`${person(id)}/erase`, { method: "POST", json: { reason } }),
  addAffiliation: (
    id: Uuid,
    body: {
      unitId: Uuid;
      staffPosition: string;
      primary: boolean;
      ftePercent: number;
      startDate: string;
      endDate: string | null;
      startDateEstimated: boolean;
      employmentType?: string | null;
      specialty?: string | null;
    },
  ) => api(`${person(id)}/affiliations`, { method: "POST", json: body }),
  endAffiliation: (id: Uuid, affiliationId: Uuid, lastDay: string) =>
    api(`${person(id)}/affiliations/${enc(affiliationId)}/end`, { method: "POST", json: { lastDay } }),
  addTitle: (id: Uuid, body: { titleCode: string; conferredOn: string | null; field: string | null }) =>
    api(`${person(id)}/titles`, { method: "POST", json: body }),
  removeTitle: (id: Uuid, titleId: Uuid) => api(`${person(id)}/titles/${enc(titleId)}`, { method: "DELETE" }),
  saveDegree: (
    id: Uuid,
    degreeId: Uuid | null,
    body: {
      levelCode: string;
      field: string | null;
      institutionName: string | null;
      institutionRor: string | null;
      countryCode: string | null;
      year: number | null;
      thesisTitle: string | null;
      facultyName?: string | null;
      departmentName?: string | null;
      startYear?: number | null;
      thesisStatus?: string | null;
      supervisorName?: string | null;
    },
  ) =>
    degreeId
      ? api(`${person(id)}/degrees/${enc(degreeId)}`, { method: "PUT", json: body })
      : api(`${person(id)}/degrees`, { method: "POST", json: body }),
  removeDegree: (id: Uuid, degreeId: Uuid) => api(`${person(id)}/degrees/${enc(degreeId)}`, { method: "DELETE" }),
  addAppointment: (
    id: Uuid,
    body: { positionCode: string; unitId: Uuid; startDate: string; endDate: string | null; acting: boolean },
  ) => api(`${person(id)}/appointments`, { method: "POST", json: body }),
  endAppointment: (id: Uuid, appointmentId: Uuid, lastDay: string) =>
    api(`${person(id)}/appointments/${enc(appointmentId)}/end`, { method: "POST", json: { lastDay } }),
  addIdentifier: (id: Uuid, scheme: string, value: string) =>
    api(`${person(id)}/identifiers`, { method: "POST", json: { scheme, value } }),
  removeIdentifier: (id: Uuid, identifierId: Uuid) =>
    api(`${person(id)}/identifiers/${enc(identifierId)}`, { method: "DELETE" }),
  invite: (id: Uuid, email: string, locale: string) =>
    api<{ userId: Uuid; status: string }>(`${person(id)}/invite`, { method: "POST", json: { email, locale } }),
  saveEmployment: (id: Uuid, entryId: Uuid | null, body: EmploymentInput) =>
    entryId
      ? api<Employment>(`${person(id)}/employment/${enc(entryId)}`, { method: "PUT", json: body })
      : api<Employment>(`${person(id)}/employment`, { method: "POST", json: body }),
  removeEmployment: (id: Uuid, entryId: Uuid) => api(`${person(id)}/employment/${enc(entryId)}`, { method: "DELETE" }),
  saveLanguage: (id: Uuid, entryId: Uuid | null, body: LanguageInput) =>
    entryId
      ? api<LanguageSkill>(`${person(id)}/languages/${enc(entryId)}`, { method: "PUT", json: body })
      : api<LanguageSkill>(`${person(id)}/languages`, { method: "POST", json: body }),
  removeLanguage: (id: Uuid, entryId: Uuid) => api(`${person(id)}/languages/${enc(entryId)}`, { method: "DELETE" }),
  saveResearchArea: (id: Uuid, entryId: Uuid | null, body: ResearchAreaInput) =>
    entryId
      ? api<ResearchArea>(`${person(id)}/research-areas/${enc(entryId)}`, { method: "PUT", json: body })
      : api<ResearchArea>(`${person(id)}/research-areas`, { method: "POST", json: body }),
  removeResearchArea: (id: Uuid, entryId: Uuid) =>
    api(`${person(id)}/research-areas/${enc(entryId)}`, { method: "DELETE" }),
  setVisibility: (id: Uuid, body: VisibilityInput) =>
    api<PersonVisibility>(`${person(id)}/visibility`, { method: "PUT", json: body }),
  /** Colleague picker (any signed-in user): active people, public data only. */
  lookup: (q: string, locale: string) => api<PersonOption[]>("/api/v1/people/lookup", { query: { q, locale } }),
};

/* ---------- form engine ---------- */

const adminForm = (code: string) => `/api/v1/admin/forms/${enc(code)}`;

export const formsApi = {
  types: () => api<RecordTypeView[]>("/api/v1/forms/types"),
  groups: () => api<RecordGroup[]>("/api/v1/forms/groups"),
  published: (code: string) => api<PublishedForm>(`/api/v1/forms/${enc(code)}`),
};

export const formsAdminApi = {
  createType: (body: { code: string; coreKind: CoreKind; type: RecordTypeInput }) =>
    api<RecordTypeView>("/api/v1/admin/forms/types", { method: "POST", json: body }),
  updateType: (code: string, version: number, type: RecordTypeInput) =>
    api<RecordTypeView>(`/api/v1/admin/forms/types/${enc(code)}`, { method: "PUT", json: { version, type } }),
  versions: (code: string) => api<FormDefinition[]>(`${adminForm(code)}/versions`),
  draft: (code: string) => api<FormDefinition>(`${adminForm(code)}/draft`),
  saveDraft: (code: string, body: { version: number; schema: FormSchema; transforms: TransformOp[]; changeNote: string | null }) =>
    api<FormDefinition>(`${adminForm(code)}/draft`, { method: "PUT", json: body }),
  check: (code: string) => api<CheckResult>(`${adminForm(code)}/draft/check`, { method: "POST" }),
  publish: (code: string) => api<FormDefinition>(`${adminForm(code)}/publish`, { method: "POST" }),
  rollback: (code: string, toVersion: number) =>
    api<FormDefinition>(`${adminForm(code)}/rollback`, { method: "POST", query: { toVersion } }),
  catalog: (region: string) => api<CatalogEntry[]>("/api/v1/admin/forms/catalog", { query: { region } }),
  installCatalog: (region: string) =>
    api<InstallReport>("/api/v1/admin/forms/catalog/install", { method: "POST", query: { region } }),
  exportPack: (types: string[]) =>
    api<FormPack>("/api/v1/admin/forms/export", { query: { types: types.length ? types.join(",") : undefined } }),
  analyze: (pack: FormPack) => api<PackAnalysis>("/api/v1/admin/forms/import/analyze", { method: "POST", json: pack }),
  apply: (pack: FormPack, types: Record<string, TypeDecision>, lists: Record<string, ListDecision>) =>
    api<ImportResult>("/api/v1/admin/forms/import/apply", { method: "POST", json: { pack, types, lists } }),
};

/* ---------- CV: publications and other records ---------- */

const pubs = (personId: Uuid) => `/api/v1/people/${enc(personId)}/publications`;
const recs = (personId: Uuid) => `/api/v1/people/${enc(personId)}/records`;

export const publicationsApi = {
  list: (personId: Uuid, page = 0, size = 200) => api<Page<Publication>>(pubs(personId), { query: { page, size } }),
  get: (personId: Uuid, id: Uuid) => api<Publication>(`${pubs(personId)}/${enc(id)}`),
  create: (personId: Uuid, recordTypeCode: string, data: Record<string, unknown>) =>
    api<Publication>(pubs(personId), { method: "POST", json: { recordTypeCode, data } }),
  update: (personId: Uuid, id: Uuid, version: number, data: Record<string, unknown>) =>
    api<Publication>(`${pubs(personId)}/${enc(id)}`, { method: "PUT", json: { version, data } }),
  remove: (personId: Uuid, id: Uuid) => api(`${pubs(personId)}/${enc(id)}`, { method: "DELETE" }),
  claim: (personId: Uuid, id: string, position: number) =>
    api<ClaimOutcome>(`${pubs(personId)}/${enc(id)}/claim`, { method: "POST", json: { position } }),
  /** Ask to join a work by id or, after a duplicate_publication answer without id, by its identifier. */
  requestJoin: (personId: Uuid, body: { publicationId?: Uuid | null; scheme?: string | null; value?: string | null; position: number | null }) =>
    api<ClaimOutcome>(`${pubs(personId)}/join-requests`, { method: "POST", json: body }),
  joinRequests: (personId: Uuid, direction: JoinDirection) =>
    api<PublicationJoinRequest[]>(`${pubs(personId)}/join-requests`, { query: { direction } }),
  decideJoin: (requestId: Uuid, approve: boolean, position: number | null) =>
    api(`/api/v1/publications/join-requests/${enc(requestId)}/decision`, { method: "POST", json: { approve, position } }),
  confirm: (personId: Uuid, id: Uuid, accept: boolean) =>
    api(`${pubs(personId)}/${enc(id)}/confirm`, { method: "POST", json: { accept } }),
  setVisibility: (personId: Uuid, id: Uuid, visibility: Visibility) =>
    api(`${pubs(personId)}/${enc(id)}/visibility`, { method: "PUT", json: { visibility } }),
  relate: (personId: Uuid, id: Uuid, toId: Uuid, kind: RelationKind) =>
    api(`${pubs(personId)}/${enc(id)}/relations`, { method: "POST", json: { toId, kind } }),
};

export const recordsApi = {
  list: (personId: Uuid, type?: string, page = 0, size = 200) =>
    api<Page<CvRecord>>(recs(personId), { query: { type, page, size } }),
  create: (personId: Uuid, recordTypeCode: string, data: Record<string, unknown>) =>
    api<CvRecord>(recs(personId), { method: "POST", json: { recordTypeCode, data } }),
  update: (personId: Uuid, id: Uuid, version: number, data: Record<string, unknown>) =>
    api<CvRecord>(`${recs(personId)}/${enc(id)}`, { method: "PUT", json: { version, data } }),
  remove: (personId: Uuid, id: Uuid) => api(`${recs(personId)}/${enc(id)}`, { method: "DELETE" }),
  claim: (personId: Uuid, id: string, position: number) =>
    api<ClaimOutcome>(`${recs(personId)}/${enc(id)}/claim`, { method: "POST", json: { position } }),
  /** Ask to join a shared record by id or by its grant / registration number (duplicate_record answer). */
  requestJoin: (personId: Uuid, body: { recordId?: Uuid | null; number?: string | null; position: number | null }) =>
    api<ClaimOutcome>(`${recs(personId)}/join-requests`, { method: "POST", json: body }),
  joinRequests: (personId: Uuid, direction: JoinDirection) =>
    api<RecordJoinRequest[]>(`${recs(personId)}/join-requests`, { query: { direction } }),
  decideJoin: (requestId: Uuid, approve: boolean, position: number | null) =>
    api(`/api/v1/records/join-requests/${enc(requestId)}/decision`, { method: "POST", json: { approve, position } }),
  setVisibility: (personId: Uuid, id: Uuid, visibility: Visibility) =>
    api(`${recs(personId)}/${enc(id)}/visibility`, { method: "PUT", json: { visibility } }),
};

/* ---------- public site (CMS pages, redirects) ---------- */

export const publicSiteAdminApi = {
  pages: () => api<CmsPage[]>("/api/v1/admin/publicsite/pages"),
  createPage: (body: CmsPageInput) => api<CmsPage>("/api/v1/admin/publicsite/pages", { method: "POST", json: body }),
  /** Versioned update: a stale `version` answers 409 stale_version. */
  updatePage: (id: Uuid, body: CmsPageInput) =>
    api<CmsPage>(`/api/v1/admin/publicsite/pages/${enc(id)}`, { method: "PUT", json: body }),
  deletePage: (id: Uuid) => api(`/api/v1/admin/publicsite/pages/${enc(id)}`, { method: "DELETE" }),
  redirects: (q?: string) => api<UrlRedirect[]>("/api/v1/admin/publicsite/redirects", { query: { q } }),
  addRedirect: (fromPath: string, toPath: string) =>
    api<UrlRedirect>("/api/v1/admin/publicsite/redirects", { method: "POST", json: { fromPath, toPath } }),
  deleteRedirect: (id: Uuid) => api(`/api/v1/admin/publicsite/redirects/${enc(id)}`, { method: "DELETE" }),
};

/* ---------- ingestion (MAW) ---------- */

const pp = (personId: Uuid) => `/api/v1/people/${enc(personId)}`;

export const inboxApi = {
  list: (personId: Uuid) => api<InboxCandidate[]>(`${pp(personId)}/inbox`, { query: { status: "PENDING" } }),
  approve: (personId: Uuid, id: Uuid, authorPosition?: number) =>
    api<{ publicationId: Uuid }>(`${pp(personId)}/inbox/${enc(id)}/approve`, {
      method: "POST",
      json: { authorPosition: authorPosition ?? null },
    }),
  approveAll: (personId: Uuid) => api<{ approved: number }>(`${pp(personId)}/inbox/approve-all`, { method: "POST" }),
  reject: (personId: Uuid, id: Uuid, reason: RejectReason, note: string | null) =>
    api(`${pp(personId)}/inbox/${enc(id)}/reject`, { method: "POST", json: { reason, note } }),
  rejected: (personId: Uuid) => api<RejectedMatch[]>(`${pp(personId)}/inbox/rejected`),
  restore: (personId: Uuid, rejectedId: Uuid) =>
    api(`${pp(personId)}/inbox/rejected/${enc(rejectedId)}`, { method: "DELETE" }),
};

export const harvestApi = {
  request: (personId: Uuid) => api<{ requestId: Uuid }>(`${pp(personId)}/harvest`, { method: "POST" }),
  status: (personId: Uuid) => api<HarvestRequestRow[]>(`${pp(personId)}/harvest`),
  metrics: (personId: Uuid) => api<MetricRow[]>(`${pp(personId)}/metrics`),
};

export const mawApi = {
  health: () => api<Record<string, unknown>>("/api/v1/admin/maw/health"),
  register: (personIds: Uuid[] = []) =>
    api<Record<string, unknown>>("/api/v1/admin/maw/register", { method: "POST", json: { personIds } }),
  requests: (status?: string) => api<MawRequestRow[]>("/api/v1/admin/maw/requests", { query: { status } }),
  undoBatch: (batchId: Uuid, reason: string) =>
    api<{ undone: number }>(`/api/v1/admin/maw/batches/${enc(batchId)}/undo`, { method: "POST", json: { reason } }),
};

/* ---------- statistics (F6) ---------- */

/**
 * Scope, data class and visibility level are decided by the server from the session; the client only
 * narrows. query, drill and export receive the identical request object of a card.
 */
export const statsApi = {
  query: (req: StatsRequest) => api<StatsResult>("/api/v1/analytics/query", { method: "POST", json: req }),
  drill: (req: StatsRequest) => api<DrillResult>("/api/v1/analytics/drill", { method: "POST", json: req }),
  export: (req: StatsRequest) => apiDownload("/api/v1/analytics/export", { method: "POST", json: req }),
  metrics: (locale: string) => api<MetricInfo[]>("/api/v1/analytics/metrics", { query: { locale } }),
  dashboards: (locale: string) => api<DashboardInfo[]>("/api/v1/analytics/dashboards", { query: { locale } }),
  settings: () => api<AnalyticsSettingsData>("/api/v1/analytics/settings"),
  periods: () => api<StatsPeriod[]>("/api/v1/analytics/periods"),
  targets: (year?: number) => api<StatsTarget[]>("/api/v1/analytics/targets", { query: { year } }),
  createTarget: (body: TargetInput) => api<{ id: Uuid }>("/api/v1/analytics/targets", { method: "POST", json: body }),
  updateTarget: (id: Uuid, body: TargetInput) =>
    api(`/api/v1/analytics/targets/${enc(id)}`, { method: "PUT", json: body }),
  deleteTarget: (id: Uuid) => api(`/api/v1/analytics/targets/${enc(id)}`, { method: "DELETE" }),
  newtonDistribution: (unit?: Uuid) =>
    api<NewtonDistribution>("/api/v1/analytics/newton/distribution", { query: { unit } }),
  mine: (locale: string) => api<MyStats>("/api/v1/me/stats", { query: { locale } }),
  /** Exchange-rate table (read-only, stats.view): source and date accompany every converted amount. */
  exchangeRates: () => api<ExchangeRateTable>("/api/v1/analytics/exchange-rates"),
};

const AA = "/api/v1/admin/analytics";

export const statsAdminApi = {
  /** Every metric including hidden ones (the public catalogue omits hidden metrics). */
  metrics: (locale: string) => api<MetricAdminRow[]>(`${AA}/metrics`, { query: { locale } }),
  meta: (code: string) => api<MetricMetaAdmin>(`${AA}/metrics/${enc(code)}/meta`),
  updateMeta: (code: string, body: MetricMetaInput) =>
    api<MetricMetaAdmin>(`${AA}/metrics/${enc(code)}/meta`, { method: "PUT", json: body }),
  settings: () => api<AnalyticsSettingsData>(`${AA}/settings`),
  updateSettings: (changes: Partial<AnalyticsSettingsData>) =>
    api<AnalyticsSettingsData>(`${AA}/settings`, { method: "PUT", json: changes }),
  freeze: (body: FreezeRequest) =>
    api<{ id: Uuid; code: string; status: string; rows: number }>(`${AA}/periods`, { method: "POST", json: body }),
  unfreeze: (code: string, reason: string) =>
    api<{ id: Uuid; code: string; status: string }>(`${AA}/periods/${enc(code)}/unfreeze`, {
      method: "POST",
      json: { reason },
    }),
  newtonConfigs: () => api<NewtonConfig[]>(`${AA}/newton/configs`),
  newtonDraft: (body: NewtonConfigInput) => api<NewtonConfig>(`${AA}/newton/configs`, { method: "POST", json: body }),
  newtonPublish: (id: Uuid) => api<NewtonConfig>(`${AA}/newton/configs/${enc(id)}/publish`, { method: "POST" }),
  newtonRecompute: () => api<{ people: number }>(`${AA}/newton/recompute`, { method: "POST" }),
  rebuild: () => api<{ status: string }>(`${AA}/rebuild`, { method: "POST" }),
  reconcile: (repair: boolean) => api<ReconcileReport>(`${AA}/reconcile`, { method: "POST", query: { repair } }),
  exchangeRates: () => api<ExchangeRateTable>(`${AA}/exchange-rates`),
  createRate: (body: ExchangeRateInput) => api<{ id: Uuid }>(`${AA}/exchange-rates`, { method: "POST", json: body }),
  /** Versioned update: a stale `version` answers 409 stale_version. */
  updateRate: (id: Uuid, body: ExchangeRateInput) => api(`${AA}/exchange-rates/${enc(id)}`, { method: "PUT", json: body }),
  deleteRate: (id: Uuid) => api(`${AA}/exchange-rates/${enc(id)}`, { method: "DELETE" }),
};

/* ---------- report centre (istatistik §5) ---------- */

const RP = "/api/v1/reports";

/** A run answers the file when it finished within the synchronous budget, otherwise a background job id. */
export type ReportRunOutcome = { kind: "file"; file: DownloadedFile; jobId: string | null } | { kind: "job"; jobId: string };

export const reportsApi = {
  list: (locale: string) => api<ReportInfo[]>(RP, { query: { locale } }),
  run: async (code: string, body: ReportRunRequest): Promise<ReportRunOutcome> => {
    const r = await apiFileOrJson<{ jobId: string }>(`${RP}/${enc(code)}/run`, { method: "POST", json: body });
    return r.kind === "file"
      ? { kind: "file", file: r.file, jobId: r.headers.get("X-Report-Job") }
      : { kind: "job", jobId: r.body.jobId };
  },
  jobs: () => api<ReportJob[]>(`${RP}/jobs`),
  download: (id: Uuid) => apiDownload(`${RP}/jobs/${enc(id)}/file`),
  subscriptions: () => api<ReportSubscription[]>(`${RP}/subscriptions`),
  subscribe: (body: ReportSubscriptionInput) => api<{ id: Uuid }>(`${RP}/subscriptions`, { method: "POST", json: body }),
  unsubscribe: (id: Uuid) => api(`${RP}/subscriptions/${enc(id)}`, { method: "DELETE" }),
};

/* ---------- CV: contact, employment history, language skills (owner or manager in scope) ---------- */

const cvBase = (personId: Uuid) => `/api/v1/people/${enc(personId)}`;

export const cvApi = {
  mine: () => api<PersonCv>("/api/v1/me/cv"),
  get: (personId: Uuid) => api<PersonCv>(`${cvBase(personId)}/cv`),
  saveContact: (personId: Uuid, body: ContactInput) =>
    api<CvContact>(`${cvBase(personId)}/contact`, { method: "PUT", json: body }),
  saveEmployment: (personId: Uuid, id: Uuid | null, body: EmploymentInput) =>
    id
      ? api<Employment>(`${cvBase(personId)}/employment/${enc(id)}`, { method: "PUT", json: body })
      : api<Employment>(`${cvBase(personId)}/employment`, { method: "POST", json: body }),
  removeEmployment: (personId: Uuid, id: Uuid) => api(`${cvBase(personId)}/employment/${enc(id)}`, { method: "DELETE" }),
  saveLanguage: (personId: Uuid, id: Uuid | null, body: LanguageInput) =>
    id
      ? api<LanguageSkill>(`${cvBase(personId)}/languages/${enc(id)}`, { method: "PUT", json: body })
      : api<LanguageSkill>(`${cvBase(personId)}/languages`, { method: "POST", json: body }),
  removeLanguage: (personId: Uuid, id: Uuid) => api(`${cvBase(personId)}/languages/${enc(id)}`, { method: "DELETE" }),
  saveResearchArea: (personId: Uuid, id: Uuid | null, body: ResearchAreaInput) =>
    id
      ? api<ResearchArea>(`${cvBase(personId)}/research-areas/${enc(id)}`, { method: "PUT", json: body })
      : api<ResearchArea>(`${cvBase(personId)}/research-areas`, { method: "POST", json: body }),
  removeResearchArea: (personId: Uuid, id: Uuid) =>
    api(`${cvBase(personId)}/research-areas/${enc(id)}`, { method: "DELETE" }),
  /** M7: the person decides whether the profile and its sections are public. */
  setVisibility: (personId: Uuid, body: VisibilityInput) =>
    api<PersonVisibility>(`${cvBase(personId)}/visibility`, { method: "PUT", json: body }),
};

/* ---------- support: requester, anonymous contact form, support desk ---------- */

const ST = "/api/v1/support/tickets";

export const supportApi = {
  list: (page: number, size: number) => api<Page<TicketRow>>(ST, { query: { page, size } }),
  get: (id: Uuid) => api<TicketView>(`${ST}/${enc(id)}`),
  create: (body: { categoryCode: string; subject: string; body: string }) =>
    api<TicketView>(ST, { method: "POST", json: body }),
  reply: (id: Uuid, body: string) => api<TicketView>(`${ST}/${enc(id)}/messages`, { method: "POST", json: { body } }),
  close: (id: Uuid) => api<TicketView>(`${ST}/${enc(id)}/close`, { method: "POST" }),
};

const PC = "/api/v1/public/contact";

export const contactApi = {
  /** Active categories of the institution (reference list support_category), labelled in `locale`. */
  categories: (locale: string) => api<SupportCategory[]>(`${PC}/categories`, { query: { locale } }),
  token: () => api<ContactToken>(`${PC}/token`),
  submit: (body: ContactRequest) => api<{ status: string }>(PC, { method: "POST", json: body }),
  verify: (token: string) => api<{ reference: string }>(`${PC}/verify`, { method: "POST", json: { token } }),
  track: (trackingToken: string) => api<TicketView>(`${PC}/tickets/${enc(trackingToken)}`),
  reply: (trackingToken: string, body: string) =>
    api<TicketView>(`${PC}/tickets/${enc(trackingToken)}/messages`, { method: "POST", json: { body } }),
};

const SD = "/api/v1/admin/support/tickets";

export const supportDeskApi = {
  /** Colleagues who can work on tickets (support.manage), for assignment and author names. */
  staff: () => api<SupportStaffMember[]>("/api/v1/admin/support/staff"),
  list: (query: StaffTicketQuery) => api<Page<StaffTicketRow>>(SD, { query: { ...query } }),
  get: (id: Uuid) => api<TicketView>(`${SD}/${enc(id)}`),
  message: (id: Uuid, body: { body: string; internal: boolean; status: TicketStatus | null }) =>
    api<TicketView>(`${SD}/${enc(id)}/messages`, { method: "POST", json: body }),
  assign: (id: Uuid, assigneeUserId: Uuid | null) =>
    api<TicketView>(`${SD}/${enc(id)}/assign`, { method: "POST", json: { assigneeUserId } }),
  status: (id: Uuid, status: TicketStatus, note: string | null) =>
    api<TicketView>(`${SD}/${enc(id)}/status`, { method: "POST", json: { status, note } }),
  priority: (id: Uuid, priority: TicketPriority) =>
    api<TicketView>(`${SD}/${enc(id)}/priority`, { method: "POST", json: { priority } }),
};

/* ---------- bulk e-mail (communication.manage, MFA-verified sessions) ---------- */

const CM = "/api/v1/admin/communication";

export const campaignsApi = {
  preview: (audience: Audience) => api<AudiencePreview>(`${CM}/audiences/preview`, { method: "POST", json: audience }),
  list: (page: number, size: number) => api<Page<Campaign>>(`${CM}/campaigns`, { query: { page, size } }),
  get: (id: Uuid) => api<Campaign>(`${CM}/campaigns/${enc(id)}`),
  create: (body: CampaignInput) => api<Campaign>(`${CM}/campaigns`, { method: "POST", json: body }),
  update: (id: Uuid, version: number, campaign: CampaignInput) =>
    api<Campaign>(`${CM}/campaigns/${enc(id)}`, { method: "PUT", json: { version, campaign } }),
  test: (id: Uuid) => api(`${CM}/campaigns/${enc(id)}/test`, { method: "POST" }),
  /** at = null sends as soon as the dispatcher runs. */
  schedule: (id: Uuid, at: string | null) =>
    api<Campaign>(`${CM}/campaigns/${enc(id)}/schedule`, { method: "POST", json: { at } }),
  cancel: (id: Uuid) => api<Campaign>(`${CM}/campaigns/${enc(id)}/cancel`, { method: "POST" }),
  recipients: (id: Uuid, status: string | undefined, page: number, size: number) =>
    api<CampaignRecipient[]>(`${CM}/campaigns/${enc(id)}/recipients`, { query: { status, page, size } }),
};

/* ---------- e-mail preferences, notifications ---------- */

export const emailPreferencesApi = {
  mine: () => api<EmailPreferences>("/api/v1/me/email-preferences"),
  update: (subscribed: Record<string, boolean>) =>
    api<EmailPreferences>("/api/v1/me/email-preferences", { method: "PUT", json: { subscribed } }),
  unsubscribe: (token: string) => api("/api/v1/public/email/unsubscribe", { method: "POST", json: { token } }),
};

export const notificationsApi = {
  list: (params: { unreadOnly?: boolean; page: number; size: number }) =>
    api<NotificationPage>("/api/v1/me/notifications", { query: params }),
  unreadCount: () => api<{ unread: number }>("/api/v1/me/notifications/unread-count"),
  markRead: (id: Uuid) => api(`/api/v1/me/notifications/${enc(id)}/read`, { method: "POST" }),
  markAllRead: () => api<{ updated: number }>("/api/v1/me/notifications/read-all", { method: "POST" }),
  preferences: () => api<NotificationPreferences>("/api/v1/me/notification-preferences"),
  savePreferences: (body: Partial<NotificationPreferences>) =>
    api<NotificationPreferences>("/api/v1/me/notification-preferences", { method: "PUT", json: body }),
};

/* ---------- operations ---------- */

const OPS = "/api/v1/admin/ops";

/** System section (platform.ops.manage, MFA-verified session); docs/spec/agent-protocol.md §9. */
export const opsApi = {
  status: () => api<OpsStatus>(`${OPS}/status`),
  capabilities: () => api<OpsCapabilities>(`${OPS}/capabilities`),
  services: (stats: boolean) => api<OpsServices>(`${OPS}/services`, { query: { stats: stats || undefined } }),
  restart: (service: string, reason: string) =>
    api<OpsJob>(`${OPS}/services/${enc(service)}/restart`, { method: "POST", json: { reason } }),
  serviceLogs: (service: string, tail: number, since?: number) =>
    api<ServiceLogTail>(`${OPS}/logs/${enc(service)}`, { query: { tail, since } }),
  maintenance: (on: boolean, reason: string, message: string | null) =>
    api<OpsJob>(`${OPS}/maintenance`, { method: "POST", json: { on, reason, message } }),
  breakLock: (reason: string) => api<OpsBase & { broken: unknown }>(`${OPS}/lock/break`, { method: "POST", json: { reason } }),
  backups: () => api<BackupStatus>(`${OPS}/backups`),
  runBackup: (reason: string) => api<OpsJob>(`${OPS}/backups`, { method: "POST", json: { reason } }),
  verifyBackup: (id: string, reason: string | null) =>
    api<OpsJob>(`${OPS}/backups/${enc(id)}/verify`, { method: "POST", json: { reason } }),
  diagBundle: (reason: string | null, logLines: number | null) =>
    api<OpsJob>(`${OPS}/diag-bundle`, { method: "POST", json: { reason, logLines } }),
  heartbeat: () => api<HeartbeatPreview>(`${OPS}/heartbeat/preview`),
  policy: () => api<OpsPolicy>(`${OPS}/policy`),
  updatePolicy: (body: PolicyInput) => api<OpsPolicy>(`${OPS}/policy`, { method: "PUT", json: body }),
  jobs: (q: JobQuery) => api<OpsJobPage>(`${OPS}/jobs`, { query: { ...q } }),
  job: (id: Uuid) => api<OpsJobDetail>(`${OPS}/jobs/${enc(id)}`),
  /** Long-poll page: waits up to `wait` seconds for lines after `after`. */
  jobLogs: (id: Uuid, after: number, wait: number, signal?: AbortSignal) =>
    api<JobLogPage>(`${OPS}/jobs/${enc(id)}/logs`, { query: { after, wait }, signal }),
  cancel: (id: Uuid, reason: string) => api<OpsJob>(`${OPS}/jobs/${enc(id)}/cancel`, { method: "POST", json: { reason } }),
  /** Diagnostic bundle download; the server names the SHA-256 in X-Artifact-Sha256. */
  artifact: (id: Uuid) => apiFileOrJson<never>(`${OPS}/jobs/${enc(id)}/artifact`),
  agentJobs: (q: AgentJobQuery) => api<AgentJobList>(`${OPS}/agent-jobs`, { query: { ...q } }),
  approvals: (state: string | undefined, page: number, size: number) =>
    api<ApprovalPage>(`${OPS}/approvals`, { query: { state, page, size } }),
  requestApproval: (body: ApprovalRequestInput) => api<OpsJob>(`${OPS}/approvals`, { method: "POST", json: body }),
  decide: (id: Uuid, decision: "APPROVE" | "REJECT", note: string | null) =>
    api<OpsJob>(`${OPS}/approvals/${enc(id)}/decision`, { method: "POST", json: { decision, note } }),
};

/** Same-origin EventSource URLs (the session cookie travels; EventSource cannot send other headers). */
export const opsStreams = {
  serviceLogs: (service: string, tail: number, since?: number) =>
    `${OPS}/logs/${enc(service)}${buildQuery({ tail, since })}`,
  jobLogs: (id: Uuid, after: number) => `${OPS}/jobs/${enc(id)}/logs${buildQuery({ after })}`,
};


