package fleet

import (
	"bytes"
	"crypto/ed25519"
	"crypto/sha256"
	"encoding/hex"
	"encoding/json"
	"io"
	"io/fs"
	"log/slog"
	"net/http"
	"net/http/cookiejar"
	"net/http/httptest"
	"net/url"
	"os"
	"path/filepath"
	"regexp"
	"strings"
	"sync"
	"testing"
	"time"

	"rdlultra.net/agent/internal/heartbeat"
)

const testID = "5b0f7c1e-1111-4222-8333-944455556666"

func ip(v int) *int { return &v }

func sample(id string, sent time.Time) *heartbeat.Payload {
	return &heartbeat.Payload{Schema: heartbeat.SchemaID, InstallationID: id, SentAt: heartbeat.FormatTime(sent),
		Release:    heartbeat.Release{Version: "0.3.0", AgentVersion: "0.3.0", Channel: "stable"},
		Components: heartbeat.Components{API: "healthy", Web: "healthy", Postgres: "healthy", Valkey: "healthy", S3: "running", Caddy: "running", Agent: "healthy"},
		TLS:        heartbeat.TLS{Mode: "acme", CertDaysLeft: ip(61)},
		Backup:     heartbeat.Backup{LastSuccessAgeHours: ip(12), LastDrillAgeDays: ip(30), OffsiteConfigured: true},
		Disk:       heartbeat.Disk{UsedPercent: ip(41)}, Settings: heartbeat.Settings{Version: 3},
		Hardening: &heartbeat.Hardening{Pass: 23, Warn: 2, Fail: 1}}
}

type clock struct {
	mu sync.Mutex
	t  time.Time
}

func (c *clock) Now() time.Time      { c.mu.Lock(); defer c.mu.Unlock(); return c.t }
func (c *clock) Add(d time.Duration) { c.mu.Lock(); c.t = c.t.Add(d); c.mu.Unlock() }

type tenv struct {
	dir  string
	srv  *Server
	clk  *clock
	logs *syncBuf
	h    http.Handler
	op   *Operator
	pass string
}

type syncBuf struct {
	mu sync.Mutex
	b  bytes.Buffer
}

func (s *syncBuf) Write(p []byte) (int, error) { s.mu.Lock(); defer s.mu.Unlock(); return s.b.Write(p) }
func (s *syncBuf) String() string              { s.mu.Lock(); defer s.mu.Unlock(); return s.b.String() }

func newTenv(t *testing.T) *tenv {
	t.Helper()
	dir := t.TempDir()
	st, err := OpenStore(dir)
	if err != nil {
		t.Fatal(err)
	}
	pass := "correct horse battery"
	op, err := NewOperator("operator", pass, 1000) // low iteration count: test speed only
	if err != nil {
		t.Fatal(err)
	}
	clk := &clock{t: time.Date(2026, 12, 5, 3, 0, 0, 0, time.UTC)}
	logs := &syncBuf{}
	cfg := &Config{MinInterval: 10 * time.Minute, StaleAfter: 48 * time.Hour}
	srv, err := New(cfg, st, NewAuth(op, clk.Now), clk.Now, slog.New(slog.NewTextHandler(logs, nil)))
	if err != nil {
		t.Fatal(err)
	}
	return &tenv{dir: dir, srv: srv, clk: clk, logs: logs, h: srv.Handler(), op: op, pass: pass}
}

func key(t *testing.T) ed25519.PrivateKey {
	_, k, err := ed25519.GenerateKey(nil)
	if err != nil {
		t.Fatal(err)
	}
	return k
}

// post sends a heartbeat signed with priv (signTime = request timestamp).
func (te *tenv) post(t *testing.T, priv ed25519.PrivateKey, body []byte, headerID string, mod func(*http.Request)) (int, map[string]any) {
	t.Helper()
	r := httptest.NewRequest(http.MethodPost, "/v1/heartbeat", bytes.NewReader(body))
	r.RemoteAddr = "203.0.113.77:51234"
	r.Header.Set("X-Forwarded-For", "198.51.100.23")
	if priv != nil {
		for k, v := range heartbeat.Headers(priv, headerID, te.clk.Now(), body) {
			r.Header.Set(k, v)
		}
	}
	if mod != nil {
		mod(r)
	}
	w := httptest.NewRecorder()
	te.h.ServeHTTP(w, r)
	var m map[string]any
	json.Unmarshal(w.Body.Bytes(), &m)
	return w.Code, m
}

