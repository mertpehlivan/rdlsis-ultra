import type { Metadata } from "next";
import { NextIntlClientProvider } from "next-intl";
import { getMessages, getTranslations, setRequestLocale } from "next-intl/server";
import { PageHeader } from "@/components/ui/page-header";
import { MfaSetup } from "@/features/account/mfa-setup";
import { BASE_CLIENT_NAMESPACES, pickMessages, type Messages } from "@/i18n/messages";
import type { AppLocale } from "@/i18n/routing";
import { requireUser } from "@/lib/auth";

type Params = Promise<{ locale: AppLocale; token: string }>;

export async function generateMetadata({ params }: { params: Params }): Promise<Metadata> {
  const { locale } = await params;
  const t = await getTranslations({ locale, namespace: "security" });
  return { title: t("linkTitle"), referrer: "no-referrer" };
}

/**
 * Target of the e-mailed MFA enrolment link (POST /auth/mfa/enrolment-token → /{locale}/panel/security/mfa/{token}).
 * The token is only prefilled; the server checks it, together with the password, when the setup starts.
 */
export default async function MfaEnrolmentLinkPage({ params }: { params: Params }) {
  const { locale, token } = await params;
  setRequestLocale(locale);
  const me = await requireUser(locale);
  const [t, messages] = await Promise.all([getTranslations("security"), getMessages() as Promise<Messages>]);
  const linkToken = /^[A-Za-z0-9_-]{16,256}$/.test(token) ? token : null;
  return (
    <>
      <PageHeader title={t("linkTitle")} description={t("linkDescription")} />
      <NextIntlClientProvider messages={pickMessages(messages, [...BASE_CLIENT_NAMESPACES, "security"])}>
        <MfaSetup enabled={me.mfaEnabled} tokenRequired={me.mfaTokenRequired ?? me.mfaSetupRequired} linkToken={linkToken} />
      </NextIntlClientProvider>
    </>
  );
}
