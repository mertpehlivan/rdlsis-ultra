import { getTranslations } from "next-intl/server";
import { NoAccess } from "@/components/layout/no-access";
import { PageHeader } from "@/components/ui/page-header";
import { RolesAdmin } from "@/features/roles/roles-admin";
import { routing, type AppLocale } from "@/i18n/routing";
import { adminMetadata, adminPage } from "@/lib/admin-page";
import { getPublicConfig } from "@/lib/api/public-config";
import { LOCALE_CODES } from "@/lib/api/types";
import { PERMISSION } from "@/lib/permissions";

export const generateMetadata = adminMetadata("roles");

export default async function RolesPage({ params }: { params: Promise<{ locale: AppLocale }> }) {
  const { allowed } = await adminPage(params, PERMISSION.roles);
  const [t, config] = await Promise.all([getTranslations("roles"), getPublicConfig()]);
  const configured: readonly string[] = config?.institution?.requiredLocales ?? [routing.defaultLocale];
  const required = LOCALE_CODES.filter((l) => configured.includes(l));
  return (
    <>
      <PageHeader title={t("title")} description={t("description")} />
      {allowed ? <RolesAdmin requiredLocales={required} /> : <NoAccess />}
    </>
  );
}
