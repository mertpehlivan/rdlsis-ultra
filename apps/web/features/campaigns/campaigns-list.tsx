"use client";

import { useQuery } from "@tanstack/react-query";
import { Mails, Plus } from "lucide-react";
import { useTranslations } from "next-intl";
import { useState } from "react";
import { Badge } from "@/components/ui/badge";
import { Button } from "@/components/ui/button";
import { Callout } from "@/components/ui/callout";
import { DataTable, type Column } from "@/components/ui/data-table";
import { EmptyState } from "@/components/ui/empty-state";
import { Link } from "@/i18n/navigation";
import { campaignsApi } from "@/lib/api/endpoints";
import type { Campaign } from "@/lib/api/ops-types";
import { useInstant } from "@/lib/use-format";
import { useProblemMessage } from "@/lib/use-messages";
import { CAMPAIGNS_KEY, CampaignStatusBadge } from "./campaign-shared";

const SIZE = 20;

/** Sent / failed / queued counts of a campaign (pending recipients count as queued until handed over). */
function DeliveryCounts({ campaign }: { campaign: Campaign }) {
  const t = useTranslations("campaigns");
  const m = campaign.metrics;
  if (!m || !m.total) return <span className="text-muted">{"—"}</span>;
  const queued = (m.queued ?? 0) + (m.pending ?? 0);
  return (
    <span className="flex flex-wrap items-center gap-1.5 text-xs">
      <Badge variant="success">{t("deliverySent", { count: m.sent ?? 0 })}</Badge>
      {m.failed ? <Badge variant="danger">{t("deliveryFailed", { count: m.failed })}</Badge> : null}
      {queued ? <Badge variant="neutral">{t("deliveryQueued", { count: queued })}</Badge> : null}
    </span>
  );
}

/** Bulk e-mail campaigns, newest first, with their delivery state. */
export function CampaignsList() {
  const t = useTranslations("campaigns");
  const problem = useProblemMessage();
  const instant = useInstant();
  const [page, setPage] = useState(0);
  const list = useQuery({
    queryKey: [...CAMPAIGNS_KEY, "list", page],
    queryFn: () => campaignsApi.list(page, SIZE),
    // Sending campaigns progress in the background: keep the list current while one is running.
    refetchInterval: (q) => (q.state.data?.items.some((c) => c.status === "SENDING" || c.status === "SCHEDULED") ? 20_000 : false),
  });

  const columns: Column<Campaign>[] = [
    {
      id: "name",
      header: t("colName"),
      sortValue: (c) => c.name,
      cell: (c) => (
        <Link href={`/panel/admin/communication/${c.id}`} className="font-medium text-accent hover:underline">
          {c.name}
        </Link>
      ),
    },
    { id: "status", header: t("colStatus"), sortValue: (c) => c.status, cell: (c) => <CampaignStatusBadge status={c.status} /> },
    {
      id: "recipients",
      header: t("colRecipients"),
      hideBelow: "sm",
      sortValue: (c) => c.recipientsTotal ?? -1,
      cell: (c) => (c.recipientsTotal === null ? <span className="text-muted">{t("notYetResolved")}</span> : c.recipientsTotal),
    },
    {
      id: "delivery",
      header: t("colDelivery"),
      hideBelow: "md",
      sortValue: (c) => c.metrics?.sent ?? -1,
      cell: (c) => <DeliveryCounts campaign={c} />,
    },
    {
      id: "when",
      header: t("colWhen"),
      hideBelow: "md",
      cell: (c) => {
        const at = c.finishedAt ?? c.startedAt ?? c.scheduledAt;
        const key = c.finishedAt ? "finishedAt" : c.startedAt ? "startedAt" : c.scheduledAt ? "scheduledAt" : null;
        return key && at ? (
          <span className="whitespace-nowrap">
            <span className="text-muted">{t(`when.${key}`)}</span> {instant(at)}
          </span>
        ) : (
          <span className="text-muted">{t("notScheduled")}</span>
        );
      },
    },
    {
      id: "created",
      header: t("colCreated"),
      hideBelow: "lg",
      sortValue: (c) => c.createdAt,
      cell: (c) => <span className="whitespace-nowrap">{instant(c.createdAt)}</span>,
    },
  ];

  return (
    <div className="flex flex-col gap-4">
      <div className="flex justify-end">
        <Button asChild>
          <Link href="/panel/admin/communication/new">
            <Plus aria-hidden="true" />
            {t("newCampaign")}
          </Link>
        </Button>
      </div>
      {list.isError ? <Callout variant="danger">{problem(list.error)}</Callout> : null}
      <DataTable
        caption={t("listCaption")}
        columns={columns}
        rows={list.data?.items}
        getRowId={(c) => c.id}
        loading={list.isPending}
        empty={<EmptyState icon={Mails} title={t("empty")} description={t("emptyBody")} />}
        pagination={list.data ? { page, size: SIZE, total: list.data.total, onPageChange: setPage } : undefined}
      />
    </div>
  );
}
