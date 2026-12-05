"use client";

import { ChevronDown, Database, Plus, RotateCcw, Trash2, X } from "lucide-react";
import { useTranslations } from "next-intl";
import { useId, useState, type ReactNode } from "react";
import { Badge } from "@/components/ui/badge";
import { Button } from "@/components/ui/button";
import { Input } from "@/components/ui/input";
import { Label } from "@/components/ui/label";
import { Select } from "@/components/ui/select";
import { RefSelect, useRefLabel } from "@/features/reference/ref-options";
import type {
  IncentiveCitationCategory,
  SourceCitationKey,
  Provenance,
  SourceQuartileKey,
  SourceData,
  SourceDataView,
  SourceIdScheme,
} from "@/lib/api/types";
import { cn } from "@/lib/utils";

/*
 * "Kaynak verileri": what MAW delivers beyond the record form — database identifiers, citation counts, journal
 * quartiles, index membership, FWCI / percentile, total author count, countries. Every value can be corrected or
 * entered by hand; the server marks corrections (MANUAL / ADMIN) and a later MAW sync keeps them. A corrected value
 * can be taken back to the last MAW value. The form works on strings (typing "1," must not jump); see toData().
 * Citations by academic-incentive category (per citing year) are entered by hand only: MAW has no such breakdown.
 */

export const ID_SCHEMES: readonly SourceIdScheme[] = ["wos", "scopus", "pmid", "openalex"];
export const CITATION_SOURCES: readonly SourceCitationKey[] = ["WOS", "SCOPUS", "TRDIZIN", "OPENALEX", "SCHOLAR"];
export const QUARTILE_SOURCES: readonly SourceQuartileKey[] = ["JCR", "SJR", "SCOPUS_CITESCORE", "TRDIZIN"];
export const INCENTIVE_CATEGORIES: readonly IncentiveCitationCategory[] = [
  "WOS_JOURNAL",
  "FIELD_INDEX_JOURNAL",
  "OTHER_INTL_JOURNAL",
  "ULAKBIM_JOURNAL",
  "INTL_BOOK",
  "NATIONAL_BOOK",
];
const QUARTILES = ["Q1", "Q2", "Q3", "Q4"] as const;
const NONE = "none";

interface IncentiveYearForm {
  year: string;
  counts: Record<IncentiveCitationCategory, string>;
}

const emptyCounts = (): Record<IncentiveCitationCategory, string> =>
  Object.fromEntries(INCENTIVE_CATEGORIES.map((c) => [c, ""])) as Record<IncentiveCitationCategory, string>;

interface QuartileForm {
  quartile: string;
  year: string;
  value: string;
}

export interface SourceForm {
  ids: Record<SourceIdScheme, string>;
  citations: Record<SourceCitationKey, string>;
  /** WoS: citations in all Web of Science databases. */
  wosAll: string;
  quartiles: Record<SourceQuartileKey, QuartileForm>;
  indexes: string[];
  countries: string[];
  fwci: string;
  /** Shown as a percentage (0–100); stored as a share (0–1). */
  percentile: string;
  authorCount: string;
  /** Citations by incentive category, one entry per citing year. */
  incentive: IncentiveYearForm[];
  /** Keys to take back to the MAW value on save. */
  revert: string[];
}

export type SourceErrorKey =
  | "invalidId"
  | "invalidCount"
  | "invalidYear"
  | "invalidNumber"
  | "invalidPercent"
  | "invalidAuthorCount"
  | "invalidCitationYear"
  | "duplicateYear";
export type SourceErrors = Partial<Record<string, SourceErrorKey>>;

const num = (v: number | null | undefined) => (v === null || v === undefined ? "" : String(v));

export function emptySourceData(): SourceData {
  return {
    identifiers: {},
    citations: {},
    quartiles: {},
    indexes: [],
    fwci: null,
    citationPercentile: null,
    authorCount: null,
    countries: null,
    incentiveCitations: {},
  };
}

