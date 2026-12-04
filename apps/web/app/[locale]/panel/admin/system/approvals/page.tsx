import { getTranslations } from "next-intl/server";
import { SystemApprovals } from "@/features/system/approvals";
import { SystemFrame } from "@/features/system/frame";
import type { AppLocale } from "@/i18n/routing";
import { adminMetadata, adminPage } from "@/lib/admin-page";
import { PERMISSION } from "@/lib/permissions";

export const generateMetadata = adminMetadata("system.approvals");

export default async function Page({ params }: { params: Promise<{ locale: AppLocale }> }) {
  const { me, allowed } = await adminPage(params, PERMISSION.ops);
  const t = await getTranslations("system.approvals");
  return (
    <SystemFrame title={t("title")} description={t("description")} allowed={allowed} mfaVerified={me.mfaVerified}>
      <SystemApprovals meId={me.id} />
    </SystemFrame>
  );
}
