import { getTranslations } from "next-intl/server";
import { SystemCertificates } from "@/features/system/certificates";
import { SystemFrame } from "@/features/system/frame";
import type { AppLocale } from "@/i18n/routing";
import { adminMetadata, adminPage } from "@/lib/admin-page";
import { PERMISSION } from "@/lib/permissions";

export const generateMetadata = adminMetadata("system.certificates");

export default async function CertificatesPage({ params }: { params: Promise<{ locale: AppLocale }> }) {
  const { me, allowed } = await adminPage(params, PERMISSION.ops);
  const t = await getTranslations("system.certificates");
  return (
    <SystemFrame title={t("title")} description={t("description")} allowed={allowed} mfaVerified={me.mfaVerified}>
      <SystemCertificates />
    </SystemFrame>
  );
}
