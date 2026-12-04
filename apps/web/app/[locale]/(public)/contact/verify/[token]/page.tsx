import type { Metadata } from "next";
import { NextIntlClientProvider } from "next-intl";
import { getMessages, getTranslations, setRequestLocale } from "next-intl/server";
import { Container } from "@/components/public/section";
import { ContactVerify } from "@/features/support/contact-verify";
import { BASE_CLIENT_NAMESPACES, pickMessages, type Messages } from "@/i18n/messages";
import type { AppLocale } from "@/i18n/routing";

type Params = Promise<{ locale: AppLocale; token: string }>;

export async function generateMetadata({ params }: { params: Params }): Promise<Metadata> {
  const { locale } = await params;
  const t = await getTranslations({ locale, namespace: "contact" });
  return { title: t("verifyTitle"), robots: { index: false, follow: false } };
}

/** Target of the verification link e-mailed after a contact-form submission (/{locale}/contact/verify/{token}). */
export default async function ContactVerifyPage({ params }: { params: Params }) {
  const { locale, token } = await params;
  setRequestLocale(locale);
  const [t, messages] = await Promise.all([getTranslations("contact"), getMessages() as Promise<Messages>]);
  return (
    <Container className="flex max-w-2xl flex-col gap-6 py-12">
      <header className="flex flex-col gap-2">
        <h1 className="font-serif text-2xl font-semibold sm:text-3xl">{t("verifyTitle")}</h1>
      </header>
      <NextIntlClientProvider messages={pickMessages(messages, [...BASE_CLIENT_NAMESPACES, "contact"])}>
        <ContactVerify token={token} />
      </NextIntlClientProvider>
    </Container>
  );
}
