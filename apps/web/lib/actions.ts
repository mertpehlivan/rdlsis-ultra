"use server";

import { updateTag } from "next/cache";

/**
 * Drops the cached public configuration (and every page rendered from it) after setup or an
 * institution settings change, so branding and the setup gate update immediately. It only
 * forces a re-read of public data, so it needs no authorisation.
 */
export async function refreshPublicConfig(): Promise<void> {
  updateTag("public-config");
}

/**
 * Drops cached portal reads (CMS pages, redirects, listings) after an editor saves, so the public
 * site shows the change at once instead of after the five-minute revalidation window.
 */
export async function refreshPublicData(): Promise<void> {
  updateTag("public-data");
}
