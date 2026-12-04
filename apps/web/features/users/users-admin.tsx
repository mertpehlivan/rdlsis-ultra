"use client";

import { keepPreviousData, useQuery, useQueryClient } from "@tanstack/react-query";
import { KeyRound, KeySquare, Mail, MoreHorizontal, Pencil, Search, ShieldCheck, ShieldOff, UserPlus, UsersRound } from "lucide-react";
import { useFormatter, useTranslations } from "next-intl";
import { useId, useMemo, useState } from "react";
import { ConfirmDialog } from "@/components/ui/alert-dialog";
import { Badge } from "@/components/ui/badge";
import { Button } from "@/components/ui/button";
import { Callout } from "@/components/ui/callout";
import { DataTable, type Column } from "@/components/ui/data-table";
import {
  DropdownMenu,
  DropdownMenuContent,
  DropdownMenuItem,
  DropdownMenuSeparator,
  DropdownMenuTrigger,
} from "@/components/ui/dropdown-menu";
import { EmptyState } from "@/components/ui/empty-state";
import { Input } from "@/components/ui/input";
import { Label } from "@/components/ui/label";
import { Select } from "@/components/ui/select";
import { toast } from "@/components/ui/toast";
import { usersApi } from "@/lib/api/endpoints";
import type { AdminUser, UserStatus } from "@/lib/api/types";
import { useDebounced } from "@/lib/use-debounced";
import { useProblemMessage } from "@/lib/use-messages";
import { AssignmentsDialog } from "./assignments-dialog";
import { EditUserDialog } from "./edit-user-dialog";
import { EnrolmentTokenDialog } from "./enrolment-token-dialog";
import { InviteDialog } from "./invite-dialog";
import { UserStatusBadge } from "./user-status-badge";

const PAGE_SIZE = 25;

type Pending =
  | { kind: "resetMfa"; user: AdminUser }
  | { kind: "sendLink"; user: AdminUser }
  | null;

