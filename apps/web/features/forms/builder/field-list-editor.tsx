"use client";

import { ArrowDown, ArrowUp, EyeOff, GitBranch, GripVertical, Lock, Pencil, Plus, Trash2 } from "lucide-react";
import { useLocale, useTranslations } from "next-intl";
import { useState, type DragEvent } from "react";
import { ConfirmDialog } from "@/components/ui/alert-dialog";
import { Badge } from "@/components/ui/badge";
import { Button } from "@/components/ui/button";
import type { FieldDef, LocaleCode } from "@/lib/api/types";
import { resolveText } from "@/lib/localized";
import { cn } from "@/lib/utils";
import { useFieldTypeLabel } from "../labels";
import { FieldEditorDialog } from "./field-editor";
import { move, newField, uniqueKey } from "./schema-utils";

export interface FieldListEditorProps {
  fields: FieldDef[];
  onChange: (fields: FieldDef[]) => void;
  requiredLocales: readonly LocaleCode[];
  /** Problems by field path, shown on the matching row. */
  problems?: Record<string, string[]>;
  pathPrefix?: string;
}

/**
 * Ordered field list with drag-and-drop and arrow-button reordering (keyboard accessible).
 * Core fields carry a lock: they can be relabelled, reordered or hidden, never removed or retyped.
 */
