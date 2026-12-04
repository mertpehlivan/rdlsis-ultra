"use client";

import { Input, Textarea } from "@/components/ui/input";
import type { FieldProps } from "../shared";

const str = (v: unknown) => (typeof v === "string" ? v : v === undefined || v === null ? "" : String(v));

export function TextField({ field, value, onChange, control, disabled }: FieldProps) {
  return (
    <Input
      {...control}
      value={str(value)}
      maxLength={field.maxLength ?? undefined}
      disabled={disabled}
      onChange={(e) => onChange(e.target.value)}
    />
  );
}

export function TextareaField({ field, value, onChange, control, disabled }: FieldProps) {
  return (
    <Textarea
      {...control}
      value={str(value)}
      rows={4}
      maxLength={field.maxLength ?? undefined}
      disabled={disabled}
      onChange={(e) => onChange(e.target.value)}
    />
  );
}

export function UrlField({ value, onChange, control, disabled }: FieldProps) {
  return (
    <Input
      {...control}
      type="url"
      inputMode="url"
      placeholder="https://"
      spellCheck={false}
      value={str(value)}
      disabled={disabled}
      onChange={(e) => onChange(e.target.value)}
    />
  );
}

export function EmailField({ value, onChange, control, disabled }: FieldProps) {
  return (
    <Input
      {...control}
      type="email"
      spellCheck={false}
      value={str(value)}
      disabled={disabled}
      onChange={(e) => onChange(e.target.value)}
    />
  );
}
