"use client";

import { useQuery, useQueryClient } from "@tanstack/react-query";
import { Hammer, Lock, Snowflake, Sun, Upload } from "lucide-react";
import { useLocale, useTranslations } from "next-intl";
import { useId, useMemo, useState } from "react";
import { ConfirmDialog } from "@/components/ui/alert-dialog";
import { Badge } from "@/components/ui/badge";
import { Button } from "@/components/ui/button";
import { Callout } from "@/components/ui/callout";
import { Card, CardContent, CardDescription, CardFooter, CardHeader, CardTitle } from "@/components/ui/card";
import { Checkbox } from "@/components/ui/checkbox";
import { Combobox } from "@/components/ui/combobox";
import { DataTable, type Column } from "@/components/ui/data-table";
import { Dialog, DialogContent, DialogFooter } from "@/components/ui/dialog";
import { Input, Textarea } from "@/components/ui/input";
import { Label } from "@/components/ui/label";
import { LocalizedTextInput, type LocalizedValue } from "@/components/ui/localized-text-input";
import { Select } from "@/components/ui/select";
import { Skeleton } from "@/components/ui/skeleton";
import { Switch } from "@/components/ui/switch";
import { Tabs, TabsContent, TabsList, TabsTrigger } from "@/components/ui/tabs";
import { toast } from "@/components/ui/toast";
import {
  CITATION_SOURCES,
  NEWTON_COMPONENTS,
  QUARTILE_SOURCES,
  type AnalyticsSettingsData,
  type MetricAdminRow,
  type MetricMetaAdmin,
  type NewtonComponent,
  type NewtonConfig,
  type ReconcileReport,
  type StatsPeriod,
} from "@/lib/api/analytics-types";
import { statsAdminApi, statsApi } from "@/lib/api/endpoints";
import { isApiError } from "@/lib/api/errors";
import type { LocaleCode } from "@/lib/api/types";
import { fromLocalizedValue, resolveText, toLocalizedValue } from "@/lib/localized";
import { sourceName } from "@/lib/sources";
import { useInstant } from "@/lib/use-format";
import { useProblemMessage } from "@/lib/use-messages";
import { LIMITS } from "@/lib/validation-keys";
import { METRICS_KEY, useMetricCatalogue } from "./context";
import { useSourceLabel } from "./format";

const NONE = "_none";
const DASHBOARD_IDS = Array.from({ length: 20 }, (_, i) => `P${String(i + 1).padStart(2, "0")}`);

/** A 403 on a privileged admin action usually means the session is not MFA-verified. */
function useAdminProblem() {
  const problem = useProblemMessage();
  const t = useTranslations("stats.admin");
  return (e: unknown) => (isApiError(e) && e.code === "forbidden" ? `${problem(e)} ${t("privilegedHint")}` : problem(e));
}

export function AnalyticsAdmin({ requiredLocales }: { requiredLocales: LocaleCode[] }) {
  const t = useTranslations("stats.admin");
  return (
    <Tabs defaultValue="metrics">
      <TabsList aria-label={t("tabsLabel")} className="flex-wrap">
        <TabsTrigger value="metrics">{t("tabMetrics")}</TabsTrigger>
        <TabsTrigger value="settings">{t("tabSettings")}</TabsTrigger>
        <TabsTrigger value="newton">{t("tabNewton")}</TabsTrigger>
        <TabsTrigger value="maintenance">{t("tabMaintenance")}</TabsTrigger>
      </TabsList>
      <TabsContent value="metrics">
        <MetricsAdmin requiredLocales={requiredLocales} />
      </TabsContent>
      <TabsContent value="settings">
        <SettingsAdmin />
      </TabsContent>
      <TabsContent value="newton">
        <NewtonAdmin />
      </TabsContent>
      <TabsContent value="maintenance">
        <MaintenanceAdmin />
      </TabsContent>
    </Tabs>
  );
}

/* ---------- metric presentation metadata ---------- */

export const ADMIN_METRICS_KEY = (locale: string) => ["stats", "admin", "metrics", locale] as const;

/** The editable presentation of a metric needs its class, unit and set (from the admin list, hidden metrics included). */
type EditableMetric = Pick<MetricAdminRow, "code" | "dataClass" | "unit" | "set"> & {
  drill?: boolean;
  /** Effective dashboard placement (catalogue placement plus the administrator's additions). */
  placement: string[];
};

function MetricsAdmin({ requiredLocales }: { requiredLocales: LocaleCode[] }) {
  const t = useTranslations("stats.admin");
  const locale = useLocale();
  const problem = useAdminProblem();
  // The admin list includes hidden metrics (the public catalogue omits them, so they would be impossible to unhide).
  const all = useQuery({ queryKey: ADMIN_METRICS_KEY(locale), queryFn: () => statsAdminApi.metrics(locale), staleTime: 60_000 });
  const catalogue = useMetricCatalogue();
  const [code, setCode] = useState<string | null>(null);
  const pickerId = useId();
  const options = useMemo(
    () =>
      (all.data ?? []).map((m) => ({
        value: m.code,
        label: m.label || m.code,
        description: `${m.code} · ${m.dataClass}${m.hidden ? ` · ${t("hiddenBadge")}` : ""}`,
      })),
    [all.data, t],
  );
  const row = all.data?.find((m) => m.code === code);
  const metric: EditableMetric | undefined = row
    ? {
        code: row.code,
        dataClass: row.dataClass,
        unit: row.unit,
        set: row.set,
        drill: catalogue.data?.find((m) => m.code === row.code)?.drill,
        placement: row.dashboards ?? [],
      }
    : undefined;
  const hiddenCount = (all.data ?? []).filter((m) => m.hidden).length;
  return (
    <div className="flex flex-col gap-4">
      <Callout variant="info">{t("metricsIntro")}</Callout>
      <div className="flex max-w-xl flex-col gap-1.5">
        <Label htmlFor={pickerId}>{t("chooseMetric")}</Label>
        <Combobox id={pickerId} value={code} onChange={(v) => setCode(v)} options={options} loading={all.isPending} aria-describedby={`${pickerId}-hint`} />
        <p id={`${pickerId}-hint`} className="text-xs text-muted">
          {all.data ? t("metricCount", { count: all.data.length, hidden: hiddenCount }) : null}
        </p>
        {all.error ? <p className="text-sm text-danger">{problem(all.error)}</p> : null}
      </div>
      {metric ? <MetricMetaEditor key={metric.code} metric={metric} requiredLocales={requiredLocales} /> : null}
    </div>
  );
}

