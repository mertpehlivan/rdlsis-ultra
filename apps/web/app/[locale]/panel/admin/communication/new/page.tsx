import { ArrowLeft } from "lucide-react";
import { getTranslations } from "next-intl/server";
import { NoAccess } from "@/components/layout/no-access";
import { Button } from "@/components/ui/button";
import { Callout } from "@/components/ui/callout";
import { PageHeader } from "@/components/ui/page-header";
import { NewCampaign } from "@/features/campaigns/new-campaign";
import { Link } from "@/i18n/navigation";
import type { AppLocale } from "@/i18n/routing";
import { adminMetadata, adminPage, requiredContentLocales } from "@/lib/admin-page";
import { PERMISSION } from "@/lib/permissions";

export const generateMetadata = adminMetadata("campaigns");

export default async function NewCampaignPage({ params }: { params: Promise<{ locale: AppLocale }> }) {
  const { me, allowed } = await adminPage(params, PERMISSION.communication);
  const [t, required] = await Promise.all([getTranslations("campaigns"), requiredContentLocales()]);
  return (
    <>
      <PageHeader
        eyebrow={t("title")}
        title={t("newCampaign")}
        description={t("newDescription")}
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
        <NewCampaign requiredLocales={required} />
      )}
    </>
  );
}
