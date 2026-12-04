import type { Metadata } from "next";
import { cache } from "react";
import { isAppLocale, routing, type AppLocale } from "@/i18n/routing";
import { getPublicConfig } from "@/lib/api/public-config";
import { resolveText } from "@/lib/localized";
import { safeHttpUrl } from "@/lib/safe-url";

/** Open Graph locale codes (British English per the glossary's style rules). */
const OG_LOCALE: Record<AppLocale, string> = { tr: "tr_TR", en: "en_GB", az: "az_AZ" };

export interface SiteInfo {
  /** Absolute origin without a trailing slash, e.g. https://research.example.edu */
  baseUrl: string;
  /** Locales the portal publishes (institution setting), default first. */
  locales: AppLocale[];
  defaultLocale: AppLocale;
  institutionName: (locale: string) => string;
  logoUrl: string | null;
  rorId: string | null;
  contactEmail: string | null;
}

function cleanBase(url: string | null | undefined): string | null {
  if (!url || !/^https?:\/\//.test(url)) return null;
  return url.replace(/\/+$/, "");
}

/** Public base URL (institution setting → PUBLIC_BASE_URL → localhost) and published locales. */
export const getSiteInfo = cache(async (): Promise<SiteInfo> => {
  const config = await getPublicConfig();
  const inst = config?.institution ?? null;
  const baseUrl =
    cleanBase(inst?.publicBaseUrl) ?? cleanBase(process.env.PUBLIC_BASE_URL) ?? "http://localhost:3000";
  const supported = (config?.supportedLocales ?? routing.locales).filter(isAppLocale);
  const defaultLocale = isAppLocale(inst?.defaultLocale) ? inst.defaultLocale : routing.defaultLocale;
  const locales = supported.length ? supported : [...routing.locales];
  return {
    baseUrl,
    locales: locales.includes(defaultLocale) ? locales : [defaultLocale, ...locales],
    defaultLocale,
    institutionName: (locale) => (inst ? resolveText(inst.name, locale, inst.fallbackChain) : "RDL Ultra"),
    logoUrl: inst?.logoUrl ?? null,
    rorId: inst?.rorId ?? null,
    contactEmail: inst?.contactEmail ?? null,
  };
});

export function rorUrl(rorId: string | null | undefined): string | null {
  if (!rorId) return null;
  return safeHttpUrl(rorId.startsWith("https://") ? rorId : `https://ror.org/${rorId}`);
}

export function absoluteUrl(site: SiteInfo, path: string): string {
  if (/^https?:\/\//.test(path)) return path;
  return `${site.baseUrl}${path.startsWith("/") ? path : `/${path}`}`;
}

/** "/{locale}{path}" for every published locale plus x-default (the institution's default language). */
export function languageAlternates(site: SiteInfo, path: string): Record<string, string> {
  const languages: Record<string, string> = {};
  for (const l of site.locales) languages[l] = `/${l}${path}`;
  languages["x-default"] = `/${site.defaultLocale}${path}`;
  return languages;
}

export interface PageSeo {
  locale: AppLocale;
  /** Locale-less path ("/researchers/jane-doe"); "" for the home page. */
  path: string;
  title: string | { absolute: string };
  description?: string;
  type?: "website" | "profile" | "article";
  /** Query string kept in the canonical (e.g. "?page=2" on paged lists). */
  canonicalQuery?: string;
  noindex?: boolean;
  /** Extra <meta name> tags (Highwire citation_*). Arrays render one tag per value, in order. */
  other?: Record<string, string | number | (string | number)[]>;
  image?: string | null;
}

/** Title, description, canonical, hreflang alternates, Open Graph and Twitter for a portal page. */
export async function pageMetadata(seo: PageSeo): Promise<Metadata> {
  const site = await getSiteInfo();
  const canonical = `/${seo.locale}${seo.path}${seo.canonicalQuery ?? ""}`;
  const plainTitle = typeof seo.title === "string" ? seo.title : seo.title.absolute;
  const image = seo.image ?? site.logoUrl;
  return {
    title: seo.title,
    description: seo.description || undefined,
    alternates: { canonical, languages: seo.canonicalQuery ? undefined : languageAlternates(site, seo.path) },
    robots: seo.noindex ? { index: false, follow: true } : undefined,
    openGraph: {
      type: seo.type === "profile" ? "profile" : seo.type === "article" ? "article" : "website",
      url: canonical,
      title: plainTitle,
      description: seo.description || undefined,
      siteName: site.institutionName(seo.locale),
      locale: OG_LOCALE[seo.locale],
      alternateLocale: site.locales.filter((l) => l !== seo.locale).map((l) => OG_LOCALE[l]),
      images: image ? [{ url: image }] : undefined,
    },
    twitter: {
      card: "summary",
      title: plainTitle,
      description: seo.description || undefined,
    },
    other: seo.other,
  };
}

/* ---------- JSON-LD ---------- */

export type JsonLd = Record<string, unknown>;

/** JSON for a <script type="application/ld+json">: `<`, `>`, `&` and line separators are escaped (XSS-safe). */
export function serializeJsonLd(data: JsonLd | JsonLd[]): string {
  return JSON.stringify(data)
    .replace(/</g, "\\u003c")
    .replace(/>/g, "\\u003e")
    .replace(/&/g, "\\u0026")
    .replace(/\u2028/g, "\\u2028")
    .replace(/\u2029/g, "\\u2029");
}

/** Drops null, undefined, empty strings and empty arrays so JSON-LD stays valid and compact. */
export function compact<T extends JsonLd>(obj: T): T {
  const out: JsonLd = {};
  for (const [k, v] of Object.entries(obj)) {
    if (v === null || v === undefined || v === "") continue;
    if (Array.isArray(v) && v.length === 0) continue;
    out[k] = v;
  }
  return out as T;
}

/** BreadcrumbList for locale-less crumb paths ("/" = home). */
export function breadcrumbJsonLd(site: SiteInfo, locale: string, items: { name: string; path: string }[]): JsonLd {
  return {
    "@context": "https://schema.org",
    "@type": "BreadcrumbList",
    itemListElement: items.map((item, i) => ({
      "@type": "ListItem",
      position: i + 1,
      name: item.name,
      item: absoluteUrl(site, `/${locale}${item.path === "/" ? "" : item.path}`),
    })),
  };
}

export function institutionJsonLd(site: SiteInfo, locale: string): JsonLd {
  return compact({
    "@type": "CollegeOrUniversity",
    name: site.institutionName(locale),
    url: absoluteUrl(site, `/${locale}`),
    logo: site.logoUrl ? absoluteUrl(site, site.logoUrl) : undefined,
    sameAs: rorUrl(site.rorId) ? [rorUrl(site.rorId)] : undefined,
    email: site.contactEmail ?? undefined,
  });
}
