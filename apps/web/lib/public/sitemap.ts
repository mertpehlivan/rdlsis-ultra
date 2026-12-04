import type { SiteInfo } from "./seo";
import { toIsoInstant } from "./text";
import type { SitemapKind, Timestamp } from "./types";

/** Entries per backend sitemap page (PublicController: 10 000); × locales stays under the 50 000 limit. */
export const SITEMAP_PAGE_SIZE = 10_000;
export const SITEMAP_KINDS: readonly SitemapKind[] = ["researchers", "publications", "units"];

function esc(value: string): string {
  return value.replace(/&/g, "&amp;").replace(/</g, "&lt;").replace(/>/g, "&gt;").replace(/"/g, "&quot;").replace(/'/g, "&apos;");
}

export function xmlResponse(body: string): Response {
  return new Response(body, {
    headers: {
      "Content-Type": "application/xml; charset=utf-8",
      "Cache-Control": "public, max-age=300, s-maxage=300, stale-while-revalidate=600",
    },
  });
}

export function sitemapIndex(locations: { loc: string; lastmod?: string | null }[]): string {
  const items = locations
    .map((l) => `<sitemap><loc>${esc(l.loc)}</loc>${l.lastmod ? `<lastmod>${esc(l.lastmod)}</lastmod>` : ""}</sitemap>`)
    .join("\n");
  return `<?xml version="1.0" encoding="UTF-8"?>\n<sitemapindex xmlns="http://www.sitemaps.org/schemas/sitemap/0.9">\n${items}\n</sitemapindex>\n`;
}

/**
 * One <url> per published locale, each listing every language version (hreflang) and the
 * x-default (institution default language) as recommended for multilingual sites.
 */
export function urlSet(site: SiteInfo, entries: { path: string; lastModified?: Timestamp | null }[]): string {
  const urls: string[] = [];
  for (const e of entries) {
    const path = e.path === "" || e.path.startsWith("/") ? e.path : `/${e.path}`;
    const lastmod = toIsoInstant(e.lastModified ?? null);
    const alternates = [
      ...site.locales.map((l) => `<xhtml:link rel="alternate" hreflang="${l}" href="${esc(`${site.baseUrl}/${l}${path}`)}"/>`),
      `<xhtml:link rel="alternate" hreflang="x-default" href="${esc(`${site.baseUrl}/${site.defaultLocale}${path}`)}"/>`,
    ].join("");
    for (const l of site.locales) {
      urls.push(
        `<url><loc>${esc(`${site.baseUrl}/${l}${path}`)}</loc>${lastmod ? `<lastmod>${lastmod}</lastmod>` : ""}${alternates}</url>`,
      );
    }
  }
  return `<?xml version="1.0" encoding="UTF-8"?>\n<urlset xmlns="http://www.sitemaps.org/schemas/sitemap/0.9" xmlns:xhtml="http://www.w3.org/1999/xhtml">\n${urls.join("\n")}\n</urlset>\n`;
}
