"use client";

import { useTranslations } from "next-intl";
import { useId } from "react";
import { Checkbox } from "@/components/ui/checkbox";
import { Label } from "@/components/ui/label";
import { InlineError, useFieldErrorText, type FieldProps } from "../shared";
import { PartialDateInput } from "./date";

type Range = { start?: string | null; end?: string | null; ongoing?: boolean };

/** {start, end, ongoing}; "ongoing" replaces the end date when the definition allows it. */
export function DateRangeField({ field, value, onChange, control, errors, disabled, label }: FieldProps<Range>) {
  const t = useTranslations("dynamicForm");
  const errorText = useFieldErrorText();
  const id = useId();
  const r: Range = value && typeof value === "object" ? value : {};
  const set = (patch: Partial<Range>) => onChange({ start: r.start ?? null, end: r.end ?? null, ongoing: !!r.ongoing, ...patch });
  const startError = errorText(errors[".start"]);
  const endError = errorText(errors[".end"] ?? errors[".ongoing"]);

  return (
    <div className="flex flex-col gap-3">
      <div className="grid gap-4 sm:grid-cols-2">
        <div className="flex flex-col gap-1.5">
          <Label htmlFor={control.id}>{t("rangeStart")}</Label>
          <PartialDateInput
            {...control}
            aria-invalid={startError ? true : undefined}
            aria-label={`${label}: ${t("rangeStart")}`}
            precision={field.precision}
            disabled={disabled}
            value={r.start ?? ""}
            onChange={(v) => set({ start: v || null })}
          />
          <InlineError>{startError}</InlineError>
        </div>
        <div className="flex flex-col gap-1.5">
          <Label htmlFor={`${id}-end`}>{t("rangeEnd")}</Label>
          <PartialDateInput
            id={`${id}-end`}
            aria-invalid={endError ? true : undefined}
            aria-label={`${label}: ${t("rangeEnd")}`}
            precision={field.precision}
            disabled={disabled || !!r.ongoing}
            value={r.ongoing ? "" : (r.end ?? "")}
            onChange={(v) => set({ end: v || null })}
          />
          <InlineError>{endError}</InlineError>
        </div>
      </div>
      {field.allowOngoing ? (
        <div className="flex items-center gap-2">
          <Checkbox
            id={`${id}-ongoing`}
            checked={!!r.ongoing}
            disabled={disabled}
            onCheckedChange={(c) => set({ ongoing: c === true, end: c === true ? null : (r.end ?? null) })}
          />
          <Label htmlFor={`${id}-ongoing`}>{t("ongoing")}</Label>
        </div>
      ) : null}
    </div>
  );
}
