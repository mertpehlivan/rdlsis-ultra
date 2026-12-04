import type { Condition, FieldDef, FormSchema } from "@/lib/api/types";

/**
 * Client mirror of the server's DataValidator (records/internal/DataValidator.java). The server
 * stays authoritative; this only gives immediate feedback with the same error codes and paths
 * (e.g. "period.end", "contributors[1].orcid", "items[0].name").
 */

export type FormData = Record<string, unknown>;
export type ErrorMap = Record<string, string>;

export function isEmpty(v: unknown): boolean {
  if (v === null || v === undefined) return true;
  if (typeof v === "string") return v.trim() === "";
  if (Array.isArray(v)) return v.length === 0;
  if (typeof v === "object") return Object.keys(v).length === 0;
  return false;
}

export function holds(c: Condition | null | undefined, data: FormData): boolean {
  if (!c) return true;
  const v = data[c.field];
  if (!c.values || c.values.length === 0) return !isEmpty(v);
  const wanted = c.values.map(String);
  if (Array.isArray(v)) return v.some((x) => wanted.includes(String(x)));
  return v !== undefined && v !== null && wanted.includes(String(v));
}

/** A set default / fixed value (katalog §6.1): null and undefined mean "none". */
export const hasFormValue = (v: unknown) => v !== null && v !== undefined;

/** The field always holds its fixedValue: hidden in the form, filled (and checked) by the server. */
export const isFixed = (f: FieldDef) => hasFormValue(f.fixedValue);

export const isVisible = (f: FieldDef, data: FormData) => !f.hidden && !isFixed(f) && (!f.visibleIf || holds(f.visibleIf, data));
/** A filled default or fixed value satisfies `required` (the server fills the empty field). */
export const isRequired = (f: FieldDef, data: FormData) =>
  isVisible(f, data) && !hasFormValue(f.default) && (f.required || (!!f.requiredIf && holds(f.requiredIf, data)));

/** Initial values of a new record: each field's default (fixed values stay with the server). */
export function initialValues(fields: readonly FieldDef[]): FormData {
  const out: FormData = {};
  for (const f of fields) {
    if (!isFixed(f) && hasFormValue(f.default)) out[f.key] = structuredClone(f.default);
  }
  return out;
}

/* ---------------------------------------------------------------- identifier checks */

const DATE = /^\d{4}(-(0[1-9]|1[0-2])(-(0[1-9]|[12]\d|3[01]))?)?$/;
const URL_RE = /^https?:\/\/\S+$/i;
const EMAIL_RE = /^[^@\s]+@[^@\s]+\.[^@\s]+$/;