function MetricMetaEditor({ metric, requiredLocales }: { metric: EditableMetric; requiredLocales: LocaleCode[] }) {
  const q = useQuery({ queryKey: ["stats", "admin", "meta", metric.code], queryFn: () => statsAdminApi.meta(metric.code) });
  const problem = useAdminProblem();
  if (q.isPending) return <Skeleton className="h-96" />;
  if (q.error) return <Callout variant="danger">{problem(q.error)}</Callout>;
  return <MetaForm metric={metric} meta={q.data} requiredLocales={requiredLocales} />;
}

function MetaForm({ metric, meta, requiredLocales }: { metric: EditableMetric; meta: MetricMetaAdmin; requiredLocales: LocaleCode[] }) {
  const t = useTranslations("stats.admin");
  const ts = useTranslations("stats");
  const tc = useTranslations("common");
  const sourceLabel = useSourceLabel();
  const problem = useAdminProblem();
  const qc = useQueryClient();
  const locale = useLocale();
  const ids = { k: useId(), cs: useId(), qs: useId(), counting: useId(), set: useId(), hidden: useId() };
  const [labels, setLabels] = useState<LocalizedValue>(toLocalizedValue(meta.labels));
  const [descriptions, setDescriptions] = useState<LocalizedValue>(toLocalizedValue(meta.descriptions));
  const [k, setK] = useState(meta.kThreshold === null ? "" : String(meta.kThreshold));
  const [defaults, setDefaults] = useState<Record<string, string>>(
    Object.fromEntries(Object.entries(meta.defaults ?? {}).map(([key, v]) => [key, String(v)])),
  );
  const [dashboards, setDashboards] = useState<string[]>(meta.dashboards ?? []);
  const [hidden, setHidden] = useState(meta.hidden);
  const catalogueDashboards = useMemo(
    () => new Set(metric.placement.filter((d) => !(meta.dashboards ?? []).includes(d))),
    [metric.placement, meta.dashboards],
  );
  const [error, setError] = useState<string | null>(null);
  const [pending, setPending] = useState(false);
  const kInvalid = k !== "" && (!/^\d+$/.test(k) || Number(k) < 5);
  const labelMissing = requiredLocales.some((l) => labels[l].trim() === "");

  const setDefault = (key: string, v: string) =>
    setDefaults((d) => {
      const next = { ...d };
      if (v === NONE) delete next[key];
      else next[key] = v;
      return next;
    });

  const save = async () => {
    setPending(true);
    setError(null);
    try {
      await statsAdminApi.updateMeta(metric.code, {
        labels: fromLocalizedValue(labels),
        descriptions: fromLocalizedValue(descriptions),
        defaults,
        kThreshold: k === "" ? null : Number(k),
        dashboards,
        hidden,
        version: meta.version,
      });
      toast.success(t("metaSaved"));
      await Promise.all([
        qc.invalidateQueries({ queryKey: ["stats", "admin", "meta", metric.code] }),
        qc.invalidateQueries({ queryKey: ["stats", "admin", "metrics"] }),
        qc.invalidateQueries({ queryKey: METRICS_KEY(locale) }),
        qc.invalidateQueries({ queryKey: ["stats", "dashboards"] }),
      ]);
    } catch (e) {
      setError(problem(e));
    } finally {
      setPending(false);
    }
  };

  const selectDefault = (key: "citationSource" | "quartileSource" | "counting" | "set", id: string, opts: { value: string; label: string }[]) => (
    <div className="flex flex-col gap-1.5">
      <Label htmlFor={id}>{t(`default.${key}`)}</Label>
      <Select id={id} value={defaults[key] ?? NONE} onValueChange={(v) => setDefault(key, v)} options={[{ value: NONE, label: t("noDefault") }, ...opts]} />
    </div>
  );

  return (
    <Card>
      <CardHeader>
        <CardTitle className="flex flex-wrap items-center gap-2">
          {resolveText(fromLocalizedValue(labels), locale) || metric.code}
          <code className="font-mono text-xs font-normal text-muted">{metric.code}</code>
        </CardTitle>
        <CardDescription>{t("formulaLocked")}</CardDescription>
      </CardHeader>
      <CardContent className="flex flex-col gap-5">
        <dl className="grid gap-3 rounded-md border border-border bg-surface-2 p-3 text-sm sm:grid-cols-4">
          <div>
            <dt className="text-xs text-muted">{ts("definition.dataClass")}</dt>
            <dd>{ts(`dataClass.${metric.dataClass}`)}</dd>
          </div>
          <div>
            <dt className="text-xs text-muted">{t("valueUnit")}</dt>
            <dd className="font-mono text-xs">{metric.unit}</dd>
          </div>
          <div>
            <dt className="text-xs text-muted">{ts("definition.set")}</dt>
            <dd>{metric.set ?? "—"}</dd>
          </div>
          <div>
            <dt className="text-xs text-muted">{t("drillable")}</dt>
            <dd>{metric.drill === undefined ? "—" : metric.drill ? tc("yes") : tc("no")}</dd>
          </div>
        </dl>
        <LocalizedTextInput label={t("labels")} value={labels} onChange={setLabels} required={requiredLocales} maxLength={200} />
        <LocalizedTextInput
          label={t("descriptions")}
          value={descriptions}
          onChange={setDescriptions}
          required={[]}
          multiline
          maxLength={2000}
        />
        <div className="grid gap-4 sm:grid-cols-2 lg:grid-cols-4">
          {selectDefault("citationSource", ids.cs, CITATION_SOURCES.map((s) => ({ value: s, label: sourceLabel(s) })))}
          {selectDefault("quartileSource", ids.qs, QUARTILE_SOURCES.map((s) => ({ value: s, label: sourceName(s) })))}
          {selectDefault("counting", ids.counting, [
            { value: "whole", label: ts("countingName.whole") },
            { value: "fractional", label: ts("countingName.fractional") },
          ])}
          {selectDefault("set", ids.set, (["E1", "E2", "E3"] as const).map((s) => ({ value: s, label: `${s} · ${ts(`setName.${s}`)}` })))}
        </div>
        <div className="grid gap-4 sm:grid-cols-2">
          <div className="flex flex-col gap-1.5">
            <Label htmlFor={ids.k}>{t("kThreshold")}</Label>
            <Input id={ids.k} inputMode="numeric" className="w-32" value={k} onChange={(e) => setK(e.target.value.replace(/\D/g, ""))} aria-invalid={kInvalid || undefined} />
            <p className={kInvalid ? "text-xs text-danger" : "text-xs text-muted"}>{t("kHint")}</p>
          </div>
          <div className="flex items-center gap-3 self-center">
            <Switch id={ids.hidden} checked={hidden} onCheckedChange={setHidden} />
            <Label htmlFor={ids.hidden}>{t("hidden")}</Label>
          </div>
        </div>
        <fieldset className="flex flex-col gap-2">
          <legend className="text-sm font-medium">{t("dashboards")}</legend>
          <div className="grid grid-cols-4 gap-2 sm:grid-cols-10">
            {DASHBOARD_IDS.map((d) => {
              // Catalogue placement is fixed (code-defined); administrators can only add dashboards.
              const fixed = catalogueDashboards.has(d);
              return (
                <label key={d} className="flex items-center gap-1.5 text-sm" title={fixed ? t("dashboardFixed") : undefined}>
                  <Checkbox
                    checked={fixed || dashboards.includes(d)}
                    disabled={fixed}
                    onCheckedChange={(v) => setDashboards((list) => (v === true ? [...list, d].sort() : list.filter((x) => x !== d)))}
                  />
                  <span className="font-mono text-xs">{d}</span>
                  {fixed ? <span className="sr-only">{t("dashboardFixed")}</span> : null}
                </label>
              );
            })}
          </div>
          <p className="text-xs text-muted">{t("dashboardsHint")}</p>
        </fieldset>
        {error ? <Callout variant="danger">{error}</Callout> : null}
      </CardContent>
      <CardFooter>
        <Button onClick={() => void save()} loading={pending} disabled={kInvalid || labelMissing}>
          {tc("save")}
        </Button>
      </CardFooter>
    </Card>
  );
}

