/**
 * Pure helpers of the "Filo bildirimi" page (O8, K28): the leaf fields of the heartbeat payload in display order
 * (their texts live under system.fleet.fields.<path>.label / .help), the value of a field in a payload, the schema
 * walk used by the unit test against the shared schema file (agent/internal/heartbeat/schema/heartbeat.v1.json) and
 * the known result codes of a send. No runtime imports: the unit tests run this file directly with Node's type
 * stripping.
 */

/** Leaf paths of rdlultra.heartbeat/v1 in display order; must equal the schema's leaves (unit test). */
export const HEARTBEAT_FIELDS = [
  "schema",
  "installationId",
  "sentAt",
  "release.version",
  "release.agentVersion",
  "release.channel",
  "release.updatePending",
  "components.api",
  "components.web",
  "components.postgres",
  "components.valkey",
  "components.s3",
  "components.caddy",
  "components.agent",
  "tls.mode",
  "tls.certDaysLeft",
  "backup.lastSuccessAgeHours",
  "backup.lastDrillAgeDays",
  "backup.offsiteConfigured",
  "disk.usedPercent",
  "settings.version",
  "hardening.pass",
  "hardening.warn",
  "hardening.fail",
  "import.sessionOpen",
] as const;

export type HeartbeatField = (typeof HEARTBEAT_FIELDS)[number];

/** Section of a leaf path ("release.version" → "release"; top-level fields → "envelope"). */
export function fieldSection(path: string): string {
  const dot = path.indexOf(".");
  return dot < 0 ? "envelope" : path.slice(0, dot);
}

/**
 * Value of a leaf in a payload: undefined when the path (or its parent) is missing, null when the parent object
 * is null (e.g. `hardening` before the first audit) or the value itself is null.
 */
export function valueAt(payload: unknown, path: string): unknown {
  let cur: unknown = payload;
  for (const part of path.split(".")) {
    if (cur === null) return null;
    if (typeof cur !== "object" || Array.isArray(cur) || !(part in (cur as Record<string, unknown>))) return undefined;
    cur = (cur as Record<string, unknown>)[part];
  }
  return cur;
}

/** The value as it appears in the JSON document (`41`, `true`, `null`, `"stable"`); "–" when missing. */
export function jsonLiteral(value: unknown): string {
  if (value === undefined) return "–";
  return JSON.stringify(value) ?? "–";
}

/** Leaf paths of a payload object (nested objects are walked; a null object counts as one leaf). */
export function payloadLeaves(payload: unknown, prefix = ""): string[] {
  if (payload === null || typeof payload !== "object" || Array.isArray(payload)) return prefix ? [prefix] : [];
  const out: string[] = [];
  for (const [k, v] of Object.entries(payload as Record<string, unknown>)) {
    const p = prefix ? `${prefix}.${k}` : k;
    if (v !== null && typeof v === "object" && !Array.isArray(v)) out.push(...payloadLeaves(v, p));
    else out.push(p);
  }
  return out;
}

/* ---------- schema walk (JSON Schema subset of the shared heartbeat schema) ---------- */

interface SchemaNode {
  type?: string | string[];
  enum?: unknown[];
  pattern?: string;
  minimum?: number;
  maximum?: number;
  properties?: Record<string, SchemaNode>;
  required?: string[];
  additionalProperties?: unknown;
}

function types(node: SchemaNode): string[] {
  return Array.isArray(node.type) ? node.type : node.type ? [node.type] : [];
}

/** Leaf paths of the schema (objects with properties are walked, also when they may be null). */
export function schemaLeafPaths(node: SchemaNode, prefix = ""): string[] {
  if (types(node).includes("object") && node.properties) {
    return Object.entries(node.properties).flatMap(([k, sub]) => schemaLeafPaths(sub, prefix ? `${prefix}.${k}` : k));
  }
  return prefix ? [prefix] : [];
}

