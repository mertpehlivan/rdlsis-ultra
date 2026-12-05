package ops

import (
	"bytes"
	"context"
	"encoding/json"
	"fmt"
	"io"
	"log/slog"
	"net/http"
	"net/http/httptest"
	"os"
	"path/filepath"
	"strings"
	"sync"
	"testing"
	"time"

	"rdlultra.net/agent/internal/docker"
	"rdlultra.net/agent/internal/fleet"
	"rdlultra.net/agent/internal/heartbeat"
)

// personal and institution-specific data seeded everywhere the agent can read (K28 acceptance: none of it may
// reach the payload).
var seeded = []string{
	"arastirma.example.edu.tr", "www.example.edu.tr", "203.0.113.17", "10.20.30.40", "it-admin@example.edu.tr",
	"ayse.kara@example.edu.tr", "Ayşe", "Kara", "Əli Həsənov", "Mehmet Öztürk", "0000-0002-1825-0097",
	"10.1000/xyz123", "10.5281/zenodo.1234567", "proxy.example.edu.tr", "LABÜ", "hunter2", "sidecar-ayse",
}

func installSettings(t *testing.T, te *tenv, fleetOn *bool) {
	t.Helper()
	st := DefaultSettings()
	st.Site.Domain = "arastirma.example.edu.tr"
	st.Site.AdditionalDomains = []string{"www.example.edu.tr"}
	st.TLS = TLSSettings{Mode: TLSModeACME, ACMECa: ACMELetsEncrypt, ACMEEmail: "it-admin@example.edu.tr"}
	st.Proxy = ProxySettings{HTTPProxy: "http://proxy.example.edu.tr:3128", NoProxy: "10.20.30.40"}
	if fleetOn != nil {
		st.Fleet = &FleetSettings{Heartbeat: *fleetOn}
	}
	st.normalize()
	if err := writeInstalled(filepath.Join(te.home, "config"), &InstalledSettings{Schema: SettingsSchema, Version: 7, Source: "applied",
		AppliedAt: time.Now().UTC().Truncate(time.Second), Settings: st}); err != nil {
		t.Fatal(err)
	}
}

func boolp(b bool) *bool { return &b }

// seedPersonalData fills every source of the payload builder with institution- and person-specific values.
func seedPersonalData(t *testing.T, te *tenv) {
	t.Helper()
	cfg := filepath.Join(te.home, "config")
	os.WriteFile(filepath.Join(cfg, "installation-id"), []byte("5b0f7c1e-0000-4000-8000-000000000001\n"), 0o644)
	os.WriteFile(filepath.Join(cfg, "ultra.env"), []byte("DOMAIN=arastirma.example.edu.tr\nSERVER_IP=203.0.113.17\n"+
		"PUBLIC_BASE_URL=https://arastirma.example.edu.tr\nHTTPS_PROXY=http://proxy.example.edu.tr:3128\nNO_PROXY=10.20.30.40\n"+
		"ACME_EMAIL=it-admin@example.edu.tr\nSMTP_PASSWORD=hunter2\nULTRA_VERSION=0.2.0\nULTRA_CHANNEL=stable\n"), 0o644)
	installSettings(t, te, boolp(true))
	te.d.addService("rdlultra", "sidecar-ayse", "none", "Ayşe Kara logged in")
	// hardening audit with personal data in findings and facts; only the counts may leave
	os.MkdirAll(filepath.Join(te.home, "agent", "state", "hardening"), 0o700)
	hr := HardeningResult{Schema: HardeningSchema, At: time.Now().UTC(), Version: "0.2.0", AgentVersion: "0.2.0",
		Counts: map[string]int{HPass: 21, HWarn: 3, HFail: 2, HSkip: 1},
		Checks: []HCheck{{ID: "mfa", Category: "identity", Status: HFail, Summary: "ayse.kara@example.edu.tr has no MFA (Ayşe Kara)",
			Facts: map[string]any{"domain": "arastirma.example.edu.tr", "ip": "203.0.113.17", "orcid": "0000-0002-1825-0097"}}}}
	b, _ := json.Marshal(hr)
	os.WriteFile(filepath.Join(te.home, "agent", "state", "hardening", "latest.json"), b, 0o600)
	// a passed restore drill whose report names people and DOIs
	os.MkdirAll(te.svc.verifyDir(), 0o700)
	vr := VerifyReport{Backup: "20261201T023000Z", Status: "valid", VerifiedAt: time.Now().UTC(), DumpFile: "Mehmet Öztürk 10.1000/xyz123",
		Problems: []string{"Əli Həsənov 10.5281/zenodo.1234567"}, Drill: &DrillReport{Passed: true, At: time.Now().Add(-40 * 24 * time.Hour).UTC(),
			LastWrite: "ayse.kara@example.edu.tr", Problems: []string{"LABÜ"}}}
	b, _ = json.Marshal(vr)
	os.WriteFile(filepath.Join(te.svc.verifyDir(), "20261201T023000Z.json"), b, 0o600)
	// an open rdl-sis import session with a source host and names in it
	sess := filepath.Join(te.home, "import", "6f1d2c3b-4a59-4e8f-9a0b-1c2d3e4f5a6b")
	os.MkdirAll(sess, 0o700)
	os.WriteFile(filepath.Join(sess, "source.json"), []byte(`{"host":"10.20.30.40","user":"Ayşe Kara","db":"rdlsis_labu"}`), 0o600)
}

