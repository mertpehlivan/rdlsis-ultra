import type { LocalDate, LocalizedText, Uuid } from "./types";

/**
 * Statistics (F6) wire types — mirror of net.rdlultra.analytics (QueryEngine, Dashboards,
 * PersonalStatsService, NewtonService, TargetService, PeriodService, AnalyticsSettings).
 * The backend is the source of truth; rows are open maps because every metric returns its own
 * dimension keys (`<dim>` code + `<dim>Label`) next to `value`.
 */

export type DataClass = "S0" | "S1" | "S2" | "S3";
export type ValueUnit = "WORKS" | "PERSONS" | "CITATIONS" | "MONEY" | "RATIO" | "RECORDS" | "HOURS" | "INDEX" | "MIXED";
export type WorkSet = "E1" | "E2" | "E3";
export type Counting = "whole" | "fractional";
export type VisibilityLevel = "A" | "T";

export const CITATION_SOURCES = ["WOS", "WOS_ALL", "SCOPUS", "OPENALEX", "TRDIZIN", "SCHOLAR"] as const;
export type CitationSource = (typeof CITATION_SOURCES)[number];
/** Only these sources have a yearly series ("citations received in year"). */
export const YEARLY_CITATION_SOURCES = ["WOS", "OPENALEX"] as const;
export const QUARTILE_SOURCES = ["SJR", "JCR", "SCOPUS_CITESCORE"] as const;
export type QuartileSource = (typeof QUARTILE_SOURCES)[number];
export const WORK_SETS = ["E1", "E2", "E3"] as const;

/** Closed filter whitelist of QuerySpec (unknown keys are rejected with 422). */
export interface StatsFilters {
  year?: [number, number];
  unit?: Uuid;
  person?: Uuid;
  type?: string[];
  index?: string[];
  language?: string[];
  oa?: string[];
  quartile?: string[];
  sdg?: number[];
  title?: string[];
  position?: string[];
  recordType?: string[];
  subType?: string[];
  funderClass?: string[];
  currency?: string[];
  semester?: string[];
  academicYear?: string;
  scope?: string[];
  office?: string[];
  group?: string[];
  role?: string[];
}
export type StatsFilterKey = keyof StatsFilters;

export interface StatsOptions {
  counting?: Counting;
  set?: WorkSet;
  citationSource?: string;
  quartileSource?: string;
  attribution?: "period" | "current";
  period?: string;
  institutionReference?: boolean;
  limit?: number;
  official?: boolean;
  format?: "csv" | "xlsx";
  includeRows?: boolean;
}

/** The single query object of a card: the same body goes to query, drill and export. */
export interface StatsRequest {
  metric: string;
  filters: StatsFilters;
  groupBy: string[];
  options: StatsOptions;
  page?: number;
  size?: number;
}

export type StatsValue = number | string | null;
export type StatsRow = Record<string, unknown>;

export interface MetricDefinition {
  code: string;
  label: string;
  description: string;
  set: WorkSet | null;
  unit: ValueUnit;
  dataClass: DataClass;
  dimensions: string[];
  coverageOf?: string;
}

export interface StatsMeta {
  definition: MetricDefinition;
  /** ISO instant of the last projection; null for frozen periods. */
  dataAsOf: string | null;
  counting: Counting;
  citationSource: string;
  quartileSource: string;
  filters: Record<string, unknown>;
  /** Number of suppressed cells (S2, n < k). */
  suppressed: number;
  k: number | null;
  frozenPeriod: string | null;
  dataVersion: Record<string, number> | null;
  level: VisibilityLevel;
  outOfScope: boolean;
  scope: string;
  coverage?: StatsValue;
  coverageOf?: string;
  sources?: string[];
  institutionReference?: StatsRow[];
  projectsWithoutBudget?: number;
  hiddenForCoverage?: number;
  minCoverage?: number;
  [extra: string]: unknown;
}

export interface StatsResult {
  rows: StatsRow[];
  meta: StatsMeta;
}

export interface DrillResult {
  level: "NAMED" | "UNIT";
  rows: StatsRow[];
  total?: number;
  page?: number;
  size?: number;
  valueKey?: string | null;
  note?: string;
}

export interface MetricInfo {
  code: string;
  label: string;
  description: string;
  dataClass: DataClass;
  unit: ValueUnit;
  set: WorkSet | null;
  dimensions: string[];
  forcedDimensions: string[];
  filters: string[];
  drill: boolean;
  defaults: Record<string, unknown>;
  dashboards: string[];
  kThreshold: number | null;
}

export interface DashboardMetricRef {
  code: string;
  label: string;
  dataClass: DataClass;
}

export interface DashboardInfo {
  id: string;
  title: string;
  level: VisibilityLevel;
  metrics: DashboardMetricRef[];
  widgets: string[];
  canManageTargets: boolean;
  /** Developer text: parts of the specification not implemented yet (never silently empty). */
  notImplemented?: string;
}

