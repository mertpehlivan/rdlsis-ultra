"use client";

import { ArrowRight, FileStack, Plus } from "lucide-react";
import { useLocale, useTranslations } from "next-intl";
import { useMemo, useState } from "react";
import { Badge } from "@/components/ui/badge";
import { Button } from "@/components/ui/button";
import { Callout } from "@/components/ui/callout";
import { EmptyState } from "@/components/ui/empty-state";
import { Skeleton } from "@/components/ui/skeleton";
import { Tabs, TabsContent, TabsList, TabsTrigger } from "@/components/ui/tabs";
import { Link } from "@/i18n/navigation";
import type { LocaleCode } from "@/lib/api/types";
import { resolveText } from "@/lib/localized";
import { useProblemMessage } from "@/lib/use-messages";
import { CatalogPanel } from "./catalog-panel";
import { CreateTypeDialog } from "./create-type-dialog";
import { useGroupLabel } from "./labels";
import { PackagesPanel } from "./packages-panel";
import { groupTypes, useRecordGroups, useRecordTypes } from "./types-query";

export function FormsAdmin({ requiredLocales, region }: { requiredLocales: readonly LocaleCode[]; region: "TR" | "AZ" }) {
  const t = useTranslations("forms");
  const [tab, setTab] = useState("types");
  return (
    <Tabs value={tab} onValueChange={setTab}>
      <TabsList aria-label={t("sectionsLabel")}>
        <TabsTrigger value="types">{t("tabTypes")}</TabsTrigger>
        <TabsTrigger value="catalog">{t("tabCatalog")}</TabsTrigger>
        <TabsTrigger value="packages">{t("tabPackages")}</TabsTrigger>
      </TabsList>
      <TabsContent value="types" className="mt-5">
        <TypesList requiredLocales={requiredLocales} />
      </TabsContent>
      <TabsContent value="catalog" className="mt-5">
        <CatalogPanel defaultRegion={region} />
      </TabsContent>
      <TabsContent value="packages" className="mt-5">
        <PackagesPanel />
      </TabsContent>
    </Tabs>
  );
}

function TypesList({ requiredLocales }: { requiredLocales: readonly LocaleCode[] }) {
  const t = useTranslations("forms");
  const tk = useTranslations("forms.coreKind");
  const locale = useLocale();
  const problem = useProblemMessage();
  const groupLabel = useGroupLabel();
  const types = useRecordTypes();
  const [creating, setCreating] = useState(false);
  const recordGroups = useRecordGroups();
  const groups = useMemo(() => groupTypes(types.data ?? [], recordGroups.data), [types.data, recordGroups.data]);

  return (
    <div className="flex flex-col gap-5">
      <div className="flex flex-col gap-3 sm:flex-row sm:items-center sm:justify-between">
        <p className="max-w-3xl text-sm text-muted">{t("typesIntro")}</p>
        <Button onClick={() => setCreating(true)}>
          <Plus aria-hidden="true" />
          {t("newType")}
        </Button>
      </div>
      {types.isError ? <Callout variant="danger">{problem(types.error)}</Callout> : null}
      {types.isPending ? (
        <div className="flex flex-col gap-3" aria-busy="true">
          {Array.from({ length: 6 }, (_, i) => (
            <Skeleton key={i} className="h-14" />
          ))}
        </div>
      ) : groups.length === 0 ? (
        <div className="rounded-lg border border-border bg-surface">
          <EmptyState icon={FileStack} title={t("noTypesTitle")} description={t("noTypesBody")} />
        </div>
      ) : (
        groups.map((g) => (
          <section key={g.group} aria-labelledby={`group-${g.group}`} className="flex flex-col gap-2">
            <h2 id={`group-${g.group}`} className="font-serif text-lg font-semibold">
              {groupLabel(g.group)}
            </h2>
            <ul className="flex flex-col divide-y divide-border overflow-hidden rounded-lg border border-border bg-surface shadow-card">
              {g.types.map((type) => (
                <li key={type.code}>
                  <Link
                    href={`/panel/admin/forms/${encodeURIComponent(type.code)}`}
                    className="group flex flex-col gap-1.5 px-4 py-3 transition-colors hover:bg-surface-2/60 sm:flex-row sm:items-center sm:justify-between"
                  >
                    <div className="flex min-w-0 flex-col">
                      <span className={type.active ? "font-medium" : "font-medium text-muted"}>{resolveText(type.name, locale) || type.code}</span>
                      <code className="font-mono text-xs text-muted">{type.code}</code>
                    </div>
                    <div className="flex flex-wrap items-center gap-1.5">
                      <Badge variant="outline">{tk(type.coreKind)}</Badge>
                      {type.publishedVersion ? (
                        <Badge variant="success">{t("publishedVersion", { version: type.publishedVersion })}</Badge>
                      ) : (
                        <Badge variant="warning">{t("notPublished")}</Badge>
                      )}
                      {!type.active ? <Badge variant="neutral">{t("inactive")}</Badge> : null}
                      <ArrowRight className="size-4 text-muted group-hover:text-accent" aria-hidden="true" />
                    </div>
                  </Link>
                </li>
              ))}
            </ul>
          </section>
        ))
      )}
      <CreateTypeDialog open={creating} onOpenChange={setCreating} requiredLocales={requiredLocales} groups={groups.map((g) => g.group)} />
    </div>
  );
}
