/**
 * Pure helpers of the configuration panel and the setup wizard (O3, docs/spec/agent-protocol.md §5.5, §9.7):
 * form ↔ settings document mapping, the client-side mirror of the document rules (the server stays the
 * authority), problem → field mapping and unified diff line classification. No runtime imports: the unit
 * tests run this file directly with Node's type stripping.
 */
import type { InfraSettings, RenderProblem, ResourceLimit } from "./api/config-types";

/** Modes that can be chosen in the configuration form. */
export const TLS_MODES = ["acme", "internal", "external"] as const;
/**
 * O6: an uploaded certificate. Selected only by applying a validated upload on the Certificates page; the
 * configuration form keeps it (with the certificate fingerprint) but does not offer it as a new choice.
 */
export const CUSTOM_TLS_MODE = "custom";
/** Every mode the settings document accepts. */
export const ALL_TLS_MODES = [...TLS_MODES, CUSTOM_TLS_MODE] as const;
export const ACME_CAS = ["letsencrypt", "letsencrypt-staging", "custom"] as const;
export const RESOURCE_SERVICES = ["postgres", "api", "web", "valkey", "s3", "caddy", "backup"] as const;

export const MAX_ADDITIONAL_DOMAINS = 10;
export const MAX_TRUSTED_PROXIES = 20;
export const MAX_CA_ROOT_BYTES = 64 * 1024;
export const RETENTION_MIN = 1;
export const RETENTION_MAX = 3650;
export const MEMORY_MIN_MIB = 64;
export const CPUS_MIN = 0.25;
export const CPUS_MAX = 64;

/** Problem codes of the settings document (§5.5). */
export type SettingsProblemCode = "required" | "invalid" | "too_many" | "out_of_range" | "not_allowed" | "duplicate";

/** Infrastructure form: text inputs keep what was typed; lists are one entry per line. */
export interface InfraForm {
  domain: string;
  additionalDomains: string;
  ipAccess: boolean;
  tlsMode: string;
  acmeEmail: string;
  acmeCa: string;
  acmeDirectory: string;
  acmeCaRoot: string;
  trustedProxies: string;
  /** Mode custom only: SHA-256 of the staged certificate and the optional CA root (kept, never edited here). */
  customCertSha256: string;
  customCaRoot: string;
  httpProxy: string;
  noProxy: string;
  backupTime: string;
  retentionDays: string;
  resources: Record<string, { memory: string; cpus: string }>;
}

/** Document path ("site.domain", "resources.api.memory") → problem code. */
export type InfraErrors = Record<string, string>;

/* ---------- small validators ---------- */

const LABEL = /^[a-z0-9](?:[a-z0-9-]{0,61}[a-z0-9])?$/;
const IPV4 = /^(?:(?:25[0-5]|2[0-4]\d|1?\d?\d)\.){3}(?:25[0-5]|2[0-4]\d|1?\d?\d)$/;

/** Lower-case DNS name: ≤ 253, labels [a-z0-9-] (no leading/trailing hyphen), ≥ 2 labels, not an IP address. */
export function isDnsName(value: string): boolean {
  if (value.length === 0 || value.length > 253 || value !== value.toLowerCase()) return false;
  if (IPV4.test(value) || value.includes(":")) return false;
  const labels = value.split(".");
  if (labels.length < 2) return false;
  if (labels.every((l) => /^\d+$/.test(l))) return false;
  return labels.every((l) => LABEL.test(l));
}

export function isIpAddress(value: string): boolean {
  if (IPV4.test(value)) return true;
  // IPv6: hex groups with at most one "::" (loose; the server is the authority).
  if (!/^[0-9a-fA-F:]+$/.test(value) || !value.includes(":")) return false;
  const doubles = value.split("::").length - 1;
  if (doubles > 1) return false;
  const groups = value.split(":").filter((g) => g !== "");
  return groups.length <= 8 && groups.every((g) => g.length <= 4) && (doubles === 1 || groups.length === 8);
}