// TestHeartbeatPayloadCarriesNoPersonalData is the K28 acceptance at agent level: with personal data seeded in
// settings, ultra.env, services, hardening findings, drill reports and import sessions, the built payload is valid
// against the shared schema and contains none of it.
func TestHeartbeatPayloadCarriesNoPersonalData(t *testing.T) {
	te := newTenv(t)
	seedPersonalData(t, te)
	out := te.svc.HeartbeatPreview(context.Background())
	text := out["payloadText"].(string)
	if out["schemaValid"] != true {
		t.Fatalf("invalid: %v", out["violations"])
	}
	for _, s := range seeded {
		if strings.Contains(strings.ToLower(text), strings.ToLower(s)) {
			t.Errorf("payload contains seeded value %q: %s", s, text)
		}
	}
	var p heartbeat.Payload
	d := json.NewDecoder(strings.NewReader(text))
	d.DisallowUnknownFields()
	if err := d.Decode(&p); err != nil {
		t.Fatal(err)
	}
	if p.InstallationID != "5b0f7c1e-0000-4000-8000-000000000001" || p.TLS.Mode != "acme" || p.Settings.Version != 7 ||
		p.Hardening == nil || p.Hardening.Pass != 21 || p.Hardening.Fail != 2 || !p.Import.SessionOpen ||
		p.Backup.LastDrillAgeDays == nil || *p.Backup.LastDrillAgeDays != 40 || p.Components.API != heartbeat.Healthy ||
		p.Components.S3 != heartbeat.Running || p.Components.Agent != heartbeat.Healthy || p.Release.Version != "0.2.0" {
		t.Fatalf("payload facts: %s", text)
	}
	if out["state"] != HBEnabled || out["enabled"] != true || out["sha256"] != sha256Hex([]byte(text)) {
		t.Fatalf("preview: %v %v", out["state"], out["enabled"])
	}
}

// board starts the real fleet board handler on a test server.
func board(t *testing.T) (*httptest.Server, *fleet.Store) {
	t.Helper()
	st, err := fleet.OpenStore(t.TempDir())
	if err != nil {
		t.Fatal(err)
	}
	srv, err := fleet.New(&fleet.Config{MinInterval: 0, StaleAfter: 48 * time.Hour}, st, nil, time.Now, slog.New(slog.NewTextHandler(io.Discard, nil)))
	if err != nil {
		t.Fatal(err)
	}
	ts := httptest.NewServer(srv.Handler())
	t.Cleanup(ts.Close)
	return ts, st
}