export function normalizeDoi(raw: string): string | null {
  const v = raw
    .trim()
    .replace(/^(https?:\/\/)?(dx\.)?doi\.org\//i, "")
    .replace(/^doi:\s*/i, "");
  return /^10\.\d{4,9}\/\S+$/.test(v) ? v.toLowerCase() : null;
}

export function isValidIsbn(raw: string): boolean {
  const s = raw.replace(/[\s-]/g, "").toUpperCase();
  if (/^\d{9}[\dX]$/.test(s)) {
    const sum = s.split("").reduce((acc, ch, i) => acc + (ch === "X" ? 10 : Number(ch)) * (10 - i), 0);
    return sum % 11 === 0;
  }
  if (/^\d{13}$/.test(s)) {
    const sum = s.split("").reduce((acc, ch, i) => acc + Number(ch) * (i % 2 === 0 ? 1 : 3), 0);
    return sum % 10 === 0;
  }
  return false;
}

export function isValidIssn(raw: string): boolean {
  const s = raw.replace(/[\s-]/g, "").toUpperCase();
  if (!/^\d{7}[\dX]$/.test(s)) return false;
  const sum = s
    .slice(0, 7)
    .split("")
    .reduce((acc, ch, i) => acc + Number(ch) * (8 - i), 0);
  const check = (11 - (sum % 11)) % 11;
  return (check === 10 ? "X" : String(check)) === s[7];
}

export function normalizeOrcid(raw: string): string {
  const s = raw
    .trim()
    .replace(/^https?:\/\/(www\.)?orcid\.org\//i, "")
    .replace(/[\s-]/g, "")
    .toUpperCase();
  return s.length === 16 ? `${s.slice(0, 4)}-${s.slice(4, 8)}-${s.slice(8, 12)}-${s.slice(12)}` : raw.trim();
}

export function isValidOrcid(raw: string): boolean {
  const v = normalizeOrcid(raw);
  if (!/^\d{4}-\d{4}-\d{4}-\d{3}[\dX]$/.test(v)) return false;
  const digits = v.replace(/-/g, "");
  let total = 0;
  for (const ch of digits.slice(0, 15)) total = (total + Number(ch)) * 2;
  const result = (12 - (total % 11)) % 11;
  return (result === 10 ? "X" : String(result)) === digits[15];
}

function dateError(f: FieldDef, v: string): string | null {
  if (!DATE.test(v)) return "invalid_date";
  if ((f.precision === "day" && v.length !== 10) || (f.precision === "month" && v.length < 7)) return "date_precision";
  if (v.length === 10 && Number.isNaN(new Date(`${v}T00:00:00Z`).getTime())) return "invalid_date";
  return null;
}

function compareDates(a: string, b: string): number {
  const n = Math.min(a.length, b.length);
  return a.slice(0, n).localeCompare(b.slice(0, n));
}

/* ---------------------------------------------------------------- validation */

export function validateData(fields: readonly FieldDef[], data: FormData, prefix = ""): ErrorMap {
  const errors: ErrorMap = {};
  for (const f of fields) {
    const path = prefix + f.key;
    // Fixed values are the server's business; a default fills an empty field on the server.
    if (isFixed(f)) continue;
    const visible = !f.visibleIf || holds(f.visibleIf, data);
    const raw = data[f.key];
    if (isEmptyValue(f, raw)) {
      if (visible && !hasFormValue(f.default) && (f.required || (!!f.requiredIf && holds(f.requiredIf, data)))) {
        errors[path] = "required";
      }
      continue;
    }
    if (!visible) continue;
    Object.assign(errors, validateValue(f, raw, path));
  }
  return errors;
}

/** Empty in the sense of the form: also a localized text without any text, a range without dates. */
export function isEmptyValue(f: FieldDef, v: unknown): boolean {
  if (isEmpty(v)) return true;
  if (f.type === "localized_text" && typeof v === "object" && v !== null) {
    return !Object.entries(v).some(([k, x]) => k !== "lang" && k !== "translationSource" && typeof x === "string" && x.trim());
  }
  if (f.type === "date_range" && typeof v === "object" && v !== null) {
    const r = v as Record<string, unknown>;
    return isEmpty(r.start) && isEmpty(r.end) && !r.ongoing;
  }
  if (f.type === "money" && typeof v === "object" && v !== null) {
    return isEmpty((v as Record<string, unknown>).amount);
  }
  return false;
}

function validateValue(f: FieldDef, raw: unknown, path: string): ErrorMap {
  const fail = (code: string, p = path): ErrorMap => ({ [p]: code });
  const s = typeof raw === "string" ? raw.trim() : String(raw);
  switch (f.type) {
    case "text":
    case "textarea":
      if (typeof raw !== "string") return fail("invalid_type");
      if (f.maxLength && s.length > f.maxLength) return fail("too_long");
      if (f.pattern) {
        try {
          if (!new RegExp(`^(?:${f.pattern})$`).test(s)) return fail("pattern_mismatch");
        } catch {
          return {};
        }
      }
      return {};
    case "localized_text": {
      const m = raw as Record<string, unknown>;
      const lang = typeof m.lang === "string" ? m.lang : null;
      for (const [k, v] of Object.entries(m)) {
        if (k === "lang" || k === "translationSource" || typeof v !== "string" || !v.trim()) continue;
        if (!/^[a-z]{2,3}$/.test(k)) return fail("invalid_language");
        if (f.maxLength && v.trim().length > f.maxLength) return fail("too_long");
      }
      if (lang && !(typeof m[lang] === "string" && (m[lang] as string).trim())) return fail("original_language_missing");
      return {};
    }
    case "number": {
      if (!/^-?\d+(\.\d+)?$/.test(s)) return fail("invalid_number");
      const n = Number(s);
      if (f.min !== null && f.min !== undefined && n < f.min) return fail("below_min");
      if (f.max !== null && f.max !== undefined && n > f.max) return fail("above_max");
      return {};
    }
    case "boolean":
      return typeof raw === "boolean" ? {} : fail("invalid_boolean");
    case "url":
      return URL_RE.test(s) ? {} : fail("invalid_url");
    case "email":
      return EMAIL_RE.test(s) ? {} : fail("invalid_email");
    case "date": {
      const e = dateError(f, s);
      return e ? fail(e) : {};
    }
    case "year": {
      if (!/^\d{4}$/.test(s)) return fail("invalid_year");
      const y = Number(s);
      return y < 1800 || y > new Date().getFullYear() + 5 ? fail("year_out_of_range") : {};
    }
    case "academic_year": {
      const m = /^(\d{4})-(\d{4})$/.exec(s);
      return m && Number(m[2]) === Number(m[1]) + 1 ? {} : fail("invalid_academic_year");
    }
    case "date_range": {
      const r = raw as Record<string, unknown>;
      const out: ErrorMap = {};
      const start = typeof r.start === "string" && r.start ? r.start : null;
      const end = typeof r.end === "string" && r.end ? r.end : null;
      if (start) {
        const e = dateError(f, start);
        if (e) out[`${path}.start`] = e;
      }
      if (end) {
        const e = dateError(f, end);
        if (e) out[`${path}.end`] = e;
      }
      if (!start && !out[`${path}.start`]) out[`${path}.start`] = "required";
      if (r.ongoing === true && !f.allowOngoing) out[`${path}.ongoing`] = "ongoing_not_allowed";
      if (r.ongoing === true && end) out[`${path}.end`] = "end_with_ongoing";
      if (start && end && !out[`${path}.end`] && compareDates(end, start) < 0) out[`${path}.end`] = "end_before_start";
      return out;
    }
    case "money": {
      const m = raw as Record<string, unknown>;
      const currency = typeof m.currency === "string" ? m.currency.trim().toUpperCase() : "";
      if (!/^[A-Z]{3}$/.test(currency)) return fail("invalid_currency", `${path}.currency`);
      const amount = String(m.amount ?? "").trim();
      if (!/^\d+(\.\d+)?$/.test(amount)) return fail(amount.startsWith("-") ? "below_min" : "invalid_number", `${path}.amount`);
      return {};
    }
    case "doi":
      return normalizeDoi(s) ? {} : fail("invalid_doi");
    case "isbn":
      return isValidIsbn(s) ? {} : fail("invalid_isbn");
    case "issn":
      return isValidIssn(s) ? {} : fail("invalid_issn");
    case "orcid":
      return isValidOrcid(s) ? {} : fail("invalid_orcid");
    case "ref": {
      if (f.multiple && !Array.isArray(raw)) return fail("invalid_type");
      const allowed = f.allowedCodes;
      if (!allowed) return {};
      const codes = (Array.isArray(raw) ? raw : [raw]).map(String);
      return codes.every((c) => allowed.includes(c)) ? {} : fail("code_not_allowed");
    }
    case "tags":
      return Array.isArray(raw) ? {} : fail("invalid_type");
    case "sdg":
      if (!Array.isArray(raw)) return fail("invalid_type");
      return raw.every((x) => Number.isInteger(Number(x)) && Number(x) >= 1 && Number(x) <= 17) ? {} : fail("invalid_sdg");
    case "contributors": {
      if (!Array.isArray(raw) || raw.length === 0) return fail("required");
      for (let i = 0; i < raw.length; i++) {
        const c = raw[i] as Record<string, unknown> | null;
        if (!c || typeof c.name !== "string" || !c.name.trim()) return fail("required", `${path}[${i}].name`);
        if (typeof c.orcid === "string" && c.orcid.trim() && !isValidOrcid(c.orcid)) {
          return fail("invalid_orcid", `${path}[${i}].orcid`);
        }
      }
      return {};
    }
    case "person":
    case "unit":
    case "file":
      return /^[0-9a-fA-F-]{36}$/.test(s) ? {} : fail("invalid_reference");
    case "repeater": {
      if (!Array.isArray(raw)) return fail("invalid_type");
      const out: ErrorMap = {};
      raw.forEach((item, i) => {
        if (!item || typeof item !== "object") out[`${path}[${i}]`] = "invalid_type";
        else Object.assign(out, validateData(f.fields, item as FormData, `${path}[${i}].`));
      });
      return out;
    }
    default:
      return {};
  }
}

/* ---------------------------------------------------------------- payload */

/**
 * Drops empty values (the server rejects e.g. a translation-less text object as "required") and fixed-value
 * fields (the server fills them; sending nothing can never mismatch).
 */
export function cleanData(fields: readonly FieldDef[], data: FormData): FormData {
  const out: FormData = {};
  for (const f of fields) {
    const v = data[f.key];
    if (isFixed(f) || isEmptyValue(f, v)) continue;
    if (f.type === "localized_text" && v && typeof v === "object") {
      const m: Record<string, unknown> = {};
      for (const [k, x] of Object.entries(v)) {
        if (k === "lang" || k === "translationSource" || (typeof x === "string" && x.trim())) m[k] = x;
      }
      out[f.key] = m;
    } else if (f.type === "repeater" && Array.isArray(v)) {
      out[f.key] = v.map((item) => cleanData(f.fields, (item ?? {}) as FormData));
    } else if (f.type === "contributors" && Array.isArray(v)) {
      out[f.key] = v.map((c) => {
        const row = { ...(c as Record<string, unknown>) };
        if (typeof row.orcid === "string" && !row.orcid.trim()) delete row.orcid;
        if (!row.personId) delete row.personId;
        if (!row.role) delete row.role;
        if (!row.corresponding) delete row.corresponding;
        delete row.order;
        return row;
      });
    } else if (typeof v === "string") {
      out[f.key] = v.trim();
    } else {
      out[f.key] = v;
    }
  }
  return out;
}

/** Ordered rendering groups: fields not listed in a section come first ("main"). */
export function groupFields(schema: FormSchema): { key: string; section: FormSchema["sections"][number] | null; fields: FieldDef[] }[] {
  const byKey = new Map(schema.fields.map((f) => [f.key, f]));
  const listed = new Set(schema.sections.flatMap((s) => s.fields));
  const main = schema.fields.filter((f) => !listed.has(f.key));
  const groups: { key: string; section: FormSchema["sections"][number] | null; fields: FieldDef[] }[] = [];
  if (main.length > 0) groups.push({ key: "__main", section: null, fields: main });
  for (const s of schema.sections) {
    const fields = s.fields.map((k) => byKey.get(k)).filter((f): f is FieldDef => !!f);
    if (fields.length > 0) groups.push({ key: s.key, section: s, fields });
  }
  return groups;
}

/** Errors below a field, with the field's own path stripped ("period.end" → ".end"). */
export function errorsUnder(errors: ErrorMap, path: string): ErrorMap {
  const out: ErrorMap = {};
  for (const [k, v] of Object.entries(errors)) {
    if (k.startsWith(`${path}.`) || k.startsWith(`${path}[`)) out[k.slice(path.length)] = v;
  }
  return out;
}
