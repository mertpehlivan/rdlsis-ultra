import { getTranslations } from "next-intl/server";
import { NoAccess } from "@/components/layout/no-access";
import { PageHeader } from "@/components/ui/page-header";
import { InstitutionLogoCard } from "@/features/institution/institution-logo-card";
import { InstitutionSettingsForm } from "@/features/institution/institution-settings-form";
import type { AppLocale } from "@/i18n/routing";
import { adminMetadata, adminPage } from "@/lib/admin-page";
import { PERMISSION } from "@/lib/permissions";

export const generateMetadata = adminMetadata("institution");

export default async function InstitutionPage({ params }: { params: Promise<{ locale: AppLocale }> }) {
  const { allowed } = await adminPage(params, PERMISSION.settings);
  const t = await getTranslations("institution");
  return (
    <>
      <PageHeader title={t("title")} description={t("description")} />
      {allowed ? (
        <div className="flex flex-col gap-6">
          <InstitutionSettingsForm />
          <InstitutionLogoCard />
        </div>
      ) : (
        <NoAccess />
      )}
    </>
  );
}
