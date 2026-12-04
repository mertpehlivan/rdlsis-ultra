"use client";

import { useQuery } from "@tanstack/react-query";
import { RotateCcw, SlidersHorizontal } from "lucide-react";
import { useLocale, useTranslations } from "next-intl";
import { useId, useMemo, useState } from "react";
import { Badge } from "@/components/ui/badge";
import { Button } from "@/components/ui/button";
import { Combobox } from "@/components/ui/combobox";
import { Input } from "@/components/ui/input";
import { Label } from "@/components/ui/label";
import { Select } from "@/components/ui/select";
import { buildTree, flattenTree, isActiveUnit, useUnitNames } from "@/features/org/units";
import { RefSelect } from "@/features/reference/ref-options";
import { CITATION_SOURCES, QUARTILE_SOURCES } from "@/lib/api/analytics-types";
import { statsApi } from "@/lib/api/endpoints";
import { resolveText } from "@/lib/localized";
import { sourceName } from "@/lib/sources";
import { useStats } from "./context";
import { useSourceLabel } from "./format";
import { currentYear, defaultYears, type StatsFilterState } from "./model";

const DEFAULT = "_default";

/** Units the picker offers: the stats.view scope subtrees (or every unit when out-of-scope comparison applies). */
export function useScopedUnitOptions(scope: string[] | null) {
  const locale = useLocale();
  const { units, path } = useUnitNames();
  return useMemo(() => {
    const all = units.data ?? [];
    const nodes = flattenTree(buildTree(all, locale)).filter((n) => isActiveUnit(n.unit));
    let allowed: Set<string> | null = null;
    if (scope !== null) {
      allowed = new Set(scope);
      let grew = true;
      while (grew) {
        grew = false;
        for (const u of all) {
          if (u.parentId && allowed.has(u.parentId) && !allowed.has(u.id)) {
            allowed.add(u.id);
            grew = true;
          }
        }
      }
    }
    return {
      loading: units.isPending,
      options: nodes
        .filter((n) => !allowed || allowed.has(n.unit.id))
        .map((n) => ({
          value: n.unit.id,
          label: resolveText(n.unit.name, locale),
          description: n.unit.parentId ? path(n.unit.parentId) || undefined : undefined,
        })),
    };
  }, [units.data, units.isPending, locale, scope, path]);
}

export function ScopedUnitPicker({
  value,
  onChange,
  scope,
  id,
  placeholder,
}: {
  value: string | null;
  onChange: (id: string | null) => void;
  scope: string[] | null;
  id?: string;
  placeholder?: string;
}) {
  const t = useTranslations("stats.filters");
  const { options, loading } = useScopedUnitOptions(scope);
  return (
    <Combobox
      id={id}
      value={value}
      onChange={(v) => onChange(v)}
      options={options}
      loading={loading}
      clearable
      placeholder={placeholder ?? t("unitAll")}
    />
  );
}

function YearInput({
  id,
  value,
  onCommit,
  label,
}: {
  id: string;
  value: number | null;
  onCommit: (v: number | null) => void;
  label: string;
}) {
  const [draft, setDraft] = useState<string>(value === null ? "" : String(value));
  const [synced, setSynced] = useState(value);
  if (synced !== value) {
    setSynced(value);
    setDraft(value === null ? "" : String(value));
  }
  const commit = () => {
    const n = Number(draft);
    if (draft === "") onCommit(null);
    else if (Number.isInteger(n) && n >= 1900 && n <= 2200) onCommit(n);
    else setDraft(value === null ? "" : String(value));
  };
  return (
    <Input
      id={id}
      inputMode="numeric"
      aria-label={label}
      className="w-24"
      value={draft}
      maxLength={4}
      onChange={(e) => setDraft(e.target.value.replace(/\D/g, ""))}
      onBlur={commit}
      onKeyDown={(e) => {
        if (e.key === "Enter") commit();
      }}
    />
  );
}

export interface FilterBarProps {
  /** Hide controls that are meaningless for the page (e.g. Newton distribution only uses the unit). */
  only?: ReadonlyArray<"period" | "unit" | "sources" | "counting" | "set" | "facets" | "data">;
  /** Allow any unit (S0 out-of-scope comparison, K21). */
  anyUnit?: boolean;
}

