"use client";

import { X } from "lucide-react";
import { useTranslations } from "next-intl";
import { useId, useState } from "react";
import { Badge } from "@/components/ui/badge";
import { FormField } from "@/components/ui/form-field";
import { Input, Textarea } from "@/components/ui/input";
import { Label } from "@/components/ui/label";
import { Select } from "@/components/ui/select";
import { Switch } from "@/components/ui/switch";
import { RefSelect, useRefLabel } from "@/features/reference/ref-options";
import type { FieldDef, FieldType } from "@/lib/api/types";

/** Field types that can carry neither a default nor a fixed value (server: form_value_not_supported). */
export const NO_FORM_VALUE = new Set<FieldType>(["repeater", "contributors", "file"]);
/** Structured values edited as JSON. */
const JSON_VALUE = new Set<FieldType>(["localized_text", "date_range", "money", "tags", "sdg"]);

export type ValueMode = "none" | "default" | "fixed";

export function valueModeOf(f: FieldDef): ValueMode {
  if (f.fixedValue !== null && f.fixedValue !== undefined) return "fixed";
  if (f.default !== null && f.default !== undefined) return "default";
  return "none";
}

/** Client checks mirroring the publish gate (allowed_codes_empty, an empty preset value). */
export function valueRulesProblems(f: FieldDef): { allowedEmpty: boolean; valueMissing: boolean } {
  const mode = valueModeOf(f);
  const value = mode === "fixed" ? f.fixedValue : mode === "default" ? f.default : null;
  return {
    allowedEmpty: f.type === "ref" && Array.isArray(f.allowedCodes) && f.allowedCodes.length === 0,
    valueMissing: mode !== "none" && (value === "" || (Array.isArray(value) && value.length === 0)),
  };
}

/**
 * Allowed codes (ref only), default value and fixed value of a field (katalog §6.1). The server re-checks
 * everything at the publish gate; this keeps the obvious mistakes out of the draft.
 */
export function ValueRulesEditor({
  field,
  onChange,
  touched,
}: {
  field: FieldDef;
  onChange: (patch: Partial<FieldDef>) => void;
  touched: boolean;
}) {
  const t = useTranslations("formBuilder");
  const ids = useId();
  const mode = valueModeOf(field);
  const problems = valueRulesProblems(field);
  const restricted = Array.isArray(field.allowedCodes);
  const supported = !NO_FORM_VALUE.has(field.type);
  const value = mode === "fixed" ? field.fixedValue : mode === "default" ? field.default : null;
  const setValue = (v: unknown) => onChange(mode === "fixed" ? { fixedValue: v, default: null } : { default: v, fixedValue: null });

  return (
    <section className="flex flex-col gap-4 rounded-md border border-border p-3" aria-labelledby={`${ids}-title`}>
      <h3 id={`${ids}-title`} className="text-sm font-semibold">
        {t("valuesTitle")}
      </h3>
      {field.type === "ref" && field.list ? (
        <div className="flex flex-col gap-3">
          <div className="flex items-center gap-3">
            <Switch
              id={`${ids}-restrict`}
              checked={restricted}
              onCheckedChange={(on) => onChange({ allowedCodes: on ? [] : null })}
            />
            <Label htmlFor={`${ids}-restrict`}>{t("allowedCodesToggle")}</Label>
          </div>
          {restricted ? (
            <AllowedCodes
              list={field.list}
              codes={field.allowedCodes ?? []}
              onChange={(codes) => onChange({ allowedCodes: codes })}
              error={touched && problems.allowedEmpty ? t("allowedCodesEmpty") : undefined}
            />
          ) : null}
        </div>
      ) : null}

      {supported ? (
        <>
          <FormField label={t("valueMode")} hint={t("valueModeHint")}>
            {(p) => (
              <Select<ValueMode>
                {...p}
                value={mode}
                onValueChange={(m) => {
                  const keep = value ?? "";
                  onChange(
                    m === "none"
                      ? { default: null, fixedValue: null }
                      : m === "fixed"
                        ? { fixedValue: keep, default: null }
                        : { default: keep, fixedValue: null },
                  );
                }}
                options={[
                  { value: "none", label: t("valueModeNone") },
                  { value: "default", label: t("valueModeDefault") },
                  { value: "fixed", label: t("valueModeFixed") },
                ]}
              />
            )}
          </FormField>
          {mode !== "none" ? (
            <ValueInput field={field} value={value} onChange={setValue} error={touched && problems.valueMissing ? t("valueRequired") : undefined} />
          ) : null}
        </>
      ) : (
        <p className="text-sm text-muted">{t("valueNotSupported")}</p>
      )}
    </section>
  );
}

