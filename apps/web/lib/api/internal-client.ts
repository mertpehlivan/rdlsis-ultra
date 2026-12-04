import { readFileSync } from "node:fs";
import { headers } from "next/headers";
import { visitorIpFrom } from "@/lib/visitor-ip";

/**
 * Server-only trust headers for portal reads (lib/public/api.ts). The API rate-limits free-text public searches
 * per client; behind the Next server every request would otherwise come from the same address. The web server
 * therefore names the visitor (X-Ultra-Client-IP) and proves it is the web server (X-Ultra-Internal, a shared
 * token the API checks before it believes the address). Without a configured token neither header is sent.
 */

let cachedToken: string | null | undefined;

/** PUBLIC_INTERNAL_TOKEN, else the content of the file named by PUBLIC_INTERNAL_TOKEN_FILE; null when unset. */
export function internalToken(): string | null {
  if (cachedToken !== undefined) return cachedToken;
  const direct = process.env.PUBLIC_INTERNAL_TOKEN?.trim();
  if (direct) {
    cachedToken = direct;
    return cachedToken;
  }
  const file = process.env.PUBLIC_INTERNAL_TOKEN_FILE?.trim();
  if (file) {
    try {
      cachedToken = readFileSync(file, "utf8").trim() || null;
    } catch {
      // unreadable secret file: behave as if no token were configured (the API then applies its own limits)
      cachedToken = null;
    }
    return cachedToken;
  }
  cachedToken = null;
  return cachedToken;
}

/**
 * Trust headers for a public read. `perVisitor` requests (uncached, e.g. free-text searches) carry the visitor
 * address; cached reads carry only the constant token, so the Next data cache is not split per visitor and
 * statically rendered pages never read the request headers.
 */
export async function internalHeaders(perVisitor: boolean): Promise<Record<string, string>> {
  const token = internalToken();
  if (!token) return {};
  const out: Record<string, string> = { "X-Ultra-Internal": token };
  if (perVisitor) {
    const ip = visitorIpFrom((await headers()).get("x-forwarded-for"));
    if (ip) out["X-Ultra-Client-IP"] = ip;
  }
  return out;
}
