"use client";

import { AlertCircle } from "lucide-react";
import { useTranslations } from "next-intl";
import { useCallback } from "react";
import type { FieldControlProps } from "@/components/ui/form-field";
import type { FieldDef } from "@/lib/api/types";
import type { ErrorMap } from "./rules";

export interface FieldProps<V = unknown> {
  field: FieldDef;
  value: V | undefined;
  onChange: (value: unknown) => void;
  /** id + aria wiring for the primary control. */
  control: FieldControlProps;
  /** Errors below this field, relative to it (".end", "[1].orcid"). */
  errors: ErrorMap;
  /** Resolved field label (for aria labels of secondary controls). */
  label: string;
  disabled?: boolean;
}

const KNOWN = new Set([
  "required",
  "invalid_type",
  "too_long",
  "pattern_mismatch",
  "invalid_language",
  "original_language_missing",
  "invalid_number",
  "below_min",
  "above_max",
  "invalid_boolean",
  "invalid_url",
  "invalid_email",
  "invalid_date",
  "date_precision",
  "invalid_year",
  "year_out_of_range",
  "invalid_academic_year",
  "ongoing_not_allowed",
  "end_with_ongoing",
  "end_before_start",
  "invalid_currency",
  "invalid_doi",
  "invalid_isbn",
  "invalid_issn",
  "invalid_orcid",
  "unknown_reference",
  "invalid_sdg",
  "invalid_reference",
  "unknown_field",
  "owner_not_in_contributors",
  "code_not_allowed",
  "fixed_value_mismatch",
]);

/** Translates a form-engine error code (dynamicForm.errors.*). */
export function useFieldErrorText() {
  const t = useTranslations("dynamicForm.errors");
  return useCallback(
    (code: string | undefined) => {
      if (!code) return undefined;
      return KNOWN.has(code) ? t(code as "required") : t("invalid");
    },
    [t],
  );
}

export function InlineError({ id, children }: { id?: string; children: string | undefined }) {
  if (!children) return null;
  return (
    <p id={id} className="flex items-start gap-1.5 text-xs leading-5 font-medium text-danger">
      <AlertCircle className="mt-0.5 size-3.5 shrink-0" aria-hidden="true" />
      <span>{children}</span>
    </p>
  );
}

/** Display names for ISO language and currency codes in the UI language. */
export function displayName(locale: string, type: "language" | "currency", code: string): string {
  try {
    return new Intl.DisplayNames([locale], { type }).of(code) ?? code;
  } catch {
    return code;
  }
}
