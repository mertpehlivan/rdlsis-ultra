import type { Metadata, Viewport } from "next";
import { hasLocale, NextIntlClientProvider } from "next-intl";
import { getMessages, getTranslations, setRequestLocale } from "next-intl/server";
import { Inter, Merriweather } from "next/font/google";
import { notFound } from "next/navigation";
import type { CSSProperties, ReactNode } from "react";
import { Providers } from "@/components/providers";
import { ThemeScript } from "@/components/theme-script";
import { BASE_CLIENT_NAMESPACES, pickMessages, type Messages } from "@/i18n/messages";
import { routing } from "@/i18n/routing";
import { getPublicConfig } from "@/lib/api/public-config";
import { accentStyle } from "@/lib/color";
import { resolveText } from "@/lib/localized";
import { getSiteInfo } from "@/lib/public/seo";
import "../globals.css";

// latin-ext covers Turkish (ğ ı ş İ) and Azerbaijani (ə U+0259, ğ, ı, ş, ç, ö, ü).
const inter = Inter({ subsets: ["latin", "latin-ext"], variable: "--font-inter", display: "swap" });
// Headings use Merriweather, the serif of the previous system (rdl-sis), so the look carries over.
const serif = Merriweather({
  subsets: ["latin", "latin-ext"],
  variable: "--font-serif-heading",
  display: "swap",
  weight: ["400", "700", "900"],
});

/**
 * Public pages are ISR: branding comes from the runtime public config (K8), never from the build,
 * so prerendered HTML is refreshed at most a minute after a settings change (sooner via updateTag).
 */
export const revalidate = 60;

export function generateStaticParams() {
  return routing.locales.map((locale) => ({ locale }));
}

export const viewport: Viewport = {
  themeColor: [
    { media: "(prefers-color-scheme: light)", color: "#fafaf9" },
    { media: "(prefers-color-scheme: dark)", color: "#111214" },
  ],
};

export async function generateMetadata({ params }: { params: Promise<{ locale: string }> }): Promise<Metadata> {
  const { locale } = await params;
  const t = await getTranslations({ locale: hasLocale(routing.locales, locale) ? locale : "tr", namespace: "common" });
  const config = await getPublicConfig();
  const inst = config?.institution;
  const name = inst ? resolveText(inst.name, locale, inst.fallbackChain) : t("appName");
  // Canonical, hreflang and Open Graph URLs resolve against the public base URL (institution setting).
  const site = await getSiteInfo();
  return {
    title: { default: `${name} · ${t("systemName")}`, template: `%s · ${name}` },
    applicationName: t("appName"),
    metadataBase: new URL(site.baseUrl),
  };
}

export default async function LocaleLayout({
  children,
  params,
}: {
  children: ReactNode;
  params: Promise<{ locale: string }>;
}) {
  const { locale } = await params;
  if (!hasLocale(routing.locales, locale)) {
    notFound();
  }
  setRequestLocale(locale);
  const [messages, config] = await Promise.all([getMessages(), getPublicConfig()]);
  const style = accentStyle(config?.institution?.primaryColor) as CSSProperties;

  return (
    <html lang={locale} suppressHydrationWarning className={`${inter.variable} ${serif.variable}`} style={style}>
      <head>
        {/* Pre-paint theme class; allowed by hash in the strict CSP (lib/csp.ts). */}
        <ThemeScript />
      </head>
      <body className="min-h-dvh antialiased">
        <NextIntlClientProvider messages={pickMessages(messages as Messages, BASE_CLIENT_NAMESPACES)}>
          <Providers>{children}</Providers>
        </NextIntlClientProvider>
      </body>
    </html>
  );
}
