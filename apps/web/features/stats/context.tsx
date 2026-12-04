"use client";

import { useQuery } from "@tanstack/react-query";
import { useLocale } from "next-intl";
import { useSearchParams } from "next/navigation";
import { createContext, useCallback, useContext, useMemo, type ReactNode } from "react";
import { usePathname, useRouter } from "@/i18n/navigation";
import type { MetricInfo } from "@/lib/api/analytics-types";
import { statsApi } from "@/lib/api/endpoints";
import { filtersToParams, parseFilters, type StatsFilterState } from "./model";

/**
 * What the session may do, as derived from the user's grants on the server page. It only decides
 * which controls are offered; the query engine enforces every rule again from the session.
 */
export interface StatsCapabilities {
  /** stats.view scope roots; null = institution-wide. */
  scopeUnits: string[] | null;
  /** stats.level.named somewhere (named drills, person dimensions). */
  named: boolean;
  canExport: boolean;
  canExportNamed: boolean;
  /** stats.compare.outofscope.s0 (K21): S0 unit-level comparison with any unit. */
  compareOutOfScope: boolean;
  /**
   * The role holds named-level / S1 / S2 / named-export rights, but the session is not MFA-verified (K36):
   * the server answers at aggregate level only until the user verifies with two-factor authentication.
   */
  mfaLocked?: boolean;
}

interface StatsContextValue {
  caps: StatsCapabilities;
  filters: StatsFilterState;
  setFilters: (next: StatsFilterState) => void;
  metrics: Map<string, MetricInfo>;
  metricsLoading: boolean;
  metricsError: unknown;
}

const Ctx = createContext<StatsContextValue | null>(null);

export const METRICS_KEY = (locale: string) => ["stats", "metrics", locale] as const;

export function useMetricCatalogue() {
  const locale = useLocale();
  return useQuery({ queryKey: METRICS_KEY(locale), queryFn: () => statsApi.metrics(locale), staleTime: 5 * 60_000 });
}

export function StatsProvider({ caps, children }: { caps: StatsCapabilities; children: ReactNode }) {
  const params = useSearchParams();
  const router = useRouter();
  const pathname = usePathname();
  const catalogue = useMetricCatalogue();
  const filters = useMemo(() => parseFilters(new URLSearchParams(params.toString())), [params]);
  const setFilters = useCallback(
    (next: StatsFilterState) => {
      const qs = filtersToParams(next).toString();
      router.replace(qs ? `${pathname}?${qs}` : pathname, { scroll: false });
    },
    [router, pathname],
  );
  const metrics = useMemo(() => new Map((catalogue.data ?? []).map((m) => [m.code, m])), [catalogue.data]);
  const value = useMemo(
    () => ({
      caps,
      filters,
      setFilters,
      metrics,
      metricsLoading: catalogue.isPending,
      metricsError: catalogue.error,
    }),
    [caps, filters, setFilters, metrics, catalogue.isPending, catalogue.error],
  );
  return <Ctx.Provider value={value}>{children}</Ctx.Provider>;
}

export function useStats(): StatsContextValue {
  const v = useContext(Ctx);
  if (!v) throw new Error("useStats outside StatsProvider");
  return v;
}

/** Query string of the current filters (to carry them across dashboard links). */
export function useFilterQuery(): string {
  const { filters } = useStats();
  return filtersToParams(filters).toString();
}
