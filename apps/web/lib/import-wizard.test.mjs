// Unit tests for lib/import-wizard.ts — run with `pnpm --filter web test` (Node's test runner strips the types).
import assert from "node:assert/strict";
import { test } from "node:test";
import {
  SKIP,
  canStartSession,
  codeMapDecisions,
  codeMapDirty,
  currentStep,
  differingRows,
  gapKey,
  issueHref,
  jobActive,
  optionLabel,
  reachableSteps,
  shortId,
  sourceProblems,
  topCodes,
  total,
  undecidedCount,
  unexplainedOf,
  uploadProblem,
} from "./import-wizard.ts";

const FORM = {
  kind: "connection",
  host: "db.example.edu.tr",
  port: "5432",
  database: "rdlsis",
  username: "readonly",
  password: "secret",
  tls: "require",
  caPem: "",
};

test("the wizard opens the step of the session state", () => {
  assert.equal(currentStep("DRAFT"), "source");
  assert.equal(currentStep("SNAPSHOT_READY"), "preflight");
  assert.equal(currentStep("PLANNED"), "plan");
  assert.equal(currentStep("PLANNED", true), "approve");
  assert.equal(currentStep("APPROVAL_PENDING"), "approve");
  assert.equal(currentStep("MIGRATING"), "migrate");
  assert.equal(currentStep("MIGRATE_FAILED"), "migrate");
  assert.equal(currentStep("MIGRATED"), "report");
  assert.equal(currentStep("ROLLED_BACK"), "report");
});

test("reachable steps end at the furthest step; preflight is always open", () => {
  assert.deepEqual(reachableSteps("DRAFT"), ["source", "preflight"]);
  assert.deepEqual(reachableSteps("SNAPSHOT_READY"), ["source", "preflight", "plan"]);
  assert.deepEqual(reachableSteps("PLANNED"), ["source", "preflight", "plan", "approve"]);
  assert.deepEqual(reachableSteps("MIGRATED"), ["source", "preflight", "plan", "approve", "migrate", "report"]);
  assert.deepEqual(reachableSteps("SOMETHING_NEW"), ["source", "preflight"]);
});

test("a new session needs no open one", () => {
  assert.equal(canStartSession(null), true);
  assert.equal(canStartSession("CLOSED"), true);
  assert.equal(canStartSession("MIGRATED"), false);
  assert.equal(canStartSession("DRAFT"), false);
});

test("job activity ignores approvals and terminal states", () => {
  assert.equal(jobActive("RUNNING"), true);
  assert.equal(jobActive("QUEUED"), true);
  assert.equal(jobActive("PENDING_APPROVAL"), false);
  assert.equal(jobActive("SUCCEEDED"), false);
  assert.equal(jobActive("SUBMIT_FAILED"), false);
  assert.equal(jobActive(null), false);
});

test("connection form checks", () => {
  assert.deepEqual(sourceProblems(FORM, false), {});
  assert.deepEqual(sourceProblems({ ...FORM, kind: "upload", host: "" }, false), {});
  assert.deepEqual(sourceProblems({ ...FORM, password: "" }, false), { password: "required" });
  assert.deepEqual(sourceProblems({ ...FORM, password: "" }, true), {});
  assert.equal(sourceProblems({ ...FORM, host: "" }, false).host, "required");
  assert.equal(sourceProblems({ ...FORM, host: "bad host" }, false).host, "invalid");
  assert.equal(sourceProblems({ ...FORM, host: "10.0.0.5" }, false).host, undefined);
  assert.equal(sourceProblems({ ...FORM, host: "::1" }, false).host, undefined);
  assert.equal(sourceProblems({ ...FORM, port: "0" }, false).port, "invalid");
  assert.equal(sourceProblems({ ...FORM, port: "65536" }, false).port, "invalid");
  assert.equal(sourceProblems({ ...FORM, port: "54a" }, false).port, "invalid");
  assert.equal(sourceProblems({ ...FORM, database: "my db" }, false).database, "invalid");
  assert.equal(sourceProblems({ ...FORM, caPem: "nope" }, false).caPem, "invalid");
  assert.equal(
    sourceProblems({ ...FORM, caPem: "-----BEGIN CERTIFICATE-----\nMIIB\n-----END CERTIFICATE-----\n" }, false).caPem,
    undefined,
  );
});

