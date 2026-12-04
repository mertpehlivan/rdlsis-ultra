"use client";

import { useQuery } from "@tanstack/react-query";
import { Inbox, Search } from "lucide-react";
import { useTranslations } from "next-intl";
import { useMemo, useState } from "react";
import { Badge } from "@/components/ui/badge";
import { Callout } from "@/components/ui/callout";
import { DataTable, type Column } from "@/components/ui/data-table";
import { EmptyState } from "@/components/ui/empty-state";
import { FormField } from "@/components/ui/form-field";
import { Input } from "@/components/ui/input";
import { Label } from "@/components/ui/label";
import { Select } from "@/components/ui/select";
import { Switch } from "@/components/ui/switch";
import { RefSelect, useRefLabel } from "@/features/reference/ref-options";
import { Link } from "@/i18n/navigation";
import { supportDeskApi } from "@/lib/api/endpoints";
import { TICKET_STATUSES, type StaffTicketRow, type TicketStatus } from "@/lib/api/ops-types";
import type { Uuid } from "@/lib/api/types";
import { useDebounced } from "@/lib/use-debounced";
import { useInstant } from "@/lib/use-format";
import { useProblemMessage } from "@/lib/use-messages";
import { DESK_KEY, PriorityBadge, SlaBadge, TicketStatusBadge } from "./support-shared";

const SIZE = 50;
type StatusFilter = "active" | TicketStatus;
/** "all", "me", "none" or the id of a support desk colleague. */
type AssigneeFilter = string;

export const STAFF_KEY = [...DESK_KEY, "staff"] as const;

/** Support desk colleagues (GET /admin/support/staff, support.manage): assignment picker and author names. */
export function useSupportStaff() {
  return useQuery({ queryKey: STAFF_KEY, queryFn: supportDeskApi.staff, staleTime: 5 * 60_000 });
}

/** id → display name of the support staff (former colleagues fall back to the server's assigneeName or a neutral label). */
export function useStaffNames(): Map<Uuid, string> {
  const staff = useSupportStaff();
  return useMemo(() => new Map((staff.data ?? []).map((u) => [u.id, u.displayName])), [staff.data]);
}

export interface SupportDeskProps {
  currentUserId: Uuid;
}

