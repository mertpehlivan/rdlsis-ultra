// Unit tests for lib/safe-url.ts — run with `pnpm --filter web test` (Node's test runner strips the types).
import assert from "node:assert/strict";
import { test } from "node:test";
import { safeHttpUrl, safeReturnTo } from "./safe-url.ts";

test("safeReturnTo keeps same-site app paths", () => {
  assert.equal(safeReturnTo("/panel"), "/panel");
  assert.equal(safeReturnTo("/panel/admin/users?q=x#top"), "/panel/admin/users?q=x#top");
  assert.equal(safeReturnTo("/"), "/");
  assert.equal(safeReturnTo("/panel/../setup"), "/setup");
});

test("safeReturnTo rejects open-redirect shapes", () => {
  const bad = [
    null,
    undefined,
    "",
    "panel",
    "//evil.com",
    "/\\evil.com",
    "\\\\evil.com",
    "/\t/evil.com",
    "/\n/evil.com",
    "/\r/evil.com",
    "\t//evil.com",
    "/%09/x\u0000",
    "/a\\b",
    "https://evil.com",
    "javascript:alert(1)",
    " /panel",
  ];
  for (const value of bad) assert.equal(safeReturnTo(value), "/panel", JSON.stringify(value));
  assert.equal(safeReturnTo("//evil.com", "/x"), "/x");
});

test("safeHttpUrl accepts http(s) only", () => {
  assert.equal(safeHttpUrl("https://doi.org/10.1/abc"), "https://doi.org/10.1/abc");
  assert.equal(safeHttpUrl("  http://example.org/a b "), "http://example.org/a%20b");
  for (const value of [
    null,
    "",
    "javascript:alert(1)",
    "JaVaScRiPt:alert(1)",
    " javascript:alert(1)",
    "java\tscript:alert(1)",
    "data:text/html,<script>alert(1)</script>",
    "vbscript:x",
    "//evil.com",
    "/relative",
    "ftp://example.org",
    "https://user:pw@example.org",
    "https:\\\\evil.com",
  ]) {
    assert.equal(safeHttpUrl(value), null, JSON.stringify(value));
  }
});