export function toForm(d: SourceData): SourceForm {
  const q = (s: SourceQuartileKey): QuartileForm => {
    const x = d.quartiles?.[s];
    return { quartile: x?.quartile ?? "", year: num(x?.metricYear), value: num(x?.value) };
  };
  return {
    ids: { wos: d.identifiers?.wos ?? "", scopus: d.identifiers?.scopus ?? "", pmid: d.identifiers?.pmid ?? "", openalex: d.identifiers?.openalex ?? "" },
    citations: {
      WOS: num(d.citations?.WOS?.citations),
      SCOPUS: num(d.citations?.SCOPUS?.citations),
      TRDIZIN: num(d.citations?.TRDIZIN?.citations),
      OPENALEX: num(d.citations?.OPENALEX?.citations),
      SCHOLAR: num(d.citations?.SCHOLAR?.citations),
    },
    wosAll: num(d.citations?.WOS?.citationsAlt),
    quartiles: { JCR: q("JCR"), SJR: q("SJR"), SCOPUS_CITESCORE: q("SCOPUS_CITESCORE"), TRDIZIN: q("TRDIZIN") },
    indexes: [...(d.indexes ?? [])],
    countries: [...(d.countries ?? [])],
    fwci: num(d.fwci),
    percentile: d.citationPercentile === null || d.citationPercentile === undefined ? "" : String(round(d.citationPercentile * 100)),
    authorCount: num(d.authorCount),
    incentive: Object.entries(d.incentiveCitations ?? {})
      .sort(([a], [b]) => Number(a) - Number(b))
      .map(([year, counts]) => ({
        year,
        counts: Object.fromEntries(INCENTIVE_CATEGORIES.map((c) => [c, num(counts?.[c])])) as Record<IncentiveCitationCategory, string>,
      })),
    revert: [],
  };
}

const round = (n: number) => Math.round(n * 10000) / 10000;
const parse = (s: string) => {
  const t = s.trim().replace(",", ".");
  if (!t) return null;
  const n = Number(t);
  return Number.isFinite(n) ? n : Number.NaN;
};

/** Form → API payload (call after validate()). */
export function toData(f: SourceForm): SourceData {
  const identifiers: SourceData["identifiers"] = {};
  for (const s of ID_SCHEMES) if (f.ids[s].trim()) identifiers[s] = f.ids[s].trim();
  const citations: SourceData["citations"] = {};
  for (const s of CITATION_SOURCES) {
    const c = parse(f.citations[s]);
    const alt = s === "WOS" ? parse(f.wosAll) : null;
    if (c !== null || alt !== null) citations[s] = s === "WOS" ? { citations: c, citationsAlt: alt } : { citations: c };
  }
  const quartiles: SourceData["quartiles"] = {};
  for (const s of QUARTILE_SOURCES) {
    const q = f.quartiles[s];
    const value = parse(q.value);
    if (q.quartile || value !== null) quartiles[s] = { quartile: q.quartile || null, metricYear: parse(q.year), value };
  }
  const pct = parse(f.percentile);
  const incentiveCitations: NonNullable<SourceData["incentiveCitations"]> = {};
  for (const y of f.incentive) {
    const counts: Partial<Record<IncentiveCitationCategory, number>> = {};
    for (const c of [...INCENTIVE_CATEGORIES].sort()) {
      const n = parse(y.counts[c]);
      if (n !== null && n > 0) counts[c] = n;
    }
    const year = y.year.trim();
    if (year && Object.keys(counts).length > 0) incentiveCitations[year] = counts;
  }
  return {
    identifiers,
    citations,
    quartiles,
    indexes: [...f.indexes].sort(),
    fwci: parse(f.fwci),
    citationPercentile: pct === null ? null : round(pct / 100),
    authorCount: parse(f.authorCount),
    countries: f.countries.length ? [...f.countries].sort() : null,
    incentiveCitations,
  };
}

