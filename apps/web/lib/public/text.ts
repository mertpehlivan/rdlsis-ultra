import type { LocalizedText } from "@/lib/api/types";
import type { ContentText, Timestamp } from "./types";

/* ---------- slugs (mirror of net.rdlultra.shared.text.Slugs) ---------- */

const FOLD: Record<string, string> = {
  İ: "i",
  I: "i",
  ı: "i",
  i: "i",
  Ə: "e",
  ə: "e",
  Ş: "s",
  ş: "s",
  Ç: "c",
  ç: "c",
  Ğ: "g",
  ğ: "g",
  Ö: "o",
  ö: "o",
  Ü: "u",
  ü: "u",
};

/** Turkish/Azerbaijani-aware fold: İ/I/ı→i, ə→e, ş→s, ç→c, ğ→g, ö→o, ü→u; other diacritics stripped. */
export function fold(value: string | null | undefined): string {
  if (!value) return "";
  let out = "";
  for (const ch of value) out += FOLD[ch] ?? ch.toLowerCase();
  return out.normalize("NFD").replace(/\p{M}+/gu, "").toLowerCase();
}

/** Same algorithm as the API's Slugs.slugify (non-alphanumerics → '-', trimmed, max length, "x" when empty). */
export function slugify(value: string | null | undefined, maxLength = 80): string {
  let slug = fold(value)
    .replace(/[^a-z0-9]+/g, "-")
    .replace(/^-+|-+$/g, "");
  if (slug.length > maxLength) slug = slug.slice(0, maxLength).replace(/-+$/, "");
  return slug || "x";
}

/* ---------- content text (original language + translations) ---------- */

const NON_TEXT_KEYS = new Set(["lang", "translationSource"]);

function str(v: unknown): string | null {
  return typeof v === "string" && v.trim() ? v.trim() : null;
}

export interface LangText {
  lang: string;
  text: string;
  /** True when the requested language was unavailable and another one was used. */
  fallback?: boolean;
}

/** The text in its original language ({lang} key), else the first available value. */
export function originalText(ct: ContentText | null | undefined): LangText | null {
  if (!ct) return null;
  const lang = str(ct.lang);
  if (lang) {
    const text = str(ct[lang]);
    if (text) return { lang, text };
  }
  for (const [k, v] of Object.entries(ct)) {
    const text = NON_TEXT_KEYS.has(k) ? null : str(v);
    if (text) return { lang: k, text };
  }
  return null;
}

/** Every language version except the original, in a stable order (tr, en, az first). */
export function translations(ct: ContentText | null | undefined): LangText[] {
  const original = originalText(ct);
  if (!ct || !original) return [];
  const order = (k: string) => {
    const i = ["tr", "en", "az"].indexOf(k);
    return i === -1 ? 9 : i;
  };
  return Object.entries(ct)
    .filter(([k]) => !NON_TEXT_KEYS.has(k) && k !== original.lang)
    .flatMap(([k, v]) => {
      const text = str(v);
      return text && text !== original.text ? [{ lang: k, text }] : [];
    })
    .sort((a, b) => order(a.lang) - order(b.lang));
}

/** Requested language, else the original, else anything. */
export function contentIn(ct: ContentText | null | undefined, locale: string): LangText | null {
  if (!ct) return null;
  const text = str(ct[locale]);
  if (text) return { lang: locale, text, fallback: false };
  const original = originalText(ct);
  return original ? { ...original, fallback: true } : null;
}

/** LocalizedText resolution that also reports which language was used (for `lang` attributes). */
export function localizedWithLang(
  text: LocalizedText | null | undefined,
  locale: string,
  fallbackChain: readonly string[] = ["tr", "en", "az"],
): LangText | null {
  if (!text) return null;
  const get = (l: string) => (l === "tr" || l === "en" || l === "az" ? str(text[l]) : null);
  for (const l of [locale, ...fallbackChain, "tr", "en", "az"]) {
    const v = get(l);
    if (v) return { lang: l, text: v, fallback: l !== locale };
  }
  return null;
}

/** Canonical portal path of a work: /publications/{publicId}-{slug of the original-language title}. */
export function publicationPath(publicId: string, title: ContentText | null | undefined): string {
  return `/publications/${publicId}-${slugify(originalText(title)?.text ?? "")}`;
}

/* ---------- dates ---------- */

/** ISO text, a local date ("2024-05-17") or epoch millis → Date (null when unparsable). */
export function toDate(value: Timestamp | null | undefined): Date | null {
  if (value === null || value === undefined || value === "") return null;
  const d = typeof value === "string" && /^\d{4}-\d{2}-\d{2}$/.test(value) ? new Date(`${value}T00:00:00Z`) : new Date(value);
  return Number.isNaN(d.getTime()) ? null : d;
}

export function toIsoDate(value: Timestamp | null | undefined): string | null {
  return toDate(value)?.toISOString().slice(0, 10) ?? null;
}

export function toIsoInstant(value: Timestamp | null | undefined): string | null {
  return toDate(value)?.toISOString() ?? null;
}

/* ---------- descriptions ---------- */

/** Plain text of a short Markdown/prose snippet, cut at a word boundary (meta descriptions). */
export function excerpt(value: string | null | undefined, max = 160): string {
  if (!value) return "";
  const plain = value
    .replace(/<\/?[a-z][^>]*>/gi, " ")
    .replace(/!\[[^\]]*\]\([^)]*\)/g, "")
    .replace(/\[([^\]]*)\]\((?:[^()]|\([^)]*\))*\)/g, "$1")
    .replace(/[#>*_`~|-]+/g, " ")
    .replace(/\s+/g, " ")
    .trim();
  if (plain.length <= max) return plain;
  const cut = plain.slice(0, max - 1);
  const space = cut.lastIndexOf(" ");
  return `${(space > max * 0.6 ? cut.slice(0, space) : cut).replace(/[\s,.;:]+$/, "")}…`;
}

/** Splits "123-145" / "123–145" / "e0123" into first and last page. */
export function pageRange(pages: string | null | undefined): { first: string | null; last: string | null } {
  if (!pages) return { first: null, last: null };
  const m = /^\s*([^\s\-–—]+)\s*[-–—]+\s*([^\s\-–—]+)\s*$/.exec(pages);
  return m ? { first: m[1] ?? null, last: m[2] ?? null } : { first: pages.trim() || null, last: null };
}

export function initials(name: string): string {
  return name
    .split(/\s+/)
    .filter(Boolean)
    .map((p) => p[0])
    .filter((c): c is string => !!c)
    .slice(0, 2)
    .join("")
    .toLocaleUpperCase();
}

/** Localised name of a language code ("en" → "İngilizce" in Turkish); the code when unknown. */
export function languageName(code: string | null | undefined, locale: string): string {
  if (!code) return "";
  try {
    return new Intl.DisplayNames([locale], { type: "language" }).of(code) ?? code;
  } catch {
    return code;
  }
}

/** decodeURIComponent that never throws (malformed escapes are kept as they are). */
export function safeDecode(value: string): string {
  try {
    return decodeURIComponent(value);
  } catch {
    return value;
  }
}
