"use client";

import { AlertCircle } from "lucide-react";
import { useTranslations } from "next-intl";
import { useId, useState, type ReactNode } from "react";
import type { LocaleCode } from "@/lib/api/types";
import { cn } from "@/lib/utils";
import { Input, Textarea } from "./input";
import { Label } from "./label";
import { Tabs, TabsContent, TabsList, TabsTrigger } from "./tabs";

const ORDER: readonly LocaleCode[] = ["tr", "en", "az"];

export type LocalizedValue = Record<LocaleCode, string>;

export interface LocalizedTextInputProps {
  label: ReactNode;
  value: LocalizedValue;
  onChange: (next: LocalizedValue) => void;
  /** Locales that must be filled (institution setting). Missing ones are flagged on their tab. */
  required: readonly LocaleCode[];
  hint?: ReactNode;
  /** Already translated error text. */
  error?: string;
  multiline?: boolean;
  disabled?: boolean;
  maxLength?: number;
}

/**
 * One field in tr / en / az. Each tab shows whether that language is required and still
 * missing, and a summary lists the missing required languages (PLAN P8).
 */
export function LocalizedTextInput({
  label,
  value,
  onChange,
  required,
  hint,
  error,
  multiline = false,
  disabled,
  maxLength,
}: LocalizedTextInputProps) {
  const t = useTranslations("ui");
  const tl = useTranslations("locale");
  const id = useId();
  const [active, setActive] = useState<LocaleCode>(required[0] ?? "tr");
  const missing = ORDER.filter((l) => required.includes(l) && value[l].trim() === "");
  const summaryId = `${id}-missing`;
  const hintId = `${id}-hint`;
  const errorId = `${id}-error`;
  const describedBy = [hint ? hintId : "", missing.length ? summaryId : "", error ? errorId : ""]
    .filter(Boolean)
    .join(" ");

  return (
    <div className="flex flex-col gap-1.5" role="group" aria-labelledby={`${id}-label`}>
      <Label id={`${id}-label`} htmlFor={`${id}-${active}`} required={required.length > 0}>
        {label}
      </Label>
      <Tabs value={active} onValueChange={(v) => setActive(v as LocaleCode)}>
        <TabsList aria-label={tl("label")}>
          {ORDER.map((l) => {
            const isRequired = required.includes(l);
            const isMissing = missing.includes(l);
            return (
              <TabsTrigger key={l} value={l}>
                <span lang={l}>{tl(l)}</span>
                {isMissing ? (
                  <>
                    <span aria-hidden="true" className="size-1.5 rounded-full bg-danger" />
                    <span className="sr-only">{t("localeMissing")}</span>
                  </>
                ) : isRequired ? (
                  <span className="sr-only">{t("localeRequired")}</span>
                ) : null}
              </TabsTrigger>
            );
          })}
        </TabsList>
        {ORDER.map((l) => {
          const common = {
            id: `${id}-${l}`,
            lang: l,
            value: value[l],
            disabled,
            maxLength,
            "aria-describedby": describedBy || undefined,
            "aria-invalid": (missing.includes(l) && !!error) || undefined,
            "aria-required": required.includes(l) || undefined,
            onChange: (e: { target: { value: string } }) => onChange({ ...value, [l]: e.target.value }),
          };
          return (
            <TabsContent key={l} value={l} className="mt-2">
              {multiline ? <Textarea {...common} rows={3} /> : <Input {...common} />}
            </TabsContent>
          );
        })}
      </Tabs>
      {hint ? (
        <p id={hintId} className="text-xs leading-5 text-muted">
          {hint}
        </p>
      ) : null}
      {missing.length > 0 ? (
        <p id={summaryId} className={cn("text-xs leading-5", error ? "text-danger" : "text-muted")}>
          {t("missingLocales", { locales: missing.map((l) => tl(l)).join(", ") })}
        </p>
      ) : null}
      {error ? (
        <p id={errorId} className="flex items-start gap-1.5 text-xs leading-5 font-medium text-danger">
          <AlertCircle className="mt-0.5 size-3.5 shrink-0" aria-hidden="true" />
          <span>{error}</span>
        </p>
      ) : null}
    </div>
  );
}
