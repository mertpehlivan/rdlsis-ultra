import { getTranslations } from "next-intl/server";
import { NoAccess } from "@/components/layout/no-access";
import { PageHeader } from "@/components/ui/page-header";
import { UnitsAdmin } from "@/features/org/units-admin";
import type { AppLocale } from "@/i18n/routing";
import { adminMetadata, adminPage, requiredContentLocales } from "@/lib/admin-page";
import { PERMISSION } from "@/lib/permissions";

export const generateMetadata = adminMetadata("org");

export default async function UnitsPage({ params }: { params: Promise<{ locale: AppLocale }> }) {
  const { allowed } = await adminPage(params, PERMISSION.units);
  const [t, required] = await Promise.all([getTranslations("org"), requiredContentLocales()]);
  return (
    <>
      <PageHeader title={t("title")} description={t("description")} />
      {allowed ? <UnitsAdmin requiredLocales={required} /> : <NoAccess />}
    </>
  );
}
