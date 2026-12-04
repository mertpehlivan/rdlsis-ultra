"use client";

import { keepPreviousData, useQuery } from "@tanstack/react-query";
import { Filter, ScrollText, ShieldOff } from "lucide-react";
import { useFormatter, useTranslations } from "next-intl";
import { useMemo, useState, type FormEvent } from "react";
import { Badge } from "@/components/ui/badge";
import { Button } from "@/components/ui/button";
import { Callout } from "@/components/ui/callout";
import { DataTable, type Column } from "@/components/ui/data-table";
import { EmptyState } from "@/components/ui/empty-state";
import { FormField } from "@/components/ui/form-field";
import { Input } from "@/components/ui/input";
import { auditApi, usersApi } from "@/lib/api/endpoints";
import type { AuditEvent, AuditQuery } from "@/lib/api/types";
import { useProblemMessage, useValidationMessage } from "@/lib/use-messages";
import { shortId } from "@/lib/utils";
import { ChangesView } from "./changes-view";

const PAGE_SIZE = 50;
const UUID = /^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$/i;

interface Filters {
  entityType: string;
  entityId: string;
  actor: string;
  action: string;
  from: string;
  to: string;
}

const EMPTY: Filters = { entityType: "", entityId: "", actor: "", action: "", from: "", to: "" };

function toQuery(f: Filters): Omit<AuditQuery, "page" | "size"> {
  const iso = (local: string) => (local ? new Date(local).toISOString() : undefined);
  return {
    entityType: f.entityType.trim() || undefined,
    entityId: f.entityId.trim() || undefined,
    actor: f.actor.trim() || undefined,
    action: f.action.trim() || undefined,
    from: iso(f.from),
    to: iso(f.to),
  };
}

