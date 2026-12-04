import { ArrowLeft } from "lucide-react";
import { getTranslations } from "next-intl/server";
import { NoAccess } from "@/components/layout/no-access";
import { Button } from "@/components/ui/button";
import { Callout } from "@/components/ui/callout";
import { PageHeader } from "@/components/ui/page-header";
import { CampaignDetail } from "@/features/campaigns/campaign-detail";
import { Link } from "@/i18n/navigation";
import type { AppLocale } from "@/i18n/routing";
import { adminMetadata, adminPage, requiredContentLocales } from "@/lib/admin-page";
import { PERMISSION } from "@/lib/permissions";

export const generateMetadata = adminMetadata("campaigns");

export default async function CampaignPage({ params }: { params: Promise<{ locale: AppLocale; id: string }> }) {
  const { id } = await params;
  const { me, allowed } = await adminPage(params, PERMISSION.communication);
  const [t, required] = await Promise.all([getTranslations("campaigns"), requiredContentLocales()]);
  return (
    <>
      <PageHeader
        eyebrow={t("title")}
        title={t("detailTitle")}
        actions={
          <Button asChild variant="ghost" size="sm">
            <Link href="/panel/admin/communication">
              <ArrowLeft aria-hidden="true" className="rtl:rotate-180" />
              {t("backToList")}
            </Link>
          </Button>
        }
      />
      {!allowed ? (
        <NoAccess />
      ) : !me.mfaVerified ? (
        <Callout variant="warning" title={t("mfaRequiredTitle")}>
          {t("mfaRequiredBody")}
        </Callout>
      ) : (
        <CampaignDetail campaignId={id} requiredLocales={required} ownEmail={me.email} />
      )}
    </>
  );
}
