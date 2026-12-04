"use client";

import { useQuery } from "@tanstack/react-query";
import { ArrowRight, ListTree, Search } from "lucide-react";
import { useLocale, useTranslations } from "next-intl";
import { useId, useMemo, useState } from "react";
import { Badge } from "@/components/ui/badge";
import { Callout } from "@/components/ui/callout";
import { EmptyState } from "@/components/ui/empty-state";
import { Input } from "@/components/ui/input";
import { Label } from "@/components/ui/label";
import { Skeleton } from "@/components/ui/skeleton";
import { Link } from "@/i18n/navigation";
import { referenceAdminApi } from "@/lib/api/endpoints";
import { resolveText } from "@/lib/localized";
import { useProblemMessage } from "@/lib/use-messages";

export function ReferenceAdmin() {
  const t = useTranslations("reference");
  const locale = useLocale();
  const problem = useProblemMessage();
  const searchId = useId();
  const [search, setSearch] = useState("");
  const lists = useQuery({ queryKey: ["admin", "reference", "lists"], queryFn: referenceAdminApi.lists });

  const filtered = useMemo(() => {
    const q = search.trim().toLocaleLowerCase();
    const collator = new Intl.Collator(locale, { sensitivity: "base" });
    return (lists.data ?? [])
      .filter((l) => !q || l.code.includes(q) || resolveText(l.name, locale).toLocaleLowerCase().includes(q))
      .sort((a, b) => collator.compare(resolveText(a.name, locale), resolveText(b.name, locale)));
  }, [lists.data, search, locale]);

  return (
    <div className="flex flex-col gap-4">
      <div className="flex w-full max-w-sm flex-col gap-1.5">
        <Label htmlFor={searchId}>{t("searchLists")}</Label>
        <div className="relative">
          <Search className="pointer-events-none absolute start-3 top-1/2 size-4 -translate-y-1/2 text-muted" aria-hidden="true" />
          <Input id={searchId} type="search" value={search} onChange={(e) => setSearch(e.target.value)} className="ps-9" />
        </div>
      </div>
      {lists.isError ? <Callout variant="danger">{problem(lists.error)}</Callout> : null}
      {lists.isPending ? (
        <div className="grid gap-3 sm:grid-cols-2 lg:grid-cols-3" aria-busy="true">
          {Array.from({ length: 9 }, (_, i) => (
            <Skeleton key={i} className="h-24" />
          ))}
        </div>
      ) : filtered.length === 0 ? (
        <div className="rounded-lg border border-border bg-surface">
          <EmptyState icon={ListTree} title={t("noLists")} />
        </div>
      ) : (
        <ul className="grid gap-3 sm:grid-cols-2 lg:grid-cols-3">
          {filtered.map((l) => (
            <li key={l.code}>
              <Link
                href={`/panel/admin/reference/${encodeURIComponent(l.code)}`}
                className="group flex h-full flex-col gap-2 rounded-lg border border-border bg-surface p-4 shadow-card transition-colors hover:border-accent/40 hover:bg-accent-soft"
              >
                <div className="flex items-start justify-between gap-2">
                  <span className="font-medium">{resolveText(l.name, locale) || l.code}</span>
                  <ArrowRight className="mt-0.5 size-4 shrink-0 text-muted group-hover:text-accent" aria-hidden="true" />
                </div>
                <code className="font-mono text-xs text-muted">{l.code}</code>
                <div className="mt-auto flex flex-wrap gap-1.5">
                  {l.systemList ? <Badge variant="outline">{t("systemList")}</Badge> : null}
                  {l.hierarchical ? <Badge variant="accent">{t("hierarchical")}</Badge> : null}
                </div>
              </Link>
            </li>
          ))}
        </ul>
      )}
    </div>
  );
}