export interface AnalyticsSettingsData {
  citationSource: string;
  quartileSource: string;
  kThreshold: number;
  fwciMinCoverage: number;
  officialProxyYear: boolean;
  staleProfileDays: number;
  /** Currency of converted amounts (TRY; AZN for the AZ profile unless configured). Read-only here. */
  baseCurrency?: string;
  /** ISO alpha-2 country of the institution (international vs national collaboration). */
  institutionCountry?: string;
}

export type Timestamp = string | number;

export interface StatsPeriod {
  id: Uuid;
  code: string;
  name: LocalizedText;
  yearFrom: number | null;
  yearTo: number | null;
  status: "FROZEN" | "UNFROZEN";
  frozenAt: Timestamp | null;
  freezeReason: string | null;
  unfrozenAt: Timestamp | null;
  unfreezeReason: string | null;
}

export interface FreezeRequest {
  code: string;
  name: LocalizedText;
  yearFrom: number | null;
  yearTo: number | null;
  reason: string;
}

export interface StatsTarget {
  id: Uuid;
  version: number;
  unitId: Uuid | null;
  metric: string;
  year: number;
  target: number;
  note: string | null;
  actual?: StatsValue;
  achievement?: StatsValue;
  forecast?: StatsValue;
  forecastMethod?: string;
  unavailable?: string;
}

export interface TargetInput {
  unitId: Uuid | null;
  metric: string;
  year: number;
  value: number;
  note: string | null;
  version?: number;
}

export interface HistogramBucket {
  from: number;
  to: number;
  count: number;
}

/** Anonymous distribution (no names, no ranks; suppressed below k ≥ 10). */
export interface NewtonDistribution {
  suppressed: boolean;
  reason?: string;
  k?: number;
  n?: number;
  median?: number;
  q1?: number;
  q3?: number;
  histogram?: HistogramBucket[];
  notice?: Record<string, string>;
}

export interface MetricMetaAdmin {
  code: string;
  labels: LocalizedText;
  descriptions: LocalizedText;
  defaults: Record<string, unknown>;
  kThreshold: number | null;
  dashboards: string[];
  hidden: boolean;
  version: number;
}

export interface MetricMetaInput {
  labels: LocalizedText;
  descriptions: LocalizedText;
  defaults: Record<string, unknown>;
  kThreshold: number | null;
  dashboards: string[];
  hidden: boolean;
  version: number;
}

export const NEWTON_COMPONENTS = ["education", "publication", "project", "invention", "reputation"] as const;
export type NewtonComponent = (typeof NEWTON_COMPONENTS)[number];

export interface NewtonConfig {
  id: Uuid;
  versionNo: number;
  status: "DRAFT" | "PUBLISHED" | "RETIRED";
  weights: Record<string, number>;
  thresholds: Record<string, number>;
  normalization: "LINEAR" | "LOG";
  windowYears: number;
}

export interface NewtonConfigInput {
  weights: Record<NewtonComponent, number>;
  thresholds: Record<NewtonComponent, number>;
  normalization: "LINEAR" | "LOG";
  windowYears: number;
}

export interface ReconcileReport {
  drift: Record<string, number>;
  repaired: number;
}

/* ---------- self (level K) ---------- */

/** A registry metric computed in a trusted context (self or public): no engine meta. */
export interface ComputedMetric {
  metric: string;
  label: string;
  rows: StatsRow[];
  meta?: Record<string, unknown>;
}

export interface SourceProfile {
  source: string;
  metrics: Record<string, StatsValue>;
  dataDate: Timestamp | null;
  computedByMaw: boolean | null;
}

export interface NewtonComponentScore {
  raw: number;
  normalized: number;
  weight: number;
  threshold: number;
}

export interface MyNewton {
  score: number;
  computedAt: Timestamp;
  configVersion: number;
  components: Record<string, unknown>;
  notice: Record<string, string>;
}

export interface PeerPosition {
  group: "department" | "faculty" | "institution" | string;
  indicator: string;
  suppressed?: boolean;
  reason?: string;
  value?: number;
  peers?: number;
  median?: number;
  percentile?: number;
  category?: "TOP" | "ABOVE" | "TYPICAL" | "BELOW" | "COMMON_ZERO" | string;
}

export interface MyPosition {
  notice?: Record<string, string>;
  available: boolean;
  reason?: string;
  peerRule?: string;
  positions?: PeerPosition[];
}

export interface MetricObservation {
  source: string;
  metric: string;
  value: StatsValue;
  observedAt: Timestamp;
}

export interface MyDataQuality {
  identifiers?: string | null;
  unknownYearWorks?: number;
  pendingInbox?: number;
  unmatchedWorks?: number;
  removedWorks?: number;
  retractedWorks?: number;
  lastUserEditAt?: Timestamp | null;
}

