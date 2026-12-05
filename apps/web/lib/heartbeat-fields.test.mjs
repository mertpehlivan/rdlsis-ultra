// Unit tests for lib/heartbeat-fields.ts — run with `pnpm --filter web test` (Node's test runner strips the types).
// K28 acceptance on the web side: the SHARED heartbeat schema (agent/internal/heartbeat/schema/heartbeat.v1.json, the
// same file the agent, the API and the fleet board use) has no free-text field, and every field it can carry has an
// explanation in all three languages, so "Şu bilgiler gönderiliyor" stays complete when the schema changes.
import assert from "node:assert/strict";
import { readFileSync } from "node:fs";
import { test } from "node:test";
import {
  AGENT_STATES,
  FLEET_ERROR_CODES,
  HEARTBEAT_FIELDS,
  SEND_RESULTS,
  fieldSection,
  freeTextViolations,
  isKnownFleetError,
  jsonLiteral,
  payloadLeaves,
  resultTone,
  schemaLeafPaths,
  valueAt,
} from "./heartbeat-fields.ts";

const repo = new URL("../../../", import.meta.url);
const schema = JSON.parse(readFileSync(new URL("agent/internal/heartbeat/schema/heartbeat.v1.json", repo), "utf8"));
const messages = Object.fromEntries(
  ["tr", "en", "az"].map((l) => [l, JSON.parse(readFileSync(new URL(`packages/i18n/messages/${l}.json`, repo), "utf8"))]),
);

const at = (obj, path) => path.split(".").reduce((o, k) => (o && typeof o === "object" ? o[k] : undefined), obj);

const SAMPLE = {
  schema: "rdlultra.heartbeat/v1",
  installationId: "5b0f7c1e-1111-4222-8333-944455556666",
  sentAt: "2026-12-05T03:00:00Z",
  release: { version: "0.2.0", agentVersion: "0.2.0", channel: "stable", updatePending: false },
  components: { api: "healthy", web: "healthy", postgres: "healthy", valkey: "healthy", s3: "running", caddy: "running", agent: "healthy" },
  tls: { mode: "acme", certDaysLeft: 61 },
  backup: { lastSuccessAgeHours: 12, lastDrillAgeDays: null, offsiteConfigured: true },
  disk: { usedPercent: 41 },
  settings: { version: 3 },
  hardening: { pass: 23, warn: 2, fail: 1 },
  import: { sessionOpen: false },
};

test("the shared schema has no free-text field (every object closed, strings enumerated or fixed formats)", () => {
  assert.deepEqual(freeTextViolations(schema), []);
  // the walk really reaches the nested string fields
  assert.ok(schemaLeafPaths(schema).filter((p) => p.startsWith("components.")).length === 7);
});

test("the K28 rules catch an open object, a free string, an unbounded number and an array", () => {
  const leaky = structuredClone(schema);
  leaky.properties.tls.additionalProperties = true;
  leaky.properties.release.properties.note = { type: "string" };
  leaky.properties.release.required.push("note");
  leaky.properties.disk.properties.usedPercent = { type: "integer" };
  leaky.properties.import.properties.sources = { type: "array" };
  leaky.properties.import.required.push("sources");
  leaky.properties.installationId.pattern = "^.*$";
  const v = freeTextViolations(leaky);
  for (const p of ["$.tls", "$.release.note", "$.disk.usedPercent", "$.import.sources", "$.installationId"]) {
    assert.ok(
      v.some((x) => x.startsWith(`${p}:`)),
      `${p} not reported: ${v.join("; ")}`,
    );
  }
});

test("the displayed field list equals the schema's leaves, in a stable order", () => {
  assert.deepEqual([...HEARTBEAT_FIELDS].sort(), schemaLeafPaths(schema).sort());
  assert.equal(new Set(HEARTBEAT_FIELDS).size, HEARTBEAT_FIELDS.length);
});

test("every schema leaf has a label and an explanation in tr, en and az", () => {
  for (const path of schemaLeafPaths(schema)) {
    for (const [l, m] of Object.entries(messages)) {
      for (const part of ["label", "help"]) {
        const v = at(m, `system.fleet.fields.${path}.${part}`);
        assert.equal(typeof v, "string", `${l}: system.fleet.fields.${path}.${part} is missing`);
        assert.ok(v.trim().length > 0, `${l}: system.fleet.fields.${path}.${part} is empty`);
      }
    }
  }
  for (const section of new Set(HEARTBEAT_FIELDS.map(fieldSection))) {
    for (const [l, m] of Object.entries(messages)) {
      assert.equal(typeof at(m, `system.fleet.sections.${section}`), "string", `${l}: section ${section}`);
    }
  }
});

test("result codes, agent states and send results have texts in every language", () => {
  for (const [l, m] of Object.entries(messages)) {
    for (const c of FLEET_ERROR_CODES) assert.equal(typeof at(m, `system.fleet.errors.${c}`), "string", `${l}: errors.${c}`);
    for (const s of AGENT_STATES) {
      assert.equal(typeof at(m, `system.fleet.agentState.${s}.label`), "string", `${l}: agentState.${s}.label`);
      assert.equal(typeof at(m, `system.fleet.agentState.${s}.help`), "string", `${l}: agentState.${s}.help`);
    }
    for (const r of SEND_RESULTS) assert.equal(typeof at(m, `system.fleet.result.${r}`), "string", `${l}: result.${r}`);
  }
  assert.ok(isKnownFleetError("key_mismatch"));
  assert.ok(!isKnownFleetError("something_else"));
  assert.ok(!isKnownFleetError(null));
  assert.equal(resultTone("accepted"), "success");
  assert.equal(resultTone("refused"), "danger");
  assert.equal(resultTone("failed"), "warning");
});

test("values are read by path; a null parent gives null, a missing path undefined", () => {
  assert.equal(valueAt(SAMPLE, "tls.certDaysLeft"), 61);
  assert.equal(valueAt(SAMPLE, "backup.lastDrillAgeDays"), null);
  assert.equal(valueAt({ ...SAMPLE, hardening: null }, "hardening.fail"), null);
  assert.equal(valueAt(SAMPLE, "nope.x"), undefined);
  assert.equal(valueAt(null, "schema"), null);
  assert.equal(jsonLiteral("stable"), '"stable"');
  assert.equal(jsonLiteral(null), "null");
  assert.equal(jsonLiteral(false), "false");
  assert.equal(jsonLiteral(undefined), "–");
  assert.equal(fieldSection("schema"), "envelope");
  assert.equal(fieldSection("release.version"), "release");
});

test("payload leaves of a real payload equal the displayed fields", () => {
  assert.deepEqual(payloadLeaves(SAMPLE).sort(), [...HEARTBEAT_FIELDS].sort());
  assert.ok(payloadLeaves({ ...SAMPLE, hardening: null }).includes("hardening"));
  assert.deepEqual(payloadLeaves(null), []);
});
