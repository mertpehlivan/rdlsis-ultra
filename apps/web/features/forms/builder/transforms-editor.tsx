"use client";

import { Plus, Trash2 } from "lucide-react";
import { useTranslations } from "next-intl";
import { useState } from "react";
import { Button } from "@/components/ui/button";
import { FormField } from "@/components/ui/form-field";
import { Input, Textarea } from "@/components/ui/input";
import { Select } from "@/components/ui/select";
import type { TransformOp, TransformOpName } from "@/lib/api/types";

const OPS: TransformOpName[] = ["rename", "map", "default", "drop"];

function mappingToText(m: Record<string, unknown> | null | undefined): string {
  return Object.entries(m ?? {})
    .map(([k, v]) => `${k}=${String(v)}`)
    .join("\n");
}

function textToMapping(text: string): Record<string, string> {
  const out: Record<string, string> = {};
  for (const line of text.split("\n")) {
    const i = line.indexOf("=");
    if (i > 0) out[line.slice(0, i).trim()] = line.slice(i + 1).trim();
  }
  return out;
}

function parseValue(text: string): unknown {
  try {
    return JSON.parse(text);
  } catch {
    return text;
  }
}

/**
 * Data migration rules applied when the draft is published: rename a key, map old codes to
 * new ones, fill a default, or drop a field. Incompatible changes without a rule block publishing.
 */
export function TransformsEditor({
  ops,
  onChange,
  publishedKeys,
  draftKeys,
}: {
  ops: TransformOp[];
  onChange: (ops: TransformOp[]) => void;
  publishedKeys: string[];
  draftKeys: string[];
}) {
  const t = useTranslations("formBuilder");
  const [adding, setAdding] = useState<TransformOpName>("rename");
  const update = (i: number, patch: Partial<TransformOp>) => onChange(ops.map((o, j) => (j === i ? { ...o, ...patch } : o)));
  const allKeys = [...new Set([...publishedKeys, ...draftKeys])];
  const keyOptions = (keys: string[]) => keys.map((k) => ({ value: k, label: k }));

  return (
    <div className="flex flex-col gap-4">
      <p className="text-sm text-muted">{t("transformsIntro")}</p>
      {ops.length === 0 ? (
        <p className="rounded-md border border-dashed border-border px-3 py-4 text-center text-sm text-muted">{t("noTransforms")}</p>
      ) : (
        <ol className="flex flex-col gap-3">
          {ops.map((o, i) => (
            <li key={i} className="flex flex-col gap-3 rounded-md border border-border p-3">
              <div className="flex items-center justify-between">
                <span className="text-sm font-semibold">{t(`op.${o.op}`)}</span>
                <Button variant="ghost" size="icon-sm" aria-label={t("removeTransform", { position: i + 1 })} onClick={() => onChange(ops.filter((_, j) => j !== i))}>
                  <Trash2 aria-hidden="true" />
                </Button>
              </div>
              {o.op === "rename" ? (
                <div className="grid gap-3 sm:grid-cols-2">
                  <FormField label={t("opFrom")}>
                    {(p) => <Select<string> {...p} value={o.from ?? undefined} onValueChange={(v) => update(i, { from: v })} options={keyOptions(publishedKeys)} />}
                  </FormField>
                  <FormField label={t("opTo")}>
                    {(p) => <Select<string> {...p} value={o.to ?? undefined} onValueChange={(v) => update(i, { to: v })} options={keyOptions(draftKeys)} />}
                  </FormField>
                </div>
              ) : (
                <FormField label={t("opField")}>
                  {(p) => <Select<string> {...p} value={o.field ?? undefined} onValueChange={(v) => update(i, { field: v })} options={keyOptions(allKeys)} />}
                </FormField>
              )}
              {o.op === "map" ? (
                <FormField label={t("opMapping")} hint={t("opMappingHint")}>
                  {(p) => (
                    <Textarea
                      {...p}
                      rows={3}
                      className="font-mono text-xs"
                      defaultValue={mappingToText(o.mapping)}
                      onChange={(e) => update(i, { mapping: textToMapping(e.target.value) })}
                    />
                  )}
                </FormField>
              ) : null}
              {o.op === "default" ? (
                <FormField label={t("opValue")} hint={t("opValueHint")}>
                  {(p) => (
                    <Input
                      {...p}
                      className="font-mono"
                      defaultValue={o.value === undefined ? "" : typeof o.value === "string" ? o.value : JSON.stringify(o.value)}
                      onChange={(e) => update(i, { value: parseValue(e.target.value) })}
                    />
                  )}
                </FormField>
              ) : null}
            </li>
          ))}
        </ol>
      )}
      <div className="flex flex-col gap-2 sm:flex-row sm:items-end">
        <FormField label={t("newTransform")}>
          {(p) => (
            <Select<TransformOpName>
              {...p}
              value={adding}
              onValueChange={setAdding}
              className="sm:w-56"
              options={OPS.map((op) => ({ value: op, label: t(`op.${op}`) }))}
            />
          )}
        </FormField>
        <Button variant="secondary" onClick={() => onChange([...ops, adding === "map" ? { op: adding, mapping: {} } : { op: adding }])}>
          <Plus aria-hidden="true" />
          {t("addTransform")}
        </Button>
      </div>
    </div>
  );
}
