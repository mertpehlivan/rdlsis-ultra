import { getTranslations } from "next-intl/server";
import { SystemFrame } from "@/features/system/frame";
import { SystemUpdates } from "@/features/system/updates";
import type { AppLocale } from "@/i18n/routing";
import { adminMetadata, adminPage } from "@/lib/admin-page";
import { getPublicConfig } from "@/lib/api/public-config";
import { PERMISSION } from "@/lib/permissions";

export const generateMetadata = adminMetadata("system.updates");

export default async function UpdatesPage({ params }: { params: Promise<{ locale: AppLocale }> }) {
  const { me, allowed } = await adminPage(params, PERMISSION.ops);
  const [t, config] = await Promise.all([getTranslations("system.updates"), getPublicConfig()]);
  return (
    <SystemFrame title={t("title")} description={t("description")} allowed={allowed} mfaVerified={me.mfaVerified}>
      <SystemUpdates institutionShortName={config?.institution?.shortName ?? null} />
    </SystemFrame>
  );
}
