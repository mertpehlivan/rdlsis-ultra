// Unit tests for lib/config-settings.ts — run with `pnpm --filter web test` (Node's test runner strips the types).
import assert from "node:assert/strict";
import { test } from "node:test";
import {
  classifyDiffLine,
  diffLines,
  diffStats,
  groupProblems,
  invalidSettingsErrors,
  isDnsName,
  isIpOrCidr,
  isMailFrom,
  isPemCertificates,
  isSha256Hex,
  memoryProblem,
  normalizeProblemField,
  parseCpus,
  rollbackCause,
  sameJson,
  siteOrigin,
  toInfraDocument,
  toInfraForm,
  validateInfra,
  validateSiteTls,
} from "./config-settings.ts";

const DEFAULTS = {
  site: { domain: "", additionalDomains: [], ipAccess: false },
  tls: {
    mode: "internal",
    acmeEmail: "",
    acmeCa: "letsencrypt",
    acmeDirectory: "",
    acmeCaRoot: "",
    trustedProxies: [],
    customCertSha256: "",
    customCaRoot: "",
  },
  proxy: { httpProxy: "", noProxy: "" },
  backup: { time: "02:30", retentionDays: 35 },
  resources: {
    postgres: { memory: "4g", cpus: 2 },
    api: { memory: "2g", cpus: 2 },
    web: { memory: "1g", cpus: 1 },
    valkey: { memory: "768m", cpus: 1 },
    s3: { memory: "1g", cpus: 1 },
    caddy: { memory: "512m", cpus: 1 },
    backup: { memory: "1g", cpus: 1 },
  },
};

const DOC = {
  site: { domain: "arastirma.example.edu.tr", additionalDomains: ["www.arastirma.example.edu.tr"], ipAccess: false },
  tls: {
    mode: "acme",
    acmeEmail: "bilgiislem@example.edu.tr",
    acmeCa: "letsencrypt",
    acmeDirectory: "",
    acmeCaRoot: "",
    trustedProxies: [],
    customCertSha256: "",
    customCaRoot: "",
  },
  proxy: { httpProxy: "", noProxy: "" },
  backup: { time: "02:30", retentionDays: 35 },
  resources: DEFAULTS.resources,
};

test("DNS names follow the §5.5 rule", () => {
  assert.ok(isDnsName("arastirma.example.edu.tr"));
  assert.ok(isDnsName("a-b.example.org"));
  assert.ok(!isDnsName("localhost"));
  assert.ok(!isDnsName("Example.org"));
  assert.ok(!isDnsName("203.0.113.10"));
  assert.ok(!isDnsName("-bad.example.org"));
  assert.ok(!isDnsName("bad_.example.org"));
  assert.ok(!isDnsName(`${"a".repeat(64)}.org`));
});

test("addresses, CIDRs, memory and CPU limits", () => {
  assert.ok(isIpOrCidr("10.0.0.0/8"));
  assert.ok(isIpOrCidr("203.0.113.10"));
  assert.ok(isIpOrCidr("2001:db8::/32"));
  assert.ok(!isIpOrCidr("10.0.0.0/33"));
  assert.ok(!isIpOrCidr("proxy.example.org"));
  assert.equal(memoryProblem("512m"), null);
  assert.equal(memoryProblem("2g"), null);
  assert.equal(memoryProblem("63m"), "out_of_range");
  assert.equal(memoryProblem("0g"), "invalid");
  assert.equal(memoryProblem("1.5g"), "invalid");
  assert.equal(memoryProblem("512M"), "invalid");
  assert.equal(parseCpus("1,5"), 1.5);
  assert.equal(parseCpus("0.25"), 0.25);
  assert.equal(parseCpus("abc"), null);
  assert.ok(isMailFrom("RDL Ultra <noreply@example.edu.tr>"));
  assert.ok(isMailFrom("noreply@example.edu.tr"));
  assert.ok(!isMailFrom("RDL Ultra"));
});

