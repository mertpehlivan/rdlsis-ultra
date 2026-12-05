import { getTranslations } from "next-intl/server";
import { SystemConfig } from "@/features/system/config";
import { SystemFrame } from "@/features/system/frame";
import type { AppLocale } from "@/i18n/routing";
import { adminMetadata, adminPage } from "@/lib/admin-page";
import { PERMISSION } from "@/lib/permissions";

export const generateMetadata = adminMetadata("system.config");

export default async function ConfigPage({ params }: { params: Promise<{ locale: AppLocale }> }) {
  const { me, allowed } = await adminPage(params, PERMISSION.ops);
  const t = await getTranslations("system.config");
  return (
    <SystemFrame title={t("title")} description={t("description")} allowed={allowed} mfaVerified={me.mfaVerified}>
      <SystemConfig />
    </SystemFrame>
  );
}
