import { getTranslations } from "next-intl/server";
import { NoAccess } from "@/components/layout/no-access";
import { PageHeader } from "@/components/ui/page-header";
import { SupportDesk } from "@/features/support/desk";
import type { AppLocale } from "@/i18n/routing";
import { adminMetadata, adminPage } from "@/lib/admin-page";
import { PERMISSION } from "@/lib/permissions";

export const generateMetadata = adminMetadata("supportDesk");

export default async function SupportDeskPage({ params }: { params: Promise<{ locale: AppLocale }> }) {
  const { me, allowed } = await adminPage(params, PERMISSION.support);
  const t = await getTranslations("supportDesk");
  return (
    <>
      <PageHeader title={t("title")} description={t("description")} />
      {allowed ? <SupportDesk currentUserId={me.id} /> : <NoAccess />}
    </>
  );
}