test("form ↔ document round trip keeps the document", () => {
  const form = toInfraForm(DOC);
  assert.equal(form.additionalDomains, "www.arastirma.example.edu.tr");
  assert.equal(form.resources.valkey.memory, "768m");
  assert.ok(sameJson(toInfraDocument(form, DEFAULTS), DOC));
});

test("empty resource fields take the defaults; hidden mode fields are emptied", () => {
  const form = toInfraForm(DOC);
  form.resources.api = { memory: "", cpus: "" };
  form.trustedProxies = "10.0.0.1";
  form.acmeDirectory = "https://ca.example.org/dir";
  form.domain = "  Arastirma.Example.EDU.tr ";
  const doc = toInfraDocument(form, DEFAULTS);
  assert.deepEqual(doc.resources.api, { memory: "2g", cpus: 2 });
  assert.deepEqual(doc.tls.trustedProxies, []);
  assert.equal(doc.tls.acmeDirectory, "");
  assert.equal(doc.site.domain, "arastirma.example.edu.tr");
});

test("a missing document gives an internal-TLS form without a domain", () => {
  const form = toInfraForm(null);
  assert.equal(form.tlsMode, "internal");
  assert.equal(form.acmeCa, "letsencrypt");
  assert.deepEqual(Object.keys(form.resources), ["postgres", "api", "web", "valkey", "s3", "caddy", "backup"]);
});

test("validation mirrors the document rules", () => {
  assert.deepEqual(validateInfra(DOC), {});
  const bad = structuredClone(DOC);
  bad.site.domain = "";
  bad.tls.acmeEmail = "";
  bad.backup.time = "25:00";
  bad.backup.retentionDays = 0;
  bad.resources = { ...DOC.resources, api: { memory: "32m", cpus: 100 } };
  bad.proxy.httpProxy = "http://user:pw@proxy.example.org:3128";
  assert.deepEqual(validateInfra(bad), {
    "tls.mode": "not_allowed",
    "tls.acmeEmail": "required",
    "proxy.httpProxy": "invalid",
    "backup.time": "invalid",
    "backup.retentionDays": "out_of_range",
    "resources.api.memory": "out_of_range",
    "resources.api.cpus": "out_of_range",
  });
});

test("site rules: additional domains, external proxies, custom CA", () => {
  const dup = { site: { domain: "a.example.org", additionalDomains: ["a.example.org"], ipAccess: true }, tls: { ...DOC.tls } };
  assert.equal(validateSiteTls(dup)["site.additionalDomains"], "duplicate");
  const many = { site: { domain: "a.example.org", additionalDomains: Array.from({ length: 11 }, (_, i) => `n${i}.example.org`), ipAccess: false }, tls: { ...DOC.tls } };
  assert.equal(validateSiteTls(many)["site.additionalDomains"], "too_many");
  const ext = { site: { ...DOC.site }, tls: { ...DOC.tls, mode: "external", trustedProxies: [] } };
  assert.equal(validateSiteTls(ext)["tls.trustedProxies"], "required");
  const custom = { site: { ...DOC.site }, tls: { ...DOC.tls, acmeCa: "custom", acmeDirectory: "http://ca.example.org", acmeCaRoot: "not a pem" } };
  const e = validateSiteTls(custom);
  assert.equal(e["tls.acmeDirectory"], "invalid");
  assert.equal(e["tls.acmeCaRoot"], "invalid");
  const unknown = { site: { ...DOC.site }, tls: { ...DOC.tls, mode: "custom" } };
  assert.equal(validateSiteTls(unknown)["tls.mode"], "invalid");
});

