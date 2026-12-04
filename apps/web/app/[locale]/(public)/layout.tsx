import { getTranslations, setRequestLocale } from "next-intl/server";
import type { ReactNode } from "react";
import { SiteFooter } from "@/components/layout/site-footer";
import { SiteHeader } from "@/components/layout/site-header";
import { SkipLink } from "@/components/layout/skip-link";
import { redirect } from "@/i18n/navigation";
import type { AppLocale } from "@/i18n/routing";
import { getPublicConfig } from "@/lib/api/public-config";
import { resolveText } from "@/lib/localized";
import { optional, publicApi } from "@/lib/public/api";

export default async function PublicLayout({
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
  const t = await getTranslations("common");
  const inst = config?.institution ?? null;
  const name = inst ? resolveText(inst.name, locale, inst.fallbackChain) : t("appName");
  const cmsPages = (await optional(() => publicApi.pages("PAGE"))) ?? [];
  const footerPages = cmsPages
    .map((p) => ({ href: `/pages/${p.slug}`, title: resolveText(p.title, locale, inst?.fallbackChain) }))
    .filter((p) => p.title);

  return (
    <div className="flex min-h-dvh flex-col">
      <SkipLink />
      <SiteHeader institutionName={name} shortName={inst?.shortName} logoUrl={inst?.logoUrl} />
      <main id="main" tabIndex={-1} className="flex-1 outline-none">
        {children}
      </main>
      <SiteFooter institutionName={name} contactEmail={inst?.contactEmail} rorId={inst?.rorId} pages={footerPages} />
    </div>
  );
}
