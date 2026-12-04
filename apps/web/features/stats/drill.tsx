"use client";

import { keepPreviousData, useQuery } from "@tanstack/react-query";
import { Download, ListTree } from "lucide-react";
import { useTranslations } from "next-intl";
import { useState } from "react";
import { Button } from "@/components/ui/button";
import { Callout } from "@/components/ui/callout";
import { DataTable, type Column } from "@/components/ui/data-table";
import { Dialog, DialogContent, DialogTrigger } from "@/components/ui/dialog";
import {
  DropdownMenu,
  DropdownMenuContent,
  DropdownMenuItem,
  DropdownMenuLabel,
  DropdownMenuSeparator,
  DropdownMenuTrigger,
} from "@/components/ui/dropdown-menu";
import { toast } from "@/components/ui/toast";
import { useRefLabel } from "@/features/reference/ref-options";
import type { StatsRequest, StatsRow } from "@/lib/api/analytics-types";
import { statsApi } from "@/lib/api/endpoints";
import { usePartialDate } from "@/lib/use-format";
import { useProblemMessage } from "@/lib/use-messages";
import { useStatsFormat } from "./format";
import { ResultView, type ResultContext } from "./result-view";

const PAGE_SIZE = 25;

/** Known detail columns (works, records, people) in display order; ids are never shown. */
const DETAIL_COLUMNS = [
  "title",
  "name",
  "year",
  "pub_type",
  "type_code",
  "sub_type",
  "status_code",
  "venue_name",
  "start_date",
  "end_date",
  "event_date",
  "application_date",
  "registration_date",
  "title_code",
  "staff_position",
  "identifiers",
  "quartile",
  "citations",
  "share",
  "amount",
  "currency",
  "internalAuthors",
  "participants",
] as const;
type DetailColumn = (typeof DETAIL_COLUMNS)[number];
const DATE_COLUMNS: readonly string[] = ["start_date", "end_date", "event_date", "application_date", "registration_date"];

/**
 * Detail list of a card. The request is the card's own query object (plus page/size), so the list is
 * exactly the set behind the number. Without the named level the server answers with the unit breakdown.
 */
export function DrillDialog({
  request,
  ctx,
  cardValue,
}: {
  request: StatsRequest;
  ctx: ResultContext;
  /** Value shown on the card (for the count == rows check). */
  cardValue: number | null;
}) {
  const t = useTranslations("stats.drill");
  const [open, setOpen] = useState(false);
  return (
    <Dialog open={open} onOpenChange={setOpen}>
      <DialogTrigger asChild>
        <Button variant="ghost" size="sm" className="h-7 px-2 text-xs">
          <ListTree aria-hidden="true" />
          {t("open")}
          <span className="sr-only">{`: ${ctx.label}`}</span>
        </Button>
      </DialogTrigger>
      <DialogContent title={ctx.label} description={t("description")} size="xl">
        {open ? <DrillBody request={request} ctx={ctx} cardValue={cardValue} /> : null}
      </DialogContent>
    </Dialog>
  );
}

