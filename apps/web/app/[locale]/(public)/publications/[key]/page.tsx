import { AlertTriangle, ExternalLink, LockOpen } from "lucide-react";
import type { Metadata } from "next";
import { getFormatter, getTranslations, setRequestLocale } from "next-intl/server";
import { Breadcrumbs } from "@/components/public/breadcrumbs";
import { schemeLabel, workIdentifierUrl } from "@/components/public/identifiers";
import { JsonLd } from "@/components/public/json-ld";
import { Container } from "@/components/public/section";
import { WorkList } from "@/components/public/work-item";
import { Badge } from "@/components/ui/badge";
import { Link, permanentRedirect } from "@/i18n/navigation";
import type { AppLocale } from "@/i18n/routing";
import { optional, publicApi } from "@/lib/public/api";
import { CONFERENCE_TYPES, JOURNAL_TYPES, schemaTypeOf } from "@/lib/public/publication-types";
import { notFoundOrRedirect } from "@/lib/public/redirects";
import { absoluteUrl, breadcrumbJsonLd, compact, getSiteInfo, institutionJsonLd, pageMetadata, type SiteInfo } from "@/lib/public/seo";
import {
  contentIn,
  excerpt,
  languageName,
  originalText,
  pageRange,
  publicationPath,
  safeDecode,
  toDate,
  toIsoDate,
  toIsoInstant,
  translations,
} from "@/lib/public/text";
import type { PublicationDetail } from "@/lib/public/types";
import { sourceName } from "@/lib/sources";
import { safeHttpUrl } from "@/lib/safe-url";

export const revalidate = 300;

export function generateStaticParams() {
  // Rendered on first request and then cached (ISR); nothing is prerendered at build time.
  return [];
}

type Params = Promise<{ locale: AppLocale; key: string }>;

/** "{publicId}" or "{publicId}-{slug}" → publicId (public ids contain no dash). */
function publicIdOf(key: string): string {
  const decoded = safeDecode(key);
  const dash = decoded.indexOf("-");
  return dash > 0 ? decoded.slice(0, dash) : decoded;
}

const RELATION_KINDS = ["VERSION_OF", "CORRECTION_OF", "RETRACTION_OF", "PART_OF", "DATA_FOR", "TRANSLATION_OF"] as const;
function isRelationKind(kind: string): kind is (typeof RELATION_KINDS)[number] {
  return (RELATION_KINDS as readonly string[]).includes(kind);
}

const OPEN_STATUSES = new Set(["core:gold", "core:diamond", "core:hybrid", "core:bronze", "core:green"]);

function doiOf(w: PublicationDetail): string | null {
  return w.identifiers.find((i) => i.scheme.toLowerCase() === "doi")?.value ?? null;
}

function idOf(w: PublicationDetail, scheme: string): string | null {
  return w.identifiers.find((i) => i.scheme.toLowerCase() === scheme)?.value ?? null;
}

/** Google Scholar date format: YYYY/MM/DD (or just the year). */
function scholarDate(w: PublicationDetail): string | null {
  const iso = typeof w.publicationDate === "string" ? toIsoDate(w.publicationDate) : null;
  if (iso) return iso.replace(/-/g, "/");
  return w.year ? String(w.year) : null;
}

/**
 * Highwire Press tags for Google Scholar (PLAN §12): only on the canonical-language URL of the
 * work (the institution's default language) so Scholar does not split the record across locales.
 */
function highwireTags(w: PublicationDetail, site: SiteInfo, canonicalUrl: string): Record<string, string | string[]> {
  const title = originalText(w.title);
  const tags: Record<string, string | string[]> = {};
  if (title) tags.citation_title = title.text;
  const authors = [...w.authors].sort((a, b) => a.position - b.position).map((a) => a.name).filter(Boolean);
  if (authors.length) tags.citation_author = authors;
  const date = scholarDate(w);
  if (date) tags.citation_publication_date = date;
  const type = w.publicationType ?? "";
  if (w.venueName) {
    if (CONFERENCE_TYPES.has(type)) tags.citation_conference_title = w.venueName;
    else if (type === "core:book_chapter") tags.citation_inbook_title = w.venueName;
    else if (JOURNAL_TYPES.has(type) || !type) tags.citation_journal_title = w.venueName;
  }
  if (type === "core:thesis") tags.citation_dissertation_institution = site.institutionName(site.defaultLocale);
  if (w.volume) tags.citation_volume = w.volume;
  if (w.issue) tags.citation_issue = w.issue;
  const { first, last } = pageRange(w.pages);
  if (first) tags.citation_firstpage = first;
  if (last) tags.citation_lastpage = last;
  const doi = doiOf(w);
  if (doi) tags.citation_doi = doi;
  const issn = idOf(w, "issn") ?? idOf(w, "eissn");
  if (issn) tags.citation_issn = issn;
  const isbn = idOf(w, "isbn");
  if (isbn) tags.citation_isbn = isbn;
  if (w.publisher) tags.citation_publisher = w.publisher;
  const lang = w.language ?? title?.lang;
  if (lang) tags.citation_language = lang;
  const keywords = (w.keywords ?? []).filter((k): k is string => typeof k === "string");
  if (keywords.length) tags.citation_keywords = keywords.join("; ");
  tags.citation_abstract_html_url = canonicalUrl;
  return tags;
}

