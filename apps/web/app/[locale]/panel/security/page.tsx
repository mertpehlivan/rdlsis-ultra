import { redirect } from "@/i18n/navigation";
import type { AppLocale } from "@/i18n/routing";

/** Security e-mails (MFA enabled / reset) link to /panel/security; the page lives under the account area. */
export default async function SecurityAlias({ params }: { params: Promise<{ locale: AppLocale }> }) {
  const { locale } = await params;
  redirect({ href: "/panel/account/security", locale });
}
