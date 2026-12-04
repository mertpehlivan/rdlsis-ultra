"use client";

import { useFormatter, useTranslations } from "next-intl";
import { useCallback } from "react";
import { CEFR_LEVELS, type CefrLevel, type Employment } from "@/lib/api/ops-types";

export function isCefr(value: unknown): value is CefrLevel {
  return typeof value === "string" && (CEFR_LEVELS as readonly string[]).includes(value);
}

/** "March 2019" / "2019" / "" at the precision the record has. */
export function useYearMonth(): (year: number | null | undefined, month: number | null | undefined) => string {
  const format = useFormatter();
  return useCallback(
    (year, month) => {
      if (!year) return "";
      if (!month) return String(year);
      return format.dateTime(new Date(year, month - 1, 1), { year: "numeric", month: "long" });
    },
    [format],
  );
}

/** Employment period: "March 2019 – June 2022", "2019 – present", or "start unknown – 2015". */
export function useEmploymentPeriod(): (e: Pick<Employment, "startYear" | "startMonth" | "endYear" | "endMonth">) => string {
  const t = useTranslations("cvProfile");
  const ym = useYearMonth();
  return useCallback(
    (e) => {
      const start = ym(e.startYear, e.startMonth) || t("startUnknown");
      const end = e.endYear ? ym(e.endYear, e.endMonth) : t("present");
      return `${start} – ${end}`;
    },
    [t, ym],
  );
}

/** Localised month names (1–12) for selects. */
export function useMonthOptions(): { value: string; label: string }[] {
  const format = useFormatter();
  return Array.from({ length: 12 }, (_, i) => ({
    value: String(i + 1),
    label: format.dateTime(new Date(2000, i, 1), { month: "long" }),
  }));
}

/** Free-text year field → number, null (empty) or NaN (invalid). */
export function parseYear(value: string): number | null {
  const v = value.trim();
  if (!v) return null;
  return /^\d{4}$/.test(v) && Number(v) >= 1900 && Number(v) <= 2200 ? Number(v) : Number.NaN;
}
