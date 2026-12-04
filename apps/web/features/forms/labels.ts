"use client";

import { useLocale, useTranslations } from "next-intl";
import { useCallback } from "react";
import type { FieldType } from "@/lib/api/types";
import { resolveText } from "@/lib/localized";
import { useRecordGroups, useRecordTypes } from "./types-query";

/** Group label from the API (GET /forms/groups, else the types' groupName); unlisted groups show their code. */
export function useGroupLabel() {
  const locale = useLocale();
  const groups = useRecordGroups();
  const types = useRecordTypes();
  return useCallback(
    (code: string) => {
      const name = groups.data?.find((g) => g.code === code)?.name ?? types.data?.find((x) => x.groupCode === code)?.groupName;
      return resolveText(name, locale) || code;
    },
    [groups.data, types.data, locale],
  );
}

export function useFieldTypeLabel() {
  const t = useTranslations("fieldTypes");
  return useCallback((type: FieldType) => t(type), [t]);
}

const SCHEMA_CODES = new Set([
  "invalid_key",
  "duplicate_key",
  "unknown_type",
  "missing_required_translation",
  "core_not_allowed_in_repeater",
  "unknown_core_field",
  "core_type_locked",
  "core_bound_twice",
  "core_field_missing",
  "unknown_reference_list",
  "repeater_without_fields",
  "invalid_pattern",
  "min_greater_than_max",
  "invalid_condition",
  "hidden_required",
  "unknown_field",
  "field_in_two_sections",
  "removed_without_transform",
  "type_changed",
  "list_changed_without_map",
  "now_required_without_default",
  "new_required_without_default",
  "allowed_codes_not_ref",
  "allowed_codes_empty",
  "unknown_allowed_code",
  "duplicate_allowed_code",
  "default_and_fixed",
  "form_value_not_supported",
  "fixed_value_without_map",
  "code_not_allowed",
  "unknown_reference",
]);

/** Form-definition check codes (draft/check, publish_blocked). */
export function useSchemaProblemText() {
  const t = useTranslations("formBuilder.problems");
  return useCallback((code: string) => (SCHEMA_CODES.has(code) ? t(code as "invalid_key") : t("other", { code })), [t]);
}