/** Support desk queue (support.manage): open tickets ordered by priority and SLA due time. */
export function SupportDesk({ currentUserId }: SupportDeskProps) {
  const t = useTranslations("supportDesk");
  const ts = useTranslations("support");
  const problem = useProblemMessage();
  const instant = useInstant();
  const categoryLabel = useRefLabel("support_category");
  const [status, setStatus] = useState<StatusFilter>("active");
  const [assignee, setAssignee] = useState<AssigneeFilter>("all");
  const [category, setCategory] = useState<string | null>(null);
  const [overdue, setOverdue] = useState(false);
  const [q, setQ] = useState("");
  const query = useDebounced(q.trim(), 300);
  const [page, setPage] = useState(0);

  const filters = {
    status: status === "active" ? undefined : status,
    assignee: assignee === "all" ? undefined : assignee,
    category: category ?? undefined,
    overdue: overdue || undefined,
    q: query || undefined,
    page,
    size: SIZE,
  };
  const list = useQuery({ queryKey: [...DESK_KEY, "queue", filters], queryFn: () => supportDeskApi.list(filters) });
  const staff = useSupportStaff();
  const names = useStaffNames();
  const overdueCount = (list.data?.items ?? []).filter((r) => r.overdue).length;

  const resetPage = <T,>(set: (v: T) => void) => (v: T) => {
    set(v);
    setPage(0);
  };

  const assigneeName = (r: StaffTicketRow) =>
    !r.assigneeUserId
      ? t("unassigned")
      : r.assigneeUserId === currentUserId
        ? t("assignedToMe")
        : (r.assigneeName ?? names.get(r.assigneeUserId) ?? t("assignedToColleague"));

  const columns: Column<StaffTicketRow>[] = [
    {
      id: "subject",
      header: t("colTicket"),
      cell: (r) => (
        <div className="flex min-w-0 flex-col gap-0.5">
          <Link href={`/panel/admin/support/${r.id}`} className="font-medium text-accent hover:underline">
            {r.subject}
          </Link>
          <span className="flex flex-wrap items-center gap-x-2 text-xs text-muted">
            <span className="font-mono">{r.reference}</span>
            <span>{r.requesterName || r.requesterEmail}</span>
            {r.channel === "CONTACT_FORM" ? <Badge variant="outline">{t("channel.CONTACT_FORM")}</Badge> : null}
          </span>
        </div>
      ),
    },
    { id: "category", header: t("colCategory"), hideBelow: "lg", cell: (r) => categoryLabel(r.categoryCode) },
    { id: "priority", header: t("colPriority"), cell: (r) => <PriorityBadge priority={r.priority} /> },
    { id: "status", header: t("colStatus"), cell: (r) => <TicketStatusBadge status={r.status} audience="staff" /> },
    {
      id: "sla",
      header: t("colSla"),
      hideBelow: "md",
      cell: (r) => <SlaBadge slaDueAt={r.slaDueAt} firstResponseAt={r.firstResponseAt} status={r.status} overdue={r.overdue} />,
    },
    {
      id: "assignee",
      header: t("colAssignee"),
      hideBelow: "md",
      cell: (r) => <span className={r.assigneeUserId ? "" : "text-muted"}>{assigneeName(r)}</span>,
    },
    {
      id: "created",
      header: t("colCreated"),
      hideBelow: "lg",
      cell: (r) => <span className="whitespace-nowrap">{instant(r.createdAt)}</span>,
    },
  ];

  return (
    <div className="flex flex-col gap-4">
      <div className="grid gap-4 rounded-lg border border-border bg-surface p-4 shadow-card sm:grid-cols-2 sm:items-end xl:grid-cols-5">
        <div className="flex flex-col gap-1.5 sm:col-span-2">
          <Label htmlFor="desk-search">{t("search")}</Label>
          <div className="relative">
            <Search className="pointer-events-none absolute start-3 top-1/2 size-4 -translate-y-1/2 text-muted" aria-hidden="true" />
            <Input
              id="desk-search"
              type="search"
              value={q}
              placeholder={t("searchPlaceholder")}
              onChange={(e) => {
                setQ(e.target.value);
                setPage(0);
              }}
              className="ps-9"
            />
          </div>
        </div>
        <FormField label={t("statusFilter")}>
          {(p) => (
            <Select<StatusFilter>
              {...p}
              value={status}
              onValueChange={resetPage(setStatus)}
              options={[
                { value: "active", label: t("statusActive") },
                ...TICKET_STATUSES.map((s) => ({ value: s, label: ts(`staffStatus.${s}`) })),
              ]}
            />
          )}
        </FormField>
        <FormField label={t("assigneeFilter")}>
          {(p) => (
            <Select<AssigneeFilter>
              {...p}
              value={assignee}
              onValueChange={resetPage(setAssignee)}
              options={[
                { value: "all", label: t("assigneeAll") },
                { value: "me", label: t("assigneeMe") },
                { value: "none", label: t("assigneeNone") },
                ...(staff.data ?? []).filter((u) => u.id !== currentUserId).map((u) => ({ value: u.id, label: u.displayName })),
              ]}
            />
          )}
        </FormField>
        <FormField label={t("categoryFilter")}>
          {(p) => <RefSelect {...p} list="support_category" clearable value={category} onChange={resetPage(setCategory)} placeholder={t("categoryAll")} />}
        </FormField>
        <div className="flex items-center gap-3 sm:col-span-2 xl:col-span-5">
          <Switch id="desk-overdue" checked={overdue} onCheckedChange={resetPage(setOverdue)} />
          <Label htmlFor="desk-overdue">{t("overdueOnly")}</Label>
          {overdueCount > 0 && !overdue ? (
            <Badge variant="danger" className="ms-2">
              {t("overdueOnPage", { count: overdueCount })}
            </Badge>
          ) : null}
        </div>
      </div>

      {list.isError ? <Callout variant="danger">{problem(list.error)}</Callout> : null}
      <DataTable
        caption={t("queueCaption")}
        columns={columns}
        rows={list.data?.items}
        getRowId={(r) => r.id}
        loading={list.isPending}
        empty={<EmptyState icon={Inbox} title={t("emptyQueue")} description={t("emptyQueueBody")} />}
        pagination={list.data ? { page, size: SIZE, total: list.data.total, onPageChange: setPage } : undefined}
      />
      <p className="text-xs text-muted">{t("slaNote")}</p>
    </div>
  );
}