func enc(t *testing.T, p *heartbeat.Payload) []byte {
	b, err := heartbeat.Encode(p)
	if err != nil {
		t.Fatal(err)
	}
	return b
}

func TestIngest(t *testing.T) {
	te := newTenv(t)
	k := key(t)
	body := enc(t, sample(testID, te.clk.Now()))

	code, m := te.post(t, k, body, testID, nil)
	if code != http.StatusAccepted || m["enrolled"] != true {
		t.Fatalf("first: %d %v", code, m)
	}
	check := func(name string, wantCode int, wantErr string, gotCode int, got map[string]any) {
		t.Helper()
		if gotCode != wantCode || (wantErr == "" && got["code"] != nil) || (wantErr != "" && got["code"] != wantErr) {
			t.Errorf("%s: %d %v (want %d %s)", name, gotCode, got, wantCode, wantErr)
		}
	}
	// unsigned, tampered, clock skew
	c, m := te.post(t, nil, body, testID, nil)
	check("unsigned", 401, "unsigned", c, m)
	c, m = te.post(t, k, body, testID, func(r *http.Request) {
		r.Body = io.NopCloser(bytes.NewReader(bytes.Replace(body, []byte(`"usedPercent":41`), []byte(`"usedPercent":42`), 1)))
	})
	check("tampered", 401, "signature_invalid", c, m)
	c, m = te.post(t, k, body, testID, func(r *http.Request) {
		r.Header.Set(heartbeat.HeaderTimestamp, "1000")
	})
	check("skew", 401, "timestamp_out_of_range", c, m)

	// replay of the same (validly signed) body
	te.clk.Add(time.Hour)
	c, m = te.post(t, k, body, testID, nil)
	check("replay", 409, "replay", c, m)

	// another key for the enrolled id
	te.clk.Add(time.Hour)
	b2 := enc(t, sample(testID, te.clk.Now()))
	c, m = te.post(t, key(t), b2, testID, nil)
	check("key mismatch", 409, "key_mismatch", c, m)

	// schema: extra field top-level and nested, non-canonical forms
	extra := bytes.Replace(b2, []byte(`{"schema"`), []byte(`{"domain":"arastirma.example.edu.tr","schema"`), 1)
	c, m = te.post(t, k, extra, testID, nil)
	check("extra top-level", 400, "schema_invalid", c, m)
	nested := bytes.Replace(b2, []byte(`"tls":{`), []byte(`"tls":{"domain":"x.edu.tr",`), 1)
	c, m = te.post(t, k, nested, testID, nil)
	check("extra nested", 400, "schema_invalid", c, m)
	ws := bytes.Replace(b2, []byte(`,"release"`), []byte(`, "release"`), 1)
	c, m = te.post(t, k, ws, testID, nil)
	check("white space", 400, "schema_invalid", c, m)
	dup := bytes.Replace(b2, []byte(`"schema":"rdlultra.heartbeat/v1",`), []byte(`"schema":"Ayşe Kara","schema":"rdlultra.heartbeat/v1",`), 1)
	c, m = te.post(t, k, dup, testID, nil)
	check("duplicate key", 400, "schema_invalid", c, m)
	if v, _ := m["violations"].([]any); len(v) == 0 || strings.Contains(strings.ToLower(string(must(json.Marshal(v)))), "ayşe") {
		t.Errorf("violations: %v", m["violations"])
	}

	// header id differs from the body id (signature is over the header id, so it verifies)
	other := "5b0f7c1e-1111-4222-8333-000000000000"
	c, m = te.post(t, k, b2, other, nil)
	check("id mismatch", 400, "id_mismatch", c, m)

	// accepted, then rate limited (newer sentAt, but within the minimum interval)
	c, m = te.post(t, k, b2, testID, nil)
	check("second", 202, "", c, m)
	te.clk.Add(time.Minute)
	b3 := enc(t, sample(testID, te.clk.Now()))
	c, m = te.post(t, k, b3, testID, nil)
	check("rate limited", 429, "rate_limited", c, m)

	// oversize
	big := append(append([]byte{}, b3[:len(b3)-1]...), []byte(`,"pad":"`+strings.Repeat("x", heartbeat.MaxBodyBytes)+`"}`)...)
	c, m = te.post(t, k, big, testID, nil)
	check("oversize", 413, "body_too_large", c, m)

	in, _ := te.srv.Store.Get(testID)
	if in.Accepted != 2 || in.Latest != string(b2) {
		t.Fatalf("stored: %+v", in)
	}
}

