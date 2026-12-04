import type { ReactNode } from "react";
import { fieldBase } from "@/components/ui/input";
import type { UnitRow } from "@/lib/public/types";
import { cn } from "@/lib/utils";

/** Native controls for GET filter forms (no client JavaScript; state lives in the URL). */
export function FilterField({ id, label, children, className }: { id: string; label: string; children: ReactNode; className?: string }) {
  return (
    <div className={cn("flex flex-col gap-1.5", className)}>
      <label htmlFor={id} className="text-sm font-medium">
        {label}
      </label>
      {children}
    </div>
  );
}

export const nativeSelect = cn(fieldBase, "h-10 appearance-auto px-3");
export const nativeInput = cn(fieldBase, "h-10 px-3");

/** Units in tree order with depth, for indented <option>s. */
export function unitOptions(units: UnitRow[]): { slug: string; label: string; depth: number }[] {
  const children = new Map<string | null, UnitRow[]>();
  const slugs = new Set(units.map((u) => u.slug));
  for (const u of units) {
    const parent = u.parentSlug && slugs.has(u.parentSlug) ? u.parentSlug : null;
    children.set(parent, [...(children.get(parent) ?? []), u]);
  }
  const out: { slug: string; label: string; depth: number }[] = [];
  const walk = (parent: string | null, depth: number) => {
    for (const u of children.get(parent) ?? []) {
      out.push({ slug: u.slug, label: u.name ?? u.slug, depth });
      walk(u.slug, depth + 1);
    }
  };
  walk(null, 0);
  return out;
}

export function UnitSelect({ id, units, value, allLabel }: { id: string; units: UnitRow[]; value?: string; allLabel: string }) {
  return (
    <select id={id} name="unit" defaultValue={value ?? ""} className={nativeSelect}>
      <option value="">{allLabel}</option>
      {unitOptions(units).map((u) => (
        <option key={u.slug} value={u.slug}>
          {`${"  ".repeat(u.depth)}${u.label}`}
        </option>
      ))}
    </select>
  );
}
