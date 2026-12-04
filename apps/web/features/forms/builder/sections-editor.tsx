"use client";

import { ArrowDown, ArrowUp, Plus, Trash2 } from "lucide-react";
import { useLocale, useTranslations } from "next-intl";
import { useState } from "react";
import { Button } from "@/components/ui/button";
import { Checkbox } from "@/components/ui/checkbox";
import { FormField } from "@/components/ui/form-field";
import { Input } from "@/components/ui/input";
import { Label } from "@/components/ui/label";
import { LocalizedTextInput } from "@/components/ui/localized-text-input";
import type { FieldDef, FormSection, LocaleCode } from "@/lib/api/types";
import { fromLocalizedValue, resolveText, toLocalizedValue } from "@/lib/localized";
import { useValidationMessage } from "@/lib/use-messages";
import { KEY_PATTERN, move, uniqueKey } from "./schema-utils";

/** Sections group fields under a heading; a field belongs to at most one section ("main" otherwise). */
export function SectionsEditor({
  sections,
  fields,
  onChange,
  requiredLocales,
}: {
  sections: FormSection[];
  fields: FieldDef[];
  onChange: (sections: FormSection[]) => void;
  requiredLocales: readonly LocaleCode[];
}) {
  const t = useTranslations("formBuilder");
  const locale = useLocale();
  const vm = useValidationMessage();
  const [newKey, setNewKey] = useState("");
  const keyOk = KEY_PATTERN.test(newKey) && !sections.some((s) => s.key === newKey);
  const update = (i: number, patch: Partial<FormSection>) => onChange(sections.map((s, j) => (j === i ? { ...s, ...patch } : s)));
  const fieldLabel = (key: string) => {
    const f = fields.find((x) => x.key === key);
    return f ? resolveText(f.label, locale) || key : key;
  };

  return (
    <div className="flex flex-col gap-4">
      <p className="text-sm text-muted">{t("sectionsIntro")}</p>
      {sections.length === 0 ? (
        <p className="rounded-md border border-dashed border-border px-3 py-4 text-center text-sm text-muted">{t("noSections")}</p>
      ) : (
        <ol className="flex flex-col gap-3">
          {sections.map((s, i) => {
            const elsewhere = new Set(sections.filter((_, j) => j !== i).flatMap((x) => x.fields));
            const missing = requiredLocales.filter((l) => !s.label?.[l]?.trim());
            return (
              <li key={s.key} className="flex flex-col gap-3 rounded-md border border-border p-3">
                <div className="flex items-center justify-between gap-2">
                  <code className="font-mono text-sm">{s.key}</code>
                  <div className="flex gap-0.5">
                    <Button variant="ghost" size="icon-sm" disabled={i === 0} aria-label={t("moveUp", { name: s.key })} onClick={() => onChange(move(sections, i, i - 1))}>
                      <ArrowUp aria-hidden="true" />
                    </Button>
                    <Button
                      variant="ghost"
                      size="icon-sm"
                      disabled={i === sections.length - 1}
                      aria-label={t("moveDown", { name: s.key })}
                      onClick={() => onChange(move(sections, i, i + 1))}
                    >
                      <ArrowDown aria-hidden="true" />
                    </Button>
                    <Button variant="ghost" size="icon-sm" aria-label={t("removeSection", { name: s.key })} onClick={() => onChange(sections.filter((_, j) => j !== i))}>
                      <Trash2 aria-hidden="true" />
                    </Button>
                  </div>
                </div>
                <LocalizedTextInput
                  label={t("sectionLabel")}
                  value={toLocalizedValue(s.label)}
                  onChange={(v) => update(i, { label: fromLocalizedValue(v) })}
                  required={requiredLocales}
                  error={missing.length ? vm("missingTranslations") : undefined}
                />
                <fieldset className="flex flex-col gap-1.5">
                  <legend className="mb-1 text-sm font-medium">{t("sectionFields")}</legend>
                  <ul className="grid gap-1.5 sm:grid-cols-2">
                    {fields.map((f) => {
                      const id = `sec-${s.key}-${f.key}`;
                      const checked = s.fields.includes(f.key);
                      return (
                        <li key={f.key} className="flex items-center gap-2">
                          <Checkbox
                            id={id}
                            checked={checked}
                            disabled={!checked && elsewhere.has(f.key)}
                            onCheckedChange={(v) =>
                              update(i, { fields: v === true ? [...s.fields, f.key] : s.fields.filter((k) => k !== f.key) })
                            }
                          />
                          <Label htmlFor={id} className="font-normal">
                            {fieldLabel(f.key)}
                            {!checked && elsewhere.has(f.key) ? <span className="ms-1 text-xs text-muted">{t("inOtherSection")}</span> : null}
                          </Label>
                        </li>
                      );
                    })}
                  </ul>
                  {s.fields.filter((k) => !fields.some((f) => f.key === k)).length > 0 ? (
                    <p className="text-xs font-medium text-danger">{t("sectionUnknownFields")}</p>
                  ) : null}
                </fieldset>
              </li>
            );
          })}
        </ol>
      )}
      <div className="flex flex-col gap-2 sm:flex-row sm:items-end">
        <FormField label={t("newSectionKey")} hint={t("newSectionKeyHint")} error={newKey && !keyOk ? vm("invalid") : undefined}>
          {(p) => <Input {...p} value={newKey} onChange={(e) => setNewKey(e.target.value.toLowerCase())} className="font-mono sm:w-60" />}
        </FormField>
        <Button
          variant="secondary"
          className="sm:mb-6"
          onClick={() => {
            const key = keyOk ? newKey : uniqueKey("section", sections.map((s) => s.key));
            onChange([...sections, { key, label: { tr: null, en: null, az: null }, fields: [] }]);
            setNewKey("");
          }}
        >
          <Plus aria-hidden="true" />
          {t("addSection")}
        </Button>
      </div>
    </div>
  );
}
