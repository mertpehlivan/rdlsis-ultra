import { getTranslations } from "next-intl/server";
import { NoAccess } from "@/components/layout/no-access";
import { Callout } from "@/components/ui/callout";
import { PageHeader } from "@/components/ui/page-header";
import { CampaignsList } from "@/features/campaigns/campaigns-list";
import type { AppLocale } from "@/i18n/routing";
import { adminMetadata, adminPage } from "@/lib/admin-page";
import { PERMISSION } from "@/lib/permissions";

export const generateMetadata = adminMetadata("campaigns");

export default async function CampaignsPage({ params }: { params: Promise<{ locale: AppLocale }> }) {
  const { me, allowed } = await adminPage(params, PERMISSION.communication);
  const t = await getTranslations("campaigns");
  return (
    <>
      <PageHeader title={t("title")} description={t("description")} />
      {!allowed ? (
        <NoAccess />
      ) : !me.mfaVerified ? (
        <Callout variant="warning" title={t("mfaRequiredTitle")}>
          {t("mfaRequiredBody")}
        </Callout>
      ) : (
        <>
          <Callout variant="info">{t("privilegedNotice")}</Callout>
          <CampaignsList />
        </>
      )}
    </>
  );
}
