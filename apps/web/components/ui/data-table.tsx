"use client";

import { ArrowDown, ArrowUp, ArrowUpDown, ChevronDown, ChevronLeft, ChevronRight } from "lucide-react";
import { useTranslations } from "next-intl";
import { Fragment, useMemo, useState, type ReactNode } from "react";
import { cn } from "@/lib/utils";
import { Button } from "./button";
import { Checkbox } from "./checkbox";
import { Skeleton } from "./skeleton";

export interface Column<T> {
  id: string;
  header: string;
  cell: (row: T) => ReactNode;
  /** Enables client-side sorting of the current page on this column. */
  sortValue?: (row: T) => string | number | null;
  className?: string;
  /** Hide below the given breakpoint to keep tables readable on small screens. */
  hideBelow?: "sm" | "md" | "lg";
}

export interface DataTableProps<T> {
  caption: string;
  columns: Column<T>[];
  rows: T[] | undefined;
  getRowId: (row: T) => string;
  loading?: boolean;
  empty: ReactNode;
  /** Server-side pagination (page is zero-based, as in the API). */
  pagination?: { page: number; size: number; total: number; onPageChange: (page: number) => void };
  selection?: { selected: ReadonlySet<string>; onChange: (next: Set<string>) => void; rowLabel: (row: T) => string };
  /** Expandable detail rows. */
  expansion?: { isExpanded: (row: T) => boolean; onToggle: (row: T) => void; render: (row: T) => ReactNode };
  rowActions?: (row: T) => ReactNode;
  className?: string;
}

const hideClass = { sm: "hidden sm:table-cell", md: "hidden md:table-cell", lg: "hidden lg:table-cell" } as const;

type Sort = { id: string; dir: "asc" | "desc" } | null;