export function UsersAdmin({ canManageRoles }: { canManageRoles: boolean }) {
  const t = useTranslations("users");
  const ts = useTranslations("users.status");
  const tc = useTranslations("common");
  const format = useFormatter();
  const problem = useProblemMessage();
  const queryClient = useQueryClient();
  const searchId = useId();
  const statusId = useId();

  const [search, setSearch] = useState("");
  const q = useDebounced(search.trim());
  const [page, setPage] = useState(0);
  const [selected, setSelected] = useState<Set<string>>(new Set());
  const [inviteOpen, setInviteOpen] = useState(false);
  const [editingId, setEditingId] = useState<string | null>(null);
  const [rolesFor, setRolesFor] = useState<AdminUser | null>(null);
  const [enrolFor, setEnrolFor] = useState<AdminUser | null>(null);
  const [pending, setPending] = useState<Pending>(null);
  const [bulkOpen, setBulkOpen] = useState(false);
  const [bulkStatus, setBulkStatus] = useState<UserStatus>("DISABLED");

  const query = useQuery({
    queryKey: ["admin", "users", { q, page }],
    queryFn: () => usersApi.list({ q: q || undefined, page, size: PAGE_SIZE }),
    placeholderData: keepPreviousData,
  });
  const rows = query.data?.items;
  const editing = useMemo(() => rows?.find((u) => u.id === editingId) ?? null, [rows, editingId]);

  const columns: Column<AdminUser>[] = [
    {
      id: "name",
      header: t("colName"),
      sortValue: (u) => u.displayName,
      cell: (u) => (
        <div className="flex min-w-0 flex-col">
          <span className="font-medium">{u.displayName}</span>
          <span className="truncate text-xs text-muted sm:hidden">{u.email}</span>
        </div>
      ),
    },
    { id: "email", header: t("colEmail"), sortValue: (u) => u.email, cell: (u) => <span className="break-all">{u.email}</span>, hideBelow: "sm" },
    { id: "status", header: t("colStatus"), sortValue: (u) => u.status, cell: (u) => <UserStatusBadge status={u.status} /> },
    {
      id: "mfa",
      header: t("colMfa"),
      sortValue: (u) => (u.mfaEnabled ? 1 : 0),
      hideBelow: "md",
      cell: (u) => (
        <Badge variant={u.mfaEnabled ? "success" : "outline"}>
          {u.mfaEnabled ? <ShieldCheck aria-hidden="true" /> : <ShieldOff aria-hidden="true" />}
          {u.mfaEnabled ? t("mfaOn") : t("mfaOff")}
        </Badge>
      ),
    },
    {
      id: "lastLogin",
      header: t("colLastLogin"),
      sortValue: (u) => u.lastLoginAt,
      hideBelow: "lg",
      cell: (u) =>
        u.lastLoginAt ? (
          <time dateTime={u.lastLoginAt} className="whitespace-nowrap">
            {format.dateTime(new Date(u.lastLoginAt), { dateStyle: "medium", timeStyle: "short" })}
          </time>
        ) : (
          <span className="text-muted">{tc("never")}</span>
        ),
    },
    { id: "locale", header: t("colLocale"), hideBelow: "lg", cell: (u) => <span className="uppercase">{u.locale}</span> },
  ];

  const rowActions = (u: AdminUser) => (
    <DropdownMenu>
      <DropdownMenuTrigger asChild>
        <Button variant="ghost" size="icon-sm" aria-label={t("rowActions", { name: u.displayName })}>
          <MoreHorizontal aria-hidden="true" />
        </Button>
      </DropdownMenuTrigger>
      <DropdownMenuContent>
        <DropdownMenuItem onSelect={() => setEditingId(u.id)}>
          <Pencil aria-hidden="true" />
          {t("edit")}
        </DropdownMenuItem>
        {canManageRoles ? (
          <DropdownMenuItem onSelect={() => setRolesFor(u)}>
            <ShieldCheck aria-hidden="true" />
            {t("manageRoles")}
          </DropdownMenuItem>
        ) : null}
        <DropdownMenuSeparator />
        <DropdownMenuItem onSelect={() => setPending({ kind: "sendLink", user: u })} disabled={u.status === "DISABLED"}>
          <Mail aria-hidden="true" />
          {u.status === "INVITED" ? t("resendInvitation") : t("sendResetLink")}
        </DropdownMenuItem>
        <DropdownMenuItem onSelect={() => setEnrolFor(u)} disabled={u.mfaEnabled || u.status !== "ACTIVE"}>
          <KeySquare aria-hidden="true" />
          {t("enrolmentToken")}
        </DropdownMenuItem>
        <DropdownMenuItem destructive onSelect={() => setPending({ kind: "resetMfa", user: u })} disabled={!u.mfaEnabled}>
          <KeyRound aria-hidden="true" />
          {t("resetMfa")}
        </DropdownMenuItem>
      </DropdownMenuContent>
    </DropdownMenu>
  );

  const refresh = () => queryClient.invalidateQueries({ queryKey: ["admin", "users"] });

  return (
    <div className="flex flex-col gap-4">
      <div className="flex flex-col gap-3 sm:flex-row sm:items-end sm:justify-between">
        <div className="flex w-full max-w-sm flex-col gap-1.5">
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
        <Button onClick={() => setInviteOpen(true)}>
          <UserPlus aria-hidden="true" />
          {t("invite")}
        </Button>
      </div>

      {selected.size > 0 ? (
        <div
          role="region"
          aria-label={t("selectedCount", { count: selected.size })}
          className="flex flex-col gap-2 rounded-md border border-accent/30 bg-accent-soft px-4 py-2.5 sm:flex-row sm:items-center sm:justify-between"
        >
          <p className="text-sm font-medium" aria-live="polite">
            {t("selectedCount", { count: selected.size })}
          </p>
          <div className="flex gap-2">
            <Button variant="ghost" size="sm" onClick={() => setSelected(new Set())}>
              {tc("cancel")}
            </Button>
            <Button size="sm" onClick={() => setBulkOpen(true)}>
              {t("bulkStatus")}
            </Button>
          </div>
        </div>
      ) : null}

      {query.isError ? <Callout variant="danger">{problem(query.error)}</Callout> : null}

      <DataTable
        caption={t("tableCaption")}
        columns={columns}
        rows={rows}
        getRowId={(u) => u.id}
        loading={query.isPending || query.isFetching}
        empty={<EmptyState icon={UsersRound} title={t("emptyTitle")} description={t("emptyBody")} />}
        selection={{ selected, onChange: setSelected, rowLabel: (u) => u.displayName }}
        rowActions={rowActions}
        pagination={
          query.data ? { page, size: PAGE_SIZE, total: query.data.total, onPageChange: setPage } : undefined
        }
      />

      <InviteDialog open={inviteOpen} onOpenChange={setInviteOpen} />
      <EditUserDialog user={editing} onClose={() => setEditingId(null)} />
      {canManageRoles ? <AssignmentsDialog user={rolesFor} onClose={() => setRolesFor(null)} /> : null}
      <EnrolmentTokenDialog user={enrolFor} onClose={() => setEnrolFor(null)} />

      <ConfirmDialog
        open={pending?.kind === "resetMfa"}
        onOpenChange={(o) => !o && setPending(null)}
        title={t("resetMfaTitle")}
        description={pending ? t("resetMfaDescription", { name: pending.user.displayName }) : ""}
        confirmLabel={t("resetMfaConfirm")}
        destructive
        requireReason
        onConfirm={async (reason) => {
          if (pending?.kind !== "resetMfa") return;
          await usersApi.resetMfa(pending.user.id, reason);
          toast.success(t("resetMfaDone"));
          await refresh();
        }}
      />

      <ConfirmDialog
        open={pending?.kind === "sendLink"}
        onOpenChange={(o) => !o && setPending(null)}
        title={t("sendLinkTitle")}
        description={pending ? t("sendLinkDescription", { email: pending.user.email }) : ""}
        confirmLabel={t("sendLinkConfirm")}
        onConfirm={async () => {
          if (pending?.kind !== "sendLink") return;
          await usersApi.sendResetLink(pending.user.id);
          toast.success(t("sendLinkDone"));
        }}
      />

      <ConfirmDialog
        open={bulkOpen}
        onOpenChange={setBulkOpen}
        title={t("bulkTitle")}
        description={t("bulkDescription", { count: selected.size })}
        confirmLabel={tc("apply")}
        destructive={bulkStatus === "DISABLED"}
        requireReason
        onConfirm={async (reason) => {
          const result = await usersApi.bulkStatus({ ids: [...selected], status: bulkStatus, reason });
          toast.success(t("bulkDone", { count: result.updated }));
          setSelected(new Set());
          await refresh();
        }}
      >
        <div className="flex flex-col gap-1.5">
          <Label htmlFor={statusId} required>
            {t("newStatus")}
          </Label>
          <Select<UserStatus>
            id={statusId}
            value={bulkStatus}
            onValueChange={setBulkStatus}
            options={[
              { value: "ACTIVE", label: ts("ACTIVE") },
              { value: "DISABLED", label: ts("DISABLED") },
            ]}
          />
        </div>
      </ConfirmDialog>
    </div>
  );
}
