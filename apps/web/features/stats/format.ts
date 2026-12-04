"use client";

import { useFormatter, useTranslations } from "next-intl";
import { useCallback } from "react";
import type { StatsRow, ValueUnit } from "@/lib/api/analytics-types";
import { useRefLabel } from "@/features/reference/ref-options";
import { sourceName } from "@/lib/sources";
import { isPercentMetric, num } from "./model";

export interface ValueContext {
  code: string;
  unit: ValueUnit | undefined;
  fractional?: boolean;
  currency?: string | null;
}

const QUARTILE_BUCKETS = ["NONE", "UNCLASSIFIED", "NOT_IN_SOURCE", "PROXY_EXCLUDED"] as const;
const AUTHOR_ROLES = ["first", "last", "corresponding"] as const;
const SPECIAL = [
  "UNKNOWN",
  "NONE",
  "DIRECT",
  "UNASSIGNED",
  "ANNUAL",
  "ABROAD",
  "DOMESTIC",
  "INTERNATIONAL",
  "NATIONAL",
  "UNKNOWN_COUNTRY",
  "INTERNAL",
  "EXTERNAL",
] as const;

/** Number formatting by value unit: shares as %, money per currency (never added), counts as integers. */
export function useStatsFormat() {
  const format = useFormatter();
  const t = useTranslations("stats");
  const schemeLabel = useRefLabel("identifier_scheme");
  const countryLabel = useRefLabel("country");

  const value = useCallback(
    (v: unknown, ctx: ValueContext): string => {
      const n = num(v);
      if (n === null) return typeof v === "string" && v ? v : "—";
      if (isPercentMetric(ctx.code, ctx.unit)) {
        return format.number(n, { style: "percent", maximumFractionDigits: 1 });
      }
      switch (ctx.unit) {
        case "MONEY":
          return ctx.currency && /^[A-Z]{3}$/.test(ctx.currency.trim())
            ? format.number(n, { style: "currency", currency: ctx.currency.trim(), maximumFractionDigits: 0 })
            : format.number(n, { maximumFractionDigits: 2 });
        case "RATIO":
          return format.number(n, { maximumFractionDigits: 2 });
        case "HOURS":
          return t("hoursValue", { value: format.number(n, { maximumFractionDigits: 1 }) });
        default:
          return format.number(n, { maximumFractionDigits: ctx.fractional || !Number.isInteger(n) ? 2 : 0 });
      }
    },
    [format, t],
  );

  const percent = useCallback(
    (v: unknown): string => {
      const n = num(v);
      return n === null ? "—" : format.number(n, { style: "percent", maximumFractionDigits: 1 });
    },
    [format],
  );

  const plain = useCallback(
    (v: unknown, digits = 2): string => {
      const n = num(v);
      return n === null ? (typeof v === "string" && v ? v : "—") : format.number(n, { maximumFractionDigits: digits });
    },
    [format],
  );

  /** Human label of a category cell: server label (`<key>Label`) first, then local vocabularies. */
  const category = useCallback(
    (row: StatsRow, key: string): string => {
      const raw = row[key];
      const server = row[`${key}Label`];
      if (typeof server === "string" && server) return server;
      if (key === "venue" && typeof row.venueName === "string" && row.venueName) return row.venueName;
      if (raw === null || raw === undefined || raw === "") return t("labels.unknown");
      const s = String(raw);
      if (key === "quartile" && (QUARTILE_BUCKETS as readonly string[]).includes(s)) {
        return t(`quartileBucket.${s as (typeof QUARTILE_BUCKETS)[number]}`);
      }
      if (key === "role" && (AUTHOR_ROLES as readonly string[]).includes(s)) {
        return t(`authorRole.${s as (typeof AUTHOR_ROLES)[number]}`);
      }
      if ((SPECIAL as readonly string[]).includes(s)) return t(`special.${s as (typeof SPECIAL)[number]}`);
      if (key === "source") return sourceName(s === "WOS_ALL" ? "WOS" : s) + (s === "WOS_ALL" ? ` (${t("wosAllDb")})` : "");
      if (key === "sdg") return t("sdgGoal", { goal: s });
      if (key === "scheme") return schemeLabel(s);
      if (key === "country") return countryLabel(s);
      if (key === "gender") return s === "F" || s === "FEMALE" ? t("gender.F") : s === "M" || s === "MALE" ? t("gender.M") : s;
      return s;
    },
    [t, schemeLabel, countryLabel],
  );

  return { value, percent, plain, category };
}

/** Readable name of a citation source option (WoS Core vs. WoS All Databases are distinct sources). */
export function useSourceLabel() {
  const t = useTranslations("stats");
  return useCallback(
    (code: string | null | undefined) => {
      if (!code) return "";
      if (code === "WOS") return "Web of Science Core Collection";
      if (code === "WOS_ALL") return t("source.WOS_ALL");
      return sourceName(code);
    },
    [t],
  );
}
