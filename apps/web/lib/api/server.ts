import { cookies } from "next/headers";
import { ApiError, toApiError } from "./errors";
import { buildQuery, type QueryValue } from "./client";
import { INTERNAL_API_URL } from "./internal-url";

/**
 * API access from React Server Components. Talks to the backend directly (INTERNAL_API_URL)
 * and forwards the incoming Cookie header so the user's session applies. Requests that carry
 * the user's cookies are never stored in the shared data cache.
 */

export interface ServerApiOptions {
  query?: Record<string, QueryValue>;
  /** Forward the user's cookies (default true). Public, cacheable reads should pass false. */
  withSession?: boolean;
  /** Seconds to keep the response in the Next data cache (anonymous requests only). */
  revalidate?: number;
  tags?: string[];
  /** Extra request headers (server-only trust headers of portal reads). */
  headers?: Record<string, string>;
}

export async function serverApi<T>(path: string, options: ServerApiOptions = {}): Promise<T> {
  const { query, withSession = true, revalidate, tags, headers: extra } = options;
  const headers = new Headers({ ...extra, Accept: "application/json, application/problem+json" });
  if (withSession) {
    const cookieHeader = (await cookies()).toString();
    if (cookieHeader) {
      headers.set("Cookie", cookieHeader);
    }
  }
  const cacheable = !withSession && revalidate !== undefined;
  let response: Response;
  try {
    response = await fetch(`${INTERNAL_API_URL}${path}${buildQuery(query)}`, {
      headers,
      ...(cacheable ? { next: { revalidate, tags } } : { cache: "no-store" as const }),
    });
  } catch {
    throw new ApiError(0, "network_error");
  }
  if (!response.ok) {
    throw await toApiError(response);
  }
  const text = await response.text();
  return (text ? JSON.parse(text) : undefined) as T;
}
