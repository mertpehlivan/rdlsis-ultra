// Package redact removes secrets and personal data from text before it leaves the agent (agent-protocol §6).
package redact

import (
	"regexp"
	"sort"
	"strings"
)

// MaxLine is the longest line kept; longer lines are truncated before redaction.
const MaxLine = 16 << 10

type rule struct {
	re   *regexp.Regexp
	repl string
	fn   func(string) string
}

var secretKey = `[A-Za-z0-9_.-]*(?:password|passwd|pwd|passphrase|secret|token|api[_-]?key|apikey|access[_-]?key|private[_-]?key|client[_-]?secret|credential|cookie|session[_-]?id|kek|hmac|signature)[A-Za-z0-9_.-]*`

var rules = []rule{
	// PEM private key markers and age identities
	{re: regexp.MustCompile(`-----BEGIN [A-Z ]*PRIVATE KEY-----.*`), repl: "[REDACTED PRIVATE KEY]"},
	{re: regexp.MustCompile(`AGE-SECRET-KEY-1[0-9A-Z]+`), repl: "[REDACTED]"},
	// credentials inside URLs: scheme://user:pass@host
	{re: regexp.MustCompile(`([a-zA-Z][a-zA-Z0-9+.-]*://)[^/\s:@]+:[^/\s@]+@`), repl: "${1}[REDACTED]@"},
	// Authorization / Proxy-Authorization headers (keep the scheme word)
	{re: regexp.MustCompile(`(?i)\b((?:proxy-)?authorization)(["']?\s*[:=]\s*["']?)(?:(bearer|basic|digest|token)\s+)?[^\s"',;]+`), repl: "${1}${2}${3} [REDACTED]"},
	// bearer tokens anywhere
	{re: regexp.MustCompile(`(?i)\b(bearer)\s+[A-Za-z0-9._~+/=-]{6,}`), repl: "${1} [REDACTED]"},
	// JWTs
	{re: regexp.MustCompile(`eyJ[A-Za-z0-9_-]{4,}\.[A-Za-z0-9_-]{4,}\.[A-Za-z0-9_-]{4,}`), repl: "[JWT]"},
	// key=value / "key":"value" / key: value secrets
	{re: regexp.MustCompile(`(?i)(` + secretKey + `)(["']?\s*[:=]\s*["']?)([^\s"'&,;}]+)`), repl: "${1}${2}[REDACTED]"},
	// e-mail addresses
	{re: regexp.MustCompile(`[A-Za-z0-9._%+-]+@[A-Za-z0-9-]+(?:\.[A-Za-z0-9-]+)*\.[A-Za-z]{2,}`), repl: "[EMAIL]"},
	// long base64-like strings that are not plain lower-case hex digests (image/container ids stay readable)
	{re: regexp.MustCompile(`[A-Za-z0-9+/_-]{32,}={0,2}`), fn: func(s string) string {
		if isLowerHex(strings.TrimRight(s, "=")) {
			return s
		}
		if !hasDigit(s) || !hasLetter(s) {
			return s
		}
		// identifiers such as job ids or container names are short dash-separated segments
		longest := 0
		for _, seg := range strings.FieldsFunc(s, func(r rune) bool { return r == '-' || r == '_' || r == '/' }) {
			longest = max(longest, len(seg))
		}
		if longest < 20 {
			return s
		}
		return "[REDACTED]"
	}},
	// exactly-11-digit numbers (TC kimlik); longer/shorter digit runs are left alone
	{re: regexp.MustCompile(`[0-9]+`), fn: func(s string) string {
		if len(s) == 11 {
			return "[ID]"
		}
		return s
	}},
}

func isLowerHex(s string) bool {
	for i := 0; i < len(s); i++ {
		c := s[i]
		if !((c >= '0' && c <= '9') || (c >= 'a' && c <= 'f')) {
			return false
		}
	}
	return true
}

func hasDigit(s string) bool { return strings.ContainsAny(s, "0123456789") }
func hasLetter(s string) bool {
	return strings.IndexFunc(s, func(r rune) bool { return (r >= 'a' && r <= 'z') || (r >= 'A' && r <= 'Z') }) >= 0
}

// Line redacts a single line of text.
func Line(s string) string {
	if len(s) > MaxLine {
		s = s[:MaxLine] + "…[truncated]"
	}
	for _, r := range rules {
		if r.fn != nil {
			s = r.re.ReplaceAllStringFunc(s, r.fn)
		} else {
			s = r.re.ReplaceAllString(s, r.repl)
		}
	}
	return s
}

// Text redacts every line of a multi-line text.
func Text(s string) string {
	lines := strings.Split(s, "\n")
	for i, l := range lines {
		lines[i] = Line(l)
	}
	return strings.Join(lines, "\n")
}

// Literals replaces every occurrence of the given secret values (e.g. the credentials a job received in its signed,
// never-persisted secrets) with [REDACTED] before the pattern rules run. Values shorter than 4 bytes are ignored
// (they would match ordinary text); longer values are replaced first so a secret containing another is fully hidden.
func Literals(s string, secrets []string) string {
	if len(secrets) == 0 {
		return s
	}
	vals := make([]string, 0, len(secrets))
	for _, v := range secrets {
		if len(v) >= 4 {
			vals = append(vals, v)
		}
	}
	sort.Slice(vals, func(i, j int) bool { return len(vals[i]) > len(vals[j]) })
	for _, v := range vals {
		s = strings.ReplaceAll(s, v, "[REDACTED]")
	}
	return s
}