/* ---------- settings ---------- */

function SettingsAdmin() {
  const q = useQuery({ queryKey: ["stats", "admin", "settings"], queryFn: statsAdminApi.settings });
  const problem = useAdminProblem();
  if (q.isPending) return <Skeleton className="h-72" />;
  if (q.error) return <Callout variant="danger">{problem(q.error)}</Callout>;
  return <SettingsForm initial={q.data} />;
}

function SettingsForm({ initial }: { initial: AnalyticsSettingsData }) {
  const t = useTranslations("stats.admin");
  const tc = useTranslations("common");
  const sourceLabel = useSourceLabel();
  const problem = useAdminProblem();
  const qc = useQueryClient();
  const ids = { cs: useId(), qs: useId(), k: useId(), fwci: useId(), proxy: useId(), stale: useId() };
  const [v, setV] = useState({
    citationSource: initial.citationSource,
    quartileSource: initial.quartileSource,
    kThreshold: String(initial.kThreshold),
    fwciMinCoverage: String(initial.fwciMinCoverage),
    officialProxyYear: initial.officialProxyYear,
    staleProfileDays: String(initial.staleProfileDays),
  });
  const [error, setError] = useState<string | null>(null);
  const [pending, setPending] = useState(false);
  const k = Number(v.kThreshold);
  const fwci = Number(v.fwciMinCoverage);
  const stale = Number(v.staleProfileDays);
  const invalid = {
    k: !Number.isInteger(k) || k < 5 || k > 100,
    fwci: !Number.isFinite(fwci) || fwci < 0.5 || fwci > 1,
    stale: !Number.isInteger(stale) || stale < 30,
  };
  const save = async () => {
    setPending(true);
    setError(null);
    const next: AnalyticsSettingsData = {
      citationSource: v.citationSource,
      quartileSource: v.quartileSource,
      kThreshold: k,
      fwciMinCoverage: fwci,
      officialProxyYear: v.officialProxyYear,
      staleProfileDays: stale,
    };
    const changes = Object.fromEntries(
      Object.entries(next).filter(([key, val]) => initial[key as keyof AnalyticsSettingsData] !== val),
    ) as Partial<AnalyticsSettingsData>;
    try {
      if (Object.keys(changes).length > 0) await statsAdminApi.updateSettings(changes);
      toast.success(t("settingsSaved"));
      await qc.invalidateQueries({ queryKey: ["stats"] });
    } catch (e) {
      setError(problem(e));
    } finally {
      setPending(false);
    }
  };
  return (
    <Card>
      <CardHeader>
        <CardTitle>{t("settingsTitle")}</CardTitle>
        <CardDescription>{t("settingsDescription")}</CardDescription>
      </CardHeader>
      <CardContent className="grid gap-5 sm:grid-cols-2">
        <div className="flex flex-col gap-1.5">
          <Label htmlFor={ids.cs}>{t("setting.citationSource")}</Label>
          <Select id={ids.cs} value={v.citationSource} onValueChange={(x) => setV({ ...v, citationSource: x })} options={CITATION_SOURCES.map((s) => ({ value: s, label: sourceLabel(s) }))} />
        </div>
        <div className="flex flex-col gap-1.5">
          <Label htmlFor={ids.qs}>{t("setting.quartileSource")}</Label>
          <Select id={ids.qs} value={v.quartileSource} onValueChange={(x) => setV({ ...v, quartileSource: x })} options={QUARTILE_SOURCES.map((s) => ({ value: s, label: sourceName(s) }))} />
        </div>
        <NumberField id={ids.k} label={t("setting.kThreshold")} hint={t("setting.kThresholdHint")} value={v.kThreshold} invalid={invalid.k} onChange={(x) => setV({ ...v, kThreshold: x })} />
        <NumberField id={ids.fwci} label={t("setting.fwciMinCoverage")} hint={t("setting.fwciMinCoverageHint")} value={v.fwciMinCoverage} invalid={invalid.fwci} decimal onChange={(x) => setV({ ...v, fwciMinCoverage: x })} />
        <NumberField id={ids.stale} label={t("setting.staleProfileDays")} hint={t("setting.staleProfileDaysHint")} value={v.staleProfileDays} invalid={invalid.stale} onChange={(x) => setV({ ...v, staleProfileDays: x })} />
        <div className="flex flex-col gap-1.5">
          <div className="flex items-center gap-3">
            <Switch id={ids.proxy} checked={v.officialProxyYear} onCheckedChange={(x) => setV({ ...v, officialProxyYear: x })} />
            <Label htmlFor={ids.proxy}>{t("setting.officialProxyYear")}</Label>
          </div>
          <p className="text-xs text-muted">{t("setting.officialProxyYearHint")}</p>
        </div>
        {error ? <Callout variant="danger" className="sm:col-span-2">{error}</Callout> : null}
      </CardContent>
      <CardFooter>
        <Button onClick={() => void save()} loading={pending} disabled={invalid.k || invalid.fwci || invalid.stale}>
          {tc("save")}
        </Button>
      </CardFooter>
    </Card>
  );
}

