import type { Metadata } from "next";
import { NextIntlClientProvider } from "next-intl";
import { getMessages, getTranslations, setRequestLocale } from "next-intl/server";
import { PageHeader } from "@/components/ui/page-header";
import { ResearcherCv } from "@/features/cv/researcher-cv";
import { BASE_CLIENT_NAMESPACES, pickMessages, RESEARCH_NAMESPACES, type Messages } from "@/i18n/messages";
import type { AppLocale } from "@/i18n/routing";
import { requireUser } from "@/lib/auth";

export async function generateMetadata({ params }: { params: Promise<{ locale: AppLocale }> }): Promise<Metadata> {
  const { locale } = await params;
  const t = await getTranslations({ locale, namespace: "cv" });
  return { title: t("title") };
}

export default async function CvPage({ params }: { params: Promise<{ locale: AppLocale }> }) {
  const { locale } = await params;
  setRequestLocale(locale);
  const me = await requireUser(locale);
  const [t, messages] = await Promise.all([getTranslations("cv"), getMessages() as Promise<Messages>]);
  return (
    <>
      <PageHeader title={t("title")} description={t("description")} />
      <NextIntlClientProvider messages={pickMessages(messages, [...BASE_CLIENT_NAMESPACES, ...RESEARCH_NAMESPACES])}>
        <ResearcherCv
          personId={me.personId}
          personName={me.displayName}
          inboxHref="/panel/cv/inbox"
          joinRequestsHref="/panel/cv/join-requests"
          cvHref="/panel/cv"
        />
      </NextIntlClientProvider>
    </>
  );
}
