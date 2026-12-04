"use client";

import { useFormatter } from "next-intl";
import { useCallback } from "react";

/** ISO local date ("2026-11-05") → localized medium date; empty for null. */
export function useLocalDate(): (iso: string | null | undefined) => string {
  const format = useFormatter();
  return useCallback(
    (iso: string | null | undefined) => {
      if (!iso) return "";
      const d = new Date(/^\d{4}-\d{2}-\d{2}$/.test(iso) ? `${iso}T00:00:00` : iso);
      return Number.isNaN(d.getTime()) ? iso : format.dateTime(d, { dateStyle: "medium" });
    },
    [format],
  );
}

/** Instant (ISO text or epoch millis, as SQL rows deliver them) → localized date and time. */
export function useInstant(): (value: string | number | null | undefined) => string {
  const format = useFormatter();
  return useCallback(
    (value: string | number | null | undefined) => {
      if (value === null || value === undefined || value === "") return "";
      const d = new Date(value);
      return Number.isNaN(d.getTime()) ? String(value) : format.dateTime(d, { dateStyle: "medium", timeStyle: "short" });
    },
    [format],
  );
}

/** Partial ISO date ("2024", "2024-05", "2024-05-17") → localized text at the same precision. */
export function usePartialDate(): (value: string | null | undefined) => string {
  const format = useFormatter();
  return useCallback(
    (value: string | null | undefined) => {
      if (!value) return "";
      if (/^\d{4}$/.test(value)) return value;
      if (/^\d{4}-\d{2}$/.test(value)) {
        return format.dateTime(new Date(`${value}-01T00:00:00`), { year: "numeric", month: "long" });
      }
      const d = new Date(`${value}T00:00:00`);
      return Number.isNaN(d.getTime()) ? value : format.dateTime(d, { dateStyle: "medium" });
    },
    [format],
  );
}
