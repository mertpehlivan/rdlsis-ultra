import { safeHttpUrl } from "@/lib/safe-url";

/** Outbound URL of a publication identifier (scheme codes as stored by the API); http(s) only. */
export function workIdentifierUrl(scheme: string, value: string): string | null {
  return safeHttpUrl(rawIdentifierUrl(scheme, value.trim()));
}

function rawIdentifierUrl(scheme: string, v: string): string | null {
  switch (scheme.toLowerCase()) {
    case "doi":
      return `https://doi.org/${v.replace(/^https?:\/\/(dx\.)?doi\.org\//i, "")}`;
    case "pmid":
      return `https://pubmed.ncbi.nlm.nih.gov/${v}/`;
    case "pmcid":
      return `https://www.ncbi.nlm.nih.gov/pmc/articles/${v}/`;
    case "arxiv":
      return `https://arxiv.org/abs/${v}`;
    case "handle":
      return `https://hdl.handle.net/${v}`;
    case "openalex":
      return `https://openalex.org/${v}`;
    case "url":
      return v;
    default:
      return null;
  }
}

/** Display label of an identifier scheme (codes are technical; labels are the conventional names). */
export const SCHEME_LABELS: Record<string, string> = {
  doi: "DOI",
  pmid: "PubMed",
  pmcid: "PMC",
  arxiv: "arXiv",
  handle: "Handle",
  isbn: "ISBN",
  issn: "ISSN",
  eissn: "e-ISSN",
  wos: "Web of Science",
  scopus: "Scopus",
  openalex: "OpenAlex",
  trdizin: "TR Dizin",
  orcid: "ORCID",
  scopus_id: "Scopus",
  wos_researcher_id: "Web of Science ResearcherID",
  google_scholar: "Google Scholar",
  url: "URL",
};

export function schemeLabel(scheme: string): string {
  return SCHEME_LABELS[scheme.toLowerCase()] ?? scheme;
}
