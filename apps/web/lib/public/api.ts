import { cache } from "react";
import { isApiError } from "@/lib/api/errors";
import { internalHeaders } from "@/lib/api/internal-client";
import { serverApi } from "@/lib/api/server";
import type { QueryValue } from "@/lib/api/client";
import type {
  CmsKind,
  CmsPage,
  PublicationDetail,
  PublicPage,
  ResearcherProfile,
  ResearcherRow,
  PublicRecordRow,
  ResearcherStats,
  SearchResult,
  SitemapEntry,
  SitemapKind,
  UnitDetail,
  UnitRow,
  WorkRow,
} from "./types";

/**
 * Anonymous portal reads (server only). Responses sit in the Next data cache for five minutes,
 * matching the API's Cache-Control, so crawler traffic is absorbed by ISR instead of the database.
 */
export const PUBLIC_REVALIDATE = 300;
export const PUBLIC_TAG = "public-data";

const enc = encodeURIComponent;
const BASE = "/api/v1/public";

/**
 * Free-text searches (`q`) are rate-limited per visitor by the API: they are fetched uncached with the visitor's
 * address (X-Ultra-Client-IP, vouched for by X-Ultra-Internal; lib/api/internal-client.ts). Every other read keeps
 * its ISR caching and carries only the constant token, so the data cache is not split per visitor.
 */
async function read<T>(
  path: string,
  query?: Record<string, QueryValue>,
): Promise<T> {
  const perVisitor = typeof query?.q === "string" && query.q.trim() !== "";
  return serverApi<T>(`${BASE}${path}`, {
    query,
    withSession: false,
    revalidate: perVisitor ? undefined : PUBLIC_REVALIDATE,
    tags: perVisitor ? undefined : [PUBLIC_TAG],
    headers: await internalHeaders(perVisitor),
  });
}

/** Detail read: null when the entity does not exist or is not public (404); other errors propagate. */
async function readOrNull<T>(
  path: string,
  query?: Record<string, QueryValue>,
): Promise<T | null> {
  try {
    return await read<T>(path, query);
  } catch (e) {
    if (isApiError(e) && e.status === 404) return null;
    throw e;
  }
}

export interface ResearcherQuery {
  q?: string;
  unit?: string;
  locale: string;
  page?: number;
  size?: number;
}

export interface PublicationQuery {
  q?: string;
  yearFrom?: number;
  yearTo?: number;
  type?: string;
  researcher?: string;
  /** Include card details (indexes, quartiles, citations, …). */
  detail?: boolean;
  unit?: string;
  locale: string;
  page?: number;
  size?: number;
}

export const publicApi = {
  researchers: (q: ResearcherQuery) =>
    read<PublicPage<ResearcherRow>>("/researchers", { ...q }),
  researcher: cache((slug: string, locale: string) =>
    readOrNull<ResearcherProfile>(`/researchers/${enc(slug)}`, { locale }),
  ),
  /** Profile statistics; null when unavailable (the profile page still renders without them). */
  researcherStats: cache(async (slug: string, locale: string) => {
    try {
      return await readOrNull<ResearcherStats>(
        `/researchers/${enc(slug)}/stats`,
        { locale },
      );
    } catch {
      return null;
    }
  }),
  /** One CV record type of a public profile, newest first. */
  researcherRecords: (
    slug: string,
    type: string,
    locale: string,
    page: number,
    size: number,
  ) =>
    read<PublicPage<PublicRecordRow>>(`/researchers/${enc(slug)}/records`, {
      type,
      locale,
      page,
      size,
    }),
  publications: (q: PublicationQuery) =>
    read<PublicPage<WorkRow>>("/publications", { ...q }),
  publication: cache((publicId: string, locale: string) =>
    readOrNull<PublicationDetail>(`/publications/${enc(publicId)}`, { locale }),
  ),
  units: cache((locale: string) => read<UnitRow[]>("/units", { locale })),
  unit: cache((slug: string, locale: string) =>
    readOrNull<UnitDetail>(`/units/${enc(slug)}`, { locale }),
  ),
  search: (q: string, locale: string) =>
    read<SearchResult>("/search", { q, locale }),
  sitemapCounts: () => read<Record<string, number>>("/sitemap"),
  sitemap: (kind: SitemapKind, page: number) =>
    read<SitemapEntry[]>(`/sitemap/${kind}`, { page }),
  pages: cache((kind?: CmsKind) => read<CmsPage[]>("/pages", { kind })),
  page: cache((slug: string) => readOrNull<CmsPage>(`/pages/${enc(slug)}`)),
};

/**
 * Free-text searches have a per-client request budget on the API (429 too_many_requests). The page then
 * explains the wait instead of failing: `limited` is true and `value` the given fallback.
 */
export async function unlessRateLimited<T>(
  load: () => Promise<T>,
  fallback: T,
): Promise<{ value: T; limited: boolean }> {
  try {
    return { value: await load(), limited: false };
  } catch (e) {
    if (isApiError(e) && e.status === 429)
      return { value: fallback, limited: true };
    throw e;
  }
}

/**
 * Optional sections (home blocks, latest works, statistics): a failing call removes the section
 * instead of failing the page.
 */
export async function optional<T>(load: () => Promise<T>): Promise<T | null> {
  try {
    return await load();
  } catch {
    return null;
  }
}

/**
 * Required data of a prerendered (ISR) page. While `next build` prerenders, the API may be
 * unreachable: the page then renders empty and is regenerated on the first request after the
 * revalidation window. At runtime a failure still reaches the error boundary.
 */
export async function requiredAtRuntime<T>(
  load: () => Promise<T>,
  buildFallback: T,
): Promise<T> {
  try {
    return await load();
  } catch (e) {
    if (process.env.NEXT_PHASE === "phase-production-build")
      return buildFallback;
    throw e;
  }
}

/** Target of a stored redirect for a locale-less path ("/researchers/old-slug"), or null. */
export const lookupRedirect = cache(
  async (path: string): Promise<string | null> => {
    try {
      const res = await read<{ to?: unknown } | undefined>("/redirect", {
        path,
      });
      const to = res?.to;
      return typeof to === "string" &&
        to.startsWith("/") &&
        !to.startsWith("//")
        ? to
        : null;
    } catch {
      return null;
    }
  },
);

/**
 * Public statistics (being built in the analytics module). The shape is not fixed yet, so the
 * caller only reads what it can verify at runtime; any failure or non-object body hides the slot.
 */
export async function publicStats(
  locale: string,
): Promise<Record<string, unknown> | null> {
  try {
    const body = await read<unknown>("/stats", { locale });
    return body && typeof body === "object" && !Array.isArray(body)
      ? (body as Record<string, unknown>)
      : null;
  } catch {
    return null;
  }
}
