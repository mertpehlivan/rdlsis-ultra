import type { Metadata } from "next";
import { NextIntlClientProvider } from "next-intl";
import { getMessages, getTranslations, setRequestLocale } from "next-intl/server";
import { Callout } from "@/components/ui/callout";
import { PageHeader } from "@/components/ui/page-header";
import { JoinRequests } from "@/features/cv/join-requests";
import { BASE_CLIENT_NAMESPACES, pickMessages, RESEARCH_NAMESPACES, type Messages } from "@/i18n/messages";
import type { AppLocale } from "@/i18n/routing";
import { requireUser } from "@/lib/auth";

export async function generateMetadata({ params }: { params: Promise<{ locale: AppLocale }> }): Promise<Metadata> {
  const { locale } = await params;
  const t = await getTranslations({ locale, namespace: "joinRequests" });
  return { title: t("title") };
}

/** Requests to join shared publications and records (JOIN_REQUEST notifications link here). */
export default async function JoinRequestsPage({ params }: { params: Promise<{ locale: AppLocale }> }) {
  const { locale } = await params;
  setRequestLocale(locale);
  const me = await requireUser(locale);
  const [t, tc, messages] = await Promise.all([
    getTranslations("joinRequests"),
    getTranslations("cv"),
    getMessages() as Promise<Messages>,
  ]);
  return (
    <>
      <PageHeader title={t("title")} description={t("description")} />
      {me.personId ? (
        <NextIntlClientProvider messages={pickMessages(messages, [...BASE_CLIENT_NAMESPACES, ...RESEARCH_NAMESPACES, "joinRequests"])}>
          <JoinRequests personId={me.personId} />
        </NextIntlClientProvider>
      ) : (
        <Callout variant="warning" title={tc("noPersonTitle")}>
          {tc("noPersonBody")}
        </Callout>
      )}
    </>
  );
}
