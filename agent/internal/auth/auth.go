// Package auth implements the request signing of docs/spec/agent-protocol.md §2: HMAC-SHA256 over a canonical
// string (method, escaped path, canonical query, body hash, timestamp, nonce), a ±60 s window, a bounded nonce
// replay cache and constant-time comparison.
package auth

import (
	"bytes"
	"context"
	"crypto/hmac"
	"crypto/rand"
	"crypto/sha256"
	"encoding/base64"
	"encoding/hex"
	"errors"
	"fmt"
	"io"
	"net/http"
	"net/url"
	"regexp"
	"sort"
	"strconv"
	"strings"
	"sync"
	"time"

	"rdlultra.net/agent/internal/problem"
)

// Header names.
const (
	HeaderKeyID     = "X-Ultra-Key-Id"
	HeaderTimestamp = "X-Ultra-Timestamp"
	HeaderNonce     = "X-Ultra-Nonce"
	HeaderSignature = "X-Ultra-Signature"
	Scheme          = "ULTRA-HMAC-SHA256"
	sigPrefix       = "v1="
)

// DefaultWindow is the accepted clock skew.
const DefaultWindow = 60 * time.Second

// MaxBody is the largest accepted request body.
const MaxBody = 1 << 20

var nonceRe = regexp.MustCompile(`^[A-Za-z0-9_-]{22,64}$`)

// KeyID derives the public identifier of a key.
func KeyID(key []byte) string {
	sum := sha256.Sum256(key)
	return "k-" + hex.EncodeToString(sum[:])[:16]
}

// DecodeKey parses the base64 key file content.
func DecodeKey(content []byte) ([]byte, error) {
	s := strings.TrimSpace(string(content))
	key, err := base64.StdEncoding.DecodeString(s)
	if err != nil {
		key, err = base64.RawStdEncoding.DecodeString(s)
	}
	if err != nil {
		return nil, fmt.Errorf("agent key is not base64: %w", err)
	}
	if len(key) < 32 {
		return nil, fmt.Errorf("agent key too short: %d bytes (need ≥ 32)", len(key))
	}
	return key, nil
}

// rfc3986 encodes everything except unreserved characters.
func rfc3986(s string) string {
	var b strings.Builder
	for i := 0; i < len(s); i++ {
		c := s[i]
		if (c >= 'A' && c <= 'Z') || (c >= 'a' && c <= 'z') || (c >= '0' && c <= '9') || c == '-' || c == '.' || c == '_' || c == '~' {
			b.WriteByte(c)
		} else {
			fmt.Fprintf(&b, "%%%02X", c)
		}
	}
	return b.String()
}

// CanonicalQuery normalises a raw query string (§2).
func CanonicalQuery(raw string) (string, error) {
	if raw == "" {
		return "", nil
	}
	type pair struct{ k, v string }
	var pairs []pair
	for _, part := range strings.Split(raw, "&") {
		if part == "" {
			continue
		}
		k, v, _ := strings.Cut(part, "=")
		dk, err := url.PathUnescape(k) // PathUnescape keeps '+' literal
		if err != nil {
			return "", err
		}
		dv, err := url.PathUnescape(v)
		if err != nil {
			return "", err
		}
		pairs = append(pairs, pair{rfc3986(dk), rfc3986(dv)})
	}
	sort.Slice(pairs, func(i, j int) bool {
		if pairs[i].k != pairs[j].k {
			return pairs[i].k < pairs[j].k
		}
		return pairs[i].v < pairs[j].v
	})
	out := make([]string, len(pairs))
	for i, p := range pairs {
		out[i] = p.k + "=" + p.v
	}
	return strings.Join(out, "&"), nil
}

// StringToSign builds the canonical string.
func StringToSign(ts int64, nonce, method, escapedPath, canonicalQuery string, body []byte) string {
	sum := sha256.Sum256(body)
	return strings.Join([]string{Scheme, strconv.FormatInt(ts, 10), nonce, strings.ToUpper(method), escapedPath,
		canonicalQuery, hex.EncodeToString(sum[:])}, "\n")
}

