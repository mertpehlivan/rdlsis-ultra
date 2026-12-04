/** Dependency-free so it can be unit tested with `node --test` (lib/visitor-ip.test.mjs). */

/** IPv4 / IPv6 literal (what Caddy appends); anything else is not forwarded. */
const IP_LITERAL = /^[0-9A-Fa-f:.]{2,45}$/;

/**
 * The visitor address: the right-most X-Forwarded-For entry of the incoming request (the one the reverse proxy
 * appends — entries further left are client-supplied and untrusted). Null when missing or malformed.
 */
export function visitorIpFrom(forwardedFor: string | null | undefined): string | null {
  if (!forwardedFor) return null;
  const parts = forwardedFor.split(",").map((p) => p.trim()).filter(Boolean);
  const last = parts.at(-1);
  return last && IP_LITERAL.test(last) ? last : null;
}

