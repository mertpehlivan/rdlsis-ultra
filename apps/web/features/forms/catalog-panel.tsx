"use client";

import { useQuery, useQueryClient } from "@tanstack/react-query";
import { BookCopy, CheckCircle2, Download } from "lucide-react";
import { useLocale, useTranslations } from "next-intl";
import { useId, useMemo, useState } from "react";
import { ConfirmDialog } from "@/components/ui/alert-dialog";
import { Badge } from "@/components/ui/badge";
import { Button } from "@/components/ui/button";
import { Callout } from "@/components/ui/callout";
import { EmptyState } from "@/components/ui/empty-state";
import { Label } from "@/components/ui/label";
import { Select } from "@/components/ui/select";
import { Skeleton } from "@/components/ui/skeleton";
import { toast } from "@/components/ui/toast";
import { formsAdminApi } from "@/lib/api/endpoints";
import type { InstallReport } from "@/lib/api/types";
import { resolveText } from "@/lib/localized";
import { useProblemMessage } from "@/lib/use-messages";
import { useGroupLabel } from "./labels";
import { TYPES_KEY, useRecordTypes } from "./types-query";

type Region = "TR" | "AZ";

/** The shipped default catalogue (insert-only: existing types are skipped, never overwritten). */
export function CatalogPanel({ defaultRegion }: { defaultRegion: Region }) {
  const t = useTranslations("forms");
  const tk = useTranslations("forms.coreKind");
  const locale = useLocale();
  const problem = useProblemMessage();
  const groupLabel = useGroupLabel();
  const queryClient = useQueryClient();
  const regionId = useId();
  const [region, setRegion] = useState<Region>(defaultRegion);
  const [confirming, setConfirming] = useState(false);
  const [report, setReport] = useState<InstallReport | null>(null);
  const catalog = useQuery({ queryKey: ["admin", "forms", "catalog", region], queryFn: () => formsAdminApi.catalog(region) });
  const types = useRecordTypes();
  const existing = useMemo(() => new Set((types.data ?? []).map((x) => x.code)), [types.data]);
  const entries = catalog.data ?? [];
  const missing = entries.filter((e) => !existing.has(e.code)).length;

  return (
    <div className="flex flex-col gap-5">
      <Callout variant="info" title={t("catalogTitle")}>
        {t("catalogIntro")}
      </Callout>
      <div className="flex flex-col gap-3 sm:flex-row sm:items-end sm:justify-between">
        <div className="flex w-full max-w-xs flex-col gap-1.5">
          <Label htmlFor={regionId}>{t("catalogRegion")}</Label>
          <Select<Region>
            id={regionId}
            value={region}
            onValueChange={(r) => {
              setRegion(r);
              setReport(null);
            }}
            options={[
              { value: "TR", label: t("regionTR") },
              { value: "AZ", label: t("regionAZ") },
            ]}
          />
        </div>
        <Button onClick={() => setConfirming(true)} disabled={!catalog.data || missing === 0}>
          <Download aria-hidden="true" />
          {t("installCatalog", { count: missing })}
        </Button>
      </div>

      {report ? (
        <Callout variant={Object.keys(report.failures).length ? "warning" : "success"} title={t("installDone")}>
          <ul className="list-inside list-disc">
            <li>{t("installInstalled", { count: report.installed.length })}</li>
            <li>{t("installSkipped", { count: report.skipped.length })}</li>
            <li>{t("installLists", { count: report.referenceLists.length })}</li>
            {Object.entries(report.failures).map(([code, reason]) => (
              <li key={code}>
                <code className="font-mono text-xs">{code}</code>
                {": "}
                {typeof reason === "string" ? reason : JSON.stringify(reason)}
              </li>
            ))}
          </ul>
        </Callout>
      ) : null}

      {catalog.isError ? <Callout variant="danger">{problem(catalog.error)}</Callout> : null}
      {catalog.isPending ? (
        <div className="flex flex-col gap-2" aria-busy="true">
          {Array.from({ length: 6 }, (_, i) => (
            <Skeleton key={i} className="h-12" />
          ))}
        </div>
      ) : entries.length === 0 ? (
        <div className="rounded-lg border border-border bg-surface">
          <EmptyState icon={BookCopy} title={t("catalogEmpty")} />
        </div>
      ) : (
        <ul className="flex flex-col divide-y divide-border overflow-hidden rounded-lg border border-border bg-surface shadow-card">
          {entries.map((e) => {
            const installed = existing.has(e.code);
            return (
              <li key={e.code} className="flex flex-col gap-1.5 px-4 py-3 sm:flex-row sm:items-center sm:justify-between">
                <div className="flex min-w-0 flex-col">
                  <span className="font-medium">{resolveText(e.name, locale) || e.code}</span>
                  <span className="text-xs text-muted">
                    <code className="font-mono">{e.code}</code>
                    {" · "}
                    {groupLabel(e.groupCode)}
                  </span>
                </div>
                <div className="flex flex-wrap items-center gap-1.5">
                  <Badge variant="outline">{tk(e.coreKind)}</Badge>
                  {e.region ? <Badge variant="outline">{e.region}</Badge> : null}
                  {installed ? (
                    <Badge variant="success">
                      <CheckCircle2 aria-hidden="true" />
                      {t("installed")}
                    </Badge>
                  ) : (
                    <Badge variant="accent">{t("notInstalled")}</Badge>
                  )}
                </div>
              </li>
            );
          })}
        </ul>
      )}

      <ConfirmDialog
        open={confirming}
        onOpenChange={setConfirming}
        title={t("installTitle")}
        description={t("installDescription", { count: missing })}
        confirmLabel={t("installConfirm")}
        onConfirm={async () => {
          const result = await formsAdminApi.installCatalog(region);
          setReport(result);
          toast.success(t("installDone"));
          await queryClient.invalidateQueries({ queryKey: TYPES_KEY });
          void queryClient.invalidateQueries({ queryKey: ["ref"] });
        }}
      />
    </div>
  );
}
