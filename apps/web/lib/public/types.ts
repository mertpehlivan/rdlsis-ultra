/**
 * DTOs of the anonymous portal API (apps/api publicsite: PublicController, PublicReadService,
 * CmsService). Keys are camelCase (Rows.camel); SQL timestamps arrive as ISO text or epoch millis.
 */
import type { LocalizedText } from "@/lib/api/types";

export type Timestamp = string | number;

export interface PublicPage<T> {
  items: T[];
  page: number;
  size: number;
  total: number;
}

/** Content text of a work: {lang: original language, "<iso>": text, translationSource?: {...}}. */
export type ContentText = Record<string, unknown>;

/* ---------- researchers ---------- */

export interface ResearcherRow {
  slug: string;
  displayName: string;
  academicTitle: string | null;
  unitSlug: string | null;
  unitName: string | null;
  hasPhoto: boolean;
  /** Versioned public photo URL (API path); null without a photo. */
  photoUrl: string | null;
  publications: number;
}

export interface PublicAcademicTitle {
  code: string;
  label: string | null;
  abbr: string | null;
}

export interface PublicAffiliation {
  unitSlug: string;
  unitName: string | null;
  position: string | null;
  isPrimary: boolean;
}

export interface PublicIdentifier {
  scheme: string;
  value: string;
  url: string | null;
}

export interface PublicMetric {
  source: string;
  metric: string;
  value: number | string | null;
  computed: boolean;
  asOf: Timestamp | null;
}

export interface ResearcherProfile {
  publicId: string;
  slug: string;
  givenName: string;
  familyName: string;
  biography: LocalizedText | null;
  researchInterests: LocalizedText | null;
  hasPhoto: boolean;
  photoUrl: string | null;
  updatedAt: Timestamp | null;
  academicTitle: PublicAcademicTitle | null;
  affiliations: PublicAffiliation[];
  identifiers: PublicIdentifier[];
  metrics: PublicMetric[];
  publicationCount: number;
  /** Ş4: present only when the researcher made the contact details public. */
  contact?: PublicContact | null;
  employment?: PublicEmployment[];
  languageSkills?: PublicLanguageSkill[];
  /** T4 fields of expertise; empty unless the researcher made the section public (M7). */
  researchAreas?: PublicResearchArea[];
  /** CV record types (projects, awards, activities, …) the researcher has public records of, in menu order. */
  recordTypes?: PublicRecordType[];
}

export interface PublicRecordType {
  code: string;
  name: string | null;
  group: string;
  groupName: string | null;
  count: number;
}

/** One public CV record (GET /public/researchers/{slug}/records?type=…); codes already resolved to labels. */
export interface PublicRecordRow {
  publicId: string;
  title: string | null;
  subType: string | null;
  role: string | null;
  scope: string | null;
  status: string | null;
  institution: string | null;
  funder: string | null;
  grantor: string | null;
  studentName: string | null;
  academicYear: string | null;
  periodStart: string | null;
  periodEnd: string | null;
  ongoing: boolean;
  eventDate: string | null;
}

/** Statistics tab of a public profile (GET /public/researchers/{slug}/stats): public, approved works only. */
export interface ResearcherStats {
  summary: {
    totalPublications: number;
    firstYear: number | null;
    lastYear: number | null;
    activeYears: number;
    avgPerYear: number;
    mostProductiveYear: number | null;
    mostProductiveCount: number;
    totalCitations: number | null;
    maxHIndex: number | null;
  };
  publicationsByYear: { year: number; count: number }[];
  publicationsByType: { code: string; label: string; count: number }[];
  topVenues: { name: string; count: number }[];
  topCoAuthors: {
    name: string;
    slug: string | null;
    photoUrl: string | null;
    count: number;
  }[];
  sources: {
    source: string;
    hIndex: number | null;
    i10: number | null;
    citations: number | null;
    documents: number | null;
    asOf: Timestamp | null;
  }[];
  citationsByYear: { year: number; bySource: Record<string, number> }[];
  openAccess: { open: number; known: number };
  authorship: {
    first: number;
    last: number;
    corresponding: number;
    known: number;
  };
  international: { international: number; known: number };
  fwci: {
    mean: number | null;
    median: number | null;
    aboveWorldAverage: number;
    known: number;
  };
  /** Publication power graph: one point per dated public work. */
  publicationPower: PowerPoint[];
}

/** Strongest index of a work on the power graph (SCIE = SCI / SCI-Expanded). */
export type PowerIndex =
  "SCIE" | "SSCI" | "AHCI" | "ESCI" | "SCOPUS" | "TRDIZIN";

export interface PowerPoint {
  publicId: string;
  title: string | null;
  year: number;
  /** Journal quartile (JCR first), null when unknown. */
  quartile: "Q1" | "Q2" | "Q3" | "Q4" | null;
  index: PowerIndex | null;
  /** Highest citation count among the sources. */
  citations: number;
}

export interface PublicResearchArea {
  area: LocalizedText | null;
  subArea: LocalizedText | null;
  keywords: string[] | null;
  classificationCode: string | null;
  /** OECD FORD field label in the requested language. */
  classification: string | null;
}

export interface PublicContact {
  phone: string | null;
  office: string | null;
  website: string | null;
}

