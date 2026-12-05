/**
 * Pure helpers of the update panel (O5, kurulum-yonetimi §6): validation of the maintenance window settings (same
 * rules as the API's UpdateRules), release notes in the UI language, version comparison and the host actions an
 * update result can ask for.
 */

export const WINDOW_MIN_MINUTES = 30;
export const WINDOW_MAX_MINUTES = 360;

/** "HH:MM" (24 h, no seconds), as `<input type="time">` delivers it. */
export function isWindowStart(value: string): boolean {
  return /^([01]\d|2[0-3]):[0-5]\d$/.test(value.trim());
}

/** Whole minutes between 30 and 360, else null. */
export function parseWindowMinutes(value: string): number | null {
  const v = value.trim();
  if (!/^\d{1,4}$/.test(v)) return null;
  const n = Number(v);
  return n >= WINDOW_MIN_MINUTES && n <= WINDOW_MAX_MINUTES ? n : null;
}

/**
 * IANA region zone the runtime knows ("Europe/Istanbul", "Asia/Baku", or "UTC"); fixed offsets and abbreviations
 * are refused because the window must follow daylight saving time (the API applies the same rule).
 */
export function isIanaZone(value: string): boolean {
  const tz = value.trim();
  if (tz === "" || tz.length > 64) return false;
  if (tz !== "UTC" && !/^[A-Za-z][A-Za-z0-9_+-]*(\/[A-Za-z0-9_+-]+)+$/.test(tz)) return false;
  try {
    new Intl.DateTimeFormat("en", { timeZone: tz });
    return true;
  } catch {
    return false;
  }
}

export interface Notes {
  tr?: string | null;
  en?: string | null;
  az?: string | null;
}

/**
 * Notes in the UI language; English as the fallback, then any language with text. `fallback` says the text is not in
 * the requested language; empty text when no language has any.
 */
export function pickNotes(notes: Notes | null | undefined, locale: string): { text: string; lang: string | null; fallback: boolean } {
  const get = (l: string) => {
    const v = notes?.[l as keyof Notes];
    return typeof v === "string" ? v.trim() : "";
  };
  for (const l of [locale, "en", "tr", "az"]) {
    const text = get(l);
    if (text) return { text, lang: l, fallback: l !== locale };
  }
  return { text: "", lang: null, fallback: false };
}

/** Numeric X.Y.Z comparison; malformed versions sort first. */
export function compareVersions(a: string | null | undefined, b: string | null | undefined): number {
  const parse = (v: string | null | undefined) => (v && /^\d+\.\d+\.\d+$/.test(v) ? v.split(".").map(Number) : null);
  const x = parse(a);
  const y = parse(b);
  if (!x || !y) return x ? 1 : y ? -1 : 0;
  for (let i = 0; i < 3; i++) {
    if (x[i] !== y[i]) return x[i]! < y[i]! ? -1 : 1;
  }
  return 0;
}

const HOST_ACTIONS: Record<string, "socketProxyPolicy" | "socketProxyImage"> = {
  "socket-proxy-policy": "socketProxyPolicy",
  "socket-proxy-image": "socketProxyImage",
};

/** Message key of a host action an update result asks for ("socket-proxy-policy" → "socketProxyPolicy"), or null. */
export function hostActionKey(action: string): "socketProxyPolicy" | "socketProxyImage" | null {
  return HOST_ACTIONS[action] ?? null;
}