// curlInFake makes the fake Docker run the heartbeat container like curl would: it reads the body from the bind
// mount and the headers from the environment and posts to the URL, recording the specs it ran.
func curlInFake(t *testing.T, te *tenv) *[]docker.CreateSpec {
	t.Helper()
	var mu sync.Mutex
	var specs []docker.CreateSpec
	te.d.run = func(ctx context.Context, step string, spec docker.CreateSpec) ([]string, int) {
		if step != "heartbeat" {
			return nil, 0
		}
		mu.Lock()
		specs = append(specs, spec)
		mu.Unlock()
		env := map[string]string{}
		for _, e := range spec.Env {
			k, v, _ := strings.Cut(e, "=")
			env[k] = v
		}
		dir := spec.Mounts[0].Source
		body, err := os.ReadFile(filepath.Join(dir, "body.json"))
		if err != nil {
			return []string{"curl_exit=26"}, 0
		}
		req, _ := http.NewRequestWithContext(ctx, http.MethodPost, env["HB_URL"], bytes.NewReader(body))
		req.Header.Set("Content-Type", "application/json")
		req.Header.Set(heartbeat.HeaderInstallation, env["HB_ID"])
		req.Header.Set(heartbeat.HeaderTimestamp, env["HB_TS"])
		req.Header.Set(heartbeat.HeaderPublicKey, env["HB_KEY"])
		req.Header.Set(heartbeat.HeaderSignature, env["HB_SIG"])
		resp, err := http.DefaultClient.Do(req)
		if err != nil {
			return []string{"curl_exit=7"}, 0
		}
		defer resp.Body.Close()
		rb, _ := io.ReadAll(resp.Body)
		os.WriteFile(filepath.Join(dir, "resp"), rb, 0o644)
		return []string{fmt.Sprintf("http_code=%d", resp.StatusCode)}, 0
	}
	return &specs
}

// TestHeartbeatSendsSignedPayloadThroughProxy: the attempt runs as a one-off curl container on the egress network
// with the settings' outbound proxy, the real board accepts and stores exactly the bytes the panel shows.
func TestHeartbeatSendsSignedPayloadThroughProxy(t *testing.T) {
	te := newTenv(t)
	seedPersonalData(t, te)
	ts, st := board(t)
	te.svc.Cfg.HeartbeatURL, te.svc.Cfg.HeartbeatAllowHTTP, te.svc.Cfg.EgressNetwork = ts.URL+"/v1/heartbeat", true, "bridge"
	specs := curlInFake(t, te)
	rec := te.svc.SendHeartbeat(context.Background())
	if rec == nil || rec.Result != HBAccepted || rec.HTTPStatus == nil || *rec.HTTPStatus != 202 {
		t.Fatalf("send: %+v", rec)
	}
	if len(*specs) != 1 {
		t.Fatalf("containers: %d", len(*specs))
	}
	sp := (*specs)[0]
	envs := strings.Join(sp.Env, "\n")
	for _, want := range []string{"HTTPS_PROXY=http://proxy.example.edu.tr:3128", "https_proxy=http://proxy.example.edu.tr:3128", "NO_PROXY=10.20.30.40"} {
		if !strings.Contains(envs, want) {
			t.Errorf("container env lacks %s", want)
		}
	}
	if sp.NetworkMode != "bridge" || sp.Image != "backup:test" || !strings.Contains(sp.Entrypoint[2], "--proto") {
		t.Fatalf("spec: %+v", sp)
	}
	// the stored entry is byte-equal to what the panel shows as sent
	hist, err := st.History("5b0f7c1e-0000-4000-8000-000000000001")
	if err != nil || len(hist) != 1 || hist[0].Payload != rec.PayloadText {
		t.Fatalf("history %v %v", err, hist)
	}
	prev := te.svc.HeartbeatPreview(context.Background())
	last := prev["last"].(*HeartbeatSend)
	if last.PayloadText != hist[0].Payload || last.Sha256 != sha256Hex([]byte(hist[0].Payload)) || prev["lastSuccessAt"] == nil {
		t.Fatalf("panel state differs from the board")
	}
	// the private key stays on the host (0600), the transport directory is gone
	if fi, err := os.Stat(filepath.Join(te.home, "secrets", hbKeyFile)); err != nil || (os.PathSeparator == '/' && fi.Mode().Perm() != 0o600) {
		t.Fatalf("key: %v", err)
	}
	if ents, _ := os.ReadDir(te.svc.heartbeatDir()); len(ents) != 1 {
		t.Fatalf("leftovers in %s: %d", te.svc.heartbeatDir(), len(ents))
	}
	// a second send is newer and accepted with the same (enrolled) key
	time.Sleep(1100 * time.Millisecond)
	if rec2 := te.svc.SendHeartbeat(context.Background()); rec2.Result != HBAccepted {
		t.Fatalf("second: %+v", rec2)
	}
	// a new key for the same installation id is refused by the board (TOFU)
	os.Remove(filepath.Join(te.home, "secrets", hbKeyFile))
	time.Sleep(1100 * time.Millisecond)
	if rec3 := te.svc.SendHeartbeat(context.Background()); rec3.Result != HBRejected || rec3.ErrorCode != "key_mismatch" {
		t.Fatalf("other key: %+v", rec3)
	}
}

