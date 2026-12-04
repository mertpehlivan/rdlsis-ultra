import { ArrowRight, BookOpenText, Building2, Megaphone, UsersRound, type LucideIcon } from "lucide-react";
import type { Metadata } from "next";
import { getTranslations, setRequestLocale } from "next-intl/server";
import { Suspense } from "react";
import { JsonLd } from "@/components/public/json-ld";
import { Markdown, markdownToText } from "@/components/public/markdown";
import { SearchBox } from "@/components/public/search-box";
import { Container, Section } from "@/components/public/section";
import { StatsSlot } from "@/components/public/stats-slot";
import { WorkList } from "@/components/public/work-item";
import { Skeleton } from "@/components/ui/skeleton";
import { Link } from "@/i18n/navigation";
import type { AppLocale } from "@/i18n/routing";
import { getPublicConfig } from "@/lib/api/public-config";
import { resolveText } from "@/lib/localized";
import { optional, publicApi } from "@/lib/public/api";
import { absoluteUrl, getSiteInfo, institutionJsonLd, pageMetadata } from "@/lib/public/seo";
import { localizedWithLang } from "@/lib/public/text";

export const revalidate = 300;

export async function generateMetadata({ params }: { params: Promise<{ locale: AppLocale }> }): Promise<Metadata> {
  const { locale } = await params;
  const t = await getTranslations({ locale, namespace: "meta" });
  const tc = await getTranslations({ locale, namespace: "common" });
  const site = await getSiteInfo();
  const name = site.institutionName(locale);
  return pageMetadata({
    locale,
    path: "",
    title: { absolute: `${name} · ${tc("systemName")}` },
    description: t("homeDescription", { institution: name }),
  });
}

async function LatestWorks({ locale }: { locale: AppLocale }) {
  const t = await getTranslations("portal");
  const latest = await optional(() => publicApi.publications({ locale, page: 0, size: 6 }));
  if (!latest || latest.items.length === 0) return <p className="text-sm text-muted">{t("noPublicationsYet")}</p>;
  return <WorkList works={latest.items} />;
}

