"use client";

import { useTranslations } from "next-intl";
import { useId, useState } from "react";
import { Input } from "@/components/ui/input";
import { Select } from "@/components/ui/select";
import type { DatePrecision } from "@/lib/api/types";
import type { FieldProps } from "../shared";

function precisionOf(v: string): DatePrecision {
  return v.length === 10 ? "day" : v.length === 7 ? "month" : "year";
}

/** Converts a partial ISO date to another precision without losing the year. */
function convert(v: string, to: DatePrecision): string {
  if (!v) return "";
  if (to === "year") return v.slice(0, 4);
  if (to === "month") return v.length >= 7 ? v.slice(0, 7) : "";
  return v.length === 10 ? v : "";
}

export interface PartialDateInputProps {
  value: string;
  onChange: (value: string) => void;
  /** Fixed precision from the form definition; null lets the user choose. */
  precision: DatePrecision | null;
  id?: string;
  disabled?: boolean;
  "aria-describedby"?: string;
  "aria-invalid"?: true;
  "aria-required"?: true;
  "aria-label"?: string;
}

/** ISO date at year, month or day precision ("2024", "2024-05", "2024-05-17"). */
export function PartialDateInput({ value, onChange, precision, ...control }: PartialDateInputProps) {
  const t = useTranslations("dynamicForm");
  const selectId = useId();
  const [chosen, setChosen] = useState<DatePrecision>(() => (value ? precisionOf(value) : "day"));
  const current = precision ?? chosen;

  const input =
    current === "year" ? (
      <Input
        {...control}
        inputMode="numeric"
        maxLength={4}
        placeholder={t("yearPlaceholder")}
        className="w-28"
        value={value.slice(0, 4)}
        onChange={(e) => onChange(e.target.value.replace(/\D/g, ""))}
      />
    ) : current === "month" ? (
      <Input
        {...control}
        type="month"
        placeholder={t("monthPlaceholder")}
        className="w-44"
        value={value.length >= 7 ? value.slice(0, 7) : ""}
        onChange={(e) => onChange(e.target.value)}
      />
    ) : (
      <Input {...control} type="date" className="w-44" value={value.length === 10 ? value : ""} onChange={(e) => onChange(e.target.value)} />
    );

  if (precision) return input;
  return (
    <div className="flex flex-wrap items-center gap-2">
      {input}
      <Select<DatePrecision>
        id={selectId}
        aria-label={t("precision")}
        value={current}
        disabled={control.disabled}
        className="w-36"
        onValueChange={(p) => {
          setChosen(p);
          onChange(convert(value, p));
        }}
        options={[
          { value: "year", label: t("precisionYear") },
          { value: "month", label: t("precisionMonth") },
          { value: "day", label: t("precisionDay") },
        ]}
      />
    </div>
  );
}

export function DateField({ field, value, onChange, control, disabled }: FieldProps) {
  return (
    <PartialDateInput
      {...control}
      disabled={disabled}
      precision={field.precision}
      value={typeof value === "string" ? value : ""}
      onChange={onChange}
    />
  );
}
