"use client";

import { useQuery, useQueryClient } from "@tanstack/react-query";
import { Pencil, Plus, Trash2 } from "lucide-react";
import { useTranslations } from "next-intl";
import { useId, useState } from "react";
import { ConfirmDialog } from "@/components/ui/alert-dialog";
import { Badge } from "@/components/ui/badge";
import { Button } from "@/components/ui/button";
import { Callout } from "@/components/ui/callout";
import { Card, CardContent, CardDescription, CardHeader, CardTitle } from "@/components/ui/card";
import { DataTable, type Column } from "@/components/ui/data-table";
import { Dialog, DialogContent, DialogFooter } from "@/components/ui/dialog";
import { Input, Textarea } from "@/components/ui/input";
import { Label } from "@/components/ui/label";
import { Select } from "@/components/ui/select";
import { toast } from "@/components/ui/toast";
import { useUnitNames } from "@/features/org/units";
import type { StatsTarget } from "@/lib/api/analytics-types";
import { statsApi } from "@/lib/api/endpoints";
import { useProblemMessage } from "@/lib/use-messages";
import { useStats } from "./context";
import { ScopedUnitPicker } from "./filter-bar";
import { useStatsFormat } from "./format";
import { currentYear } from "./model";

const KEY = ["stats", "targets"] as const;

/**
 * P20 · target tracking: target, actual (computed with the caller's own session), achievement and a
 * linear forecast for the current year. Write access is checked per unit by the server.
 */
export function TargetsPanel({ canManage, compact = false }: { canManage: boolean; compact?: boolean }) {
  const t = useTranslations("stats.targets");
  const fmt = useStatsFormat();
  const problem = useProblemMessage();
  const qc = useQueryClient();
  const { metrics } = useStats();
  const { name } = useUnitNames();
  const [year, setYear] = useState<number | null>(compact ? currentYear() : null);
  const [editing, setEditing] = useState<StatsTarget | "new" | null>(null);
  const [deleting, setDeleting] = useState<StatsTarget | null>(null);
  const yearId = useId();
  const q = useQuery({ queryKey: [...KEY, year], queryFn: () => statsApi.targets(year ?? undefined) });

  const value = (m: string, v: unknown) => fmt.value(v, { code: m, unit: metrics.get(m)?.unit });
  const columns: Column<StatsTarget>[] = [
    {
      id: "metric",
      header: t("metric"),
      sortValue: (r) => metrics.get(r.metric)?.label ?? r.metric,
      cell: (r) => <span className="font-medium">{metrics.get(r.metric)?.label ?? r.metric}</span>,
    },
    { id: "unit", header: t("unit"), cell: (r) => (r.unitId ? name(r.unitId) : t("institution")) },
    { id: "year", header: t("year"), sortValue: (r) => r.year, cell: (r) => r.year },
    { id: "target", header: t("target"), className: "text-end", cell: (r) => value(r.metric, r.target) },
    {
      id: "actual",
      header: t("actual"),
      className: "text-end",
      cell: (r) =>
        r.unavailable ? (
          <span className="text-xs text-muted" title={r.unavailable}>
            {t("unavailable")}
          </span>
        ) : (
          value(r.metric, r.actual)
        ),
    },
    {
      id: "achievement",
      header: t("achievement"),
      className: "text-end",
      sortValue: (r) => (typeof r.achievement === "number" ? r.achievement : null),
      cell: (r) =>
        r.achievement === null || r.achievement === undefined ? (
          "—"
        ) : (
          <Badge variant={Number(r.achievement) >= 1 ? "success" : "neutral"}>{fmt.percent(r.achievement)}</Badge>
        ),
    },
    {
      id: "forecast",
      header: t("forecast"),
      className: "text-end",
      hideBelow: "md",
      cell: (r) => (r.forecast === null || r.forecast === undefined ? "—" : value(r.metric, r.forecast)),
    },
  ];

  return (
    <Card>
      <CardHeader className="sm:flex-row sm:items-start sm:justify-between">
        <div className="flex flex-col gap-1">
          <CardTitle>{t("title")}</CardTitle>
          <CardDescription>{t("description")}</CardDescription>
        </div>
        <div className="flex items-end gap-2">
          {!compact ? (
            <div className="flex flex-col gap-1">
              <Label htmlFor={yearId} className="text-xs">
                {t("yearFilter")}
              </Label>
              <Select
                id={yearId}
                className="h-8 w-32"
                value={year === null ? "all" : String(year)}
                onValueChange={(v) => setYear(v === "all" ? null : Number(v))}
                options={[
                  { value: "all", label: t("allYears") },
                  ...Array.from({ length: 8 }, (_, i) => currentYear() + 2 - i).map((y) => ({ value: String(y), label: String(y) })),
                ]}
              />
            </div>
          ) : null}
          {canManage ? (
            <Button size="sm" onClick={() => setEditing("new")}>
              <Plus aria-hidden="true" />
              {t("add")}
            </Button>
          ) : null}
        </div>
      </CardHeader>
      <CardContent className="flex flex-col gap-3">
        {q.error ? <Callout variant="danger">{problem(q.error)}</Callout> : null}
        <DataTable
          caption={t("title")}
          columns={columns}
          rows={q.data}
          loading={q.isPending}
          getRowId={(r) => r.id}
          empty={<p className="px-4 py-6 text-sm text-muted">{t("empty")}</p>}
          rowActions={
            canManage
              ? (r) => (
                  <div className="flex justify-end gap-1">
                    <Button variant="ghost" size="icon-sm" aria-label={t("edit")} onClick={() => setEditing(r)}>
                      <Pencil aria-hidden="true" />
                    </Button>
                    <Button variant="ghost" size="icon-sm" aria-label={t("delete")} onClick={() => setDeleting(r)}>
                      <Trash2 aria-hidden="true" />
                    </Button>
                  </div>
                )
              : undefined
          }
        />
        <p className="text-xs text-muted">{t("forecastNote")}</p>
      </CardContent>
      {editing ? (
        <TargetDialog
          target={editing === "new" ? null : editing}
          onClose={() => setEditing(null)}
          onSaved={() => void qc.invalidateQueries({ queryKey: KEY })}
        />
      ) : null}
      <ConfirmDialog
        open={deleting !== null}
        onOpenChange={(o) => !o && setDeleting(null)}
        title={t("deleteTitle")}
        description={t("deleteBody")}
        confirmLabel={t("delete")}
        destructive
        onConfirm={async () => {
          await statsApi.deleteTarget(deleting!.id);
          await qc.invalidateQueries({ queryKey: KEY });
          toast.success(t("deleted"));
        }}
      />
    </Card>
  );
}

