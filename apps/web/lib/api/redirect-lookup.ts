/**
 * Redirect-table lookup for the edge of the app (proxy.ts), where the RSC helpers (cookies(),
 * Next data cache) are unavailable. Anonymous, short timeout; any failure means "no redirect".
 */
import { safeReturnTo } from "@/lib/safe-url";
import { INTERNAL_API_URL } from "./internal-url";

export async function fetchRedirectTarget(path: string): Promise<string | null> {
  try {
    const res = await fetch(`${INTERNAL_API_URL}/api/v1/public/redirect?path=${encodeURIComponent(path)}`, {
      headers: { Accept: "application/json" },
      signal: AbortSignal.timeout(1500),
    });
    if (res.status !== 200) return null;
    const body = (await res.json()) as { to?: unknown };
    const to = body.to;
    return typeof to === "string" ? safeReturnTo(to, "") || null : null;
  } catch {
    return null;
  }
}
