"use client";

import { useQuery, useQueryClient } from "@tanstack/react-query";
import { Coins, Pencil, Plus, Trash2 } from "lucide-react";
import { useFormatter, useTranslations } from "next-intl";
import { useId, useMemo, useState } from "react";
import { ConfirmDialog } from "@/components/ui/alert-dialog";
import { Badge } from "@/components/ui/badge";
import { Button } from "@/components/ui/button";
import { Callout } from "@/components/ui/callout";
import { DataTable, type Column } from "@/components/ui/data-table";
import { Dialog, DialogContent, DialogFooter } from "@/components/ui/dialog";
import { EmptyState } from "@/components/ui/empty-state";
import { Input, Textarea } from "@/components/ui/input";
import { Label } from "@/components/ui/label";
import { Select } from "@/components/ui/select";
import { Skeleton } from "@/components/ui/skeleton";
import { toast } from "@/components/ui/toast";
import type { ExchangeRate } from "@/lib/api/analytics-types";
import { statsAdminApi } from "@/lib/api/endpoints";
import { isApiError } from "@/lib/api/errors";
import { useInstant, useLocalDate } from "@/lib/use-format";
import { useProblemMessage } from "@/lib/use-messages";

export const RATES_KEY = ["stats", "admin", "exchange-rates"] as const;
const ALL = "_all";
const CURRENCY = /^[A-Z]{3}$/;
const YEAR = /^\d{4}$/;
const DECIMAL = /^\d+(\.\d+)?$/;

/** A 403 on an administrative action usually means the session is not MFA-verified. */
function useAdminProblem() {
  const problem = useProblemMessage();
  const t = useTranslations("stats.admin");
  return (e: unknown) => (isApiError(e) && e.code === "forbidden" ? `${problem(e)} ${t("privilegedHint")}` : problem(e));
}

/** The rate date: the API sends an ISO local date ("2024-12-31"); anything else is not shown. */
function rateDay(value: string | null): string {
  return value && /^\d{4}-\d{2}-\d{2}$/.test(value) ? value : "";
}

function rateNumber(r: number | string): number {
  return typeof r === "number" ? r : Number(r);
}

/**
 * Exchange-rate table (istatistik §2.9): one rate per currency and year into the institution's base
 * currency, with source label and date. Conversions never guess; a currency-year without a rate stays
 * unconverted and is reported as such. Updates are versioned and audited.
 */
export function ExchangeRatesAdmin() {
  const t = useTranslations("exchangeRates");
  const format = useFormatter();
  const instant = useInstant();
  const localDate = useLocalDate();
  const problem = useAdminProblem();
  const queryClient = useQueryClient();
  const table = useQuery({ queryKey: RATES_KEY, queryFn: statsAdminApi.exchangeRates });
  const [currency, setCurrency] = useState<string>(ALL);
  const [editing, setEditing] = useState<ExchangeRate | "new" | null>(null);
  const [removing, setRemoving] = useState<ExchangeRate | null>(null);
  const filterId = useId();

  const base = table.data?.baseCurrency ?? "";
  const currencies = useMemo(() => [...new Set((table.data?.rates ?? []).map((r) => r.currency.trim()))].sort(), [table.data]);
  const rows = useMemo(
    () => (table.data?.rates ?? []).filter((r) => currency === ALL || r.currency.trim() === currency),
    [table.data, currency],
  );
  const refresh = () => queryClient.invalidateQueries({ queryKey: RATES_KEY });

  const columns: Column<ExchangeRate>[] = [
    {
      id: "currency",
      header: t("colCurrency"),
      sortValue: (r) => r.currency,
      cell: (r) => <span className="font-mono font-medium">{r.currency.trim()}</span>,
    },
    { id: "year", header: t("colYear"), sortValue: (r) => r.year, cell: (r) => r.year },
    {
      id: "rate",
      header: t("colRate"),
      className: "text-end",
      sortValue: (r) => rateNumber(r.rate),
      cell: (r) => (
        <span className="tabular-nums" title={t("rateMeaning", { currency: r.currency.trim(), rate: String(r.rate), base: r.baseCurrency.trim() })}>
          {format.number(rateNumber(r.rate), { maximumFractionDigits: 6 })}
          <span className="ms-1 text-xs text-muted">{r.baseCurrency.trim()}</span>
        </span>
      ),
    },
    {
      id: "source",
      header: t("colSource"),
      hideBelow: "md",
      cell: (r) => (
        <span className="flex min-w-0 flex-col">
          <span className="break-words">{r.sourceLabel}</span>
          {r.rateDate ? <span className="text-xs text-muted">{localDate(rateDay(r.rateDate))}</span> : null}
        </span>
      ),
    },
    {
      id: "note",
      header: t("colNote"),
      hideBelow: "lg",
      cell: (r) => <span className="line-clamp-2 text-xs text-muted">{r.note ?? ""}</span>,
    },
    {
      id: "updated",
      header: t("colUpdated"),
      hideBelow: "lg",
      cell: (r) => <span className="whitespace-nowrap text-xs text-muted">{instant(r.updatedAt)}</span>,
    },
  ];

  if (table.isPending) return <Skeleton className="h-72" />;
  if (table.isError) return <Callout variant="danger">{problem(table.error)}</Callout>;

  return (
    <div className="flex flex-col gap-4">
      <Callout variant="info" title={t("baseTitle", { base })}>
        {t("baseBody", { base })}
      </Callout>
      <div className="flex flex-col gap-3 sm:flex-row sm:items-end sm:justify-between">
        <div className="flex flex-col gap-1.5">
          <Label htmlFor={filterId}>{t("filterCurrency")}</Label>
          <Select
            id={filterId}
            className="w-full sm:w-48"
            value={currency}
            onValueChange={setCurrency}
            options={[{ value: ALL, label: t("allCurrencies") }, ...currencies.map((c) => ({ value: c, label: c }))]}
          />
        </div>
        <Button onClick={() => setEditing("new")}>
          <Plus aria-hidden="true" />
          {t("add")}
        </Button>
      </div>
      <DataTable
        caption={t("tableCaption", { base })}
        columns={columns}
        rows={rows}
        getRowId={(r) => r.id}
        empty={<EmptyState icon={Coins} title={t("emptyTitle")} description={t("emptyBody", { base })} />}
        rowActions={(r) => (
          <div className="flex gap-1">
            <Button variant="ghost" size="icon-sm" aria-label={t("editRate", { currency: r.currency.trim(), year: r.year })} onClick={() => setEditing(r)}>
              <Pencil aria-hidden="true" />
            </Button>
            <Button variant="ghost" size="icon-sm" aria-label={t("deleteRate", { currency: r.currency.trim(), year: r.year })} onClick={() => setRemoving(r)}>
              <Trash2 aria-hidden="true" />
            </Button>
          </div>
        )}
      />
      <p className="text-xs text-muted">{t("auditNote")}</p>
      {editing ? (
        <RateDialog
          key={editing === "new" ? "new" : editing.id}
          rate={editing === "new" ? null : editing}
          base={base}
          onClose={() => setEditing(null)}
          onSaved={refresh}
        />
      ) : null}
      <ConfirmDialog
        open={removing !== null}
        onOpenChange={(o) => !o && setRemoving(null)}
        title={t("deleteTitle", { currency: removing?.currency.trim() ?? "", year: removing?.year ?? 0 })}
        description={t("deleteBody")}
        confirmLabel={t("delete")}
        destructive
        onConfirm={async () => {
          await statsAdminApi.deleteRate(removing!.id);
          toast.success(t("deleted"));
          await refresh();
        }}
      />
    </div>
  );
}

