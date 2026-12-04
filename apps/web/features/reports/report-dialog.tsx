"use client";

import { useQuery, useQueryClient } from "@tanstack/react-query";
import { CalendarClock, Play, Snowflake } from "lucide-react";
import { useLocale, useTranslations } from "next-intl";
import { useId, useMemo, useState } from "react";
import { Button } from "@/components/ui/button";
import { Callout } from "@/components/ui/callout";
import { Combobox } from "@/components/ui/combobox";
import { Dialog, DialogContent, DialogFooter } from "@/components/ui/dialog";
import { Input } from "@/components/ui/input";
import { Label } from "@/components/ui/label";
import { Select } from "@/components/ui/select";
import { Switch } from "@/components/ui/switch";
import { toast } from "@/components/ui/toast";
import { useScopedUnitOptions } from "@/features/stats/filter-bar";
import {
  REPORT_FORMATS,
  REPORT_FREQUENCIES,
  WORK_SETS,
  type Counting,
  type ReportFormat,
  type ReportFrequency,
  type ReportInfo,
  type ReportParams,
  type WorkSet,
} from "@/lib/api/analytics-types";
import { peopleApi, reportsApi, statsApi } from "@/lib/api/endpoints";
import { LOCALE_CODES, type LocaleCode } from "@/lib/api/types";
import { saveDownloadedFile } from "@/lib/download";
import { resolveText } from "@/lib/localized";
import { useDebounced } from "@/lib/use-debounced";
import { useInstant } from "@/lib/use-format";
import { useProblemMessage } from "@/lib/use-messages";
import { ANNUAL_REPORT, JOBS_KEY, reportKind, SUBSCRIPTIONS_KEY, VALID_DAYS, type ReportCaps } from "./shared";

const DEFAULT = "_default";
type Source = "live" | "frozen";

interface FormState {
  unit: string | null;
  source: Source;
  yearFrom: string;
  yearTo: string;
  period: string | null;
  counting: Counting;
  set: WorkSet | typeof DEFAULT;
  person: string | null;
  personLabel: string;
  cvFormat: "institution" | "yok";
  style: "apa" | "chicago";
  format: ReportFormat;
  locale: LocaleCode;
  background: boolean;
  frequency: ReportFrequency;
}

const YEAR = /^\d{4}$/;

function initialState(report: ReportInfo, locale: string): FormState {
  const last = String(new Date().getFullYear() - 1);
  return {
    unit: null,
    source: report.frozenPeriodRequired ? "frozen" : "live",
    yearFrom: last,
    yearTo: last,
    period: null,
    counting: "whole",
    set: DEFAULT,
    person: null,
    personLabel: "",
    cvFormat: "institution",
    style: "apa",
    format: "xlsx",
    locale: (LOCALE_CODES as readonly string[]).includes(locale) ? (locale as LocaleCode) : "tr",
    background: false,
    frequency: "MONTHLY",
  };
}

export type ReportDialogMode = "run" | "subscribe";

export interface ReportDialogProps {
  report: ReportInfo;
  mode: ReportDialogMode;
  caps: ReportCaps;
  onClose: () => void;
  /** A run continued in the background (job id), or a subscription was created. */
  onDone: (result: { jobId?: string }) => void;
}

/**
 * Parameters of a report run or a scheduled subscription. The unit picker offers only the caller's
 * statistics scope (the server derives the scope from the session again); official reports refuse live
 * data and require a frozen period. The header block previews what the file states about scope,
 * filters, data date and live/frozen data.
 */
