import { getTranslations } from "next-intl/server";
import { NoAccess } from "@/components/layout/no-access";
import { PageHeader } from "@/components/ui/page-header";
import { FormsAdmin } from "@/features/forms/forms-admin";
import type { AppLocale } from "@/i18n/routing";
import { adminMetadata, adminPage, institutionRegion, requiredContentLocales } from "@/lib/admin-page";
import { PERMISSION } from "@/lib/permissions";

export const generateMetadata = adminMetadata("forms");

export default async function FormsPage({ params }: { params: Promise<{ locale: AppLocale }> }) {
  const { allowed } = await adminPage(params, PERMISSION.forms);
  const [t, required, region] = await Promise.all([getTranslations("forms"), requiredContentLocales(), institutionRegion()]);
  return (
    <>
      <PageHeader title={t("title")} description={t("description")} />
      {allowed ? <FormsAdmin requiredLocales={required} region={region} /> : <NoAccess />}
    </>
  );
}