function NumberField({
  id,
  label,
  hint,
  value,
  invalid,
  decimal,
  onChange,
}: {
  id: string;
  label: string;
  hint: string;
  value: string;
  invalid: boolean;
  decimal?: boolean;
  onChange: (v: string) => void;
}) {
  return (
    <div className="flex flex-col gap-1.5">
      <Label htmlFor={id}>{label}</Label>
      <Input
        id={id}
        inputMode={decimal ? "decimal" : "numeric"}
        className="w-36"
        value={value}
        aria-invalid={invalid || undefined}
        aria-describedby={`${id}-hint`}
        onChange={(e) => onChange(decimal ? e.target.value.replace(",", ".").replace(/[^\d.]/g, "") : e.target.value.replace(/\D/g, ""))}
      />
      <p id={`${id}-hint`} className={invalid ? "text-xs text-danger" : "text-xs text-muted"}>
        {hint}
      </p>
    </div>
  );
}

/* ---------- RDL Newton ---------- */

function NewtonAdmin() {
  const t = useTranslations("stats.admin");
  const tn = useTranslations("stats.newtonComponent");
  const problem = useAdminProblem();
  const qc = useQueryClient();
  const q = useQuery({ queryKey: ["stats", "admin", "newton"], queryFn: statsAdminApi.newtonConfigs });
  const [draftOpen, setDraftOpen] = useState(false);
  const [busy, setBusy] = useState<string | null>(null);
  const [recomputed, setRecomputed] = useState<number | null>(null);
  const published = q.data?.find((c) => c.status === "PUBLISHED") ?? q.data?.[0] ?? null;

  const publish = async (c: NewtonConfig) => {
    setBusy(c.id);
    try {
      await statsAdminApi.newtonPublish(c.id);
      toast.success(t("newtonPublished", { version: String(c.versionNo) }));
      await qc.invalidateQueries({ queryKey: ["stats", "admin", "newton"] });
    } catch (e) {
      toast.error(t("newtonPublishFailed"), problem(e));
    } finally {
      setBusy(null);
    }
  };
  const recompute = async () => {
    setBusy("recompute");
    try {
      const r = await statsAdminApi.newtonRecompute();
      setRecomputed(r.people);
    } catch (e) {
      toast.error(t("newtonRecomputeFailed"), problem(e));
    } finally {
      setBusy(null);
    }
  };
  const sum = (w: Record<string, number>) => Object.values(w).reduce((a, b) => a + b, 0);
  const columns: Column<NewtonConfig>[] = [
    { id: "version", header: t("newtonVersion"), sortValue: (c) => c.versionNo, cell: (c) => `v${c.versionNo}` },
    {
      id: "status",
      header: t("newtonStatus"),
      cell: (c) => (
        <Badge variant={c.status === "PUBLISHED" ? "success" : c.status === "DRAFT" ? "accent" : "neutral"}>{t(`newtonStatusName.${c.status}`)}</Badge>
      ),
    },
    {
      id: "weights",
      header: t("newtonWeights"),
      cell: (c) => (
        <span className="text-xs">{NEWTON_COMPONENTS.map((k) => `${tn(k)} ${c.weights[k] ?? 0}`).join(" · ")}</span>
      ),
    },
    {
      id: "sum",
      header: t("newtonSum"),
      className: "text-end",
      cell: (c) => {
        const s = sum(c.weights);
        return <span className={Math.abs(s - 1) > 1e-6 ? "text-danger" : ""}>{s.toFixed(3)}</span>;
      },
    },
    { id: "norm", header: t("newtonNormalization"), hideBelow: "md", cell: (c) => c.normalization },
    { id: "window", header: t("newtonWindow"), hideBelow: "md", cell: (c) => t("years", { count: c.windowYears }) },
  ];
  return (
    <Card>
      <CardHeader className="sm:flex-row sm:items-start sm:justify-between">
        <div className="flex flex-col gap-1">
          <CardTitle>{t("newtonTitle")}</CardTitle>
          <CardDescription>{t("newtonDescription")}</CardDescription>
        </div>
        <div className="flex gap-2">
          <Button variant="secondary" size="sm" onClick={() => void recompute()} loading={busy === "recompute"}>
            <Hammer aria-hidden="true" />
            {t("newtonRecompute")}
          </Button>
          <Button size="sm" onClick={() => setDraftOpen(true)}>
            {t("newtonNewDraft")}
          </Button>
        </div>
      </CardHeader>
      <CardContent className="flex flex-col gap-3">
        <Callout variant="warning">{t("newtonNotice")}</Callout>
        {recomputed !== null ? <Callout variant="success">{t("newtonRecomputed", { count: recomputed })}</Callout> : null}
        {q.error ? <Callout variant="danger">{problem(q.error)}</Callout> : null}
        <DataTable
          caption={t("newtonTitle")}
          columns={columns}
          rows={q.data}
          loading={q.isPending}
          getRowId={(c) => c.id}
          empty={<p className="px-4 py-6 text-sm text-muted">{t("newtonEmpty")}</p>}
          rowActions={(c) =>
            c.status === "DRAFT" ? (
              <Button
                variant="ghost"
                size="sm"
                onClick={() => void publish(c)}
                loading={busy === c.id}
                disabled={Math.abs(sum(c.weights) - 1) > 1e-6}
                title={Math.abs(sum(c.weights) - 1) > 1e-6 ? t("newtonSumRule") : undefined}
              >
                <Upload aria-hidden="true" />
                {t("newtonPublish")}
              </Button>
            ) : null
          }
        />
      </CardContent>
      {draftOpen ? (
        <NewtonDraftDialog
          base={published}
          onClose={() => setDraftOpen(false)}
          onSaved={() => void qc.invalidateQueries({ queryKey: ["stats", "admin", "newton"] })}
        />
      ) : null}
    </Card>
  );
}

