"use client";

import { useTranslations } from "next-intl";
import { accentPalette } from "@/lib/color";

/**
 * Live preview of the institution colour in both themes: the header bar in the colour as configured, then text,
 * buttons and links in the AA-adjusted accent.
 */
export function AccentPreview({ color }: { color: string }) {
  const t = useTranslations("institutionForm");
  const p = accentPalette(color);
  const themes = [
    { key: "light", label: t("previewLight"), bg: "#ffffff", fg: "#18191c", muted: "#565961", border: "#e2e2df", accent: p.light, accentFg: p.lightFg },
    { key: "dark", label: t("previewDark"), bg: "#17181b", fg: "#ececee", muted: "#a6a9b0", border: "#2a2d33", accent: p.dark, accentFg: p.darkFg },
  ] as const;
  return (
    <figure className="flex flex-col gap-2" aria-label={t("previewTitle")}>
      <figcaption className="text-sm font-medium">{t("previewTitle")}</figcaption>
      <div className="grid gap-3 sm:grid-cols-2" aria-live="polite">
        {themes.map((th) => (
          <div
            key={th.key}
            className="flex flex-col gap-2 overflow-hidden rounded-lg border p-4 pt-0"
            style={{ background: th.bg, color: th.fg, borderColor: th.border }}
          >
            <span
              className="-mx-4 mb-2 flex h-9 items-center px-4 font-serif text-sm font-semibold"
              style={{ background: p.brand, color: p.brandFg }}
            >
              {t("previewBar")}
            </span>
            <span className="text-xs font-semibold tracking-wider uppercase" style={{ color: th.muted }}>
              {th.label}
            </span>
            <span className="h-1 w-10 rounded-full" style={{ background: th.accent }} />
            <p className="font-serif text-lg font-semibold">{t("previewHeading")}</p>
            <p className="text-sm" style={{ color: th.muted }}>
              {t("previewBody")}
            </p>
            <div className="mt-1 flex flex-wrap items-center gap-3">
              <span
                className="inline-flex h-8 items-center rounded-md px-3 text-sm font-medium"
                style={{ background: th.accent, color: th.accentFg }}
              >
                {t("previewButton")}
              </span>
              <span className="text-sm underline underline-offset-4" style={{ color: th.accent }}>
                {t("previewLink")}
              </span>
            </div>
          </div>
        ))}
      </div>
    </figure>
  );
}
