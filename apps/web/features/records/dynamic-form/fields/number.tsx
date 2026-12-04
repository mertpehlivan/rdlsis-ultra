"use client";

import { Input } from "@/components/ui/input";
import type { FieldProps } from "../shared";

/** Kept as text while typing (decimal comma tolerated) and sent as a decimal string. */
export function NumberField({ field, value, onChange, control, disabled }: FieldProps) {
  const text = value === undefined || value === null ? "" : String(value);
  return (
    <Input
      {...control}
      inputMode="decimal"
      value={text}
      disabled={disabled}
      min={field.min ?? undefined}
      max={field.max ?? undefined}
      className="max-w-48 tabular-nums"
      onChange={(e) => onChange(e.target.value.replace(",", "."))}
    />
  );
}
