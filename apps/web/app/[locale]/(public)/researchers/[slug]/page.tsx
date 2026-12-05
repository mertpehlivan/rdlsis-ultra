import { BookOpenText, ExternalLink } from "lucide-react";
import type { Metadata } from "next";
import { getTranslations, setRequestLocale } from "next-intl/server";
import { Breadcrumbs } from "@/components/public/breadcrumbs";
import { schemeLabel } from "@/components/public/identifiers";
import { JsonLd } from "@/components/public/json-ld";
import { MetricCards } from "@/components/public/metric-cards";
import { Pagination, pageParam } from "@/components/public/pagination";
import { PublicContactCard, PublicEmploymentList, PublicLanguageTable, PublicResearchAreas } from "@/components/public/researcher-cv-parts";
import { Container } from "@/components/public/section";
import { WorkList } from "@/components/public/work-item";
import { EmptyState } from "@/components/ui/empty-state";
import { Link } from "@/i18n/navigation";
import type { AppLocale } from "@/i18n/routing";
import { publicApi } from "@/lib/public/api";
import { safeHttpUrl } from "@/lib/safe-url";
import { notFoundOrRedirect } from "@/lib/public/redirects";
import { absoluteUrl, breadcrumbJsonLd, compact, getSiteInfo, institutionJsonLd, pageMetadata } from "@/lib/public/seo";
import { ResearcherAvatar } from "@/components/public/researcher-avatar";
import { excerpt, languageName, localizedWithLang, toIsoInstant } from "@/lib/public/text";
import type { ResearcherProfile } from "@/lib/public/types";

export const revalidate = 300;
const SIZE = 20;

type Params = Promise<{ locale: AppLocale; slug: string }>;
type SearchParams = Promise<Record<string, string | string[] | undefined>>;

function displayName(p: ResearcherProfile): string {
  return `${p.givenName} ${p.familyName}`.trim();
}

/** "Prof. Dr. Ayşe Yılmaz": the title abbreviation (or label) precedes the name. */
function titledName(p: ResearcherProfile): string {
  const title = p.academicTitle?.abbr ?? p.academicTitle?.label;
  return title ? `${title} ${displayName(p)}` : displayName(p);
}

export async function generateMetadata({ params, searchParams }: { params: Params; searchParams: SearchParams }): Promise<Metadata> {
  const { locale, slug } = await params;
  const page = pageParam((await searchParams).page);
  const profile = await publicApi.researcher(slug, locale);
  if (!profile) return {};
  const t = await getTranslations({ locale, namespace: "portal" });
  const site = await getSiteInfo();
  const bio = localizedWithLang(profile.biography, locale);
  const primary = profile.affiliations.find((a) => a.isPrimary) ?? profile.affiliations[0];
  const description =
    excerpt(bio?.text) ||
    t("researcherDescription", {
      name: titledName(profile),
      unit: primary?.unitName ?? site.institutionName(locale),
      count: profile.publicationCount,
    });
  return pageMetadata({
    locale,
    path: `/researchers/${profile.slug}`,
    title: page > 1 ? t("titleWithPage", { title: titledName(profile), page }) : titledName(profile),
    description,
    type: "profile",
    canonicalQuery: page > 1 ? `?page=${page}` : undefined,
  });
}