// Sign returns the header value for a string to sign.
func Sign(key []byte, sts string) string {
	m := hmac.New(sha256.New, key)
	m.Write([]byte(sts))
	return sigPrefix + hex.EncodeToString(m.Sum(nil))
}

// NewNonce returns a fresh 128-bit+ random nonce.
func NewNonce() string {
	var b [18]byte
	if _, err := rand.Read(b[:]); err != nil {
		panic(err)
	}
	return base64.RawURLEncoding.EncodeToString(b[:])
}

// SignRequest adds the four headers to req for the given body (which the caller also sends).
func SignRequest(req *http.Request, key []byte, body []byte, now time.Time) error {
	cq, err := CanonicalQuery(req.URL.RawQuery)
	if err != nil {
		return err
	}
	ts := now.Unix()
	nonce := NewNonce()
	sts := StringToSign(ts, nonce, req.Method, req.URL.EscapedPath(), cq, body)
	req.Header.Set(HeaderKeyID, KeyID(key))
	req.Header.Set(HeaderTimestamp, strconv.FormatInt(ts, 10))
	req.Header.Set(HeaderNonce, nonce)
	req.Header.Set(HeaderSignature, Sign(key, sts))
	return nil
}

// KeySource returns the currently accepted keys by key id.
type KeySource interface {
	Keys() map[string][]byte
}

// StaticKeys is a fixed KeySource.
type StaticKeys map[string][]byte

// Keys implements KeySource.
func (s StaticKeys) Keys() map[string][]byte { return s }

// NewStaticKeys indexes keys by id.
func NewStaticKeys(keys ...[]byte) StaticKeys {
	m := StaticKeys{}
	for _, k := range keys {
		m[KeyID(k)] = k
	}
	return m
}

// NonceCache remembers nonces for a TTL; bounded so it cannot grow without limit.
type NonceCache struct {
	mu   sync.Mutex
	ttl  time.Duration
	max  int
	seen map[string]time.Time
}

// ErrReplay and ErrCacheFull are returned by Remember.
var (
	ErrReplay    = errors.New("nonce already used")
	ErrCacheFull = errors.New("nonce cache full")
)

// NewNonceCache creates a cache.
func NewNonceCache(ttl time.Duration, max int) *NonceCache {
	return &NonceCache{ttl: ttl, max: max, seen: map[string]time.Time{}}
}

// Remember records key; ErrReplay if it is already present and unexpired.
func (c *NonceCache) Remember(key string, now time.Time) error {
	c.mu.Lock()
	defer c.mu.Unlock()
	if exp, ok := c.seen[key]; ok && now.Before(exp) {
		return ErrReplay
	}
	if len(c.seen) >= c.max {
		for k, exp := range c.seen {
			if !now.Before(exp) {
				delete(c.seen, k)
			}
		}
		if len(c.seen) >= c.max {
			return ErrCacheFull
		}
	}
	c.seen[key] = now.Add(c.ttl)
	return nil
}

// Len reports the number of remembered nonces.
func (c *NonceCache) Len() int {
	c.mu.Lock()
	defer c.mu.Unlock()
	return len(c.seen)
}

// Verifier checks signed requests.
type Verifier struct {
	Keys      KeySource
	Window    time.Duration
	Nonces    *NonceCache
	Now       func() time.Time
	NotBefore time.Time // requests signed before this instant (agent start) are rejected
	Usage     *KeyUsage // optional: records which key ids authenticate requests (agent key rotation, O6)
}

// KeyUsage records when each key id last authenticated a request. The agent key rotation (secret.rotate
// {secret: "agent"}) uses it to see that the API has switched to the new key before the old one is revoked.
type KeyUsage struct {
	mu   sync.Mutex
	last map[string]time.Time
}

// Seen records a successful authentication with key id kid.
func (u *KeyUsage) Seen(kid string, at time.Time) {
	if u == nil {
		return
	}
	u.mu.Lock()
	defer u.mu.Unlock()
	if u.last == nil {
		u.last = map[string]time.Time{}
	}
	u.last[kid] = at
}