export interface MyStats {
  set: "E3";
  sourceProfiles: SourceProfile[];
  publicationsByYear: ComputedMetric;
  publicationsByType: ComputedMetric;
  venues: ComputedMetric;
  authorship: ComputedMetric;
  openAccess: ComputedMetric;
  fwci: ComputedMetric;
  sdg: ComputedMetric;
  citationsBySource: ComputedMetric;
  citationsByPublicationYear: ComputedMetric;
  citationsReceivedByYear: Record<string, ComputedMetric>;
  metricHistory: MetricObservation[];
  dataQuality: MyDataQuality;
  newton: MyNewton | null;
  position: MyPosition;
}

/* ---------- administration: metric list incl. hidden metrics ---------- */

/** GET /admin/analytics/metrics: every registry metric (hidden ones too) with its editable presentation. */
export interface MetricAdminRow {
  code: string;
  label: string;
  labels: LocalizedText;
  descriptions: LocalizedText;
  dataClass: DataClass;
  unit: ValueUnit;
  set: WorkSet | null;
  /** Effective placement (catalogue default or the administrator's override). */
  dashboards: string[];
  hidden: boolean;
  kThreshold: number | null;
  defaults: Record<string, unknown>;
  version: number;
}

/* ---------- exchange rates (istatistik §2.9) ---------- */

export interface ExchangeRate {
  id: Uuid;
  version: number;
  currency: string;
  baseCurrency: string;
  year: number;
  /** Units of the base currency for one unit of `currency` (BigDecimal on the wire). */
  rate: number | string;
  sourceLabel: string;
  /** ISO local date ("2024-12-31"). */
  rateDate: LocalDate | null;
  note: string | null;
  updatedAt: Timestamp | null;
}

export interface ExchangeRateTable {
  baseCurrency: string;
  rates: ExchangeRate[];
}

export interface ExchangeRateInput {
  currency?: string;
  baseCurrency?: string;
  year?: number;
  rate: number;
  sourceLabel: string;
  rateDate: string | null;
  note: string | null;
  version?: number;
}

/* ---------- report centre (istatistik §5) ---------- */

/** Report groups: Araştırmacı (ARS), Birim (BRM), Araştırma ve Çıktı (ARC), Resmî (RSM). */
export const REPORT_GROUPS = ["ARS", "BRM", "ARC", "RSM"] as const;
export type ReportGroup = (typeof REPORT_GROUPS)[number];
export const REPORT_FORMATS = ["xlsx", "pdf"] as const;
export type ReportFormat = (typeof REPORT_FORMATS)[number];
export const REPORT_FREQUENCIES = ["WEEKLY", "MONTHLY"] as const;
export type ReportFrequency = (typeof REPORT_FREQUENCIES)[number];

/** Report kind (the web never keys on report codes): academic CV, official (frozen period) or standard. */
export type ReportKind = "CV" | "OFFICIAL" | "STANDARD";

/** Scope of the caller's reports: the whole institution, or the stats.view scope roots. */
export interface ReportScope {
  kind: "INSTITUTION" | "UNITS";
  unitIds: Uuid[];
}

export interface ReportInfo {
  code: string;
  group: string;
  title: string;
  note: string;
  /** Official reports (R-RSM-*) are produced from a frozen period only. */
  frozenPeriodRequired: boolean;
  /** Academic CV without reports.run: only the caller's own CV. */
  selfOnly: boolean;
  formats: string[];
  /** Optional so that an older API without the field still parses. */
  kind?: ReportKind;
  /** Structured scope; older APIs sent "institution" or "<n> unit(s)". */
  scope: ReportScope | string;
}

/** Run parameters; every one is optional and the scope always comes from the session. */
export interface ReportParams {
  unit?: Uuid;
  yearFrom?: number;
  yearTo?: number;
  period?: string;
  counting?: Counting;
  citationSource?: string;
  set?: WorkSet;
  person?: Uuid;
  cvFormat?: "institution" | "yok";
  style?: "apa" | "chicago";
}

export interface ReportRunRequest {
  params: ReportParams;
  format: ReportFormat;
  locale: string;
  async: boolean;
}

export type ReportJobStatus = "QUEUED" | "RUNNING" | "DONE" | "FAILED";

export interface ReportJob {
  id: Uuid;
  reportCode: string;
  format: string;
  locale: string;
  status: ReportJobStatus | string;
  background: boolean;
  filename: string | null;
  /** Problem code of a failed run (e.g. report_failed). */
  error: string | null;
  /** Run parameters as given (unit, years, period, set, counting, CV options). */
  params?: Partial<ReportParams> & Record<string, unknown>;
  createdAt: Timestamp;
  finishedAt: Timestamp | null;
  expiresAt: Timestamp;
}

export interface ReportSubscription {
  id: Uuid;
  version: number;
  reportCode: string;
  params: ReportParams;
  format: string;
  locale: string;
  frequency: ReportFrequency | string;
  nextRunAt: Timestamp | null;
  lastRunAt: Timestamp | null;
  active: boolean;
}

export interface ReportSubscriptionInput {
  reportCode: string;
  params: ReportParams;
  format: ReportFormat;
  locale: string;
  frequency: ReportFrequency;
}