func must(b []byte, _ error) []byte { return b }

func TestRejectBudget(t *testing.T) {
	te := newTenv(t)
	body := enc(t, sample(testID, te.clk.Now()))
	for i := 0; i < RejectBudget; i++ {
		if c, _ := te.post(t, nil, body, testID, nil); c != 401 {
			t.Fatalf("%d: %d", i, c)
		}
	}
	if c, m := te.post(t, nil, body, testID, nil); c != 429 || m["code"] != "rate_limited" {
		t.Fatalf("over budget: %d %v", c, m)
	}
	// a valid signed heartbeat is still answered after the window
	te.clk.Add(time.Minute)
	if c, m := te.post(t, key(t), body, testID, nil); c != 202 {
		t.Fatalf("after window: %d %v", c, m)
	}
}

func TestStorePersistsExactBytesAndNoAddress(t *testing.T) {
	te := newTenv(t)
	k := key(t)
	var sent [][]byte
	for i := 0; i < 3; i++ {
		b := enc(t, sample(testID, te.clk.Now()))
		if c, m := te.post(t, k, b, testID, nil); c != 202 {
			t.Fatalf("%d %v", c, m)
		}
		sent = append(sent, b)
		te.clk.Add(24 * time.Hour)
	}
	if err := te.srv.Store.SetLabel(testID, "Lankaran State University"); err != nil {
		t.Fatal(err)
	}
	st, err := OpenStore(te.dir)
	if err != nil {
		t.Fatal(err)
	}
	h, err := st.History(testID)
	if err != nil || len(h) != 3 {
		t.Fatalf("%v %d", err, len(h))
	}
	for i, e := range h { // newest first
		want := sha256.Sum256(sent[2-i])
		got := sha256.Sum256([]byte(e.Payload))
		if hex.EncodeToString(want[:]) != hex.EncodeToString(got[:]) {
			t.Fatalf("entry %d: bytes differ", i)
		}
	}
	if st.Labels()[testID] != "Lankaran State University" {
		t.Fatal("label not persisted")
	}
	// nothing the client sent besides the payload and its key is stored or logged
	var all bytes.Buffer
	filepath.WalkDir(te.dir, func(p string, d fs.DirEntry, err error) error {
		if err == nil && !d.IsDir() {
			b, _ := os.ReadFile(p)
			all.Write(b)
		}
		return nil
	})
	all.WriteString(te.logs.String())
	for _, leak := range []string{"203.0.113.77", "198.51.100.23", "51234", "X-Forwarded-For"} {
		if strings.Contains(all.String(), leak) {
			t.Fatalf("client address %q stored or logged", leak)
		}
	}
	if !strings.Contains(te.logs.String(), testID) {
		t.Fatal("log should name the installation")
	}
}

