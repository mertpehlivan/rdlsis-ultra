package auth

import (
	"bytes"
	"encoding/json"
	"fmt"
	"io"
	"net/http"
	"net/http/httptest"
	"strconv"
	"strings"
	"testing"
	"time"
)

func testKey() []byte {
	k := make([]byte, 32)
	for i := range k {
		k[i] = byte(i)
	}
	return k
}

// TestReferenceVector pins the canonical string and signature documented in agent-protocol.md §8 so the
// Spring client can be tested against the same values.
func TestReferenceVector(t *testing.T) {
	key := testKey()
	if got := KeyID(key); got != "k-630dcd2966c43366" {
		t.Fatalf("key id = %s", got)
	}
	cq, err := CanonicalQuery("b=2&a=1&a=0")
	if err != nil || cq != "a=0&a=1&b=2" {
		t.Fatalf("canonical query = %q, %v", cq, err)
	}
	sts := StringToSign(1793961000, "AAAAAAAAAAAAAAAAAAAAAA", "post", "/v1/jobs", cq, []byte(`{"type":"backup.run"}`))
	want := "ULTRA-HMAC-SHA256\n1793961000\nAAAAAAAAAAAAAAAAAAAAAA\nPOST\n/v1/jobs\na=0&a=1&b=2\n" +
		"5d983247992f722dc5a3bd9d2609bbefdcd1767899f06cb9292c5a4cb7ad991f"
	if sts != want {
		t.Fatalf("string to sign:\n%s", sts)
	}
	// cross-checked with: printf '<sts>' | openssl dgst -sha256 -mac HMAC -macopt hexkey:000102…1f
	if sig := Sign(key, sts); sig != "v1=e8a994ca0baeeca84bd4cd28c6f6becc39b6e0a99c8e561124b48b5af2840f37" {
		t.Fatalf("signature %s", sig)
	}
}

func TestCanonicalQuery(t *testing.T) {
	cases := map[string]string{
		"":                   "",
		"tail=200&follow=1":  "follow=1&tail=200",
		"a=%41&b":            "a=A&b=",
		"q=a+b":              "q=a%2Bb", // '+' is literal
		"q=a%20b&q=a%2Fb":    "q=a%20b&q=a%2Fb",
		"after=0&&limit=500": "after=0&limit=500",
		"z=%C3%BC":           "z=%C3%BC",
	}
	for in, want := range cases {
		got, err := CanonicalQuery(in)
		if err != nil || got != want {
			t.Errorf("CanonicalQuery(%q) = %q, %v; want %q", in, got, err, want)
		}
	}
	if _, err := CanonicalQuery("a=%zz"); err == nil {
		t.Error("malformed escape accepted")
	}
}

type harness struct {
	key   []byte
	now   time.Time
	v     *Verifier
	h     http.Handler
	calls int
}

func newHarness(t *testing.T) *harness {
	hs := &harness{key: testKey(), now: time.Unix(1793961000, 0)}
	hs.v = &Verifier{Keys: NewStaticKeys(hs.key), Window: 60 * time.Second, Nonces: NewNonceCache(120*time.Second, 1000),
		Now: func() time.Time { return hs.now }, NotBefore: hs.now.Add(-time.Hour)}
	hs.h = hs.v.Middleware(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		hs.calls++
		b, _ := io.ReadAll(r.Body)
		w.Write(b) // echo: proves the body is still readable after verification
	}))
	return hs
}

func (hs *harness) signed(method, target string, body []byte, at time.Time) *http.Request {
	r := httptest.NewRequest(method, target, bytes.NewReader(body))
	if err := SignRequest(r, hs.key, body, at); err != nil {
		panic(err)
	}
	return r
}

func (hs *harness) serve(r *http.Request) (int, string, string) {
	w := httptest.NewRecorder()
	hs.h.ServeHTTP(w, r)
	var p struct {
		Code string `json:"code"`
	}
	_ = json.Unmarshal(w.Body.Bytes(), &p)
	return w.Code, p.Code, w.Body.String()
}

func TestValidRequestPassesAndBodyIsKept(t *testing.T) {
	hs := newHarness(t)
	body := []byte(`{"type":"backup.run"}`)
	code, _, out := hs.serve(hs.signed("POST", "/v1/jobs?b=2&a=1", body, hs.now))
	if code != 200 || out != string(body) {
		t.Fatalf("code=%d body=%q", code, out)
	}
}

func TestTamperingIsRejected(t *testing.T) {
	hs := newHarness(t)
	body := []byte(`{"type":"backup.run"}`)
	mutations := map[string]func(r *http.Request){
		"body": func(r *http.Request) { r.Body = io.NopCloser(strings.NewReader(`{"type":"backup.restore"}`)) },
		"path": func(r *http.Request) { r.URL.Path = "/v1/jobs/x"; r.URL.RawPath = "" },
		"query": func(r *http.Request) {
			r.URL.RawQuery = "a=1&b=3"
		},
		"method":    func(r *http.Request) { r.Method = "PUT" },
		"timestamp": func(r *http.Request) { r.Header.Set(HeaderTimestamp, strconv.FormatInt(1793961001, 10)) },
		"nonce":     func(r *http.Request) { r.Header.Set(HeaderNonce, "BBBBBBBBBBBBBBBBBBBBBBBB") },
		"signature": func(r *http.Request) {
			s := r.Header.Get(HeaderSignature)
			r.Header.Set(HeaderSignature, s[:len(s)-1]+map[bool]string{true: "0", false: "1"}[s[len(s)-1] != '0'])
		},
	}
	for name, mut := range mutations {
		r := hs.signed("POST", "/v1/jobs?a=1&b=2", body, hs.now)
		mut(r)
		code, pc, _ := hs.serve(r)
		if code != 401 || pc != "auth_bad_signature" {
			t.Errorf("%s: code=%d problem=%s", name, code, pc)
		}
	}
	if hs.calls != 0 {
		t.Fatalf("handler reached %d times", hs.calls)
	}
	if hs.v.Nonces.Len() != 0 {
		t.Fatalf("unauthenticated requests filled the nonce cache (%d)", hs.v.Nonces.Len())
	}
}

