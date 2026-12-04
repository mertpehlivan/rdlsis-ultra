/**
 * Client-side access to the per-request CSP nonce (strict areas only, see lib/csp.ts).
 * Browsers hide the nonce attribute from the DOM, but the `nonce` property of a script that
 * carries one still returns it. Libraries that inject <style> elements (Radix's scroll lock via
 * get-nonce, next-themes' transition guard) pick it up from here; on portal pages there is none.
 */
export function readCspNonce(): string | undefined {
  if (typeof document === "undefined") return undefined;
  const script = document.querySelector<HTMLScriptElement>("script[nonce]");
  return script?.nonce || undefined;
}

/** get-nonce (react-style-singleton) falls back to the webpack-compatible global. */
export function installCspNonce(): string | undefined {
  const nonce = readCspNonce();
  if (nonce) window.__webpack_nonce__ = nonce;
  return nonce;
}
