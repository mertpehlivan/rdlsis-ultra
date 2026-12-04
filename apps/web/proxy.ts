import createMiddleware from "next-intl/middleware";
import { NextRequest, NextResponse } from "next/server";
import { isAppLocale, routing } from "./i18n/routing";
import { fetchRedirectTarget } from "./lib/api/redirect-lookup";
import { buildCsp, createNonce, cspModeFor, NONCE_HEADER } from "./lib/csp";
import { PATHNAME_HEADER } from "./lib/request-path";

const intl = createMiddleware(routing);

const DEV = process.env.NODE_ENV === "development";

/** First path segments the app itself serves; anything else without a locale may be a legacy URL. */
const APP_SEGMENTS = new Set([
  "panel",
  "auth",
  "setup",
  "researchers",
  "publications",
  "units",
  "pages",
  "search",
  "contact",
  "support",
  "email",
  "notifications",
  "me",
  "admin",
]);

/**
 * Legacy (rdl-sis) and other locale-less public URLs: url_redirect stores locale-less paths, so
 * such a request is answered with one permanent redirect straight to "/{locale}{to}" instead of
 * a locale-prefixing hop followed by a second redirect.
 */
async function legacyRedirect(request: NextRequest): Promise<NextResponse | null> {
  const { pathname } = request.nextUrl;
  const first = pathname.split("/")[1] ?? "";
  if (pathname === "/" || isAppLocale(first) || APP_SEGMENTS.has(first)) return null;
  let lookup = pathname.length > 1 ? pathname.replace(/\/+$/, "") : pathname;
  try {
    lookup = decodeURIComponent(lookup);
  } catch {
    // keep the raw path when it is not valid percent-encoding
  }
  const to = await fetchRedirectTarget(lookup);
  if (!to) return null;
  const cookieLocale = request.cookies.get("NEXT_LOCALE")?.value;
  const locale = isAppLocale(cookieLocale) ? cookieLocale : routing.defaultLocale;
  return NextResponse.redirect(new URL(`/${locale}${to}`, request.url), 308);
}

function isHttps(request: NextRequest): boolean {
  const forwarded = request.headers.get("x-forwarded-proto")?.split(",")[0]?.trim();
  return forwarded === "https" || request.nextUrl.protocol === "https:";
}

/**
 * Next 16 "proxy" (formerly middleware): legacy URL redirects, the Content-Security-Policy
 * (lib/csp.ts: a per-request nonce for the panel/auth/setup areas, the portal policy for the
 * statically rendered public pages), then locale negotiation and prefixing via next-intl. Also
 * forwards the requested path to server components so guards can build a returnTo.
 */
export default async function proxy(request: NextRequest) {
  const legacy = await legacyRedirect(request);
  if (legacy) return legacy;

  const mode = cspModeFor(request.nextUrl.pathname, isAppLocale);
  const nonce = mode === "strict" ? createNonce() : undefined;
  const csp = await buildCsp({ mode, nonce, dev: DEV, https: isHttps(request) });

  const headers = new Headers(request.headers);
  headers.set(PATHNAME_HEADER, request.nextUrl.pathname + request.nextUrl.search);
  if (nonce) {
    // Next extracts the nonce from the request's CSP header and applies it to its scripts.
    headers.set("Content-Security-Policy", csp);
    headers.set(NONCE_HEADER, nonce);
  } else {
    headers.delete("Content-Security-Policy");
    headers.delete(NONCE_HEADER);
  }
  const response = intl(new NextRequest(request, { headers }));
  response.headers.set("Content-Security-Policy", csp);
  return response;
}

export const config = {
  // Everything except the API rewrite, the OAI-PMH endpoint, sitemaps, Next internals and files with an extension.
  matcher: ["/((?!api|oai|sitemaps|_next|_vercel|.*\\..*).*)"],
};
