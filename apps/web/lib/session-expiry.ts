import { isAppLocale, routing } from "@/i18n/routing";
import { isApiError } from "@/lib/api/errors";
import { safeReturnTo } from "@/lib/safe-url";

/** A 401 from the API outside the sign-in flow: the session ended (timeout, sign-out elsewhere). */
export function isSessionExpired(error: unknown): boolean {
  return isApiError(error) && error.status === 401 && error.rawCode === "unauthenticated";
}

let redirecting = false;

/**
 * Sends the browser to the sign-in page with a returnTo for the current panel page. A full page
 * load on purpose: it drops all client state of the old session and re-enters the strict CSP area.
 * No-op outside the panel (public pages never require a session) and on the sign-in pages.
 */
export function redirectToLogin(): void {
  if (typeof window === "undefined" || redirecting) return;
  const { pathname, search } = window.location;
  const [, first = "", ...rest] = pathname.split("/");
  const locale = isAppLocale(first) ? first : routing.defaultLocale;
  const appPath = isAppLocale(first) ? `/${rest.join("/")}` : pathname;
  if (!appPath.startsWith("/panel")) return;
  redirecting = true;
  const returnTo = safeReturnTo(appPath + search);
  const login = new URL(`/${locale}/auth/login`, window.location.origin);
  login.searchParams.set("returnTo", returnTo);
  login.searchParams.set("expired", "1");
  window.location.assign(login.href);
}
