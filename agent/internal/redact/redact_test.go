package redact

import (
	"strings"
	"testing"
)

func TestLine(t *testing.T) {
	cases := []struct{ in, mustNot, mustHave string }{
		{"login ok for ayse.yilmaz@uni.edu.tr from 10.0.0.1", "ayse.yilmaz", "[EMAIL]"},
		{"Authorization: Bearer eyJhbGciOiJIUzI1NiJ9.eyJzdWIiOiIxIn0.c2lnbmF0dXJl", "eyJhbGci", "[REDACTED]"},
		{`"Authorization":"Basic dXNlcjpwYXNz"`, "dXNlcjpwYXNz", "[REDACTED]"},
		{"proxy-authorization=Digest abcdef123456", "abcdef123456", "[REDACTED]"},
		{"jdbc url postgres://rdlultra:hunter2@postgres:5432/rdlultra", "hunter2", "[REDACTED]@"},
		{"password=hunter2 user=x", "hunter2", "password=[REDACTED]"},
		{`{"password":"hunter2","user":"x"}`, "hunter2", `"password":"[REDACTED]"`},
		{"DB_PASSWORD=hunter2", "hunter2", "DB_PASSWORD=[REDACTED]"},
		{"spring.data.redis.password: hunter2", "hunter2", "[REDACTED]"},
		{"api_key=abc123def456 next", "abc123def456", "[REDACTED]"},
		{"X-Ultra-Signature: v1=deadbeef", "deadbeef", "[REDACTED]"},
		{"token=Zm9vYmFyYmF6", "Zm9vYmFyYmF6", "[REDACTED]"},
		{"TC kimlik 12345678901 girildi", "12345678901", "[ID]"},
		{"AGE-SECRET-KEY-1QQQQQQQQQQQQQQQQQQQQQQQQQQQQQQQQQQQQQQQQQQQQQQQQQQQQQQQ", "QQQQQQQQ", "[REDACTED]"},
		{"-----BEGIN PRIVATE KEY----- MIIEvQ", "MIIEvQ", "[REDACTED PRIVATE KEY]"},
		{"key material dGhpcyBpcyBhIHZlcnkgbG9uZyBzZWNyZXQgdmFsdWUgMTIz", "dGhpcyBp", "[REDACTED]"},
		{"cookie: ULTRA_SESSION=abcdef0123456789", "abcdef0123456789", "[REDACTED]"},
	}
	for _, c := range cases {
		got := Line(c.in)
		if strings.Contains(got, c.mustNot) || !strings.Contains(got, c.mustHave) {
			t.Errorf("Line(%q) = %q", c.in, got)
		}
	}
}

func TestLineKeepsOperationalDetail(t *testing.T) {
	keep := []string{
		"pulled ghcr.io/rdlultra/api@sha256:9f86d081884c7d659a2feaa0c55ad015a3bf4f1b2b0b822cd15d6c15b0f00a08",
		"container 3f2a9b1c4d5e6f7a8b9c0d1e2f3a4b5c6d7e8f9a0b1c2d3e4f5a6b7c8d9e0f1a started",
		"job j-20261105T143000Z-1a2b3c4d step backup",
		"rdlultra-job-j-20261105T143000Z-1a2b3c4d-backup exited 0",
		"processed 1234567890 rows in 123456789012 ms", // 10 and 12 digits: not TC kimlik
		"GET /api/v1/public/publications?page=2 200 13ms",
	}
	for _, s := range keep {
		if got := Line(s); got != s {
			t.Errorf("over-redacted:\n in: %s\nout: %s", s, got)
		}
	}
}

func TestLongLinesTruncated(t *testing.T) {
	got := Line(strings.Repeat("a ", MaxLine))
	if len(got) > MaxLine+32 || !strings.HasSuffix(got, "[truncated]") {
		t.Fatalf("len %d", len(got))
	}
}

func TestLiterals(t *testing.T) {
	got := Literals("key=abcdefgh and abcdefghij, short abc", []string{"abcdefgh", "abcdefghij", "abc"})
	if got != "key=[REDACTED] and [REDACTED], short abc" {
		t.Fatalf("%q", got)
	}
}
