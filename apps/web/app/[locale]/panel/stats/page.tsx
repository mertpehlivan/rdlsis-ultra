import type { Metadata } from "next";
import { getTranslations } from "next-intl/server";
import { NoAccess } from "@/components/layout/no-access";
import { PageHeader } from "@/components/ui/page-header";
import { StatsHome } from "@/features/stats/dashboard-view";
import type { AppLocale } from "@/i18n/routing";
import { requireUser } from "@/lib/auth";
import { hasPermission, PERMISSION } from "@/lib/permissions";

export async function generateMetadata({ params }: { params: Promise<{ locale: AppLocale }> }): Promise<Metadata> {
  const { locale } = await params;
  const t = await getTranslations({ locale, namespace: "stats" });
  return { title: t("title") };
}

export default async function StatsPage({ params }: { params: Promise<{ locale: AppLocale }> }) {
  const { locale } = await params;
  const me = await requireUser(locale);
  const t = await getTranslations("stats");
  return (
    <>
      <PageHeader title={t("title")} description={t("description")} />
      {hasPermission(me, PERMISSION.statsView) ? <StatsHome /> : <NoAccess />}
    </>
  );
}
