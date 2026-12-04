"use client";

import { Languages } from "lucide-react";
import { useLocale, useTranslations } from "next-intl";
import { useId, useState } from "react";
import { Combobox } from "@/components/ui/combobox";
import { Input, Textarea } from "@/components/ui/input";
import { Label } from "@/components/ui/label";
import { LOCALE_CODES } from "@/lib/api/types";
import { displayName, type FieldProps } from "../shared";

/** Languages offered first for the original text; any ISO 639 code can be typed in addition. */
const COMMON = ["tr", "en", "az", "ru", "de", "fr", "ar", "fa", "es", "it", "ka", "kk", "uz", "ky", "tk", "ja", "zh"];

type Value = Record<string, unknown>;

/**
 * Text written once in its original language, with optional translations into the UI languages
 * ({lang, tr, en, az, …}). The original language may be any ISO code (e.g. a Russian title).
 */
export function LocalizedTextField({ field, value, onChange, control, disabled, label }: FieldProps<Value>) {
  const t = useTranslations("dynamicForm");
  const uiLocale = useLocale();
  const id = useId();
  const v: Value = value && typeof value === "object" ? value : {};
  const lang = typeof v.lang === "string" && v.lang ? v.lang : uiLocale;
  const [custom, setCustom] = useState("");
  const long = !field.maxLength || field.maxLength > 400;
  const text = (code: string) => (typeof v[code] === "string" ? (v[code] as string) : "");

  const setText = (code: string, next: string) => onChange({ ...v, lang, [code]: next });
  const setLang = (next: string) => {
    // Move the original text to the new language key so nothing typed is lost.
    const copy: Value = { ...v };
    const original = text(lang);
    delete copy[lang];
    if (original && !text(next)) copy[next] = original;
    onChange({ ...copy, lang: next });
  };

  const options = [...new Set([...COMMON, lang])].map((code) => ({
    value: code,
    label: displayName(uiLocale, "language", code),
    description: code,
  }));
  const translations = LOCALE_CODES.filter((l) => l !== lang);
  const filled = translations.filter((l) => text(l).trim()).length;

  return (
    <div className="flex flex-col gap-3">
      <div className="grid gap-3 sm:grid-cols-[minmax(0,1fr)_14rem]">
        <TextBox
          {...control}
          long={long}
          rows={3}
          lang={lang}
          value={text(lang)}
          disabled={disabled}
          maxLength={field.maxLength ?? undefined}
          onValue={(next) => setText(lang, next)}
        />
        <div className="flex flex-col gap-1">
          <Label htmlFor={`${id}-lang`} className="sr-only">
            {t("originalLanguageOf", { field: label })}
          </Label>
          <Combobox
            id={`${id}-lang`}
            value={lang}
            clearable={false}
            disabled={disabled}
            options={options}
            onChange={(next) => next && setLang(next)}
            onQueryChange={(q) => setCustom(q.trim().toLowerCase())}
            aria-label={t("originalLanguageOf", { field: label })}
          />
          {/^[a-z]{2,3}$/.test(custom) && !options.some((o) => o.value === custom) ? (
            <button type="button" className="self-start text-xs text-accent hover:underline" onClick={() => setLang(custom)}>
              {t("useLanguageCode", { code: custom })}
            </button>
          ) : (
            <span className="text-xs text-muted">{t("originalLanguage")}</span>
          )}
        </div>
      </div>
      <details className="group rounded-md border border-border bg-surface-2/40 px-3 py-2" open={filled > 0}>
        <summary className="flex cursor-pointer items-center gap-2 text-sm font-medium select-none">
          <Languages className="size-4 text-muted" aria-hidden="true" />
          {t("translations", { filled, total: translations.length })}
        </summary>
        <div className="mt-3 flex flex-col gap-3">
          <p className="text-xs text-muted">{t("translationsHint")}</p>
          {translations.map((l) => (
            <div key={l} className="flex flex-col gap-1">
              <Label htmlFor={`${id}-${l}`}>{displayName(uiLocale, "language", l)}</Label>
              <TextBox
                id={`${id}-${l}`}
                long={long}
                rows={2}
                lang={l}
                value={text(l)}
                disabled={disabled}
                maxLength={field.maxLength ?? undefined}
                onValue={(next) => setText(l, next)}
              />
            </div>
          ))}
        </div>
      </details>
    </div>
  );
}

interface TextBoxProps {
  long: boolean;
  rows: number;
  id: string;
  lang: string;
  value: string;
  disabled?: boolean;
  maxLength?: number;
  onValue: (value: string) => void;
  "aria-describedby"?: string;
  "aria-invalid"?: true;
  "aria-required"?: true;
}

function TextBox({ long, rows, onValue, ...props }: TextBoxProps) {
  return long ? (
    <Textarea {...props} rows={rows} onChange={(e) => onValue(e.target.value)} />
  ) : (
    <Input {...props} onChange={(e) => onValue(e.target.value)} />
  );
}