/** An address or a CIDR block (a.b.c.d/0–32, v6/0–128). */
export function isIpOrCidr(value: string): boolean {
  const [ip, bits, extra] = value.split("/");
  if (extra !== undefined || !isIpAddress(ip)) return false;
  if (bits === undefined) return true;
  if (!/^\d{1,3}$/.test(bits)) return false;
  return Number(bits) <= (ip.includes(":") ? 128 : 32);
}

export function isHhmm(value: string): boolean {
  return /^([01]\d|2[0-3]):[0-5]\d$/.test(value);
}

/** `^[1-9][0-9]{0,5}[mg]$` and at least 64m. */
export function memoryProblem(value: string): SettingsProblemCode | null {
  if (!/^[1-9][0-9]{0,5}[mg]$/.test(value)) return "invalid";
  const n = Number(value.slice(0, -1));
  const mib = value.endsWith("g") ? n * 1024 : n;
  return mib < MEMORY_MIN_MIB ? "out_of_range" : null;
}

/** Accepts "1,5" as well as "1.5" (Turkish / Azerbaijani decimal comma). */
export function parseCpus(value: string): number | null {
  const v = value.trim().replace(",", ".");
  if (!/^\d+(\.\d+)?$/.test(v)) return null;
  return Number(v);
}

export function isEmailAddress(value: string): boolean {
  return /^[^\s@<>()]+@[^\s@<>()]+\.[^\s@<>()]+$/.test(value);
}