function DrillBody({ request, ctx, cardValue }: { request: StatsRequest; ctx: ResultContext; cardValue: number | null }) {
  const t = useTranslations("stats.drill");
  const problem = useProblemMessage();
  const fmt = useStatsFormat();
  const date = usePartialDate();
  const refLabels: Partial<Record<DetailColumn, (code: string) => string>> = {
    pub_type: useRefLabel("publication_type"),
    title_code: useRefLabel("academic_title"),
    staff_position: useRefLabel("staff_position"),
    status_code: useRefLabel("project_status"),
  };
  const [page, setPage] = useState(0);
  const q = useQuery({
    queryKey: ["stats", "drill", request, page],
    queryFn: () => statsApi.drill({ ...request, page, size: PAGE_SIZE }),
    placeholderData: keepPreviousData,
  });
  if (q.error) return <Callout variant="danger">{problem(q.error)}</Callout>;
  const data = q.data;
  if (data?.level === "UNIT") {
    return (
      <div className="flex flex-col gap-3">
        <Callout variant="info" title={t("unitLevelTitle")}>
          {t("unitLevelBody")}
        </Callout>
        <ResultView rows={data.rows} ctx={ctx} />
      </div>
    );
  }
  const rows = data?.rows;
  const present = new Set<string>();
  for (const r of rows ?? []) for (const k of Object.keys(r)) if (r[k] !== null && r[k] !== undefined) present.add(k);
  const columns: Column<StatsRow>[] = DETAIL_COLUMNS.filter((c) => present.has(c)).map((c: DetailColumn) => ({
    id: c,
    header: t(`col.${c}`),
    hideBelow: c === "title" || c === "name" || c === "year" ? undefined : "md",
    sortValue: (r) => {
      const v = r[c];
      return typeof v === "number" ? v : v === null || v === undefined ? null : String(v);
    },
    cell: (r) => {
      const v = r[c];
      if (v === null || v === undefined || v === "") return <span className="text-muted">{"—"}</span>;
      if (DATE_COLUMNS.includes(c)) return date(String(v));
      if (c === "amount") {
        return fmt.value(v, { code: "", unit: "MONEY", currency: typeof r.currency === "string" ? r.currency : null });
      }
      if (c === "share") return fmt.plain(v, 3);
      if (c === "title") return <span className="line-clamp-2 font-medium">{String(v)}</span>;
      const label = refLabels[c];
      return label ? label(String(v)) : String(v);
    },
  }));
  const total = data?.total ?? 0;
  // count metrics: card value == number of rows; sum metrics (valueKey): card value == sum of the value column
  const matches = cardValue === null || ctx.fractional || data?.valueKey ? null : cardValue === total;
  return (
    <div className="flex flex-col gap-3">
      {data ? (
        <p className="text-sm text-muted" aria-live="polite">
          {t("total", { total })}
          {matches === true ? ` · ${t("matchesCard")}` : null}
          {data.valueKey === "citations" || data.valueKey === "amount" ? ` · ${t("sumNote")}` : null}
        </p>
      ) : null}
      <DataTable
        caption={t("caption", { metric: ctx.label })}
        columns={columns}
        rows={rows}
        loading={q.isPending}
        getRowId={(r) => String(r.work_id ?? r.record_id ?? r.person_id ?? JSON.stringify(r))}
        empty={<p className="px-4 py-6 text-sm text-muted">{t("empty")}</p>}
        pagination={{ page, size: PAGE_SIZE, total, onPageChange: setPage }}
      />
    </div>
  );
}

/** CSV / XLSX of the card's query object; files carry a user + time watermark and are audited. */
export function ExportMenu({
  request,
  label,
  namedAllowed,
}: {
  request: StatsRequest;
  label: string;
  /** Offer detail rows (stats.export.named, named level, drillable, not S2). */
  namedAllowed: boolean;
}) {
  const t = useTranslations("stats.export");
  const problem = useProblemMessage();
  const [busy, setBusy] = useState(false);
  const run = async (format: "csv" | "xlsx", includeRows: boolean) => {
    setBusy(true);
    try {
      const file = await statsApi.export({ ...request, options: { ...request.options, format, includeRows } });
      const url = URL.createObjectURL(file.blob);
      const a = document.createElement("a");
      a.href = url;
      a.download = file.filename ?? `${request.metric.replace(/\./g, "_")}.${format}`;
      document.body.appendChild(a);
      a.click();
      a.remove();
      setTimeout(() => URL.revokeObjectURL(url), 10_000);
      toast.success(t("done"), t("watermark"));
    } catch (e) {
      toast.error(t("failed"), problem(e));
    } finally {
      setBusy(false);
    }
  };
  return (
    <DropdownMenu>
      <DropdownMenuTrigger asChild>
        <Button variant="ghost" size="sm" className="h-7 px-2 text-xs" loading={busy}>
          <Download aria-hidden="true" />
          {t("button")}
          <span className="sr-only">{`: ${label}`}</span>
        </Button>
      </DropdownMenuTrigger>
      <DropdownMenuContent align="end" className="w-72">
        <DropdownMenuLabel className="text-xs font-normal text-muted">{t("watermark")}</DropdownMenuLabel>
        <DropdownMenuSeparator />
        <DropdownMenuItem onSelect={() => void run("xlsx", false)}>{t("xlsx")}</DropdownMenuItem>
        <DropdownMenuItem onSelect={() => void run("csv", false)}>{t("csv")}</DropdownMenuItem>
        {namedAllowed ? (
          <>
            <DropdownMenuSeparator />
            <DropdownMenuItem onSelect={() => void run("xlsx", true)}>{t("xlsxNamed")}</DropdownMenuItem>
            <DropdownMenuItem onSelect={() => void run("csv", true)}>{t("csvNamed")}</DropdownMenuItem>
          </>
        ) : null}
      </DropdownMenuContent>
    </DropdownMenu>
  );
}
