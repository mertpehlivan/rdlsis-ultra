import type { LocaleCode, LocalizedText } from "@/lib/api/types";

const DEFAULT_FALLBACK: readonly LocaleCode[] = ["tr", "en", "az"];

/** Mirrors LocalizedText.resolve on the server: requested locale → fallback chain → any value. */
export function resolveText(
  text: LocalizedText | null | undefined,
  locale: string,
  fallbackChain: readonly string[] = DEFAULT_FALLBACK,
): string {
  if (!text) return "";
  const get = (l: string): string | null => {
    const v = l === "tr" || l === "en" || l === "az" ? text[l] : null;
    return v && v.trim() ? v : null;
  };
  return (
    get(locale) ??
    fallbackChain.map(get).find((v): v is string => v !== null) ??
    DEFAULT_FALLBACK.map(get).find((v): v is string => v !== null) ??
    ""
  );
}

export function toLocalizedValue(text: LocalizedText | null | undefined): Record<LocaleCode, string> {
  return { tr: text?.tr ?? "", en: text?.en ?? "", az: text?.az ?? "" };
}

export function fromLocalizedValue(value: Record<LocaleCode, string>): LocalizedText {
  const clean = (v: string) => (v.trim() ? v.trim() : null);
  return { tr: clean(value.tr), en: clean(value.en), az: clean(value.az) };
}
