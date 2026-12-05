// Unit tests for lib/backup-time.ts — run with `pnpm --filter web test` (Node's test runner strips the types).
import assert from "node:assert/strict";
import { test } from "node:test";
import {
  checkTarget,
  formatCountdown,
  opsDownloadHref,
  parseLocalInputValue,
  restoreWindow,
  toLocalInputValue,
} from "./backup-time.ts";

test("local input values round-trip in the browser's zone", () => {
  const d = new Date(2026, 11, 4, 9, 5, 7);
  assert.equal(toLocalInputValue(d), "2026-12-04T09:05:07");
  assert.equal(parseLocalInputValue("2026-12-04T09:05:07")?.getTime(), d.getTime());
  assert.equal(parseLocalInputValue("2026-12-04T09:05")?.getTime(), new Date(2026, 11, 4, 9, 5, 0).getTime());
});

test("bounds round outward to whole seconds", () => {
  const d = new Date(2026, 11, 4, 9, 5, 7, 400);
  assert.equal(toLocalInputValue(d, "ceil"), "2026-12-04T09:05:08");
  assert.equal(toLocalInputValue(d, "floor"), "2026-12-04T09:05:07");
});

test("malformed local values are rejected", () => {
  for (const v of ["", "2026-12-04", "2026-02-30T10:00", "yesterday", "2026-12-04T25:00"]) {
    assert.equal(parseLocalInputValue(v), null, v);
  }
});

test("restore window: completedAt to newest WAL, now as fallback", () => {
  const now = Date.parse("2026-12-04T12:00:00Z");
  const w = restoreWindow("2026-12-04T02:10:00Z", "2026-12-04T02:00:00Z", "2026-12-04T11:58:00Z", now);
  assert.equal(w.min?.toISOString(), "2026-12-04T02:10:00.000Z");
  assert.equal(w.max.toISOString(), "2026-12-04T11:58:00.000Z");
  assert.equal(w.maxIsNow, false);
  assert.equal(w.possible, true);

  const old = restoreWindow(null, "2026-12-04T02:00:00Z", null, now);
  assert.equal(old.min?.toISOString(), "2026-12-04T02:00:00.000Z");
  assert.equal(old.max.getTime(), now);
  assert.equal(old.maxIsNow, true);

  const noWal = restoreWindow("2026-12-04T02:10:00Z", null, "2026-12-04T01:00:00Z", now);
  assert.equal(noWal.possible, false);
});

test("targets are checked against the window", () => {
  const now = Date.parse("2026-12-04T12:00:00Z");
  const w = restoreWindow("2026-12-04T02:10:00Z", null, "2026-12-04T11:58:00Z", now);
  assert.equal(checkTarget(null, w), "missing");
  assert.equal(checkTarget(new Date("2026-12-04T02:09:59Z"), w), "before");
  assert.equal(checkTarget(new Date("2026-12-04T11:58:01Z"), w), "after");
  assert.equal(checkTarget(new Date("2026-12-04T06:00:00Z"), w), "ok");
});

test("countdown is minutes:seconds and never negative", () => {
  assert.equal(formatCountdown(15 * 60 * 1000), "15:00");
  assert.equal(formatCountdown(65_500), "1:05");
  assert.equal(formatCountdown(-1), "0:00");
});

test("download links must be same-origin ops-download paths", () => {
  const origin = "https://rdl.example.edu.tr";
  assert.equal(opsDownloadHref("/api/v1/ops-download/abc_DEF-123.x", origin), "/api/v1/ops-download/abc_DEF-123.x");
  assert.equal(opsDownloadHref(`${origin}/api/v1/ops-download/tok`, origin), "/api/v1/ops-download/tok");
  for (const bad of [
    null,
    "",
    "https://evil.example/api/v1/ops-download/tok",
    "//evil.example/api/v1/ops-download/tok",
    "/api/v1/ops-download/",
    "/api/v1/ops-download/a/../../admin",
    "/api/v1/ops-download/tok?x=1",
    "javascript:alert(1)",
    "/api/v1/admin/ops/backups",
  ]) {
    assert.equal(opsDownloadHref(bad, origin), null, String(bad));
  }
});
