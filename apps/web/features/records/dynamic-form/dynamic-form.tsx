"use client";

import { ArrowDown, ArrowUp, Plus, Trash2 } from "lucide-react";
import { useLocale, useTranslations } from "next-intl";
import { useContext, useEffect, useId, useRef, type ComponentType } from "react";
import { Badge } from "@/components/ui/badge";
import { Button } from "@/components/ui/button";
import { Label } from "@/components/ui/label";
import type { FieldDef, FieldType, FormSchema } from "@/lib/api/types";
import { resolveText } from "@/lib/localized";
import { cn } from "@/lib/utils";
import { DynamicFormContext, type DynamicFormContextValue } from "./context";
import { BooleanField } from "./fields/boolean";
import { ContributorsField } from "./fields/contributors";
import { DateField } from "./fields/date";
import { DateRangeField } from "./fields/date-range";
import { IdentifierField } from "./fields/identifier";
import { LocalizedTextField } from "./fields/localized-text";
import { MoneyField } from "./fields/money";
import { NumberField } from "./fields/number";
import { FileField, PersonField, UnitField } from "./fields/references";
import { RefField } from "./fields/ref";
import { SdgField } from "./fields/sdg";
import { TagsField } from "./fields/tags";
import { EmailField, TextareaField, TextField, UrlField } from "./fields/text";
import { AcademicYearField, YearField } from "./fields/year";
import { errorsUnder, groupFields, isFixed, isRequired, isVisible, type ErrorMap, type FormData } from "./rules";
import { InlineError, useFieldErrorText, type FieldProps } from "./shared";

const COMPONENTS: Record<Exclude<FieldType, "repeater">, ComponentType<FieldProps>> = {
  text: TextField,
  textarea: TextareaField,
  localized_text: LocalizedTextField as ComponentType<FieldProps>,
  number: NumberField,
  boolean: BooleanField,
  url: UrlField,
  email: EmailField,
  date: DateField,
  date_range: DateRangeField as ComponentType<FieldProps>,
  year: YearField,
  academic_year: AcademicYearField,
  money: MoneyField as ComponentType<FieldProps>,
  doi: IdentifierField,
  isbn: IdentifierField,
  issn: IdentifierField,
  orcid: IdentifierField,
  ref: RefField,
  contributors: ContributorsField as ComponentType<FieldProps>,
  person: PersonField,
  unit: UnitField,
  file: FileField,
  tags: TagsField,
  sdg: SdgField,
};

/** Types rendered as a group (fieldset + legend) rather than a single labelled control. */
const GROUPS = new Set<FieldType>(["date_range", "money", "contributors", "sdg", "repeater"]);

export interface DynamicFormProps {
  schema: FormSchema;
  value: FormData;
  onChange: (value: FormData) => void;
  /** Server or client errors keyed by path ("title", "period.end", "contributors[1].orcid"). */
  errors?: ErrorMap;
  disabled?: boolean;
  context?: DynamicFormContextValue;
  /** Section brought into view and highlighted on open (e.g. "retraction" for the retracted-article shortcut). */
  focusSection?: string | null;
  /** Note shown at the top of the focused section. */
  focusNote?: string | null;
}

/**
 * Renders a published form definition for create / edit — the same renderer drives the form
 * builder's live preview. visibleIf / requiredIf, sections and help texts follow the definition.
 */
export function DynamicForm({ schema, value, onChange, errors = {}, disabled, context = {}, focusSection, focusNote }: DynamicFormProps) {
  const locale = useLocale();
  // Sections whose every field is fixed by the record type have nothing to show.
  const groups = groupFields(schema).filter((g) => g.fields.some((f) => !isFixed(f)));
  const focused = useRef<HTMLFieldSetElement | null>(null);
  useEffect(() => {
    focused.current?.scrollIntoView({ block: "start" });
  }, []);
  return (
    <DynamicFormContext.Provider value={context}>
      <div className="flex flex-col gap-8">
        {groups.map((g) =>
          g.section ? (
            <fieldset
              key={g.key}
              ref={g.key === focusSection ? focused : undefined}
              className={cn(
                "flex flex-col gap-6 border-t border-border pt-6",
                g.key === focusSection && "scroll-mt-4 rounded-md border border-accent/40 bg-accent-soft/40 p-4",
              )}
            >
              <legend className="float-left mb-1 w-full font-serif text-lg font-semibold">
                {resolveText(g.section.label, locale) || g.section.key}
              </legend>
              {g.key === focusSection && focusNote ? <p className="text-sm text-muted">{focusNote}</p> : null}
              <FieldList fields={g.fields} data={value} onChange={onChange} errors={errors} prefix="" disabled={disabled} />
            </fieldset>
          ) : (
            <FieldList key={g.key} fields={g.fields} data={value} onChange={onChange} errors={errors} prefix="" disabled={disabled} />
          ),
        )}
      </div>
    </DynamicFormContext.Provider>
  );
}

function FieldList({
  fields,
  data,
  onChange,
  errors,
  prefix,
  disabled,
}: {
  fields: readonly FieldDef[];
  data: FormData;
  onChange: (data: FormData) => void;
  errors: ErrorMap;
  prefix: string;
  disabled?: boolean;
}) {
  return (
    <div className="flex flex-col gap-6">
      {fields
        .filter((f) => isVisible(f, data))
        .map((f) => (
          <FieldBlock
            key={f.key}
            field={f}
            value={data[f.key]}
            required={isRequired(f, data)}
            onChange={(v) => {
              const next = { ...data };
              if (v === undefined) delete next[f.key];
              else next[f.key] = v;
              onChange(next);
            }}
            errors={errors}
            path={prefix + f.key}
            disabled={disabled}
          />
        ))}
    </div>
  );
}

