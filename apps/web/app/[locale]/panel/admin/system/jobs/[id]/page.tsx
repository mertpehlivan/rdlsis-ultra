import { getTranslations } from "next-intl/server";
import { SystemFrame } from "@/features/system/frame";
import { SystemJobDetail } from "@/features/system/job-detail";
import type { AppLocale } from "@/i18n/routing";
import { adminMetadata, adminPage } from "@/lib/admin-page";
import { PERMISSION } from "@/lib/permissions";

export const generateMetadata = adminMetadata("system.job");

export default async function Page({ params }: { params: Promise<{ locale: AppLocale; id: string }> }) {
  const { me, allowed } = await adminPage(params, PERMISSION.ops);
  const { id } = await params;
  const t = await getTranslations("system.job");
  return (
    <SystemFrame title={t("title")} allowed={allowed} mfaVerified={me.mfaVerified}>
      <SystemJobDetail id={id} />
    </SystemFrame>
  );
}
