import { headers } from "next/headers";
import { redirect } from "@/i18n/navigation";
import type { AppLocale } from "@/i18n/routing";
import { getMe } from "@/lib/api/public-config";
import type { AuthenticatedMe, Me } from "@/lib/api/types";
import { hasPermission } from "@/lib/permissions";
import { PATHNAME_HEADER, safeReturnTo, stripLocale } from "@/lib/request-path";

export function isAuthenticated(me: Me | null | undefined): me is AuthenticatedMe {
  return !!me && me.authenticated && !!me.id;
}

/** Locale-less path of the current request (set by proxy.ts), e.g. "/panel/admin/users?q=x". */
async function currentAppPath(): Promise<string | null> {
  const requested = (await headers()).get(PATHNAME_HEADER);
  return requested ? stripLocale(requested) : null;
}

/** Server-side guard for the panel: anonymous visitors go to the login page with a returnTo. */
export async function requireUser(locale: AppLocale): Promise<AuthenticatedMe> {
  const me = await getMe();
  if (isAuthenticated(me)) {
    return me;
  }
  const returnTo = safeReturnTo(await currentAppPath());
  return redirect({ href: { pathname: "/auth/login", query: { returnTo } }, locale });
}

function toSecuritySetup(locale: AppLocale): never {
  return redirect({ href: { pathname: "/panel/account/security", query: { required: "1" } }, locale });
}

/**
 * Called by the panel layout (before anything streams, so the redirect is a real 307):
 * while the server reports mfaSetupRequired, administration routes lead to MFA setup.
 */
export async function enforceMfaSetup(me: AuthenticatedMe, locale: AppLocale): Promise<void> {
  if (me.mfaSetupRequired && (await currentAppPath())?.startsWith("/panel/admin")) {
    toSecuritySetup(locale);
  }
}

/** Administrative pages require MFA to be configured first (defence in depth for enforceMfaSetup). */
export async function requireAdmin(locale: AppLocale): Promise<AuthenticatedMe> {
  const me = await requireUser(locale);
  if (me.mfaSetupRequired) {
    toSecuritySetup(locale);
  }
  return me;
}

export { hasPermission };
