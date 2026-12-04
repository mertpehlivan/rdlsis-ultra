"use client";

import { useTranslations } from "next-intl";
import { Select } from "@/components/ui/select";
import type { FieldProps } from "../shared";

type Choice = "yes" | "no" | "unset";

/** Tri-state (unanswered / yes / no): an unanswered optional question is not the same as "no". */
export function BooleanField({ value, onChange, control, disabled, field }: FieldProps) {
  const t = useTranslations("dynamicForm");
  const tc = useTranslations("common");
  const current: Choice = value === true ? "yes" : value === false ? "no" : "unset";
  return (
    <Select<Choice>
      {...control}
      value={current}
      disabled={disabled}
      className="max-w-48"
      onValueChange={(v) => onChange(v === "yes" ? true : v === "no" ? false : undefined)}
      options={[
        ...(field.required ? [] : [{ value: "unset" as const, label: t("notAnswered") }]),
        { value: "yes", label: tc("yes") },
        { value: "no", label: tc("no") },
      ]}
    />
  );
}
