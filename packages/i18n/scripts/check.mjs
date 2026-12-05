#!/usr/bin/env node
/**
 * Message catalogue gate (PLAN §9.6). Fails (exit 1) when:
 *  - a key is missing in a locale, or a locale has extra keys, or shapes differ
 *  - a value is empty
 *  - a value has an unquoted "<" that is not a balanced rich-text tag (next-intl INVALID_TAG at runtime)
 *  - ICU arguments differ between locales ({name}, {count, plural, …})
 *  - a forbidden glossary variant appears (e.g. "alıntı" instead of "atıf")
 *  - a style rule word appears (e.g. Turkish function words in Azerbaijani)
 *  - an Azerbaijani string is a verbatim copy of the Turkish one
 *  - the glossary itself is malformed
 */
import { readFileSync } from "node:fs";
import { dirname, join } from "node:path";
import { fileURLToPath } from "node:url";

const root = join(dirname(fileURLToPath(import.meta.url)), "..");
const LOCALES = ["tr", "en", "az"];
const REFERENCE = "tr";
/** Keys whose values are legitimately identical across locales (native names, brand). */
const SAME_VALUE_ALLOWED = [/^locale\./, /^common\.appName$/];

const errors = [];
const warn = [];
const fail = (msg) => errors.push(msg);

function load(file) {
  try {
    return JSON.parse(readFileSync(join(root, file), "utf8"));
  } catch (e) {
    fail(`${file}: cannot be parsed (${e.message})`);
    return null;
  }
}

function flatten(obj, prefix = "", out = new Map(), file = "") {
  for (const [k, v] of Object.entries(obj)) {
    const key = prefix ? `${prefix}.${k}` : k;
    if (k.includes(".")) fail(`${file}: key "${key}" contains a dot (dots are namespace separators)`);
    if (v !== null && typeof v === "object" && !Array.isArray(v)) {
      flatten(v, key, out, file);
    } else if (typeof v === "string") {
      out.set(key, v);
    } else {
      fail(`${file}: "${key}" must be a string or an object, found ${Array.isArray(v) ? "array" : typeof v}`);
    }
  }
  return out;
}

/** Top-level ICU argument names: {name} and {name, plural|select|selectordinal|number|date|time, …}. */
function icuArguments(message) {
  const names = new Set();
  const re = /([^\s{}]*)\s*\{\s*([A-Za-z_]\w*)\s*(?=[,}])/g;
  for (const m of message.matchAll(re)) {
    // "one {Item}" is a plural branch body, not an argument.
    if (/^(=\d+|zero|one|two|few|many|other)$/.test(m[1])) continue;
    names.add(m[2]);
  }
  return [...names].sort().join(",");
}