function NewtonDraftDialog({ base, onClose, onSaved }: { base: NewtonConfig | null; onClose: () => void; onSaved: () => void }) {
  const t = useTranslations("stats.admin");
  const tn = useTranslations("stats.newtonComponent");
  const tc = useTranslations("common");
  const problem = useAdminProblem();
  const init = (src: Record<string, number> | undefined, def: number) =>
    Object.fromEntries(NEWTON_COMPONENTS.map((k) => [k, String(src?.[k] ?? def)])) as Record<NewtonComponent, string>;
  const [weights, setWeights] = useState(init(base?.weights, 0.2));
  const [thresholds, setThresholds] = useState(init(base?.thresholds, 10));
  const [normalization, setNormalization] = useState<"LINEAR" | "LOG">(base?.normalization ?? "LINEAR");
  const [windowYears, setWindowYears] = useState(String(base?.windowYears ?? 5));
  const [error, setError] = useState<string | null>(null);
  const [pending, setPending] = useState(false);
  const base_ = useId();
  const w = NEWTON_COMPONENTS.map((k) => Number(weights[k]));
  const th = NEWTON_COMPONENTS.map((k) => Number(thresholds[k]));
  const sum = w.reduce((a, b) => a + (Number.isFinite(b) ? b : 0), 0);
  const shapeOk =
    w.every((x) => Number.isFinite(x) && x >= 0 && x <= 1) &&
    th.every((x) => Number.isFinite(x) && x > 0) &&
    /^\d+$/.test(windowYears) &&
    Number(windowYears) >= 1 &&
    Number(windowYears) <= 50;
  const sumOk = Math.abs(sum - 1) <= 1e-6;
  const save = async () => {
    setPending(true);
    setError(null);
    try {
      const num = (r: Record<NewtonComponent, string>) =>
        Object.fromEntries(NEWTON_COMPONENTS.map((k) => [k, Number(r[k])])) as Record<NewtonComponent, number>;
      await statsAdminApi.newtonDraft({ weights: num(weights), thresholds: num(thresholds), normalization, windowYears: Number(windowYears) });
      toast.success(t("newtonDraftSaved"));
      onSaved();
      onClose();
    } catch (e) {
      setError(problem(e));
    } finally {
      setPending(false);
    }
  };
  const clean = (s: string) => s.replace(",", ".").replace(/[^\d.]/g, "");
  return (
    <Dialog open onOpenChange={(o) => !o && onClose()}>
      <DialogContent title={t("newtonNewDraft")} description={t("newtonDraftDescription")} size="lg">
        <div className="flex flex-col gap-4">
          <table className="w-full text-sm">
            <caption className="sr-only">{t("newtonWeights")}</caption>
            <thead>
              <tr className="text-xs text-muted">
                <th scope="col" className="py-1 text-start">
                  {t("newtonComponentCol")}
                </th>
                <th scope="col" className="py-1 text-start">
                  {t("newtonWeight")}
                </th>
                <th scope="col" className="py-1 text-start">
                  {t("newtonThreshold")}
                </th>
              </tr>
            </thead>
            <tbody>
              {NEWTON_COMPONENTS.map((k) => (
                <tr key={k}>
                  <th scope="row" className="py-1 pe-3 text-start font-medium">
                    {tn(k)}
                  </th>
                  <td className="py-1 pe-3">
                    <Input
                      aria-label={`${tn(k)} · ${t("newtonWeight")}`}
                      inputMode="decimal"
                      className="w-28"
                      value={weights[k]}
                      onChange={(e) => setWeights({ ...weights, [k]: clean(e.target.value) })}
                    />
                  </td>
                  <td className="py-1">
                    <Input
                      aria-label={`${tn(k)} · ${t("newtonThreshold")}`}
                      inputMode="decimal"
                      className="w-28"
                      value={thresholds[k]}
                      onChange={(e) => setThresholds({ ...thresholds, [k]: clean(e.target.value) })}
                    />
                  </td>
                </tr>
              ))}
            </tbody>
          </table>
          <p aria-live="polite" className={sumOk ? "text-sm text-success" : "text-sm text-warning"}>
            {t("newtonSumLive", { sum: sum.toFixed(3) })}
            {sumOk ? null : ` ${t("newtonSumRule")}`}
          </p>
          <div className="grid gap-4 sm:grid-cols-2">
            <div className="flex flex-col gap-1.5">
              <Label htmlFor={`${base_}-norm`}>{t("newtonNormalization")}</Label>
              <Select
                id={`${base_}-norm`}
                value={normalization}
                onValueChange={(v) => setNormalization(v === "LOG" ? "LOG" : "LINEAR")}
                options={[
                  { value: "LINEAR", label: t("normLinear") },
                  { value: "LOG", label: t("normLog") },
                ]}
              />
            </div>
            <div className="flex flex-col gap-1.5">
              <Label htmlFor={`${base_}-win`}>{t("newtonWindow")}</Label>
              <Input id={`${base_}-win`} inputMode="numeric" className="w-28" value={windowYears} onChange={(e) => setWindowYears(e.target.value.replace(/\D/g, ""))} />
            </div>
          </div>
          {error ? <Callout variant="danger">{error}</Callout> : null}
        </div>
        <DialogFooter>
          <Button variant="secondary" onClick={onClose}>
            {tc("cancel")}
          </Button>
          <Button onClick={() => void save()} loading={pending} disabled={!shapeOk}>
            {t("newtonSaveDraft")}
          </Button>
        </DialogFooter>
      </DialogContent>
    </Dialog>
  );
}

