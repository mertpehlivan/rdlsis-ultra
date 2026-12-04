import { isApiError } from "@/lib/api/errors";
import type { ErrorMap } from "./rules";

/**
 * Maps a 422 validation_failed problem ({errors: [{path, code}]}) to the renderer's error map.
 * Request-level bean validation paths ("data.title") are reduced to the form path.
 */
export function serverFieldErrors(error: unknown): ErrorMap | null {
  if (!isApiError(error) || error.code !== "validation_failed" || error.errors.length === 0) return null;
  const out: ErrorMap = {};
  for (const e of error.errors) {
    const path = e.field.startsWith("data.") ? e.field.slice(5) : e.field;
    out[path] ??= ["NotBlank", "NotNull", "NotEmpty"].includes(e.code) ? "required" : e.code;
  }
  return out;
}