func TestHistoryCap(t *testing.T) {
	old := HistoryCap
	HistoryCap = 40
	t.Cleanup(func() { HistoryCap = old })
	st, err := OpenStore(t.TempDir())
	if err != nil {
		t.Fatal(err)
	}
	k := key(t)
	now := time.Date(2026, 1, 1, 0, 0, 0, 0, time.UTC)
	var last []byte
	for i := 0; i < HistoryCap+HistoryCap/10+5; i++ {
		p := sample(testID, now)
		last = enc(t, p)
		if _, err := st.Accept(k.Public().(ed25519.PublicKey), p, last, now, 0); err != nil {
			t.Fatal(err)
		}
		now = now.Add(time.Minute)
	}
	h, _ := st.History(testID)
	if len(h) > HistoryCap+HistoryCap/10 || len(h) < HistoryCap || h[0].Payload != string(last) {
		t.Fatalf("history length %d", len(h))
	}
}

func TestForgetAllowsReenrollment(t *testing.T) {
	te := newTenv(t)
	k1, k2 := key(t), key(t)
	if c, _ := te.post(t, k1, enc(t, sample(testID, te.clk.Now())), testID, nil); c != 202 {
		t.Fatal(c)
	}
	te.clk.Add(time.Hour)
	b := enc(t, sample(testID, te.clk.Now()))
	if c, m := te.post(t, k2, b, testID, nil); c != 409 || m["code"] != "key_mismatch" {
		t.Fatalf("%d %v", c, m)
	}
	// the CLI works on the data directory while the board runs (another Store instance)
	cli, err := OpenStore(te.dir)
	if err != nil {
		t.Fatal(err)
	}
	if err := cli.Forget(testID); err != nil {
		t.Fatal(err)
	}
	if c, m := te.post(t, k2, b, testID, nil); c != 202 || m["enrolled"] != true {
		t.Fatalf("re-enroll: %d %v", c, m)
	}
	in, _ := te.srv.Store.Get(testID)
	if in.Fingerprint != heartbeat.KeyFingerprint(k2.Public().(ed25519.PublicKey)) || in.Accepted != 2 {
		t.Fatalf("%+v", in)
	}
}

// ---- operator UI

type browser struct {
	t   *testing.T
	ts  *httptest.Server
	c   *http.Client
	env *tenv
}

func (te *tenv) browser(t *testing.T) *browser {
	ts := httptest.NewServer(te.h)
	t.Cleanup(ts.Close)
	jar, _ := cookiejar.New(nil)
	te.srv.Cfg.InsecureCookie = true // httptest serves plain http
	return &browser{t: t, ts: ts, env: te, c: &http.Client{Jar: jar, CheckRedirect: func(*http.Request, []*http.Request) error { return http.ErrUseLastResponse }}}
}

func (b *browser) get(path string) (int, string, string) {
	resp, err := b.c.Get(b.ts.URL + path)
	if err != nil {
		b.t.Fatal(err)
	}
	defer resp.Body.Close()
	body, _ := io.ReadAll(resp.Body)
	return resp.StatusCode, resp.Header.Get("Location"), string(body)
}

func (b *browser) post(path string, v url.Values) (int, string) {
	resp, err := b.c.PostForm(b.ts.URL+path, v)
	if err != nil {
		b.t.Fatal(err)
	}
	defer resp.Body.Close()
	return resp.StatusCode, resp.Header.Get("Location")
}

func (te *tenv) code(offset int64) string {
	sec, _ := decodeTOTPSecret(te.op.TOTPSecret)
	return TOTPCode(sec, te.clk.Now().Unix()/30+offset)
}

func (b *browser) login() {
	b.t.Helper()
	if c, loc := b.post("/login", url.Values{"username": {"operator"}, "password": {b.env.pass}, "code": {b.env.code(0)}}); c != 303 || loc != "/" {
		b.t.Fatalf("login: %d %s", c, loc)
	}
}

var csrfRe = regexp.MustCompile(`name="csrf" value="([0-9a-f]{64})"`)

