import type { Metadata } from "next";
import { NextIntlClientProvider } from "next-intl";
import { getMessages, setRequestLocale } from "next-intl/server";
import type { ReactNode } from "react";
import { MinimalShell } from "@/components/layout/minimal-shell";
import { redirect } from "@/i18n/navigation";
import { BASE_CLIENT_NAMESPACES, pickMessages, type Messages } from "@/i18n/messages";
import type { AppLocale } from "@/i18n/routing";
import { getPublicConfig } from "@/lib/api/public-config";

export const metadata: Metadata = { robots: { index: false, follow: false } };

// Served under the strict, nonce-based CSP (lib/csp.ts), which needs a per-request render.
export const dynamic = "force-dynamic";

export default async function AuthLayout({
  children,
  params,
}: {
  children: ReactNode;
  params: Promise<{ locale: string }>;
}) {
  const { locale } = (await params) as { locale: AppLocale };
  setRequestLocale(locale);
  const config = await getPublicConfig();
  if (config && !config.setupCompleted) {
    redirect({ href: "/setup", locale });
  }
  const messages = (await getMessages()) as Messages;
  return (
    <MinimalShell>
      <div className="flex flex-1 items-start justify-center px-4 py-12 sm:items-center sm:py-16">
        <div className="w-full max-w-md">
          <NextIntlClientProvider messages={pickMessages(messages, [...BASE_CLIENT_NAMESPACES, "auth"])}>
            {children}
          </NextIntlClientProvider>
        </div>
      </div>
    </MinimalShell>
  );
}
