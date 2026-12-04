import { notFound } from "next/navigation";
import { permanentRedirect } from "@/i18n/navigation";
import type { AppLocale } from "@/i18n/routing";
import { lookupRedirect } from "./api";

/**
 * Public 404 handling (PLAN A16): url_redirect stores locale-less paths, so a missing page first
 * looks up its locale-less path and answers 308 to "/{locale}{to}" when a mapping exists.
 * Must run before any streaming starts so the status code is a real HTTP redirect.
 */
export async function notFoundOrRedirect(locale: AppLocale, localeLessPath: string): Promise<never> {
  const to = await lookupRedirect(normalise(localeLessPath));
  if (to) permanentRedirect({ href: to, locale });
  notFound();
}

/** Strips a trailing slash and decodes percent-escapes so lookups match the stored paths. */
export function normalise(path: string): string {
  let p = path.split("?")[0] ?? "/";
  try {
    p = decodeURIComponent(p);
  } catch {
    // keep the raw path when it is not valid percent-encoding
  }
  if (!p.startsWith("/")) p = `/${p}`;
  return p.length > 1 ? p.replace(/\/+$/, "") : p;
}
