"use client";

import { useTranslations } from "next-intl";
import { useState } from "react";
import { Callout } from "@/components/ui/callout";
import { UnitPicker } from "@/features/org/unit-picker";
import type { FieldProps } from "../shared";
import { PersonSearch } from "./person-search";

/** A colleague of the institution (stored as the person id). */
export function PersonField({ value, onChange, control, disabled }: FieldProps) {
  const t = useTranslations("dynamicForm");
  const [label, setLabel] = useState<string | undefined>(undefined);
  return (
    <PersonSearch
      {...control}
      disabled={disabled}
      value={typeof value === "string" ? value : null}
      selectedLabel={label ?? t("linkedPerson")}
      placeholder={t("searchColleaguePlaceholder")}
      onSelect={(p) => {
        setLabel(p?.displayName);
        onChange(p?.id ?? undefined);
      }}
    />
  );
}

/** A unit of the institution's organisation tree. */
export function UnitField({ value, onChange, control, disabled }: FieldProps) {
  return (
    <UnitPicker {...control} disabled={disabled} value={typeof value === "string" ? value : null} onChange={(v) => onChange(v ?? undefined)} />
  );
}

/** File uploads arrive with the document store; the field is shown but cannot be filled yet. */
export function FileField() {
  const t = useTranslations("dynamicForm");
  return <Callout variant="info">{t("fileUnavailable")}</Callout>;
}
