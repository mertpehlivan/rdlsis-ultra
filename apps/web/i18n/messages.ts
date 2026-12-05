import type trMessages from "@rdlultra/i18n/messages/tr.json";
import type { AppLocale } from "./routing";

export type Messages = typeof trMessages;
export type Namespace = keyof Messages;

const loaders: Record<AppLocale, () => Promise<Messages>> = {
  tr: () => import("@rdlultra/i18n/messages/tr.json").then((m) => m.default),
  en: () => import("@rdlultra/i18n/messages/en.json").then((m) => m.default),
  az: () => import("@rdlultra/i18n/messages/az.json").then((m) => m.default),
};

export function loadMessages(locale: AppLocale): Promise<Messages> {
  return loaders[locale]();
}

/** Subset of the catalogue shipped to client components (only what a route segment needs). */
export function pickMessages<K extends Namespace>(messages: Messages, namespaces: readonly K[]): Pick<Messages, K> {
  const out = {} as Pick<Messages, K>;
  for (const ns of namespaces) {
    out[ns] = messages[ns];
  }
  return out;
}

/** Namespaces every client island may use (shell, errors, shared components). */
export const BASE_CLIENT_NAMESPACES = [
  "common",
  "locale",
  "theme",
  "nav",
  "problem",
  "validation",
  "ui",
  "pages",
] as const satisfies readonly Namespace[];

/** Namespaces of the researcher CV, the dynamic form renderer and the publication inbox. */
export const RESEARCH_NAMESPACES = [
  "cv",
  "inbox",
  "dynamicForm",
  "sdg",
  "sourceData",
  "cvProfile",
] as const satisfies readonly Namespace[];
