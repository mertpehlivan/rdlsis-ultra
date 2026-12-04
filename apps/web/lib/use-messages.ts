"use client";

import { useTranslations } from "next-intl";
import { useCallback } from "react";
import type { FieldValues, Path, UseFormSetError } from "react-hook-form";
import { isApiError } from "@/lib/api/errors";
import { LIMITS, isValidationKey, validationKeyForServerCode } from "@/lib/validation-keys";

/**
 * Translates any thrown error into a user-facing message (problem `code` → messages.problem). A 429 whose
 * response said how long to wait (Retry-After) names the wait instead of the generic "try again later".
 */
export function useProblemMessage(): (error: unknown) => string {
  const t = useTranslations("problem");
  return useCallback(
    (error: unknown) => {
      if (!isApiError(error)) return t("unknown", LIMITS);
      const wait = error.status === 429 ? error.retryAfter : null;
      if (wait !== null && wait > 0) {
        return wait < 60 ? t("retryInSeconds", { seconds: wait }) : t("retryInMinutes", { minutes: Math.ceil(wait / 60) });
      }
      return t(error.code, LIMITS);
    },
    [t],
  );
}

/** Translates a zod/react-hook-form message key (validation.*). */
export function useValidationMessage(): (message: string | undefined) => string | undefined {
  const t = useTranslations("validation");
  return useCallback(
    (message: string | undefined) => {
      if (!message) return undefined;
      return t(isValidationKey(message) ? message : "invalid", LIMITS);
    },
    [t],
  );
}

/**
 * Copies `validation_failed` field errors onto a form. `fields` maps server field paths
 * (e.g. "admin.email") to form field names; unmapped fields are ignored (the form-level
 * problem message still explains the failure). Returns true when at least one field was set.
 */
export function applyServerFieldErrors<T extends FieldValues>(
  error: unknown,
  setError: UseFormSetError<T>,
  fields: Record<string, Path<T>>,
): boolean {
  if (!isApiError(error) || error.code !== "validation_failed") return false;
  let applied = false;
  for (const e of error.errors) {
    const target = fields[e.field];
    if (target) {
      setError(target, { type: "server", message: validationKeyForServerCode(e.code) });
      applied = true;
    }
  }
  return applied;
}