func TestAuth(t *testing.T) {
	te := newTenv(t)
	b := te.browser(t)
	for _, p := range []string{"/", "/i/" + testID, "/?problem=cert"} {
		if c, loc, _ := b.get(p); c != 303 || loc != "/login" {
			t.Fatalf("%s unauthenticated: %d %s", p, c, loc)
		}
	}
	if c, _ := b.post("/i/"+testID+"/label", url.Values{"label": {"x"}}); c != 303 {
		t.Fatalf("label unauthenticated: %d", c)
	}
	bad := func(user, pass, code string) {
		t.Helper()
		if c, _ := b.post("/login", url.Values{"username": {user}, "password": {pass}, "code": {code}}); c != 401 {
			t.Fatalf("bad login %s/%s accepted: %d", user, code, c)
		}
	}
	bad("operator", "wrong password!!", te.code(0))
	bad("operator", te.pass, "000000")
	bad("someone", te.pass, te.code(0))
	b.login()
	if c, _, body := b.get("/"); c != 200 || !strings.Contains(body, "Installations") {
		t.Fatalf("list: %d", c)
	}
	// the same TOTP step cannot be used again
	b2 := te.browser(t)
	if c, _ := b2.post("/login", url.Values{"username": {"operator"}, "password": {te.pass}, "code": {te.code(0)}}); c != 401 {
		t.Fatalf("TOTP reuse accepted: %d", c)
	}
	// lockout after five failures since the last success (the reuse above is the first); then even correct
	// credentials fail
	for i := 0; i < LockoutFailures-1; i++ {
		bad("operator", "wrong password!!", te.code(1))
	}
	te.clk.Add(30 * time.Second)
	if c, _ := b2.post("/login", url.Values{"username": {"operator"}, "password": {te.pass}, "code": {te.code(0)}}); c != 401 {
		t.Fatalf("login during lockout: %d", c)
	}
	te.clk.Add(LockoutWindow)
	b2.login()

	// sessions: idle timeout
	te.clk.Add(SessionIdle + time.Second)
	if c, loc, _ := b2.get("/"); c != 303 || loc != "/login" {
		t.Fatalf("idle session still valid: %d", c)
	}
}

func TestLabelAndCSRF(t *testing.T) {
	te := newTenv(t)
	if c, _ := te.post(t, key(t), enc(t, sample(testID, te.clk.Now())), testID, nil); c != 202 {
		t.Fatal(c)
	}
	b := te.browser(t)
	b.login()
	_, _, page := b.get("/i/" + testID)
	m := csrfRe.FindStringSubmatch(page)
	if m == nil {
		t.Fatal("no csrf token on the detail page")
	}
	if c, _ := b.post("/i/"+testID+"/label", url.Values{"label": {"Uni"}}); c != 403 {
		t.Fatalf("label without CSRF: %d", c)
	}
	if c, _ := b.post("/i/"+testID+"/label", url.Values{"label": {"Uni"}, "csrf": {strings.Repeat("0", 64)}}); c != 403 {
		t.Fatalf("label with wrong CSRF: %d", c)
	}
	if c, _ := b.post("/i/"+testID+"/label", url.Values{"label": {strings.Repeat("x", MaxLabelLen+1)}, "csrf": {m[1]}}); c != 400 {
		t.Fatalf("overlong label: %d", c)
	}
	if c, loc := b.post("/i/"+testID+"/label", url.Values{"label": {"<script>alert(1)</script> Üniversite"}, "csrf": {m[1]}}); c != 303 || !strings.Contains(loc, "saved=1") {
		t.Fatalf("label: %d %s", c, loc)
	}
	_, _, page = b.get("/i/" + testID)
	if strings.Contains(page, "<script>alert") || !strings.Contains(page, "&lt;script&gt;") {
		t.Fatal("label not escaped")
	}
	if !strings.Contains(page, "stored only on this board") {
		t.Fatal("label note missing")
	}
	// exact payload bytes and their sha256 are shown
	in, _ := te.srv.Store.Get(testID)
	sum := sha256.Sum256([]byte(in.Latest))
	if !strings.Contains(page, hex.EncodeToString(sum[:])) {
		t.Fatal("payload sha256 not shown")
	}
	// the only forms are logout and label (view only: no action endpoints exist)
	for _, p := range []string{"/", "/i/" + testID, "/?problem=any"} {
		_, _, body := b.get(p)
		for _, f := range regexp.MustCompile(`<form[^>]*action="([^"]*)"`).FindAllStringSubmatch(body, -1) {
			if f[1] != "/logout" && f[1] != "/i/"+testID+"/label" {
				t.Fatalf("%s: unexpected form %s", p, f[1])
			}
		}
		if strings.Contains(body, "<script") {
			t.Fatalf("%s: script on a page", p)
		}
	}
	// logout needs the CSRF token and ends the session
	if c, _ := b.post("/logout", url.Values{}); c != 403 {
		t.Fatalf("logout without CSRF: %d", c)
	}
	if c, loc := b.post("/logout", url.Values{"csrf": {m[1]}}); c != 303 || loc != "/login" {
		t.Fatalf("logout: %d %s", c, loc)
	}
	if c, _, _ := b.get("/"); c != 303 {
		t.Fatal("session survived logout")
	}
}