export async function generateMetadata({ params }: { params: Params }): Promise<Metadata> {
  const { locale, key } = await params;
  const work = await publicApi.publication(publicIdOf(key), locale);
  if (!work) return {};
  const site = await getSiteInfo();
  const t = await getTranslations({ locale, namespace: "portal" });
  const path = publicationPath(work.publicId, work.title);
  const title = contentIn(work.title, locale)?.text ?? t("untitled");
  const abstract = contentIn(work.abstract, locale);
  const authors = work.authors.slice(0, 3).map((a) => a.name);
  const description =
    excerpt(abstract?.text) ||
    t("publicationDescription", {
      authors: authors.join(", ") + (work.authors.length > 3 ? " et al." : ""),
      year: work.year ?? "—",
      venue: work.venueName ?? site.institutionName(locale),
    });
  const canonicalLanguage = locale === site.defaultLocale;
  return pageMetadata({
    locale,
    path,
    title,
    description,
    type: "article",
    other: canonicalLanguage ? highwireTags(work, site, absoluteUrl(site, `/${locale}${path}`)) : undefined,
  });
}

export default async function PublicationPage({ params }: { params: Params }) {
  const { locale, key } = await params;
  setRequestLocale(locale);
  const publicId = publicIdOf(key);
  const work = await publicApi.publication(publicId, locale);
  if (!work) return notFoundOrRedirect(locale, `/publications/${safeDecode(key)}`);
  const path = publicationPath(work.publicId, work.title);
  // The slug is cosmetic: any other slug (or none) answers 308 to the canonical one.
  if (`/publications/${safeDecode(key)}` !== path) permanentRedirect({ href: path, locale });
  // Harvested full-text URLs are not validated upstream: only http(s) links are rendered.
  const fullTextUrl = safeHttpUrl(work.url);

  const [t, tq, format, site] = await Promise.all([
    getTranslations("portal"),
    getTranslations("portal.relation"),
    getFormatter(),
    getSiteInfo(),
  ]);
  const original = originalText(work.title);
  const otherTitles = translations(work.title);
  const localTitle = otherTitles.find((x) => x.lang === locale);
  const abstract = contentIn(work.abstract, locale);
  const keywords = (work.keywords ?? []).filter((k): k is string => typeof k === "string" && k.trim() !== "");
  const authors = [...work.authors].sort((a, b) => a.position - b.position);
  const doi = doiOf(work);
  const open = work.openAccess ? OPEN_STATUSES.has(work.openAccess) : false;
  const { first, last } = pageRange(work.pages);
  const pubDate = toDate(typeof work.publicationDate === "string" ? work.publicationDate : null);
  const crumbs = [
    { name: t("home"), path: "/" },
    { name: t("publicationsTitle"), path: "/publications" },
    { name: original?.text ?? t("untitled"), path },
  ];

  const firstInternal = authors.find((a) => a.researcherSlug);
  const related =
    work.relations.length === 0 && firstInternal?.researcherSlug
      ? await optional(() =>
          publicApi.publications({ researcher: firstInternal.researcherSlug ?? "", locale, page: 0, size: 6 }),
        )
      : null;
  const moreByAuthor = related?.items.filter((w) => w.publicId !== work.publicId).slice(0, 5) ?? [];

  const venueLd = work.venueName
    ? compact({
        "@type": work.issue ? "PublicationIssue" : work.volume ? "PublicationVolume" : "Periodical",
        ...(work.issue
          ? {
              issueNumber: work.issue,
              isPartOf: work.volume
                ? { "@type": "PublicationVolume", volumeNumber: work.volume, isPartOf: { "@type": "Periodical", name: work.venueName } }
                : { "@type": "Periodical", name: work.venueName },
            }
          : work.volume
            ? { volumeNumber: work.volume, isPartOf: { "@type": "Periodical", name: work.venueName } }
            : { name: work.venueName }),
      })
    : undefined;

  const workLd = compact({
    "@context": "https://schema.org",
    "@type": schemaTypeOf(work.publicationType),
    "@id": absoluteUrl(site, `/${site.defaultLocale}${path}`),
    url: absoluteUrl(site, `/${locale}${path}`),
    headline: original ? original.text.slice(0, 110) : undefined,
    name: original?.text,
    alternateName: otherTitles.map((x) => x.text),
    inLanguage: work.language ?? original?.lang,
    author: authors.map((a) =>
      compact({
        "@type": "Person",
        name: a.name,
        url: a.researcherSlug ? absoluteUrl(site, `/${locale}/researchers/${a.researcherSlug}`) : undefined,
        sameAs: a.orcid ? [`https://orcid.org/${a.orcid}`] : undefined,
        affiliation: a.researcherSlug ? institutionJsonLd(site, locale) : undefined,
      }),
    ),
    datePublished: pubDate ? pubDate.toISOString().slice(0, 10) : work.year ? String(work.year) : undefined,
    dateModified: toIsoInstant(work.updatedAt) ?? undefined,
    isPartOf: venueLd,
    pageStart: first ?? undefined,
    pageEnd: last ?? undefined,
    pagination: work.pages ?? undefined,
    identifier: doi ? { "@type": "PropertyValue", propertyID: "DOI", value: doi } : undefined,
    sameAs: doi ? [`https://doi.org/${doi}`] : undefined,
    abstract: abstract?.text,
    keywords: keywords.length ? keywords.join(", ") : undefined,
    isAccessibleForFree: work.openAccess ? open : undefined,
    publisher: work.publisher ? { "@type": "Organization", name: work.publisher } : undefined,
    sourceOrganization: institutionJsonLd(site, locale),
  });

  return (
    <Container className="flex flex-col gap-8 py-10">
      <JsonLd data={[workLd, breadcrumbJsonLd(site, locale, crumbs)]} />
      <Breadcrumbs items={crumbs} />

      <article className="grid gap-10 lg:grid-cols-[minmax(0,2fr)_minmax(0,1fr)]" aria-labelledby="work-title">
        <div className="flex min-w-0 flex-col gap-8">
          <header className="flex flex-col gap-4 border-b border-border pb-6">
            <div className="flex flex-wrap items-center gap-2">
              {work.typeLabel ? <Badge variant="outline">{work.typeLabel}</Badge> : null}
              {open ? (
                <Badge variant="success">
                  <LockOpen aria-hidden="true" />
                  {work.openAccessLabel ?? t("openAccess")}
                </Badge>
              ) : null}
              {work.peerReviewed ? <Badge variant="neutral">{t("peerReviewed")}</Badge> : null}
              {work.indexes.map((ix) => (
                <Badge key={ix.code} variant="accent">
                  {ix.label ?? ix.code}
                </Badge>
              ))}
            </div>
            <h1 id="work-title" lang={original?.lang} className="font-serif text-2xl leading-snug font-semibold sm:text-3xl">
              {original?.text ?? t("untitled")}
            </h1>
            {otherTitles.length > 0 ? (
              <details className="group rounded-md border border-border bg-surface-2/60 px-4 py-2 text-sm" open={!!localTitle}>
                <summary className="cursor-pointer font-medium text-accent">
                  {t("titleTranslations", { count: otherTitles.length })}
                </summary>
                <dl className="mt-2 flex flex-col gap-2">
                  {otherTitles.map((x) => (
                    <div key={x.lang} className="flex flex-col">
                      <dt className="text-xs text-muted">{languageName(x.lang, locale)}</dt>
                      <dd lang={x.lang} className="font-serif text-base">
                        {x.text}
                      </dd>
                    </div>
                  ))}
                </dl>
              </details>
            ) : null}
            {work.isRetracted ? (
              <p className="flex items-start gap-2 rounded-md border border-danger/30 bg-danger-soft px-3 py-2 text-sm font-medium" role="note">
                <AlertTriangle className="mt-0.5 size-4 shrink-0 text-danger" aria-hidden="true" />
                {t("retracted")}
              </p>
            ) : null}
            <section aria-labelledby="authors-title">
              <h2 id="authors-title" className="sr-only">
                {t("authors")}
              </h2>
              <ol className="flex flex-wrap gap-x-1 gap-y-1 text-base leading-7">
                {authors.map((a, i) => (
                  <li key={`${a.position}-${a.name}`}>
                    {a.researcherSlug ? (
                      <Link href={`/researchers/${a.researcherSlug}`} className="font-medium text-accent hover:underline">
                        {a.name}
                      </Link>
                    ) : (
                      <span>{a.name}</span>
                    )}
                    {a.orcid ? (
                      <a href={`https://orcid.org/${a.orcid}`} rel="noopener noreferrer" className="ms-1 align-super text-[0.65rem] font-semibold text-success hover:underline" aria-label={t("orcidOf", { name: a.name })}>
                        {"iD"}
                      </a>
                    ) : null}
                    {a.corresponding ? (
                      <span className="ms-0.5 text-muted" title={t("correspondingAuthor")}>
                        *<span className="sr-only">{` (${t("correspondingAuthor")})`}</span>
                      </span>
                    ) : null}
                    {i < authors.length - 1 ? <span aria-hidden="true">{";"}</span> : null}
                  </li>
                ))}
              </ol>
            </section>
            <p className="text-sm text-muted">
              {[
                work.venueName ? <cite key="v" className="font-medium text-fg not-italic">{work.venueName}</cite> : null,
                work.volume ? t("volume", { value: work.volume }) : null,
                work.issue ? t("issue", { value: work.issue }) : null,
                work.pages ? t("pages", { value: work.pages }) : null,
                pubDate ? format.dateTime(pubDate, { dateStyle: "long", timeZone: "UTC" }) : work.year ? String(work.year) : null,
              ]
                .filter(Boolean)
                .flatMap((part, i) => (i === 0 ? [part] : [<span key={`s${i}`} aria-hidden="true">{" · "}</span>, part]))}
            </p>
          </header>

          {abstract ? (
            <section aria-labelledby="abstract-title" className="flex flex-col gap-3">
              <h2 id="abstract-title" className="font-serif text-xl font-semibold">
                {t("abstract")}
              </h2>
              <div lang={abstract.lang} className="flex flex-col gap-3 leading-7">
                {abstract.text.split(/\n{2,}/).map((para, i) => (
                  <p key={i}>{para}</p>
                ))}
              </div>
              {abstract.fallback ? (
                <p className="text-xs text-muted">{t("shownInLanguage", { language: languageName(abstract.lang, locale) })}</p>
              ) : null}
            </section>
          ) : null}

          {keywords.length > 0 ? (
            <section aria-labelledby="keywords-title" className="flex flex-col gap-3">
              <h2 id="keywords-title" className="font-serif text-xl font-semibold">
                {t("keywords")}
              </h2>
              <ul className="flex flex-wrap gap-2">
                {keywords.map((k) => (
                  <li key={k}>
                    <Link
                      href={`/publications?q=${encodeURIComponent(k)}`}
                      rel="nofollow"
                      className="inline-flex rounded-full border border-border bg-surface px-3 py-1 text-sm hover:border-accent hover:text-accent"
                    >
                      {k}
                    </Link>
                  </li>
                ))}
              </ul>
            </section>
          ) : null}

          {work.relations.length > 0 ? (
            <section aria-labelledby="related-title" className="flex flex-col gap-3">
              <h2 id="related-title" className="font-serif text-xl font-semibold">
                {t("relatedWorks")}
              </h2>
              <ul className="flex flex-col gap-2">
                {work.relations.map((r) => (
                  <li key={`${r.kind}-${r.targetPublicId}`} className="text-sm">
                    <span className="text-muted">{isRelationKind(r.kind) ? tq(r.kind) : r.kind}: </span>
                    <Link href={`/publications/${r.targetPublicId}`} className="font-medium text-accent hover:underline">
                      {r.targetTitle ?? r.targetPublicId}
                    </Link>
                  </li>
                ))}
              </ul>
            </section>
          ) : moreByAuthor.length > 0 && firstInternal ? (
            <section aria-labelledby="related-title" className="flex flex-col gap-1">
              <h2 id="related-title" className="font-serif text-xl font-semibold">
                {t("moreByAuthor", { name: firstInternal.name })}
              </h2>
              <WorkList works={moreByAuthor} />
            </section>
          ) : null}
        </div>

        <aside className="flex min-w-0 flex-col gap-8" aria-label={t("workDetails")}>
          {work.identifiers.length > 0 || fullTextUrl ? (
            <section aria-labelledby="ids-title" className="flex flex-col gap-3">
              <h2 id="ids-title" className="font-serif text-lg font-semibold">
                {t("identifiers")}
              </h2>
              <dl className="flex flex-col gap-2 text-sm">
                {work.identifiers.map((i) => {
                  const url = workIdentifierUrl(i.scheme, i.value);
                  return (
                    <div key={`${i.scheme}-${i.value}`} className="flex flex-wrap items-baseline justify-between gap-x-3">
                      <dt className="text-muted">{schemeLabel(i.scheme)}</dt>
                      <dd className="min-w-0 font-mono text-xs break-all">
                        {url ? (
                          <a href={url} rel="noopener noreferrer" className="text-accent hover:underline">
                            {i.value}
                          </a>
                        ) : (
                          i.value
                        )}
                      </dd>
                    </div>
                  );
                })}
                {fullTextUrl ? (
                  <div className="flex flex-wrap items-baseline justify-between gap-x-3">
                    <dt className="text-muted">{t("fullTextLink")}</dt>
                    <dd>
                      <a href={fullTextUrl} rel="noopener noreferrer" className="inline-flex items-center gap-1 text-accent hover:underline">
                        {t("openLink")}
                        <ExternalLink className="size-3" aria-hidden="true" />
                        <span className="sr-only">{t("opensExternal")}</span>
                      </a>
                    </dd>
                  </div>
                ) : null}
              </dl>
            </section>
          ) : null}

          {work.citations.length > 0 ? (
            <section aria-labelledby="citations-title" className="flex flex-col gap-3">
              <div className="flex flex-col gap-1">
                <h2 id="citations-title" className="font-serif text-lg font-semibold">
                  {t("citations")}
                </h2>
                <p className="text-xs text-muted">{t("citationsNote")}</p>
              </div>
              <ul className="grid grid-cols-2 gap-3">
                {work.citations.map((c) => {
                  const date = toDate(c.updatedAt);
                  return (
                    <li key={c.source} className="flex flex-col gap-1 rounded-lg border border-border bg-surface p-3 shadow-card">
                      <span className="text-xs font-medium text-muted">{sourceName(c.source)}</span>
                      <span className="font-serif text-2xl font-semibold tabular-nums">{format.number(c.citations ?? 0)}</span>
                      {date ? (
                        <span className="text-xs text-muted">{t("asOf", { date: format.dateTime(date, { dateStyle: "medium" }) })}</span>
                      ) : null}
                    </li>
                  );
                })}
              </ul>
            </section>
          ) : null}

          {work.quartiles.length > 0 ? (
            <section aria-labelledby="quartiles-title" className="flex flex-col gap-3">
              <h2 id="quartiles-title" className="font-serif text-lg font-semibold">
                {t("quartiles")}
              </h2>
              <ul className="flex flex-col gap-2">
                {work.quartiles.map((q) => (
                  <li key={q.source} className="flex flex-col gap-1 rounded-md border border-border px-3 py-2 text-sm">
                    <div className="flex items-center justify-between gap-3">
                      <span>
                        {sourceName(q.source)}
                        {q.metricYear ? <span className="text-muted">{` · ${q.metricYear}`}</span> : null}
                      </span>
                      <Badge variant={q.bestQuartile === "Q1" ? "success" : "neutral"}>{q.bestQuartile}</Badge>
                    </div>
                    {q.proxyYear ? <p className="text-xs text-muted">{t("proxyYearNote", { year: q.metricYear ?? "—" })}</p> : null}
                  </li>
                ))}
              </ul>
            </section>
          ) : null}

          {work.language || original ? (
            <dl className="flex flex-col gap-2 text-sm">
              <div className="flex justify-between gap-3">
                <dt className="text-muted">{t("language")}</dt>
                <dd>{languageName(work.language ?? original?.lang, locale)}</dd>
              </div>
            </dl>
          ) : null}
        </aside>
      </article>
    </Container>
  );
}