/** `http://` or `https://` URL without credentials (outbound proxy). */
export function isProxyUrl(value: string): boolean {
  if (!/^https?:\/\//i.test(value)) return false;
  try {
    const u = new URL(value);
    return u.hostname !== "" && u.username === "" && u.password === "";
  } catch {
    return false;
  }
}

export function isHttpsUrl(value: string): boolean {
  if (!/^https:\/\//i.test(value)) return false;
  try {
    return new URL(value).hostname !== "";
  } catch {
    return false;
  }
}

/** Sender: "addr@host" or "Display Name <addr@host>". */
export function isMailFrom(value: string): boolean {
  const v = value.trim();
  const m = /^(.*)<([^<>]+)>$/.exec(v);
  return m ? isEmailAddress(m[2].trim()) : isEmailAddress(v);
}

/** One entry per line (commas and blanks also separate); empty entries dropped. */
export function splitList(text: string): string[] {
  return text
    .split(/[\n\r,]+/)
    .map((s) => s.trim())
    .filter(Boolean);
}

/* ---------- form ↔ document ---------- */

function formResources(doc: InfraSettings | null | undefined): InfraForm["resources"] {
  const keys = new Set<string>([...RESOURCE_SERVICES, ...Object.keys(doc?.resources ?? {})]);
  const out: InfraForm["resources"] = {};
  for (const k of keys) {
    const r = doc?.resources?.[k];
    out[k] = { memory: r?.memory ?? "", cpus: r?.cpus === undefined || r?.cpus === null ? "" : String(r.cpus) };
  }
  return out;
}

/** Document → form; a missing document gives an empty form (resources fall back to the defaults on save). */
export function toInfraForm(doc: InfraSettings | null | undefined): InfraForm {
  return {
    domain: doc?.site?.domain ?? "",
    additionalDomains: (doc?.site?.additionalDomains ?? []).join("\n"),
    ipAccess: doc?.site?.ipAccess ?? false,
    tlsMode: doc?.tls?.mode || (doc?.site?.domain ? "acme" : "internal"),
    acmeEmail: doc?.tls?.acmeEmail ?? "",
    acmeCa: doc?.tls?.acmeCa || "letsencrypt",
    acmeDirectory: doc?.tls?.acmeDirectory ?? "",
    acmeCaRoot: doc?.tls?.acmeCaRoot ?? "",
    trustedProxies: (doc?.tls?.trustedProxies ?? []).join("\n"),
    customCertSha256: doc?.tls?.customCertSha256 ?? "",
    customCaRoot: doc?.tls?.customCaRoot ?? "",
    httpProxy: doc?.proxy?.httpProxy ?? "",
    noProxy: doc?.proxy?.noProxy ?? "",
    backupTime: doc?.backup?.time ?? "",
    retentionDays: doc?.backup?.retentionDays === undefined || doc?.backup?.retentionDays === null ? "" : String(doc.backup.retentionDays),
    resources: formResources(doc),
  };
}

/**
 * Form → document. Fields that only apply to another mode are emptied (trusted proxies outside `external`,
 * the custom ACME CA fields outside `acmeCa: custom` and in mode `custom`, the uploaded certificate's
 * fingerprint and CA root outside `custom`) so the server does not answer `not_allowed` for hidden input;
 * an empty resource field takes the default. Values that do not parse are sent as typed (the server reports them).
 */
export function toInfraDocument(form: InfraForm, defaults?: InfraSettings | null): InfraSettings {
  const mode = form.tlsMode;
  const ca = form.acmeCa;
  const custom = mode === CUSTOM_TLS_MODE;
  const customAcme = ca === "custom" && !custom;
  const resources: Record<string, ResourceLimit> = {};
  for (const [svc, r] of Object.entries(form.resources)) {
    const def = defaults?.resources?.[svc];
    const memory = r.memory.trim().toLowerCase() || def?.memory || "";
    const cpusText = r.cpus.trim();
    const cpus = cpusText === "" ? (def?.cpus ?? 0) : (parseCpus(cpusText) ?? Number.NaN);
    if (memory === "" && cpusText === "" && !def) continue;
    resources[svc] = { memory, cpus };
  }
  const retention = form.retentionDays.trim();
  return {
    site: {
      domain: form.domain.trim().toLowerCase(),
      additionalDomains: splitList(form.additionalDomains).map((d) => d.toLowerCase()),
      ipAccess: form.ipAccess,
    },
    tls: {
      mode,
      acmeEmail: form.acmeEmail.trim(),
      acmeCa: ca,
      acmeDirectory: customAcme ? form.acmeDirectory.trim() : "",
      acmeCaRoot: customAcme ? form.acmeCaRoot.trim() : "",
      trustedProxies: mode === "external" ? splitList(form.trustedProxies) : [],
      customCertSha256: custom ? form.customCertSha256.trim().toLowerCase() : "",
      customCaRoot: custom ? form.customCaRoot.trim() : "",
    },
    proxy: { httpProxy: form.httpProxy.trim(), noProxy: form.noProxy.trim() },
    backup: {
      time: form.backupTime.trim(),
      retentionDays: retention === "" ? (defaults?.backup?.retentionDays ?? 0) : /^\d+$/.test(retention) ? Number(retention) : Number.NaN,
    },
    resources,
  };
}

/* ---------- client-side rules (mirror of §5.5) ---------- */

/** Rules of the `site` and `tls` parts (shared by the panel and the wizard's domain step). */
export function validateSiteTls(doc: Pick<InfraSettings, "site" | "tls">): InfraErrors {
  const e: InfraErrors = {};
  const { site, tls } = doc;
  if (site.domain !== "" && !isDnsName(site.domain)) e["site.domain"] = "invalid";
  if (site.additionalDomains.length > MAX_ADDITIONAL_DOMAINS) e["site.additionalDomains"] = "too_many";
  else {
    const seen = new Set<string>([site.domain]);
    for (const d of site.additionalDomains) {
      if (!isDnsName(d)) {
        e["site.additionalDomains"] = "invalid";
        break;
      }
      if (seen.has(d)) {
        e["site.additionalDomains"] = "duplicate";
        break;
      }
      seen.add(d);
    }
  }
  if (tls.mode === CUSTOM_TLS_MODE) {
    // Reachable only through a validated upload: without its fingerprint the mode cannot be applied.
    if (!isSha256Hex(tls.customCertSha256 ?? "")) e["tls.mode"] = "invalid";
    else if (site.domain === "") e["tls.mode"] = "not_allowed";
  } else if (!(TLS_MODES as readonly string[]).includes(tls.mode)) e["tls.mode"] = "invalid";
  else if (site.domain === "" && tls.mode !== "internal") e["tls.mode"] = "not_allowed";
  if (tls.mode === "acme") {
    if (tls.acmeEmail === "") e["tls.acmeEmail"] = "required";
    else if (!isEmailAddress(tls.acmeEmail)) e["tls.acmeEmail"] = "invalid";
    if (!(ACME_CAS as readonly string[]).includes(tls.acmeCa)) e["tls.acmeCa"] = "invalid";
    if (tls.acmeCa === "custom") {
      if (tls.acmeDirectory === "") e["tls.acmeDirectory"] = "required";
      else if (!isHttpsUrl(tls.acmeDirectory)) e["tls.acmeDirectory"] = "invalid";
      if (tls.acmeCaRoot !== "") {
        if (new TextEncoder().encode(tls.acmeCaRoot).length > MAX_CA_ROOT_BYTES) e["tls.acmeCaRoot"] = "out_of_range";
        else if (!isPemCertificates(tls.acmeCaRoot)) e["tls.acmeCaRoot"] = "invalid";
      }
    }
  } else if (tls.acmeEmail !== "" && !isEmailAddress(tls.acmeEmail)) {
    e["tls.acmeEmail"] = "invalid";
  }
  if (tls.mode === "external") {
    if (tls.trustedProxies.length === 0) e["tls.trustedProxies"] = "required";
    else if (tls.trustedProxies.length > MAX_TRUSTED_PROXIES) e["tls.trustedProxies"] = "too_many";
    else if (!tls.trustedProxies.every(isIpOrCidr)) e["tls.trustedProxies"] = "invalid";
  }
  return e;
}

/** 64 hexadecimal characters (a SHA-256 fingerprint). */
export function isSha256Hex(value: string): boolean {
  return /^[0-9a-f]{64}$/i.test(value);
}

/** PEM bundle made of CERTIFICATE blocks only. */
export function isPemCertificates(text: string): boolean {
  const blocks = text.match(/-----BEGIN [A-Z0-9 ]+-----[\s\S]*?-----END [A-Z0-9 ]+-----/g);
  if (!blocks || blocks.length === 0) return false;
  const rest = blocks.reduce((t, b) => t.replace(b, ""), text).trim();
  return rest === "" && blocks.every((b) => b.startsWith("-----BEGIN CERTIFICATE-----") && b.endsWith("-----END CERTIFICATE-----"));
}

/** All rules of the document; keys are document paths. */
export function validateInfra(doc: InfraSettings): InfraErrors {
  const e = validateSiteTls(doc);
  if (doc.proxy.httpProxy !== "" && !isProxyUrl(doc.proxy.httpProxy)) e["proxy.httpProxy"] = "invalid";
  if (/\s/.test(doc.proxy.noProxy)) e["proxy.noProxy"] = "invalid";
  if (doc.backup.time === "") e["backup.time"] = "required";
  else if (!isHhmm(doc.backup.time)) e["backup.time"] = "invalid";
  const r = doc.backup.retentionDays;
  if (!Number.isInteger(r)) e["backup.retentionDays"] = "invalid";
  else if (r < RETENTION_MIN || r > RETENTION_MAX) e["backup.retentionDays"] = "out_of_range";
  for (const [svc, limit] of Object.entries(doc.resources)) {
    if (limit.memory === "") e[`resources.${svc}.memory`] = "required";
    else {
      const p = memoryProblem(limit.memory);
      if (p) e[`resources.${svc}.memory`] = p;
    }
    if (!Number.isFinite(limit.cpus)) e[`resources.${svc}.cpus`] = "invalid";
    else if (limit.cpus < CPUS_MIN || limit.cpus > CPUS_MAX) e[`resources.${svc}.cpus`] = "out_of_range";
  }
  return e;
}

/* ---------- server problems ---------- */

/** "site.additionalDomains[2]" / "site.additionalDomains.2" → "site.additionalDomains"; "settings." prefix dropped. */
export function normalizeProblemField(field: string | null | undefined): string {
  if (!field) return "";
  return field
    .replace(/^settings\./, "")
    .replace(/\[\d+\]/g, "")
    .replace(/\.\d+(?=\.|$)/g, "");
}

/** Problems grouped by (normalised) field; problems without a field (caddy_invalid, compose_invalid) are general. */
export function groupProblems(problems: readonly RenderProblem[] | null | undefined): {
  byField: Record<string, RenderProblem[]>;
  general: RenderProblem[];
} {
  const byField: Record<string, RenderProblem[]> = {};
  const general: RenderProblem[] = [];
  for (const p of problems ?? []) {
    const f = normalizeProblemField(p.field);
    if (f === "") general.push(p);
    else (byField[f] ??= []).push(p);
  }
  return { byField, general };
}

/** `422 invalid_settings` → `errors: [{field, message}]` (API-side shape errors) as document paths. */
export function invalidSettingsErrors(body: Record<string, unknown> | null | undefined): Record<string, string> {
  const out: Record<string, string> = {};
  const list = body?.errors;
  if (!Array.isArray(list)) return out;
  for (const item of list) {
    if (typeof item !== "object" || item === null) continue;
    const rec = item as Record<string, unknown>;
    const field = typeof rec.field === "string" ? normalizeProblemField(rec.field) : "";
    const message = typeof rec.message === "string" ? rec.message : typeof rec.code === "string" ? rec.code : "";
    if (field && !(field in out)) out[field] = message;
  }
  return out;
}

/* ---------- unified diff ---------- */

export type DiffLineKind = "add" | "del" | "hunk" | "meta" | "context";

export function classifyDiffLine(line: string): DiffLineKind {
  if (line.startsWith("+++ ") || line.startsWith("--- ") || line === "+++" || line === "---") return "meta";
  if (line.startsWith("@@")) return "hunk";
  if (line.startsWith("\\")) return "meta";
  if (line.startsWith("+")) return "add";
  if (line.startsWith("-")) return "del";
  return "context";
}

export function diffLines(diff: string | null | undefined): { kind: DiffLineKind; text: string }[] {
  if (!diff) return [];
  const lines = diff.replace(/\r\n/g, "\n").split("\n");
  if (lines.at(-1) === "") lines.pop();
  return lines.map((text) => ({ kind: classifyDiffLine(text), text }));
}

/** Added / removed line counts of a unified diff (headers excluded). */
export function diffStats(diff: string | null | undefined): { added: number; removed: number } {
  let added = 0;
  let removed = 0;
  for (const l of diffLines(diff)) {
    if (l.kind === "add") added++;
    else if (l.kind === "del") removed++;
  }
  return { added, removed };
}

/* ---------- misc ---------- */

/** Key-order independent equality of two JSON values. */
export function sameJson(a: unknown, b: unknown): boolean {
  return stableStringify(a) === stableStringify(b);
}

function stableStringify(v: unknown): string {
  if (Array.isArray(v)) return `[${v.map(stableStringify).join(",")}]`;
  if (v && typeof v === "object") {
    return `{${Object.keys(v as Record<string, unknown>)
      .sort()
      .map((k) => `${JSON.stringify(k)}:${stableStringify((v as Record<string, unknown>)[k])}`)
      .join(",")}}`;
  }
  return JSON.stringify(v ?? null);
}

/**
 * Cause of a rolled-back config.apply: `result.cause`, else the code before ":" in `errorDetail`
 * ("<cause code>: <detail>", §5.5).
 */
export function rollbackCause(result: Record<string, unknown> | null | undefined, errorDetail: string | null | undefined): string | null {
  const cause = result?.cause;
  if (typeof cause === "string" && cause) return cause;
  if (errorDetail) {
    const m = /^([a-z0-9_]+):/.exec(errorDetail.trim());
    if (m) return m[1];
  }
  return null;
}

/** https://<domain> of a site; null without a domain. */
export function siteOrigin(domain: string | null | undefined): string | null {
  const d = (domain ?? "").trim().toLowerCase();
  return d && isDnsName(d) ? `https://${d}` : null;
}
