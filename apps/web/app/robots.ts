import type { MetadataRoute } from "next";
import { getSiteInfo } from "@/lib/public/seo";

export const revalidate = 300;

/**
 * Panel, auth, setup and the API are never crawled (PLAN §12). Search result pages stay
 * crawlable but carry `noindex` (a disallow would hide that tag from crawlers).
 */
export default async function robots(): Promise<MetadataRoute.Robots> {
  const site = await getSiteInfo();
  return {
    rules: [
      {
        userAgent: "*",
        allow: "/",
        disallow: ["/api/", "/*/panel", "/*/auth", "/*/setup"],
      },
    ],
    sitemap: `${site.baseUrl}/sitemap.xml`,
  };
}
