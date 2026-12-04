/**
 * Base URL the Next server uses to reach the API directly (server components, proxy.ts redirect
 * lookups): INTERNAL_API_URL, else API_URL (the /api rewrite target, which is the same backend in
 * the compose deployment), else the local default. The browser never uses it.
 */
export const INTERNAL_API_URL = (process.env.INTERNAL_API_URL ?? process.env.API_URL ?? "http://localhost:8080").replace(
  /\/+$/,
  "",
);
