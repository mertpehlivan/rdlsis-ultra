import { optional, publicApi } from "@/lib/public/api";
import { getSiteInfo } from "@/lib/public/seo";
import { SITEMAP_KINDS, SITEMAP_PAGE_SIZE, sitemapIndex, xmlResponse } from "@/lib/public/sitemap";

export const revalidate = 300;

/** Sitemap index (PLAN §12): static pages + per-kind pages of 10 000 entries from the API. */
export async function GET(): Promise<Response> {
  const [site, counts] = await Promise.all([getSiteInfo(), optional(() => publicApi.sitemapCounts())]);
  const locations = [{ loc: `${site.baseUrl}/sitemaps/static.xml` }];
  for (const kind of SITEMAP_KINDS) {
    const count = Number(counts?.[kind] ?? 0);
    const pages = Math.ceil(count / SITEMAP_PAGE_SIZE);
    for (let i = 0; i < pages; i++) locations.push({ loc: `${site.baseUrl}/sitemaps/${kind}-${i}.xml` });
  }
  return xmlResponse(sitemapIndex(locations));
}
