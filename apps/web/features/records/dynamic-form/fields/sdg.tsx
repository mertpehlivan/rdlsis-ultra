"use client";

import { Check } from "lucide-react";
import { useTranslations } from "next-intl";
import { useId } from "react";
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

/**
 * Official UN goal icon: public/sdg/<set>/SDG-<n>.svg. The set ("tr" | "en") comes from the message catalogue
 * (sdg.iconSet), so a locale without its own icons (az) names the set it uses.
 */
export function sdgIconSrc(goal: number, iconSet: string): string {
  return `/sdg/${encodeURIComponent(iconSet)}/SDG-${goal}.svg`;
}

/** UN Sustainable Development Goals 1–17 as the official goal icons; names in tr / en / az for assistive tech. */
export function SdgField({ value, onChange, disabled, label, control }: FieldProps) {
  const t = useTranslations("sdg");
  const iconSet = t("iconSet");
  const id = useId();
  const selected = new Set((Array.isArray(value) ? value : []).map(Number));
  const toggle = (n: number, on: boolean) => {
    const next = new Set(selected);
    if (on) next.add(n);
    else next.delete(n);
    onChange([...next].sort((a, b) => a - b));
  };
  return (
    <ul
      className="grid grid-cols-3 gap-2 sm:grid-cols-5 md:grid-cols-6 xl:grid-cols-9"
      aria-label={label}
      aria-describedby={control["aria-describedby"]}
    >
      {SDG_GOALS.map((n) => {
        const checked = selected.has(n);
        const name = t(sdgKey(n));
        return (
          <li key={n}>
            <label
              htmlFor={`${id}-${n}`}
              title={`${n}. ${name}`}
              className={cn(
                "relative block aspect-square overflow-hidden rounded-md ring-offset-2 ring-offset-surface transition",
                disabled ? "cursor-not-allowed opacity-50" : "cursor-pointer",
                checked ? "ring-[3px] ring-accent" : "ring-1 ring-border hover:ring-2 hover:ring-accent/50",
                "has-[:focus-visible]:outline-2 has-[:focus-visible]:outline-offset-4 has-[:focus-visible]:outline-accent",
              )}
            >
              <input
                id={`${id}-${n}`}
                type="checkbox"
                className="sr-only"
                checked={checked}
                disabled={disabled}
                onChange={(e) => toggle(n, e.target.checked)}
              />
              {/* eslint-disable-next-line @next/next/no-img-element -- static SVG icon from /public */}
              <img src={sdgIconSrc(n, iconSet)} alt="" className="size-full object-cover" draggable={false} />
              <span className="sr-only">{`${n}. ${name}`}</span>
              {checked ? (
                <span
                  aria-hidden="true"
                  className="absolute end-1 top-1 flex size-5 items-center justify-center rounded-full bg-accent text-accent-fg shadow"
                >
                  <Check className="size-3.5" strokeWidth={3} />
                </span>
              ) : null}
            </label>
          </li>
        );
      })}
    </ul>
  );
}
