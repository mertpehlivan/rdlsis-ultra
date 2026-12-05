// Unit tests for lib/public/profile-metrics.ts and the brand colour of lib/color.ts — run with `pnpm --filter web test`.
import assert from "node:assert/strict";
import { test } from "node:test";
import { accentStyle } from "../color.ts";
import { barSources, bestOf, metricValue, sourcesWithData } from "./profile-metrics.ts";

const m = (source, metric, value) => ({ source, metric, value, computed: false, asOf: null });

test("metricValue reads one indicator of one source, numeric strings included", () => {
  const metrics = [m("WOS", "h_index", 12), m("scopus", "h_index", "14"), m("WOS", "i10", null)];
  assert.equal(metricValue(metrics, "WOS", "h_index"), 12);
  assert.equal(metricValue(metrics, "SCOPUS", "h_index"), 14);
  assert.equal(metricValue(metrics, "WOS", "i10"), null);
  assert.equal(metricValue(metrics, "SCHOLAR", "h_index"), null);
});

test("bestOf returns the highest value with its source and never sums sources", () => {
  const metrics = [m("WOS", "citations_total", 300), m("SCHOLAR", "citations_total", 520), m("SCOPUS", "citations_total", 410)];
  assert.deepEqual(bestOf(metrics, "citations_total"), { value: 520, source: "SCHOLAR" });
  assert.equal(bestOf(metrics, "h_index"), null);
});

test("bar always lists WoS, Scopus and Scholar, plus TR Dizin when it has data", () => {
  assert.deepEqual(barSources([]), ["WOS", "SCOPUS", "SCHOLAR"]);
  const metrics = [m("OPENALEX", "works_count", 9), m("TRDIZIN", "works_count", 3), m("WOS", "works_count", 5), m("XYZ", "i10", null)];
  assert.deepEqual(barSources(metrics), ["WOS", "SCOPUS", "SCHOLAR", "TRDIZIN"]);
  assert.deepEqual(sourcesWithData(metrics), ["WOS", "TRDIZIN", "OPENALEX"]);
});

test("brand colour is the configured colour as-is, with a readable foreground", () => {
  const dark = accentStyle("#0e124b");
  assert.equal(dark["--brand"], "#0e124b");
  assert.equal(dark["--brand-fg"], "#ffffff");
  const light = accentStyle("#f5d90a");
  assert.equal(light["--brand"], "#f5d90a");
  assert.equal(light["--brand-fg"], "#111214");
  assert.equal(accentStyle(null)["--brand"], "#1d4f91");
});
