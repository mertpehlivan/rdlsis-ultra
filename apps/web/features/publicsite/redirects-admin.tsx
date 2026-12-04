"use client";

import { useQuery, useQueryClient } from "@tanstack/react-query";
import { ArrowRight, Plus, Route, Search, Trash2 } from "lucide-react";
import { useTranslations } from "next-intl";
import { useState, type FormEvent } from "react";
import { ConfirmDialog } from "@/components/ui/alert-dialog";
import { Badge } from "@/components/ui/badge";
import { Button } from "@/components/ui/button";
import { Callout } from "@/components/ui/callout";
import { Card, CardContent, CardDescription, CardHeader, CardTitle } from "@/components/ui/card";
import { DataTable, type Column } from "@/components/ui/data-table";
import { EmptyState } from "@/components/ui/empty-state";
import { FormField } from "@/components/ui/form-field";
import { Input } from "@/components/ui/input";
import { Label } from "@/components/ui/label";
import { toast } from "@/components/ui/toast";
import { refreshPublicData } from "@/lib/actions";
import { isApiError } from "@/lib/api/errors";
import { publicSiteAdminApi } from "@/lib/api/endpoints";
import type { UrlRedirect } from "@/lib/public/types";
import { useDebounced } from "@/lib/use-debounced";
import { useInstant } from "@/lib/use-format";
import { useProblemMessage } from "@/lib/use-messages";
import { REDIRECTS_KEY, isSitePath } from "./cms-shared";

const REASON_KEYS: Record<string, "reasonSlugChange" | "reasonMerge" | "reasonLegacy" | "reasonManual"> = {
  SLUG_CHANGE: "reasonSlugChange",
  MERGE: "reasonMerge",
  LEGACY_RDLSIS: "reasonLegacy",
  MANUAL: "reasonManual",
};

/**
 * Permanent redirects of the public site (PLAN A16). Paths are locale-less ("/researchers/x");
 * the portal adds the visitor's language. Chains are collapsed by the API, loops are rejected.
 */
