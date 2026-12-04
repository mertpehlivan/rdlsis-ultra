import type { ContentText, CvRecord, Publication } from "@/lib/api/types";

/** Resolves {lang, tr, en, …} content text: UI locale, then the original language, then any text. */
export function contentText(value: unknown, locale: string): string {
  if (typeof value === "string") return value;
  if (!value || typeof value !== "object") return "";
  const v = value as ContentText;
  const pick = (k: unknown) => (typeof k === "string" && typeof v[k] === "string" && (v[k] as string).trim() ? (v[k] as string) : null);
  return (
    pick(locale) ??
    pick(v.lang) ??
    Object.entries(v)
      .filter(([k, x]) => k !== "lang" && k !== "translationSource" && typeof x === "string" && x.trim())
      .map(([, x]) => x as string)[0] ??
    ""
  );
}

/** Language of the text actually shown (for the lang attribute). */
export function contentLang(value: unknown, locale: string): string | undefined {
  if (!value || typeof value !== "object") return undefined;
  const v = value as ContentText;
  if (typeof v[locale] === "string" && (v[locale] as string).trim()) return locale;
  return typeof v.lang === "string" ? v.lang : undefined;
}

const TITLE_KEYS = ["title", "course_name", "thesis_title", "student_name", "name"];

export function recordTitle(r: CvRecord, locale: string): { text: string; lang?: string } {
  for (const k of TITLE_KEYS) {
    const text = contentText(r.data[k], locale);
    if (text) return { text, lang: contentLang(r.data[k], locale) };
  }
  for (const v of Object.values(r.data)) {
    const text = contentText(v, locale);
    if (text && text.length < 400) return { text, lang: contentLang(v, locale) };
  }
  return { text: r.publicId };
}

export function publicationTitle(p: Publication, locale: string): { text: string; lang?: string } {
  const text = contentText(p.title, locale) || contentText(p.data.title, locale);
  return { text: text || p.publicId, lang: contentLang(p.title, locale) };
}

/** Year / period / date line of a CV record ("2021 – 2024", "2023", "2025-2026"). */
export function recordWhen(r: CvRecord, ongoingLabel: string): string {
  const d = r.data;
  const period = d.period as { start?: string | null; end?: string | null; ongoing?: boolean } | undefined;
  if (period && typeof period === "object" && period.start) {
    return `${period.start}${period.ongoing ? ` – ${ongoingLabel}` : period.end ? ` – ${period.end}` : ""}`;
  }
  for (const k of ["academic_year", "year", "date", "application_date", "registration_date"]) {
    if (typeof d[k] === "string" || typeof d[k] === "number") return String(d[k]);
  }
  return "";
}

/**
 * Retracted publication (katalog §2.2, same rule as the analytics' ProjectionSql.RETRACTED): publication.is_retracted,
 * the form's `retracted` flag (extra.retracted) or the target of a RETRACTION_OF relation.
 */
export function isRetracted(p: Publication): boolean {
  return p.retracted || p.data.retracted === true || p.relations.some((r) => r.kind === "RETRACTION_OF" && r.toId === p.id);
}
