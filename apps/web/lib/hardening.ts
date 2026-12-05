/**
 * Pure helpers of the Hardening and Migration pages (O7): the known check ids and categories (their texts live under
 * system.hardening.*), the display order of checks and categories, the staleness of the host facts collected by
 * `sudo ultra audit`, and the migration package passphrase rules. No runtime imports: the unit tests run this file
 * directly with Node's type stripping.
 */

/** Check ids with panel texts (system.hardening.check.<id>.title / .fix); agent checks first, then API checks. */
export const HARDENING_CHECK_IDS = [
  "secrets_permissions",
  "published_ports",
  "host_ports",
  "socket_proxy_policy",
  "container_hardening",
  "image_pins",
  "tls",
  "hsts",
  "backup_fresh",
  "restore_drill",
  "kek_history",
  "kept_volumes",
  "snapshot_leftovers",
  "clock",
  "disk",
  "agent_version",
  "host_actions",
  "ssh",
  "firewall",
  "admins_without_mfa",
  "mfa_policy",
  "setup_token",
  "four_eyes",
  "offsite_backup",
  "kek_offsite",
  "erasure_ledger",
  "ledger_copies",
] as const;
export type HardeningCheckId = (typeof HARDENING_CHECK_IDS)[number];

/** Categories in their display order when they are equally severe (system.hardening.category.<cat>). */
export const HARDENING_CATEGORIES = [
  "access",
  "keys",
  "backup",
  "tls",
  "network",
  "containers",
  "images",
  "files",
  "host",
  "agent",
  "leftovers",
] as const;
export type HardeningCategory = (typeof HARDENING_CATEGORIES)[number];

/** Checks that need the host facts of `sudo ultra audit` (the agent cannot see them from its container). */
export const HOST_FACT_CHECKS: readonly string[] = ["ssh", "firewall", "host_ports", "clock"];

/** The only check an administrator acknowledges in the panel. */
export const ACKNOWLEDGEABLE_CHECK = "kek_offsite";

/** Host facts older than this are reported as stale (the daily audit cannot refresh them). */
export const HOST_FACTS_MAX_DAYS = 8;

const STATUS_ORDER = ["fail", "warn", "skip", "pass"];

export function isKnownCheck(id: string): id is HardeningCheckId {
  return (HARDENING_CHECK_IDS as readonly string[]).includes(id);
}

export function isKnownCategory(category: string): category is HardeningCategory {
  return (HARDENING_CATEGORIES as readonly string[]).includes(category);
}

/** fail 0, warn 1, skip 2, pass 3, anything else 4. */
export function statusRank(status: string | null | undefined): number {
  const i = STATUS_ORDER.indexOf(status ?? "");
  return i < 0 ? STATUS_ORDER.length : i;
}

interface CheckLike {
  id: string;
  category: string;
  status: string;
}

/** Checks ordered fail → warn → skip → pass, then by their catalogue position (unknown ids last, by id). */
export function sortChecks<T extends CheckLike>(checks: readonly T[]): T[] {
  const pos = (id: string) => {
    const i = (HARDENING_CHECK_IDS as readonly string[]).indexOf(id);
    return i < 0 ? HARDENING_CHECK_IDS.length : i;
  };
  return [...checks].sort((a, b) => statusRank(a.status) - statusRank(b.status) || pos(a.id) - pos(b.id) || a.id.localeCompare(b.id));
}

export interface CheckGroup<T> {
  category: string;
  /** Rank of the most severe check of the group (see statusRank). */
  worst: number;
  checks: T[];
}

/** Checks grouped by category; groups with a failure first, then warnings, skipped, passed. */
export function groupChecks<T extends CheckLike>(checks: readonly T[]): CheckGroup<T>[] {
  const groups = new Map<string, T[]>();
  for (const c of checks) {
    const key = c.category || "other";
    groups.set(key, [...(groups.get(key) ?? []), c]);
  }
  const catPos = (c: string) => {
    const i = (HARDENING_CATEGORIES as readonly string[]).indexOf(c);
    return i < 0 ? HARDENING_CATEGORIES.length : i;
  };
  return [...groups.entries()]
    .map(([category, list]) => {
      const sorted = sortChecks(list);
      return { category, worst: Math.min(...sorted.map((c) => statusRank(c.status))), checks: sorted };
    })
    .sort((a, b) => a.worst - b.worst || catPos(a.category) - catPos(b.category) || a.category.localeCompare(b.category));
}

/** True when the host facts are missing, unreadable or older than `maxDays`. */
export function hostFactsStale(hostFactsAt: string | null | undefined, now: number, maxDays = HOST_FACTS_MAX_DAYS): boolean {
  if (!hostFactsAt) return true;
  const at = Date.parse(hostFactsAt);
  if (Number.isNaN(at)) return true;
  return now - at > maxDays * 24 * 3600 * 1000;
}

/* ---------- migration package passphrase ---------- */

/** Minimum length when the API does not say otherwise; the maximum is 1024 bytes (the agent's rule). */
export const PASSPHRASE_MIN = 12;
export const PASSPHRASE_MAX_BYTES = 1024;

/** Characters of the passphrase without surrounding blanks, counted as code points (as the API counts them). */
export function passphraseLength(passphrase: string): number {
  return [...passphrase.trim()].length;
}

export type PassphraseProblem = "required" | "short" | "long" | "mismatch";

/** First problem of a passphrase and its repetition, or null. */
export function passphraseProblem(passphrase: string, repeat: string, min = PASSPHRASE_MIN): PassphraseProblem | null {
  if (passphrase.trim() === "") return "required";
  if (passphraseLength(passphrase) < min) return "short";
  if (new TextEncoder().encode(passphrase).length > PASSPHRASE_MAX_BYTES) return "long";
  if (passphrase !== repeat) return "mismatch";
  return null;
}

export type PassphraseStrength = "empty" | "weak" | "fair" | "good" | "strong";

/**
 * A rough strength hint (length and character variety; the server only enforces the length): below the minimum
 * "weak", and so are few distinct characters; otherwise a point each for length ≥ 16, length ≥ 24 and three or more
 * character classes (none "fair", one "good", more "strong").
 */
export function passphraseStrength(passphrase: string, min = PASSPHRASE_MIN): PassphraseStrength {
  const p = passphrase.trim();
  if (p === "") return "empty";
  const length = [...p].length;
  if (length < min) return "weak";
  const distinct = new Set([...p.toLocaleLowerCase()]).size;
  if (distinct < Math.min(6, length / 2)) return "weak";
  const classes = [/\p{Ll}/u, /\p{Lu}/u, /\p{N}/u, /[^\p{L}\p{N}]/u].filter((re) => re.test(p)).length;
  let score = 0;
  if (length >= 16) score++;
  if (length >= 24) score++;
  if (classes >= 3) score++;
  if (score === 0) return "fair";
  if (score === 1) return "good";
  return "strong";
}

/** Whether an artifact made at `finishedAt` is still within its time to live (hours). */
export function artifactAvailable(finishedAt: string | null | undefined, ttlHours: number, now: number): boolean {
  if (!finishedAt) return false;
  const at = Date.parse(finishedAt);
  if (Number.isNaN(at)) return false;
  return now - at < ttlHours * 3600 * 1000;
}
