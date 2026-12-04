import type { DownloadedFile } from "@/lib/api/client";

/**
 * Hands a downloaded file to the browser (object URL + temporary anchor). Works under the strict
 * CSP of the panel: no navigation, no inline script, the object URL is revoked shortly after.
 */
export function saveDownloadedFile(file: DownloadedFile, fallbackName: string): void {
  const url = URL.createObjectURL(file.blob);
  const a = document.createElement("a");
  a.href = url;
  a.download = file.filename ?? fallbackName;
  document.body.appendChild(a);
  a.click();
  a.remove();
  setTimeout(() => URL.revokeObjectURL(url), 10_000);
}
