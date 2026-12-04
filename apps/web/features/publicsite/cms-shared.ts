import type { CmsKind, CmsPage } from "@/lib/public/types";

export const CMS_PAGES_KEY = ["admin", "publicsite", "pages"] as const;
export const REDIRECTS_KEY = ["admin", "publicsite", "redirects"] as const;

export const KIND_KEYS: Record<CmsKind, "kindPage" | "kindHomeBlock" | "kindFaq" | "kindAnnouncement"> = {
  PAGE: "kindPage",
  HOME_BLOCK: "kindHomeBlock",
  FAQ: "kindFaq",
  ANNOUNCEMENT: "kindAnnouncement",
};

export type PageState = "draft" | "scheduled" | "live" | "expired";

/** Same rule as the API's LIVE filter: published and inside the optional window. */
export function pageState(page: Pick<CmsPage, "published" | "publishFrom" | "publishTo">, now = Date.now()): PageState {
  if (!page.published) return "draft";
  const from = page.publishFrom ? Date.parse(page.publishFrom) : null;
  const to = page.publishTo ? Date.parse(page.publishTo) : null;
  if (from !== null && from > now) return "scheduled";
  if (to !== null && to <= now) return "expired";
  return "live";
}

/** ISO instant → value for <input type="datetime-local"> in the browser's time zone. */
export function toLocalInput(iso: string | null | undefined): string {
  if (!iso) return "";
  const d = new Date(iso);
  if (Number.isNaN(d.getTime())) return "";
  const pad = (n: number) => String(n).padStart(2, "0");
  return `${d.getFullYear()}-${pad(d.getMonth() + 1)}-${pad(d.getDate())}T${pad(d.getHours())}:${pad(d.getMinutes())}`;
}

/** <input type="datetime-local"> value → ISO instant (null when empty or invalid). */
export function fromLocalInput(value: string): string | null {
  if (!value) return null;
  const d = new Date(value);
  return Number.isNaN(d.getTime()) ? null : d.toISOString();
}

/** Locale-less site path accepted by the redirect table (mirror of CmsService.normalisePath). */
export function isSitePath(value: string): boolean {
  const v = value.trim();
  return v.startsWith("/") && !v.startsWith("//") && !v.includes("://") && !/\s/.test(v) && v.length <= 500;
}