/** Same checks as the server, so a save does not stop half-way (form saved, source data refused). */
export function validate(f: SourceForm): SourceErrors {
  const e: SourceErrors = {};
  const patterns: Record<SourceIdScheme, RegExp> = {
    wos: /^(WOS:)?[A-Z0-9]{15}$/i,
    scopus: /^2-s2\.0-\d{6,20}$/i,
    pmid: /^\d{1,9}$/,
    openalex: /^(https?:\/\/openalex\.org\/)?W\d{1,12}$/i,
  };
  for (const s of ID_SCHEMES) if (f.ids[s].trim() && !patterns[s].test(f.ids[s].trim())) e[`id.${s}`] = "invalidId";
  const int = (v: string, min: number, max: number) => {
    const n = parse(v);
    return n === null || (Number.isInteger(n) && n >= min && n <= max);
  };
  const dec = (v: string, max: number) => {
    const n = parse(v);
    return n === null || (!Number.isNaN(n) && n >= 0 && n <= max);
  };
  for (const s of CITATION_SOURCES) if (!int(f.citations[s], 0, 10_000_000)) e[`citations.${s}`] = "invalidCount";
  if (!int(f.wosAll, 0, 10_000_000)) e["citations.WOS"] = "invalidCount";
  for (const s of QUARTILE_SOURCES) {
    if (!int(f.quartiles[s].year, 1900, 2100)) e[`quartile.${s}`] = "invalidYear";
    else if (!dec(f.quartiles[s].value, 99_999_999)) e[`quartile.${s}`] = "invalidNumber";
  }
  if (!dec(f.fwci, 999_999)) e.fwci = "invalidNumber";
  if (!dec(f.percentile, 100)) e.citation_percentile = "invalidPercent";
  if (!int(f.authorCount, 1, 100_000)) e.author_count = "invalidAuthorCount";
  const maxYear = new Date().getFullYear() + 1;
  const years = f.incentive.map((y) => y.year.trim());
  f.incentive.forEach((y, i) => {
    const key = `incentive.${i}`;
    if (!y.year.trim() || !int(y.year, 1900, maxYear)) e[key] = "invalidCitationYear";
    else if (years.indexOf(y.year.trim()) !== i) e[key] = "duplicateYear";
    else if (INCENTIVE_CATEGORIES.some((c) => !int(y.counts[c], 0, 10_000_000))) e[key] = "invalidCount";
  });
  return e;
}

/** Anything to send? (values differ from the effective ones, or a revert is pending) */
export function isDirty(f: SourceForm, view: SourceDataView | null | undefined): boolean {
  if (f.revert.length > 0) return true;
  const base = toData(toForm(view?.current ?? emptySourceData()));
  return JSON.stringify(toData(f)) !== JSON.stringify(base);
}

function hasAny(d: SourceData | null | undefined): boolean {
  if (!d) return false;
  const e = emptySourceData();
  return JSON.stringify(toData(toForm(d))) !== JSON.stringify(toData(toForm(e)));
}

