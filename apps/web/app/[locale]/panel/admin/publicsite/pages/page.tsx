import { getTranslations } from "next-intl/server";
import { NoAccess } from "@/components/layout/no-access";
import { PageHeader } from "@/components/ui/page-header";
import { CmsAdmin } from "@/features/publicsite/cms-admin";
import type { AppLocale } from "@/i18n/routing";
import { adminMetadata, adminPage } from "@/lib/admin-page";
import { PERMISSION } from "@/lib/permissions";

export const generateMetadata = adminMetadata("publicsite");

export default async function CmsPagesPage({ params }: { params: Promise<{ locale: AppLocale }> }) {
  const { allowed } = await adminPage(params, PERMISSION.publicsite);
  const t = await getTranslations("publicsite");
  return (
    <>
      <PageHeader title={t("title")} description={t("description")} />
      {allowed ? <CmsAdmin /> : <NoAccess />}
    </>
  );
}