func TestReplayIsRejected(t *testing.T) {
	hs := newHarness(t)
	r1 := hs.signed("GET", "/v1/status", nil, hs.now)
	r2 := r1.Clone(r1.Context())
	if code, _, _ := hs.serve(r1); code != 200 {
		t.Fatalf("first: %d", code)
	}
	hs.now = hs.now.Add(30 * time.Second) // still inside the window
	if code, pc, _ := hs.serve(r2); code != 401 || pc != "auth_replay" {
		t.Fatalf("replay: %d %s", code, pc)
	}
}

func TestClockSkew(t *testing.T) {
	hs := newHarness(t)
	for _, d := range []time.Duration{-61 * time.Second, 61 * time.Second, -time.Hour} {
		code, pc, _ := hs.serve(hs.signed("GET", "/v1/status", nil, hs.now.Add(d)))
		if code != 401 || pc != "auth_clock_skew" {
			t.Errorf("skew %v: %d %s", d, code, pc)
		}
	}
	for _, d := range []time.Duration{-59 * time.Second, 59 * time.Second} {
		if code, pc, _ := hs.serve(hs.signed("GET", "/v1/status", nil, hs.now.Add(d))); code != 200 {
			t.Errorf("skew %v rejected: %s", d, pc)
		}
	}
	// a request signed before the agent started cannot be replayed into the fresh (empty) nonce cache
	hs.v.NotBefore = hs.now
	if code, pc, _ := hs.serve(hs.signed("GET", "/v1/status", nil, hs.now.Add(-5*time.Second))); code != 401 || pc != "auth_clock_skew" {
		t.Errorf("pre-start request: %d %s", code, pc)
	}
}

func TestHeaderProblems(t *testing.T) {
	hs := newHarness(t)
	r := hs.signed("GET", "/v1/status", nil, hs.now)
	r.Header.Del(HeaderNonce)
	if _, pc, _ := hs.serve(r); pc != "auth_missing" {
		t.Errorf("missing: %s", pc)
	}
	r = hs.signed("GET", "/v1/status", nil, hs.now)
	r.Header.Set(HeaderKeyID, "k-0000000000000000")
	if _, pc, _ := hs.serve(r); pc != "auth_unknown_key" {
		t.Errorf("unknown key: %s", pc)
	}
	// a correctly signed request with a too-short nonce
	r = httptest.NewRequest("GET", "/v1/status", nil)
	sts := StringToSign(hs.now.Unix(), "short", "GET", "/v1/status", "", nil)
	r.Header.Set(HeaderKeyID, KeyID(hs.key))
	r.Header.Set(HeaderTimestamp, strconv.FormatInt(hs.now.Unix(), 10))
	r.Header.Set(HeaderNonce, "short")
	r.Header.Set(HeaderSignature, Sign(hs.key, sts))
	if _, pc, _ := hs.serve(r); pc != "auth_bad_nonce" {
		t.Errorf("bad nonce: %s", pc)
	}
	big := bytes.Repeat([]byte("x"), MaxBody+1)
	if code, pc, _ := hs.serve(hs.signed("POST", "/v1/jobs", big, hs.now)); code != 413 || pc != "body_too_large" {
		t.Errorf("big body: %d %s", code, pc)
	}
}

func TestNonceCacheBoundedAndExpiring(t *testing.T) {
	c := NewNonceCache(time.Minute, 3)
	now := time.Unix(0, 0)
	for i := 0; i < 3; i++ {
		if err := c.Remember(fmt.Sprint(i), now); err != nil {
			t.Fatal(err)
		}
	}
	if err := c.Remember("x", now); err != ErrCacheFull {
		t.Fatalf("full cache accepted: %v", err)
	}
	if err := c.Remember("0", now.Add(30*time.Second)); err != ErrReplay {
		t.Fatalf("replay accepted: %v", err)
	}
	if err := c.Remember("x", now.Add(2*time.Minute)); err != nil {
		t.Fatalf("expired entries not evicted: %v", err)
	}
}

func TestRotationAcceptsBothKeys(t *testing.T) {
	hs := newHarness(t)
	next := bytes.Repeat([]byte{7}, 32)
	hs.v.Keys = NewStaticKeys(hs.key, next)
	if code, _, _ := hs.serve(hs.signed("GET", "/v1/status", nil, hs.now)); code != 200 {
		t.Fatal("current key rejected")
	}
	r := httptest.NewRequest("GET", "/v1/status", nil)
	_ = SignRequest(r, next, nil, hs.now)
	if code, _, _ := hs.serve(r); code != 200 {
		t.Fatal("next key rejected")
	}
}

func TestDecodeKey(t *testing.T) {
	if _, err := DecodeKey([]byte("c2hvcnQ=\n")); err == nil {
		t.Error("short key accepted")
	}
	if _, err := DecodeKey([]byte("not base64!!")); err == nil {
		t.Error("garbage accepted")
	}
	if k, err := DecodeKey([]byte("AAECAwQFBgcICQoLDA0ODxAREhMUFRYXGBkaGxwdHh8=\n")); err != nil || !bytes.Equal(k, testKey()) {
		t.Errorf("valid key: %v", err)
	}
}
