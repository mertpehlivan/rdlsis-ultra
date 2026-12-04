import { redirect } from "@/i18n/navigation";
import type { AppLocale } from "@/i18n/routing";

/** Links in notification e-mails ("/me/inbox", "/me/publications?confirm=…") lead to the CV pages. */
export default async function MeLink({ params }: { params: Promise<{ locale: AppLocale; rest: string[] }> }) {
  const { locale, rest } = await params;
  redirect({ href: rest[0] === "inbox" ? "/panel/cv/inbox" : "/panel/cv", locale });
}