func TestSecurityHeaders(t *testing.T) {
	te := newTenv(t)
	w := httptest.NewRecorder()
	te.h.ServeHTTP(w, httptest.NewRequest(http.MethodGet, "/login", nil))
	h := w.Header()
	if !strings.Contains(h.Get("Content-Security-Policy"), "frame-ancestors 'none'") || h.Get("X-Content-Type-Options") != "nosniff" ||
		h.Get("Referrer-Policy") != "no-referrer" || h.Get("Cache-Control") != "no-store" {
		t.Fatalf("%v", h)
	}
	w = httptest.NewRecorder()
	te.h.ServeHTTP(w, httptest.NewRequest(http.MethodGet, "/healthz", nil))
	if w.Code != 200 || w.Body.String() != "ok" {
		t.Fatal("healthz")
	}
}

func TestProblemFilters(t *testing.T) {
	te := newTenv(t)
	ids := map[string]string{}
	add := func(name string, mod func(p *heartbeat.Payload)) {
		id := "5b0f7c1e-1111-4222-8333-" + strings.Repeat("0", 11) + string(rune('0'+len(ids)))
		ids[name] = id
		p := sample(id, te.clk.Now())
		mod(p)
		if c, m := te.post(t, key(t), enc(t, p), id, nil); c != 202 {
			t.Fatalf("%s: %d %v", name, c, m)
		}
	}
	add("ok", func(p *heartbeat.Payload) {})
	add("cert", func(p *heartbeat.Payload) { p.TLS.CertDaysLeft = ip(13) })
	add("backup", func(p *heartbeat.Payload) { p.Backup.LastSuccessAgeHours = ip(27) })
	add("nobackup", func(p *heartbeat.Payload) { p.Backup.LastSuccessAgeHours = nil })
	add("drill", func(p *heartbeat.Payload) { p.Backup.LastDrillAgeDays = ip(92) })
	add("disk", func(p *heartbeat.Payload) { p.Disk.UsedPercent = ip(86) })
	add("behind", func(p *heartbeat.Payload) { p.Release.Version = "0.2.0" })
	add("unhealthy", func(p *heartbeat.Payload) { p.Components.Postgres = "unhealthy" })
	want := map[string][]string{ProblemCert: {"cert"}, ProblemBackup: {"backup", "nobackup"}, ProblemDrill: {"drill"},
		ProblemDisk: {"disk"}, ProblemBehind: {"behind"}, ProblemUnhealthy: {"unhealthy"}, ProblemStale: nil}
	for prob, names := range want {
		rows, _, _ := te.srv.Rows(prob)
		got := map[string]bool{}
		for _, r := range rows {
			got[r.ID] = true
		}
		if len(rows) != len(names) {
			t.Errorf("%s: %d rows, want %v", prob, len(rows), names)
		}
		for _, n := range names {
			if !got[ids[n]] {
				t.Errorf("%s: %s missing", prob, n)
			}
		}
	}
	if rows, _, latest := te.srv.Rows(""); len(rows) != 8 || latest != "0.3.0" {
		t.Fatalf("all: %d latest %s", len(rows), latest)
	}
	// behind against a configured latest release
	te.srv.Cfg.LatestVersion = "0.4.0-rc.1"
	if rows, _, _ := te.srv.Rows(ProblemBehind); len(rows) != 8 {
		t.Fatalf("behind 0.4.0-rc.1: %d", len(rows))
	}
	te.srv.Cfg.LatestVersion = ""
	// stale: the clock moves past FLEET_STALE_AFTER; only the installation that keeps sending is fresh
	te.clk.Add(49 * time.Hour)
	if c, _ := te.post(t, key(t), enc(t, sample(ids["ok"], te.clk.Now())), ids["ok"], nil); c != 409 { // other key
		t.Fatal("expected key mismatch")
	}
	rows, counts, _ := te.srv.Rows(ProblemStale)
	if len(rows) != 8 || counts[ProblemStale] != 8 {
		t.Fatalf("stale: %d", len(rows))
	}
	b := te.browser(t)
	b.login()
	_, _, page := b.get("/?problem=disk")
	if !strings.Contains(page, "disk &gt; 85 %") || !strings.Contains(page, `aria-current="page"`) {
		t.Fatal("filter page")
	}
}

