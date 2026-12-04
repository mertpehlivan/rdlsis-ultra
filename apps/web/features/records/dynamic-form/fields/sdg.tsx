"use client";

import { useTranslations } from "next-intl";
import { useId } from "react";
import { Checkbox } from "@/components/ui/checkbox";
import { contrast } from "@/lib/color";
import { cn } from "@/lib/utils";
import type { FieldProps } from "../shared";

export const SDG_GOALS = Array.from({ length: 17 }, (_, i) => i + 1);
export type SdgKey = `g${1 | 2 | 3 | 4 | 5 | 6 | 7 | 8 | 9 | 10 | 11 | 12 | 13 | 14 | 15 | 16 | 17}`;

/** Official UN goal colours, used only as a small marker beside the number. */
const COLOURS = [
  "#E5243B",
  "#DDA63A",
  "#4C9F38",
  "#C5192D",
  "#FF3A21",
  "#26BDE2",
  "#FCC30B",
  "#A21942",
  "#FD6925",
  "#DD1367",
  "#FD9D24",
  "#BF8B2E",
  "#3F7E44",
  "#0A97D9",
  "#56C02B",
  "#00689D",
  "#19486A",
];

export function sdgKey(n: number): SdgKey {
  return `g${n}` as SdgKey;
}

export function SdgMarker({ goal }: { goal: number }) {
  const background = COLOURS[goal - 1] ?? "#19486A";
  // Official goal colours; the number switches to near-black where white would fall below 4.5:1.
  const foreground = contrast(background, "#ffffff") >= 4.5 ? "#ffffff" : "#111214";
  return (
    <span
      aria-hidden="true"
      className="flex size-6 shrink-0 items-center justify-center rounded text-xs font-semibold"
      style={{ backgroundColor: background, color: foreground }}
    >
      {goal}
    </span>
  );
}

/** UN Sustainable Development Goals 1–17 (official names in tr / en / az). */
export function SdgField({ value, onChange, disabled, label, control }: FieldProps) {
  const t = useTranslations("sdg");
  const id = useId();
  const selected = new Set((Array.isArray(value) ? value : []).map(Number));
  const toggle = (n: number, on: boolean) => {
    const next = new Set(selected);
    if (on) next.add(n);
    else next.delete(n);
    onChange([...next].sort((a, b) => a - b));
  };
  return (
    <ul className="grid gap-1.5 sm:grid-cols-2 lg:grid-cols-3" aria-label={label} aria-describedby={control["aria-describedby"]}>
      {SDG_GOALS.map((n) => {
        const checked = selected.has(n);
        return (
          <li key={n}>
            <label
              htmlFor={`${id}-${n}`}
              className={cn(
                "flex cursor-pointer items-center gap-2.5 rounded-md border px-2.5 py-2 text-sm transition-colors",
                checked ? "border-accent/40 bg-accent-soft" : "border-border hover:bg-surface-2",
              )}
            >
              <Checkbox id={`${id}-${n}`} checked={checked} disabled={disabled} onCheckedChange={(c) => toggle(n, c === true)} />
              <SdgMarker goal={n} />
              <span className="leading-tight">{t(sdgKey(n))}</span>
            </label>
          </li>
        );
      })}
    </ul>
  );
}