export default async function HomePage({ params }: { params: Promise<{ locale: AppLocale }> }) {
  const { locale } = await params;
  setRequestLocale(locale);
  const t = await getTranslations("home");
  const tp = await getTranslations("portal");
  const tc = await getTranslations("common");
  const [config, site, blocks, announcements, faq] = await Promise.all([
    getPublicConfig(),
    getSiteInfo(),
    optional(() => publicApi.pages("HOME_BLOCK")),
    optional(() => publicApi.pages("ANNOUNCEMENT")),
    optional(() => publicApi.pages("FAQ")),
  ]);
  const inst = config?.institution;
  const name = inst ? resolveText(inst.name, locale, inst.fallbackChain) : tc("appName");
  const chain = inst?.fallbackChain;

  const sections: { icon: LucideIcon; title: string; body: string; href: string }[] = [
    { icon: UsersRound, title: t("researchersTitle"), body: t("researchersBody"), href: "/researchers" },
    { icon: BookOpenText, title: t("publicationsTitle"), body: t("publicationsBody"), href: "/publications" },
    { icon: Building2, title: t("unitsTitle"), body: t("unitsBody"), href: "/units" },
  ];

  const jsonLd = [
    {
      "@context": "https://schema.org",
      "@type": "WebSite",
      name: `${name} · ${tc("systemName")}`,
      url: absoluteUrl(site, `/${locale}`),
      inLanguage: locale,
      publisher: institutionJsonLd(site, locale),
      potentialAction: {
        "@type": "SearchAction",
        target: { "@type": "EntryPoint", urlTemplate: absoluteUrl(site, `/${locale}/search?q={search_term_string}`) },
        "query-input": "required name=search_term_string",
      },
    },
    { "@context": "https://schema.org", ...institutionJsonLd(site, locale) },
  ];

  return (
    <>
      <JsonLd data={jsonLd} />
      <section className="relative overflow-hidden border-b border-border bg-surface" aria-labelledby="hero-title">
        <div aria-hidden="true" className="pointer-events-none absolute inset-x-0 top-0 h-1 bg-accent" />
        <div
          aria-hidden="true"
          className="pointer-events-none absolute -top-40 -right-40 size-[28rem] rounded-full bg-accent/5 blur-3xl"
        />
        <Container className="relative flex flex-col gap-6 py-16 sm:py-24">
          <div className="flex items-center gap-4">
            {inst?.logoUrl ? (
              // Runtime-configured logo served by the API; explicit size prevents layout shift.
              // eslint-disable-next-line @next/next/no-img-element
              <img src={inst.logoUrl} alt="" width={64} height={64} className="size-16 shrink-0 rounded-lg object-contain" />
            ) : null}
            <p className="text-xs font-semibold tracking-[0.18em] text-accent uppercase">{t("eyebrow")}</p>
          </div>
          <h1 id="hero-title" className="max-w-4xl font-serif text-4xl leading-tight font-semibold sm:text-5xl lg:text-6xl">
            {name}
          </h1>
          <p className="max-w-2xl text-base leading-7 text-muted sm:text-lg">{tp("heroLead")}</p>
          <SearchBox locale={locale} size="lg" id="hero-search" className="max-w-2xl" />
        </Container>
      </section>

      {announcements && announcements.length > 0 ? (
        <Container className="pt-10">
          <section aria-labelledby="announcements-title" className="flex flex-col gap-3">
            <h2 id="announcements-title" className="sr-only">
              {tp("announcements")}
            </h2>
            <ul className="flex flex-col gap-3">
              {announcements.map((a) => {
                const body = localizedWithLang(a.body, locale, chain);
                const title = localizedWithLang(a.title, locale, chain);
                return (
                  <li key={a.id} className="flex gap-3 rounded-lg border border-accent/30 bg-accent-soft px-4 py-3">
                    <Megaphone className="mt-1 size-4 shrink-0 text-accent" aria-hidden="true" />
                    <div className="flex min-w-0 flex-col gap-1">
                      <p className="font-semibold" lang={title?.lang}>
                        {title?.text}
                      </p>
                      {body ? <Markdown source={body.text} lang={body.lang} locale={locale} headingOffset={3} className="text-sm leading-6" /> : null}
                    </div>
                  </li>
                );
              })}
            </ul>
          </section>
        </Container>
      ) : null}

      <Suspense fallback={null}>
        <StatsSlot locale={locale} />
      </Suspense>

      <Container className="grid gap-4 py-12 sm:grid-cols-3">
        {sections.map(({ icon: Icon, title, body, href }) => (
          <article
            key={href}
            className="relative flex flex-col gap-3 rounded-lg border border-border bg-surface p-6 shadow-card focus-within:border-accent hover:border-border-strong"
          >
            <span className="flex size-10 items-center justify-center rounded-md bg-accent-soft text-accent">
              <Icon className="size-5" aria-hidden="true" />
            </span>
            <h2 className="font-serif text-xl font-semibold">
              <Link href={href} className="after:absolute after:inset-0 hover:text-accent">
                {title}
              </Link>
            </h2>
            <p className="text-sm leading-6 text-muted">{body}</p>
            <ArrowRight className="mt-auto size-4 text-accent" aria-hidden="true" />
          </article>
        ))}
      </Container>

      {blocks && blocks.length > 0 ? (
        <Container className="flex flex-col gap-10 pb-12">
          {blocks.map((b) => {
            const title = localizedWithLang(b.title, locale, chain);
            const body = localizedWithLang(b.body, locale, chain);
            const id = `block-${b.slug}`;
            return (
              <section key={b.id} aria-labelledby={id} className="flex max-w-3xl flex-col gap-3">
                <h2 id={id} lang={title?.lang} className="font-serif text-2xl font-semibold">
                  {title?.text}
                </h2>
                <Markdown source={body?.text} lang={body?.lang} locale={locale} headingOffset={2} />
              </section>
            );
          })}
        </Container>
      ) : null}

      <Container className="pb-16">
        <Section
          id="latest-title"
          title={tp("latestPublications")}
          action={
            <Link href="/publications" className="inline-flex items-center gap-1 text-sm font-medium text-accent hover:underline">
              {tp("allPublications")}
              <ArrowRight className="size-4" aria-hidden="true" />
            </Link>
          }
        >
          <Suspense
            fallback={
              <div className="flex flex-col gap-4" aria-hidden="true">
                <Skeleton className="h-20" />
                <Skeleton className="h-20" />
                <Skeleton className="h-20" />
              </div>
            }
          >
            <LatestWorks locale={locale} />
          </Suspense>
        </Section>
      </Container>

      {faq && faq.length > 0 ? (
        <Container className="pb-16">
          <Section id="faq-title" title={tp("faq")}>
            <div className="flex flex-col divide-y divide-border rounded-lg border border-border bg-surface">
              {faq.map((f) => {
                const q = localizedWithLang(f.title, locale, chain);
                const a = localizedWithLang(f.body, locale, chain);
                return (
                  <details key={f.id} className="group px-5 py-4">
                    <summary className="cursor-pointer font-medium marker:text-accent" lang={q?.lang}>
                      {q?.text}
                    </summary>
                    <Markdown source={a?.text} lang={a?.lang} locale={locale} headingOffset={3} className="mt-3 text-sm leading-6 text-fg/90" />
                  </details>
                );
              })}
            </div>
          </Section>
          <JsonLd
            data={{
              "@context": "https://schema.org",
              "@type": "FAQPage",
              mainEntity: faq.map((f) => ({
                "@type": "Question",
                name: resolveText(f.title, locale, chain),
                acceptedAnswer: { "@type": "Answer", text: markdownToText(resolveText(f.body, locale, chain)) },
              })),
            }}
          />
        </Container>
      ) : null}
    </>
  );
}