export function SourceDataSection({
  view,
  form,
  onChange,
  errors,
  disabled,
}: {
  view: SourceDataView | null | undefined;
  form: SourceForm;
  onChange: (next: SourceForm) => void;
  errors: SourceErrors;
  disabled?: boolean;
}) {
  const t = useTranslations("sourceData");
  const headingId = useId();
  const bodyId = useId();
  const [open, setOpen] = useState(() => hasAny(view?.current) || Object.keys(errors).length > 0);
  const shown = open || Object.keys(errors).length > 0;
  const source = view?.source ?? null;
  const sourceForm = source ? toForm(source) : null;
  const prov = view?.provenance ?? {};
  const corrected = Object.values(prov).filter((o) => o === "MANUAL" || o === "ADMIN").length;
  const indexLabel = useRefLabel("index");
  const countryLabel = useRefLabel("country");
  const labels = (codes: string[], label: (c: string) => string) => codes.map((c) => label(c)).join(", ") || "—";

  /** Edit a value: a pending revert of that key is dropped (the user wants their own value). */
  const edit = (key: string, patch: Partial<SourceForm>) => onChange({ ...form, ...patch, revert: form.revert.filter((k) => k !== key) });
  /** Back to the MAW value: shown at once, applied on save. */
  const revert = (key: string, patch: Partial<SourceForm>) =>
    onChange({ ...form, ...patch, revert: form.revert.includes(key) ? form.revert : [...form.revert, key] });

  const rowProps = (key: string, sourceText: string | null, restore: Partial<SourceForm>) => ({
    origin: form.revert.includes(key) ? ("MAW" as const) : prov[key],
    pendingRevert: form.revert.includes(key),
    sourceText: sourceForm ? sourceText : null,
    hasSource: !!sourceForm,
    canRevert: !!sourceForm && (prov[key] === "MANUAL" || prov[key] === "ADMIN") && !form.revert.includes(key),
    onRevert: () => revert(key, restore),
    error: errors[key] ? t(`errors.${errors[key]}`) : undefined,
  });

  return (
    <section aria-labelledby={headingId} className="rounded-lg border border-border bg-surface-2/40">
      <button
        type="button"
        className="flex w-full items-start gap-3 rounded-lg px-4 py-3 text-start hover:bg-surface-2/60 focus-visible:outline-2 focus-visible:outline-accent"
        aria-expanded={shown}
        aria-controls={bodyId}
        onClick={() => setOpen(!shown)}
      >
        <Database className="mt-0.5 size-5 shrink-0 text-accent" aria-hidden="true" />
        <span className="flex min-w-0 flex-1 flex-col gap-0.5">
          <span id={headingId} className="flex flex-wrap items-center gap-2 font-medium">
            {t("title")}
            {view?.fromMaw ? <Badge variant="accent">{t("fromMaw")}</Badge> : null}
            {corrected > 0 ? <Badge variant="warning">{t("correctedCount", { count: corrected })}</Badge> : null}
          </span>
          <span className="text-sm text-muted">{view?.fromMaw ? t("descriptionMaw") : t("descriptionManual")}</span>
        </span>
        <ChevronDown className={cn("mt-0.5 size-4 shrink-0 text-muted transition-transform", shown && "rotate-180")} aria-hidden="true" />
      </button>

      {shown ? (
        <div id={bodyId} className="flex flex-col gap-6 border-t border-border px-4 py-5">
          <p className="text-xs text-muted">{t("statsNote")}</p>

          <Group title={t("identifiers")}>
            <div className="grid gap-4 md:grid-cols-2">
              {ID_SCHEMES.map((s) => (
                <Row key={s} label={t(`id.${s}`)} {...rowProps(`id.${s}`, sourceForm?.ids[s] || null, { ids: { ...form.ids, [s]: sourceForm?.ids[s] ?? "" } })}>
                  {(control) => (
                    <Input
                      {...control}
                      value={form.ids[s]}
                      disabled={disabled}
                      spellCheck={false}
                      className="font-mono text-sm"
                      placeholder={t(`idPlaceholder.${s}`)}
                      onChange={(e) => edit(`id.${s}`, { ids: { ...form.ids, [s]: e.target.value } })}
                    />
                  )}
                </Row>
              ))}
            </div>
          </Group>

          <Group title={t("citations")} hint={t("citationsHint")}>
            <div className="grid gap-4 sm:grid-cols-2 lg:grid-cols-3">
              {CITATION_SOURCES.map((s) => (
                <Row
                  key={s}
                  label={t(`citationSource.${s}`)}
                  {...rowProps(
                    `citations.${s}`,
                    sourceForm ? sourceForm.citations[s] + (s === "WOS" && sourceForm.wosAll ? ` / ${sourceForm.wosAll}` : "") || null : null,
                    s === "WOS"
                      ? { citations: { ...form.citations, WOS: sourceForm?.citations.WOS ?? "" }, wosAll: sourceForm?.wosAll ?? "" }
                      : { citations: { ...form.citations, [s]: sourceForm?.citations[s] ?? "" } },
                  )}
                >
                  {(control) =>
                    s === "WOS" ? (
                      <div className="grid grid-cols-2 gap-2">
                        <NumberInput
                          {...control}
                          aria-label={t("wosCore")}
                          placeholder={t("wosCore")}
                          value={form.citations.WOS}
                          disabled={disabled}
                          onChange={(v) => edit("citations.WOS", { citations: { ...form.citations, WOS: v } })}
                        />
                        <NumberInput
                          aria-label={t("wosAll")}
                          placeholder={t("wosAll")}
                          value={form.wosAll}
                          disabled={disabled}
                          onChange={(v) => edit("citations.WOS", { wosAll: v })}
                        />
                      </div>
                    ) : (
                      <NumberInput
                        {...control}
                        value={form.citations[s]}
                        disabled={disabled}
                        onChange={(v) => edit(`citations.${s}`, { citations: { ...form.citations, [s]: v } })}
                      />
                    )
                  }
                </Row>
              ))}
            </div>
          </Group>

          <Group title={t("quartiles")} hint={t("quartilesHint")}>
            <div className="grid gap-4 lg:grid-cols-2">
              {QUARTILE_SOURCES.map((s) => {
                const q = form.quartiles[s];
                const sq = sourceForm?.quartiles[s];
                const set = (patch: Partial<QuartileForm>) => edit(`quartile.${s}`, { quartiles: { ...form.quartiles, [s]: { ...q, ...patch } } });
                return (
                  <Row
                    key={s}
                    label={t(`quartileSource.${s}`)}
                    {...rowProps(
                      `quartile.${s}`,
                      sq && (sq.quartile || sq.value) ? [sq.quartile, sq.value, sq.year ? `(${sq.year})` : ""].filter(Boolean).join(" ") : null,
                      { quartiles: { ...form.quartiles, [s]: sq ?? { quartile: "", year: "", value: "" } } },
                    )}
                  >
                    {(control) => (
                      <div className="grid grid-cols-[6.5rem_minmax(0,1fr)_minmax(0,1fr)] gap-2">
                        <Select<string>
                          id={control.id}
                          aria-describedby={control["aria-describedby"]}
                          aria-label={t("quartile")}
                          value={q.quartile || NONE}
                          disabled={disabled}
                          onValueChange={(v) => set({ quartile: v === NONE ? "" : v })}
                          options={[{ value: NONE, label: "—" }, ...QUARTILES.map((x) => ({ value: x, label: x }))]}
                        />
                        <NumberInput aria-label={t("metricYear")} placeholder={t("metricYear")} value={q.year} disabled={disabled} onChange={(v) => set({ year: v })} />
                        <NumberInput aria-label={t("metricValue")} placeholder={t("metricValue")} value={q.value} disabled={disabled} decimal onChange={(v) => set({ value: v })} />
                      </div>
                    )}
                  </Row>
                );
              })}
            </div>
          </Group>

          <Group title={t("indexes")} hint={t("indexesHint")}>
            <Row label={t("indexesLabel")} {...rowProps("indexes", sourceForm ? labels(sourceForm.indexes, indexLabel) : null, { indexes: sourceForm?.indexes ?? [] })}>
              {(control) => (
                <CodeList
                  control={control}
                  list="index"
                  value={form.indexes}
                  disabled={disabled}
                  onChange={(v) => edit("indexes", { indexes: v })}
                />
              )}
            </Row>
            {view && view.formIndexes.length > 0 ? <FormIndexes codes={view.formIndexes} /> : null}
          </Group>

          <Group title={t("other")}>
            <div className="grid gap-4 sm:grid-cols-3">
              <Row label={t("fwci")} {...rowProps("fwci", sourceForm?.fwci || null, { fwci: sourceForm?.fwci ?? "" })}>
                {(control) => <NumberInput {...control} decimal value={form.fwci} disabled={disabled} onChange={(v) => edit("fwci", { fwci: v })} />}
              </Row>
              <Row
                label={t("percentile")}
                {...rowProps("citation_percentile", sourceForm?.percentile ? `%${sourceForm.percentile}` : null, { percentile: sourceForm?.percentile ?? "" })}
              >
                {(control) => (
                  <NumberInput {...control} decimal value={form.percentile} disabled={disabled} onChange={(v) => edit("citation_percentile", { percentile: v })} />
                )}
              </Row>
              <Row label={t("authorCount")} {...rowProps("author_count", sourceForm?.authorCount || null, { authorCount: sourceForm?.authorCount ?? "" })}>
                {(control) => (
                  <NumberInput {...control} value={form.authorCount} disabled={disabled} onChange={(v) => edit("author_count", { authorCount: v })} />
                )}
              </Row>
            </div>
            <Row label={t("countries")} {...rowProps("countries", sourceForm ? labels(sourceForm.countries, countryLabel) : null, { countries: sourceForm?.countries ?? [] })}>
              {(control) => (
                <CodeList control={control} list="country" value={form.countries} disabled={disabled} onChange={(v) => edit("countries", { countries: v })} />
              )}
            </Row>
          </Group>

          <IncentiveCitations
            value={form.incentive}
            origin={prov.incentive_citations}
            errors={errors}
            disabled={disabled}
            onChange={(incentive) => edit("incentive_citations", { incentive })}
          />
        </div>
      ) : null}
    </section>
  );
}

