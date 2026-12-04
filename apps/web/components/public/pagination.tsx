import { ChevronLeft, ChevronRight } from "lucide-react";
import { getTranslations } from "next-intl/server";
import { Link } from "@/i18n/navigation";
import { cn } from "@/lib/utils";

export type QueryRecord = Record<string, string | number | undefined | null>;

/** Locale-less href with a clean query (empty values dropped, page 1 omitted). */
export function hrefWith(path: string, query: QueryRecord): string {
  const params = new URLSearchParams();
  for (const [k, v] of Object.entries(query)) {
    if (v === undefined || v === null || v === "") continue;
    if (k === "page" && Number(v) <= 1) continue;
    params.set(k, String(v));
  }
  const s = params.toString();
  return s ? `${path}?${s}` : path;
}

export interface PaginationProps {
  path: string;
  query: QueryRecord;
  /** 1-based current page. */
  page: number;
  size: number;
  total: number;
  className?: string;
}

/** Link-based pager (works without JavaScript; crawlable). */
export async function Pagination({ path, query, page, size, total, className }: PaginationProps) {
  const t = await getTranslations("portal");
  const pages = Math.max(1, Math.ceil(total / size));
  if (pages <= 1) return null;
  const from = (page - 1) * size + 1;
  const to = Math.min(total, page * size);
  const link = "inline-flex h-9 items-center gap-1 rounded-md border border-border-strong bg-surface px-3 text-sm font-medium shadow-card hover:bg-surface-2";
  const disabled = "inline-flex h-9 items-center gap-1 rounded-md border border-border px-3 text-sm text-muted opacity-60";
  return (
    <nav aria-label={t("pagination")} className={cn("flex flex-wrap items-center justify-between gap-3 border-t border-border pt-4", className)}>
      <p className="text-sm text-muted">{t("rangeSummary", { from, to, total })}</p>
      <div className="flex items-center gap-2">
        {page > 1 ? (
          <Link href={hrefWith(path, { ...query, page: page - 1 })} rel="prev" className={link}>
            <ChevronLeft className="size-4" aria-hidden="true" />
            {t("previous")}
          </Link>
        ) : (
          <span className={disabled} aria-disabled="true">
            <ChevronLeft className="size-4" aria-hidden="true" />
            {t("previous")}
          </span>
        )}
        <span className="px-1 text-sm text-muted">{t("pageOf", { page, pages })}</span>
        {page < pages ? (
          <Link href={hrefWith(path, { ...query, page: page + 1 })} rel="next" className={link}>
            {t("next")}
            <ChevronRight className="size-4" aria-hidden="true" />
          </Link>
        ) : (
          <span className={disabled} aria-disabled="true">
            {t("next")}
            <ChevronRight className="size-4" aria-hidden="true" />
          </span>
        )}
      </div>
    </nav>
  );
}

/** 1-based page from a search param (invalid → 1). */
export function pageParam(value: string | string[] | undefined): number {
  const n = Number(Array.isArray(value) ? value[0] : value);
  return Number.isInteger(n) && n >= 1 && n <= 10_000 ? n : 1;
}

export function stringParam(value: string | string[] | undefined, max = 200): string | undefined {
  const v = (Array.isArray(value) ? value[0] : value)?.trim();
  return v ? v.slice(0, max) : undefined;
}

export function yearParam(value: string | string[] | undefined): number | undefined {
  const n = Number(Array.isArray(value) ? value[0] : value);
  return Number.isInteger(n) && n >= 1000 && n <= 2999 ? n : undefined;
}
