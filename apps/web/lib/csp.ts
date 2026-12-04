import { THEME_INIT_SCRIPT } from "./theme-script";

/**
 * Content-Security-Policy for HTML responses (set per request in proxy.ts).
 *
 * Two policies, chosen by URL area:
 *
 * - "strict" (panel, sign-in, setup and the e-mail deep links that lead there): every script needs
 *   the per-request nonce ('strict-dynamic' lets Next's runtime load its chunks), no 'unsafe-inline'
 *   for scripts, and <style> elements need the nonce too. These routes are always rendered per
 *   request, which nonces require; Next reads the nonce from the request's CSP header and stamps it
 *   on its own scripts.
 *
 * - "portal" (the public, SEO-critical pages): these are prerendered / ISR-cached, so their HTML
 *   cannot contain a per-request nonce, and App Router inlines the page-specific RSC payload as
 *   inline scripts whose hashes change with every page and revalidation, so a hash list is not
 *   possible either. Inline scripts are therefore allowed ('unsafe-inline', never 'unsafe-eval' in
 *   production); every other directive matches the strict policy (same-origin connections, forms,
 *   base URI and objects locked down, no framing). The portal renders no user-supplied HTML (React
 *   escaping, the Markdown renderer builds elements, JSON-LD is escaped), so the inline allowance is
 *   defence-in-depth headroom rather than an open sink.
 *
 * A CSP applies per document, and client-side navigation keeps the first document's policy, so
 * links from the portal into the strict areas are plain anchors (full page loads).
 */

export type CspMode = "strict" | "portal";

/** Request header through which the per-request nonce reaches server components. */
export const NONCE_HEADER = "x-nonce";

/** First path segments (after the locale) served under the strict policy. */
const STRICT_SEGMENTS = new Set(["panel", "auth", "setup", "admin", "me", "notifications"]);

export function cspModeFor(pathname: string, isLocale: (segment: string) => boolean): CspMode {
  const segments = pathname.split("/").filter(Boolean);
  const first = segments[0] && isLocale(segments[0]) ? segments[1] : segments[0];
  return first && STRICT_SEGMENTS.has(first) ? "strict" : "portal";
}

export function createNonce(): string {
  const bytes = new Uint8Array(16);
  crypto.getRandomValues(bytes);
  let binary = "";
  for (const b of bytes) binary += String.fromCharCode(b);
  return btoa(binary);
}

async function sha256Source(text: string): Promise<string> {
  const digest = await crypto.subtle.digest("SHA-256", new TextEncoder().encode(text));
  let binary = "";
  for (const b of new Uint8Array(digest)) binary += String.fromCharCode(b);
  return `'sha256-${btoa(binary)}'`;
}

let themeHash: Promise<string> | null = null;

/** Hash source for the inline theme bootstrap (lib/theme-script.ts), computed once per process. */
function themeScriptHash(): Promise<string> {
  themeHash ??= sha256Source(THEME_INIT_SCRIPT);
  return themeHash;
}

export interface CspOptions {
  mode: CspMode;
  nonce?: string;
  dev: boolean;
  /** Adds upgrade-insecure-requests (production behind HTTPS). */
  https: boolean;
}

export async function buildCsp({ mode, nonce, dev, https }: CspOptions): Promise<string> {
  const eval_ = dev ? " 'unsafe-eval'" : "";
  const strict = mode === "strict" && nonce;
  const scriptSrc = strict
    ? `'self' 'nonce-${nonce}' 'strict-dynamic' ${await themeScriptHash()}${eval_}`
    : `'self' 'unsafe-inline'${eval_}`;
  // Development tooling (overlay, HMR) injects un-nonced <style> elements.
  const styleSrc = strict && !dev ? `'self' 'nonce-${nonce}'` : "'self' 'unsafe-inline'";
  const directives = [
    "default-src 'self'",
    `script-src ${scriptSrc}`,
    `style-src ${styleSrc}`,
    // Server-rendered style attributes (institution accent colour, layout widths) are not script.
    "style-src-attr 'unsafe-inline'",
    "img-src 'self' data: blob:",
    "font-src 'self' data:",
    "connect-src 'self'",
    "media-src 'self'",
    "worker-src 'self' blob:",
    "manifest-src 'self'",
    "frame-src 'none'",
    "object-src 'none'",
    "base-uri 'self'",
    "form-action 'self'",
    "frame-ancestors 'none'",
  ];
  if (https && !dev) directives.push("upgrade-insecure-requests");
  return directives.join("; ");
}