/**
 * Citations by the categories of the academic incentive regulation, per calendar year of the citing work. Kept apart
 * from the database counts above: the researcher classifies the citing works (MAW cannot), self-citations excluded.
 */
function IncentiveCitations({
  value,
  origin,
  errors,
  disabled,
  onChange,
}: {
  value: IncentiveYearForm[];
  origin: Provenance | undefined;
  errors: SourceErrors;
  disabled?: boolean;
  onChange: (next: IncentiveYearForm[]) => void;
}) {
  const t = useTranslations("sourceData");
  const tp = useTranslations("dynamicForm.provenance");
  const baseId = useId();
  const used = new Set(value.map((y) => y.year.trim()));
  const nextYear = () => {
    // the incentive application covers the previous calendar year; go back until a free year is found
    let y = new Date().getFullYear() - 1;
    while (used.has(String(y)) && y > 1900) y -= 1;
    return String(y);
  };
  const setYear = (i: number, patch: Partial<IncentiveYearForm>) => onChange(value.map((y, j) => (j === i ? { ...y, ...patch } : y)));
  return (
    <fieldset className="flex flex-col gap-3">
      <legend className="mb-1 flex flex-col gap-0.5">
        <span className="flex flex-wrap items-center gap-1.5 text-sm font-semibold">
          {t("incentive.title")}
          {origin ? (
            <Badge variant={origin === "ADMIN" ? "warning" : origin === "MAW" ? "accent" : "outline"} title={tp(`${origin}Hint`)}>
              {tp(origin)}
            </Badge>
          ) : null}
        </span>
        <span className="text-xs text-muted">{t("incentive.hint")}</span>
      </legend>
      {value.length === 0 ? <p className="text-sm text-muted">{t("incentive.empty")}</p> : null}
      {value.map((y, i) => {
        const yearId = `${baseId}-${i}`;
        const errorId = `${yearId}-error`;
        const error = errors[`incentive.${i}`];
        return (
          <div key={i} className="flex flex-col gap-3 rounded-md border border-border bg-surface px-3 py-3">
            <div className="flex flex-wrap items-end gap-2">
              <div className="flex flex-col gap-1.5">
                <Label htmlFor={yearId} className="text-xs leading-4 font-medium text-muted">
                  {t("incentive.year")}
                </Label>
                <NumberInput
                  id={yearId}
                  className="w-28"
                  value={y.year}
                  disabled={disabled}
                  aria-invalid={error ? true : undefined}
                  aria-describedby={error ? errorId : undefined}
                  onChange={(v) => setYear(i, { year: v })}
                />
              </div>
              <Button
                type="button"
                variant="ghost"
                size="sm"
                disabled={disabled}
                aria-label={t("incentive.removeYear", { year: y.year || "—" })}
                onClick={() => onChange(value.filter((_, j) => j !== i))}
              >
                <Trash2 aria-hidden="true" />
                {t("incentive.remove")}
              </Button>
            </div>
            {error ? (
              <p id={errorId} className="text-xs text-danger">
                {t(`errors.${error}`)}
              </p>
            ) : null}
            <div className="grid gap-3 sm:grid-cols-2 lg:grid-cols-3">
              {INCENTIVE_CATEGORIES.map((c) => {
                const id = `${yearId}-${c}`;
                return (
                  <div key={c} className="flex min-w-0 flex-col gap-1.5">
                    <Label htmlFor={id} className="text-xs leading-4 font-medium text-muted">
                      {t(`incentive.category.${c}`)}
                    </Label>
                    <NumberInput
                      id={id}
                      value={y.counts[c]}
                      disabled={disabled}
                      onChange={(v) => setYear(i, { counts: { ...y.counts, [c]: v } })}
                    />
                  </div>
                );
              })}
            </div>
          </div>
        );
      })}
      <div>
        <Button
          type="button"
          variant="secondary"
          size="sm"
          disabled={disabled}
          onClick={() => onChange([...value, { year: nextYear(), counts: emptyCounts() }])}
        >
          <Plus aria-hidden="true" />
          {t("incentive.addYear")}
        </Button>
      </div>
    </fieldset>
  );
}

