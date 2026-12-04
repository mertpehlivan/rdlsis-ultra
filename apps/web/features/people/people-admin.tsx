"use client";

import { keepPreviousData, useQuery } from "@tanstack/react-query";
import { Contact, Globe, Lock, Search, UserPlus } from "lucide-react";
import { useTranslations } from "next-intl";
import { useId, useState } from "react";
import { Badge } from "@/components/ui/badge";
import { Button } from "@/components/ui/button";
import { Callout } from "@/components/ui/callout";
import { DataTable, type Column } from "@/components/ui/data-table";
import { EmptyState } from "@/components/ui/empty-state";
import { Input } from "@/components/ui/input";
import { Label } from "@/components/ui/label";
import { Select } from "@/components/ui/select";
import { UnitPicker } from "@/features/org/unit-picker";
import { Link } from "@/i18n/navigation";
import { peopleApi } from "@/lib/api/endpoints";
import type { PersonRow, PersonStatus } from "@/lib/api/types";
import { useDebounced } from "@/lib/use-debounced";
import { useInstant } from "@/lib/use-format";
import { useProblemMessage } from "@/lib/use-messages";
import { CreatePersonDialog } from "./create-person-dialog";
import { PersonStatusBadge } from "./person-status-badge";

const PAGE_SIZE = 25;
type StatusFilter = PersonStatus | "ALL";

export function PeopleAdmin() {
  const t = useTranslations("people");
  const tc = useTranslations("common");
  const instant = useInstant();
  const problem = useProblemMessage();
  const searchId = useId();
  const unitId = useId();
  const statusId = useId();
  const [search, setSearch] = useState("");
  const q = useDebounced(search.trim());
  const [unit, setUnit] = useState<string | null>(null);
  const [status, setStatus] = useState<StatusFilter>("ACTIVE");
  const [page, setPage] = useState(0);
  const [createOpen, setCreateOpen] = useState(false);

  const query = useQuery({
    queryKey: ["admin", "people", { q, unit, status, page }],
    queryFn: () =>
      peopleApi.list({
        q: q || undefined,
        unitId: unit ?? undefined,
        status: status === "ALL" ? undefined : status,
        page,
        size: PAGE_SIZE,
      }),
    placeholderData: keepPreviousData,
  });

  const columns: Column<PersonRow>[] = [
    {
      id: "name",
      header: t("colName"),
      sortValue: (p) => `${p.familyName} ${p.givenName}`,
      cell: (p) => (
        <div className="flex min-w-0 flex-col">
          <Link href={`/panel/admin/people/${p.id}`} className="font-medium text-accent hover:underline">
            {p.familyName}
            {", "}
            {p.givenName}
          </Link>
          <span className="truncate text-xs text-muted sm:hidden">{p.email ?? ""}</span>
        </div>
      ),
    },
    {
      id: "email",
      header: t("colEmail"),
      hideBelow: "sm",
      sortValue: (p) => p.email,
      cell: (p) => (p.email ? <span className="break-all">{p.email}</span> : <span className="text-muted">{tc("notSet")}</span>),
    },
    { id: "status", header: t("colStatus"), sortValue: (p) => p.status, cell: (p) => <PersonStatusBadge status={p.status} /> },
    {
      id: "profile",
      header: t("colProfile"),
      hideBelow: "md",
      cell: (p) => (
        <Badge variant={p.publicProfile ? "success" : "outline"}>
          {p.publicProfile ? <Globe aria-hidden="true" /> : <Lock aria-hidden="true" />}
          {p.publicProfile ? t("profilePublic") : t("profileHidden")}
        </Badge>
      ),
    },
    {
      id: "edited",
      header: t("colLastEdit"),
      hideBelow: "lg",
      sortValue: (p) => p.lastUserEditAt,
      cell: (p) =>
        p.lastUserEditAt ? (
          <time dateTime={p.lastUserEditAt}>{instant(p.lastUserEditAt)}</time>
        ) : (
          <span className="text-muted">{tc("never")}</span>
        ),
    },
  ];

  return (
    <div className="flex flex-col gap-4">
      <div className="flex flex-col gap-3 lg:flex-row lg:items-end lg:justify-between">
        <div className="grid flex-1 gap-3 sm:grid-cols-2 lg:grid-cols-[minmax(0,18rem)_minmax(0,18rem)_12rem]">
          <div className="flex flex-col gap-1.5">
            <Label htmlFor={searchId}>{t("searchLabel")}</Label>
            <div className="relative">
              <Search className="pointer-events-none absolute start-3 top-1/2 size-4 -translate-y-1/2 text-muted" aria-hidden="true" />
              <Input
                id={searchId}
                type="search"
                value={search}
                placeholder={t("searchPlaceholder")}
                onChange={(e) => {
                  setSearch(e.target.value);
                  setPage(0);
                }}
                className="ps-9"
              />
            </div>
          </div>
          <div className="flex flex-col gap-1.5">
            <Label htmlFor={unitId}>{t("unitFilter")}</Label>
            <UnitPicker
              id={unitId}
              value={unit}
              includeInactive
              placeholder={t("allUnits")}
              onChange={(v) => {
                setUnit(v);
                setPage(0);
              }}
            />
          </div>
          <div className="flex flex-col gap-1.5">
            <Label htmlFor={statusId}>{t("statusFilter")}</Label>
            <Select<StatusFilter>
              id={statusId}
              value={status}
              onValueChange={(v) => {
                setStatus(v);
                setPage(0);
              }}
              options={[
                { value: "ACTIVE", label: t("status.ACTIVE") },
                { value: "LEFT", label: t("status.LEFT") },
                { value: "ALL", label: t("allStatuses") },
              ]}
            />
          </div>
        </div>
        <Button onClick={() => setCreateOpen(true)}>
          <UserPlus aria-hidden="true" />
          {t("create")}
        </Button>
      </div>

      {query.isError ? <Callout variant="danger">{problem(query.error)}</Callout> : null}

      <DataTable
        caption={t("tableCaption")}
        columns={columns}
        rows={query.data?.items}
        getRowId={(p) => p.id}
        loading={query.isPending || query.isFetching}
        empty={
          <EmptyState
            icon={Contact}
            title={t("emptyTitle")}
            description={q || unit ? t("emptyFiltered") : t("emptyBody")}
          />
        }
        pagination={query.data ? { page, size: PAGE_SIZE, total: query.data.total, onPageChange: setPage } : undefined}
      />

      <CreatePersonDialog open={createOpen} onOpenChange={setCreateOpen} />
    </div>
  );
}
