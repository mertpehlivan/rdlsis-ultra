"use client";

import { useQuery } from "@tanstack/react-query";
import { History, Undo2 } from "lucide-react";
import { useTranslations } from "next-intl";
import { useState } from "react";
import { Badge } from "@/components/ui/badge";
import { Button } from "@/components/ui/button";
import { Card, CardContent, CardDescription, CardHeader, CardTitle } from "@/components/ui/card";
import { DataTable, type Column } from "@/components/ui/data-table";
import { EmptyState } from "@/components/ui/empty-state";
import { Link } from "@/i18n/navigation";
import type { ConfigVersion } from "@/lib/api/config-types";
import { configApi } from "@/lib/api/endpoints";
import { useInstant } from "@/lib/use-format";
import { CONFIG_KEY, VersionStateBadge, useSourceLabel, useTlsModeLabel } from "./config-shared";
import { ActionError } from "./lock";

const SIZE = 20;

/** Versions of the infrastructure settings; "Bu sürüme dön" loads a version into the form (preview → apply with revertOf). */
export function ConfigHistoryCard({
  activeVersion,
  onRevert,
}: {
  activeVersion: number | null;
  onRevert: (version: ConfigVersion & { settings: NonNullable<ConfigVersion["settings"]> }) => void;
}) {
  const t = useTranslations("system.config.history");
  const tls = useTlsModeLabel();
  const source = useSourceLabel();
  const instant = useInstant();
  const [page, setPage] = useState(0);
  const [loading, setLoading] = useState<number | null>(null);
  const [error, setError] = useState<unknown>(null);
  const history = useQuery({ queryKey: [...CONFIG_KEY, "history", page], queryFn: () => configApi.history(page, SIZE) });

  const revert = async (v: number) => {
    setLoading(v);
    setError(null);
    try {
      const full = await configApi.version(v);
      if (full.settings) onRevert({ ...full, settings: full.settings });
    } catch (e) {
      setError(e);
    } finally {
      setLoading(null);
    }
  };

  const columns: Column<ConfigVersion>[] = [
    {
      id: "version",
      header: t("version"),
      sortValue: (v) => v.version,
      cell: (v) => (
        <div className="flex flex-col gap-0.5">
          <span className="font-mono">{v.version}</span>
          {v.version === activeVersion ? <Badge variant="success">{t("active")}</Badge> : null}
        </div>
      ),
    },
    { id: "state", header: t("state"), cell: (v) => <VersionStateBadge state={v.state} /> },
    {
      id: "summary",
      header: t("summary"),
      cell: (v) => (
        <div className="flex flex-col gap-0.5 text-sm">
          <span className="font-mono break-all">{v.summary?.domain || "–"}</span>
          <span className="text-xs text-muted">
            {tls(v.summary?.tlsMode)}
            {v.summary?.ipAccess ? ` · ${t("ipOn")}` : ""}
          </span>
          {v.revertOf !== null && v.revertOf !== undefined ? (
            <span className="text-xs text-muted">{t("revertOf", { version: v.revertOf })}</span>
          ) : null}
        </div>
      ),
    },
    { id: "source", header: t("source"), hideBelow: "md", cell: (v) => source(v.source) },
    {
      id: "created",
      header: t("createdAt"),
      hideBelow: "sm",
      sortValue: (v) => v.createdAt ?? "",
      cell: (v) => (
        <div className="flex flex-col gap-0.5 text-sm">
          <span>{v.createdAt ? instant(v.createdAt) : "–"}</span>
          <span className="text-xs text-muted">{v.createdByName ?? "–"}</span>
        </div>
      ),
    },
    {
      id: "reason",
      header: t("reason"),
      hideBelow: "lg",
      cell: (v) => <span className="line-clamp-3 text-sm break-words">{v.reason ?? "–"}</span>,
    },
  ];

  return (
    <Card>
      <CardHeader>
        <CardTitle className="flex items-center gap-2">
          <History className="size-5 text-accent" aria-hidden="true" />
          {t("title")}
        </CardTitle>
        <CardDescription>{t("description")}</CardDescription>
      </CardHeader>
      <CardContent className="flex flex-col gap-4">
        {error ? <ActionError error={error} /> : null}
        {history.isError ? <ActionError error={history.error} /> : null}
        <DataTable
          caption={t("caption")}
          columns={columns}
          rows={history.data?.items}
          getRowId={(v) => String(v.version)}
          loading={history.isPending}
          empty={<EmptyState title={t("empty")} />}
          pagination={
            history.data ? { page: history.data.page, size: history.data.size, total: history.data.total, onPageChange: setPage } : undefined
          }
          rowActions={(v) => (
            <div className="flex flex-wrap justify-end gap-1.5">
              {v.jobId ? (
                <Button asChild size="sm" variant="ghost">
                  <Link href={`/panel/admin/system/jobs/${v.jobId}`}>{t("viewJob")}</Link>
                </Button>
              ) : null}
              {v.version !== activeVersion && v.state !== "APPLYING" ? (
                <Button size="sm" variant="secondary" loading={loading === v.version} onClick={() => void revert(v.version)}>
                  <Undo2 aria-hidden="true" />
                  {t("revert")}
                </Button>
              ) : null}
            </div>
          )}
        />
      </CardContent>
    </Card>
  );
}
