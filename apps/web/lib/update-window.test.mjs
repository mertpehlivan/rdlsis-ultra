// Unit tests for lib/update-window.ts — run with `pnpm --filter web test` (Node's test runner strips the types).
import assert from "node:assert/strict";
import { test } from "node:test";
import { compareVersions, hostActionKey, isIanaZone, isWindowStart, parseWindowMinutes, pickNotes } from "./update-window.ts";

test("window start is HH:MM on a 24-hour clock", () => {
  for (const v of ["00:00", "03:00", "23:59", " 09:30 "]) assert.equal(isWindowStart(v), true, v);
  for (const v of ["", "3:00", "24:00", "12:60", "03:00:00", "03.00"]) assert.equal(isWindowStart(v), false, v);
});

test("window length is 30–360 whole minutes", () => {
  assert.equal(parseWindowMinutes("30"), 30);
  assert.equal(parseWindowMinutes(" 360 "), 360);
  for (const v of ["29", "361", "", "60.5", "-60", "1e2"]) assert.equal(parseWindowMinutes(v), null, v);
});

test("time zones must be IANA regions (or UTC), never fixed offsets", () => {
  for (const v of ["Europe/Istanbul", "Asia/Baku", "America/Argentina/Buenos_Aires", "UTC"]) assert.equal(isIanaZone(v), true, v);
  for (const v of ["", "+03:00", "GMT+3", "EST", "Mars/Base", "Europe/", "x".repeat(65)]) assert.equal(isIanaZone(v), false, v);
});

test("notes come in the UI language, then English, then any language", () => {
  const notes = { tr: "Türkçe", en: "English", az: "" };
  assert.deepEqual(pickNotes(notes, "tr"), { text: "Türkçe", lang: "tr", fallback: false });
  assert.deepEqual(pickNotes(notes, "az"), { text: "English", lang: "en", fallback: true });
  assert.deepEqual(pickNotes({ tr: "yalnız", en: " " }, "en"), { text: "yalnız", lang: "tr", fallback: true });
  assert.deepEqual(pickNotes(null, "en"), { text: "", lang: null, fallback: false });
});

test("versions compare numerically", () => {
  assert.equal(compareVersions("1.10.0", "1.9.9"), 1);
  assert.equal(compareVersions("0.2.0", "0.2.0"), 0);
  assert.equal(compareVersions("0.2.0", "0.10.0"), -1);
  assert.equal(compareVersions("x", "0.1.0"), -1);
});

test("host actions map to message keys; unknown ones are kept as text", () => {
  assert.equal(hostActionKey("socket-proxy-policy"), "socketProxyPolicy");
  assert.equal(hostActionKey("socket-proxy-image"), "socketProxyImage");
  assert.equal(hostActionKey("something-else"), null);
});
