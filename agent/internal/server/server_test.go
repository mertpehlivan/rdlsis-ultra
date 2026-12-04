package server

import (
	"bufio"
	"bytes"
	"context"
	"encoding/json"
	"io"
	"net/http"
	"net/http/httptest"
	"os"
	"path/filepath"
	"strings"
	"testing"
	"time"

	"rdlultra.net/agent/internal/auth"
	"rdlultra.net/agent/internal/config"
	"rdlultra.net/agent/internal/docker"
	"rdlultra.net/agent/internal/jobs"
	"rdlultra.net/agent/internal/ops"
)

// stubDocker answers like a daemon without containers; anything else is unexpected in these tests.
type stubDocker struct{ ops.Docker }

func (stubDocker) ListContainers(context.Context, bool, ...string) ([]docker.Container, error) {
	return nil, nil
}
func (stubDocker) Info(context.Context) (*docker.Info, error) {
	return &docker.Info{ServerVersion: "test"}, nil
}

func setup(t *testing.T) (*httptest.Server, []byte) {
	t.Helper()
	home := t.TempDir()
	os.MkdirAll(filepath.Join(home, "config", "caddy", "state"), 0o755)
	cfg := &config.Config{Home: home, Project: "rdlultra", StaleAfter: time.Hour, Version: "0.2.0", Channel: "stable"}
	svc := ops.New(cfg, stubDocker{}, time.Now)
	st, _ := jobs.OpenStore(filepath.Join(home, "agent", "state"))
	lk, _ := jobs.NewLockManager(filepath.Join(home, "agent", "state"), time.Hour, time.Now)
	eng := jobs.NewEngine(st, lk, svc.Ops(), time.Now)
	eng.ArtifactsDir = filepath.Join(home, "agent", "artifacts")
	svc.Engine = eng
	key := bytes.Repeat([]byte{42}, 32)
	s := &Server{Ops: svc, Engine: eng, PingEvery: 50 * time.Millisecond, Verifier: &auth.Verifier{
		Keys: auth.NewStaticKeys(key), Nonces: auth.NewNonceCache(2*time.Minute, 1000), Now: time.Now, NotBefore: time.Now().Add(-time.Minute)}}
	ts := httptest.NewServer(WithSource("panel", s.Handler()))
	t.Cleanup(ts.Close)
	return ts, key
}

func call(t *testing.T, ts *httptest.Server, key []byte, method, path string, body any, hdr map[string]string) (*http.Response, map[string]any) {
	t.Helper()
	var b []byte
	if body != nil {
		b, _ = json.Marshal(body)
	}
	r, _ := http.NewRequest(method, ts.URL+path, bytes.NewReader(b))
	for k, v := range hdr {
		r.Header.Set(k, v)
	}
	if key != nil {
		if err := auth.SignRequest(r, key, b, time.Now()); err != nil {
			t.Fatal(err)
		}
	}
	resp, err := http.DefaultClient.Do(r)
	if err != nil {
		t.Fatal(err)
	}
	defer resp.Body.Close()
	var m map[string]any
	raw, _ := io.ReadAll(resp.Body)
	_ = json.Unmarshal(raw, &m)
	return resp, m
}

func TestAuthAndProblemFormat(t *testing.T) {
	ts, key := setup(t)
	resp, m := call(t, ts, nil, "GET", "/v1/status", nil, nil)
	if resp.StatusCode != 401 || m["code"] != "auth_missing" || resp.Header.Get("Content-Type") != "application/problem+json" ||
		m["type"] != "https://rdlultra.net/problems/auth_missing" {
		t.Fatalf("%d %v", resp.StatusCode, m)
	}
	if resp, _ := call(t, ts, nil, "GET", "/v1/health", nil, nil); resp.StatusCode != 200 {
		t.Fatal("health needs no auth")
	}
	if resp, m := call(t, ts, key, "GET", "/v1/status", nil, nil); resp.StatusCode != 200 || m["agent"] == nil {
		t.Fatalf("status %d %v", resp.StatusCode, m)
	}
	if resp, m := call(t, ts, key, "GET", "/v1/nope", nil, nil); resp.StatusCode != 404 || m["code"] != "not_found" {
		t.Fatalf("%d %v", resp.StatusCode, m)
	}
}

func TestNotImplementedCarriesPhase(t *testing.T) {
	ts, key := setup(t)
	resp, m := call(t, ts, key, "POST", "/v1/jobs", map[string]any{"type": "update.run", "params": map[string]any{}, "requestedBy": "user:1", "reason": "new version"}, nil)
	if resp.StatusCode != 501 || m["code"] != "not_implemented" || m["phase"] != "O5" {
		t.Fatalf("%d %v", resp.StatusCode, m)
	}
	for path, phase := range map[string]string{"/v1/updates": "O5", "/v1/certs": "O6"} {
		resp, m := call(t, ts, key, "GET", path, nil, nil)
		if resp.StatusCode != 501 || m["phase"] != phase {
			t.Fatalf("%s: %d %v", path, resp.StatusCode, m)
		}
	}
	resp, m = call(t, ts, key, "GET", "/v1/ops", nil, nil)
	if resp.StatusCode != 200 || len(m["operations"].([]any)) < 20 {
		t.Fatalf("catalog %v", m)
	}
	found := false
	for _, o := range m["operations"].([]any) {
		op := o.(map[string]any)
		switch op["type"] {
		case "secret.rotate":
			found = true
			if op["fourEyes"] != false || op["fourEyesWhen"] != "secret=kek" {
				t.Fatalf("secret.rotate four-eyes classification: %v", op)
			}
		case "backup.restore", "update.rollback":
			if op["fourEyes"] != true {
				t.Fatalf("%v", op)
			}
		default:
			if _, has := op["fourEyesWhen"]; has {
				t.Fatalf("unexpected fourEyesWhen: %v", op)
			}
		}
	}
	if !found {
		t.Fatal("secret.rotate missing from the catalogue")
	}
	resp, m = call(t, ts, key, "POST", "/v1/lock/break", map[string]any{"requestedBy": "user:1", "reason": "nothing is locked here"}, nil)
	if resp.StatusCode != 404 || m["code"] != "lock_not_held" {
		t.Fatalf("break without lock: %d %v", resp.StatusCode, m)
	}
}

