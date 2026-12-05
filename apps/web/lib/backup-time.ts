/**
 * Pure helpers of the backup panel (O4): `<input type="datetime-local">` values in the browser's zone, the
 * point-in-time window of a restore, the download-link countdown and the same-origin check of download links.
 */

const pad = (n: number) => String(n).padStart(2, "0");

/**
 * Local "YYYY-MM-DDTHH:mm:ss" of an instant for a datetime-local input with step=1. `ceil` rounds a fractional
 * second up (a lower bound must not fall before the instant), `floor` rounds down (an upper bound).
 */
export function toLocalInputValue(instant: Date, round: "floor" | "ceil" = "floor"): string {
  const ms = instant.getTime();
  const d = new Date(round === "ceil" ? Math.ceil(ms / 1000) * 1000 : Math.floor(ms / 1000) * 1000);
  return (
    `${d.getFullYear()}-${pad(d.getMonth() + 1)}-${pad(d.getDate())}` +
    `T${pad(d.getHours())}:${pad(d.getMinutes())}:${pad(d.getSeconds())}`
  );
}

const LOCAL_INPUT = /^(\d{4})-(\d{2})-(\d{2})T(\d{2}):(\d{2})(?::(\d{2})(?:\.\d{1,3})?)?$/;

/** datetime-local value (browser's zone) → Date; null when empty or malformed. */
export function parseLocalInputValue(value: string): Date | null {
  const m = LOCAL_INPUT.exec(value.trim());
  if (!m) return null;
  const [, y, mo, d, h, mi, s] = m;
  const date = new Date(Number(y), Number(mo) - 1, Number(d), Number(h), Number(mi), Number(s ?? 0));
  // Reject rolled-over values such as 2026-02-30.
  if (date.getMonth() !== Number(mo) - 1 || date.getDate() !== Number(d)) return null;
  return Number.isNaN(date.getTime()) ? null : date;
}

export interface RestoreWindow {
  /** Lower bound: when the backup finished (or started, from an older API). */
  min: Date | null;
  /** Upper bound: newest archived WAL, or now when it is unknown. */
  max: Date;
  /** True when `max` is the present moment because the newest WAL is unknown. */
  maxIsNow: boolean;
  /** A point-in-time restore is possible (max after min). */
  possible: boolean;
}

function parseInstant(value: string | null | undefined): Date | null {
  if (!value) return null;
  const d = new Date(value);
  return Number.isNaN(d.getTime()) ? null : d;
}

/** The point-in-time window of a restore from one backup; the API re-checks it (target_out_of_range). */
export function restoreWindow(
  completedAt: string | null | undefined,
  createdAt: string | null | undefined,
  walNewest: string | null | undefined,
  now: number,
): RestoreWindow {
  const min = parseInstant(completedAt) ?? parseInstant(createdAt);
  const newest = parseInstant(walNewest);
  const max = newest && newest.getTime() <= now ? newest : new Date(now);
  return { min, max, maxIsNow: newest === null, possible: min === null || max.getTime() > min.getTime() };
}

/** Where a chosen instant lies in the window. */
export function checkTarget(target: Date | null, w: RestoreWindow): "missing" | "before" | "after" | "ok" {
  if (!target) return "missing";
  if (w.min && target.getTime() < w.min.getTime()) return "before";
  if (target.getTime() > w.max.getTime()) return "after";
  return "ok";
}

/** "14:05" (minutes:seconds) until `expiresAt`; "0:00" once passed. */
export function formatCountdown(remainingMs: number): string {
  const total = Math.max(0, Math.floor(remainingMs / 1000));
  return `${Math.floor(total / 60)}:${pad(total % 60)}`;
}

const DOWNLOAD_PATH = /^\/api\/v1\/ops-download\/[A-Za-z0-9._~-]+$/;

/**
 * The anchor target for a backup download link: only a same-origin `/api/v1/ops-download/<token>` path is
 * accepted (absolute URLs must be on `origin`); anything else yields null.
 */
export function opsDownloadHref(url: string | null | undefined, origin: string): string | null {
  if (!url) return null;
  let parsed: URL;
  try {
    parsed = new URL(url, origin);
  } catch {
    return null;
  }
  if (parsed.origin !== origin || parsed.search !== "" || parsed.hash !== "") return null;
  return DOWNLOAD_PATH.test(parsed.pathname) ? parsed.pathname : null;
}
