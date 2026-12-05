"use client";

import { CheckCircle2, Download, FolderArchive, History, XCircle } from "lucide-react";
import { useTranslations } from "next-intl";
import { useState } from "react";
import { Badge } from "@/components/ui/badge";
import { Button } from "@/components/ui/button";
import { Card, CardContent, CardDescription, CardHeader, CardTitle } from "@/components/ui/card";
import { DataTable, type Column } from "@/components/ui/data-table";
import { EmptyState } from "@/components/ui/empty-state";
import { Link } from "@/i18n/navigation";
import { opsApi } from "@/lib/api/endpoints";
import type { OfflineBundle, UpdateHistoryItem, UpdatesOverview } from "@/lib/api/system-types";
import { saveDownloadedFile } from "@/lib/download";
import { useInstant } from "@/lib/use-format";
import { ErrorExplanation, JobStateBadge, useBytes, useExplain, useOperationLabel } from "./shared";

const str = (v: unknown): string | null => (typeof v === "string" && v !== "" ? v : null);

/** "0.1.0 → 0.2.0": source from the job result (once known), target from the request. */
export function transition(h: UpdateHistoryItem): string {
  const from = str(h.result?.from);
  const to = h.params?.version ?? h.params?.toVersion ?? str(h.result?.to);
  return `${from ?? "–"} → ${to ?? "–"}`;
}

/** update.run / update.rollback jobs: versions, state, origin, who, diagnostic bundle, link to the job. */
export function UpdateHistoryCard({ u }: { u: UpdatesOverview }) {
  const t = useTranslations("system.updates");
  const instant = useInstant();
  const op = useOperationLabel();
  const explain = useExplain();
  const [busy, setBusy] = useState<string | null>(null);
  const [error, setError] = useState<unknown>(null);

  const download = async (h: UpdateHistoryItem) => {
    setBusy(h.id);
    setError(null);
    try {
      const res = await opsApi.artifact(h.id);
      if (res.kind === "file") saveDownloadedFile(res.file, `rdlultra-${h.id}.zip`);
    } catch (e) {
      setError(e);
    } finally {
      setBusy(null);
    }
  };

  const origin = (h: UpdateHistoryItem) => {
    if (h.origin === "schedule") return h.params?.patchOnly || !h.requestedByName ? t("origins.auto") : t("origins.schedule");
    if (h.origin === "adopted") return t("origins.adopted");
    return t("origins.user");
  };

  const columns: Column<UpdateHistoryItem>[] = [
    {
      id: "when",
      header: t("colWhen"),
      sortValue: (h) => h.requestedAt ?? "",
      cell: (h) => (
        <Link href={`/panel/admin/system/jobs/${h.id}`} className="underline underline-offset-2">
          {instant(h.finishedAt ?? h.startedAt ?? h.requestedAt) || h.id.slice(0, 8)}
        </Link>
      ),
    },
    { id: "type", header: t("colType"), cell: (h) => op(h.type) },
    { id: "versions", header: t("colVersions"), cell: (h) => <span className="font-mono text-xs whitespace-nowrap">{transition(h)}</span> },
    {
      id: "state",
      header: t("colState"),
      cell: (h) => (
        <div className="flex flex-col items-start gap-1">
          <JobStateBadge state={h.state} />
          {h.errorCode ? (
            <span className="text-xs text-danger">
              {explain(h.errorCode).title} <span className="font-mono">({h.errorCode})</span>
            </span>
          ) : null}
        </div>
      ),
    },
    {
      id: "origin",
      header: t("colOrigin"),
      hideBelow: "md",
      cell: (h) => (
        <div className="flex flex-col gap-0.5">
          <span>{origin(h)}</span>
          {h.requestedByName ? <span className="text-xs text-muted">{h.requestedByName}</span> : null}
          {h.approvedByName ? <span className="text-xs text-muted">{t("approvedBy", { name: h.approvedByName })}</span> : null}
        </div>
      ),
    },
    {
      id: "diag",
      header: t("colDiag"),
      hideBelow: "lg",
      cell: (h) =>
        h.hasArtifact ? (
          <Button
            size="sm"
            variant="secondary"
            loading={busy === h.id}
            aria-label={t("downloadDiagLabel", { time: instant(h.finishedAt ?? h.requestedAt) })}
            onClick={() => void download(h)}
          >
            <Download aria-hidden="true" />
            {t("downloadDiag")}
          </Button>
        ) : (
          "–"
        ),
    },
  ];

  return (
    <Card>
      <CardHeader>
        <CardTitle className="flex items-center gap-2">
          <History className="size-5 text-accent" aria-hidden="true" />
          {t("historyTitle")}
        </CardTitle>
      </CardHeader>
      <CardContent className="flex flex-col gap-3">
        <DataTable
          caption={t("historyCaption")}
          columns={columns}
          rows={u.history}
          getRowId={(h) => h.id}
          empty={<EmptyState icon={History} title={t("historyEmpty")} description={t("historyEmptyBody")} className="py-6" />}
        />
        {error ? <ErrorExplanation error={error} /> : null}
      </CardContent>
    </Card>
  );
}

/** Bundles in /opt/rdlultra/updates (offline installations). */
export function OfflineBundlesCard({ bundles }: { bundles: OfflineBundle[] }) {
  const t = useTranslations("system.updates");
  const bytes = useBytes();
  const columns: Column<OfflineBundle>[] = [
    { id: "file", header: t("colFile"), cell: (b) => <span className="font-mono text-xs break-all">{b.file}</span> },
    { id: "version", header: t("colVersion"), cell: (b) => <span className="font-mono text-xs">{b.version ?? "–"}</span> },
    { id: "size", header: t("colSize"), hideBelow: "sm", className: "whitespace-nowrap", cell: (b) => bytes(b.size) },
    {
      id: "valid",
      header: t("colValid"),
      cell: (b) => (
        <div className="flex flex-col items-start gap-1">
          {b.valid ? (
            <Badge variant="success">
              <CheckCircle2 aria-hidden="true" />
              {t("bundleValid")}
            </Badge>
          ) : (
            <Badge variant="danger">
              <XCircle aria-hidden="true" />
              {t("bundleInvalid")}
            </Badge>
          )}
          {b.error ? <span className="font-mono text-xs break-all text-danger">{b.error}</span> : null}
        </div>
      ),
    },
  ];
  return (
    <Card>
      <CardHeader>
        <CardTitle className="flex items-center gap-2">
          <FolderArchive className="size-5 text-accent" aria-hidden="true" />
          {t("offlineTitle")}
        </CardTitle>
        <CardDescription>{t("offlineDescription")}</CardDescription>
      </CardHeader>
      <CardContent>
        <DataTable
          caption={t("offlineCaption")}
          columns={columns}
          rows={bundles}
          getRowId={(b) => b.file}
          empty={<EmptyState icon={FolderArchive} title={t("offlineEmpty")} className="py-6" />}
        />
      </CardContent>
    </Card>
  );
}
