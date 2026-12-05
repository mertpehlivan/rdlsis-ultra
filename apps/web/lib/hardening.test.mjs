// Unit tests for lib/hardening.ts — run with `pnpm --filter web test` (Node's test runner strips the types).
import assert from "node:assert/strict";
import { readFileSync } from "node:fs";
import { test } from "node:test";
import {
  HARDENING_CATEGORIES,
  HARDENING_CHECK_IDS,
  artifactAvailable,
  groupChecks,
  hostFactsStale,
  isKnownCheck,
  passphraseLength,
  passphraseProblem,
  passphraseStrength,
  sortChecks,
  statusRank,
} from "./hardening.ts";

const c = (id, category, status) => ({ id, category, status });

test("status rank orders fail, warn, skip, pass, then unknown", () => {
  assert.deepEqual(["pass", "fail", "weird", "skip", "warn"].sort((a, b) => statusRank(a) - statusRank(b)), [
    "fail",
    "warn",
    "skip",
    "pass",
    "weird",
  ]);
  assert.equal(statusRank(null), 4);
});

test("checks are sorted by severity, then by catalogue position", () => {
  const sorted = sortChecks([c("hsts", "tls", "pass"), c("tls", "tls", "pass"), c("disk", "host", "warn"), c("zzz", "x", "fail")]);
  assert.deepEqual(
    sorted.map((x) => x.id),
    ["zzz", "disk", "tls", "hsts"],
  );
});

test("groups with failures come first; equally severe groups keep the category order", () => {
  const groups = groupChecks([
    c("tls", "tls", "pass"),
    c("ssh", "host", "skip"),
    c("backup_fresh", "backup", "warn"),
    c("restore_drill", "backup", "fail"),
    c("four_eyes", "access", "pass"),
    c("disk", "host", "warn"),
  ]);
  assert.deepEqual(
    groups.map((g) => g.category),
    ["backup", "host", "access", "tls"],
  );
  assert.deepEqual(
    groups[0].checks.map((x) => x.id),
    ["restore_drill", "backup_fresh"],
  );
  assert.deepEqual(
    groups[1].checks.map((x) => x.id),
    ["disk", "ssh"],
  );
});

test("host facts are stale when missing, unreadable or older than eight days", () => {
  const now = Date.parse("2026-12-05T12:00:00Z");
  assert.equal(hostFactsStale(null, now), true);
  assert.equal(hostFactsStale("not a date", now), true);
  assert.equal(hostFactsStale("2026-11-28T12:00:00Z", now), false);
  assert.equal(hostFactsStale("2026-11-27T11:00:00Z", now), true);
});

test("passphrase rules follow the API: trimmed code points, 1024 bytes, repetition", () => {
  assert.equal(passphraseProblem("", ""), "required");
  assert.equal(passphraseProblem("  uzun bir parola ", "  uzun bir parola "), null);
  assert.equal(passphraseLength("  çğüşöıİ12345  "), 12);
  assert.equal(passphraseProblem("abcdefghijk", "abcdefghijk"), "short");
  assert.equal(passphraseProblem("abcdefghijkl", "abcdefghijkl", 16), "short");
  assert.equal(passphraseProblem("ş".repeat(600), "ş".repeat(600)), "long");
  assert.equal(passphraseProblem("abcdefghijklm", "abcdefghijkln"), "mismatch");
});

test("passphrase strength is a hint by length and variety", () => {
  assert.equal(passphraseStrength(""), "empty");
  assert.equal(passphraseStrength("short"), "weak");
  assert.equal(passphraseStrength("aaaaaaaaaaaaaaaa"), "weak");
  assert.equal(passphraseStrength("correcthorsebat"), "fair");
  assert.equal(passphraseStrength("correct horse battery"), "good");
  assert.equal(passphraseStrength("Correct-horse-battery-staple-9"), "strong");
});

test("artifacts are available for their time to live", () => {
  const now = Date.parse("2026-12-05T12:00:00Z");
  assert.equal(artifactAvailable("2026-12-05T00:00:00Z", 24, now), true);
  assert.equal(artifactAvailable("2026-12-04T11:00:00Z", 24, now), false);
  assert.equal(artifactAvailable(null, 24, now), false);
});

test("every known check and category has texts in every locale", () => {
  for (const locale of ["tr", "en", "az"]) {
    const url = new URL(`../../../packages/i18n/messages/${locale}.json`, import.meta.url);
    const h = JSON.parse(readFileSync(url, "utf8")).system.hardening;
    for (const id of HARDENING_CHECK_IDS) {
      assert.ok(h.check[id]?.title, `${locale}: system.hardening.check.${id}.title`);
      assert.ok(h.check[id]?.fix, `${locale}: system.hardening.check.${id}.fix`);
    }
    for (const cat of HARDENING_CATEGORIES) assert.ok(h.category[cat], `${locale}: system.hardening.category.${cat}`);
  }
  assert.equal(isKnownCheck("kek_offsite"), true);
  assert.equal(isKnownCheck("nope"), false);
});
