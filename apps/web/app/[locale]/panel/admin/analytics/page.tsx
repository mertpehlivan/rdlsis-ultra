import { getTranslations } from "next-intl/server";
import { NoAccess } from "@/components/layout/no-access";
import { PageHeader } from "@/components/ui/page-header";
import { AnalyticsAdmin } from "@/features/stats/admin";
import type { AppLocale } from "@/i18n/routing";
import { adminMetadata, adminPage, requiredContentLocales } from "@/lib/admin-page";
import { PERMISSION } from "@/lib/permissions";

export const generateMetadata = adminMetadata("stats.admin");

/** Metric presentation metadata, analytics settings, RDL Newton weights, rebuild and reconciliation. */
export default async function AnalyticsAdminPage({ params }: { params: Promise<{ locale: AppLocale }> }) {
  const { allowed } = await adminPage(params, PERMISSION.settings);
  const [t, required] = await Promise.all([getTranslations("stats.admin"), requiredContentLocales()]);
  return (
    <>
      <PageHeader title={t("title")} description={t("description")} />
      {allowed ? <AnalyticsAdmin requiredLocales={required} /> : <NoAccess />}
    </>
  );
}
