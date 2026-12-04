"use client";

import { useLocale, useTranslations } from "next-intl";
import { useId, useMemo } from "react";
import { Combobox } from "@/components/ui/combobox";
import { Input } from "@/components/ui/input";
import { Label } from "@/components/ui/label";
import { displayName, InlineError, useFieldErrorText, type FieldProps } from "../shared";

const PREFERRED = ["TRY", "AZN", "EUR", "USD", "GBP", "CHF", "JPY", "CNY", "RUB"];

function currencies(): string[] {
  try {
    return Intl.supportedValuesOf("currency");
  } catch {
    return PREFERRED;
  }
}

type Money = { amount?: string; currency?: string };

/** {amount: decimal string, currency: ISO 4217}; amounts are never floats. */
export function MoneyField({ value, onChange, control, errors, disabled, label }: FieldProps<Money>) {
  const t = useTranslations("dynamicForm");
  const locale = useLocale();
  const errorText = useFieldErrorText();
  const id = useId();
  const m: Money = value && typeof value === "object" ? value : {};
  const options = useMemo(() => {
    const all = currencies();
    const ordered = [...PREFERRED.filter((c) => all.includes(c)), ...all.filter((c) => !PREFERRED.includes(c))];
    return ordered.map((c) => ({ value: c, label: `${c} · ${displayName(locale, "currency", c)}` }));
  }, [locale]);
  const amountError = errorText(errors[".amount"]);
  const currencyError = errorText(errors[".currency"]);

  return (
    <div className="grid gap-3 sm:grid-cols-[12rem_minmax(0,16rem)]">
      <div className="flex flex-col gap-1">
        <Input
          {...control}
          inputMode="decimal"
          aria-invalid={control["aria-invalid"] ?? (amountError ? true : undefined)}
          aria-label={`${label}: ${t("amount")}`}
          placeholder={t("amount")}
          disabled={disabled}
          className="tabular-nums"
          value={m.amount ?? ""}
          onChange={(e) => onChange({ ...m, amount: e.target.value.replace(",", ".").replace(/\s/g, "") })}
        />
        <InlineError>{amountError}</InlineError>
      </div>
      <div className="flex flex-col gap-1">
        <Label htmlFor={`${id}-cur`} className="sr-only">
          {t("currency")}
        </Label>
        <Combobox
          id={`${id}-cur`}
          aria-invalid={currencyError ? true : undefined}
          value={m.currency ?? null}
          options={options}
          disabled={disabled}
          placeholder={t("currency")}
          onChange={(c) => onChange({ ...m, currency: c ?? undefined })}
        />
        <InlineError>{currencyError}</InlineError>
      </div>
    </div>
  );
}
