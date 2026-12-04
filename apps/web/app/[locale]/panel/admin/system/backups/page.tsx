import { getTranslations } from "next-intl/server";
import { SystemBackups } from "@/features/system/backups";
import { SystemFrame } from "@/features/system/frame";
import type { AppLocale } from "@/i18n/routing";
import { adminMetadata, adminPage } from "@/lib/admin-page";
import { getPublicConfig } from "@/lib/api/public-config";
import { PERMISSION } from "@/lib/permissions";

export const generateMetadata = adminMetadata("backups");

export default async function BackupsPage({ params }: { params: Promise<{ locale: AppLocale }> }) {
  const { me, allowed } = await adminPage(params, PERMISSION.ops);
  const [t, config] = await Promise.all([getTranslations("backups"), getPublicConfig()]);
  return (
    <SystemFrame title={t("title")} description={t("description")} allowed={allowed} mfaVerified={me.mfaVerified}>
      <SystemBackups institutionShortName={config?.institution?.shortName ?? null} />
    </SystemFrame>
  );
}
