import { ArrowRight, ExternalLink, Mail } from "lucide-react";
import type { Metadata } from "next";
import { getTranslations, setRequestLocale } from "next-intl/server";
import { Breadcrumbs } from "@/components/public/breadcrumbs";
import { JsonLd } from "@/components/public/json-ld";
import { ResearcherCard } from "@/components/public/researcher-card";
import { Container, Section } from "@/components/public/section";
import { WorkList } from "@/components/public/work-item";
import { Badge } from "@/components/ui/badge";
import { Link } from "@/i18n/navigation";
import type { AppLocale } from "@/i18n/routing";
import { optional, publicApi } from "@/lib/public/api";
import { notFoundOrRedirect } from "@/lib/public/redirects";
import { safeHttpUrl } from "@/lib/safe-url";
import { absoluteUrl, breadcrumbJsonLd, compact, getSiteInfo, institutionJsonLd, pageMetadata } from "@/lib/public/seo";

export const revalidate = 300;

export function generateStaticParams() {
  return [];
}

type Params = Promise<{ locale: AppLocale; slug: string }>;

export async function generateMetadata({ params }: { params: Params }): Promise<Metadata> {
  const { locale, slug } = await params;
  const unit = await publicApi.unit(slug, locale);
  if (!unit) return {};
  const t = await getTranslations({ locale, namespace: "portal" });
  const site = await getSiteInfo();
  const parents = unit.breadcrumbs.filter((b) => b.slug !== unit.slug).map((b) => b.name).filter(Boolean);
  return pageMetadata({
    locale,
    path: `/units/${unit.slug}`,
    title: unit.name ?? unit.slug,
    description: t("unitDescription", {
      unit: unit.name ?? unit.slug,
      parent: parents.at(-1) ?? site.institutionName(locale),
    }),
  });
}

export default async function UnitPage({ params }: { params: Params }) {
  const { locale, slug } = await params;
  setRequestLocale(locale);
  const unit = await publicApi.unit(slug, locale);
  if (!unit) return notFoundOrRedirect(locale, `/units/${slug}`);
  const website = safeHttpUrl(unit.website);
  const [t, site, researchers, works] = await Promise.all([
    getTranslations("portal"),
    getSiteInfo(),
    optional(() => publicApi.researchers({ unit: unit.slug, locale, page: 0, size: 12 })),
    optional(() => publicApi.publications({ unit: unit.slug, locale, page: 0, size: 8 })),
  ]);
  const path = `/units/${unit.slug}`;
  const trail = unit.breadcrumbs.length ? unit.breadcrumbs : [{ slug: unit.slug, name: unit.name }];
  const crumbs = [
    { name: t("home"), path: "/" },
    { name: t("unitsTitle"), path: "/units" },
    ...trail.map((b) => ({ name: b.name ?? b.slug, path: `/units/${b.slug}` })),
  ];
  const parents = trail.filter((b) => b.slug !== unit.slug);
  const isRoot = parents.length === 0;
  const parentLd = parents.reduce<Record<string, unknown> | undefined>(
    (acc, p) => compact({ "@type": "Organization", name: p.name ?? p.slug, url: absoluteUrl(site, `/${locale}/units/${p.slug}`), parentOrganization: acc }),
    undefined,
  );
  const unitLd = compact({
    "@context": "https://schema.org",
    "@type": isRoot || /univ/i.test(unit.unitType) ? "CollegeOrUniversity" : "Organization",
    "@id": absoluteUrl(site, `/${site.defaultLocale}${path}#org`),
    name: unit.name ?? unit.slug,
    url: absoluteUrl(site, `/${locale}${path}`),
    email: unit.email ?? undefined,
    sameAs: website ? [website] : undefined,
    parentOrganization: parentLd ?? (isRoot ? undefined : institutionJsonLd(site, locale)),
    subOrganization: unit.children.map((c) => ({ "@type": "Organization", name: c.name ?? c.slug, url: absoluteUrl(site, `/${locale}/units/${c.slug}`) })),
  });

  return (
    <Container className="flex flex-col gap-10 py-10">
      <JsonLd data={[unitLd, breadcrumbJsonLd(site, locale, crumbs)]} />
      <Breadcrumbs items={crumbs} />
      <header className="flex flex-col gap-3 border-b border-border pb-6">
        {unit.typeLabel ? (
          <p>
            <Badge variant="outline">{unit.typeLabel}</Badge>
          </p>
        ) : null}
        <h1 className="font-serif text-3xl leading-tight font-semibold sm:text-4xl">{unit.name ?? unit.slug}</h1>
        {website || unit.email ? (
          <ul className="flex flex-wrap gap-x-5 gap-y-2 text-sm">
            {website ? (
              <li>
                <a href={website} rel="noopener noreferrer" className="inline-flex items-center gap-1.5 text-accent hover:underline">
                  <ExternalLink className="size-4" aria-hidden="true" />
                  {t("website")}
                  <span className="sr-only">{t("opensExternal")}</span>
                </a>
              </li>
            ) : null}
            {unit.email ? (
              <li>
                <a href={`mailto:${unit.email}`} className="inline-flex items-center gap-1.5 text-accent hover:underline">
                  <Mail className="size-4" aria-hidden="true" />
                  {unit.email}
                </a>
              </li>
            ) : null}
          </ul>
        ) : null}
      </header>

      {unit.children.length > 0 ? (
        <Section id="children-title" title={t("subUnits")}>
          <ul className="grid gap-2 sm:grid-cols-2 lg:grid-cols-3">
            {unit.children.map((c) => (
              <li key={c.slug}>
                <Link
                  href={`/units/${c.slug}`}
                  className="flex h-full items-center justify-between gap-3 rounded-lg border border-border bg-surface px-4 py-3 font-medium shadow-card hover:border-accent hover:text-accent"
                >
                  {c.name ?? c.slug}
                  <ArrowRight className="size-4 shrink-0" aria-hidden="true" />
                </Link>
              </li>
            ))}
          </ul>
        </Section>
      ) : null}

      <Section
        id="researchers-title"
        title={t("researchersTitle")}
        description={researchers ? t("researcherCount", { count: researchers.total }) : undefined}
        action={
          researchers && researchers.total > researchers.items.length ? (
            <Link href={`/researchers?unit=${unit.slug}`} rel="nofollow" className="inline-flex items-center gap-1 text-sm font-medium text-accent hover:underline">
              {t("allResearchersOfUnit")}
              <ArrowRight className="size-4" aria-hidden="true" />
            </Link>
          ) : null
        }
      >
        {researchers && researchers.items.length > 0 ? (
          <ul className="grid gap-3 sm:grid-cols-2 lg:grid-cols-3">
            {researchers.items.map((r) => (
              <li key={r.slug}>
                <ResearcherCard researcher={r} />
              </li>
            ))}
          </ul>
        ) : (
          <p className="text-sm text-muted">{t("noResearchers")}</p>
        )}
      </Section>

      <Section
        id="works-title"
        title={t("latestPublications")}
        description={works ? t("publicationCount", { count: works.total }) : undefined}
        action={
          works && works.total > works.items.length ? (
            <Link href={`/publications?unit=${unit.slug}`} rel="nofollow" className="inline-flex items-center gap-1 text-sm font-medium text-accent hover:underline">
              {t("allPublicationsOfUnit")}
              <ArrowRight className="size-4" aria-hidden="true" />
            </Link>
          ) : null
        }
      >
        {works && works.items.length > 0 ? <WorkList works={works.items} /> : <p className="text-sm text-muted">{t("noPublications")}</p>}
      </Section>
    </Container>
  );
}
