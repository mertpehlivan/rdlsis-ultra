import type { LocaleCode, RegionProfile, SettingsData } from "@/lib/api/types";
import { DEFAULT_ACCENT } from "@/lib/color";
import { fromLocalizedValue, toLocalizedValue } from "@/lib/localized";
import type { InstitutionFormValues } from "@/lib/validation";

export const LOCALE_ORDER: readonly LocaleCode[] = ["tr", "en", "az"];

/** Region defaults (PLAN P8: an AZ institution requires az + en, a TR institution tr + en). */
export const REGION_DEFAULTS: Record<
  RegionProfile,
  { countryCode: string; defaultLocale: LocaleCode; requiredLocales: LocaleCode[] }
> = {
  TR: { countryCode: "TR", defaultLocale: "tr", requiredLocales: ["tr", "en"] },
  AZ: { countryCode: "AZ", defaultLocale: "az", requiredLocales: ["az", "en"] },
};

export function emptyInstitution(region: RegionProfile = "TR"): InstitutionFormValues {
  return {
    name: { tr: "", en: "", az: "" },
    shortName: "",
    rorId: "",
    ...REGION_DEFAULTS[region],
    regionProfile: region,
    primaryColor: DEFAULT_ACCENT,
    publicBaseUrl: "",
    contactEmail: "",
    nameVariants: "",
    // M7: profiles of new people are not public until the person opts in (installation default).
    publicProfileDefault: false,
  };
}

export function fallbackChainFor(defaultLocale: LocaleCode): LocaleCode[] {
  return [defaultLocale, ...LOCALE_ORDER.filter((l) => l !== defaultLocale)];
}

export function toSettingsData(v: InstitutionFormValues): SettingsData {
  const blank = (s: string) => (s.trim() ? s.trim() : null);
  return {
    name: fromLocalizedValue(v.name),
    shortName: blank(v.shortName),
    rorId: blank(v.rorId),
    countryCode: v.countryCode.trim().toUpperCase(),
    regionProfile: v.regionProfile,
    defaultLocale: v.defaultLocale,
    requiredLocales: LOCALE_ORDER.filter((l) => v.requiredLocales.includes(l)),
    fallbackChain: fallbackChainFor(v.defaultLocale),
    primaryColor: v.primaryColor.toLowerCase(),
    publicBaseUrl: blank(v.publicBaseUrl),
    contactEmail: blank(v.contactEmail),
    nameVariants: v.nameVariants
      .split("\n")
      .map((s) => s.trim())
      .filter(Boolean),
    publicProfileDefault: v.publicProfileDefault,
  };
}

export function fromSettingsData(s: SettingsData): InstitutionFormValues {
  return {
    name: toLocalizedValue(s.name),
    shortName: s.shortName ?? "",
    rorId: s.rorId ?? "",
    countryCode: s.countryCode,
    regionProfile: s.regionProfile,
    defaultLocale: s.defaultLocale,
    requiredLocales: [...s.requiredLocales],
    primaryColor: s.primaryColor ?? DEFAULT_ACCENT,
    publicBaseUrl: s.publicBaseUrl ?? "",
    contactEmail: s.contactEmail ?? "",
    nameVariants: (s.nameVariants ?? []).join("\n"),
    publicProfileDefault: s.publicProfileDefault ?? false,
  };
}

/** Server field paths of SettingsData → form field names (prefix "institution."). */
export const INSTITUTION_SERVER_FIELDS = {
  name: "institution.name",
  shortName: "institution.shortName",
  rorId: "institution.rorId",
  countryCode: "institution.countryCode",
  regionProfile: "institution.regionProfile",
  defaultLocale: "institution.defaultLocale",
  requiredLocales: "institution.requiredLocales",
  primaryColor: "institution.primaryColor",
  publicBaseUrl: "institution.publicBaseUrl",
  contactEmail: "institution.contactEmail",
} as const;