/** Standard filter bar (istatistik-roller-panolar §5); every change is written to the URL. */
export function FilterBar({ only, anyUnit }: FilterBarProps) {
  const t = useTranslations("stats.filters");
  const ts = useTranslations("stats");
  const sourceLabel = useSourceLabel();
  const { filters, setFilters, caps } = useStats();
  const base = useId();
  const [more, setMore] = useState(false);
  const show = (k: NonNullable<FilterBarProps["only"]>[number]) => !only || only.includes(k);
  const periods = useQuery({ queryKey: ["stats", "periods"], queryFn: statsApi.periods, staleTime: 60_000 });
  const set = (patch: Partial<StatsFilterState>) => setFilters({ ...filters, ...patch });

  const y = currentYear();
  const academicYears = Array.from({ length: 10 }, (_, i) => `${y - i - 1}-${y - i}`);
  const frozen = (periods.data ?? []).filter((p) => p.status === "FROZEN");
  const locale = useLocale();
  const facetCount = [filters.type, filters.index, filters.title, filters.position, filters.citationSource, filters.quartileSource].filter(
    Boolean,
  ).length;
  const yearMode = filters.academicYear ? "academic" : filters.years ? "range" : "all";

  return (
    <section
      aria-label={t("label")}
      className="flex flex-col gap-4 rounded-lg border border-border bg-surface px-4 py-4 shadow-card sm:px-5"
    >
      <div className="flex flex-wrap items-end gap-4">
        {show("period") ? (
          <div className="flex flex-col gap-1.5">
            <Label htmlFor={`${base}-ym`}>{t("period")}</Label>
            <div className="flex flex-wrap items-center gap-2">
              <Select
                id={`${base}-ym`}
                className="w-44"
                value={yearMode}
                onValueChange={(v) =>
                  v === "all"
                    ? set({ years: null, academicYear: null })
                    : v === "academic"
                      ? set({ years: null, academicYear: academicYears[0] ?? null })
                      : set({ years: defaultYears(), academicYear: null })
                }
                options={[
                  { value: "range", label: t("yearRange") },
                  { value: "academic", label: t("academicYear") },
                  { value: "all", label: t("allYears") },
                ]}
              />
              {yearMode === "range" && filters.years ? (
                <>
                  <YearInput
                    id={`${base}-yf`}
                    label={t("yearFrom")}
                    value={filters.years[0]}
                    onCommit={(v) => set({ years: v === null ? null : [Math.min(v, filters.years![1]), Math.max(v, filters.years![1])] })}
                  />
                  <span aria-hidden="true">–</span>
                  <YearInput
                    id={`${base}-yt`}
                    label={t("yearTo")}
                    value={filters.years[1]}
                    onCommit={(v) => set({ years: v === null ? null : [Math.min(filters.years![0], v), Math.max(filters.years![0], v)] })}
                  />
                </>
              ) : null}
              {yearMode === "academic" ? (
                <Select
                  aria-label={t("academicYear")}
                  className="w-36"
                  value={filters.academicYear ?? undefined}
                  onValueChange={(v) => set({ academicYear: v })}
                  options={academicYears.map((a) => ({ value: a, label: a }))}
                />
              ) : null}
            </div>
          </div>
        ) : null}
        {show("unit") ? (
          <div className="flex min-w-60 flex-1 flex-col gap-1.5">
            <Label htmlFor={`${base}-unit`}>{t("unit")}</Label>
            <ScopedUnitPicker
              id={`${base}-unit`}
              value={filters.unit}
              onChange={(unit) => set({ unit })}
              scope={anyUnit ? null : caps.scopeUnits}
              placeholder={caps.scopeUnits === null || anyUnit ? t("unitAll") : t("unitScope")}
            />
          </div>
        ) : null}
        {show("set") ? (
          <div className="flex flex-col gap-1.5">
            <Label htmlFor={`${base}-set`}>{t("set")}</Label>
            <Select
              id={`${base}-set`}
              className="w-48"
              value={filters.set ?? DEFAULT}
              onValueChange={(v) => set({ set: v === DEFAULT ? null : (v as "E1" | "E2" | "E3") })}
              options={[
                { value: DEFAULT, label: t("setDefault") },
                { value: "E1", label: ts("setName.E1") },
                { value: "E2", label: ts("setName.E2") },
                { value: "E3", label: ts("setName.E3") },
              ]}
            />
          </div>
        ) : null}
        {show("counting") ? (
          <div className="flex flex-col gap-1.5">
            <Label htmlFor={`${base}-count`}>{t("counting")}</Label>
            <Select
              id={`${base}-count`}
              className="w-40"
              value={filters.counting}
              onValueChange={(v) => set({ counting: v === "fractional" ? "fractional" : "whole" })}
              options={[
                { value: "whole", label: ts("countingName.whole") },
                { value: "fractional", label: ts("countingName.fractional") },
              ]}
            />
          </div>
        ) : null}
        {show("data") ? (
          <div className="flex flex-col gap-1.5">
            <Label htmlFor={`${base}-data`}>{t("data")}</Label>
            <Select
              id={`${base}-data`}
              className="w-56"
              value={filters.period ?? DEFAULT}
              onValueChange={(v) => set({ period: v === DEFAULT ? null : v })}
              options={[
                { value: DEFAULT, label: t("live") },
                ...frozen.map((p) => ({
                  value: p.code,
                  label: t("frozenOption", { name: resolveText(p.name, locale) || p.code }),
                })),
              ]}
            />
          </div>
        ) : null}
        <div className="ms-auto flex items-center gap-2">
          {show("facets") || show("sources") ? (
            <Button variant="ghost" size="sm" aria-expanded={more} aria-controls={`${base}-more`} onClick={() => setMore((m) => !m)}>
              <SlidersHorizontal aria-hidden="true" />
              {t("more")}
              {facetCount > 0 ? <Badge variant="accent">{facetCount}</Badge> : null}
            </Button>
          ) : null}
          <Button
            variant="ghost"
            size="sm"
            onClick={() =>
              setFilters({
                years: defaultYears(),
                academicYear: null,
                unit: null,
                type: null,
                index: null,
                title: null,
                position: null,
                citationSource: null,
                quartileSource: null,
                counting: "whole",
                set: null,
                period: null,
              })
            }
          >
            <RotateCcw aria-hidden="true" />
            {t("reset")}
          </Button>
        </div>
      </div>
      {more ? (
        <div id={`${base}-more`} className="grid gap-4 border-t border-border pt-4 sm:grid-cols-2 lg:grid-cols-3">
          {show("facets") ? (
            <>
              <Facet label={t("type")} list="publication_type" value={filters.type} onChange={(type) => set({ type })} />
              <Facet label={t("index")} list="index" value={filters.index} onChange={(index) => set({ index })} />
              <Facet label={t("title")} list="academic_title" value={filters.title} onChange={(title) => set({ title })} />
              <Facet label={t("position")} list="staff_position" value={filters.position} onChange={(position) => set({ position })} />
            </>
          ) : null}
          {show("sources") ? (
            <>
              <div className="flex flex-col gap-1.5">
                <Label htmlFor={`${base}-cs`}>{t("citationSource")}</Label>
                <Select
                  id={`${base}-cs`}
                  value={filters.citationSource ?? DEFAULT}
                  onValueChange={(v) => set({ citationSource: v === DEFAULT ? null : v })}
                  options={[
                    { value: DEFAULT, label: t("institutionDefault") },
                    ...CITATION_SOURCES.map((s) => ({ value: s, label: sourceLabel(s) })),
                  ]}
                />
              </div>
              <div className="flex flex-col gap-1.5">
                <Label htmlFor={`${base}-qs`}>{t("quartileSource")}</Label>
                <Select
                  id={`${base}-qs`}
                  value={filters.quartileSource ?? DEFAULT}
                  onValueChange={(v) => set({ quartileSource: v === DEFAULT ? null : v })}
                  options={[
                    { value: DEFAULT, label: t("institutionDefault") },
                    ...QUARTILE_SOURCES.map((s) => ({ value: s, label: sourceName(s) })),
                  ]}
                />
              </div>
            </>
          ) : null}
          <p className="text-xs text-muted sm:col-span-2 lg:col-span-3">{t("facetNote")}</p>
        </div>
      ) : null}
    </section>
  );
}

function Facet({
  label,
  list,
  value,
  onChange,
}: {
  label: string;
  list: string;
  value: string | null;
  onChange: (v: string | null) => void;
}) {
  const id = useId();
  const t = useTranslations("stats.filters");
  return (
    <div className="flex flex-col gap-1.5">
      <Label htmlFor={id}>{label}</Label>
      <RefSelect id={id} list={list} value={value} onChange={onChange} clearable placeholder={t("any")} />
    </div>
  );
}