function ProvenanceBadge({ field }: { field: FieldDef }) {
  const t = useTranslations("dynamicForm.provenance");
  const { provenance } = useContext(DynamicFormContext);
  const origin = provenance?.[field.core ?? field.key];
  if (!origin) return null;
  return (
    <Badge variant={origin === "MAW" ? "accent" : origin === "ADMIN" ? "warning" : "outline"} title={t(`${origin}Hint`)}>
      {t(origin)}
    </Badge>
  );
}

function FieldBlock({
  field,
  value,
  required,
  onChange,
  errors,
  path,
  disabled,
}: {
  field: FieldDef;
  value: unknown;
  required: boolean;
  onChange: (value: unknown) => void;
  errors: ErrorMap;
  path: string;
  disabled?: boolean;
}) {
  const locale = useLocale();
  const tu = useTranslations("ui");
  const errorText = useFieldErrorText();
  const id = useId();
  const label = resolveText(field.label, locale) || field.key;
  const help = resolveText(field.help, locale);
  const ownError = errorText(errors[path]);
  const helpId = help ? `${id}-help` : undefined;
  const errorId = ownError ? `${id}-error` : undefined;
  const control = {
    id,
    "aria-describedby": [helpId, errorId].filter(Boolean).join(" ") || undefined,
    "aria-invalid": ownError ? (true as const) : undefined,
    "aria-required": required ? (true as const) : undefined,
  };
  const sub = errorsUnder(errors, path);
  const group = GROUPS.has(field.type);

  const heading = (
    <span className="flex flex-wrap items-center gap-2">
      <span>
        {label}
        {required ? (
          <>
            <span aria-hidden="true" className="ms-0.5 text-danger">
              *
            </span>
            <span className="sr-only">{tu("requiredMark")}</span>
          </>
        ) : null}
      </span>
      <ProvenanceBadge field={field} />
    </span>
  );

  const body =
    field.type === "repeater" ? (
      <RepeaterField field={field} value={value} onChange={onChange} errors={errors} path={path} disabled={disabled} label={label} />
    ) : (
      (() => {
        const Component = COMPONENTS[field.type];
        return <Component field={field} value={value} onChange={onChange} control={control} errors={sub} label={label} disabled={disabled} />;
      })()
    );

  const footer = (
    <>
      {help ? (
        <p id={helpId} className="text-xs leading-5 text-muted">
          {help}
        </p>
      ) : null}
      <InlineError id={errorId}>{ownError}</InlineError>
    </>
  );

  if (group) {
    return (
      <fieldset className="flex min-w-0 flex-col gap-2" aria-describedby={control["aria-describedby"]} aria-invalid={control["aria-invalid"]}>
        <legend className="mb-1.5 text-sm leading-5 font-medium text-fg">{heading}</legend>
        {body}
        {footer}
      </fieldset>
    );
  }
  return (
    <div className="flex min-w-0 flex-col gap-1.5">
      <Label htmlFor={id} required={false}>
        {heading}
      </Label>
      {body}
      {footer}
    </div>
  );
}

function RepeaterField({
  field,
  value,
  onChange,
  errors,
  path,
  disabled,
  label,
}: {
  field: FieldDef;
  value: unknown;
  onChange: (value: unknown) => void;
  errors: ErrorMap;
  path: string;
  disabled?: boolean;
  label: string;
}) {
  const t = useTranslations("dynamicForm");
  const items: FormData[] = Array.isArray(value) ? (value as FormData[]) : [];
  const set = (next: FormData[]) => onChange(next);
  const move = (i: number, d: -1 | 1) => {
    const j = i + d;
    if (j < 0 || j >= items.length) return;
    const next = [...items];
    [next[i], next[j]] = [next[j], next[i]];
    set(next);
  };
  return (
    <div className="flex flex-col gap-3">
      {items.length === 0 ? (
        <p className="rounded-md border border-dashed border-border px-3 py-4 text-center text-sm text-muted">{t("noEntries")}</p>
      ) : (
        <ol className="flex flex-col gap-3">
          {items.map((item, i) => (
            <li key={i} className={cn("flex flex-col gap-4 rounded-md border border-border bg-surface-2/40 p-4")}>
              <div className="flex items-center justify-between gap-2">
                <p className="text-sm font-semibold">{t("entry", { label, position: i + 1 })}</p>
                <div className="flex gap-1">
                  <Button variant="ghost" size="icon-sm" disabled={disabled || i === 0} aria-label={t("moveEntryUp", { position: i + 1 })} onClick={() => move(i, -1)}>
                    <ArrowUp aria-hidden="true" />
                  </Button>
                  <Button
                    variant="ghost"
                    size="icon-sm"
                    disabled={disabled || i === items.length - 1}
                    aria-label={t("moveEntryDown", { position: i + 1 })}
                    onClick={() => move(i, 1)}
                  >
                    <ArrowDown aria-hidden="true" />
                  </Button>
                  <Button variant="ghost" size="icon-sm" disabled={disabled} aria-label={t("removeEntry", { position: i + 1 })} onClick={() => set(items.filter((_, j) => j !== i))}>
                    <Trash2 aria-hidden="true" />
                  </Button>
                </div>
              </div>
              <FieldList
                fields={field.fields}
                data={item ?? {}}
                onChange={(d) => set(items.map((x, j) => (j === i ? d : x)))}
                errors={errors}
                prefix={`${path}[${i}].`}
                disabled={disabled}
              />
            </li>
          ))}
        </ol>
      )}
      <Button variant="secondary" size="sm" className="self-start" disabled={disabled} onClick={() => set([...items, {}])}>
        <Plus aria-hidden="true" />
        {t("addEntry")}
      </Button>
    </div>
  );
}