function Group({ title, hint, children }: { title: string; hint?: string; children: ReactNode }) {
  return (
    <fieldset className="flex flex-col gap-3">
      <legend className="mb-1 flex flex-col gap-0.5">
        <span className="text-sm font-semibold">{title}</span>
        {hint ? <span className="text-xs text-muted">{hint}</span> : null}
      </legend>
      {children}
    </fieldset>
  );
}

interface Control {
  id: string;
  "aria-describedby"?: string;
  "aria-invalid"?: true;
}

/** One value: label + origin badge, the input, the MAW value when it differs, and "back to source". */
function Row({
  label,
  origin,
  pendingRevert,
  sourceText,
  canRevert,
  onRevert,
  error,
  hasSource,
  children,
}: {
  label: string;
  origin: Provenance | undefined;
  pendingRevert: boolean;
  sourceText: string | null;
  canRevert: boolean;
  /** The work has MAW values: show the source value (or its absence) under a corrected value. */
  hasSource: boolean;
  onRevert: () => void;
  error?: string;
  children: (control: Control) => ReactNode;
}) {
  const t = useTranslations("sourceData");
  const tp = useTranslations("dynamicForm.provenance");
  const id = useId();
  const noteId = `${id}-note`;
  const manual = (origin === "MANUAL" || origin === "ADMIN") && hasSource;
  const describedBy = manual || error || pendingRevert ? noteId : undefined;
  return (
    <div className="flex min-w-0 flex-col gap-1.5">
      <div className="flex flex-wrap items-center gap-1.5">
        <Label htmlFor={id} className="text-xs leading-4 font-medium text-muted">
          {label}
        </Label>
        {origin ? (
          <Badge variant={origin === "MAW" ? "accent" : origin === "ADMIN" ? "warning" : "outline"} title={tp(`${origin}Hint`)}>
            {tp(origin)}
          </Badge>
        ) : null}
      </div>
      {children({ id, "aria-describedby": describedBy, "aria-invalid": error ? true : undefined })}
      {error ? (
        <p id={noteId} className="text-xs text-danger">
          {error}
        </p>
      ) : pendingRevert ? (
        <p id={noteId} className="text-xs text-muted">
          {t("revertPending")}
        </p>
      ) : manual ? (
        <p id={noteId} className="flex flex-wrap items-center gap-x-2 gap-y-1 text-xs text-muted">
          <span>{sourceText ? t("sourceValue", { value: sourceText }) : t("noSourceValue")}</span>
          {canRevert ? (
            <Button type="button" variant="ghost" size="sm" className="h-6 px-1.5 text-xs" onClick={onRevert}>
              <RotateCcw aria-hidden="true" />
              {t("revert")}
            </Button>
          ) : null}
        </p>
      ) : null}
    </div>
  );
}

