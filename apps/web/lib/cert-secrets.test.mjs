// Unit tests for lib/cert-secrets.ts — run with `pnpm --filter web test` (Node's test runner strips the types).
import assert from "node:assert/strict";
import { test } from "node:test";
import {
  certTone,
  certUploadProblems,
  confirmationPhrase,
  crossedThreshold,
  customTlsDocument,
  formatFingerprint,
  matchConfirmation,
  pemLabels,
} from "./cert-secrets.ts";

const CERT = "-----BEGIN CERTIFICATE-----\nMIIB\n-----END CERTIFICATE-----";
const KEY = "-----BEGIN EC PRIVATE KEY-----\nMHc\n-----END EC PRIVATE KEY-----";
const SHA = "ab".repeat(32);

test("remaining validity is toned by the notification thresholds", () => {
  assert.equal(certTone(61, [30, 14, 7, 1]), "ok");
  assert.equal(certTone(30, [30, 14, 7, 1]), "notice");
  assert.equal(certTone(14, [30, 14, 7, 1]), "warning");
  assert.equal(certTone(8, [30, 14, 7, 1]), "warning");
  assert.equal(certTone(7, [30, 14, 7, 1]), "critical");
  assert.equal(certTone(0, [1, 7, 30, 14]), "critical");
  assert.equal(certTone(-1, null), "expired");
  assert.equal(certTone(null, null), "unknown");
  assert.equal(certTone(20, []), "notice");
  assert.equal(crossedThreshold(10, [30, 14, 7, 1]), 14);
  assert.equal(crossedThreshold(1, [30, 14, 7, 1]), 1);
  assert.equal(crossedThreshold(45, [30, 14, 7, 1]), null);
});

test("applying an upload switches tls to custom and empties the ACME CA fields", () => {
  const active = {
    site: { domain: "ultra.lab.test", additionalDomains: [], ipAccess: false },
    tls: {
      mode: "acme",
      acmeEmail: "it@lab.test",
      acmeCa: "custom",
      acmeDirectory: "https://ca.lab.test/dir",
      acmeCaRoot: CERT,
      trustedProxies: ["10.0.0.1"],
      customCertSha256: "",
      customCaRoot: "",
    },
    proxy: { httpProxy: "", noProxy: "" },
    backup: { time: "02:30", retentionDays: 35 },
    resources: { api: { memory: "2g", cpus: 2 } },
  };
  const doc = customTlsDocument(active, SHA.toUpperCase(), ` ${CERT} `);
  assert.deepEqual(doc.tls, {
    mode: "custom",
    acmeEmail: "it@lab.test",
    acmeCa: "",
    acmeDirectory: "",
    acmeCaRoot: "",
    trustedProxies: [],
    customCertSha256: SHA,
    customCaRoot: CERT,
  });
  assert.deepEqual(doc.site, active.site);
  assert.deepEqual(doc.resources, active.resources);
  assert.equal(customTlsDocument(active, SHA).tls.customCaRoot, "");
  assert.equal(active.tls.mode, "acme");
});

test("upload fields are checked for obvious mix-ups before sending", () => {
  assert.deepEqual(pemLabels(`${CERT}\n${KEY}`), ["CERTIFICATE", "EC PRIVATE KEY"]);
  assert.deepEqual(certUploadProblems({ certPem: CERT, keyPem: KEY, caRootPem: "" }), {});
  assert.deepEqual(certUploadProblems({ certPem: "", keyPem: "", caRootPem: "" }), { certPem: "required", keyPem: "required" });
  assert.deepEqual(certUploadProblems({ certPem: `${CERT}\n${KEY}`, keyPem: CERT, caRootPem: "junk" }), {
    certPem: "private_key_in_certificate",
    keyPem: "no_private_key",
    caRootPem: "no_certificate",
  });
  assert.equal(formatFingerprint("0a1B2c"), "0A:1B:2C");
  assert.equal(formatFingerprint(null), "");
});

test("KEK confirmation: word of the UI language and the short name, any language accepted", () => {
  const words = ["ANAHTARI YENİLE", "ROTATE KEY", "AÇARI YENİLƏ"];
  assert.equal(confirmationPhrase(words, "tr", "LAB"), "ANAHTARI YENİLE LAB");
  assert.equal(confirmationPhrase(words, "en", " LAB "), "ROTATE KEY LAB");
  assert.equal(confirmationPhrase(words, "az", null), "AÇARI YENİLƏ");
  assert.equal(matchConfirmation("anahtarı  yenile lab", words, "LAB", "tr"), "ANAHTARI YENİLE LAB");
  assert.equal(matchConfirmation("anahtarı yenile lab", words, "LAB", "en"), "ANAHTARI YENİLE LAB");
  assert.equal(matchConfirmation("rotate key lab", words, "LAB", "tr"), "ROTATE KEY LAB");
  assert.equal(matchConfirmation("açarı yenilə lab", words, "LAB", "az"), "AÇARI YENİLƏ LAB");
  assert.equal(matchConfirmation("rotate key", words, "LAB", "en"), null);
  assert.equal(matchConfirmation("", words, "LAB", "en"), null);
});
