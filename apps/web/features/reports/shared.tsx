"use client";

import { useQuery } from "@tanstack/react-query";
import { CheckCircle2, CircleAlert, Clock, Loader2 } from "lucide-react";
import { useLocale, useTranslations } from "next-intl";
import { useCallback } from "react";
import { Badge } from "@/components/ui/badge";
import { useUnits } from "@/features/org/units";
import {
  REPORT_GROUPS,
  type ReportGroup,
  type ReportInfo,
  type ReportJob,
  type ReportKind,
  type ReportParams,
  type ReportScope,
} from "@/lib/api/analytics-types";
import { resolveText } from "@/lib/localized";
import { reportsApi } from "@/lib/api/endpoints";
import { isProblemCode } from "@/lib/api/errors";

export const REPORTS_KEY = ["reports"] as const;
export const JOBS_KEY = ["reports", "jobs"] as const;
export const SUBSCRIPTIONS_KEY = ["reports", "subscriptions"] as const;

/**
 * The annual performance report (R-ARC-03) uses a single year (the end of the range). The catalogue has no
 * "single year" parameter flag yet, so this one report is still recognised by its code.
 */
export const ANNUAL_REPORT = "R-ARC-03";

/** Kind from the catalogue (CV, OFFICIAL, STANDARD); older APIs: frozen-period reports are official. */
export function reportKind(report: Pick<ReportInfo, "kind" | "frozenPeriodRequired">): ReportKind {
  return report.kind ?? (report.frozenPeriodRequired ? "OFFICIAL" : "STANDARD");
}

/** Lifetime of a finished report file on the server (ReportService.VALID_DAYS). */
export const VALID_DAYS = 7;

export const UUID_RE = /^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$/i;

export interface ReportCaps {
  /** stats.view scope roots; null = institution-wide. */
  scopeUnits: string[] | null;
  /** The account is linked to a person (own academic CV). */
  hasPerson: boolean;
  /** stats.view anywhere (frozen period list, unit picker). */
  statsView: boolean;
  /** Recipient of scheduled reports (always the subscriber). */
  email: string;
}

export function useReportCatalogue() {
  const locale = useLocale();
  return useQuery({ queryKey: [...REPORTS_KEY, "list", locale], queryFn: () => reportsApi.list(locale), staleTime: 5 * 60_000 });
}

export function isReportGroup(g: string): g is ReportGroup {
  return (REPORT_GROUPS as readonly string[]).includes(g);
}

const ACTIVE = new Set(["QUEUED", "RUNNING"]);

export function isActiveJob(job: Pick<ReportJob, "status">): boolean {
  return ACTIVE.has(job.status);
}

/** Readable reason of a failed job (report_failed and other problem codes), else a generic text. */
export function useJobError() {
  const tp = useTranslations("problem");
  const t = useTranslations("reports");
  return useCallback(
    (error: string | null) => (error && isProblemCode(error) && error !== "unknown" ? tp(error) : t("jobFailedGeneric")),
    [tp, t],
  );
}

/** Unit id → name in the UI language (the unit tree is readable by every signed-in user). */
function useUnitName() {
  const locale = useLocale();
  const units = useUnits();
  return useCallback(
    (id: string) => {
      const u = units.data?.find((x) => x.id === id);
      return u ? resolveText(u.name, locale) : null;
    },
    [units.data, locale],
  );
}

/** One-line summary of the parameters a job ran with (shown in the jobs list). */
export function useParamsSummary() {
  const t = useTranslations("reports");
  const unitName = useUnitName();
  return useCallback(
    (params: (Partial<ReportParams> & Record<string, unknown>) | undefined) => {
      if (!params) return "";
      const parts: string[] = [];
      if (typeof params.unit === "string") parts.push(t("headerUnit", { unit: unitName(params.unit) ?? params.unit }));
      const from = typeof params.yearFrom === "number" ? params.yearFrom : null;
      const to = typeof params.yearTo === "number" ? params.yearTo : null;
      if (from !== null && to !== null) parts.push(from === to ? String(to) : `${from}–${to}`);
      else if (from !== null || to !== null) parts.push(String(from ?? to));
      if (typeof params.period === "string") parts.push(t("frozenShort", { code: params.period }));
      if (typeof params.set === "string") parts.push(t("paramSet", { set: params.set }));
      if (params.cvFormat === "institution" || params.cvFormat === "yok") parts.push(t(`cvFormat.${params.cvFormat}`));
      if (params.style === "apa" || params.style === "chicago") parts.push(t(`style.${params.style}`));
      if (typeof params.person === "string") parts.push(t("paramOtherPerson"));
      return parts.join(" · ");
    },
    [t, unitName],
  );
}

export function JobStatusBadge({ status }: { status: string }) {
  const t = useTranslations("reports.status");
  switch (status) {
    case "QUEUED":
      return (
        <Badge variant="neutral">
          <Clock aria-hidden="true" />
          {t("QUEUED")}
        </Badge>
      );
    case "RUNNING":
      return (
        <Badge variant="accent">
          <Loader2 aria-hidden="true" className="motion-safe:animate-spin" />
          {t("RUNNING")}
        </Badge>
      );
    case "DONE":
      return (
        <Badge variant="success">
          <CheckCircle2 aria-hidden="true" />
          {t("DONE")}
        </Badge>
      );
    case "FAILED":
      return (
        <Badge variant="danger">
          <CircleAlert aria-hidden="true" />
          {t("FAILED")}
        </Badge>
      );
    default:
      return <Badge variant="outline">{status}</Badge>;
  }
}

/** The catalogue's scope in the UI language: the institution, or the scope units by name. */
export function useScopeLabel() {
  const t = useTranslations("reports");
  const unitName = useUnitName();
  return useCallback(
    (scope: ReportScope | string) => {
      if (typeof scope === "string") {
        // Older API: "institution" or "<n> unit(s)".
        if (scope === "institution") return t("scopeInstitution");
        const n = /^(\d+)/.exec(scope);
        return n ? t("scopeUnits", { count: Number(n[1]) }) : scope;
      }
      if (scope.kind === "INSTITUTION") return t("scopeInstitution");
      const names = scope.unitIds.map(unitName);
      if (names.length > 0 && names.length <= 3 && names.every((n): n is string => !!n)) {
        return t("scopeUnitNames", { units: names.join(", ") });
      }
      return t("scopeUnits", { count: scope.unitIds.length });
    },
    [t, unitName],
  );
}
