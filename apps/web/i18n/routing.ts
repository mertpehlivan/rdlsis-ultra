import { defineRouting } from "next-intl/routing";

/** UI locales. Content locales and the required set are institution settings (PLAN §9). */
export const routing = defineRouting({
  locales: ["tr", "en", "az"],
  defaultLocale: "tr",
  localePrefix: "always",
  // hreflang alternates come from page metadata (canonical slugs, x-default = institution default
  // language); next-intl's generic Link header would advertise non-canonical URLs.
  alternateLinks: false,
});

export type AppLocale = (typeof routing.locales)[number];

export function isAppLocale(value: unknown): value is AppLocale {
  return typeof value === "string" && (routing.locales as readonly string[]).includes(value);
}