export function ReportDialog({ report, mode, caps, onClose, onDone }: ReportDialogProps) {
  const t = useTranslations("reports");
  const tf = useTranslations("stats.filters");
  const ts = useTranslations("stats");
  const tl = useTranslations("locale");
  const tc = useTranslations("common");
  const locale = useLocale();
  const instant = useInstant();
  const problem = useProblemMessage();
  const queryClient = useQueryClient();
  const ids = {
    unit: useId(),
    source: useId(),
    from: useId(),
    to: useId(),
    period: useId(),
    counting: useId(),
    set: useId(),
    person: useId(),
    cvFormat: useId(),
    style: useId(),
    format: useId(),
    locale: useId(),
    background: useId(),
    frequency: useId(),
  };
  const [s, setS] = useState<FormState>(() => initialState(report, locale));
  const [touched, setTouched] = useState(false);
  const [pending, setPending] = useState(false);
  const [error, setError] = useState<string | null>(null);
  const set = <K extends keyof FormState>(k: K, v: FormState[K]) => setS((prev) => ({ ...prev, [k]: v }));

  const kind = reportKind(report);
  const isCv = kind === "CV";
  const official = kind === "OFFICIAL" || report.frozenPeriodRequired;
  const annual = report.code === ANNUAL_REPORT;
  const units = useScopedUnitOptions(caps.scopeUnits);
  const periods = useQuery({
    queryKey: ["stats", "periods"],
    queryFn: statsApi.periods,
    enabled: !isCv && caps.statsView,
    staleTime: 60_000,
  });
  const frozen = useMemo(() => (periods.data ?? []).filter((p) => p.status === "FROZEN"), [periods.data]);
  const selectedPeriod = frozen.find((p) => p.code === s.period) ?? null;

  const [personQuery, setPersonQuery] = useState("");
  const personSearch = useDebounced(personQuery.trim(), 300);
  const people = useQuery({
    queryKey: ["people", "lookup", personSearch, locale],
    queryFn: () => peopleApi.lookup(personSearch, locale),
    enabled: isCv && !report.selfOnly && personSearch.length >= 2,
  });

  /* ---------- validation ---------- */
  const showYears = !isCv && !official;
  const yearFromOk = !showYears || annual || YEAR.test(s.yearFrom);
  const yearToOk = !showYears || YEAR.test(s.yearTo);
  const orderOk = !showYears || annual || !yearFromOk || !yearToOk || Number(s.yearFrom) <= Number(s.yearTo);
  const periodOk = isCv || s.source === "live" || !!s.period;
  // Without a person link there is no "own CV": the person must be chosen (the server answers person_required).
  const personNeeded = isCv && !caps.hasPerson;
  const personOk = !personNeeded || !!s.person;
  const valid = yearFromOk && yearToOk && orderOk && periodOk && personOk;

  const params = (): ReportParams => {
    if (isCv) {
      return { cvFormat: s.cvFormat, style: s.style, ...(s.person ? { person: s.person } : {}) };
    }
    const p: ReportParams = { counting: s.counting };
    if (s.unit) p.unit = s.unit;
    if (showYears) {
      if (!annual) p.yearFrom = Number(s.yearFrom);
      p.yearTo = Number(s.yearTo);
    }
    if (s.source === "frozen" && s.period) p.period = s.period;
    if (s.set !== DEFAULT) p.set = s.set;
    return p;
  };

  const submit = async () => {
    setTouched(true);
    if (!valid) return;
    setPending(true);
    setError(null);
    try {
      if (mode === "subscribe") {
        await reportsApi.subscribe({ reportCode: report.code, params: params(), format: s.format, locale: s.locale, frequency: s.frequency });
        toast.success(t("subscribed"), t("subscribedHint", { email: caps.email }));
        await queryClient.invalidateQueries({ queryKey: SUBSCRIPTIONS_KEY });
        onDone({});
        onClose();
        return;
      }
      const outcome = await reportsApi.run(report.code, { params: params(), format: s.format, locale: s.locale, async: s.background });
      await queryClient.invalidateQueries({ queryKey: JOBS_KEY });
      if (outcome.kind === "file") {
        saveDownloadedFile(outcome.file, `${report.code}.${s.format}`);
        toast.success(t("runDone"), t("runDoneHint"));
        onDone({});
      } else {
        toast.info(t("runQueued"), t("runQueuedHint"));
        onDone({ jobId: outcome.jobId });
      }
      onClose();
    } catch (e) {
      setError(problem(e));
    } finally {
      setPending(false);
    }
  };

  /* ---------- header preview ---------- */
  const unitLabel = s.unit ? (units.options.find((o) => o.value === s.unit)?.label ?? s.unit) : null;
  const scopeText = isCv
    ? s.person
      ? s.personLabel
      : personNeeded
        ? "—"
        : t("headerOwnCv")
    : unitLabel
      ? t("headerUnit", { unit: unitLabel })
      : caps.scopeUnits === null
        ? t("scopeInstitution")
        : t("headerOwnScope");
  const periodText = isCv
    ? t("headerCareer")
    : official
      ? selectedPeriod
        ? selectedPeriod.yearFrom
          ? selectedPeriod.yearTo && selectedPeriod.yearTo !== selectedPeriod.yearFrom
            ? `${selectedPeriod.yearFrom}–${selectedPeriod.yearTo}`
            : String(selectedPeriod.yearFrom)
          : "—"
        : "—"
      : annual
        ? s.yearTo
        : s.yearFrom === s.yearTo
          ? s.yearTo
          : `${s.yearFrom}–${s.yearTo}`;
  const dataText =
    !isCv && s.source === "frozen"
      ? selectedPeriod
        ? t("headerFrozen", { code: selectedPeriod.code, date: instant(selectedPeriod.frozenAt) })
        : t("headerFrozenPending")
      : t("headerLive");
  const filterText = isCv
    ? `${t(`cvFormat.${s.cvFormat}`)} · ${t(`style.${s.style}`)}`
    : [ts(`countingName.${s.counting}`), s.set === DEFAULT ? tf("setDefault") : `${s.set} · ${ts(`setName.${s.set}`)}`].join(" · ");

  const Icon = mode === "run" ? Play : CalendarClock;

  return (
    <Dialog open onOpenChange={(o) => !o && onClose()}>
      <DialogContent
        title={mode === "run" ? t("runTitle", { title: report.title }) : t("subscribeTitle", { title: report.title })}
        description={report.note}
        size="lg"
      >
        <form
          noValidate
          className="flex flex-col gap-5"
          onSubmit={(e) => {
            e.preventDefault();
            void submit();
          }}
        >
          {official ? (
            <Callout variant="info" title={t("officialTitle")}>
              {t("officialBody")}
            </Callout>
          ) : null}

          {isCv ? (
            <div className="grid gap-4 sm:grid-cols-2">
              {!report.selfOnly ? (
                <div className="flex flex-col gap-1.5 sm:col-span-2">
                  <Label htmlFor={ids.person} required={personNeeded}>
                    {t("person")}
                  </Label>
                  <Combobox
                    id={ids.person}
                    value={s.person}
                    selectedLabel={s.personLabel || undefined}
                    options={(people.data ?? []).map((p) => ({ value: p.id, label: p.displayName, description: p.unitName ?? undefined }))}
                    onQueryChange={setPersonQuery}
                    minQueryLength={2}
                    loading={people.isFetching}
                    clearable
                    placeholder={personNeeded ? t("personSearch") : t("personPlaceholder")}
                    aria-describedby={`${ids.person}-hint`}
                    aria-invalid={touched && !personOk ? true : undefined}
                    aria-required={personNeeded ? true : undefined}
                    onChange={(v, o) => setS((prev) => ({ ...prev, person: v, personLabel: o?.label ?? "" }))}
                  />
                  <p id={`${ids.person}-hint`} className={touched && !personOk ? "text-xs text-danger" : "text-xs text-muted"}>
                    {personNeeded ? `${t("personRequiredHint")} ${t("personHint")}` : t("personHint")}
                  </p>
                </div>
              ) : null}
              <div className="flex flex-col gap-1.5">
                <Label htmlFor={ids.cvFormat}>{t("cvFormatLabel")}</Label>
                <Select
                  id={ids.cvFormat}
                  value={s.cvFormat}
                  onValueChange={(v) => set("cvFormat", v)}
                  options={(["institution", "yok"] as const).map((v) => ({ value: v, label: t(`cvFormat.${v}`) }))}
                />
              </div>
              <div className="flex flex-col gap-1.5">
                <Label htmlFor={ids.style}>{t("styleLabel")}</Label>
                <Select
                  id={ids.style}
                  value={s.style}
                  onValueChange={(v) => set("style", v)}
                  options={(["apa", "chicago"] as const).map((v) => ({ value: v, label: t(`style.${v}`) }))}
                />
              </div>
            </div>
          ) : (
            <>
              <div className="flex flex-col gap-1.5">
                <Label htmlFor={ids.unit}>{tf("unit")}</Label>
                <Combobox
                  id={ids.unit}
                  value={s.unit}
                  onChange={(v) => set("unit", v)}
                  options={units.options}
                  loading={units.loading}
                  clearable
                  placeholder={caps.scopeUnits === null ? tf("unitAll") : tf("unitScope")}
                  aria-describedby={`${ids.unit}-hint`}
                />
                <p id={`${ids.unit}-hint`} className="text-xs text-muted">
                  {caps.scopeUnits === null ? t("unitHintInstitution") : t("unitHintScope")}
                </p>
              </div>

              <div className="grid gap-4 sm:grid-cols-2">
                <div className="flex flex-col gap-1.5">
                  <Label htmlFor={ids.source}>{tf("data")}</Label>
                  <Select<Source>
                    id={ids.source}
                    value={s.source}
                    disabled={official}
                    onValueChange={(v) => set("source", v)}
                    options={[
                      { value: "live", label: tf("live") },
                      { value: "frozen", label: t("frozenPeriod") },
                    ]}
                    aria-describedby={official ? `${ids.source}-hint` : undefined}
                  />
                  {official ? (
                    <p id={`${ids.source}-hint`} className="text-xs text-muted">
                      {t("liveRefused")}
                    </p>
                  ) : null}
                </div>
                {s.source === "frozen" ? (
                  <div className="flex flex-col gap-1.5">
                    <Label htmlFor={ids.period} required>
                      {tf("period")}
                    </Label>
                    <Select<string>
                      id={ids.period}
                      value={s.period ?? undefined}
                      onValueChange={(v) => set("period", v)}
                      placeholder={t("periodPlaceholder")}
                      disabled={frozen.length === 0}
                      options={frozen.map((p) => ({ value: p.code, label: `${p.code} · ${resolveText(p.name, locale)}` }))}
                      aria-invalid={touched && !periodOk ? true : undefined}
                      aria-describedby={`${ids.period}-hint`}
                    />
                    <p id={`${ids.period}-hint`} className={touched && !periodOk ? "text-xs text-danger" : "text-xs text-muted"}>
                      {periods.isPending && caps.statsView
                        ? tc("loading")
                        : frozen.length === 0
                          ? t("noFrozenPeriods")
                          : touched && !periodOk
                            ? t("periodRequired")
                            : t("periodHint")}
                    </p>
                  </div>
                ) : null}
              </div>

              {showYears ? (
                <fieldset className="flex flex-col gap-1.5">
                  <legend className="mb-1.5 text-sm font-medium">{annual ? t("reportYear") : tf("yearRange")}</legend>
                  <div className="flex flex-wrap items-end gap-3">
                    {!annual ? (
                      <div className="flex flex-col gap-1">
                        <Label htmlFor={ids.from} className="text-xs text-muted">
                          {tf("yearFrom")}
                        </Label>
                        <Input
                          id={ids.from}
                          inputMode="numeric"
                          maxLength={4}
                          className="w-28"
                          value={s.yearFrom}
                          aria-invalid={touched && (!yearFromOk || !orderOk) ? true : undefined}
                          onChange={(e) => set("yearFrom", e.target.value.replace(/\D/g, ""))}
                        />
                      </div>
                    ) : null}
                    <div className="flex flex-col gap-1">
                      <Label htmlFor={ids.to} className="text-xs text-muted">
                        {annual ? t("reportYear") : tf("yearTo")}
                      </Label>
                      <Input
                        id={ids.to}
                        inputMode="numeric"
                        maxLength={4}
                        className="w-28"
                        value={s.yearTo}
                        aria-invalid={touched && (!yearToOk || !orderOk) ? true : undefined}
                        onChange={(e) => set("yearTo", e.target.value.replace(/\D/g, ""))}
                      />
                    </div>
                  </div>
                  {touched && (!yearFromOk || !yearToOk || !orderOk) ? (
                    <p className="text-xs text-danger" role="alert">
                      {t("yearsInvalid")}
                    </p>
                  ) : annual ? (
                    <p className="text-xs text-muted">{t("annualHint")}</p>
                  ) : null}
                </fieldset>
              ) : null}

              <details className="rounded-md border border-border px-3 py-2">
                <summary className="cursor-pointer text-sm font-medium">{t("advanced")}</summary>
                <div className="grid gap-4 pt-3 sm:grid-cols-2">
                  <div className="flex flex-col gap-1.5">
                    <Label htmlFor={ids.counting}>{tf("counting")}</Label>
                    <Select<Counting>
                      id={ids.counting}
                      value={s.counting}
                      onValueChange={(v) => set("counting", v)}
                      options={(["whole", "fractional"] as const).map((c) => ({ value: c, label: ts(`countingName.${c}`) }))}
                    />
                  </div>
                  <div className="flex flex-col gap-1.5">
                    <Label htmlFor={ids.set}>{tf("set")}</Label>
                    <Select<WorkSet | typeof DEFAULT>
                      id={ids.set}
                      value={s.set}
                      onValueChange={(v) => set("set", v)}
                      options={[
                        { value: DEFAULT, label: tf("setDefault") },
                        ...WORK_SETS.map((w) => ({ value: w, label: `${w} · ${ts(`setName.${w}`)}` })),
                      ]}
                    />
                  </div>
                </div>
              </details>
            </>
          )}

          <div className="grid gap-4 sm:grid-cols-2">
            <div className="flex flex-col gap-1.5">
              <Label htmlFor={ids.format}>{t("format")}</Label>
              <Select<ReportFormat>
                id={ids.format}
                value={s.format}
                onValueChange={(v) => set("format", v)}
                options={REPORT_FORMATS.filter((f) => report.formats.includes(f)).map((f) => ({ value: f, label: t(`formatName.${f}`) }))}
              />
            </div>
            <div className="flex flex-col gap-1.5">
              <Label htmlFor={ids.locale}>{t("reportLanguage")}</Label>
              <Select<LocaleCode>
                id={ids.locale}
                value={s.locale}
                onValueChange={(v) => set("locale", v)}
                options={LOCALE_CODES.map((l) => ({ value: l, label: tl(l) }))}
              />
            </div>
            {mode === "subscribe" ? (
              <div className="flex flex-col gap-1.5">
                <Label htmlFor={ids.frequency}>{t("frequency")}</Label>
                <Select<ReportFrequency>
                  id={ids.frequency}
                  value={s.frequency}
                  onValueChange={(v) => set("frequency", v)}
                  options={REPORT_FREQUENCIES.map((f) => ({ value: f, label: t(`frequencyName.${f}`) }))}
                />
              </div>
            ) : (
              <div className="flex flex-col gap-1.5 sm:col-span-2">
                <div className="flex items-center gap-3">
                  <Switch id={ids.background} checked={s.background} onCheckedChange={(v) => set("background", v)} aria-describedby={`${ids.background}-hint`} />
                  <Label htmlFor={ids.background}>{t("background")}</Label>
                </div>
                <p id={`${ids.background}-hint`} className="text-xs text-muted">
                  {t("backgroundHint", { days: VALID_DAYS })}
                </p>
              </div>
            )}
          </div>

          {mode === "subscribe" ? (
            <Callout variant="info" title={t("recipientsTitle")}>
              {t("recipientsBody", { email: caps.email })}
            </Callout>
          ) : null}

          <section aria-labelledby={`${ids.format}-header`} className="flex flex-col gap-2 rounded-md border border-border bg-surface-2 p-3">
            <h3 id={`${ids.format}-header`} className="flex items-center gap-2 text-sm font-semibold">
              {!isCv && s.source === "frozen" ? <Snowflake className="size-4 text-muted" aria-hidden="true" /> : null}
              {t("headerTitle")}
            </h3>
            <dl className="grid gap-x-4 gap-y-1.5 text-sm sm:grid-cols-[max-content_minmax(0,1fr)]">
              <dt className="text-muted">{t("headerScope")}</dt>
              <dd className="min-w-0 break-words">{scopeText}</dd>
              <dt className="text-muted">{t("headerPeriod")}</dt>
              <dd>{periodText}</dd>
              <dt className="text-muted">{t("headerFilters")}</dt>
              <dd className="min-w-0 break-words">{filterText}</dd>
              <dt className="text-muted">{t("headerData")}</dt>
              <dd className="min-w-0 break-words">{dataText}</dd>
            </dl>
            <p className="text-xs text-muted">{t("headerNote")}</p>
          </section>

          {error ? (
            <Callout variant="danger" role="alert">
              {error}
            </Callout>
          ) : null}

          <DialogFooter className="mt-0">
            <Button type="button" variant="secondary" onClick={onClose}>
              {tc("cancel")}
            </Button>
            <Button type="submit" loading={pending}>
              <Icon aria-hidden="true" />
              {mode === "run" ? t("run") : t("subscribe")}
            </Button>
          </DialogFooter>
        </form>
      </DialogContent>
    </Dialog>
  );
}
