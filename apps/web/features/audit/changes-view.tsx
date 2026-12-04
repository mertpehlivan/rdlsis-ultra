"use client";

import { ShieldOff } from "lucide-react";
import { useTranslations } from "next-intl";
import { cn } from "@/lib/utils";

function isRecord(v: unknown): v is Record<string, unknown> {
  return typeof v === "object" && v !== null && !Array.isArray(v);
}

function show(v: unknown): string {
  if (v === null || v === undefined) return "—";
  if (typeof v === "string") return v;
  if (typeof v === "number" || typeof v === "boolean") return String(v);
  return JSON.stringify(v);
}

interface DiffRow {
  field: string;
  before?: unknown;
  after?: unknown;
  value?: unknown;
  kind: "diff" | "value";
}

/**
 * Normalises the shapes the backend writes into `changes`:
 *  - { field: [before, after] }            (user.update, role.update)
 *  - { before: {...}, after: {...} }       (institution.update)
 *  - { field: value }                      (creations, assignments)
 */
function toRows(changes: Record<string, unknown>): DiffRow[] {
  const { before, after, ...rest } = changes;
  const rows: DiffRow[] = [];
  if (isRecord(before) && isRecord(after)) {
    const keys = [...new Set([...Object.keys(before), ...Object.keys(after)])];
    for (const k of keys) {
      if (show(before[k]) !== show(after[k])) rows.push({ field: k, before: before[k], after: after[k], kind: "diff" });
    }
  } else {
    if (before !== undefined) rows.push({ field: "before", value: before, kind: "value" });
    if (after !== undefined) rows.push({ field: "after", value: after, kind: "value" });
  }
  for (const [k, v] of Object.entries(rest)) {
    if (Array.isArray(v) && v.length === 2) rows.push({ field: k, before: v[0], after: v[1], kind: "diff" });
    else rows.push({ field: k, value: v, kind: "value" });
  }
  return rows;
}

export function ChangesView({
  changes,
  erased,
  reason,
}: {
  changes: Record<string, unknown> | null;
  erased: boolean;
  reason: string | null;
}) {
  const t = useTranslations("audit");
  if (erased) {
    return (
      <p className="flex items-start gap-2 text-sm text-muted">
        <ShieldOff className="mt-0.5 size-4 shrink-0" aria-hidden="true" />
        {t("erasedHint")}
      </p>
    );
  }
  const rows = changes ? toRows(changes) : [];
  return (
    <div className="flex flex-col gap-3">
      {reason ? (
        <p className="text-sm">
          <span className="font-medium">{t("colReason")}</span>
          {": "}
          {reason}
        </p>
      ) : null}
      {rows.length === 0 ? (
        <p className="text-sm text-muted">{t("noChanges")}</p>
      ) : (
        <div className="overflow-x-auto rounded-md border border-border bg-surface">
          <table className="w-full text-sm">
            <thead className="bg-surface-2">
              <tr>
                <th scope="col" className="px-3 py-2 text-start text-xs font-semibold text-muted">
                  {t("field")}
                </th>
                <th scope="col" className="px-3 py-2 text-start text-xs font-semibold text-muted">
                  {t("before")}
                </th>
                <th scope="col" className="px-3 py-2 text-start text-xs font-semibold text-muted">
                  {t("after")}
                </th>
              </tr>
            </thead>
            <tbody>
              {rows.map((r) => (
                <tr key={r.field} className="border-t border-border align-top">
                  <th scope="row" className="px-3 py-2 text-start font-mono text-xs font-medium">
                    {r.field}
                  </th>
                  {r.kind === "diff" ? (
                    <>
                      <td className="px-3 py-2">
                        <code className="rounded bg-danger-soft px-1.5 py-0.5 font-mono text-xs break-all text-fg line-through decoration-danger/60">
                          {show(r.before)}
                        </code>
                      </td>
                      <td className="px-3 py-2">
                        <code className="rounded bg-success-soft px-1.5 py-0.5 font-mono text-xs break-all text-fg">
                          {show(r.after)}
                        </code>
                      </td>
                    </>
                  ) : (
                    <td colSpan={2} className="px-3 py-2">
                      <code className={cn("font-mono text-xs break-all")}>{show(r.value)}</code>
                    </td>
                  )}
                </tr>
              ))}
            </tbody>
          </table>
        </div>
      )}
    </div>
  );
}