function TargetDialog({ target, onClose, onSaved }: { target: StatsTarget | null; onClose: () => void; onSaved: () => void }) {
  const t = useTranslations("stats.targets");
  const tc = useTranslations("common");
  const problem = useProblemMessage();
  const { metrics, caps } = useStats();
  const ids = { metric: useId(), unit: useId(), year: useId(), value: useId(), note: useId() };
  const [metric, setMetric] = useState(target?.metric ?? "");
  const [unitId, setUnitId] = useState<string | null>(target?.unitId ?? null);
  const [year, setYear] = useState(String(target?.year ?? currentYear()));
  const [value, setValue] = useState(target ? String(target.target) : "");
  const [note, setNote] = useState(target?.note ?? "");
  const [error, setError] = useState<string | null>(null);
  const [pending, setPending] = useState(false);
  const valid = metric && /^\d{4}$/.test(year) && value.trim() !== "" && Number.isFinite(Number(value));

  const save = async () => {
    setPending(true);
    setError(null);
    try {
      const body = { unitId, metric, year: Number(year), value: Number(value), note: note.trim() || null, version: target?.version };
      if (target) await statsApi.updateTarget(target.id, body);
      else await statsApi.createTarget(body);
      toast.success(t("saved"));
      onSaved();
      onClose();
    } catch (e) {
      setError(problem(e));
    } finally {
      setPending(false);
    }
  };

  return (
    <Dialog open onOpenChange={(o) => !o && onClose()}>
      <DialogContent title={target ? t("editTitle") : t("addTitle")} description={t("dialogDescription")}>
        <div className="flex flex-col gap-4">
          <div className="flex flex-col gap-1.5">
            <Label htmlFor={ids.metric} required>
              {t("metric")}
            </Label>
            <Select
              id={ids.metric}
              value={metric || undefined}
              disabled={!!target}
              onValueChange={setMetric}
              placeholder={t("chooseMetric")}
              options={[...metrics.values()].map((m) => ({ value: m.code, label: m.label }))}
            />
          </div>
          <div className="flex flex-col gap-1.5">
            <Label htmlFor={ids.unit}>{t("unit")}</Label>
            {target ? (
              <p className="text-sm">{target.unitId ? t("unitFixed") : t("institution")}</p>
            ) : (
              <ScopedUnitPicker id={ids.unit} value={unitId} onChange={setUnitId} scope={caps.scopeUnits} placeholder={t("institution")} />
            )}
          </div>
          <div className="grid gap-4 sm:grid-cols-2">
            <div className="flex flex-col gap-1.5">
              <Label htmlFor={ids.year} required>
                {t("year")}
              </Label>
              <Input id={ids.year} inputMode="numeric" maxLength={4} disabled={!!target} value={year} onChange={(e) => setYear(e.target.value.replace(/\D/g, ""))} />
            </div>
            <div className="flex flex-col gap-1.5">
              <Label htmlFor={ids.value} required>
                {t("target")}
              </Label>
              <Input id={ids.value} inputMode="decimal" value={value} onChange={(e) => setValue(e.target.value.replace(",", "."))} />
              <p className="text-xs text-muted">{t("valueHint")}</p>
            </div>
          </div>
          <div className="flex flex-col gap-1.5">
            <Label htmlFor={ids.note}>{t("note")}</Label>
            <Textarea id={ids.note} value={note} maxLength={500} onChange={(e) => setNote(e.target.value)} />
          </div>
          {error ? <Callout variant="danger">{error}</Callout> : null}
        </div>
        <DialogFooter>
          <Button variant="secondary" onClick={onClose}>
            {tc("cancel")}
          </Button>
          <Button onClick={() => void save()} loading={pending} disabled={!valid}>
            {tc("save")}
          </Button>
        </DialogFooter>
      </DialogContent>
    </Dialog>
  );
}