export interface PublicEmployment {
  employerName: string;
  employerRor: string | null;
  countryCode: string | null;
  positionTitle: string | null;
  sectorCode: string | null;
  /** Sector label in the requested language. */
  sector: string | null;
  startYear: number | null;
  startMonth: number | null;
  endYear: number | null;
  endMonth: number | null;
}

export interface PublicLanguageSkill {
  languageCode: string;
  /** Language name in the requested language (reference list), may be null. */
  language: string | null;
  nativeSpeaker: boolean;
  reading: string | null;
  writing: string | null;
  speaking: string | null;
  listening: string | null;
  examCode: string | null;
  exam: string | null;
  examScore: string | null;
  examDate: Timestamp | null;
}

/* ---------- publications ---------- */

export interface WorkRow {
  publicId: string;
  slug: string;
  title: string | null;
  year: number | null;
  type: string | null;
  venue: string | null;
  authors: string[];
  doi: string | null;
  updatedAt: Timestamp | null;
  /** Card details; present only when the list was read with detail=true (profile publication cards). */
  detail?: WorkDetail | null;
}

export interface WorkDetail {
  typeCode: string | null;
  abstract: LocalizedText | null;
  volume: string | null;
  issue: string | null;
  pages: string | null;
  language: string | null;
  url: string | null;
  openAccess: string | null;
  openAccessLabel: string | null;
  open: boolean;
  keywords: string[];
  sdgs: number[];
  fwci: number | null;
  citationPercentile: number | null;
  authorCount: number | null;
  international: boolean;
  contributors: {
    name: string;
    corresponding: boolean | null;
    researcherSlug: string | null;
  }[];
  indexes: { code: string; label: string | null }[];
  quartiles: {
    source: string;
    quartile: string;
    metricYear: number | null;
  }[];
  citations: { source: string; citations: number }[];
  identifiers: { scheme: string; value: string }[];
}

export interface PublicAuthor {
  position: number;
  name: string;
  orcid: string | null;
  corresponding: boolean | null;
  role: string | null;
  researcherSlug: string | null;
  institutionUnit: string | null;
}

export interface PublicCitation {
  source: string;
  citations: number | null;
  citationsAlt: number | null;
  updatedAt: Timestamp | null;
}

export interface PublicQuartile {
  source: string;
  bestQuartile: string;
  metricYear: number | null;
  /** True when the metric year's list was used as a proxy for the publication year. */
  proxyYear: boolean | null;
}

export interface PublicIndex {
  code: string;
  label: string | null;
}

export interface PublicRelation {
  kind: string;
  targetPublicId: string;
  targetTitle: string | null;
}

export interface PublicationDetail {
  publicId: string;
  title: ContentText | null;
  abstract: ContentText | null;
  year: number | null;
  publicationDate: string | number | null;
  publicationType: string | null;
  typeLabel: string | null;
  venueName: string | null;
  volume: string | null;
  issue: string | null;
  pages: string | null;
  language: string | null;
  url: string | null;
  openAccess: string | null;
  openAccessLabel: string | null;
  keywords: unknown[] | null;
  sdgs: unknown[] | null;
  isRetracted: boolean | null;
  peerReviewed: boolean | null;
  /** Not returned today; rendered as citation_publisher when the API adds it. */
  publisher?: string | null;
  updatedAt: Timestamp | null;
  createdAt: Timestamp | null;
  authors: PublicAuthor[];
  identifiers: { scheme: string; value: string }[];
  citations: PublicCitation[];
  quartiles: PublicQuartile[];
  indexes: PublicIndex[];
  relations: PublicRelation[];
}

/* ---------- units ---------- */

export interface UnitRow {
  slug: string;
  name: string | null;
  unitType: string;
  typeLabel: string | null;
  parentSlug: string | null;
  researchers: number;
}

export interface UnitDetail {
  slug: string;
  name: string | null;
  unitType: string;
  typeLabel: string | null;
  website: string | null;
  email: string | null;
  updatedAt: Timestamp | null;
  breadcrumbs: { slug: string; name: string | null }[];
  children: { slug: string; name: string | null; unitType: string }[];
}

/* ---------- search, sitemap, CMS ---------- */

export interface SearchResult {
  researchers: PublicPage<ResearcherRow> | [];
  publications: PublicPage<WorkRow> | [];
}

export type SitemapKind = "researchers" | "publications" | "units";

export interface SitemapEntry {
  path: string;
  lastModified: Timestamp | null;
}

export type CmsKind = "PAGE" | "HOME_BLOCK" | "FAQ" | "ANNOUNCEMENT";
export const CMS_KINDS: readonly CmsKind[] = [
  "PAGE",
  "HOME_BLOCK",
  "FAQ",
  "ANNOUNCEMENT",
];

export interface CmsPage {
  id: string;
  version: number;
  slug: string;
  kind: CmsKind;
  title: LocalizedText;
  body: LocalizedText | null;
  sortOrder: number;
  published: boolean;
  publishFrom: string | null;
  publishTo: string | null;
  updatedAt: string | null;
}

export interface CmsPageInput {
  slug: string | null;
  kind: CmsKind;
  title: LocalizedText;
  body: LocalizedText | null;
  sortOrder: number;
  published: boolean;
  publishFrom: string | null;
  publishTo: string | null;
  version?: number;
}

export interface UrlRedirect {
  id: string;
  fromPath: string;
  toPath: string;
  reason: string;
  createdAt: string | null;
}
