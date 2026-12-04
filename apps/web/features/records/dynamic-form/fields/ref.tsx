"use client";

import { X } from "lucide-react";
import { useTranslations } from "next-intl";
import { Badge } from "@/components/ui/badge";
import { RefSelect, useRefLabel } from "@/features/reference/ref-options";
import type { FieldProps } from "../shared";

/** One code (or several with `multiple`) from a reference list, searchable. */
export function RefField({ field, value, onChange, control, disabled, label }: FieldProps) {
  const t = useTranslations("dynamicForm");
  const refLabel = useRefLabel(field.list);
  if (!field.list) return <p className="text-sm text-muted">{t("noList")}</p>;

  if (!field.multiple) {
    return (
      <RefSelect
        {...control}
        list={field.list}
        only={field.allowedCodes ?? undefined}
        disabled={disabled}
        value={typeof value === "string" ? value : null}
        onChange={(v) => onChange(v ?? undefined)}
      />
    );
  }

  const selected = Array.isArray(value) ? value.map(String) : [];
  return (
    <div className="flex flex-col gap-2">
      {selected.length > 0 ? (
        <ul className="flex flex-wrap gap-1.5" aria-label={label}>
          {selected.map((code) => (
            <li key={code}>
              <Badge variant="accent" className="py-1 pe-1">
                {refLabel(code)}
                <button
                  type="button"
                  disabled={disabled}
                  className="inline-flex size-4 items-center justify-center rounded-full hover:bg-accent/15"
                  aria-label={t("removeValue", { value: refLabel(code) })}
                  onClick={() => onChange(selected.filter((c) => c !== code))}
                >
                  <X aria-hidden="true" />
                </button>
              </Badge>
            </li>
          ))}
        </ul>
      ) : null}
      <RefSelect
        {...control}
        list={field.list}
        only={field.allowedCodes ?? undefined}
        disabled={disabled}
        value={null}
        exclude={selected}
        placeholder={t("addValue")}
        onChange={(v) => v && onChange([...selected, v])}
      />
    </div>
  );
}
