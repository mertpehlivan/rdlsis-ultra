import { getTranslations } from "next-intl/server";
import { NoAccess } from "@/components/layout/no-access";
import { PageHeader } from "@/components/ui/page-header";
import { ReferenceAdmin } from "@/features/reference/reference-admin";
import type { AppLocale } from "@/i18n/routing";
import { adminMetadata, adminPage } from "@/lib/admin-page";
import { PERMISSION } from "@/lib/permissions";

export const generateMetadata = adminMetadata("reference");

export default async function ReferencePage({ params }: { params: Promise<{ locale: AppLocale }> }) {
  const { allowed } = await adminPage(params, PERMISSION.reference);
  const t = await getTranslations("reference");
  return (
    <>
      <PageHeader title={t("title")} description={t("description")} />
      {allowed ? <ReferenceAdmin /> : <NoAccess />}
    </>
  );
}