/** Text with ICU argument tokens removed (plural/select bodies keep their prose). */
function prose(message) {
  return message
    .replace(/\{\s*\w+\s*\}/g, " ")
    .replace(/\{\s*\w+\s*,\s*(plural|select|selectordinal)\s*,/g, " ")
    .replace(/(=\d+|zero|one|two|few|many|other)\s*\{/g, " ")
    .replace(/[{}#]/g, " ");
}

/**
 * Rich-text tags: next-intl parses every unquoted "<" as a tag, so a literal one (e.g. an e-mail example
 * "Name <a@b.c>") must be ICU-quoted ('<a@b.c>'). Returns a problem description or null.
 */
function tagProblem(message) {
  // ICU quoting: '' is a literal apostrophe; a ' before a special character quotes up to the next lone '.
  const text = message.replace(/''/g, "").replace(/'[{}<>#|][^']*'/g, "");
  const stack = [];
  // Like the ICU parser, only "<" followed by a letter or "/" opens a tag ("< {n}" and "<{n}" are literal).
  for (const m of text.matchAll(/<(?=[A-Za-z/])[^>]*>?/g)) {
    const tag = /^<(\/?)([A-Za-z][\w-]*)>$/.exec(m[0]);
    if (!tag) return `"${m[0]}" is not a tag; quote a literal "<" as '<…>'`;
    if (!tag[1]) stack.push(tag[2]);
    else if (stack.pop() !== tag[2]) return `closing tag </${tag[2]}> does not match`;
  }
  return stack.length ? `tag <${stack[stack.length - 1]}> is not closed` : null;
}

const escape = (s) => s.replace(/[.*+?^${}()|[\]\\]/g, "\\$&");
const lower = (s, locale) => s.toLocaleLowerCase(locale);

/* ---------- load ---------- */
const catalogues = {};
for (const l of LOCALES) {
  const json = load(`messages/${l}.json`);
  if (json) catalogues[l] = flatten(json, "", new Map(), `messages/${l}.json`);
}
const glossary = load("glossary.json");

/* ---------- keys, shapes, empties, ICU arguments ---------- */
if (Object.keys(catalogues).length === LOCALES.length) {
  const all = new Set(LOCALES.flatMap((l) => [...catalogues[l].keys()]));
  for (const key of [...all].sort()) {
    const inReference = catalogues[REFERENCE].has(key);
    for (const l of LOCALES) {
      if (inReference && !catalogues[l].has(key)) fail(`messages/${l}.json: missing key "${key}"`);
      if (!inReference && catalogues[l].has(key)) fail(`messages/${l}.json: extra key "${key}" (not in ${REFERENCE}.json)`);
    }
  }
  for (const l of LOCALES) {
    for (const [key, value] of catalogues[l]) {
      if (value.trim() === "") fail(`messages/${l}.json: empty value for "${key}"`);
      const tags = tagProblem(value);
      if (tags) fail(`messages/${l}.json: "${key}": ${tags}`);
      const ref = catalogues[REFERENCE].get(key);
      if (ref !== undefined && l !== REFERENCE && icuArguments(ref) !== icuArguments(value)) {
        fail(
          `messages/${l}.json: "${key}" uses arguments [${icuArguments(value)}] but ${REFERENCE} uses [${icuArguments(ref)}]`,
        );
      }
    }
  }

  /* ---------- Azerbaijani must not be a Turkish copy ---------- */
  for (const [key, az] of catalogues.az) {
    const tr = catalogues.tr.get(key);
    if (tr === undefined || SAME_VALUE_ALLOWED.some((re) => re.test(key))) continue;
    const words = prose(az).match(/\p{L}+/gu) ?? [];
    if (az === tr && words.length >= 2) fail(`messages/az.json: "${key}" is identical to the Turkish text`);
  }
}

/* ---------- glossary structure ---------- */
if (glossary) {
  if (!Array.isArray(glossary.terms)) fail("glossary.json: `terms` must be an array");
  const ids = new Set();
  for (const term of glossary.terms ?? []) {
    if (!term.id) fail("glossary.json: a term has no id");
    if (ids.has(term.id)) fail(`glossary.json: duplicate id "${term.id}"`);
    ids.add(term.id);
    for (const l of LOCALES) {
      const entry = term[l];
      if (entry === null) {
        if (!term.note) fail(`glossary.json: "${term.id}" has no ${l} term and no note explaining why`);
        continue;
      }
      if (!entry || typeof entry.term !== "string" || !entry.term.trim()) {
        fail(`glossary.json: "${term.id}" lacks a canonical ${l} term`);
      }
      for (const f of entry?.forbidden ?? []) {
        if (lower(f, l) === lower(entry.term, l)) fail(`glossary.json: "${term.id}" forbids its own ${l} term`);
      }
    }
  }
  if ((glossary.terms ?? []).length < 30) warn.push(`glossary.json: only ${glossary.terms.length} terms (target ≥ 30)`);
}

/* ---------- forbidden variants and style rules ---------- */
if (glossary && Object.keys(catalogues).length === LOCALES.length) {
  for (const l of LOCALES) {
    const rules = [];
    for (const term of glossary.terms ?? []) {
      const entry = term[l];
      if (!entry) continue;
      for (const variant of entry.forbidden ?? []) {
        rules.push({
          kind: "glossary",
          id: term.id,
          variant,
          canonical: entry.term,
          allow: entry.allow ?? [],
          re: new RegExp(`(?<![\\p{L}\\p{N}])${escape(lower(variant, l))}`, "u"),
        });
      }
    }
    for (const word of glossary.styleRules?.[l]?.forbiddenWords ?? []) {
      rules.push({
        kind: "style",
        variant: word,
        allow: [],
        re: new RegExp(`(?<![\\p{L}\\p{N}])${escape(lower(word, l))}(?![\\p{L}\\p{N}])`, "u"),
      });
    }
    for (const [key, value] of catalogues[l]) {
      for (const rule of rules) {
        let text = prose(value);
        for (const phrase of rule.allow) text = text.split(phrase).join(" ");
        if (rule.re.test(lower(text, l))) {
          fail(
            rule.kind === "glossary"
              ? `messages/${l}.json: "${key}" uses "${rule.variant}"; use "${rule.canonical}" (glossary: ${rule.id})`
              : `messages/${l}.json: "${key}" contains "${rule.variant}" (style rule for ${l})`,
          );
        }
      }
    }
  }
}

/* ---------- report ---------- */
for (const w of warn) console.warn(`warning: ${w}`);
if (errors.length > 0) {
  for (const e of errors) console.error(`✗ ${e}`);
  console.error(`\ni18n check failed: ${errors.length} problem(s).`);
  process.exit(1);
}
const counts = LOCALES.map((l) => `${l}=${catalogues[l]?.size ?? 0}`).join(" ");
console.log(`✓ i18n check passed (${counts} messages, ${glossary?.terms?.length ?? 0} glossary terms).`);