/* ---------- rebuild and reconciliation ---------- */

function MaintenanceAdmin() {
  const t = useTranslations("stats.admin");
  const problem = useAdminProblem();
  const qc = useQueryClient();
  const repairId = useId();
  const [rebuildOpen, setRebuildOpen] = useState(false);
  const [rebuilt, setRebuilt] = useState(false);
  const [repair, setRepair] = useState(true);
  const [running, setRunning] = useState(false);
  const [report, setReport] = useState<ReconcileReport | null>(null);
  const [error, setError] = useState<string | null>(null);
  const reconcile = async () => {
    setRunning(true);
    setError(null);
    try {
      setReport(await statsAdminApi.reconcile(repair));
      await qc.invalidateQueries({ queryKey: ["stats"] });
    } catch (e) {
      setError(problem(e));
    } finally {
      setRunning(false);
    }
  };
  const total = report ? Object.values(report.drift).reduce((a, b) => a + b, 0) : 0;
  return (
    <div className="grid gap-4 lg:grid-cols-2">
      <Card>
        <CardHeader>
          <CardTitle>{t("reconcileTitle")}</CardTitle>
          <CardDescription>{t("reconcileDescription")}</CardDescription>
        </CardHeader>
        <CardContent className="flex flex-col gap-4">
          <div className="flex items-center gap-3">
            <Switch id={repairId} checked={repair} onCheckedChange={setRepair} />
            <Label htmlFor={repairId}>{t("reconcileRepair")}</Label>
          </div>
          {error ? <Callout variant="danger">{error}</Callout> : null}
          {report ? (
            <div className="flex flex-col gap-2" aria-live="polite">
              <Callout variant={total === 0 ? "success" : "warning"}>
                {total === 0 ? t("reconcileClean") : t("reconcileDrift", { total, repaired: report.repaired })}
              </Callout>
              <table className="w-full text-sm">
                <caption className="sr-only">{t("reconcileTitle")}</caption>
                <thead>
                  <tr className="border-b border-border text-xs text-muted">
                    <th scope="col" className="py-1.5 text-start">
                      {t("reconcileTable")}
                    </th>
                    <th scope="col" className="py-1.5 text-end">
                      {t("reconcileRows")}
                    </th>
                  </tr>
                </thead>
                <tbody>
                  {Object.entries(report.drift).map(([table, n]) => (
                    <tr key={table} className="border-b border-border last:border-0">
                      <td className="py-1.5 font-mono text-xs">{table}</td>
                      <td className={n > 0 ? "py-1.5 text-end text-warning tabular-nums" : "py-1.5 text-end tabular-nums"}>{n}</td>
                    </tr>
                  ))}
                </tbody>
              </table>
            </div>
          ) : null}
        </CardContent>
        <CardFooter>
          <Button onClick={() => void reconcile()} loading={running}>
            {t("reconcileRun")}
          </Button>
        </CardFooter>
      </Card>
      <Card>
        <CardHeader>
          <CardTitle>{t("rebuildTitle")}</CardTitle>
          <CardDescription>{t("rebuildDescription")}</CardDescription>
        </CardHeader>
        <CardContent>{rebuilt ? <Callout variant="success">{t("rebuildDone")}</Callout> : null}</CardContent>
        <CardFooter>
          <Button variant="secondary" onClick={() => setRebuildOpen(true)}>
            {t("rebuildRun")}
          </Button>
        </CardFooter>
      </Card>
      <ConfirmDialog
        open={rebuildOpen}
        onOpenChange={setRebuildOpen}
        title={t("rebuildTitle")}
        description={t("rebuildConfirm")}
        confirmLabel={t("rebuildRun")}
        onConfirm={async () => {
          await statsAdminApi.rebuild();
          setRebuilt(true);
          await qc.invalidateQueries({ queryKey: ["stats"] });
        }}
      />
    </div>
  );
}

