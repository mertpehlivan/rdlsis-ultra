"use client";

import { useEffect } from "react";
import { THEME_INIT_SCRIPT } from "@/lib/theme-script";

/** Set after the first hydration; module scope so it outlives remounts of the root layout. */
let hydrated = false;

/**
 * Pre-paint theme bootstrap (lib/theme-script.ts), allowed by its hash in the strict CSP.
 *
 * It only matters in the server HTML, before the first paint. During hydration React reuses that
 * element. When the root layout is mounted again on the client (e.g. switching the [locale] segment),
 * a client-created <script> would never run and React logs "Encountered a script tag while rendering
 * React component" — so after hydration nothing is rendered; next-themes keeps the class on <html>.
 */
export function ThemeScript() {
  useEffect(() => {
    hydrated = true;
  }, []);
  if (hydrated) return null;
  return <script dangerouslySetInnerHTML={{ __html: THEME_INIT_SCRIPT }} />;
}
