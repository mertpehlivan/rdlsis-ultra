"use client";

import { useTranslations } from "next-intl";
import { Input } from "@/components/ui/input";
import type { FieldProps } from "../shared";

export function YearField({ value, onChange, control, disabled }: FieldProps) {
  const t = useTranslations("dynamicForm");
  return (
    <Input
      {...control}
      inputMode="numeric"
      maxLength={4}
      placeholder={t("yearPlaceholder")}
      className="w-28"
      disabled={disabled}
      value={value === undefined || value === null ? "" : String(value)}
      onChange={(e) => onChange(e.target.value.replace(/\D/g, ""))}
    />
  );
}

/** "2025-2026": the user types the first year, the second follows. */
export function AcademicYearField({ value, onChange, control, disabled }: FieldProps) {
  const t = useTranslations("dynamicForm");
  const first = typeof value === "string" ? value.slice(0, 4) : "";
  const complete = /^\d{4}$/.test(first);
  return (
    <div className="flex items-center gap-2">
      <Input
        {...control}
        inputMode="numeric"
        maxLength={4}
        placeholder={t("yearPlaceholder")}
        className="w-28"
        disabled={disabled}
        value={first}
        onChange={(e) => {
          const y = e.target.value.replace(/\D/g, "");
          onChange(/^\d{4}$/.test(y) ? `${y}-${Number(y) + 1}` : y);
        }}
      />
      <span className="text-muted" aria-hidden="true">
        {"–"}
      </span>
      <span className="w-16 text-sm tabular-nums text-muted" aria-live="polite">
        {complete ? Number(first) + 1 : ""}
      </span>
    </div>
  );
}