function RateDialog({
  rate,
  base,
  onClose,
  onSaved,
}: {
  rate: ExchangeRate | null;
  base: string;
  onClose: () => void;
  onSaved: () => Promise<void>;
}) {
  const t = useTranslations("exchangeRates");
  const tc = useTranslations("common");
  const problem = useAdminProblem();
  const ids = { currency: useId(), year: useId(), rate: useId(), source: useId(), date: useId(), note: useId() };
  const [currency, setCurrency] = useState(rate?.currency.trim() ?? "");
  const [year, setYear] = useState(rate ? String(rate.year) : String(new Date().getFullYear() - 1));
  const [value, setValue] = useState(rate ? String(rate.rate) : "");
  const [source, setSource] = useState(rate?.sourceLabel ?? "");
  const [date, setDate] = useState(rateDay(rate?.rateDate ?? null));
  const [note, setNote] = useState(rate?.note ?? "");
  const [touched, setTouched] = useState(false);
  const [pending, setPending] = useState(false);
  const [error, setError] = useState<string | null>(null);
  const [stale, setStale] = useState(false);

  const currencyOk = CURRENCY.test(currency) && currency !== base;
  const yearOk = YEAR.test(year) && Number(year) >= 1950 && Number(year) <= 2200;
  const rateOk = DECIMAL.test(value) && Number(value) > 0;
  const sourceOk = source.trim().length > 0 && source.trim().length <= 300;
  const valid = (rate !== null || (currencyOk && yearOk)) && rateOk && sourceOk;

  const save = async () => {
    setTouched(true);
    if (!valid) return;
    setPending(true);
    setError(null);
    setStale(false);
    const body = { rate: Number(value), sourceLabel: source.trim(), rateDate: date || null, note: note.trim() || null };
    try {
      if (rate) {
        await statsAdminApi.updateRate(rate.id, { ...body, version: rate.version });
      } else {
        await statsAdminApi.createRate({ ...body, currency, year: Number(year), baseCurrency: base || undefined });
      }
      toast.success(rate ? t("updated") : t("created"));
      await onSaved();
      onClose();
    } catch (e) {
      if (isApiError(e) && e.code === "stale_version") setStale(true);
      setError(problem(e));
    } finally {
      setPending(false);
    }
  };

  const fieldError = (ok: boolean, message: string, id: string) =>
    touched && !ok ? (
      <p id={`${id}-error`} className="text-xs text-danger">
        {message}
      </p>
    ) : null;

  return (
    <Dialog open onOpenChange={(o) => !o && onClose()}>
      <DialogContent
        title={rate ? t("editTitle", { currency: rate.currency.trim(), year: rate.year }) : t("addTitle")}
        description={t("dialogDescription", { base })}
        size="lg"
      >
        <form
          noValidate
          className="flex flex-col gap-4"
          onSubmit={(e) => {
            e.preventDefault();
            void save();
          }}
        >
          <div className="grid gap-4 sm:grid-cols-3">
            <div className="flex flex-col gap-1.5">
              <Label htmlFor={ids.currency} required>
                {t("colCurrency")}
              </Label>
              {rate ? (
                <p id={ids.currency} className="font-mono text-sm font-medium">
                  {rate.currency.trim()} <Badge variant="outline">{t("fixed")}</Badge>
                </p>
              ) : (
                <Input
                  id={ids.currency}
                  className="w-28 font-mono uppercase"
                  maxLength={3}
                  autoComplete="off"
                  value={currency}
                  onChange={(e) => setCurrency(e.target.value.toUpperCase().replace(/[^A-Z]/g, ""))}
                  aria-invalid={touched && !currencyOk ? true : undefined}
                  aria-describedby={`${ids.currency}-hint ${ids.currency}-error`}
                />
              )}
              {!rate ? (
                <p id={`${ids.currency}-hint`} className="text-xs text-muted">
                  {t("currencyHint")}
                </p>
              ) : null}
              {!rate ? fieldError(currencyOk, currency === base && base ? t("currencyIsBase", { base }) : t("currencyInvalid"), ids.currency) : null}
            </div>
            <div className="flex flex-col gap-1.5">
              <Label htmlFor={ids.year} required>
                {t("colYear")}
              </Label>
              {rate ? (
                <p id={ids.year} className="text-sm font-medium">
                  {rate.year}
                </p>
              ) : (
                <Input
                  id={ids.year}
                  className="w-28"
                  inputMode="numeric"
                  maxLength={4}
                  value={year}
                  onChange={(e) => setYear(e.target.value.replace(/\D/g, ""))}
                  aria-invalid={touched && !yearOk ? true : undefined}
                  aria-describedby={`${ids.year}-error`}
                />
              )}
              {!rate ? fieldError(yearOk, t("yearInvalid"), ids.year) : null}
            </div>
            <div className="flex flex-col gap-1.5">
              <Label htmlFor={ids.rate} required>
                {t("colRate")}
              </Label>
              <Input
                id={ids.rate}
                className="w-40"
                inputMode="decimal"
                value={value}
                onChange={(e) => setValue(e.target.value.replace(",", ".").replace(/[^\d.]/g, ""))}
                aria-invalid={touched && !rateOk ? true : undefined}
                aria-describedby={`${ids.rate}-hint ${ids.rate}-error`}
              />
              <p id={`${ids.rate}-hint`} className="text-xs text-muted">
                {t("rateHint", { currency: currency || "USD", base })}
              </p>
              {fieldError(rateOk, t("rateInvalid"), ids.rate)}
            </div>
          </div>
          <div className="grid gap-4 sm:grid-cols-[minmax(0,1fr)_12rem]">
            <div className="flex flex-col gap-1.5">
              <Label htmlFor={ids.source} required>
                {t("colSource")}
              </Label>
              <Input
                id={ids.source}
                maxLength={300}
                value={source}
                placeholder={t("sourcePlaceholder")}
                onChange={(e) => setSource(e.target.value)}
                aria-invalid={touched && !sourceOk ? true : undefined}
                aria-describedby={`${ids.source}-error`}
              />
              {fieldError(sourceOk, t("sourceRequired"), ids.source)}
            </div>
            <div className="flex flex-col gap-1.5">
              <Label htmlFor={ids.date}>{t("rateDate")}</Label>
              <Input id={ids.date} type="date" value={date} onChange={(e) => setDate(e.target.value)} />
            </div>
          </div>
          <div className="flex flex-col gap-1.5">
            <Label htmlFor={ids.note}>{t("note")}</Label>
            <Textarea id={ids.note} rows={2} maxLength={1000} value={note} onChange={(e) => setNote(e.target.value)} aria-describedby={`${ids.note}-hint`} />
            <p id={`${ids.note}-hint`} className="text-xs text-muted">
              {t("noteHint")}
            </p>
          </div>
          {error ? (
            <Callout
              variant="danger"
              role="alert"
              action={
                stale ? (
                  <Button
                    type="button"
                    size="sm"
                    variant="secondary"
                    onClick={() => {
                      void onSaved();
                      onClose();
                    }}
                  >
                    {t("reload")}
                  </Button>
                ) : undefined
              }
            >
              {error}
            </Callout>
          ) : null}
          <DialogFooter className="mt-0">
            <Button type="button" variant="secondary" onClick={onClose}>
              {tc("cancel")}
            </Button>
            <Button type="submit" loading={pending}>
              {tc("save")}
            </Button>
          </DialogFooter>
        </form>
      </DialogContent>
    </Dialog>
  );
}
