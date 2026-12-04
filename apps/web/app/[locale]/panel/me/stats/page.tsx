import type { Metadata } from "next";
import { getTranslations } from "next-intl/server";
import { Callout } from "@/components/ui/callout";
import { PageHeader } from "@/components/ui/page-header";
import { MyStatsView } from "@/features/stats/my-stats";
import type { AppLocale } from "@/i18n/routing";
import { requireUser } from "@/lib/auth";

export async function generateMetadata({ params }: { params: Promise<{ locale: AppLocale }> }): Promise<Metadata> {
  const { locale } = await params;
  const t = await getTranslations({ locale, namespace: "stats.mine" });
  return { title: t("title") };
}

/** "İstatistiklerim": the signed-in researcher's own statistics (level K). */
export default async function MyStatsPage({ params }: { params: Promise<{ locale: AppLocale }> }) {
  const { locale } = await params;
  const me = await requireUser(locale);
  const t = await getTranslations("stats.mine");
  return (
    <>
      <PageHeader title={t("title")} description={t("description")} />
      {me.personId ? <MyStatsView /> : <Callout variant="info">{t("noPerson")}</Callout>}
    </>
  );
}
