"use client";

import { CheckCircle2 } from "lucide-react";
import { useTranslations } from "next-intl";
import { Input } from "@/components/ui/input";
import type { FieldType } from "@/lib/api/types";
import { isValidIsbn, isValidIssn, isValidOrcid, normalizeDoi, normalizeOrcid } from "../rules";
import type { FieldProps } from "../shared";

type IdType = Extract<FieldType, "doi" | "isbn" | "issn" | "orcid">;

const CHECK: Record<IdType, (v: string) => boolean> = {
  doi: (v) => normalizeDoi(v) !== null,
  isbn: isValidIsbn,
  issn: isValidIssn,
  orcid: isValidOrcid,
};

const FORMAT: Record<IdType, string> = {
  doi: "10.1234/abcd.5678",
  isbn: "978-605-1234-56-7",
  issn: "1234-5679",
  orcid: "0000-0002-1825-0097",
};

/** DOI / ISBN / ISSN / ORCID with a live format hint (checksums verified as you type). */
export function IdentifierField({ field, value, onChange, control, disabled }: FieldProps) {
  const t = useTranslations("dynamicForm");
  const type = field.type as IdType;
  const text = typeof value === "string" ? value : "";
  const filled = text.trim().length > 0;
  const valid = filled && CHECK[type](text);
  return (
    <div className="flex flex-col gap-1">
      <div className="relative max-w-md">
        <Input
          {...control}
          value={text}
          spellCheck={false}
          autoComplete="off"
          disabled={disabled}
          placeholder={FORMAT[type]}
          className="pe-9 font-mono"
          onChange={(e) => onChange(e.target.value)}
          onBlur={() => {
            if (type === "orcid" && filled) onChange(normalizeOrcid(text));
            if (type === "doi" && valid) onChange(normalizeDoi(text));
          }}
        />
        {valid ? (
          <CheckCircle2 className="absolute end-3 top-1/2 size-4 -translate-y-1/2 text-success" aria-hidden="true" />
        ) : null}
      </div>
      <p className="text-xs text-muted" aria-live="polite">
        {!filled ? t(`format.${type}`, { example: FORMAT[type] }) : valid ? t("formatValid") : t(`formatInvalid.${type}`)}
      </p>
    </div>
  );
}
