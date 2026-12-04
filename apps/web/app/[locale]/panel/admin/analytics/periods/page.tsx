import type { Metadata } from "next";
import { getTranslations } from "next-intl/server";
import { NoAccess } from "@/components/layout/no-access";
import { PageHeader } from "@/components/ui/page-header";
import { PeriodsAdmin } from "@/features/stats/admin";
import type { AppLocale } from "@/i18n/routing";
import { adminPage, requiredContentLocales } from "@/lib/admin-page";
import { PERMISSION } from "@/lib/permissions";

export async function generateMetadata({ params }: { params: Promise<{ locale: AppLocale }> }): Promise<Metadata> {
  const { locale } = await params;
  const t = await getTranslations({ locale, namespace: "stats.admin" });
  return { title: t("periodsTitle") };
}

/** Frozen statistics periods (privileged: stats.period.freeze in an MFA-verified session). */
export default async function PeriodsPage({ params }: { params: Promise<{ locale: AppLocale }> }) {
  const { allowed } = await adminPage(params, PERMISSION.statsFreeze);
  const [t, required] = await Promise.all([getTranslations("stats.admin"), requiredContentLocales()]);
  return (
    <>
      <PageHeader title={t("periodsTitle")} description={t("periodsDescription")} />
      {allowed ? <PeriodsAdmin requiredLocales={required} /> : <NoAccess />}
    </>
  );
}