export function DataTable<T>({
  caption,
  columns,
  rows,
  getRowId,
  loading = false,
  empty,
  pagination,
  selection,
  expansion,
  rowActions,
  className,
}: DataTableProps<T>) {
  const t = useTranslations("ui");
  const tc = useTranslations("common");
  const [sort, setSort] = useState<Sort>(null);
  const collator = useMemo(() => new Intl.Collator(undefined, { sensitivity: "base", numeric: true }), []);

  const sorted = useMemo(() => {
    if (!rows || !sort) return rows;
    const col = columns.find((c) => c.id === sort.id);
    if (!col?.sortValue) return rows;
    const get = col.sortValue;
    const factor = sort.dir === "asc" ? 1 : -1;
    return [...rows].sort((a, b) => {
      const va = get(a);
      const vb = get(b);
      if (va === vb) return 0;
      if (va === null) return 1;
      if (vb === null) return -1;
      if (typeof va === "number" && typeof vb === "number") return (va - vb) * factor;
      return collator.compare(String(va), String(vb)) * factor;
    });
  }, [rows, sort, columns, collator]);

  const toggleSort = (id: string) =>
    setSort((s) => (s?.id !== id ? { id, dir: "asc" } : s.dir === "asc" ? { id, dir: "desc" } : null));

  const pageIds = (rows ?? []).map(getRowId);
  const selectedOnPage = selection ? pageIds.filter((id) => selection.selected.has(id)).length : 0;
  const allState: boolean | "indeterminate" =
    selectedOnPage === 0 ? false : selectedOnPage === pageIds.length ? true : "indeterminate";

  const extraCols = (selection ? 1 : 0) + (expansion ? 1 : 0) + (rowActions ? 1 : 0);
  const colSpan = columns.length + extraCols;

  return (
    <div className={cn("overflow-hidden rounded-lg border border-border bg-surface shadow-card", className)}>
      {/* relative: keeps absolutely positioned sr-only cells inside the scroll box (no page overflow). */}
      <div className="relative overflow-x-auto">
        <table className="w-full border-collapse text-sm tabular-nums" aria-busy={loading || undefined}>
          <caption className="sr-only">{caption}</caption>
          <thead className="bg-surface-2 text-start">
            <tr className="border-b border-border">
              {selection ? (
                <th scope="col" className="w-10 px-3 py-2.5">
                  <Checkbox
                    aria-label={t("selectAll")}
                    checked={allState}
                    disabled={pageIds.length === 0}
                    onCheckedChange={(v) => {
                      const next = new Set(selection.selected);
                      for (const id of pageIds) {
                        if (v === true) next.add(id);
                        else next.delete(id);
                      }
                      selection.onChange(next);
                    }}
                  />
                </th>
              ) : null}
              {expansion ? <th scope="col" className="w-10 px-2 py-2.5" aria-hidden="true" /> : null}
              {columns.map((col) => {
                const active = sort?.id === col.id ? sort.dir : null;
                return (
                  <th
                    key={col.id}
                    scope="col"
                    aria-sort={active === "asc" ? "ascending" : active === "desc" ? "descending" : undefined}
                    className={cn(
                      "px-4 py-2.5 text-start text-xs font-semibold tracking-wide text-muted uppercase",
                      col.hideBelow && hideClass[col.hideBelow],
                      col.className,
                    )}
                  >
                    {col.sortValue ? (
                      <button
                        type="button"
                        onClick={() => toggleSort(col.id)}
                        className="-mx-1 inline-flex items-center gap-1 rounded px-1 uppercase hover:text-fg"
                        aria-label={t("sortBy", { column: col.header })}
                      >
                        {col.header}
                        {active === "asc" ? (
                          <ArrowUp className="size-3.5" aria-hidden="true" />
                        ) : active === "desc" ? (
                          <ArrowDown className="size-3.5" aria-hidden="true" />
                        ) : (
                          <ArrowUpDown className="size-3.5 opacity-50" aria-hidden="true" />
                        )}
                        {active ? (
                          <span className="sr-only">
                            {active === "asc" ? t("sortedAscending") : t("sortedDescending")}
                          </span>
                        ) : null}
                      </button>
                    ) : (
                      col.header
                    )}
                  </th>
                );
              })}
              {rowActions ? (
                <th scope="col" className="w-12 px-3 py-2.5">
                  <span className="sr-only">{tc("actions")}</span>
                </th>
              ) : null}
            </tr>
          </thead>
          <tbody>
            {loading && !rows ? (
              Array.from({ length: 6 }, (_, i) => (
                <tr key={i} className="border-b border-border last:border-0">
                  <td colSpan={colSpan} className="px-4 py-3">
                    <Skeleton className="h-5 w-full" />
                  </td>
                </tr>
              ))
            ) : sorted && sorted.length > 0 ? (
              sorted.map((row) => {
                const id = getRowId(row);
                const expanded = expansion?.isExpanded(row) ?? false;
                const selected = selection?.selected.has(id) ?? false;
                return (
                  <Fragment key={id}>
                    <tr
                      className={cn(
                        "border-b border-border transition-colors last:border-0 hover:bg-surface-2/60",
                        selected && "bg-accent-soft hover:bg-accent-soft",
                        expanded && "border-b-0",
                      )}
                      aria-selected={selection ? selected : undefined}
                    >
                      {selection ? (
                        <td className="px-3 py-2.5">
                          <Checkbox
                            aria-label={t("selectRow", { name: selection.rowLabel(row) })}
                            checked={selected}
                            onCheckedChange={(v) => {
                              const next = new Set(selection.selected);
                              if (v === true) next.add(id);
                              else next.delete(id);
                              selection.onChange(next);
                            }}
                          />
                        </td>
                      ) : null}
                      {expansion ? (
                        <td className="px-2 py-2.5">
                          <Button
                            variant="ghost"
                            size="icon-sm"
                            aria-expanded={expanded}
                            aria-controls={`row-detail-${id}`}
                            aria-label={expanded ? t("collapseRow") : t("expandRow")}
                            onClick={() => expansion.onToggle(row)}
                          >
                            <ChevronDown
                              className={cn("transition-transform", !expanded && "-rotate-90")}
                              aria-hidden="true"
                            />
                          </Button>
                        </td>
                      ) : null}
                      {columns.map((col) => (
                        <td
                          key={col.id}
                          className={cn("px-4 py-2.5 align-middle", col.hideBelow && hideClass[col.hideBelow], col.className)}
                        >
                          {col.cell(row)}
                        </td>
                      ))}
                      {rowActions ? <td className="px-3 py-2 text-end">{rowActions(row)}</td> : null}
                    </tr>
                    {expansion && expanded ? (
                      <tr id={`row-detail-${id}`} className="border-b border-border bg-surface-2/40 last:border-0">
                        <td colSpan={colSpan} className="px-4 pt-1 pb-4">
                          {expansion.render(row)}
                        </td>
                      </tr>
                    ) : null}
                  </Fragment>
                );
              })
            ) : (
              <tr>
                <td colSpan={colSpan}>{empty}</td>
              </tr>
            )}
          </tbody>
        </table>
      </div>
      {pagination ? <Pagination {...pagination} /> : null}
    </div>
  );
}

function Pagination({
  page,
  size,
  total,
  onPageChange,
}: {
  page: number;
  size: number;
  total: number;
  onPageChange: (page: number) => void;
}) {
  const t = useTranslations("ui");
  const pages = Math.max(1, Math.ceil(total / size));
  const from = total === 0 ? 0 : page * size + 1;
  const to = Math.min(total, (page + 1) * size);
  return (
    <nav
      aria-label={t("paginationLabel")}
      className="flex flex-col gap-2 border-t border-border px-4 py-3 text-sm text-muted sm:flex-row sm:items-center sm:justify-between"
    >
      <p aria-live="polite">{total === 0 ? t("paginationEmpty") : t("paginationSummary", { from, to, total })}</p>
      <div className="flex items-center gap-2">
        <span className="me-1">{t("pageOf", { page: page + 1, pages })}</span>
        <Button
          variant="secondary"
          size="icon-sm"
          onClick={() => onPageChange(page - 1)}
          disabled={page <= 0}
          aria-label={t("previousPage")}
        >
          <ChevronLeft aria-hidden="true" />
        </Button>
        <Button
          variant="secondary"
          size="icon-sm"
          onClick={() => onPageChange(page + 1)}
          disabled={page + 1 >= pages}
          aria-label={t("nextPage")}
        >
          <ChevronRight aria-hidden="true" />
        </Button>
      </div>
    </nav>
  );
}
