import type { Metadata } from "next";
import { NextIntlClientProvider } from "next-intl";
import { getMessages, getTranslations, setRequestLocale } from "next-intl/server";
import { PageHeader } from "@/components/ui/page-header";
import { typeCodeParam } from "@/features/cv/cv-paths";
import { ResearcherCv } from "@/features/cv/researcher-cv";
import { BASE_CLIENT_NAMESPACES, pickMessages, RESEARCH_NAMESPACES, type Messages } from "@/i18n/messages";
import type { AppLocale } from "@/i18n/routing";
import { requireUser } from "@/lib/auth";

export async function generateMetadata({ params }: { params: Promise<{ locale: AppLocale }> }): Promise<Metadata> {
  const { locale } = await params;
  const t = await getTranslations({ locale, namespace: "cv" });
  return { title: t("title") };
}

/** One record type of the own CV (opened from the sidebar tree under "My CV"). */
export default async function CvTypePage({ params }: { params: Promise<{ locale: AppLocale; code: string }> }) {
  const { locale, code: raw } = await params;
  setRequestLocale(locale);
  const code = typeCodeParam(raw);
  const me = await requireUser(locale);
  const [t, messages] = await Promise.all([getTranslations("cv"), getMessages() as Promise<Messages>]);
  return (
    <>
      {/* Without a person record the CV shows its own notice; the type header comes from the form definition. */}
      {me.personId ? null : <PageHeader title={t("title")} />}
      <NextIntlClientProvider messages={pickMessages(messages, [...BASE_CLIENT_NAMESPACES, ...RESEARCH_NAMESPACES])}>
        <ResearcherCv
          key={code}
          personId={me.personId}
          personName={me.displayName}
          inboxHref="/panel/cv/inbox"
          joinRequestsHref="/panel/cv/join-requests"
          cvHref="/panel/cv"
          typeCode={code}
        />
      </NextIntlClientProvider>
    </>
  );
}