/** The only patterns a string may use besides an enumeration: installation id, timestamp, release version. */
export const FIXED_STRING_PATTERNS: Record<string, string> = {
  installationId: "^[0-9a-f]{8}-[0-9a-f]{4}-4[0-9a-f]{3}-[89ab][0-9a-f]{3}-[0-9a-f]{12}$",
  sentAt: "^20[0-9]{2}-(0[1-9]|1[0-2])-(0[1-9]|[12][0-9]|3[01])T([01][0-9]|2[0-3]):[0-5][0-9]:[0-5][0-9]Z$",
  version:
    "^(unknown|dev|(0|[1-9][0-9]{0,3})\\.(0|[1-9][0-9]{0,3})\\.(0|[1-9][0-9]{0,3})(-(alpha|beta|rc)\\.(0|[1-9][0-9]{0,2}))?)$",
};

/**
 * K28 rules of the schema (empty = compliant): every object is closed (additionalProperties false) with all
 * properties required, every string is an enumeration or a fixed format, every number is a bounded integer, no
 * arrays.
 */
export function freeTextViolations(node: SchemaNode, path = "$"): string[] {
  const out: string[] = [];
  const t = types(node);
  if (t.length === 0) out.push(`${path}: no type`);
  if (t.includes("array")) out.push(`${path}: arrays are not allowed`);
  if (t.includes("number")) out.push(`${path}: only integers are allowed`);
  if (t.includes("object")) {
    if (node.additionalProperties !== false) out.push(`${path}: additionalProperties is not false`);
    const props = Object.keys(node.properties ?? {});
    const req = node.required ?? [];
    if (props.length !== req.length || props.some((p) => !req.includes(p))) out.push(`${path}: every property must be required`);
  }
  if (t.includes("string")) {
    const hasEnum = Array.isArray(node.enum) && node.enum.length > 0 && node.enum.every((e) => typeof e === "string");
    const fixed = node.pattern !== undefined && Object.values(FIXED_STRING_PATTERNS).includes(node.pattern);
    if (hasEnum === fixed || (node.pattern !== undefined && !fixed)) out.push(`${path}: a string must be an enumeration or a fixed format`);
  }
  if (t.includes("integer") && (typeof node.minimum !== "number" || typeof node.maximum !== "number")) {
    out.push(`${path}: integers must be bounded`);
  }
  for (const [k, sub] of Object.entries(node.properties ?? {})) out.push(...freeTextViolations(sub, `${path}.${k}`));
  return out;
}

/* ---------- sends ---------- */

/** Result codes of a send with panel texts (system.fleet.errors.<code>): board answers, then agent-side codes. */
export const FLEET_ERROR_CODES = [
  "unsigned",
  "signature_invalid",
  "timestamp_out_of_range",
  "key_mismatch",
  "replay",
  "rate_limited",
  "schema_invalid",
  "body_too_large",
  "id_mismatch",
  "unreachable",
  "http_error",
  "payload_invalid",
  "endpoint_invalid",
  "not_configured",
] as const;

export function isKnownFleetError(code: string | null | undefined): code is (typeof FLEET_ERROR_CODES)[number] {
  return typeof code === "string" && (FLEET_ERROR_CODES as readonly string[]).includes(code);
}

/** Agent sending states with panel texts (system.fleet.agentState.<state>). */
export const AGENT_STATES = ["enabled", "disabled", "awaiting_settings", "host_disabled"] as const;

export function isKnownAgentState(state: string | null | undefined): state is (typeof AGENT_STATES)[number] {
  return typeof state === "string" && (AGENT_STATES as readonly string[]).includes(state);
}

/** Send results with panel texts (system.fleet.result.<result>). */
export const SEND_RESULTS = ["accepted", "rejected", "failed", "refused"] as const;

export function resultTone(result: string): "success" | "danger" | "warning" | "neutral" {
  if (result === "accepted") return "success";
  if (result === "rejected" || result === "refused") return "danger";
  if (result === "failed") return "warning";
  return "neutral";
}
