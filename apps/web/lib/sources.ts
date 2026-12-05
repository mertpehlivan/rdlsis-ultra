/**
 * Bibliographic source labels. They are proper names and identical in every language, so they
 * live outside the message catalogues. Shared by panel (client) and portal (server) code.
 */
export const SOURCE_NAMES: Record<string, string> = {
  WOS: "Web of Science",
  SCOPUS: "Scopus",
  OPENALEX: "OpenAlex",
  ORCID: "ORCID",
  TRDIZIN: "TR Dizin",
  SCHOLAR: "Google Scholar",
  CROSSREF: "Crossref",
  SJR: "SCImago (SJR)",
  JCR: "Journal Citation Reports",
  SCOPUS_CITESCORE: "Scopus CiteScore",
};

/** Compact source names for dense rows (profile metrics bar, chart legends). */
export const SOURCE_SHORT: Record<string, string> = {
  WOS: "WoS",
  SCOPUS: "Scopus",
  SCHOLAR: "Scholar",
  TRDIZIN: "TR Dizin",
  OPENALEX: "OpenAlex",
  CROSSREF: "Crossref",
  JCR: "JCR",
  SJR: "SJR",
  SCOPUS_CITESCORE: "CiteScore",
};

export function sourceShortName(code: string | null | undefined): string {
  if (!code) return "";
  return SOURCE_SHORT[code.toUpperCase()] ?? sourceName(code);
}

export function sourceName(code: string | null | undefined): string {
  if (!code) return "";
  return SOURCE_NAMES[code] ?? SOURCE_NAMES[code.toUpperCase()] ?? code;
}

/** Person-level indicators shown per source (never added up across sources). */
export const PERSON_METRICS = [
  "h_index",
  "citations_total",
  "works_count",
  "i10",
] as const;
export type PersonMetric = (typeof PERSON_METRICS)[number];
