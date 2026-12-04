"use client";

import { X } from "lucide-react";
import { useTranslations } from "next-intl";
import { useState } from "react";
import { Badge } from "@/components/ui/badge";
import { Input } from "@/components/ui/input";
import type { FieldProps } from "../shared";

/** Free keywords; Enter, comma or semicolon adds; duplicates (case-insensitive) are ignored. */
export function TagsField({ value, onChange, control, disabled, label }: FieldProps) {
  const t = useTranslations("dynamicForm");
  const [draft, setDraft] = useState("");
  const tags = Array.isArray(value) ? value.map(String) : [];

  const add = (raw: string) => {
    const parts = raw
      .split(/[,;]/)
      .map((s) => s.trim())
      .filter((s) => s && s.length <= 200);
    const next = [...tags];
    for (const p of parts) if (!next.some((x) => x.toLocaleLowerCase() === p.toLocaleLowerCase())) next.push(p);
    onChange(next);
    setDraft("");
  };

  return (
    <div className="flex flex-col gap-2">
      {tags.length > 0 ? (
        <ul className="flex flex-wrap gap-1.5" aria-label={label}>
          {tags.map((tag) => (
            <li key={tag}>
              <Badge variant="neutral" className="py-1 pe-1">
                {tag}
                <button
                  type="button"
                  disabled={disabled}
                  className="inline-flex size-4 items-center justify-center rounded-full hover:bg-surface-3"
                  aria-label={t("removeValue", { value: tag })}
                  onClick={() => onChange(tags.filter((x) => x !== tag))}
                >
                  <X aria-hidden="true" />
                </button>
              </Badge>
            </li>
          ))}
        </ul>
      ) : null}
      <Input
        {...control}
        value={draft}
        disabled={disabled}
        placeholder={t("tagsPlaceholder")}
        onChange={(e) => {
          if (/[,;]/.test(e.target.value)) add(e.target.value);
          else setDraft(e.target.value);
        }}
        onKeyDown={(e) => {
          if (e.key === "Enter") {
            e.preventDefault();
            if (draft.trim()) add(draft);
          } else if (e.key === "Backspace" && !draft && tags.length > 0) {
            onChange(tags.slice(0, -1));
          }
        }}
        onBlur={() => {
          if (draft.trim()) add(draft);
        }}
      />
    </div>
  );
}