function NumberInput({
  value,
  onChange,
  decimal = false,
  className,
  ...rest
}: {
  value: string;
  onChange: (v: string) => void;
  decimal?: boolean;
  className?: string;
  id?: string;
  disabled?: boolean;
  placeholder?: string;
  "aria-label"?: string;
  "aria-describedby"?: string;
  "aria-invalid"?: true;
}) {
  return (
    <Input
      {...rest}
      inputMode={decimal ? "decimal" : "numeric"}
      value={value}
      className={cn("tabular-nums", className)}
      onChange={(e) => onChange(e.target.value.replace(decimal ? /[^\d.,]/g : /\D/g, ""))}
    />
  );
}

/** Codes from a reference list (indexes, countries): chips + searchable add. */
function CodeList({
  control,
  list,
  value,
  onChange,
  disabled,
}: {
  control: Control;
  list: string;
  value: string[];
  onChange: (v: string[]) => void;
  disabled?: boolean;
}) {
  const t = useTranslations("sourceData");
  const label = useRefLabel(list);
  return (
    <div className="flex flex-col gap-2">
      {value.length > 0 ? (
        <ul className="flex flex-wrap gap-1.5">
          {value.map((code) => (
            <li key={code}>
              <Badge variant="accent" className="py-1 pe-1">
                {label(code)}
                <button
                  type="button"
                  disabled={disabled}
                  className="inline-flex size-4 items-center justify-center rounded-full hover:bg-accent/15"
                  aria-label={t("removeValue", { value: label(code) })}
                  onClick={() => onChange(value.filter((c) => c !== code))}
                >
                  <X aria-hidden="true" />
                </button>
              </Badge>
            </li>
          ))}
        </ul>
      ) : null}
      <RefSelect
        id={control.id}
        aria-describedby={control["aria-describedby"]}
        list={list}
        value={null}
        exclude={value}
        disabled={disabled}
        placeholder={t("addValue")}
        onChange={(code) => code && onChange([...value, code])}
      />
    </div>
  );
}

function FormIndexes({ codes }: { codes: string[] }) {
  const t = useTranslations("sourceData");
  const label = useRefLabel("index");
  return (
    <p className="text-xs text-muted">
      {t("formIndexes", { list: codes.map((c) => label(c)).join(", ") })}
    </p>
  );
}
