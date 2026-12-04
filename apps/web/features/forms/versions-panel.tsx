"use client";

import { useQuery, useQueryClient } from "@tanstack/react-query";
import { GitCompare, History, RotateCcw } from "lucide-react";
import { useLocale, useTranslations } from "next-intl";
import { useId, useMemo, useState } from "react";
import { ConfirmDialog } from "@/components/ui/alert-dialog";
import { Badge } from "@/components/ui/badge";
import { Button } from "@/components/ui/button";
import { Callout } from "@/components/ui/callout";
import { EmptyState } from "@/components/ui/empty-state";
import { Label } from "@/components/ui/label";
import { Select } from "@/components/ui/select";
import { Skeleton } from "@/components/ui/skeleton";
import { Switch } from "@/components/ui/switch";
import { toast } from "@/components/ui/toast";
import { formsAdminApi } from "@/lib/api/endpoints";
import type { DefinitionStatus, FieldDef, FormDefinition } from "@/lib/api/types";
import { resolveText } from "@/lib/localized";
import { useInstant } from "@/lib/use-format";
import { useProblemMessage } from "@/lib/use-messages";
import { cn } from "@/lib/utils";
import { draftKey, versionsKey } from "./builder/form-builder";
import { diffSchemas, type DiffKind } from "./builder/schema-utils";
import { useFieldTypeLabel } from "./labels";

const STATUS_VARIANT: Record<DefinitionStatus, "accent" | "success" | "neutral"> = {
  DRAFT: "accent",
  PUBLISHED: "success",
  RETIRED: "neutral",
};

const KIND_CLASS: Record<DiffKind, string> = {
  added: "border-success/40 bg-success-soft",
  removed: "border-danger/40 bg-danger-soft",
  changed: "border-warning/40 bg-warning-soft",
  same: "border-border",
};

export function VersionsPanel({ code, onRestored }: { code: string; onRestored: () => void }) {
  const t = useTranslations("formBuilder");
  const ts = useTranslations("formBuilder.status");
  const instant = useInstant();
  const problem = useProblemMessage();
  const queryClient = useQueryClient();
  const leftId = useId();
  const rightId = useId();
  const versions = useQuery({ queryKey: versionsKey(code), queryFn: () => formsAdminApi.versions(code) });
  const list = useMemo(() => versions.data ?? [], [versions.data]);
  const [left, setLeft] = useState<string | null>(null);
  const [right, setRight] = useState<string | null>(null);
  const [restoring, setRestoring] = useState<FormDefinition | null>(null);

  const byVersion = (v: string | null) => list.find((d) => String(d.schemaVersion) === v) ?? null;
  const leftDef = byVersion(left ?? (list[1] ? String(list[1].schemaVersion) : null));
  const rightDef = byVersion(right ?? (list[0] ? String(list[0].schemaVersion) : null));

  if (versions.isPending) {
    return (
      <div className="flex flex-col gap-2" aria-busy="true">
        <Skeleton className="h-14" />
        <Skeleton className="h-14" />
        <Skeleton className="h-64" />
      </div>
    );
  }
  if (versions.isError) return <Callout variant="danger">{problem(versions.error)}</Callout>;
  if (list.length === 0) {
    return (
      <div className="rounded-lg border border-border bg-surface">
        <EmptyState icon={History} title={t("noVersions")} />
      </div>
    );
  }

  const options = list.map((d) => ({ value: String(d.schemaVersion), label: `v${d.schemaVersion} · ${ts(d.status)}` }));

  return (
    <div className="flex flex-col gap-6">
      <ol className="flex flex-col divide-y divide-border overflow-hidden rounded-lg border border-border bg-surface shadow-card">
        {list.map((d) => (
          <li key={d.id} className="flex flex-col gap-2 px-4 py-3 sm:flex-row sm:items-center sm:justify-between">
            <div className="flex min-w-0 flex-col gap-1">
              <div className="flex flex-wrap items-center gap-2">
                <span className="font-medium tabular-nums">{t("versionN", { version: d.schemaVersion })}</span>
                <Badge variant={STATUS_VARIANT[d.status]}>{ts(d.status)}</Badge>
                <span className="text-xs text-muted">{t("fieldCount", { count: d.schema.fields.length })}</span>
              </div>
              <p className="text-sm text-muted">
                {d.changeNote || t("noChangeNote")}
                {d.publishedAt ? ` · ${instant(d.publishedAt)}` : ""}
              </p>
            </div>
            {d.status !== "DRAFT" ? (
              <Button variant="secondary" size="sm" onClick={() => setRestoring(d)}>
                <RotateCcw aria-hidden="true" />
                {t("restoreAsDraft")}
              </Button>
            ) : null}
          </li>
        ))}
      </ol>

      <section className="flex flex-col gap-4" aria-labelledby={`${leftId}-title`}>
        <h2 id={`${leftId}-title`} className="flex items-center gap-2 font-serif text-lg font-semibold">
          <GitCompare className="size-4 text-muted" aria-hidden="true" />
          {t("compareTitle")}
        </h2>
        <div className="grid gap-3 sm:grid-cols-2">
          <div className="flex flex-col gap-1.5">
            <Label htmlFor={leftId}>{t("compareLeft")}</Label>
            <Select<string> id={leftId} value={leftDef ? String(leftDef.schemaVersion) : undefined} onValueChange={setLeft} options={options} />
          </div>
          <div className="flex flex-col gap-1.5">
            <Label htmlFor={rightId}>{t("compareRight")}</Label>
            <Select<string> id={rightId} value={rightDef ? String(rightDef.schemaVersion) : undefined} onValueChange={setRight} options={options} />
          </div>
        </div>
        {leftDef && rightDef ? <SchemaDiff left={leftDef} right={rightDef} /> : <p className="text-sm text-muted">{t("compareNeedsTwo")}</p>}
      </section>

      <ConfirmDialog
        open={!!restoring}
        onOpenChange={(o) => !o && setRestoring(null)}
        title={t("restoreTitle")}
        description={restoring ? t("restoreDescription", { version: restoring.schemaVersion }) : ""}
        confirmLabel={t("restoreAsDraft")}
        onConfirm={async () => {
          if (!restoring) return;
          await formsAdminApi.rollback(code, restoring.schemaVersion);
          toast.success(t("restored", { version: restoring.schemaVersion }));
          await queryClient.invalidateQueries({ queryKey: versionsKey(code) });
          await queryClient.invalidateQueries({ queryKey: draftKey(code) });
          onRestored();
        }}
      />
    </div>
  );
}

