import type { Metadata } from "next";
import { getTranslations, setRequestLocale } from "next-intl/server";
import { SetPasswordForm } from "@/features/auth/set-password-form";
import type { AppLocale } from "@/i18n/routing";

export async function generateMetadata({ params }: { params: Promise<{ locale: AppLocale }> }): Promise<Metadata> {
  const { locale } = await params;
  const t = await getTranslations({ locale, namespace: "meta" });
  // The token is a secret: never leak it through the Referer header.
  return { title: t("invitationTitle"), referrer: "no-referrer" };
}

export default async function InvitationPage({ params }: { params: Promise<{ locale: AppLocale; token: string }> }) {
  const { locale, token } = await params;
  setRequestLocale(locale);
  return <SetPasswordForm token={decodeURIComponent(token)} mode="invitation" />;
}
