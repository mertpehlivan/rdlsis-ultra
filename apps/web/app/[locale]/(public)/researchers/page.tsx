import { UsersRound } from "lucide-react";
import type { Metadata } from "next";
import { getTranslations, setRequestLocale } from "next-intl/server";
import { Breadcrumbs } from "@/components/public/breadcrumbs";
import { FilterField, nativeInput, UnitSelect } from "@/components/public/filters";
import { JsonLd } from "@/components/public/json-ld";
import { Pagination, pageParam, stringParam } from "@/components/public/pagination";
import { ResearcherCard } from "@/components/public/researcher-card";
import { Container } from "@/components/public/section";
import { Button } from "@/components/ui/button";
import { Callout } from "@/components/ui/callout";
import { EmptyState } from "@/components/ui/empty-state";
import { Link } from "@/i18n/navigation";
import type { AppLocale } from "@/i18n/routing";
import { optional, publicApi, unlessRateLimited } from "@/lib/public/api";
import { breadcrumbJsonLd, getSiteInfo, pageMetadata } from "@/lib/public/seo";

export const revalidate = 300;
const SIZE = 24;

type SearchParams = Promise<Record<string, string | string[] | undefined>>;

export async function generateMetadata({
  params,
  searchParams,
}: {
  params: Promise<{ locale: AppLocale }>;
  searchParams: SearchParams;
}): Promise<Metadata> {
  const { locale } = await params;
  const sp = await searchParams;
  const t = await getTranslations({ locale, namespace: "portal" });
  const site = await getSiteInfo();
  const page = pageParam(sp.page);
  const filtered = !!(stringParam(sp.q) || stringParam(sp.unit));
  return pageMetadata({
    locale,
    path: "/researchers",
    title: page > 1 ? t("titleWithPage", { title: t("researchersTitle"), page }) : t("researchersTitle"),
    description: t("researchersDescription", { institution: site.institutionName(locale) }),
    canonicalQuery: page > 1 && !filtered ? `?page=${page}` : undefined,
    // Filtered views are not indexed; the unfiltered, paged directory is.
    noindex: filtered,
  });
}

export default async function ResearchersPage({
  params,
  searchParams,
}: {
  params: Promise<{ locale: AppLocale }>;
  searchParams: SearchParams;
}) {
  const { locale } = await params;
  setRequestLocale(locale);
  const sp = await searchParams;
  const q = stringParam(sp.q);
  const unit = stringParam(sp.unit, 160);
  const page = pageParam(sp.page);
  const t = await getTranslations("portal");
  const [{ value: result, limited }, units, site] = await Promise.all([
    unlessRateLimited(() => publicApi.researchers({ q, unit, locale, page: page - 1, size: SIZE }), {
      items: [],
      page: 0,
      size: SIZE,
      total: 0,
    }),
    optional(() => publicApi.units(locale)),
    getSiteInfo(),
  ]);
  const crumbs = [
    { name: t("home"), path: "/" },
    { name: t("researchersTitle"), path: "/researchers" },
  ];
  const filtered = !!(q || unit);

  return (
    <Container className="flex flex-col gap-8 py-10">
      <JsonLd data={breadcrumbJsonLd(site, locale, crumbs)} />
      <Breadcrumbs items={crumbs} />
      <header className="flex flex-col gap-2 border-b border-border pb-6">
        <h1 className="font-serif text-3xl font-semibold sm:text-4xl">{t("researchersTitle")}</h1>
        <p className="max-w-3xl text-muted">{t("researchersLead")}</p>
      </header>

      <form method="get" role="search" aria-label={t("filterResearchers")} className="grid gap-4 rounded-lg border border-border bg-surface p-4 shadow-card sm:grid-cols-[2fr_2fr_auto] sm:items-end">
        <FilterField id="r-q" label={t("nameFilter")}>
          <input id="r-q" name="q" type="search" defaultValue={q} maxLength={200} className={nativeInput} autoComplete="off" />
        </FilterField>
        <FilterField id="r-unit" label={t("unitFilter")}>
          <UnitSelect id="r-unit" units={units ?? []} value={unit} allLabel={t("allUnits")} />
        </FilterField>
        <div className="flex gap-2">
          <Button type="submit">{t("applyFilters")}</Button>
          {filtered ? (
            <Button asChild variant="ghost">
              <Link href="/researchers">{t("clearFilters")}</Link>
            </Button>
          ) : null}
        </div>
      </form>

      <section aria-labelledby="results-title" className="flex flex-col gap-4">
        <h2 id="results-title" className="text-sm font-medium text-muted" aria-live="polite">
          {t("resultCount", { count: result.total })}
        </h2>
        {limited ? (
          <Callout variant="warning" title={t("searchLimitedTitle")}>
            {t("searchLimitedBody")}
          </Callout>
        ) : result.items.length === 0 ? (
          <EmptyState icon={UsersRound} title={t("noResearchers")} description={filtered ? t("tryOtherFilters") : undefined} />
        ) : (
          <ul className="grid gap-3 sm:grid-cols-2 lg:grid-cols-3">
            {result.items.map((r) => (
              <li key={r.slug}>
                <ResearcherCard researcher={r} />
              </li>
            ))}
          </ul>
        )}
        <Pagination path="/researchers" query={{ q, unit }} page={page} size={SIZE} total={result.total} />
      </section>
    </Container>
  );
}