test("custom mode (uploaded certificate) round-trips and needs its fingerprint", () => {
  const sha = "0f".repeat(32);
  const doc = structuredClone(DOC);
  const root = "-----BEGIN CERTIFICATE-----\nMIIB\n-----END CERTIFICATE-----";
  doc.tls = { ...doc.tls, mode: "custom", acmeCa: "", customCertSha256: sha, customCaRoot: root };
  const form = toInfraForm(doc);
  assert.equal(form.tlsMode, "custom");
  assert.equal(form.customCertSha256, sha);
  const out = toInfraDocument(form, DEFAULTS);
  assert.equal(out.tls.customCertSha256, sha);
  assert.equal(out.tls.customCaRoot, doc.tls.customCaRoot);
  assert.equal(out.tls.acmeDirectory, "");
  assert.deepEqual(validateSiteTls(out), {});
  // Leaving custom drops the fingerprint and the CA root.
  const acme = toInfraDocument({ ...form, tlsMode: "acme", acmeEmail: "it@example.edu.tr" }, DEFAULTS);
  assert.equal(acme.tls.customCertSha256, "");
  assert.equal(acme.tls.customCaRoot, "");
  // Without a fingerprint or a domain the mode cannot be applied.
  assert.equal(validateSiteTls({ site: doc.site, tls: { ...out.tls, customCertSha256: "" } })["tls.mode"], "invalid");
  assert.equal(validateSiteTls({ site: { ...doc.site, domain: "", additionalDomains: [] }, tls: out.tls })["tls.mode"], "not_allowed");
  assert.ok(isSha256Hex(sha));
  assert.ok(!isSha256Hex("abc"));
});

test("PEM bundles must hold certificates only", () => {
  const cert = "-----BEGIN CERTIFICATE-----\nMIIB\n-----END CERTIFICATE-----";
  assert.ok(isPemCertificates(`${cert}\n${cert}\n`));
  assert.ok(!isPemCertificates(`${cert}\n-----BEGIN PRIVATE KEY-----\nAA\n-----END PRIVATE KEY-----`));
  assert.ok(!isPemCertificates(`junk\n${cert}`));
});

test("server problems map onto form fields", () => {
  assert.equal(normalizeProblemField("site.additionalDomains[2]"), "site.additionalDomains");
  assert.equal(normalizeProblemField("tls.trustedProxies.0"), "tls.trustedProxies");
  assert.equal(normalizeProblemField("settings.resources.api.memory"), "resources.api.memory");
  const g = groupProblems([
    { field: "site.domain", code: "invalid" },
    { field: "", code: "caddy_invalid", detail: "line 3" },
    { field: "site.domain", code: "required" },
  ]);
  assert.equal(g.byField["site.domain"].length, 2);
  assert.equal(g.general[0].code, "caddy_invalid");
  assert.deepEqual(invalidSettingsErrors({ errors: [{ field: "settings.backup.time", message: "must match" }, { nope: 1 }] }), {
    "backup.time": "must match",
  });
});

test("unified diff lines are classified for colouring", () => {
  const diff = "--- a/caddy/Caddyfile\n+++ b/caddy/Caddyfile\n@@ -1,3 +1,3 @@\n {\n-  old.example.org\n+  new.example.org\n \\ No newline at end of file\n";
  assert.deepEqual(
    diffLines(diff).map((l) => l.kind),
    ["meta", "meta", "hunk", "context", "del", "add", "context"],
  );
  assert.equal(classifyDiffLine("\\ No newline at end of file"), "meta");
  assert.equal(classifyDiffLine("+DOMAIN=new"), "add");
  assert.equal(classifyDiffLine("-DOMAIN=old"), "del");
  assert.deepEqual(diffStats(diff), { added: 1, removed: 1 });
  assert.deepEqual(diffLines(""), []);
});

test("rollback cause and site origin", () => {
  assert.equal(rollbackCause({ cause: "recreate_failed" }, "health_gate_failed: x"), "recreate_failed");
  assert.equal(rollbackCause(null, "health_gate_failed: probe https://a timed out"), "health_gate_failed");
  assert.equal(rollbackCause(null, "no code here"), null);
  assert.equal(siteOrigin("Arastirma.example.edu.tr"), "https://arastirma.example.edu.tr");
  assert.equal(siteOrigin(""), null);
});