function FieldSummary({ field, changes }: { field: FieldDef; changes: string[] }) {
  const t = useTranslations("formBuilder");
  const locale = useLocale();
  const typeLabel = useFieldTypeLabel();
  const mark = (m: string) => (changes.includes(m) ? "font-semibold text-fg" : "");
  return (
    <div className="flex min-w-0 flex-col gap-0.5 text-sm">
      <span className={cn("font-medium", mark("label"))}>{resolveText(field.label, locale) || field.key}</span>
      <span className="text-xs text-muted">
        <code className="font-mono">{field.key}</code>
        {" · "}
        <span className={mark("type")}>{typeLabel(field.type)}</span>
        {field.list ? (
          <>
            {" · "}
            <code className={cn("font-mono", mark("list"))}>{field.list}</code>
          </>
        ) : null}
        {field.required ? (
          <>
            {" · "}
            <span className={mark("required")}>{t("badgeRequired")}</span>
          </>
        ) : null}
        {field.hidden ? (
          <>
            {" · "}
            <span className={mark("hidden")}>{t("badgeHidden")}</span>
          </>
        ) : null}
      </span>
      {changes.length > 0 ? <span className="text-xs text-muted">{t("changedMembers", { members: changes.join(", ") })}</span> : null}
    </div>
  );
}

/** Side-by-side comparison of two versions by field key. */
function SchemaDiff({ left, right }: { left: FormDefinition; right: FormDefinition }) {
  const t = useTranslations("formBuilder");
  const tk = useTranslations("formBuilder.diff");
  const all = diffSchemas(left.schema, right.schema);
  const toggleId = useId();
  const [showSame, setShowSame] = useState(false);
  const rows = showSame ? all : all.filter((r) => r.kind !== "same");
  const counts = all.reduce<Record<DiffKind, number>>(
    (acc, r) => ({ ...acc, [r.kind]: acc[r.kind] + 1 }),
    { added: 0, removed: 0, changed: 0, same: 0 },
  );
  return (
    <div className="flex flex-col gap-3">
      <p className="flex flex-wrap gap-2 text-sm" aria-live="polite">
        <Badge variant="success">{tk("added", { count: counts.added })}</Badge>
        <Badge variant="danger">{tk("removed", { count: counts.removed })}</Badge>
        <Badge variant="warning">{tk("changed", { count: counts.changed })}</Badge>
        <Badge variant="outline">{tk("same", { count: counts.same })}</Badge>
      </p>
      <div className="flex items-center gap-2">
        <Switch id={toggleId} checked={showSame} onCheckedChange={setShowSame} />
        <Label htmlFor={toggleId}>{t("showUnchanged")}</Label>
      </div>
      <div className="overflow-x-auto rounded-lg border border-border bg-surface">
        <table className="w-full min-w-[40rem] border-collapse text-sm">
          <caption className="sr-only">{t("compareCaption", { left: left.schemaVersion, right: right.schemaVersion })}</caption>
          <thead className="bg-surface-2">
            <tr>
              <th scope="col" className="w-1/2 px-3 py-2 text-start text-xs font-semibold text-muted uppercase">
                {t("versionN", { version: left.schemaVersion })}
              </th>
              <th scope="col" className="w-1/2 px-3 py-2 text-start text-xs font-semibold text-muted uppercase">
                {t("versionN", { version: right.schemaVersion })}
              </th>
            </tr>
          </thead>
          <tbody>
            {rows.length === 0 ? (
              <tr>
                <td colSpan={2} className="px-3 py-4 text-center text-sm text-muted">
                  {t("noDifferences")}
                </td>
              </tr>
            ) : null}
            {rows.map((r) => (
              <tr key={r.key} className="border-t border-border align-top">
                <td className={cn("border-e px-3 py-2", r.kind === "removed" || r.kind === "changed" ? KIND_CLASS[r.kind] : "")}>
                  {r.left ? <FieldSummary field={r.left} changes={r.kind === "changed" ? r.changes : []} /> : <span className="text-xs text-muted">{tk("absent")}</span>}
                </td>
                <td className={cn("px-3 py-2", r.kind === "added" || r.kind === "changed" ? KIND_CLASS[r.kind] : "")}>
                  {r.right ? <FieldSummary field={r.right} changes={r.kind === "changed" ? r.changes : []} /> : <span className="text-xs text-muted">{tk("absent")}</span>}
                </td>
              </tr>
            ))}
          </tbody>
        </table>
      </div>
    </div>
  );
}
