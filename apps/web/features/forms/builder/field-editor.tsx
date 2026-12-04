"use client";

import { useQuery } from "@tanstack/react-query";
import { Lock } from "lucide-react";
import { useLocale, useTranslations } from "next-intl";
import { useId, useState, type FormEvent } from "react";
import { Button } from "@/components/ui/button";
import { Callout } from "@/components/ui/callout";
import { Combobox } from "@/components/ui/combobox";
import { Dialog, DialogContent, DialogFooter } from "@/components/ui/dialog";
import { FormField } from "@/components/ui/form-field";
import { Input } from "@/components/ui/input";
import { Label } from "@/components/ui/label";
import { LocalizedTextInput } from "@/components/ui/localized-text-input";
import { Select } from "@/components/ui/select";
import { Switch } from "@/components/ui/switch";
import { referenceAdminApi } from "@/lib/api/endpoints";
import { FIELD_TYPES, type Condition, type DatePrecision, type FieldDef, type FieldType, type LocaleCode } from "@/lib/api/types";
import { fromLocalizedValue, resolveText, toLocalizedValue } from "@/lib/localized";
import { useValidationMessage } from "@/lib/use-messages";
import { useFieldTypeLabel } from "../labels";
import { FieldListEditor } from "./field-list-editor";
import { KEY_PATTERN } from "./schema-utils";
import { NO_FORM_VALUE, ValueRulesEditor, valueModeOf, valueRulesProblems } from "./value-rules-editor";

const WITH_LENGTH = new Set<FieldType>(["text", "textarea", "localized_text"]);
const WITH_PATTERN = new Set<FieldType>(["text", "textarea"]);
const WITH_PRECISION = new Set<FieldType>(["date", "date_range"]);

export function FieldEditorDialog({
  open,
  field,
  isNew,
  siblings,
  requiredLocales,
  onClose,
  onSave,
}: {
  open: boolean;
  field: FieldDef | null;
  isNew: boolean;
  siblings: FieldDef[];
  requiredLocales: readonly LocaleCode[];
  onClose: () => void;
  onSave: (field: FieldDef) => void;
}) {
  const t = useTranslations("formBuilder");
  return (
    <Dialog open={open} onOpenChange={(o) => !o && onClose()}>
      {open && field ? (
        <DialogContent size="xl" title={isNew ? t("addField") : t("editFieldTitle")} description={field.key}>
          <FieldEditorForm
            key={field.key}
            initial={field}
            siblings={siblings}
            requiredLocales={requiredLocales}
            onCancel={onClose}
            onSave={onSave}
          />
        </DialogContent>
      ) : null}
    </Dialog>
  );
}

function ConditionEditor({
  label,
  value,
  onChange,
  siblings,
}: {
  label: string;
  value: Condition | null;
  onChange: (c: Condition | null) => void;
  siblings: FieldDef[];
}) {
  const t = useTranslations("formBuilder");
  const locale = useLocale();
  const id = useId();
  const [text, setText] = useState((value?.values ?? []).map(String).join(", "));
  const options = siblings.map((s) => ({ value: s.key, label: `${resolveText(s.label, locale) || s.key} (${s.key})` }));
  return (
    <div className="flex flex-col gap-3 rounded-md border border-border p-3">
      <div className="flex items-center gap-3">
        <Switch
          id={`${id}-on`}
          checked={!!value}
          disabled={siblings.length === 0}
          onCheckedChange={(on) => onChange(on ? { field: siblings[0]?.key ?? "", values: [] } : null)}
        />
        <Label htmlFor={`${id}-on`}>{label}</Label>
      </div>
      {value ? (
        <div className="grid gap-3 sm:grid-cols-2">
          <FormField label={t("conditionField")}>
            {(p) => <Select<string> {...p} value={value.field} onValueChange={(v) => onChange({ ...value, field: v })} options={options} />}
          </FormField>
          <FormField label={t("conditionValues")} hint={t("conditionValuesHint")}>
            {(p) => (
              <Input
                {...p}
                value={text}
                onChange={(e) => {
                  setText(e.target.value);
                  const values = e.target.value
                    .split(",")
                    .map((s) => s.trim())
                    .filter(Boolean);
                  onChange({ ...value, values });
                }}
                spellCheck={false}
                className="font-mono"
              />
            )}
          </FormField>
        </div>
      ) : null}
    </div>
  );
}

