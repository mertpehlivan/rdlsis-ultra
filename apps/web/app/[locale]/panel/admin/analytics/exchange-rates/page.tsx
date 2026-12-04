import type { Metadata } from "next";
import { getTranslations } from "next-intl/server";
import { NoAccess } from "@/components/layout/no-access";
import { PageHeader } from "@/components/ui/page-header";
import { ExchangeRatesAdmin } from "@/features/stats/exchange-rates";
import type { AppLocale } from "@/i18n/routing";
import { adminPage } from "@/lib/admin-page";
import { PERMISSION } from "@/lib/permissions";

export async function generateMetadata({ params }: { params: Promise<{ locale: AppLocale }> }): Promise<Metadata> {
  const { locale } = await params;
  const t = await getTranslations({ locale, namespace: "exchangeRates" });
  return { title: t("title") };
}

/** Exchange-rate table for base-currency equivalents (platform.settings.manage in an MFA-verified session). */
export default async function ExchangeRatesPage({ params }: { params: Promise<{ locale: AppLocale }> }) {
  const { allowed } = await adminPage(params, PERMISSION.settings);
  const t = await getTranslations("exchangeRates");
  return (
    <>
      <PageHeader title={t("title")} description={t("description")} />
      {allowed ? <ExchangeRatesAdmin /> : <NoAccess />}
    </>
  );
}
