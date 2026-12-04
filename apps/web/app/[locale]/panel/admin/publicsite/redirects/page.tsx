import type { Metadata } from "next";
import { getTranslations } from "next-intl/server";
import { NoAccess } from "@/components/layout/no-access";
import { PageHeader } from "@/components/ui/page-header";
import { RedirectsAdmin } from "@/features/publicsite/redirects-admin";
import type { AppLocale } from "@/i18n/routing";
import { adminPage } from "@/lib/admin-page";
import { PERMISSION } from "@/lib/permissions";

export async function generateMetadata({ params }: { params: Promise<{ locale: AppLocale }> }): Promise<Metadata> {
  const { locale } = await params;
  const t = await getTranslations({ locale, namespace: "publicsite" });
  return { title: t("redirectsTitle") };
}

export default async function RedirectsPage({ params }: { params: Promise<{ locale: AppLocale }> }) {
  const { allowed } = await adminPage(params, PERMISSION.publicsite);
  const t = await getTranslations("publicsite");
  return (
    <>
      <PageHeader title={t("redirectsTitle")} description={t("redirectsDescription")} />
      {allowed ? <RedirectsAdmin /> : <NoAccess />}
    </>
  );
}