// TestHeartbeatOptOut: switched off in the settings, by the host flag or not yet recorded → nothing is built into a
// request, no container runs, the loop schedules nothing.
func TestHeartbeatOptOut(t *testing.T) {
	te := newTenv(t)
	seedPersonalData(t, te)
	ts, st := board(t)
	te.svc.Cfg.HeartbeatURL, te.svc.Cfg.HeartbeatAllowHTTP = ts.URL+"/v1/heartbeat", true
	specs := curlInFake(t, te)
	te.svc.Cfg.HeartbeatInterval = time.Minute
	cases := []struct {
		state string
		setup func()
	}{
		{HBDisabled, func() { installSettings(t, te, boolp(false)) }},
		{HBAwaitingSettings, func() { installSettings(t, te, nil) }},
		{HBHostDisabled, func() {
			installSettings(t, te, boolp(true))
			os.WriteFile(filepath.Join(te.home, "config", "heartbeat.disabled"), nil, 0o644)
		}},
	}
	for _, c := range cases {
		c.setup()
		if on, state := te.svc.HeartbeatEnabled(); on || state != c.state {
			t.Fatalf("%s: enabled=%v state=%s", c.state, on, state)
		}
		if rec := te.svc.SendHeartbeat(context.Background()); rec != nil {
			t.Fatalf("%s: sent %+v", c.state, rec)
		}
		// the loop: many ticks with the clock far ahead schedule and send nothing
		now := time.Now()
		for i := 0; i < 5; i++ {
			te.svc.Now = func() time.Time { return now.Add(time.Duration(i) * time.Hour) }
			te.svc.heartbeatTick(context.Background())
		}
		te.svc.Now = time.Now
		if te.svc.HeartbeatPreview(context.Background())["nextAttemptAt"].(*time.Time) != nil {
			t.Fatalf("%s: an attempt is scheduled", c.state)
		}
	}
	if len(*specs) != 0 || len(st.List()) != 0 {
		t.Fatalf("something was sent while switched off: %d containers", len(*specs))
	}
	// switched on again: the loop schedules the first attempt within a quarter interval and sends it
	os.Remove(filepath.Join(te.home, "config", "heartbeat.disabled"))
	installSettings(t, te, boolp(true))
	te.svc.heartbeatTick(context.Background())
	next := te.svc.HeartbeatPreview(context.Background())["nextAttemptAt"].(*time.Time)
	if next == nil || next.After(time.Now().Add(16*time.Second)) {
		t.Fatalf("first attempt not scheduled soon: %v", next)
	}
	later := next.Add(time.Second)
	te.svc.Now = func() time.Time { return later }
	te.svc.heartbeatTick(context.Background())
	if len(*specs) != 1 || len(st.List()) != 1 {
		t.Fatalf("resumed send missing: %d", len(*specs))
	}
	// a schedule left by a longer interval (lab: installed with 24 h, then switched to 1 min) is pulled in
	te.svc.Now = time.Now
	hs := te.svc.loadHeartbeatState()
	far := time.Now().Add(50 * time.Minute)
	hs.NextAttemptAt, hs.LastSuccessAt = &far, nil
	te.svc.saveHeartbeatState(hs)
	te.svc.heartbeatTick(context.Background())
	if n := te.svc.loadHeartbeatState().NextAttemptAt; n == nil || n.After(time.Now().Add(16*time.Second)) {
		t.Fatalf("stale schedule kept: %v", n)
	}
}