/* ---------- periods ---------- */

/** Period freezing (istatistik §3.4): privileged, MFA-verified, reasons are audited. */
export function PeriodsAdmin({ requiredLocales }: { requiredLocales: LocaleCode[] }) {
  const t = useTranslations("stats.admin");
  const locale = useLocale();
  const instant = useInstant();
  const problem = useAdminProblem();
  const qc = useQueryClient();
  const q = useQuery({ queryKey: ["stats", "periods"], queryFn: statsApi.periods });
  const [freezeOpen, setFreezeOpen] = useState(false);
  const [unfreezing, setUnfreezing] = useState<StatsPeriod | null>(null);
  const columns: Column<StatsPeriod>[] = [
    { id: "code", header: t("periodCode"), sortValue: (p) => p.code, cell: (p) => <code className="font-mono text-xs">{p.code}</code> },
    { id: "name", header: t("periodName"), cell: (p) => <span className="font-medium">{resolveText(p.name, locale)}</span> },
    {
      id: "years",
      header: t("periodYears"),
      cell: (p) => (p.yearFrom ? (p.yearTo && p.yearTo !== p.yearFrom ? `${p.yearFrom}–${p.yearTo}` : String(p.yearFrom)) : "—"),
    },
    {
      id: "status",
      header: t("periodStatus"),
      cell: (p) =>
        p.status === "FROZEN" ? (
          <Badge variant="accent">
            <Snowflake aria-hidden="true" />
            {t("frozen")}
          </Badge>
        ) : (
          <Badge variant="neutral">
            <Sun aria-hidden="true" />
            {t("unfrozen")}
          </Badge>
        ),
    },
    {
      id: "when",
      header: t("periodWhen"),
      hideBelow: "md",
      cell: (p) => (
        <span className="flex flex-col text-xs">
          <span>{t("frozenAt", { date: instant(p.frozenAt) })}</span>
          {p.unfrozenAt ? <span className="text-muted">{t("unfrozenAt", { date: instant(p.unfrozenAt) })}</span> : null}
        </span>
      ),
    },
    {
      id: "reason",
      header: t("periodReason"),
      hideBelow: "lg",
      cell: (p) => <span className="line-clamp-2 text-xs text-muted">{p.status === "FROZEN" ? p.freezeReason : (p.unfreezeReason ?? p.freezeReason)}</span>,
    },
  ];
  return (
    <div className="flex flex-col gap-4">
      <Callout variant="info" title={t("periodsIntroTitle")}>
        {t("periodsIntro")}
      </Callout>
      <div className="flex justify-end">
        <Button onClick={() => setFreezeOpen(true)}>
          <Lock aria-hidden="true" />
          {t("freeze")}
        </Button>
      </div>
      {q.error ? <Callout variant="danger">{problem(q.error)}</Callout> : null}
      <DataTable
        caption={t("periodsTitle")}
        columns={columns}
        rows={q.data}
        loading={q.isPending}
        getRowId={(p) => p.id}
        empty={<p className="px-4 py-6 text-sm text-muted">{t("periodsEmpty")}</p>}
        rowActions={(p) =>
          p.status === "FROZEN" ? (
            <Button variant="ghost" size="sm" onClick={() => setUnfreezing(p)}>
              {t("unfreeze")}
            </Button>
          ) : null
        }
      />
      {freezeOpen ? (
        <FreezeDialog
          requiredLocales={requiredLocales}
          onClose={() => setFreezeOpen(false)}
          onSaved={() => void qc.invalidateQueries({ queryKey: ["stats", "periods"] })}
        />
      ) : null}
      <ConfirmDialog
        open={unfreezing !== null}
        onOpenChange={(o) => !o && setUnfreezing(null)}
        title={t("unfreezeTitle", { code: unfreezing?.code ?? "" })}
        description={t("unfreezeBody")}
        confirmLabel={t("unfreeze")}
        destructive
        requireReason
        onConfirm={async (reason) => {
          await statsAdminApi.unfreeze(unfreezing!.code, reason);
          toast.success(t("unfreezeDone"));
          await qc.invalidateQueries({ queryKey: ["stats"] });
        }}
      />
    </div>
  );
}