export function RedirectsAdmin() {
  const t = useTranslations("publicsite");
  const instant = useInstant();
  const problem = useProblemMessage();
  const queryClient = useQueryClient();
  const [q, setQ] = useState("");
  const query = useDebounced(q.trim(), 300);
  const [fromPath, setFromPath] = useState("");
  const [toPath, setToPath] = useState("");
  const [touched, setTouched] = useState(false);
  const [pending, setPending] = useState(false);
  const [error, setError] = useState<string | null>(null);
  const [deleting, setDeleting] = useState<UrlRedirect | null>(null);
  const list = useQuery({ queryKey: [...REDIRECTS_KEY, query], queryFn: () => publicSiteAdminApi.redirects(query || undefined) });

  const fromOk = isSitePath(fromPath);
  const toOk = isSitePath(toPath) && toPath.trim() !== fromPath.trim();

  const add = async (e: FormEvent) => {
    e.preventDefault();
    setTouched(true);
    if (!fromOk || !toOk) return;
    setPending(true);
    setError(null);
    try {
      await publicSiteAdminApi.addRedirect(fromPath.trim(), toPath.trim());
      await refreshPublicData().catch(() => undefined);
      await queryClient.invalidateQueries({ queryKey: REDIRECTS_KEY });
      toast.success(t("redirectAdded"));
      setFromPath("");
      setToPath("");
      setTouched(false);
    } catch (err) {
      setError(
        isApiError(err) && err.rawCode === "redirect_loop"
          ? t("redirectLoop")
          : isApiError(err) && err.rawCode === "invalid_path"
            ? t("pathInvalid")
            : problem(err),
      );
    } finally {
      setPending(false);
    }
  };

  const columns: Column<UrlRedirect>[] = [
    {
      id: "from",
      header: t("colFrom"),
      sortValue: (r) => r.fromPath,
      cell: (r) => <code className="font-mono text-xs break-all">{r.fromPath}</code>,
    },
    {
      id: "to",
      header: t("colTo"),
      sortValue: (r) => r.toPath,
      cell: (r) => (
        <span className="flex items-center gap-1.5">
          <ArrowRight className="size-3.5 shrink-0 text-muted" aria-hidden="true" />
          <code className="font-mono text-xs break-all">{r.toPath}</code>
        </span>
      ),
    },
    {
      id: "reason",
      header: t("colReason"),
      hideBelow: "md",
      sortValue: (r) => r.reason,
      cell: (r) => <Badge variant="outline">{REASON_KEYS[r.reason] ? t(REASON_KEYS[r.reason] ?? "reasonManual") : r.reason}</Badge>,
    },
    {
      id: "created",
      header: t("colCreated"),
      hideBelow: "lg",
      sortValue: (r) => r.createdAt ?? "",
      cell: (r) => <span className="whitespace-nowrap">{instant(r.createdAt)}</span>,
    },
  ];

  return (
    <div className="flex flex-col gap-6">
      <Card>
        <CardHeader>
          <CardTitle>{t("addRedirectTitle")}</CardTitle>
          <CardDescription>{t("addRedirectDescription")}</CardDescription>
        </CardHeader>
        <CardContent>
          <form onSubmit={add} noValidate className="flex flex-col gap-4">
            {error ? <Callout variant="danger">{error}</Callout> : null}
            <div className="grid gap-4 md:grid-cols-[1fr_auto_1fr_auto] md:items-start">
              <FormField label={t("fromPath")} hint={t("fromPathHint")} error={touched && !fromOk ? t("pathInvalid") : undefined} required>
                {(p) => (
                  <Input {...p} value={fromPath} onChange={(e) => setFromPath(e.target.value)} placeholder={t("fromPlaceholder")} spellCheck={false} className="font-mono" />
                )}
              </FormField>
              <ArrowRight className="mt-9 hidden size-4 text-muted md:block" aria-hidden="true" />
              <FormField
                label={t("toPath")}
                hint={t("toPathHint")}
                error={touched && !toOk ? (toPath.trim() && toPath.trim() === fromPath.trim() ? t("samePath") : t("pathInvalid")) : undefined}
                required
              >
                {(p) => (
                  <Input {...p} value={toPath} onChange={(e) => setToPath(e.target.value)} placeholder={t("toPlaceholder")} spellCheck={false} className="font-mono" />
                )}
              </FormField>
              <Button type="submit" loading={pending} className="md:mt-6">
                <Plus aria-hidden="true" />
                {t("addRedirect")}
              </Button>
            </div>
          </form>
        </CardContent>
      </Card>

      <section aria-labelledby="redirects-title" className="flex flex-col gap-3">
        <div className="flex flex-wrap items-end justify-between gap-3">
          <h2 id="redirects-title" className="font-serif text-lg font-semibold">
            {t("redirectsList")}
          </h2>
          <div className="flex w-full max-w-sm flex-col gap-1.5">
            <Label htmlFor="redirect-search">{t("searchRedirects")}</Label>
            <div className="relative">
              <Search className="pointer-events-none absolute start-3 top-1/2 size-4 -translate-y-1/2 text-muted" aria-hidden="true" />
              <Input id="redirect-search" type="search" value={q} onChange={(e) => setQ(e.target.value)} className="ps-9" />
            </div>
          </div>
        </div>
        {list.isError ? <Callout variant="danger">{problem(list.error)}</Callout> : null}
        <DataTable
          caption={t("redirectsList")}
          columns={columns}
          rows={list.data}
          getRowId={(r) => r.id}
          loading={list.isPending}
          empty={<EmptyState icon={Route} title={query ? t("noRedirectMatches") : t("noRedirects")} />}
          rowActions={(r) => (
            <Button variant="ghost" size="icon-sm" aria-label={t("deleteRedirectFor", { path: r.fromPath })} onClick={() => setDeleting(r)}>
              <Trash2 aria-hidden="true" />
            </Button>
          )}
        />
        {list.data && list.data.length >= 500 ? <p className="text-xs text-muted">{t("listLimited")}</p> : null}
      </section>

      <ConfirmDialog
        open={deleting !== null}
        onOpenChange={(open) => !open && setDeleting(null)}
        title={t("deleteRedirectTitle")}
        description={deleting ? t("deleteRedirectDescription", { from: deleting.fromPath, to: deleting.toPath }) : ""}
        confirmLabel={t("delete")}
        destructive
        onConfirm={async () => {
          if (!deleting) return;
          await publicSiteAdminApi.deleteRedirect(deleting.id);
          await refreshPublicData().catch(() => undefined);
          await queryClient.invalidateQueries({ queryKey: REDIRECTS_KEY });
          toast.success(t("redirectDeleted"));
        }}
      />
    </div>
  );
}
