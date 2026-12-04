import { isAppLocale } from "@/i18n/routing";

export const PATHNAME_HEADER = "x-ultra-pathname";

/** Open-redirect-safe returnTo validation lives in lib/safe-url.ts (unit tested). */
export { safeReturnTo } from "./safe-url";

/** Removes the leading "/{locale}" segment from a full request path. */
export function stripLocale(path: string): string {
  const [, first, ...rest] = path.split("/");
  if (isAppLocale(first)) {
    return "/" + rest.join("/");
  }
  return path;
}