function FreezeDialog({ requiredLocales, onClose, onSaved }: { requiredLocales: LocaleCode[]; onClose: () => void; onSaved: () => void }) {
  const t = useTranslations("stats.admin");
  const tu = useTranslations("ui");
  const tc = useTranslations("common");
  const problem = useAdminProblem();
  const ids = { code: useId(), from: useId(), to: useId(), reason: useId() };
  const year = new Date().getFullYear() - 1;
  const [code, setCode] = useState(`Y${year}`);
  const [name, setName] = useState<LocalizedValue>({ tr: "", en: "", az: "" });
  const [from, setFrom] = useState(String(year));
  const [to, setTo] = useState(String(year));
  const [reason, setReason] = useState("");
  const [error, setError] = useState<string | null>(null);
  /** Field the server rejected (problem code mapped onto the form). */
  const [fieldProblem, setFieldProblem] = useState<{ field: "code" | "name" | "reason"; message: string } | null>(null);
  const [pending, setPending] = useState(false);
  const codeOk = /^[A-Za-z0-9_.\-]{1,60}$/.test(code);
  const yearsOk = (from === "" || /^\d{4}$/.test(from)) && (to === "" || /^\d{4}$/.test(to)) && (from === "" || to === "" || Number(from) <= Number(to));
  const nameOk = requiredLocales.every((l) => name[l].trim() !== "") && Object.values(name).some((v) => v.trim() !== "");
  const reasonOk = reason.trim().length >= LIMITS.reasonMin;
  const save = async () => {
    setPending(true);
    setError(null);
    try {
      const r = await statsAdminApi.freeze({
        code,
        name: fromLocalizedValue(name),
        yearFrom: from ? Number(from) : null,
        yearTo: to ? Number(to) : null,
        reason: reason.trim(),
      });
      toast.success(t("freezeDone", { rows: r.rows }));
      onSaved();
      onClose();
    } catch (e) {
      const pc = isApiError(e) ? e.code : null;
      const field =
        pc === "invalid_code" || pc === "period_already_frozen"
          ? "code"
          : pc === "name_required"
            ? "name"
            : pc === "reason_required"
              ? "reason"
              : null;
      setFieldProblem(field ? { field, message: problem(e) } : null);
      setError(field ? null : problem(e));
    } finally {
      setPending(false);
    }
  };
  return (
    <Dialog open onOpenChange={(o) => !o && onClose()}>
      <DialogContent title={t("freezeTitle")} description={t("freezeDescription")} size="lg">
        <div className="flex flex-col gap-4">
          <div className="flex flex-col gap-1.5">
            <Label htmlFor={ids.code} required>
              {t("periodCode")}
            </Label>
            <Input
              id={ids.code}
              className="w-48 font-mono"
              value={code}
              maxLength={60}
              onChange={(e) => {
                setCode(e.target.value.trim());
                if (fieldProblem?.field === "code") setFieldProblem(null);
              }}
              aria-invalid={!codeOk || fieldProblem?.field === "code" || undefined}
              aria-describedby={`${ids.code}-hint`}
            />
            <p id={`${ids.code}-hint`} className={fieldProblem?.field === "code" ? "text-xs text-danger" : "text-xs text-muted"}>
              {fieldProblem?.field === "code" ? fieldProblem.message : t("periodCodeHint")}
            </p>
          </div>
          <LocalizedTextInput label={t("periodName")} value={name} onChange={setName} required={requiredLocales} maxLength={200} />
          {fieldProblem?.field === "name" ? (
            <p className="-mt-2 text-xs text-danger" role="alert">
              {fieldProblem.message}
            </p>
          ) : null}
          <div className="flex gap-4">
            <div className="flex flex-col gap-1.5">
              <Label htmlFor={ids.from}>{t("yearFrom")}</Label>
              <Input id={ids.from} inputMode="numeric" maxLength={4} className="w-28" value={from} onChange={(e) => setFrom(e.target.value.replace(/\D/g, ""))} />
            </div>
            <div className="flex flex-col gap-1.5">
              <Label htmlFor={ids.to}>{t("yearTo")}</Label>
              <Input id={ids.to} inputMode="numeric" maxLength={4} className="w-28" value={to} onChange={(e) => setTo(e.target.value.replace(/\D/g, ""))} />
            </div>
          </div>
          <div className="flex flex-col gap-1.5">
            <Label htmlFor={ids.reason} required>
              {tu("reasonLabel")}
            </Label>
            <Textarea
              id={ids.reason}
              value={reason}
              maxLength={1000}
              onChange={(e) => {
                setReason(e.target.value);
                if (fieldProblem?.field === "reason") setFieldProblem(null);
              }}
              aria-invalid={fieldProblem?.field === "reason" || undefined}
              aria-describedby={`${ids.reason}-hint`}
            />
            <p id={`${ids.reason}-hint`} className={fieldProblem?.field === "reason" ? "text-xs text-danger" : "text-xs text-muted"}>
              {fieldProblem?.field === "reason" ? fieldProblem.message : tu("reasonHint")}
            </p>
          </div>
          <Callout variant="warning">{t("freezeWarning")}</Callout>
          {error ? <Callout variant="danger">{error}</Callout> : null}
        </div>
        <DialogFooter>
          <Button variant="secondary" onClick={onClose}>
            {tc("cancel")}
          </Button>
          <Button onClick={() => void save()} loading={pending} disabled={!codeOk || !yearsOk || !nameOk || !reasonOk}>
            <Lock aria-hidden="true" />
            {t("freeze")}
          </Button>
        </DialogFooter>
      </DialogContent>
    </Dialog>
  );
}