function FieldEditorForm({
  initial,
  siblings,
  requiredLocales,
  onCancel,
  onSave,
}: {
  initial: FieldDef;
  siblings: FieldDef[];
  requiredLocales: readonly LocaleCode[];
  onCancel: () => void;
  onSave: (field: FieldDef) => void;
}) {
  const t = useTranslations("formBuilder");
  const tc = useTranslations("common");
  const vm = useValidationMessage();
  const typeLabel = useFieldTypeLabel();
  const ids = useId();
  const [f, setF] = useState<FieldDef>(initial);
  const [label, setLabel] = useState(toLocalizedValue(initial.label));
  const [help, setHelp] = useState(toLocalizedValue(initial.help));
  const [touched, setTouched] = useState(false);
  const lists = useQuery({ queryKey: ["admin", "reference", "lists"], queryFn: referenceAdminApi.lists, retry: false, staleTime: 5 * 60_000 });
  const locked = !!f.core;
  const set = <K extends keyof FieldDef>(k: K, v: FieldDef[K]) => setF((x) => ({ ...x, [k]: v }));

  const keyOk = KEY_PATTERN.test(f.key) && !siblings.some((s) => s.key === f.key);
  const labelMissing = requiredLocales.filter((l) => !label[l].trim());
  const helpFilled = help.tr.trim() || help.en.trim() || help.az.trim();
  const helpMissing = helpFilled ? requiredLocales.filter((l) => !help[l].trim()) : [];
  const minMaxOk = f.min === null || f.max === null || f.min <= f.max;
  const listOk = f.type !== "ref" || !!f.list;
  const repeaterOk = f.type !== "repeater" || f.fields.length > 0;
  // A filled default or fixed value satisfies `required` (katalog §6.1), so hidden + required is then allowed.
  const hiddenRequired = f.hidden && f.required && valueModeOf(f) === "none";
  const valueProblems = valueRulesProblems(f);
  const patternOk = (() => {
    if (!f.pattern) return true;
    try {
      new RegExp(f.pattern);
      return true;
    } catch {
      return false;
    }
  })();

  const submit = (e: FormEvent) => {
    e.preventDefault();
    setTouched(true);
    if (
      !keyOk ||
      labelMissing.length ||
      helpMissing.length ||
      !minMaxOk ||
      !listOk ||
      !repeaterOk ||
      hiddenRequired ||
      !patternOk ||
      valueProblems.allowedEmpty ||
      valueProblems.valueMissing
    ) {
      return;
    }
    const helpText = fromLocalizedValue(help);
    const mode = NO_FORM_VALUE.has(f.type) ? "none" : valueModeOf(f);
    onSave({
      ...f,
      label: fromLocalizedValue(label),
      help: helpText.tr || helpText.en || helpText.az ? helpText : null,
      list: f.type === "ref" ? f.list : null,
      multiple: f.type === "ref" ? f.multiple : false,
      precision: WITH_PRECISION.has(f.type) ? f.precision : null,
      allowOngoing: f.type === "date_range" ? f.allowOngoing : false,
      min: f.type === "number" ? f.min : null,
      max: f.type === "number" ? f.max : null,
      maxLength: WITH_LENGTH.has(f.type) ? f.maxLength : null,
      pattern: WITH_PATTERN.has(f.type) && f.pattern ? f.pattern : null,
      fields: f.type === "repeater" ? f.fields : [],
      visibleIf: f.visibleIf?.field ? f.visibleIf : null,
      requiredIf: f.requiredIf?.field ? f.requiredIf : null,
      allowedCodes: f.type === "ref" ? (f.allowedCodes ?? null) : null,
      default: mode === "default" ? f.default : null,
      fixedValue: mode === "fixed" ? f.fixedValue : null,
    });
  };

  const num = (v: string): number | null => (v.trim() === "" || Number.isNaN(Number(v)) ? null : Number(v));
  const listOptions = (lists.data ?? []).map((l) => ({ value: l.code, label: l.code, description: resolveText(l.name, "tr") || undefined }));
  const typeOptions = FIELD_TYPES.map((ft) => ({ value: ft, label: typeLabel(ft) }));

  return (
    <form onSubmit={submit} noValidate className="flex flex-col gap-5">
      {locked ? (
        <Callout variant="info" title={t("coreFieldTitle")}>
          <span className="inline-flex items-center gap-1.5">
            <Lock className="size-3.5" aria-hidden="true" />
            {t("coreFieldBody", { core: f.core ?? "" })}
          </span>
        </Callout>
      ) : null}
      <div className="grid gap-5 sm:grid-cols-2">
        <FormField label={t("fieldKey")} hint={t("fieldKeyHint")} error={touched && !keyOk ? vm("invalid") : undefined} required>
          {(p) => (
            <Input
              {...p}
              value={f.key}
              readOnly={locked}
              onChange={(e) => set("key", e.target.value.toLowerCase())}
              spellCheck={false}
              className="font-mono read-only:bg-surface-2"
              maxLength={63}
            />
          )}
        </FormField>
        <FormField label={t("fieldType")} hint={locked ? t("coreTypeLocked") : undefined} required>
          {(p) => (
            <Select<FieldType> {...p} value={f.type} disabled={locked} onValueChange={(v) => set("type", v)} options={typeOptions} />
          )}
        </FormField>
      </div>
      <LocalizedTextInput
        label={t("fieldLabel")}
        value={label}
        onChange={setLabel}
        required={requiredLocales}
        error={touched && labelMissing.length ? vm("missingTranslations") : undefined}
        maxLength={300}
      />
      <LocalizedTextInput
        label={t("fieldHelp")}
        value={help}
        onChange={setHelp}
        required={helpFilled ? requiredLocales : []}
        error={touched && helpMissing.length ? vm("missingTranslations") : undefined}
        multiline
        hint={t("fieldHelpHint")}
      />
      <div className="flex flex-wrap gap-6">
        <div className="flex items-center gap-3">
          <Switch id={`${ids}-req`} checked={f.required} onCheckedChange={(v) => set("required", v)} />
          <Label htmlFor={`${ids}-req`}>{t("fieldRequired")}</Label>
        </div>
        <div className="flex items-center gap-3">
          <Switch id={`${ids}-hid`} checked={f.hidden} onCheckedChange={(v) => set("hidden", v)} />
          <Label htmlFor={`${ids}-hid`}>{t("fieldHidden")}</Label>
        </div>
      </div>
      {hiddenRequired ? <Callout variant="warning">{t("hiddenRequired")}</Callout> : null}

      {f.type === "ref" ? (
        <div className="grid gap-5 sm:grid-cols-2">
          <FormField label={t("fieldList")} hint={t("fieldListHint")} error={touched && !listOk ? vm("required") : undefined} required>
            {(p) =>
              lists.isError ? (
                <Input {...p} value={f.list ?? ""} onChange={(e) => set("list", e.target.value || null)} className="font-mono" />
              ) : (
                <Combobox {...p} value={f.list} options={listOptions} loading={lists.isPending} onChange={(v) => set("list", v)} />
              )
            }
          </FormField>
          <div className="flex items-end gap-3 pb-2">
            <Switch id={`${ids}-mul`} checked={f.multiple} onCheckedChange={(v) => set("multiple", v)} />
            <Label htmlFor={`${ids}-mul`}>{t("fieldMultiple")}</Label>
          </div>
        </div>
      ) : null}

      {WITH_PRECISION.has(f.type) ? (
        <div className="grid gap-5 sm:grid-cols-2">
          <FormField label={t("fieldPrecision")} hint={t("fieldPrecisionHint")}>
            {(p) => (
              <Select<DatePrecision | "free">
                {...p}
                value={f.precision ?? "free"}
                onValueChange={(v) => set("precision", v === "free" ? null : v)}
                options={[
                  { value: "free", label: t("precisionFree") },
                  { value: "year", label: t("precisionYear") },
                  { value: "month", label: t("precisionMonth") },
                  { value: "day", label: t("precisionDay") },
                ]}
              />
            )}
          </FormField>
          {f.type === "date_range" ? (
            <div className="flex items-end gap-3 pb-2">
              <Switch id={`${ids}-ong`} checked={f.allowOngoing} onCheckedChange={(v) => set("allowOngoing", v)} />
              <Label htmlFor={`${ids}-ong`}>{t("fieldAllowOngoing")}</Label>
            </div>
          ) : null}
        </div>
      ) : null}

      {f.type === "number" ? (
        <div className="grid gap-5 sm:grid-cols-2">
          <FormField label={t("fieldMin")} error={touched && !minMaxOk ? t("minMax") : undefined}>
            {(p) => <Input {...p} inputMode="decimal" defaultValue={f.min ?? ""} onChange={(e) => set("min", num(e.target.value))} />}
          </FormField>
          <FormField label={t("fieldMax")}>
            {(p) => <Input {...p} inputMode="decimal" defaultValue={f.max ?? ""} onChange={(e) => set("max", num(e.target.value))} />}
          </FormField>
        </div>
      ) : null}

      {WITH_LENGTH.has(f.type) ? (
        <div className="grid gap-5 sm:grid-cols-2">
          <FormField label={t("fieldMaxLength")}>
            {(p) => (
              <Input
                {...p}
                inputMode="numeric"
                defaultValue={f.maxLength ?? ""}
                onChange={(e) => set("maxLength", num(e.target.value))}
                className="max-w-40"
              />
            )}
          </FormField>
          {WITH_PATTERN.has(f.type) ? (
            <FormField label={t("fieldPattern")} hint={t("fieldPatternHint")} error={touched && !patternOk ? t("patternInvalid") : undefined}>
              {(p) => (
                <Input {...p} value={f.pattern ?? ""} onChange={(e) => set("pattern", e.target.value || null)} spellCheck={false} className="font-mono" />
              )}
            </FormField>
          ) : null}
        </div>
      ) : null}

      {f.type === "repeater" ? (
        <section className="flex flex-col gap-2 rounded-md border border-border p-3" aria-labelledby={`${ids}-sub`}>
          <h3 id={`${ids}-sub`} className="text-sm font-semibold">
            {t("subFields")}
          </h3>
          <FieldListEditor fields={f.fields} onChange={(fields) => set("fields", fields)} requiredLocales={requiredLocales} />
          {touched && !repeaterOk ? <p className="text-xs font-medium text-danger">{t("repeaterEmpty")}</p> : null}
        </section>
      ) : null}

      <ValueRulesEditor field={f} touched={touched} onChange={(patch) => setF((x) => ({ ...x, ...patch }))} />

      <div className="grid gap-3 lg:grid-cols-2">
        <ConditionEditor label={t("visibleIf")} value={f.visibleIf} onChange={(c) => set("visibleIf", c)} siblings={siblings} />
        <ConditionEditor label={t("requiredIf")} value={f.requiredIf} onChange={(c) => set("requiredIf", c)} siblings={siblings} />
      </div>

      <DialogFooter>
        <Button variant="secondary" onClick={onCancel}>
          {tc("cancel")}
        </Button>
        <Button type="submit">{t("applyField")}</Button>
      </DialogFooter>
    </form>
  );
}
