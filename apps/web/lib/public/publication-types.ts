/**
 * Core publication types offered as a filter on the portal (codes of the `publication_type`
 * reference list, V7 migration). Labels come from messages (portal.pubType.*) because the
 * reference endpoint needs a session; institution-specific types still render via the API label.
 */
export const PUBLICATION_TYPES = [
  { code: "core:article", key: "article" },
  { code: "core:review", key: "review" },
  { code: "core:conference_paper", key: "conferencePaper" },
  { code: "core:book", key: "book" },
  { code: "core:book_chapter", key: "bookChapter" },
  { code: "core:edited_book", key: "editedBook" },
  { code: "core:thesis", key: "thesis" },
  { code: "core:report", key: "report" },
  { code: "core:dataset", key: "dataset" },
  { code: "core:preprint", key: "preprint" },
] as const;

export type PublicationTypeKey = (typeof PUBLICATION_TYPES)[number]["key"];

export function isPublicationTypeCode(value: string | undefined): boolean {
  return !!value && PUBLICATION_TYPES.some((t) => t.code === value);
}

/** Journal-like types (Highwire citation_journal_title; reference meta "journal": true). */
export const JOURNAL_TYPES = new Set(["core:article", "core:review", "core:editorial", "core:letter", "core:corrigendum"]);
export const CONFERENCE_TYPES = new Set(["core:conference_paper", "core:poster"]);

/** schema.org type of a work page. */
export function schemaTypeOf(code: string | null | undefined): string {
  switch (code) {
    case "core:book":
    case "core:edited_book":
      return "Book";
    case "core:book_chapter":
      return "Chapter";
    case "core:thesis":
      return "Thesis";
    case "core:dataset":
      return "Dataset";
    case "core:report":
      return "Report";
    default:
      return "ScholarlyArticle";
  }
}
