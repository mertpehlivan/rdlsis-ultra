import { getTranslations } from "next-intl/server";
import { NoAccess } from "@/components/layout/no-access";
import { PageHeader } from "@/components/ui/page-header";
import { MawAdmin } from "@/features/maw/maw-admin";
import type { AppLocale } from "@/i18n/routing";
import { adminMetadata, adminPage } from "@/lib/admin-page";
import { PERMISSION } from "@/lib/permissions";

export const generateMetadata = adminMetadata("maw");

export default async function MawPage({ params }: { params: Promise<{ locale: AppLocale }> }) {
  const { allowed } = await adminPage(params, PERMISSION.ingestion);
  const t = await getTranslations("maw");
  return (
    <>
      <PageHeader title={t("title")} description={t("description")} />
      {allowed ? <MawAdmin /> : <NoAccess />}
    </>
  );
}
