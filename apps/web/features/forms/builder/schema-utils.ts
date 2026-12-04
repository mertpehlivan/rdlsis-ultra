import type { FieldDef, FieldType, FormSchema, LocalizedText } from "@/lib/api/types";

export const EMPTY_TEXT: LocalizedText = { tr: null, en: null, az: null };

export function newField(key: string, type: FieldType = "text"): FieldDef {
  return {
    key,
    type,
    label: { ...EMPTY_TEXT },
    help: null,
    required: false,
    requiredIf: null,
    visibleIf: null,
    core: null,
    list: null,
    multiple: false,
    precision: null,
    allowOngoing: false,
    min: null,
    max: null,
    maxLength: null,
    pattern: null,
    hidden: false,
    fields: [],
  };
}

/** Normalises a field as stored (nulls for absent members) so diffs and saves are stable. */
export function normalizeField(f: Partial<FieldDef> & { key: string; type: FieldType }): FieldDef {
  return { ...newField(f.key, f.type), ...f, fields: (f.fields ?? []).map((x) => normalizeField(x)) };
}

export function normalizeSchema(s: FormSchema | null | undefined): FormSchema {
  return {
    fields: (s?.fields ?? []).map((f) => normalizeField(f)),
    sections: (s?.sections ?? []).map((x) => ({ key: x.key, label: x.label ?? { ...EMPTY_TEXT }, fields: [...(x.fields ?? [])] })),
  };
}

export function move<T>(list: readonly T[], from: number, to: number): T[] {
  if (to < 0 || to >= list.length || from === to) return [...list];
  const next = [...list];
  const [item] = next.splice(from, 1);
  next.splice(to, 0, item);
  return next;
}

/** A key that does not collide with the given ones: field_1, field_2 … */
export function uniqueKey(base: string, taken: readonly string[]): string {
  let i = 1;
  while (taken.includes(`${base}_${i}`)) i++;
  return `${base}_${i}`;
}

export const KEY_PATTERN = /^[a-z][a-z0-9_]{0,62}$/;

/* ---------------------------------------------------------------- version diff */

export type DiffKind = "added" | "removed" | "changed" | "same";

export interface FieldDiff {
  key: string;
  kind: DiffKind;
  left: FieldDef | null;
  right: FieldDef | null;
  /** Names of the changed members (type, label, required …). */
  changes: string[];
}

const MEMBERS: (keyof FieldDef)[] = [
  "type",
  "label",
  "help",
  "required",
  "requiredIf",
  "visibleIf",
  "core",
  "list",
  "multiple",
  "precision",
  "allowOngoing",
  "min",
  "max",
  "maxLength",
  "pattern",
  "hidden",
  "fields",
];

const same = (a: unknown, b: unknown) => JSON.stringify(a ?? null) === JSON.stringify(b ?? null);

export function diffSchemas(left: FormSchema, right: FormSchema): FieldDiff[] {
  const l = new Map(left.fields.map((f) => [f.key, normalizeField(f)]));
  const r = new Map(right.fields.map((f) => [f.key, normalizeField(f)]));
  const keys = [...new Set([...left.fields.map((f) => f.key), ...right.fields.map((f) => f.key)])];
  return keys.map((key) => {
    const a = l.get(key) ?? null;
    const b = r.get(key) ?? null;
    if (!a) return { key, kind: "added", left: null, right: b, changes: [] };
    if (!b) return { key, kind: "removed", left: a, right: null, changes: [] };
    const changes = MEMBERS.filter((m) => !same(a[m], b[m])).map(String);
    return { key, kind: changes.length ? "changed" : "same", left: a, right: b, changes };
  });
}
