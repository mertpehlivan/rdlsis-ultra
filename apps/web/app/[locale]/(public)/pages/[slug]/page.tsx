import type { Metadata } from "next";
import { getFormatter, getTranslations, setRequestLocale } from "next-intl/server";
import { Breadcrumbs } from "@/components/public/breadcrumbs";
import { JsonLd } from "@/components/public/json-ld";
import { Markdown, markdownToText } from "@/components/public/markdown";
import { Container } from "@/components/public/section";
import type { AppLocale } from "@/i18n/routing";
import { getPublicConfig } from "@/lib/api/public-config";
import { publicApi } from "@/lib/public/api";
import { notFoundOrRedirect } from "@/lib/public/redirects";
import { absoluteUrl, breadcrumbJsonLd, getSiteInfo, pageMetadata } from "@/lib/public/seo";
import { excerpt, languageName, localizedWithLang, toDate } from "@/lib/public/text";

export const revalidate = 300;

export function generateStaticParams() {
  return [];
}

type Params = Promise<{ locale: AppLocale; slug: string }>;

export async function generateMetadata({ params }: { params: Params }): Promise<Metadata> {
  const { locale, slug } = await params;
  const page = await publicApi.page(slug);
  if (!page) return {};
  const chain = (await getPublicConfig())?.institution?.fallbackChain;
  const title = localizedWithLang(page.title, locale, chain);
  const body = localizedWithLang(page.body, locale, chain);
  return pageMetadata({
    locale,
    path: `/pages/${page.slug}`,
    title: title?.text ?? page.slug,
    description: excerpt(markdownToText(body?.text)),
  });
}

/** CMS page (about, contact, accessibility statement…): Markdown rendered without raw HTML. */
export default async function CmsPageView({ params }: { params: Params }) {
  const { locale, slug } = await params;
  setRequestLocale(locale);
  const page = await publicApi.page(slug);
  if (!page) return notFoundOrRedirect(locale, `/pages/${slug}`);
  const [t, format, site, config] = await Promise.all([getTranslations("portal"), getFormatter(), getSiteInfo(), getPublicConfig()]);
  const chain = config?.institution?.fallbackChain;
  const title = localizedWithLang(page.title, locale, chain);
  const body = localizedWithLang(page.body, locale, chain);
  const updated = toDate(page.updatedAt);
  const path = `/pages/${page.slug}`;
  const crumbs = [
    { name: t("home"), path: "/" },
    { name: title?.text ?? page.slug, path },
  ];

  return (
    <Container className="flex max-w-3xl flex-col gap-8 py-10">
      <JsonLd
        data={[
          {
            "@context": "https://schema.org",
            "@type": "WebPage",
            name: title?.text,
            url: absoluteUrl(site, `/${locale}${path}`),
            inLanguage: body?.lang ?? locale,
            dateModified: updated?.toISOString(),
          },
          breadcrumbJsonLd(site, locale, crumbs),
        ]}
      />
      <Breadcrumbs items={crumbs} />
      <article className="flex flex-col gap-6" aria-labelledby="page-title">
        <header className="flex flex-col gap-2 border-b border-border pb-6">
          <h1 id="page-title" lang={title?.lang} className="font-serif text-3xl leading-tight font-semibold sm:text-4xl">
            {title?.text ?? page.slug}
          </h1>
          {updated ? (
            <p className="text-sm text-muted">{t("lastUpdated", { date: format.dateTime(updated, { dateStyle: "long" }) })}</p>
          ) : null}
        </header>
        {body?.fallback ? (
          <p className="text-xs text-muted">{t("shownInLanguage", { language: languageName(body.lang, locale) })}</p>
        ) : null}
        <Markdown source={body?.text} lang={body?.lang} locale={locale} headingOffset={1} />
      </article>
    </Container>
  );
}
