import { ArrowRight, SearchX } from "lucide-react";
import type { Metadata } from "next";
import { getTranslations, setRequestLocale } from "next-intl/server";
import { Breadcrumbs } from "@/components/public/breadcrumbs";
import { stringParam } from "@/components/public/pagination";
import { ResearcherCard } from "@/components/public/researcher-card";
import { SearchBox } from "@/components/public/search-box";
import { Container, Section } from "@/components/public/section";
import { WorkList } from "@/components/public/work-item";
import { Callout } from "@/components/ui/callout";
import { EmptyState } from "@/components/ui/empty-state";
import { Link } from "@/i18n/navigation";
import type { AppLocale } from "@/i18n/routing";
import { publicApi, unlessRateLimited } from "@/lib/public/api";
import { pageMetadata } from "@/lib/public/seo";
import type { PublicPage } from "@/lib/public/types";

type SearchParams = Promise<Record<string, string | string[] | undefined>>;

export async function generateMetadata({
  params,
  searchParams,
}: {
  params: Promise<{ locale: AppLocale }>;
  searchParams: SearchParams;
}): Promise<Metadata> {
  const { locale } = await params;
  const q = stringParam((await searchParams).q);
  const t = await getTranslations({ locale, namespace: "portal" });
  // Search result pages are never indexed (PLAN §12); links on them are still followed.
  return pageMetadata({ locale, path: "/search", title: q ? t("searchTitleFor", { query: q }) : t("searchTitle"), noindex: true });
}

function asPage<T>(value: PublicPage<T> | unknown[] | undefined): PublicPage<T> {
  return value && !Array.isArray(value) ? value : { items: [], page: 0, size: 0, total: 0 };
}

export default async function SearchPage({ params, searchParams }: { params: Promise<{ locale: AppLocale }>; searchParams: SearchParams }) {
  const { locale } = await params;
  setRequestLocale(locale);
  const q = stringParam((await searchParams).q);
  const t = await getTranslations("portal");
  const search = q && q.length >= 2 ? await unlessRateLimited(() => publicApi.search(q, locale), null) : null;
  const result = search?.value ?? null;
  const researchers = asPage(result?.researchers);
  const works = asPage(result?.publications);
  const crumbs = [
    { name: t("home"), path: "/" },
    { name: t("searchTitle"), path: "/search" },
  ];
  const query = q ? `?q=${encodeURIComponent(q)}` : "";

  return (
    <Container className="flex flex-col gap-8 py-10">
      <Breadcrumbs items={crumbs} />
      <header className="flex flex-col gap-4 border-b border-border pb-6">
        <h1 className="font-serif text-3xl font-semibold sm:text-4xl">{q ? t("searchTitleFor", { query: q }) : t("searchTitle")}</h1>
        <SearchBox locale={locale} defaultValue={q} size="lg" id="page-search" className="max-w-2xl" />
      </header>

      {!q || q.length < 2 ? (
        <p className="text-muted">{t("searchHint")}</p>
      ) : search?.limited ? (
        <Callout variant="warning" title={t("searchLimitedTitle")}>
          {t("searchLimitedBody")}
        </Callout>
      ) : researchers.total === 0 && works.total === 0 ? (
        <EmptyState icon={SearchX} title={t("noSearchResults")} description={t("noSearchResultsHint")} />
      ) : (
        <div className="flex flex-col gap-12">
          {researchers.total > 0 ? (
            <Section
              id="r-title"
              title={t("researchersTitle")}
              description={t("resultCount", { count: researchers.total })}
              action={
                researchers.total > researchers.items.length ? (
                  <Link href={`/researchers${query}`} className="inline-flex items-center gap-1 text-sm font-medium text-accent hover:underline">
                    {t("allResults")}
                    <ArrowRight className="size-4" aria-hidden="true" />
                  </Link>
                ) : null
              }
            >
              <ul className="grid gap-3 sm:grid-cols-2 lg:grid-cols-3">
                {researchers.items.map((r) => (
                  <li key={r.slug}>
                    <ResearcherCard researcher={r} />
                  </li>
                ))}
              </ul>
            </Section>
          ) : null}
          {works.total > 0 ? (
            <Section
              id="p-title"
              title={t("publicationsTitle")}
              description={t("resultCount", { count: works.total })}
              action={
                works.total > works.items.length ? (
                  <Link href={`/publications${query}`} className="inline-flex items-center gap-1 text-sm font-medium text-accent hover:underline">
                    {t("allResults")}
                    <ArrowRight className="size-4" aria-hidden="true" />
                  </Link>
                ) : null
              }
            >
              <WorkList works={works.items} />
            </Section>
          ) : null}
        </div>
      )}
    </Container>
  );
}