// LastSeen returns when kid last authenticated a request (zero if never since the agent started).
func (u *KeyUsage) LastSeen(kid string) time.Time {
	if u == nil {
		return time.Time{}
	}
	u.mu.Lock()
	defer u.mu.Unlock()
	return u.last[kid]
}

type ctxKey struct{}

// Identity describes an authenticated request.
type Identity struct {
	KeyID string
	Nonce string
}

// IdentityFrom returns the identity stored by the middleware.
func IdentityFrom(ctx context.Context) (Identity, bool) {
	id, ok := ctx.Value(ctxKey{}).(Identity)
	return id, ok
}

func unauthorized(code, detail string) *problem.Problem {
	return problem.New(http.StatusUnauthorized, code, "Request not authenticated", detail)
}

// Verify authenticates r, replacing r.Body with the buffered body. It returns the problem to send on failure.
func (v *Verifier) Verify(r *http.Request) (Identity, *problem.Problem) {
	now := v.Now()
	kid, tsS, nonce, sig := r.Header.Get(HeaderKeyID), r.Header.Get(HeaderTimestamp), r.Header.Get(HeaderNonce), r.Header.Get(HeaderSignature)
	if kid == "" || tsS == "" || nonce == "" || sig == "" {
		return Identity{}, unauthorized("auth_missing", "signature headers missing")
	}
	key, ok := v.Keys.Keys()[kid]
	if !ok {
		return Identity{}, unauthorized("auth_unknown_key", "unknown key id")
	}
	ts, err := strconv.ParseInt(tsS, 10, 64)
	if err != nil || ts <= 0 || strings.HasPrefix(tsS, "+") {
		return Identity{}, unauthorized("auth_clock_skew", "malformed timestamp")
	}
	window := v.Window
	if window == 0 {
		window = DefaultWindow
	}
	t := time.Unix(ts, 0)
	if d := now.Sub(t); d > window || d < -window {
		return Identity{}, unauthorized("auth_clock_skew", fmt.Sprintf("timestamp outside ±%ds window", int(window.Seconds())))
	}
	if !v.NotBefore.IsZero() && t.Before(v.NotBefore.Truncate(time.Second)) {
		return Identity{}, unauthorized("auth_clock_skew", "request signed before the agent started; re-sign and retry")
	}
	if !nonceRe.MatchString(nonce) {
		return Identity{}, unauthorized("auth_bad_nonce", "nonce must be 22-64 chars [A-Za-z0-9_-]")
	}
	var body []byte
	if r.Body != nil {
		body, err = io.ReadAll(io.LimitReader(r.Body, MaxBody+1))
		_ = r.Body.Close()
		if err != nil {
			return Identity{}, problem.BadRequest("bad_request", "could not read body")
		}
		if len(body) > MaxBody {
			return Identity{}, problem.New(http.StatusRequestEntityTooLarge, "body_too_large", "Body too large", "limit is 1 MiB")
		}
	}
	r.Body = io.NopCloser(bytes.NewReader(body))
	cq, err := CanonicalQuery(r.URL.RawQuery)
	if err != nil {
		return Identity{}, problem.BadRequest("bad_request", "malformed query")
	}
	want := Sign(key, StringToSign(ts, nonce, r.Method, r.URL.EscapedPath(), cq, body))
	if !hmac.Equal([]byte(want), []byte(sig)) {
		return Identity{}, unauthorized("auth_bad_signature", "signature mismatch")
	}
	switch err := v.Nonces.Remember(kid+"/"+nonce, now); {
	case errors.Is(err, ErrReplay):
		return Identity{}, unauthorized("auth_replay", "nonce already used")
	case errors.Is(err, ErrCacheFull):
		return Identity{}, problem.New(http.StatusServiceUnavailable, "nonce_cache_full", "Too many requests", "retry later")
	}
	v.Usage.Seen(kid, now)
	return Identity{KeyID: kid, Nonce: nonce}, nil
}

// Middleware wraps next with Verify.
func (v *Verifier) Middleware(next http.Handler) http.Handler {
	return http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		id, p := v.Verify(r)
		if p != nil {
			problem.Write(w, p)
			return
		}
		next.ServeHTTP(w, r.WithContext(context.WithValue(r.Context(), ctxKey{}, id)))
	})
}
