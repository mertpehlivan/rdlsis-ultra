import { notFound } from "next/navigation";
import { optional, publicApi } from "@/lib/public/api";
import { getSiteInfo } from "@/lib/public/seo";
import { urlSet, xmlResponse } from "@/lib/public/sitemap";
import type { SitemapKind } from "@/lib/public/types";

export const revalidate = 300;

const NAME = /^(static|researchers|publications|units)(?:-(\d{1,4}))?\.xml$/;

/** /sitemaps/static.xml and /sitemaps/{researchers|publications|units}-{page}.xml */
export async function GET(_request: Request, { params }: { params: Promise<{ name: string }> }): Promise<Response> {
  const { name } = await params;
  const m = NAME.exec(name);
  if (!m) notFound();
  const site = await getSiteInfo();
  if (m[1] === "static") {
    const pages = (await optional(() => publicApi.pages("PAGE"))) ?? [];
    return xmlResponse(
      urlSet(site, [
        { path: "" },
        { path: "/researchers" },
        { path: "/publications" },
        { path: "/units" },
        ...pages.map((p) => ({ path: `/pages/${p.slug}`, lastModified: p.updatedAt })),
      ]),
    );
  }
  if (m[2] === undefined) notFound();
  const entries = await publicApi.sitemap(m[1] as SitemapKind, Number(m[2]));
  return xmlResponse(urlSet(site, entries));
}
