// Unit tests for lib/visitor-ip.ts — run with `pnpm --filter web test`.
import assert from "node:assert/strict";
import { test } from "node:test";
import { visitorIpFrom } from "./visitor-ip.ts";

test("visitorIpFrom takes the right-most X-Forwarded-For entry (the one the reverse proxy appends)", () => {
  assert.equal(visitorIpFrom("203.0.113.7"), "203.0.113.7");
  assert.equal(visitorIpFrom("1.2.3.4, 198.51.100.9"), "198.51.100.9");
  assert.equal(visitorIpFrom("spoofed, 2001:db8::1 "), "2001:db8::1");
});

test("visitorIpFrom sends nothing for missing or malformed values", () => {
  assert.equal(visitorIpFrom(null), null);
  assert.equal(visitorIpFrom(""), null);
  assert.equal(visitorIpFrom(" , "), null);
  assert.equal(visitorIpFrom("1.2.3.4, evil.example"), null);
  assert.equal(visitorIpFrom("1.2.3.4, 5.6.7.8\r\nX-Injected: 1"), null);
});
