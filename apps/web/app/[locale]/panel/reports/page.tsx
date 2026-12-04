import type { Metadata } from "next";
import { NextIntlClientProvider } from "next-intl";
import { getMessages, getTranslations, setRequestLocale } from "next-intl/server";
import { NoAccess } from "@/components/layout/no-access";
import { PageHeader } from "@/components/ui/page-header";
import { ReportCentre } from "@/features/reports/report-centre";
import { BASE_CLIENT_NAMESPACES, pickMessages, type Messages } from "@/i18n/messages";
import type { AppLocale } from "@/i18n/routing";
import { requireUser } from "@/lib/auth";
import { hasPermission, PERMISSION, scopeUnitsOf } from "@/lib/permissions";

export async function generateMetadata({ params }: { params: Promise<{ locale: AppLocale }> }): Promise<Metadata> {
  const { locale } = await params;
  const t = await getTranslations({ locale, namespace: "reports" });
  return { title: t("title") };
}

/**
 * Report centre. Visible with reports.run (unit, output and official reports) or with a person link
 * (the own academic CV); the server decides per report and per part what the session may produce.
 * Notification and e-mail links of finished background reports point here with `?job=<id>`.
 */
export default async function ReportsPage({ params }: { params: Promise<{ locale: AppLocale }> }) {
  const { locale } = await params;
  setRequestLocale(locale);
  const me = await requireUser(locale);
  const [t, messages] = await Promise.all([getTranslations("reports"), getMessages() as Promise<Messages>]);
  const allowed = hasPermission(me, PERMISSION.reports) || !!me.personId;
  return (
    <>
      <PageHeader title={t("title")} description={t("description")} />
      {allowed ? (
        <NextIntlClientProvider messages={pickMessages(messages, [...BASE_CLIENT_NAMESPACES, "reports", "stats", "org"])}>
          <ReportCentre
            caps={{
              scopeUnits: scopeUnitsOf(me, PERMISSION.statsView),
              hasPerson: !!me.personId,
              statsView: hasPermission(me, PERMISSION.statsView),
              email: me.email,
            }}
          />
        </NextIntlClientProvider>
      ) : (
        <NoAccess />
      )}
    </>
  );
}
