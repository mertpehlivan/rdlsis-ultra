import { BookOpenText, ScrollText } from "lucide-react";
import type { Metadata } from "next";
import { getTranslations, setRequestLocale } from "next-intl/server";
import { Breadcrumbs } from "@/components/public/breadcrumbs";
import { schemeLabel } from "@/components/public/identifiers";
import { JsonLd } from "@/components/public/json-ld";
import { Pagination, pageParam } from "@/components/public/pagination";
import {
  ProfileCard,
  ProfilePanel,
} from "@/components/public/profile/profile-card";
import {
  ProfileHero,
  ProfileMetricsBar,
} from "@/components/public/profile/profile-header";
import {
  ProfileNav,
  profileTab,
  type ProfileSubItem,
  type ProfileTab,
} from "@/components/public/profile/profile-nav";
import { RecordList } from "@/components/public/profile/record-list";
import {
  OverviewTab,
  StatsTab,
} from "@/components/public/profile/profile-sections";
import {
  PublicContactCard,
  PublicEmploymentList,
  PublicLanguageTable,
  PublicResearchAreas,
} from "@/components/public/researcher-cv-parts";
import { WorkCardList } from "@/components/public/profile/work-card";
import { EmptyState } from "@/components/ui/empty-state";
import type { AppLocale } from "@/i18n/routing";
import { publicApi } from "@/lib/public/api";
import { safeHttpUrl } from "@/lib/safe-url";
import { notFoundOrRedirect } from "@/lib/public/redirects";
import {
  absoluteUrl,
  breadcrumbJsonLd,
  compact,
  getSiteInfo,
  institutionJsonLd,
  pageMetadata,
} from "@/lib/public/seo";
import {
  excerpt,
  languageName,
  localizedWithLang,
  toIsoInstant,
} from "@/lib/public/text";
import type { ResearcherProfile } from "@/lib/public/types";

export const revalidate = 300;
const SIZE = 20;
const RECENT = 5;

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

export async function generateMetadata({
  params,
  searchParams,
}: {
  params: Params;
  searchParams: SearchParams;
}): Promise<Metadata> {
  const { locale, slug } = await params;
  const query = await searchParams;
  const tab = profileTab(query.tab);
  const page =
    tab === "publications" || tab === "records" ? pageParam(query.page) : 1;
  const type = Array.isArray(query.type) ? query.type[0] : query.type;
  const profile = await publicApi.researcher(slug, locale);
  if (!profile) return {};
  const t = await getTranslations({ locale, namespace: "portal" });
  const site = await getSiteInfo();
  const bio = localizedWithLang(profile.biography, locale);
  const primary =
    profile.affiliations.find((a) => a.isPrimary) ?? profile.affiliations[0];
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
    title:
      page > 1
        ? t("titleWithPage", { title: titledName(profile), page })
        : titledName(profile),
    description,
    type: "profile",
    canonicalQuery:
      tab === "overview"
        ? undefined
        : `?tab=${tab}${tab === "records" && type ? `&type=${encodeURIComponent(type)}` : ""}${page > 1 ? `&page=${page}` : ""}`,
  });
}

/** Sections of the profile that have something to show (statistics always does). */
function availableTabs(p: ResearcherProfile, locale: string): ProfileTab[] {
  // each CV part is a section of its own; "CV" itself is the biography
  const has: Partial<Record<ProfileTab, boolean>> = {
    cv: !!localizedWithLang(p.biography, locale),
    employment: (p.employment?.length ?? 0) > 0,
    areas: (p.researchAreas?.length ?? 0) > 0,
    interests: !!localizedWithLang(p.researchInterests, locale),
    languages: (p.languageSkills?.length ?? 0) > 0,
  };
  const contact =
    !!p.contact &&
    (!!p.contact.phone ||
      !!p.contact.office ||
      !!safeHttpUrl(p.contact.website));
  return [
    "overview",
    "stats",
    "publications",
    ...(
      ["cv", "employment", "areas", "interests", "languages"] as const
    ).filter((x) => has[x]),
    ...(contact ? (["contact"] as const) : []),
    ...((p.recordTypes?.length ?? 0) > 0 ? (["records"] as const) : []),
  ];
}