export function AuditLog() {
  const t = useTranslations("audit");
  const tc = useTranslations("common");
  const format = useFormatter();
  const problem = useProblemMessage();
  const vm = useValidationMessage();
  const [draft, setDraft] = useState<Filters>(EMPTY);
  const [applied, setApplied] = useState<Filters>(EMPTY);
  const [page, setPage] = useState(0);
  const [expanded, setExpanded] = useState<Set<string>>(new Set());
  const actorInvalid = draft.actor.trim() !== "" && !UUID.test(draft.actor.trim());

  const query = useQuery({
    queryKey: ["admin", "audit", applied, page],
    queryFn: () => auditApi.search({ ...toQuery(applied), page, size: PAGE_SIZE }),
    placeholderData: keepPreviousData,
  });
  const userIds = useMemo(
    () =>
      [...new Set((query.data?.items ?? []).flatMap((e) => [e.actorUserId, e.onBehalfOfUser]).filter((x): x is string => !!x))].sort(),
    [query.data],
  );
  const users = useQuery({
    queryKey: ["admin", "users", "lookup", userIds],
    queryFn: () => usersApi.lookup(userIds),
    enabled: userIds.length > 0,
    staleTime: 5 * 60_000,
  });
  const userById = useMemo(() => new Map((users.data ?? []).map((u) => [u.id, u])), [users.data]);
  const actorName = (id: string) => userById.get(id)?.displayName ?? shortId(id);

  const apply = (e: FormEvent) => {
    e.preventDefault();
    if (actorInvalid) return;
    setApplied(draft);
    setPage(0);
    setExpanded(new Set());
  };

  const set = (k: keyof Filters) => (e: { target: { value: string } }) => setDraft((d) => ({ ...d, [k]: e.target.value }));

  const columns: Column<AuditEvent>[] = [
    {
      id: "time",
      header: t("colTime"),
      sortValue: (e) => e.occurredAt,
      cell: (e) => (
        <time dateTime={e.occurredAt} className="whitespace-nowrap">
          {format.dateTime(new Date(e.occurredAt), { dateStyle: "medium", timeStyle: "medium" })}
        </time>
      ),
    },
    {
      id: "action",
      header: t("colAction"),
      sortValue: (e) => e.action,
      cell: (e) => (
        <div className="flex flex-wrap items-center gap-2">
          <code className="font-mono text-xs">{e.action}</code>
          {e.changesErased ? (
            <Badge variant="warning" title={t("erasedHint")}>
              <ShieldOff aria-hidden="true" />
              {t("erased")}
            </Badge>
          ) : null}
        </div>
      ),
    },
    {
      id: "entity",
      header: t("colEntity"),
      sortValue: (e) => e.entityType,
      hideBelow: "md",
      cell: (e) => (
        <div className="flex flex-col">
          <span>{e.entityType}</span>
          {e.entityId ? (
            <code className="font-mono text-xs text-muted" title={e.entityId}>
              {shortId(e.entityId)}
            </code>
          ) : null}
        </div>
      ),
    },
    {
      id: "actor",
      header: t("colActor"),
      hideBelow: "lg",
      cell: (e) =>
        e.actorUserId ? (
          <span className="flex flex-col" title={e.actorUserId}>
            <span>{actorName(e.actorUserId)}</span>
            {userById.get(e.actorUserId) ? <span className="text-xs text-muted">{userById.get(e.actorUserId)?.email}</span> : null}
          </span>
        ) : (
          <span className="text-muted">{t("system")}</span>
        ),
    },
    {
      id: "reason",
      header: t("colReason"),
      hideBelow: "lg",
      cell: (e) => <span className="line-clamp-2 text-muted">{e.reason ?? ""}</span>,
    },
  ];

  const filterFields: { key: keyof Filters; label: string; type?: string; mono?: boolean }[] = [
    { key: "action", label: t("action"), mono: true },
    { key: "entityType", label: t("entityType") },
    { key: "entityId", label: t("entityId"), mono: true },
    { key: "actor", label: t("actor"), mono: true },
    { key: "from", label: t("from"), type: "datetime-local" },
    { key: "to", label: t("to"), type: "datetime-local" },
  ];

  return (
    <div className="flex flex-col gap-4">
      <form
        onSubmit={apply}
        aria-label={t("filters")}
        className="flex flex-col gap-4 rounded-lg border border-border bg-surface p-4 shadow-card sm:p-5"
      >
        <div className="grid gap-4 sm:grid-cols-2 lg:grid-cols-3">
          {filterFields.map((f) => (
            <FormField
              key={f.key}
              label={f.label}
              error={f.key === "actor" && actorInvalid ? vm("uuid") : undefined}
            >
              {(p) => (
                <Input
                  {...p}
                  type={f.type ?? "text"}
                  value={draft[f.key]}
                  onChange={set(f.key)}
                  spellCheck={false}
                  className={f.mono ? "font-mono" : undefined}
                />
              )}
            </FormField>
          ))}
        </div>
        <div className="flex flex-col-reverse gap-2 sm:flex-row sm:justify-end">
          <Button
            variant="secondary"
            onClick={() => {
              setDraft(EMPTY);
              setApplied(EMPTY);
              setPage(0);
            }}
          >
            {tc("clearFilters")}
          </Button>
          <Button type="submit">
            <Filter aria-hidden="true" />
            {tc("apply")}
          </Button>
        </div>
      </form>

      {query.isError ? <Callout variant="danger">{problem(query.error)}</Callout> : null}

      <DataTable
        caption={t("tableCaption")}
        columns={columns}
        rows={query.data?.items}
        getRowId={(e) => e.id}
        loading={query.isPending || query.isFetching}
        empty={<EmptyState icon={ScrollText} title={t("emptyTitle")} description={t("emptyBody")} />}
        expansion={{
          isExpanded: (e) => expanded.has(e.id),
          onToggle: (e) =>
            setExpanded((s) => {
              const next = new Set(s);
              if (next.has(e.id)) next.delete(e.id);
              else next.add(e.id);
              return next;
            }),
          render: (e) => (
            <div className="flex flex-col gap-3 pt-2">
              <dl className="grid gap-x-6 gap-y-1 text-xs text-muted sm:grid-cols-2 lg:hidden">
                <div>
                  <dt className="inline font-medium">{t("colEntity")}</dt>
                  {": "}
                  <dd className="inline font-mono break-all">
                    {e.entityType} {e.entityId ?? ""}
                  </dd>
                </div>
                <div>
                  <dt className="inline font-medium">{t("colActor")}</dt>
                  {": "}
                  <dd className="inline break-all">{e.actorUserId ? actorName(e.actorUserId) : t("system")}</dd>
                </div>
              </dl>
              {e.onBehalfOfUser ? <p className="text-xs text-muted">{t("onBehalfOf", { id: actorName(e.onBehalfOfUser) })}</p> : null}
              {e.subjectPersonId ? <p className="text-xs text-muted">{t("subject", { id: e.subjectPersonId })}</p> : null}
              <ChangesView changes={e.changes} erased={e.changesErased} reason={e.reason} />
            </div>
          ),
        }}
        pagination={query.data ? { page, size: PAGE_SIZE, total: query.data.total, onPageChange: setPage } : undefined}
      />
    </div>
  );
}