// TestHeartbeatFailuresAreSilentWithBackoff: an unreachable board, an http endpoint without the lab flag and a
// rejecting board are recorded with codes; the next attempt backs off; nothing panics or blocks.
func TestHeartbeatFailuresAreSilentWithBackoff(t *testing.T) {
	te := newTenv(t)
	seedPersonalData(t, te)
	var calls int
	te.svc.HeartbeatTransport = func(ctx context.Context, endpoint string, h map[string]string, body []byte) (int, []byte, error) {
		calls++
		return 0, nil, io.ErrUnexpectedEOF
	}
	te.svc.Cfg.HeartbeatURL = "https://fleet.example/v1/heartbeat"
	r1 := te.svc.SendHeartbeat(context.Background())
	r2 := te.svc.SendHeartbeat(context.Background())
	if r1.Result != HBFailed || r1.ErrorCode != "unreachable" || r2.Result != HBFailed || calls != 2 {
		t.Fatalf("%+v %+v", r1, r2)
	}
	st := te.svc.loadHeartbeatState()
	if st.Failures != 2 || st.NextAttemptAt == nil || st.NextAttemptAt.Sub(r2.At) < 29*time.Minute || st.LastSuccessAt != nil {
		t.Fatalf("backoff: %+v", st)
	}
	te.svc.Cfg.HeartbeatURL = "http://fleet.example/v1/heartbeat" // plain http without ULTRA_HEARTBEAT_ALLOW_HTTP
	if r := te.svc.SendHeartbeat(context.Background()); r.Result != HBRefused || r.ErrorCode != "endpoint_invalid" || calls != 2 {
		t.Fatalf("http endpoint: %+v", r)
	}
	te.svc.Cfg.HeartbeatURL = "https://fleet.example/v1/heartbeat"
	te.svc.HeartbeatTransport = func(context.Context, string, map[string]string, []byte) (int, []byte, error) {
		return 400, []byte(`{"code":"schema_invalid","violations":["$: x"]}`), nil
	}
	if r := te.svc.SendHeartbeat(context.Background()); r.Result != HBRejected || r.ErrorCode != "schema_invalid" || *r.HTTPStatus != 400 {
		t.Fatalf("rejected: %+v", r)
	}
	te.svc.HeartbeatTransport = func(context.Context, string, map[string]string, []byte) (int, []byte, error) {
		return 502, []byte(`<html>Ayşe</html>`), nil
	}
	if r := te.svc.SendHeartbeat(context.Background()); r.Result != HBFailed || r.ErrorCode != "http_error" {
		t.Fatalf("502: %+v", r)
	}
	// without a backup image the container transport refuses (nothing to run curl in)
	te.svc.HeartbeatTransport = nil
	te.svc.Cfg.BackupImage = ""
	if r := te.svc.SendHeartbeat(context.Background()); r.Result != HBRefused || r.ErrorCode != "not_configured" {
		t.Fatalf("no image: %+v", r)
	}
}

func TestInstallationIDIsRandomWhenMissing(t *testing.T) {
	te := newTenv(t)
	p := filepath.Join(te.home, "config", "installation-id")
	os.MkdirAll(filepath.Dir(p), 0o755)
	os.WriteFile(p, []byte("arastirma.example.edu.tr\n"), 0o644) // never accepted as an id
	a := te.svc.InstallationID()
	if !hbInstallationRe(a) || a == "arastirma.example.edu.tr" {
		t.Fatalf("id %q", a)
	}
	if b := te.svc.InstallationID(); b != a {
		t.Fatal("id not stored")
	}
	os.Remove(p)
	if c := te.svc.InstallationID(); c == a || !hbInstallationRe(c) {
		t.Fatal("not random")
	}
}

// TestBootstrapRecordsHeartbeatDefault: a fresh installation sends by default (K28); a pre-O8 document without the
// section stays without it (the API carries the panel decision over).
func TestBootstrapRecordsHeartbeatDefault(t *testing.T) {
	dir := t.TempDir()
	tpl := templatesDir(t)
	if _, err := Bootstrap(BootstrapOptions{Templates: tpl, ConfigDir: dir, ServerIP: "203.0.113.17"}); err != nil {
		t.Fatal(err)
	}
	in, err := readInstalled(dir)
	if err != nil || in.Settings.Fleet == nil || !in.Settings.Fleet.Heartbeat {
		t.Fatalf("fleet default: %v %+v", err, in)
	}
	if b, _ := json.Marshal(DefaultSettings()); strings.Contains(string(b), "fleet") {
		t.Fatal("documents without a decision must not invent one")
	}
}