/**
 * Public researcher profile in the rdl-sis layout: institution-coloured banner, per-source indicator strip, a
 * section menu on the side and one section at a time (?tab=…, server-rendered so every section is indexable).
 */
export default async function ResearcherPage({
  params,
  searchParams,
}: {
  params: Params;
  searchParams: SearchParams;
}) {
  const { locale, slug } = await params;
  setRequestLocale(locale);
  const query = await searchParams;
  const profile = await publicApi.researcher(slug, locale);
  if (!profile) return notFoundOrRedirect(locale, `/researchers/${slug}`);

  const tabs = availableTabs(profile, locale);
  const requested = profileTab(query.tab);
  const typeParam = Array.isArray(query.type) ? query.type[0] : query.type;
  // a CV record type is a page of its own (?tab=records&type=…); an unknown type falls back to the overview
  const recordType =
    requested === "records"
      ? (profile.recordTypes?.find((x) => x.code === typeParam) ?? null)
      : null;
  const tab =
    tabs.includes(requested) && (requested !== "records" || recordType)
      ? requested
      : "overview";
  const page =
    tab === "publications" || tab === "records" ? pageParam(query.page) : 1;
  const listSize = tab === "publications" ? SIZE : RECENT;
  // the side menu lists the publication types, so the statistics are read on every section
  const stats = await publicApi.researcherStats(profile.slug, locale);
  const activeType =
    tab === "publications" &&
    stats?.publicationsByType.some((x) => x.code === typeParam)
      ? typeParam!
      : null;

  const [t, tp, site, records, works] = await Promise.all([
    getTranslations("portal"),
    getTranslations("portal.profile"),
    getSiteInfo(),
    recordType
      ? publicApi.researcherRecords(
          profile.slug,
          recordType.code,
          locale,
          page - 1,
          SIZE,
        )
      : Promise.resolve(null),
    tab === "overview" || tab === "publications"
      ? publicApi.publications({
          researcher: profile.slug,
          locale,
          type: activeType ?? undefined,
          detail: true,
          page: page - 1,
          size: listSize,
        })
      : Promise.resolve(null),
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
  const sameAs = profile.identifiers
    .map((i) => safeHttpUrl(i.url))
    .filter((u): u is string => !!u);
  const publicationCount = activeType
    ? (stats?.summary.totalPublications ?? profile.publicationCount)
    : (works?.total ?? profile.publicationCount);
  const publicationTypes: ProfileSubItem[] = (
    stats?.publicationsByType ?? []
  ).map((x) => ({
    key: x.code,
    label: x.label,
    count: x.count,
    href: `${path}?tab=publications&type=${encodeURIComponent(x.code)}`,
  }));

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
      identifier: profile.identifiers.map((i) => ({
        "@type": "PropertyValue",
        propertyID: schemeLabel(i.scheme),
        value: i.value,
      })),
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
    <>
      <JsonLd data={[personLd, breadcrumbJsonLd(site, locale, crumbs)]} />
      {/* Like the signed-in panel: the section menu runs from under the site header down the start edge, and the
          banner, indicator strip and section fill the rest of the width. On small screens: banner, strip, menu,
          section. */}
      <div className="grid md:grid-cols-[18rem_minmax(0,1fr)] md:grid-rows-[auto_auto_1fr]">
        <div className="min-w-0 md:col-start-2 md:row-start-1">
          <ProfileHero
            profile={profile}
            name={name}
            publicationCount={publicationCount}
          />
        </div>
        <div className="min-w-0 md:col-start-2 md:row-start-2">
          <ProfileMetricsBar
            profile={profile}
            publicationCount={publicationCount}
          />
        </div>
        <aside className="border-b border-border bg-surface md:col-start-1 md:row-span-3 md:row-start-1 md:border-e md:border-b-0">
          <div className="md:sticky md:top-16 md:max-h-[calc(100dvh-4rem)] md:overflow-y-auto md:[scrollbar-width:thin]">
            <ProfileNav
              path={path}
              active={tab}
              tabs={tabs}
              publicationCount={publicationCount}
              publicationTypes={publicationTypes}
              activeType={activeType}
              recordTypes={profile.recordTypes}
              activeRecordType={recordType?.code ?? null}
            />
          </div>
        </aside>
        <div className="flex min-w-0 flex-col gap-6 px-4 py-8 sm:px-6 md:col-start-2 md:row-start-3 lg:px-8">
          <Breadcrumbs items={crumbs} />
          <div className="min-w-0">
            {tab === "overview" ? (
              <OverviewTab
                profile={profile}
                stats={stats}
                recent={{ items: works?.items ?? [], total: publicationCount }}
                path={path}
                locale={locale}
              />
            ) : null}
            {tab === "stats" ? (
              <StatsTab profile={profile} stats={stats} />
            ) : null}
            {tab === "publications" && works ? (
              <ProfileCard
                id="works-title"
                title={
                  publicationTypes.find((x) => x.key === activeType)?.label ??
                  t("publications")
                }
                icon={BookOpenText}
                action={
                  <p className="text-sm text-muted">
                    {t("publicationCount", { count: works.total })}
                  </p>
                }
              >
                {works.items.length === 0 ? (
                  <EmptyState
                    icon={BookOpenText}
                    title={t("noPublicationsYet")}
                  />
                ) : (
                  <WorkCardList works={works.items} locale={locale} />
                )}
                <Pagination
                  path={path}
                  query={{
                    tab: "publications",
                    ...(activeType ? { type: activeType } : {}),
                  }}
                  page={page}
                  size={SIZE}
                  total={works.total}
                />
              </ProfileCard>
            ) : null}
            {tab === "cv" && bio ? (
              <ProfilePanel>
                <section
                  aria-labelledby="bio-title"
                  className="flex flex-col gap-3"
                >
                  <h2
                    id="bio-title"
                    className="font-serif text-xl font-semibold"
                  >
                    {t("biography")}
                  </h2>
                  <div
                    lang={bio.lang}
                    className="flex flex-col gap-3 leading-7"
                  >
                    {bio.text.split(/\n{2,}/).map((para, i) => (
                      <p key={i}>{para}</p>
                    ))}
                  </div>
                  {bio.fallback ? (
                    <p className="text-xs text-muted">
                      {t("shownInLanguage", {
                        language: languageName(bio.lang, locale),
                      })}
                    </p>
                  ) : null}
                </section>
              </ProfilePanel>
            ) : null}
            {tab === "employment" && profile.employment ? (
              <ProfilePanel>
                <PublicEmploymentList
                  items={profile.employment}
                  locale={locale}
                />
              </ProfilePanel>
            ) : null}
            {tab === "areas" && profile.researchAreas ? (
              <ProfilePanel>
                <PublicResearchAreas
                  items={profile.researchAreas}
                  locale={locale}
                />
              </ProfilePanel>
            ) : null}
            {tab === "interests" && interests ? (
              <ProfilePanel>
                <section
                  aria-labelledby="interests-title"
                  className="flex flex-col gap-3"
                >
                  <h2
                    id="interests-title"
                    className="font-serif text-xl font-semibold"
                  >
                    {t("researchInterests")}
                  </h2>
                  <p lang={interests.lang} className="leading-7">
                    {interests.text}
                  </p>
                </section>
              </ProfilePanel>
            ) : null}
            {tab === "languages" && profile.languageSkills ? (
              <ProfilePanel>
                <PublicLanguageTable
                  items={profile.languageSkills}
                  locale={locale}
                />
              </ProfilePanel>
            ) : null}
            {tab === "records" && recordType && records ? (
              <ProfileCard
                id="records-title"
                title={recordType.name ?? recordType.code}
                icon={ScrollText}
                action={
                  <p className="text-sm text-muted">
                    {tp("recordCount", { count: records.total })}
                  </p>
                }
              >
                <RecordList items={records.items} />
                <Pagination
                  path={path}
                  query={{ tab: "records", type: recordType.code }}
                  page={page}
                  size={SIZE}
                  total={records.total}
                />
              </ProfileCard>
            ) : null}
            {tab === "contact" && profile.contact ? (
              <ProfilePanel>
                <PublicContactCard contact={profile.contact} />
              </ProfilePanel>
            ) : null}
          </div>
        </div>
      </div>
    </>
  );
}
