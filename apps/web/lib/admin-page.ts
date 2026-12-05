import type { Metadata } from "next";
import { getTranslations, setRequestLocale } from "next-intl/server";
import { routing, type AppLocale } from "@/i18n/routing";
import { getPublicConfig } from "@/lib/api/public-config";
import { LOCALE_CODES, type LocaleCode } from "@/lib/api/types";
import { requireAdmin } from "@/lib/auth";
import { hasPermission, type KnownPermission } from "@/lib/permissions";

type TitledNamespace =
  | "institution"
  | "users"
  | "roles"
  | "audit"
  | "org"
  | "people"
  | "reference"
  | "forms"
  | "maw"
  | "publicsite"
  | "cv"
  | "inbox"
  | "stats.admin"
  | "supportDesk"
  | "campaigns"
  | "backups"
  | "system.overview"
  | "system.services"
  | "system.maintenance"
  | "system.diagnostics"
  | "system.jobs"
  | "system.job"
  | "system.approvals"
  | "system.updates"
  | "system.config"
  | "system.certificates"
  | "system.secrets"
  | "system.hardening"
  | "system.fleet"
  | "system.migration"
  | "system.import";

/** Common prologue of admin pages: locale, session + MFA guard, permission check. */
export async function adminPage(params: Promise<{ locale: AppLocale }>, permission: KnownPermission) {
  const { locale } = await params;
  setRequestLocale(locale);
  const me = await requireAdmin(locale);
  return { locale, me, allowed: hasPermission(me, permission) };
}

export function adminMetadata(namespace: TitledNamespace) {
  return async ({ params }: { params: Promise<{ locale: AppLocale }> }): Promise<Metadata> => {
    const { locale } = await params;
    const t = await getTranslations({ locale, namespace });
    return { title: t("title") };
  };
}

/** Content languages the institution requires (institution settings), in canonical order. */
export async function requiredContentLocales(): Promise<LocaleCode[]> {
  const config = await getPublicConfig();
  const configured: readonly string[] = config?.institution?.requiredLocales ?? [routing.defaultLocale];
  return LOCALE_CODES.filter((l) => configured.includes(l));
}

/** Region profile of the institution (TR / AZ), used for catalogue defaults. */
export async function institutionRegion(): Promise<"TR" | "AZ"> {
  const config = await getPublicConfig();
  return config?.institution?.regionProfile ?? "TR";
}