test("upload size against the limit", () => {
  assert.equal(uploadProblem(undefined, 10), "required");
  assert.equal(uploadProblem(0, 10), "empty");
  assert.equal(uploadProblem(11, 10), "too_large");
  assert.equal(uploadProblem(10, 10), null);
  assert.equal(uploadProblem(10_000, null), null);
});

test("code-map decisions lay picks over the stored choices", () => {
  const entries = [
    { domain: "staff_position", value: "Uzman", occurrences: 2, issueCode: "X", code: null, skip: false },
    { domain: "staff_position", value: "Okutman", occurrences: 1, issueCode: "X", code: "inst:lecturer", skip: false },
    { domain: "degree", value: "Diğer", occurrences: 4, issueCode: "Y", code: null, skip: true },
  ];
  assert.deepEqual(codeMapDecisions(entries, {}), [
    { domain: "staff_position", value: "Okutman", code: "inst:lecturer" },
    { domain: "degree", value: "Diğer", skip: true },
  ]);
  const picks = { [gapKey(entries[0])]: "inst:specialist", [gapKey(entries[2])]: "" };
  assert.deepEqual(codeMapDecisions(entries, picks), [
    { domain: "staff_position", value: "Uzman", code: "inst:specialist" },
    { domain: "staff_position", value: "Okutman", code: "inst:lecturer" },
  ]);
  assert.equal(codeMapDirty(entries, {}), false);
  assert.equal(codeMapDirty(entries, { [gapKey(entries[1])]: "inst:lecturer" }), false);
  assert.equal(codeMapDirty(entries, { [gapKey(entries[1])]: SKIP }), true);
  assert.equal(undecidedCount(entries, {}), 1);
  assert.equal(undecidedCount(entries, picks), 1);
});

test("difference rows: only differences, largest first; unexplained remainder", () => {
  const rows = [
    { metric: "people.persons", dimension: "", rdl: 7, ultra: 7, reasons: {} },
    { metric: "records.total", dimension: "", rdl: 20, ultra: 17, reasons: { DROPPED: 2 } },
    { metric: "units.total", dimension: "", rdl: 8, ultra: 9, reasons: { ACCOUNT_ONLY: 1 } },
  ];
  assert.deepEqual(
    differingRows(rows).map((r) => r.metric),
    ["records.total", "units.total"],
  );
  assert.equal(unexplainedOf(rows[1]), 1);
  assert.equal(unexplainedOf(rows[2]), 0);
  assert.deepEqual(differingRows(null), []);
});

test("top codes, totals, option labels, short ids", () => {
  const byCode = [
    { code: "B", count: 2 },
    { code: "A", count: 2 },
    { code: "C", count: 9 },
  ];
  assert.deepEqual(
    topCodes(byCode, 2).map((c) => c.code),
    ["C", "A"],
  );
  assert.equal(total({ UNMAPPABLE: 2, INFO: 3, x: "no" }), 5);
  assert.equal(total(null), 0);
  assert.equal(optionLabel({ tr: "Uzman", en: "Specialist" }, "en", "inst:s"), "Specialist");
  assert.equal(optionLabel({ tr: "Uzman" }, "az", "inst:s"), "Uzman");
  assert.equal(optionLabel({}, "az", "inst:s"), "inst:s");
  assert.equal(shortId("1a2b3c4d-0000-4000-8000-000000000000"), "1a2b3c4d");
});

test("issue links point at real admin pages", () => {
  assert.equal(issueHref({ kind: "person", id: "p1" }), "/panel/admin/people/p1");
  assert.equal(issueHref({ kind: "record", id: "r1", personId: "p1" }), "/panel/admin/people/p1/cv");
  assert.equal(issueHref({ kind: "record", id: "r1" }), null);
  assert.equal(issueHref({ kind: "unit", id: "u1" }), "/panel/admin/units");
  assert.equal(issueHref({ kind: "account", id: "a1" }), "/panel/admin/users");
  assert.equal(issueHref({ kind: "unknown", id: "x" }), null);
  assert.equal(issueHref(null), null);
});