export default async function ResearcherPage({ params, searchParams }: { params: Params; searchParams: SearchParams }) {
  const { locale, slug } = await params;
  setRequestLocale(locale);
  const page = pageParam((await searchParams).page);
  const profile = await publicApi.researcher(slug, locale);
  if (!profile) return notFoundOrRedirect(locale, `/researchers/${slug}`);

  const [t, site, works] = await Promise.all([
    getTranslations("portal"),
    getSiteInfo(),
    publicApi.publications({ researcher: profile.slug, locale, page: page - 1, size: SIZE }),
  ]);
  const name = displayName(profile);
  const title = profile.academicTitle;
  const bio = localizedWithLang(profile.biography, locale);
  const interests = localizedWithLang(profile.researchInterests, locale);
  const path = `/researchers/${profile.slug}`;
  const crumbs = [
    { name: t("home"), path: "/" },
    { name: t("researchersTitle"), path: "/researchers" },
    { name, path },
  ];
  const sameAs = profile.identifiers.map((i) => safeHttpUrl(i.url)).filter((u): u is string => !!u);

  const personLd = {
    "@context": "https://schema.org",
    "@type": "ProfilePage",
    url: absoluteUrl(site, `/${locale}${path}`),
    dateModified: toIsoInstant(profile.updatedAt) ?? undefined,
    mainEntity: compact({
      "@type": "Person",
      "@id": absoluteUrl(site, `/${site.defaultLocale}${path}#person`),
      name,
      givenName: profile.givenName,
      familyName: profile.familyName,
      honorificPrefix: title?.abbr ?? undefined,
      image: profile.photoUrl ? absoluteUrl(site, profile.photoUrl) : undefined,
      jobTitle: title?.label ?? undefined,
      description: bio ? excerpt(bio.text, 300) : undefined,
      knowsAbout: interests?.text,
      url: absoluteUrl(site, `/${locale}${path}`),
      sameAs,
      identifier: profile.identifiers.map((i) => ({ "@type": "PropertyValue", propertyID: schemeLabel(i.scheme), value: i.value })),
      affiliation: profile.affiliations.map((a) =>
        compact({
          "@type": "Organization",
          name: a.unitName ?? a.unitSlug,
          url: absoluteUrl(site, `/${locale}/units/${a.unitSlug}`),
          parentOrganization: institutionJsonLd(site, locale),
        }),
      ),
      worksFor: institutionJsonLd(site, locale),
    }),
  };

  return (
    <Container className="flex flex-col gap-8 py-10">
      <JsonLd data={[personLd, breadcrumbJsonLd(site, locale, crumbs)]} />
      <Breadcrumbs items={crumbs} />

      <header className="flex flex-col gap-5 border-b border-border pb-8 sm:flex-row sm:items-start">
        <ResearcherAvatar name={name} photoUrl={profile.photoUrl} className="size-28 text-3xl" />
        <div className="flex min-w-0 flex-col gap-2">
          <h1 className="font-serif text-3xl leading-tight font-semibold sm:text-4xl">
            {title?.abbr ? (
              <abbr title={title.label ?? undefined} className="me-2 font-sans text-xl font-normal text-muted no-underline sm:text-2xl">
                {title.abbr}
              </abbr>
            ) : title?.label ? (
              <span className="me-2 font-sans text-xl font-normal text-muted sm:text-2xl">{title.label}</span>
            ) : null}
            {name}
          </h1>
          {profile.affiliations.length > 0 ? (
            <ul className="flex flex-col gap-1 text-base" aria-label={t("affiliations")}>
              {profile.affiliations.map((a, i) => (
                <li key={`${a.unitSlug}-${a.position ?? ""}-${i}`} className="flex flex-wrap items-baseline gap-x-2">
                  {a.position ? <span className="text-muted">{a.position}</span> : null}
                  {a.position ? <span aria-hidden="true" className="text-muted">·</span> : null}
                  <Link href={`/units/${a.unitSlug}`} className="font-medium text-accent hover:underline">
                    {a.unitName ?? a.unitSlug}
                  </Link>
                </li>
              ))}
            </ul>
          ) : null}
          {profile.identifiers.length > 0 ? (
            <ul className="mt-1 flex flex-wrap gap-2" aria-label={t("identifiers")}>
              {profile.identifiers.map((i) => ({ ...i, url: safeHttpUrl(i.url) })).map((i) => (
                <li key={`${i.scheme}-${i.value}`}>
                  {i.url ? (
                    <a
                      href={i.url}
                      rel="me noopener noreferrer"
                      className="inline-flex items-center gap-1.5 rounded-full border border-border-strong px-3 py-1 text-xs font-medium hover:bg-surface-2"
                    >
                      <span>{schemeLabel(i.scheme)}</span>
                      <span className="font-mono text-muted">{i.value}</span>
                      <ExternalLink className="size-3" aria-hidden="true" />
                      <span className="sr-only">{t("opensExternal")}</span>
                    </a>
                  ) : (
                    <span className="inline-flex items-center gap-1.5 rounded-full border border-border px-3 py-1 text-xs">
                      <span className="font-medium">{schemeLabel(i.scheme)}</span>
                      <span className="font-mono text-muted">{i.value}</span>
                    </span>
                  )}
                </li>
              ))}
            </ul>
          ) : null}
        </div>
      </header>

      <div className="grid gap-10 lg:grid-cols-[minmax(0,2fr)_minmax(0,1fr)]">
        <div className="flex min-w-0 flex-col gap-10">
          {bio ? (
            <section aria-labelledby="bio-title" className="flex flex-col gap-3">
              <h2 id="bio-title" className="font-serif text-xl font-semibold">
                {t("biography")}
              </h2>
              <div lang={bio.lang} className="flex flex-col gap-3 leading-7">
                {bio.text.split(/\n{2,}/).map((para, i) => (
                  <p key={i}>{para}</p>
                ))}
              </div>
              {bio.fallback ? <p className="text-xs text-muted">{t("shownInLanguage", { language: languageName(bio.lang, locale) })}</p> : null}
            </section>
          ) : null}

          {profile.employment && profile.employment.length > 0 ? (
            <PublicEmploymentList items={profile.employment} locale={locale} />
          ) : null}

          {profile.languageSkills && profile.languageSkills.length > 0 ? (
            <PublicLanguageTable items={profile.languageSkills} locale={locale} />
          ) : null}

          <section aria-labelledby="works-title" className="flex flex-col gap-2">
            <div className="flex flex-wrap items-baseline justify-between gap-2">
              <h2 id="works-title" className="font-serif text-xl font-semibold">
                {t("publications")}
              </h2>
              <p className="text-sm text-muted">{t("publicationCount", { count: works.total })}</p>
            </div>
            {works.items.length === 0 ? (
              <EmptyState icon={BookOpenText} title={t("noPublicationsYet")} />
            ) : (
              <WorkList works={works.items} />
            )}
            <Pagination path={path} query={{}} page={page} size={SIZE} total={works.total} />
          </section>
        </div>

        <aside className="flex min-w-0 flex-col gap-8" aria-label={t("profileDetails")}>
          {interests ? (
            <section aria-labelledby="interests-title" className="flex flex-col gap-3">
              <h2 id="interests-title" className="font-serif text-xl font-semibold">
                {t("researchInterests")}
              </h2>
              <p lang={interests.lang} className="leading-7">
                {interests.text}
              </p>
            </section>
          ) : null}
          {profile.researchAreas && profile.researchAreas.length > 0 ? (
            <PublicResearchAreas items={profile.researchAreas} locale={locale} />
          ) : null}
          {profile.contact ? <PublicContactCard contact={profile.contact} /> : null}
          <MetricCards metrics={profile.metrics} headingId="metrics-title" />
        </aside>
      </div>
    </Container>
  );
}