export function FieldListEditor({ fields, onChange, requiredLocales, problems = {}, pathPrefix = "" }: FieldListEditorProps) {
  const t = useTranslations("formBuilder");
  const locale = useLocale();
  const typeLabel = useFieldTypeLabel();
  const [editing, setEditing] = useState<number | "new" | null>(null);
  const [removing, setRemoving] = useState<number | null>(null);
  const [dragFrom, setDragFrom] = useState<number | null>(null);
  const [dragOver, setDragOver] = useState<number | null>(null);
  const [announcement, setAnnouncement] = useState("");

  const label = (f: FieldDef) => resolveText(f.label, locale) || f.key;
  const reorder = (from: number, to: number) => {
    if (to < 0 || to >= fields.length) return;
    onChange(move(fields, from, to));
    setAnnouncement(t("movedTo", { name: label(fields[from]), position: to + 1 }));
  };

  const onDrop = (e: DragEvent, to: number) => {
    e.preventDefault();
    if (dragFrom !== null) reorder(dragFrom, to);
    setDragFrom(null);
    setDragOver(null);
  };

  const keys = fields.map((f) => f.key);

  return (
    <div className="flex flex-col gap-3">
      <p className="sr-only" aria-live="polite">
        {announcement}
      </p>
      {fields.length === 0 ? (
        <p className="rounded-md border border-dashed border-border px-3 py-6 text-center text-sm text-muted">{t("noFields")}</p>
      ) : (
        <ol className="flex flex-col gap-1.5">
          {fields.map((f, i) => {
            const rowProblems = problems[pathPrefix + f.key] ?? [];
            return (
              <li
                key={f.key}
                draggable
                onDragStart={(e) => {
                  setDragFrom(i);
                  e.dataTransfer.effectAllowed = "move";
                }}
                onDragOver={(e) => {
                  e.preventDefault();
                  setDragOver(i);
                }}
                onDragLeave={() => setDragOver((o) => (o === i ? null : o))}
                onDrop={(e) => onDrop(e, i)}
                onDragEnd={() => {
                  setDragFrom(null);
                  setDragOver(null);
                }}
                className={cn(
                  "flex items-center gap-2 rounded-md border bg-surface px-2 py-2 transition-colors",
                  dragOver === i && dragFrom !== i ? "border-accent bg-accent-soft" : "border-border",
                  dragFrom === i && "opacity-50",
                  rowProblems.length > 0 && "border-danger/50",
                  f.hidden && "bg-surface-2/60",
                )}
              >
                <GripVertical className="size-4 shrink-0 cursor-grab text-muted" aria-hidden="true" />
                <div className="flex min-w-0 flex-1 flex-col gap-0.5">
                  <div className="flex flex-wrap items-center gap-1.5">
                    {f.core ? (
                      <>
                        <Lock className="size-3.5 text-muted" aria-hidden="true" />
                        <span className="sr-only">{t("coreLocked")}</span>
                      </>
                    ) : null}
                    <span className={cn("truncate text-sm font-medium", f.hidden && "text-muted")}>{label(f)}</span>
                    {f.required ? <Badge variant="accent">{t("badgeRequired")}</Badge> : null}
                    {f.hidden ? (
                      <Badge variant="outline">
                        <EyeOff aria-hidden="true" />
                        {t("badgeHidden")}
                      </Badge>
                    ) : null}
                    {f.fixedValue !== null && f.fixedValue !== undefined ? <Badge variant="warning">{t("fixedBadge")}</Badge> : null}
                    {f.default !== null && f.default !== undefined ? <Badge variant="outline">{t("defaultBadge")}</Badge> : null}
                    {Array.isArray(f.allowedCodes) ? <Badge variant="outline">{t("restrictedBadge")}</Badge> : null}
                    {f.visibleIf || f.requiredIf ? (
                      <Badge variant="outline">
                        <GitBranch aria-hidden="true" />
                        {t("badgeConditional")}
                      </Badge>
                    ) : null}
                  </div>
                  <div className="flex flex-wrap items-center gap-1.5 text-xs text-muted">
                    <code className="font-mono">{f.key}</code>
                    <span aria-hidden="true">{"·"}</span>
                    <span>{typeLabel(f.type)}</span>
                    {f.list ? (
                      <>
                        <span aria-hidden="true">{"·"}</span>
                        <code className="font-mono">{f.list}</code>
                      </>
                    ) : null}
                    {f.core ? (
                      <>
                        <span aria-hidden="true">{"·"}</span>
                        <span>{t("coreBinding", { core: f.core })}</span>
                      </>
                    ) : null}
                  </div>
                  {rowProblems.length > 0 ? <p className="text-xs font-medium text-danger">{rowProblems.join(" · ")}</p> : null}
                </div>
                <div className="flex shrink-0 gap-0.5">
                  <Button variant="ghost" size="icon-sm" disabled={i === 0} aria-label={t("moveUp", { name: label(f) })} onClick={() => reorder(i, i - 1)}>
                    <ArrowUp aria-hidden="true" />
                  </Button>
                  <Button
                    variant="ghost"
                    size="icon-sm"
                    disabled={i === fields.length - 1}
                    aria-label={t("moveDown", { name: label(f) })}
                    onClick={() => reorder(i, i + 1)}
                  >
                    <ArrowDown aria-hidden="true" />
                  </Button>
                  <Button variant="ghost" size="icon-sm" aria-label={t("editField", { name: label(f) })} onClick={() => setEditing(i)}>
                    <Pencil aria-hidden="true" />
                  </Button>
                  <Button
                    variant="ghost"
                    size="icon-sm"
                    disabled={!!f.core}
                    aria-label={f.core ? t("coreCannotRemove") : t("removeField", { name: label(f) })}
                    onClick={() => setRemoving(i)}
                  >
                    <Trash2 aria-hidden="true" />
                  </Button>
                </div>
              </li>
            );
          })}
        </ol>
      )}
      <Button variant="secondary" size="sm" className="self-start" onClick={() => setEditing("new")}>
        <Plus aria-hidden="true" />
        {t("addField")}
      </Button>

      <FieldEditorDialog
        open={editing !== null}
        field={editing === "new" ? newField(uniqueKey("field", keys)) : editing !== null ? fields[editing] : null}
        isNew={editing === "new"}
        siblings={fields.filter((_, i) => i !== editing)}
        requiredLocales={requiredLocales}
        onClose={() => setEditing(null)}
        onSave={(f) => {
          if (editing === "new") onChange([...fields, f]);
          else if (editing !== null) onChange(fields.map((x, i) => (i === editing ? f : x)));
          setEditing(null);
        }}
      />
      <ConfirmDialog
        open={removing !== null}
        onOpenChange={(o) => !o && setRemoving(null)}
        title={t("removeFieldTitle")}
        description={removing !== null && fields[removing] ? t("removeFieldDescription", { name: label(fields[removing]) }) : ""}
        confirmLabel={t("removeFieldConfirm")}
        destructive
        onConfirm={async () => {
          if (removing === null) return;
          onChange(fields.filter((_, i) => i !== removing));
        }}
      />
    </div>
  );
}
