import { Building2 } from "lucide-react";
import type { Metadata } from "next";
import { getTranslations, setRequestLocale } from "next-intl/server";
import { Breadcrumbs } from "@/components/public/breadcrumbs";
import { JsonLd } from "@/components/public/json-ld";
import { Container } from "@/components/public/section";
import { EmptyState } from "@/components/ui/empty-state";
import { Link } from "@/i18n/navigation";
import type { AppLocale } from "@/i18n/routing";
import { publicApi, requiredAtRuntime } from "@/lib/public/api";
import { breadcrumbJsonLd, getSiteInfo, pageMetadata } from "@/lib/public/seo";
import type { UnitRow } from "@/lib/public/types";

export const revalidate = 300;

export async function generateMetadata({ params }: { params: Promise<{ locale: AppLocale }> }): Promise<Metadata> {
  const { locale } = await params;
  const t = await getTranslations({ locale, namespace: "portal" });
  const site = await getSiteInfo();
  return pageMetadata({
    locale,
    path: "/units",
    title: t("unitsTitle"),
    description: t("unitsDescription", { institution: site.institutionName(locale) }),
  });
}

interface Node {
  unit: UnitRow;
  children: Node[];
}

function buildTree(units: UnitRow[]): Node[] {
  const nodes = new Map(units.map((u) => [u.slug, { unit: u, children: [] as Node[] }]));
  const roots: Node[] = [];
  for (const node of nodes.values()) {
    const parent = node.unit.parentSlug ? nodes.get(node.unit.parentSlug) : undefined;
    if (parent) parent.children.push(node);
    else roots.push(node);
  }
  return roots;
}

async function Tree({ nodes, depth }: { nodes: Node[]; depth: number }) {
  const t = await getTranslations("portal");
  return (
    <ul className={depth === 0 ? "flex flex-col gap-4" : "mt-2 flex flex-col gap-1.5 border-s border-border ps-4"}>
      {nodes.map(({ unit, children }) => (
        <li key={unit.slug} className={depth === 0 ? "rounded-lg border border-border bg-surface p-4 shadow-card" : undefined}>
          <div className="flex flex-wrap items-baseline justify-between gap-x-3 gap-y-1">
            <Link
              href={`/units/${unit.slug}`}
              className={depth === 0 ? "font-serif text-lg font-semibold hover:text-accent" : "font-medium hover:text-accent hover:underline"}
            >
              {unit.name ?? unit.slug}
            </Link>
            <span className="text-xs text-muted">
              {unit.typeLabel ? `${unit.typeLabel} · ` : ""}
              {t("researcherCount", { count: unit.researchers })}
            </span>
          </div>
          {children.length > 0 ? <Tree nodes={children} depth={depth + 1} /> : null}
        </li>
      ))}
    </ul>
  );
}

export default async function UnitsPage({ params }: { params: Promise<{ locale: AppLocale }> }) {
  const { locale } = await params;
  setRequestLocale(locale);
  const t = await getTranslations("portal");
  const [units, site] = await Promise.all([requiredAtRuntime(() => publicApi.units(locale), []), getSiteInfo()]);
  const crumbs = [
    { name: t("home"), path: "/" },
    { name: t("unitsTitle"), path: "/units" },
  ];
  const roots = buildTree(units);
  // A single root (the institution itself) is shown as the frame; its children are the top level.
  const top = roots.length === 1 && roots[0] ? roots[0].children : roots;

  return (
    <Container className="flex flex-col gap-8 py-10">
      <JsonLd data={breadcrumbJsonLd(site, locale, crumbs)} />
      <Breadcrumbs items={crumbs} />
      <header className="flex flex-col gap-2 border-b border-border pb-6">
        <h1 className="font-serif text-3xl font-semibold sm:text-4xl">{t("unitsTitle")}</h1>
        <p className="max-w-3xl text-muted">{t("unitsLead")}</p>
        {roots.length === 1 && roots[0] ? (
          <p className="text-sm">
            <Link href={`/units/${roots[0].unit.slug}`} className="font-medium text-accent hover:underline">
              {roots[0].unit.name ?? roots[0].unit.slug}
            </Link>
          </p>
        ) : null}
      </header>
      {top.length === 0 ? <EmptyState icon={Building2} title={t("noUnits")} /> : <Tree nodes={top} depth={0} />}
    </Container>
  );
}
