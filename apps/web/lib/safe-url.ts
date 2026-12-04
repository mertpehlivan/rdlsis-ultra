/**
 * URL guards for values that come from data (API responses, admin-editable templates, query
 * strings). Dependency-free so they can be unit tested with `node --test` (lib/safe-url.test.mjs).
 */

// Browsers strip TAB/CR/LF from URLs and treat "\" like "/", so "/\t/evil.com" or "/\evil.com"
// would become the protocol-relative "//evil.com".
const CONTROL_OR_BACKSLASH = /[\u0000-\u001f\u007f\\]/;

const PROBE_ORIGIN = "http://returnto.invalid";

/**
 * Accepts only same-site, locale-less app paths (e.g. "/panel/admin/users?q=x"): a single leading
 * "/" followed by something other than "/" or "\", no control characters or backslashes, and the
 * value must resolve to the same origin. Anything else falls back.
 */
export function safeReturnTo(value: string | null | undefined, fallback = "/panel"): string {
  if (!value || CONTROL_OR_BACKSLASH.test(value) || value[0] !== "/") return fallback;
  if (value.length > 1 && (value[1] === "/" || value[1] === "\\")) return fallback;
  let url: URL;
  try {
    url = new URL(value, PROBE_ORIGIN);
  } catch {
    return fallback;
  }
  if (url.origin !== PROBE_ORIGIN) return fallback;
  return `${url.pathname}${url.search}${url.hash}`;
}

/**
 * An absolute http(s) URL safe to render as an outbound href, or null. Rejects javascript:, data:,
 * vbscript:, protocol-relative and relative values, credentials in the URL and control characters.
 */
export function safeHttpUrl(value: string | null | undefined): string | null {
  if (!value) return null;
  const trimmed = value.trim();
  if (!trimmed || CONTROL_OR_BACKSLASH.test(trimmed)) return null;
  let url: URL;
  try {
    url = new URL(trimmed);
  } catch {
    return null;
  }
  if (url.protocol !== "http:" && url.protocol !== "https:") return null;
  if (!url.hostname || url.username || url.password) return null;
  return url.href;
}
