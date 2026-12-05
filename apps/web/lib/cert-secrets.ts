/**
 * Pure helpers of the Certificates and Secrets pages (O6): remaining-validity tone by notification threshold,
 * the settings document that applies an uploaded certificate, PEM sanity checks before an upload and the typed
 * confirmation of a KEK rotation. No runtime imports: the unit tests run this file directly with Node's type
 * stripping.
 */
import type { InfraSettings } from "./api/config-types";

/** Expiry notification thresholds in days (the API sends its own list; this is the fallback). */
export const DEFAULT_CERT_THRESHOLDS = [30, 14, 7, 1] as const;

export type CertTone = "expired" | "critical" | "warning" | "notice" | "ok" | "unknown";

/**
 * Tone of a remaining validity: beyond the largest threshold "ok"; within the largest "notice", the second
 * "warning", the third and below "critical"; negative "expired". Thresholds are taken in descending order.
 */
export function certTone(daysLeft: number | null | undefined, thresholds?: readonly number[] | null): CertTone {
  if (daysLeft === null || daysLeft === undefined || !Number.isFinite(daysLeft)) return "unknown";
  if (daysLeft < 0) return "expired";
  const t = [...(thresholds && thresholds.length > 0 ? thresholds : DEFAULT_CERT_THRESHOLDS)]
    .filter((x) => Number.isFinite(x))
    .sort((a, b) => b - a);
  if (t.length === 0 || daysLeft > t[0]) return "ok";
  if (t.length >= 3 && daysLeft <= t[2]) return "critical";
  if (t.length >= 2 && daysLeft <= t[1]) return "warning";
  return "notice";
}

/** The smallest threshold the remaining validity has reached (null when none). */
export function crossedThreshold(daysLeft: number | null | undefined, thresholds?: readonly number[] | null): number | null {
  if (daysLeft === null || daysLeft === undefined || !Number.isFinite(daysLeft)) return null;
  const t = [...(thresholds && thresholds.length > 0 ? thresholds : DEFAULT_CERT_THRESHOLDS)].sort((a, b) => a - b);
  return t.find((x) => daysLeft <= x) ?? null;
}

/* ---------- applying an uploaded certificate ---------- */

/**
 * The active settings document with `tls` switched to the staged custom certificate (contract O6): mode
 * custom, its fingerprint and optional CA root; the ACME CA fields and trusted proxies emptied (they do not
 * apply), the ACME e-mail kept so that switching back later needs no re-entry.
 */
export function customTlsDocument(active: InfraSettings, sha256: string, caRootPem?: string | null): InfraSettings {
  return {
    ...active,
    tls: {
      ...active.tls,
      mode: "custom",
      customCertSha256: sha256.trim().toLowerCase(),
      customCaRoot: (caRootPem ?? "").trim(),
      acmeEmail: active.tls?.acmeEmail ?? "",
      acmeCa: "",
      acmeDirectory: "",
      acmeCaRoot: "",
      trustedProxies: [],
    },
  };
}

/* ---------- PEM checks before an upload (the host agent stays the authority) ---------- */

const PEM_BLOCK = /-----BEGIN ([A-Z0-9 ]+)-----[\s\S]*?-----END \1-----/g;

/** Labels of the PEM blocks in a text, in order ("CERTIFICATE", "PRIVATE KEY", "EC PRIVATE KEY", …). */
export function pemLabels(text: string): string[] {
  return [...text.matchAll(PEM_BLOCK)].map((m) => m[1]);
}

export function containsPrivateKey(text: string): boolean {
  return /-----BEGIN [A-Z0-9 ]*PRIVATE KEY-----/.test(text);
}

export type PemFieldProblem = "required" | "no_certificate" | "no_private_key" | "private_key_in_certificate";

/** Problems of the upload fields that are clear without the host (a private key pasted into a certificate field…). */
export function certUploadProblems(input: { certPem: string; keyPem: string; caRootPem: string }): {
  certPem?: PemFieldProblem;
  keyPem?: PemFieldProblem;
  caRootPem?: PemFieldProblem;
} {
  const out: { certPem?: PemFieldProblem; keyPem?: PemFieldProblem; caRootPem?: PemFieldProblem } = {};
  const cert = input.certPem.trim();
  const key = input.keyPem.trim();
  const ca = input.caRootPem.trim();
  if (cert === "") out.certPem = "required";
  else if (containsPrivateKey(cert)) out.certPem = "private_key_in_certificate";
  else if (!pemLabels(cert).includes("CERTIFICATE")) out.certPem = "no_certificate";
  if (key === "") out.keyPem = "required";
  else if (!containsPrivateKey(key)) out.keyPem = "no_private_key";
  if (ca !== "") {
    if (containsPrivateKey(ca)) out.caRootPem = "private_key_in_certificate";
    else if (!pemLabels(ca).includes("CERTIFICATE")) out.caRootPem = "no_certificate";
  }
  return out;
}

/** "ab12cd…" → "AB:12:CD:…" (display form of a fingerprint). */
export function formatFingerprint(hex: string | null | undefined): string {
  const h = (hex ?? "").replace(/[^0-9a-f]/gi, "").toUpperCase();
  return h.match(/.{1,2}/g)?.join(":") ?? "";
}

/* ---------- typed confirmation (KEK rotation) ---------- */

const LOCALE_INDEX: Record<string, number> = { tr: 0, en: 1, az: 2 };

/** The phrase shown to the user: the word of the UI language (tr, en, az order) and the institution's short name. */
export function confirmationPhrase(words: readonly string[] | null | undefined, locale: string, shortName: string | null | undefined): string {
  const list = (words ?? []).filter((w) => w.trim() !== "");
  const word = list[LOCALE_INDEX[locale] ?? 0] ?? list[0] ?? "";
  return [word.trim(), (shortName ?? "").trim()].filter(Boolean).join(" ");
}

/** Upper-case forms of a text under the UI locale and the three catalogue locales (dotted/dotless i). */
function forms(value: string, locale: string): Set<string> {
  const v = value.trim().replace(/\s+/g, " ");
  return new Set([locale, "tr", "en", "az"].map((l) => v.toLocaleUpperCase(l)));
}

/**
 * The canonical phrase ("<word> <short name>", word exactly as the API listed it) the typed text matches in
 * any of the languages, or null. Case and repeated blanks are ignored (locale-aware upper case).
 */
export function matchConfirmation(
  typed: string,
  words: readonly string[] | null | undefined,
  shortName: string | null | undefined,
  locale: string,
): string | null {
  if (typed.trim() === "") return null;
  const t = forms(typed, locale);
  const name = (shortName ?? "").trim();
  for (const word of words ?? []) {
    const phrase = [word.trim(), name].filter(Boolean).join(" ");
    if (phrase === "") continue;
    for (const f of forms(phrase, locale)) if (t.has(f)) return phrase;
  }
  return null;
}
