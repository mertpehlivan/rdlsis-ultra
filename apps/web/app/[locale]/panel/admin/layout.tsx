import { NextIntlClientProvider } from "next-intl";
import { getMessages, setRequestLocale } from "next-intl/server";
import type { ReactNode } from "react";
import { BASE_CLIENT_NAMESPACES, pickMessages, RESEARCH_NAMESPACES, type Messages } from "@/i18n/messages";
import type { AppLocale } from "@/i18n/routing";
import { requireAdmin } from "@/lib/auth";

/** Administration requires MFA to be set up first (server reports mfaSetupRequired). */
export default async function AdminLayout({
  children,
  params,
}: {
  children: ReactNode;
  params: Promise<{ locale: string }>;
}) {
  const { locale } = (await params) as { locale: AppLocale };
  setRequestLocale(locale);
  await requireAdmin(locale);
  const messages = (await getMessages()) as Messages;
  return (
    <NextIntlClientProvider
      messages={pickMessages(messages, [
        ...BASE_CLIENT_NAMESPACES,
        "institution",
        "institutionForm",
        "users",
        "assignments",
        "roles",
        "permissionAreas",
        "permissions",
        "audit",
        ...RESEARCH_NAMESPACES,
        "org",
        "people",
        "reference",
        "forms",
        "formBuilder",
        "fieldTypes",
        "maw",
        "publicsite",
        "stats",
        "exchangeRates",
        "support",
        "supportDesk",
        "campaigns",
        "backups",
        "system",
      ])}
    >
      {children}
    </NextIntlClientProvider>
  );
}