function AllowedCodes({
  list,
  codes,
  onChange,
  error,
}: {
  list: string;
  codes: string[];
  onChange: (codes: string[]) => void;
  error?: string;
}) {
  const t = useTranslations("formBuilder");
  const label = useRefLabel(list);
  const id = useId();
  return (
    <div className="flex flex-col gap-2">
      <Label htmlFor={id}>{t("allowedCodesLabel")}</Label>
      {codes.length > 0 ? (
        <ul className="flex flex-wrap gap-1.5" aria-label={t("allowedCodesLabel")}>
          {codes.map((code) => (
            <li key={code}>
              <Badge variant="accent" className="py-1 pe-1">
                {label(code)}
                <code className="font-mono text-[0.65rem] opacity-70">{code}</code>
                <button
                  type="button"
                  className="inline-flex size-4 items-center justify-center rounded-full hover:bg-accent/15"
                  aria-label={t("removeAllowedCode", { code })}
                  onClick={() => onChange(codes.filter((c) => c !== code))}
                >
                  <X aria-hidden="true" />
                </button>
              </Badge>
            </li>
          ))}
        </ul>
      ) : null}
      <RefSelect
        id={id}
        list={list}
        value={null}
        exclude={codes}
        placeholder={t("addAllowedCode")}
        aria-describedby={`${id}-hint`}
        aria-invalid={error ? true : undefined}
        onChange={(v) => v && onChange([...codes, v])}
      />
      <p id={`${id}-hint`} className="text-xs leading-5 text-muted">
        {t("allowedCodesHint")}
      </p>
      {error ? <p className="text-xs font-medium text-danger">{error}</p> : null}
    </div>
  );
}

/** Editor of one preset value, shaped by the field type. */
function ValueInput({
  field,
  value,
  onChange,
  error,
}: {
  field: FieldDef;
  value: unknown;
  onChange: (value: unknown) => void;
  error?: string;
}) {
  const t = useTranslations("formBuilder");
  const tc = useTranslations("common");
  const label = useRefLabel(field.list);
  const [json, setJson] = useState(() => (JSON_VALUE.has(field.type) && value !== "" ? JSON.stringify(value ?? null) : ""));
  const [jsonError, setJsonError] = useState(false);

  if (field.type === "ref" && field.list) {
    const only = field.allowedCodes ?? undefined;
    if (!field.multiple) {
      return (
        <FormField label={t("valueLabel")} error={error} required>
          {(p) => (
            <RefSelect {...p} list={field.list!} only={only} value={typeof value === "string" && value ? value : null} onChange={(v) => onChange(v ?? "")} />
          )}
        </FormField>
      );
    }
    const selected = Array.isArray(value) ? value.map(String) : [];
    return (
      <FormField label={t("valueLabel")} error={error} required>
        {(p) => (
          <div className="flex flex-col gap-2">
            {selected.length > 0 ? (
              <ul className="flex flex-wrap gap-1.5" aria-label={t("valueLabel")}>
                {selected.map((code) => (
                  <li key={code}>
                    <Badge variant="accent" className="py-1 pe-1">
                      {label(code)}
                      <button
                        type="button"
                        className="inline-flex size-4 items-center justify-center rounded-full hover:bg-accent/15"
                        aria-label={t("removeAllowedCode", { code })}
                        onClick={() => onChange(selected.filter((c) => c !== code))}
                      >
                        <X aria-hidden="true" />
                      </button>
                    </Badge>
                  </li>
                ))}
              </ul>
            ) : null}
            <RefSelect {...p} list={field.list!} only={only} value={null} exclude={selected} onChange={(v) => v && onChange([...selected, v])} />
          </div>
        )}
      </FormField>
    );
  }
  if (field.type === "boolean") {
    return (
      <FormField label={t("valueLabel")} error={error} required>
        {(p) => (
          <Select<"true" | "false">
            {...p}
            value={value === true ? "true" : value === false ? "false" : undefined}
            onValueChange={(v) => onChange(v === "true")}
            options={[
              { value: "true", label: tc("yes") },
              { value: "false", label: tc("no") },
            ]}
          />
        )}
      </FormField>
    );
  }
  if (JSON_VALUE.has(field.type)) {
    return (
      <FormField label={t("valueLabel")} hint={t("valueJsonHint")} error={jsonError ? t("valueInvalidJson") : error} required>
        {(p) => (
          <Textarea
            {...p}
            rows={3}
            value={json}
            spellCheck={false}
            className="font-mono"
            onChange={(e) => {
              setJson(e.target.value);
              try {
                onChange(JSON.parse(e.target.value));
                setJsonError(false);
              } catch {
                setJsonError(true);
                onChange("");
              }
            }}
          />
        )}
      </FormField>
    );
  }
  if (field.type === "number") {
    return (
      <FormField label={t("valueLabel")} error={error} required>
        {(p) => (
          <Input
            {...p}
            inputMode="decimal"
            defaultValue={typeof value === "number" ? String(value) : ""}
            onChange={(e) => onChange(e.target.value.trim() === "" || Number.isNaN(Number(e.target.value)) ? "" : Number(e.target.value))}
          />
        )}
      </FormField>
    );
  }
  return (
    <FormField label={t("valueLabel")} error={error} required>
      {(p) => <Input {...p} value={typeof value === "string" ? value : value === null || value === undefined ? "" : String(value)} onChange={(e) => onChange(e.target.value)} />}
    </FormField>
  );
}
