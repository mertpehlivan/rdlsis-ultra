import { BookOpenText } from "lucide-react";
import type { Metadata } from "next";
import { getTranslations, setRequestLocale } from "next-intl/server";
import { Breadcrumbs } from "@/components/public/breadcrumbs";
import { FilterField, nativeInput, nativeSelect, UnitSelect } from "@/components/public/filters";
import { JsonLd } from "@/components/public/json-ld";
import { Pagination, pageParam, stringParam, yearParam } from "@/components/public/pagination";
import { Container } from "@/components/public/section";
import { WorkList } from "@/components/public/work-item";
import { Button } from "@/components/ui/button";
import { Callout } from "@/components/ui/callout";
import { EmptyState } from "@/components/ui/empty-state";
import { Link } from "@/i18n/navigation";
import type { AppLocale } from "@/i18n/routing";
import { optional, publicApi, unlessRateLimited } from "@/lib/public/api";
import { PUBLICATION_TYPES, isPublicationTypeCode } from "@/lib/public/publication-types";
import { breadcrumbJsonLd, getSiteInfo, pageMetadata } from "@/lib/public/seo";

export const revalidate = 300;
const SIZE = 20;

type SearchParams = Promise<Record<string, string | string[] | undefined>>;

function filtersOf(sp: Record<string, string | string[] | undefined>) {
  const type = stringParam(sp.type, 80);
  return {
    q: stringParam(sp.q),
    yearFrom: yearParam(sp.yearFrom),
    yearTo: yearParam(sp.yearTo),
    type: isPublicationTypeCode(type) ? type : undefined,
    unit: stringParam(sp.unit, 160),
    researcher: stringParam(sp.researcher, 160),
  };
}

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
  const filtered = Object.values(filtersOf(sp)).some((v) => v !== undefined);
  return pageMetadata({
    locale,
    path: "/publications",
    title: page > 1 ? t("titleWithPage", { title: t("publicationsTitle"), page }) : t("publicationsTitle"),
    description: t("publicationsDescription", { institution: site.institutionName(locale) }),
    canonicalQuery: page > 1 && !filtered ? `?page=${page}` : undefined,
    noindex: filtered,
  });
}

export default async function PublicationsPage({
  params,
  searchParams,
}: {
  params: Promise<{ locale: AppLocale }>;
  searchParams: SearchParams;
}) {
  const { locale } = await params;
  setRequestLocale(locale);
  const sp = await searchParams;
  const filters = filtersOf(sp);
  const page = pageParam(sp.page);
  const t = await getTranslations("portal");
  const tt = await getTranslations("portal.pubType");
  const [{ value: result, limited }, units, site, researcher] = await Promise.all([
    unlessRateLimited(() => publicApi.publications({ ...filters, locale, page: page - 1, size: SIZE }), {
      items: [],
      page: 0,
      size: SIZE,
      total: 0,
    }),
    optional(() => publicApi.units(locale)),
    getSiteInfo(),
    filters.researcher ? optional(() => publicApi.researcher(filters.researcher ?? "", locale)) : Promise.resolve(null),
  ]);
  const crumbs = [
    { name: t("home"), path: "/" },
    { name: t("publicationsTitle"), path: "/publications" },
  ];
  const filtered = Object.values(filters).some((v) => v !== undefined);
  const currentYear = new Date().getFullYear();

  return (
    <Container className="flex flex-col gap-8 py-10">
      <JsonLd data={breadcrumbJsonLd(site, locale, crumbs)} />
      <Breadcrumbs items={crumbs} />
      <header className="flex flex-col gap-2 border-b border-border pb-6">
        <h1 className="font-serif text-3xl font-semibold sm:text-4xl">{t("publicationsTitle")}</h1>
        <p className="max-w-3xl text-muted">{t("publicationsLead")}</p>
      </header>

      <form
        method="get"
        role="search"
        aria-label={t("filterPublications")}
        className="grid gap-4 rounded-lg border border-border bg-surface p-4 shadow-card sm:grid-cols-2 lg:grid-cols-6 lg:items-end"
      >
        <FilterField id="p-q" label={t("keywordFilter")} className="sm:col-span-2">
          <input id="p-q" name="q" type="search" defaultValue={filters.q} maxLength={200} className={nativeInput} autoComplete="off" />
        </FilterField>
        <FilterField id="p-type" label={t("typeFilter")}>
          <select id="p-type" name="type" defaultValue={filters.type ?? ""} className={nativeSelect}>
            <option value="">{t("allTypes")}</option>
            {PUBLICATION_TYPES.map((pt) => (
              <option key={pt.code} value={pt.code}>
                {tt(pt.key)}
              </option>
            ))}
          </select>
        </FilterField>
        <FilterField id="p-unit" label={t("unitFilter")}>
          <UnitSelect id="p-unit" units={units ?? []} value={filters.unit} allLabel={t("allUnits")} />
        </FilterField>
        <fieldset className="grid grid-cols-2 gap-2 sm:col-span-2 lg:col-span-1">
          <legend className="mb-1.5 text-sm font-medium">{t("yearRange")}</legend>
          <label htmlFor="p-from" className="sr-only">
            {t("yearFrom")}
          </label>
          <input id="p-from" name="yearFrom" type="number" inputMode="numeric" min={1900} max={currentYear + 1} placeholder={t("yearFrom")} defaultValue={filters.yearFrom} className={nativeInput} />
          <label htmlFor="p-to" className="sr-only">
            {t("yearTo")}
          </label>
          <input id="p-to" name="yearTo" type="number" inputMode="numeric" min={1900} max={currentYear + 1} placeholder={t("yearTo")} defaultValue={filters.yearTo} className={nativeInput} />
        </fieldset>
        {filters.researcher ? <input type="hidden" name="researcher" value={filters.researcher} /> : null}
        <div className="flex gap-2 sm:col-span-2 lg:col-span-1">
          <Button type="submit">{t("applyFilters")}</Button>
          {filtered ? (
            <Button asChild variant="ghost">
              <Link href="/publications">{t("clearFilters")}</Link>
            </Button>
          ) : null}
        </div>
      </form>

      {researcher ? (
        <p className="text-sm">
          {t.rich("filteredByResearcher", {
            name: researcher.givenName + " " + researcher.familyName,
            link: (chunks) => (
              <Link href={`/researchers/${researcher.slug}`} className="font-medium text-accent hover:underline">
                {chunks}
              </Link>
            ),
          })}
        </p>
      ) : null}

      <section aria-labelledby="results-title" className="flex flex-col gap-2">
        <h2 id="results-title" className="text-sm font-medium text-muted" aria-live="polite">
          {t("resultCount", { count: result.total })}
        </h2>
        {limited ? (
          <Callout variant="warning" title={t("searchLimitedTitle")}>
            {t("searchLimitedBody")}
          </Callout>
        ) : result.items.length === 0 ? (
          <EmptyState icon={BookOpenText} title={t("noPublications")} description={filtered ? t("tryOtherFilters") : undefined} />
        ) : (
          <WorkList works={result.items} />
        )}
        <Pagination
          path="/publications"
          query={{ ...filters, yearFrom: filters.yearFrom, yearTo: filters.yearTo }}
          page={page}
          size={SIZE}
          total={result.total}
        />
      </section>
    </Container>
  );
}
