import type { Metadata } from "next";
import { NextIntlClientProvider } from "next-intl";
import { getMessages, getTranslations, setRequestLocale } from "next-intl/server";
import { Container } from "@/components/public/section";
import { TrackTicket } from "@/features/support/track-ticket";
import { BASE_CLIENT_NAMESPACES, pickMessages, type Messages } from "@/i18n/messages";
import type { AppLocale } from "@/i18n/routing";

type Params = Promise<{ locale: AppLocale; token: string }>;

export async function generateMetadata({ params }: { params: Params }): Promise<Metadata> {
  const { locale } = await params;
  const t = await getTranslations({ locale, namespace: "contact" });
  return { title: t("trackTitle"), robots: { index: false, follow: false } };
}

/** Tracking page of a verified contact-form request (secret link from the e-mail, /{locale}/support/track/{token}). */
export default async function TrackPage({ params }: { params: Params }) {
  const { locale, token } = await params;
  setRequestLocale(locale);
  const [t, messages] = await Promise.all([getTranslations("contact"), getMessages() as Promise<Messages>]);
  return (
    <Container className="flex max-w-3xl flex-col gap-6 py-12">
      <header className="flex flex-col gap-2 border-b border-border pb-5">
        <h1 className="font-serif text-2xl font-semibold sm:text-3xl">{t("trackTitle")}</h1>
        <p className="text-sm leading-6 text-muted">{t("trackLead")}</p>
      </header>
      <NextIntlClientProvider messages={pickMessages(messages, [...BASE_CLIENT_NAMESPACES, "contact", "support"])}>
        <TrackTicket token={token} />
      </NextIntlClientProvider>
    </Container>
  );
}
