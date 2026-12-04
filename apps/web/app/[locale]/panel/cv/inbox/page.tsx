import type { Metadata } from "next";
import { NextIntlClientProvider } from "next-intl";
import { getMessages, getTranslations, setRequestLocale } from "next-intl/server";
import { PageHeader } from "@/components/ui/page-header";
import { PublicationInbox } from "@/features/cv/publication-inbox";
import { BASE_CLIENT_NAMESPACES, pickMessages, RESEARCH_NAMESPACES, type Messages } from "@/i18n/messages";
import type { AppLocale } from "@/i18n/routing";
import { requireUser } from "@/lib/auth";
import { hasPermission, PERMISSION } from "@/lib/permissions";

export async function generateMetadata({ params }: { params: Promise<{ locale: AppLocale }> }): Promise<Metadata> {
  const { locale } = await params;
  const t = await getTranslations({ locale, namespace: "inbox" });
  return { title: t("title") };
}

export default async function InboxPage({ params }: { params: Promise<{ locale: AppLocale }> }) {
  const { locale } = await params;
  setRequestLocale(locale);
  const me = await requireUser(locale);
  const [t, messages] = await Promise.all([getTranslations("inbox"), getMessages() as Promise<Messages>]);
  const identifiersHref = me.personId && hasPermission(me, PERMISSION.people) ? `/panel/admin/people/${me.personId}` : null;
  return (
    <>
      <PageHeader title={t("title")} description={t("description")} />
      <NextIntlClientProvider messages={pickMessages(messages, [...BASE_CLIENT_NAMESPACES, ...RESEARCH_NAMESPACES])}>
        <PublicationInbox personId={me.personId} personName={me.displayName} cvHref="/panel/cv" identifiersHref={identifiersHref} />
      </NextIntlClientProvider>
    </>
  );
}
