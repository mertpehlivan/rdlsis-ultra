"use client";

import { useQuery } from "@tanstack/react-query";
import { ExternalLink, FilePlus2, FileText, Pencil } from "lucide-react";
import { useLocale, useTranslations } from "next-intl";
import { useState } from "react";
import { Badge } from "@/components/ui/badge";
import { Button } from "@/components/ui/button";
import { Callout } from "@/components/ui/callout";
import { DataTable, type Column } from "@/components/ui/data-table";
import { EmptyState } from "@/components/ui/empty-state";
import { Tabs, TabsContent, TabsList, TabsTrigger } from "@/components/ui/tabs";
import { Link } from "@/i18n/navigation";
import { publicSiteAdminApi } from "@/lib/api/endpoints";
import { resolveText } from "@/lib/localized";
import { CMS_KINDS, type CmsKind, type CmsPage } from "@/lib/public/types";
import { useInstant } from "@/lib/use-format";
import { useProblemMessage } from "@/lib/use-messages";
import { CMS_PAGES_KEY, KIND_KEYS, pageState, type PageState } from "./cms-shared";

const STATE_VARIANT: Record<PageState, "neutral" | "success" | "warning" | "outline"> = {
  draft: "outline",
  scheduled: "warning",
  live: "success",
  expired: "neutral",
};

/** CMS content grouped by kind: pages, home blocks, FAQ entries and announcements. */
export function CmsAdmin() {
  const t = useTranslations("publicsite");
  const locale = useLocale();
  const instant = useInstant();
  const problem = useProblemMessage();
  const [kind, setKind] = useState<CmsKind>("PAGE");
  const pages = useQuery({ queryKey: CMS_PAGES_KEY, queryFn: publicSiteAdminApi.pages });

  const columns: Column<CmsPage>[] = [
    {
      id: "title",
      header: t("colTitle"),
      sortValue: (p) => resolveText(p.title, locale),
      cell: (p) => (
        <Link href={`/panel/admin/publicsite/pages/${p.id}`} className="font-medium text-accent hover:underline">
          {resolveText(p.title, locale) || p.slug}
        </Link>
      ),
    },
    { id: "slug", header: t("colSlug"), hideBelow: "md", cell: (p) => <code className="font-mono text-xs">{p.slug}</code> },
    {
      id: "state",
      header: t("colState"),
      sortValue: (p) => pageState(p),
      cell: (p) => {
        const s = pageState(p);
        return <Badge variant={STATE_VARIANT[s]}>{t(`state.${s}`)}</Badge>;
      },
    },
    { id: "order", header: t("colOrder"), hideBelow: "lg", sortValue: (p) => p.sortOrder, cell: (p) => p.sortOrder },
    {
      id: "updated",
      header: t("colUpdated"),
      hideBelow: "md",
      sortValue: (p) => p.updatedAt ?? "",
      cell: (p) => <span className="whitespace-nowrap">{instant(p.updatedAt)}</span>,
    },
  ];

  if (pages.isError) return <Callout variant="danger">{problem(pages.error)}</Callout>;
  const all = pages.data ?? [];

  return (
    <Tabs value={kind} onValueChange={(v) => setKind(v as CmsKind)} className="flex flex-col gap-4">
      <div className="flex flex-wrap items-center justify-between gap-3">
        <TabsList aria-label={t("kindTabs")} className="flex-wrap">
          {CMS_KINDS.map((k) => (
            <TabsTrigger key={k} value={k}>
              {t(KIND_KEYS[k])}
              <span className="rounded-full bg-surface-3 px-1.5 text-xs tabular-nums">{all.filter((p) => p.kind === k).length}</span>
            </TabsTrigger>
          ))}
        </TabsList>
        <Button asChild>
          <Link href={`/panel/admin/publicsite/pages/new?kind=${kind}`}>
            <FilePlus2 aria-hidden="true" />
            {t("newContent")}
          </Link>
        </Button>
      </div>
      {CMS_KINDS.map((k) => (
        <TabsContent key={k} value={k} className="mt-0 flex flex-col gap-3">
          <p className="text-sm text-muted">{t(`kindHint.${k}`)}</p>
          <DataTable
            caption={t(KIND_KEYS[k])}
            columns={columns}
            rows={pages.isPending ? undefined : all.filter((p) => p.kind === k)}
            getRowId={(p) => p.id}
            loading={pages.isPending}
            empty={<EmptyState icon={FileText} title={t("emptyKind")} description={t("emptyKindHint")} />}
            rowActions={(p) => (
              <div className="flex items-center justify-end gap-1">
                {p.kind === "PAGE" && pageState(p) === "live" ? (
                  <Button asChild variant="ghost" size="icon-sm">
                    <a href={`/${locale}/pages/${p.slug}`} target="_blank" rel="noopener" aria-label={t("viewOnSite", { title: resolveText(p.title, locale) || p.slug })}>
                      <ExternalLink aria-hidden="true" />
                    </a>
                  </Button>
                ) : null}
                <Button asChild variant="ghost" size="icon-sm">
                  <Link href={`/panel/admin/publicsite/pages/${p.id}`} aria-label={t("editContent", { title: resolveText(p.title, locale) || p.slug })}>
                    <Pencil aria-hidden="true" />
                  </Link>
                </Button>
              </div>
            )}
          />
        </TabsContent>
      ))}
    </Tabs>
  );
}
