import type { Metadata } from "next";
import { NextIntlClientProvider } from "next-intl";
import { getMessages, getTranslations, setRequestLocale } from "next-intl/server";
import type { ReactNode } from "react";
import { MfaBanner } from "@/components/layout/mfa-banner";
import { PanelShell } from "@/components/layout/panel-shell";
import { BASE_CLIENT_NAMESPACES, pickMessages, type Messages } from "@/i18n/messages";
import type { AppLocale } from "@/i18n/routing";
import { getPublicConfig } from "@/lib/api/public-config";
import { enforceMfaSetup, requireUser } from "@/lib/auth";
import { resolveText } from "@/lib/localized";
import { navFor } from "@/lib/permissions";

export const dynamic = "force-dynamic";

export async function generateMetadata({ params }: { params: Promise<{ locale: AppLocale }> }): Promise<Metadata> {
  const { locale } = await params;
  const t = await getTranslations({ locale, namespace: "meta" });
  return { title: { default: t("panelTitle"), template: `%s · ${t("panelTitle")}` }, robots: { index: false, follow: false } };
}

export default async function PanelLayout({
  children,
  params,
}: {
  children: ReactNode;
  params: Promise<{ locale: string }>;
}) {
  const { locale } = (await params) as { locale: AppLocale };
  setRequestLocale(locale);
  const me = await requireUser(locale);
  await enforceMfaSetup(me, locale);
  const [config, messages, tc] = await Promise.all([
    getPublicConfig(),
    getMessages() as Promise<Messages>,
    getTranslations("common"),
  ]);
  const inst = config?.institution;
  const name = inst ? resolveText(inst.name, locale, inst.fallbackChain) : tc("appName");

  return (
    <NextIntlClientProvider messages={pickMessages(messages, [...BASE_CLIENT_NAMESPACES, "panel", "notifications"])}>
      <PanelShell
        nav={navFor(me)}
        user={{ displayName: me.displayName, email: me.email, personId: me.personId }}
        brand={{
          name,
          tagline: tc("systemName"),
          monogram: (inst?.shortName || name).trim().slice(0, 2).toLocaleUpperCase(),
          logoUrl: inst?.logoUrl ?? null,
        }}
        banner={me.mfaSetupRequired ? <MfaBanner policy={me.mfaTokenRequired === false} /> : null}
      >
        {children}
      </PanelShell>
    </NextIntlClientProvider>
  );
}
