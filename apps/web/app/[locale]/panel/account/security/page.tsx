import type { Metadata } from "next";
import { NextIntlClientProvider } from "next-intl";
import { getMessages, getTranslations, setRequestLocale } from "next-intl/server";
import { Callout } from "@/components/ui/callout";
import { PageHeader } from "@/components/ui/page-header";
import { MfaSetup } from "@/features/account/mfa-setup";
import { BASE_CLIENT_NAMESPACES, pickMessages, type Messages } from "@/i18n/messages";
import type { AppLocale } from "@/i18n/routing";
import { requireUser } from "@/lib/auth";

export async function generateMetadata({ params }: { params: Promise<{ locale: AppLocale }> }): Promise<Metadata> {
  const { locale } = await params;
  const t = await getTranslations({ locale, namespace: "security" });
  return { title: t("title") };
}

export default async function SecurityPage({
  params,
  searchParams,
}: {
  params: Promise<{ locale: AppLocale }>;
  searchParams: Promise<{ required?: string }>;
}) {
  const { locale } = await params;
  setRequestLocale(locale);
  const me = await requireUser(locale);
  const { required } = await searchParams;
  const [t, messages] = await Promise.all([getTranslations("security"), getMessages() as Promise<Messages>]);

  return (
    <>
      <PageHeader title={t("title")} description={t("description")} />
      {me.mfaSetupRequired && required ? (
        <Callout variant="warning">{me.mfaTokenRequired === false ? t("requiredNoticePolicy") : t("requiredNotice")}</Callout>
      ) : null}
      <NextIntlClientProvider messages={pickMessages(messages, [...BASE_CLIENT_NAMESPACES, "security"])}>
        <MfaSetup enabled={me.mfaEnabled} tokenRequired={me.mfaTokenRequired ?? me.mfaSetupRequired} />
      </NextIntlClientProvider>
    </>
  );
}
