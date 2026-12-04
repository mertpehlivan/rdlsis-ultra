import { setRequestLocale } from "next-intl/server";
import type { AppLocale } from "@/i18n/routing";
import { notFoundOrRedirect } from "@/lib/public/redirects";
import { safeDecode } from "@/lib/public/text";

/**
 * Unknown paths under a locale: changed slugs, merged units and legacy rdl-sis URLs are looked up
 * in the redirect table (locale-less) and answered with 308; everything else is the localised 404.
 */
export default async function CatchAll({ params }: { params: Promise<{ locale: AppLocale; rest: string[] }> }) {
  const { locale, rest } = await params;
  setRequestLocale(locale);
  return notFoundOrRedirect(locale, `/${rest.map(safeDecode).join("/")}`);
}