func TestJobSubmitIdempotencyAndLogs(t *testing.T) {
	ts, key := setup(t)
	body := map[string]any{"type": "maintenance.on", "params": map[string]any{}, "requestedBy": "user:1", "reason": "planned work"}
	resp, j := call(t, ts, key, "POST", "/v1/jobs", body, map[string]string{"Idempotency-Key": "abc"})
	if resp.StatusCode != 202 || resp.Header.Get("Location") != "/v1/jobs/"+j["id"].(string) || j["source"] != "panel" {
		t.Fatalf("%d %v", resp.StatusCode, j)
	}
	resp2, j2 := call(t, ts, key, "POST", "/v1/jobs", body, map[string]string{"Idempotency-Key": "abc"})
	if resp2.StatusCode != 200 || j2["id"] != j["id"] {
		t.Fatalf("replay %d %v", resp2.StatusCode, j2)
	}
	id := j["id"].(string)
	// long-poll until terminal
	after := 0.0
	var state string
	for i := 0; i < 50; i++ {
		_, m := call(t, ts, key, "GET", "/v1/jobs/"+id+"/logs?after="+jsonNum(after)+"&wait=2", nil, nil)
		after = m["nextAfter"].(float64)
		state = m["state"].(string)
		if m["terminal"] == true && len(m["lines"].([]any)) == 0 {
			break
		}
	}
	if state != "SUCCEEDED" || after < 3 {
		t.Fatalf("state %s after %v", state, after)
	}
	// SSE replays from Last-Event-ID and ends with "end"
	r, _ := http.NewRequest("GET", ts.URL+"/v1/jobs/"+id+"/logs", nil)
	r.Header.Set("Accept", "text/event-stream")
	r.Header.Set("Last-Event-ID", "1")
	_ = auth.SignRequest(r, key, nil, time.Now())
	sresp, err := http.DefaultClient.Do(r)
	if err != nil {
		t.Fatal(err)
	}
	defer sresp.Body.Close()
	if cc := sresp.Header.Get("Cache-Control"); cc != "no-cache, no-transform" || sresp.Header.Get("X-Accel-Buffering") != "no" ||
		!strings.HasPrefix(sresp.Header.Get("Content-Type"), "text/event-stream") {
		t.Fatalf("SSE headers: %v", sresp.Header)
	}
	var events []string
	var firstID string
	sc := bufio.NewScanner(sresp.Body)
	for sc.Scan() {
		line := sc.Text()
		if strings.HasPrefix(line, "event: ") {
			events = append(events, strings.TrimPrefix(line, "event: "))
		}
		if strings.HasPrefix(line, "id: ") && firstID == "" {
			firstID = strings.TrimPrefix(line, "id: ")
		}
	}
	if firstID != "2" || events[len(events)-1] != "end" || !contains(events, "state") {
		t.Fatalf("sse first id %s events %v", firstID, events)
	}
	// replaying the very same signed request fails
	r2, _ := http.NewRequest("GET", ts.URL+"/v1/status", nil)
	_ = auth.SignRequest(r2, key, nil, time.Now())
	r3 := r2.Clone(r2.Context())
	resp4, _ := http.DefaultClient.Do(r2)
	resp4.Body.Close()
	resp5, _ := http.DefaultClient.Do(r3)
	resp5.Body.Close()
	if resp4.StatusCode != 200 || resp5.StatusCode != 401 {
		t.Fatalf("replay: %d then %d", resp4.StatusCode, resp5.StatusCode)
	}
}

func TestBadInput(t *testing.T) {
	ts, key := setup(t)
	if resp, m := call(t, ts, key, "POST", "/v1/jobs", map[string]any{"type": "maintenance.on", "requestedBy": "u", "reason": "x y z w", "evil": 1}, nil); resp.StatusCode != 400 {
		t.Fatalf("unknown field accepted: %v", m)
	}
	if resp, _ := call(t, ts, key, "GET", "/v1/jobs/..%2F..%2Fetc", nil, nil); resp.StatusCode != 404 {
		t.Fatalf("path trick: %d", resp.StatusCode)
	}
	if resp, m := call(t, ts, key, "POST", "/v1/lock/break", map[string]any{"requestedBy": "u", "reason": "a long enough reason"}, nil); resp.StatusCode != 404 {
		t.Fatalf("break without lock: %d %v", resp.StatusCode, m)
	}
	if resp, _ := call(t, ts, key, "GET", "/v1/jobs?limit=9999", nil, nil); resp.StatusCode != 400 {
		t.Fatal("limit not bounded")
	}
}

func jsonNum(f float64) string { b, _ := json.Marshal(f); return string(b) }

func contains(s []string, v string) bool {
	for _, x := range s {
		if x == v {
			return true
		}
	}
	return false
}