func TestSemver(t *testing.T) {
	for _, c := range [][3]any{{"0.2.0", "0.3.0", -1}, {"0.3.0-rc.1", "0.3.0", -1}, {"0.3.0-beta.2", "0.3.0-rc.1", -1},
		{"1.0.0", "0.99.99", 1}, {"0.3.0", "0.3.0", 0}} {
		if got := compareSemver(c[0].(string), c[1].(string)); got != c[2].(int) {
			t.Errorf("%v: %d", c, got)
		}
	}
	if semverValid("unknown") || semverValid("dev") || !semverValid("0.2.0") {
		t.Fatal("semverValid")
	}
}

func TestOperatorFile(t *testing.T) {
	op, err := NewOperator("ops", "short", 1000)
	if err == nil || op != nil {
		t.Fatal("short password accepted")
	}
	op, err = NewOperator("ops", "long enough password", 1000)
	if err != nil {
		t.Fatal(err)
	}
	if !op.passwordOK("long enough password") || op.passwordOK("long enough passwore") {
		t.Fatal("passwordOK")
	}
	if !strings.HasPrefix(op.OTPAuthURI(), "otpauth://totp/") || !strings.Contains(op.OTPAuthURI(), "secret="+op.TOTPSecret) {
		t.Fatal(op.OTPAuthURI())
	}
	p := filepath.Join(t.TempDir(), "op.json")
	b, _ := json.Marshal(op)
	os.WriteFile(p, b, 0o600)
	if _, err := LoadOperator(p); err != nil {
		t.Fatal(err)
	}
	if os.PathSeparator == '/' {
		os.Chmod(p, 0o644)
		if _, err := LoadOperator(p); err == nil {
			t.Fatal("world-readable operator file accepted")
		}
	}
	if _, err := LoadOperator(filepath.Join(t.TempDir(), "missing.json")); err == nil {
		t.Fatal("missing file accepted")
	}
	// RFC 6238 test vector (SHA-1, T = 59 s → 94287082, last 6 digits)
	if TOTPCode([]byte("12345678901234567890"), 59/30) != "287082" {
		t.Fatal("TOTP vector")
	}
}

func TestConfigFromEnv(t *testing.T) {
	t.Setenv("FLEET_MIN_INTERVAL", "1m")
	t.Setenv("FLEET_LATEST_VERSION", "0.3.0")
	c, err := ConfigFromEnv()
	if err != nil || c.MinInterval != time.Minute || c.Listen != ":8090" || c.StaleAfter != 48*time.Hour || c.InsecureCookie {
		t.Fatalf("%v %+v", err, c)
	}
	t.Setenv("FLEET_LATEST_VERSION", "latest")
	if _, err := ConfigFromEnv(); err == nil {
		t.Fatal("invalid latest version accepted")
	}
}
