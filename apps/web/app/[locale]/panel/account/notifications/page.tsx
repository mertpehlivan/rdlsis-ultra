import type { Metadata } from "next";
import { getTranslations, setRequestLocale } from "next-intl/server";
import { PageHeader } from "@/components/ui/page-header";
import { EmailPreferencesCard, NotificationPreferencesCard } from "@/features/notifications/preferences";
import type { AppLocale } from "@/i18n/routing";
import { requireUser } from "@/lib/auth";

export async function generateMetadata({ params }: { params: Promise<{ locale: AppLocale }> }): Promise<Metadata> {
  const { locale } = await params;
  const t = await getTranslations({ locale, namespace: "notifications.prefs" });
  return { title: t("pageTitle") };
}

export default async function NotificationPreferencesPage({ params }: { params: Promise<{ locale: AppLocale }> }) {
  const { locale } = await params;
  setRequestLocale(locale);
  await requireUser(locale);
  const t = await getTranslations("notifications.prefs");
  return (
    <>
      <PageHeader title={t("pageTitle")} description={t("pageDescription")} />
      <NotificationPreferencesCard />
      <EmailPreferencesCard />
    </>
  );
}
