import type { Metadata } from "next";
import { NextIntlClientProvider } from "next-intl";
import { getMessages, getTranslations, setRequestLocale } from "next-intl/server";
import { MinimalShell } from "@/components/layout/minimal-shell";
import { PageHeader } from "@/components/ui/page-header";
import { SetupWizard } from "@/features/setup/setup-wizard";
import { redirect } from "@/i18n/navigation";
import { BASE_CLIENT_NAMESPACES, pickMessages, type Messages } from "@/i18n/messages";
import type { AppLocale } from "@/i18n/routing";
import { getPublicConfig } from "@/lib/api/public-config";

export const dynamic = "force-dynamic";

export async function generateMetadata({ params }: { params: Promise<{ locale: AppLocale }> }): Promise<Metadata> {
  const { locale } = await params;
  const t = await getTranslations({ locale, namespace: "meta" });
  return { title: t("setupTitle"), robots: { index: false, follow: false } };
}

export default async function SetupPage({ params }: { params: Promise<{ locale: AppLocale }> }) {
  const { locale } = await params;
  setRequestLocale(locale);
  const config = await getPublicConfig();
  if (config?.setupCompleted) {
    redirect({ href: "/", locale });
  }
  const [t, messages] = await Promise.all([getTranslations("setup"), getMessages()]);
  return (
    <MinimalShell wide>
      <div className="mx-auto flex w-full max-w-6xl flex-col gap-8 px-4 py-10 sm:px-6">
        <PageHeader title={t("title")} description={t("intro")} />
        <NextIntlClientProvider
          messages={pickMessages(messages as Messages, [
            ...BASE_CLIENT_NAMESPACES,
            "setup",
            "institutionForm",
            "adminAccount",
            // Domain & TLS fields, render preview, config.apply progress, offsite and test labels (O3).
            "system",
          ])}
        >
          <SetupWizard />
        </NextIntlClientProvider>
      </div>
    </MinimalShell>
  );
}
