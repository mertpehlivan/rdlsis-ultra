package ops

import (
	"archive/zip"
	"context"
	"crypto/hmac"
	"crypto/sha256"
	"encoding/hex"
	"encoding/json"
	"fmt"
	"io"
	"os"
	"path/filepath"
	"reflect"
	"sort"
	"strings"
	"testing"
	"time"

	"rdlultra.net/agent/internal/config"
	"rdlultra.net/agent/internal/docker"
	"rdlultra.net/agent/internal/jobs"
)

type tenv struct {
	home string
	d    *fakeDocker
	svc  *Service
	eng  *jobs.Engine
}

var hmacKeyHex = strings.Repeat("ab", 32)

func newTenv(t *testing.T) *tenv {
	t.Helper()
	home := t.TempDir()
	for _, d := range []string{"agent/state", "agent/artifacts", "backups/base", "backups/wal", "config/caddy/state", "secrets"} {
		os.MkdirAll(filepath.Join(home, d), 0o700)
	}
	os.WriteFile(filepath.Join(home, "secrets", "backup_hmac.key"), []byte(hmacKeyHex+"\n"), 0o600)
	cfg := &config.Config{Home: home, Project: "rdlultra", StackNetwork: "rdlultra_backend", BackupImage: "backup:test",
		S3Volume: "rdlultra_s3data", BackupsMount: filepath.Join(home, "backups"), BackupSecretsMount: filepath.Join(home, "secrets/runtime/backup"),
		RestoreSecretsMount: filepath.Join(home, "secrets/runtime/restore"), BackupScriptsMount: filepath.Join(home, "config/backup"),
		RetentionDays: "35", StaleAfter: 2 * time.Hour, Version: "0.2.0", Channel: "stable", Domain: "arastirma.example.edu.tr",
		HeartbeatURL: "https://fleet.example/v1/heartbeat"}
	fd := newFake()
	for _, s := range []string{"postgres", "valkey", "s3", "api", "web", "caddy", "backup", "ultra-agent", "docker-socket-proxy"} {
		h := "none"
		if s == "postgres" || s == "api" || s == "web" || s == "valkey" {
			h = "healthy"
		}
		fd.addService("rdlultra", s, h, "started "+s, "user ayse@uni.edu.tr logged in with password=hunter2")
	}
	svc := New(cfg, fd, time.Now)
	svc.PollEvery = 5 * time.Millisecond
	svc.HealthTimeout = 2 * time.Second
	st, err := jobs.OpenStore(cfg.StateDir())
	if err != nil {
		t.Fatal(err)
	}
	lk, _ := jobs.NewLockManager(cfg.StateDir(), cfg.StaleAfter, time.Now)
	eng := jobs.NewEngine(st, lk, svc.Ops(), time.Now)
	eng.ArtifactsDir = cfg.ArtifactsDir()
	eng.Cleanup = svc.Cleanup
	svc.Engine = eng
	return &tenv{home, fd, svc, eng}
}

func (te *tenv) run(t *testing.T, typ string, params string) *jobs.Job {
	t.Helper()
	j, _, err := te.eng.Submit(jobs.SubmitRequest{Type: typ, Params: json.RawMessage(params), RequestedBy: "user:1", Reason: "test run", Source: "panel"})
	if err != nil {
		t.Fatalf("submit %s: %v", typ, err)
	}
	ctx, cancel := context.WithTimeout(context.Background(), 10*time.Second)
	defer cancel()
	for {
		cur, _ := te.eng.Store.Get(j.ID)
		if cur.State.Terminal() {
			te.eng.Wait(ctx, j.ID)
			cur, _ = te.eng.Store.Get(j.ID)
			return cur
		}
		select {
		case <-ctx.Done():
			t.Fatalf("%s did not finish", typ)
		case <-time.After(5 * time.Millisecond):
		}
	}
}

func logsOf(t *testing.T, te *tenv, id string) string {
	lines, _ := te.eng.Store.ReadLogs(id, 0, 0)
	var b strings.Builder
	for _, l := range lines {
		b.WriteString(l.Msg + "\n")
	}
	return b.String()
}

// writeBackup creates a backup directory in the current format (age + authenticated manifest).
func writeBackup(t *testing.T, home, id string, files map[string]string) string {
	t.Helper()
	dir := filepath.Join(home, "backups", "base", id)
	var names []string
	for name, content := range files {
		p := filepath.Join(dir, filepath.FromSlash(name))
		os.MkdirAll(filepath.Dir(p), 0o755)
		os.WriteFile(p, []byte(content), 0o644)
		names = append(names, name)
	}
	sort.Strings(names)
	var m strings.Builder
	for _, n := range names {
		sum := sha256.Sum256([]byte(files[n]))
		fmt.Fprintf(&m, "%s  ./%s\n", hex.EncodeToString(sum[:]), n)
	}
	os.WriteFile(filepath.Join(dir, manifestName), []byte(m.String()), 0o644)
	key, _ := hex.DecodeString(hmacKeyHex)
	mac := hmac.New(sha256.New, key)
	mac.Write([]byte(m.String()))
	os.WriteFile(filepath.Join(dir, hmacName), []byte("hmac-sha256 "+hex.EncodeToString(mac.Sum(nil))+"\n"), 0o644)
	os.WriteFile(filepath.Join(home, "backups", "base", "LATEST"), []byte(id+"\n"), 0o644)
	return dir
}

var goodFiles = map[string]string{
	"pgdata/base.tar.gz.age":   "age-encrypted-base",
	"pgdata/pg_wal.tar.gz.age": "age-encrypted-wal",
	"rdlultra.dump.age":        "age-encrypted-dump",
	"objects.tar.gz.age":       "age-encrypted-objects",
	"schema-version.txt":       "42|add things",
}

func hasProblem(r *VerifyReport, sub string) bool {
	for _, p := range r.Problems {
		if strings.Contains(p, sub) {
			return true
		}
	}
	return false
}

func TestVerifyManifest(t *testing.T) {
	te := newTenv(t)
	key, _ := hex.DecodeString(hmacKeyHex)
	dir := writeBackup(t, te.home, "20261105T023000Z", goodFiles)
	r := VerifyManifest(dir, key)
	if r.Status != "valid" || !r.ManifestAuthenticated || r.Encryption != "age" || r.Files != 5 || r.DumpFile != "rdlultra.dump.age" {
		t.Fatalf("good backup: %+v", r)
	}

	cases := map[string]struct {
		mutate func(dir string)
		want   string
	}{
		"tampered artefact": {func(d string) { os.WriteFile(filepath.Join(d, "rdlultra.dump.age"), []byte("evil"), 0o644) }, "checksum mismatch"},
		"unlisted file":     {func(d string) { os.WriteFile(filepath.Join(d, "extra.sql"), []byte("x"), 0o644) }, "not in manifest"},
		"missing file":      {func(d string) { os.Remove(filepath.Join(d, "objects.tar.gz.age")) }, "listed file missing"},
		"failed marker":     {func(d string) { os.WriteFile(filepath.Join(d, failedMarker), nil, 0o644) }, "FAILED"},
		"symlink": {func(d string) {
			os.Symlink("/etc/passwd", filepath.Join(d, "link"))
		}, "symlink"},
		"manifest edited (hmac)": {func(d string) {
			b, _ := os.ReadFile(filepath.Join(d, manifestName))
			os.WriteFile(filepath.Join(d, manifestName), append(b, []byte("\n")...), 0o644)
		}, "HMAC mismatch"},
		"hmac removed": {func(d string) { os.Remove(filepath.Join(d, hmacName)) }, "not authenticated"},
		"path traversal in manifest": {func(d string) {
			sum := sha256.Sum256([]byte("x"))
			m := hex.EncodeToString(sum[:]) + "  ./../../../../etc/passwd\n"
			os.WriteFile(filepath.Join(d, manifestName), []byte(m), 0o644)
		}, "unsafe path"},
	}
	for name, c := range cases {
		id := fmt.Sprintf("20261104T%06dZ", len(name))
		d := writeBackup(t, te.home, id, goodFiles)
		c.mutate(d)
		r := VerifyManifest(d, key)
		if r.Status != "invalid" || !hasProblem(r, c.want) {
			t.Errorf("%s: status=%s problems=%v", name, r.Status, r.Problems)
		}
		os.RemoveAll(d)
	}
	// required artefact missing although the manifest is consistent
	files := map[string]string{"schema-version.txt": "1"}
	d := writeBackup(t, te.home, "20261103T000000Z", files)
	if r := VerifyManifest(d, key); !hasProblem(r, "required artefact missing") {
		t.Errorf("missing dump accepted: %v", r.Problems)
	}
	// wrong key
	if r := VerifyManifest(dir, []byte("wrong")); !hasProblem(r, "HMAC mismatch") {
		t.Errorf("wrong key accepted")
	}
}

func TestBackupRunSuccess(t *testing.T) {
	te := newTenv(t)
	te.d.run = func(ctx context.Context, step string, spec docker.CreateSpec) ([]string, int) {
		switch step {
		case "backup":
			writeBackup(t, te.home, "20261105T120000Z", goodFiles)
			return []string{"[backup] done, connecting with password=hunter2"}, 0
		case "verify":
			return []string{";", "; Archive created", "3; 2615 2200 SCHEMA - public rdlultra", "215; 1259 16390 TABLE public flyway_schema_history rdlultra", "216; 1259 16400 TABLE public person rdlultra"}, 0
		}
		return nil, 1
	}
	j := te.run(t, "backup.run", "{}")
	if j.State != jobs.Succeeded {
		t.Fatalf("%s %+v\n%s", j.State, j.Error, logsOf(t, te, j.ID))
	}
	var res map[string]any
	json.Unmarshal(j.Result, &res)
	if res["backup"] != "20261105T120000Z" || res["status"] != "valid" {
		t.Fatalf("result %v", res)
	}
	if strings.Contains(logsOf(t, te, j.ID), "hunter2") {
		t.Fatal("container output not redacted in job log")
	}
	// the one-off containers were hardened and labelled
	for _, s := range te.d.created {
		if s.Labels[LabelJob] != j.ID || s.Labels[LabelManaged] != "true" || (s.User != "70:70" && s.User != "0:70") {
			t.Fatalf("spec %+v", s)
		}
		for _, m := range s.Mounts {
			if m.Target == "/run/secrets/ultra" && !m.ReadOnly {
				t.Fatal("secrets mounted read-write")
			}
		}
	}
	if te.d.created[1].NetworkMode != "none" {
		t.Fatal("verify container has network access")
	}
	bl, _ := te.svc.Backups()
	if len(bl.Backups) != 1 || bl.Backups[0].Status != "valid" || !bl.Backups[0].ManifestAuthenticated || bl.Backups[0].SchemaVersion != "42" {
		t.Fatalf("list %+v", bl.Backups)
	}
	// no leftover job containers
	if left, _ := te.d.ListContainers(context.Background(), true, LabelJob+"="+j.ID); len(left) != 0 {
		t.Fatalf("%d job containers left", len(left))
	}
}

func TestBackupRunFailureMarksPartialBackup(t *testing.T) {
	te := newTenv(t)
	te.d.run = func(ctx context.Context, step string, spec docker.CreateSpec) ([]string, int) {
		os.MkdirAll(filepath.Join(te.home, "backups", "base", "20261105T130000Z", "pgdata"), 0o755)
		return []string{"pg_basebackup: error: could not connect"}, 1
	}
	j := te.run(t, "backup.run", "{}")
	if j.State != jobs.Failed {
		t.Fatalf("state %s", j.State)
	}
	bl, _ := te.svc.Backups()
	if bl.Backups[0].Status != "failed" {
		t.Fatalf("partial backup listed as %s", bl.Backups[0].Status)
	}
	if st := te.svc.Status(context.Background()); !st.Backup.LastFailed {
		t.Fatal("status does not report the failed backup")
	}
}

func TestBackupRunInvalidArchiveIsNotValid(t *testing.T) {
	te := newTenv(t)
	te.d.run = func(ctx context.Context, step string, spec docker.CreateSpec) ([]string, int) {
		if step == "backup" {
			writeBackup(t, te.home, "20261105T140000Z", goodFiles)
			return nil, 0
		}
		return []string{"pg_restore: error: input file does not appear to be a valid archive"}, 1
	}
	j := te.run(t, "backup.run", "{}")
	if j.State != jobs.Failed || j.Error.Code != "backup_invalid" {
		t.Fatalf("state %s %+v", j.State, j.Error)
	}
	bl, _ := te.svc.Backups()
	if s := bl.Backups[0].Status; s == "valid" {
		t.Fatalf("listed as %s", s)
	}
}

func TestBackupCancelStopsContainerFirst(t *testing.T) {
	te := newTenv(t)
	started := make(chan struct{})
	stopped := make(chan struct{})
	te.d.run = func(ctx context.Context, step string, spec docker.CreateSpec) ([]string, int) {
		close(started)
		<-ctx.Done()
		time.Sleep(50 * time.Millisecond) // the process needs a moment to die
		close(stopped)
		return nil, 137
	}
	j, _, _ := te.eng.Submit(jobs.SubmitRequest{Type: "backup.run", RequestedBy: "user:1", Reason: "nightly test"})
	<-started
	if _, err := te.eng.Cancel(j.ID, "user:1", "wrong time"); err != nil {
		t.Fatal(err)
	}
	cur, _ := te.eng.Store.Get(j.ID)
	if cur.State != jobs.Running {
		t.Fatalf("reported %s immediately", cur.State)
	}
	ctx, cancel := context.WithTimeout(context.Background(), 5*time.Second)
	defer cancel()
	for cur.State == jobs.Running && ctx.Err() == nil {
		time.Sleep(5 * time.Millisecond)
		cur, _ = te.eng.Store.Get(j.ID)
	}
	select {
	case <-stopped:
	default:
		t.Fatal("job left RUNNING before the container stopped")
	}
	if cur.State != jobs.Cancelled {
		t.Fatalf("state %s", cur.State)
	}
	if left, _ := te.d.ListContainers(context.Background(), true, LabelJob+"="+j.ID); len(left) != 0 {
		t.Fatal("container left after cancel")
	}
}

func TestRecoverBackupMarksIncompleteDirs(t *testing.T) {
	te := newTenv(t)
	start := time.Date(2026, 11, 5, 15, 0, 0, 0, time.UTC)
	os.MkdirAll(filepath.Join(te.home, "backups", "base", "20261105T150010Z"), 0o755)
	writeBackup(t, te.home, "20261104T020000Z", goodFiles) // older, untouched
	j := &jobs.Job{ID: jobs.NewID(start), Type: "backup.run", CreatedAt: start, StartedAt: &start}
	_ = te.svc.recoverBackup(context.Background(), j, func(string, string) {})
	if !fileExists(filepath.Join(te.home, "backups", "base", "20261105T150010Z", failedMarker)) {
		t.Fatal("interrupted backup not marked FAILED")
	}
	if fileExists(filepath.Join(te.home, "backups", "base", "20261104T020000Z", failedMarker)) {
		t.Fatal("older backup touched")
	}
}

func TestRestartAllowlistAndHealth(t *testing.T) {
	te := newTenv(t)
	for _, s := range []string{"postgres", "ultra-agent", "docker-socket-proxy", "../api", ""} {
		_, _, err := te.eng.Submit(jobs.SubmitRequest{Type: "service.restart", Params: json.RawMessage(`{"service":"` + s + `"}`), RequestedBy: "u", Reason: "test reason"})
		if err == nil || !strings.Contains(err.Error(), "cannot be restarted") {
			t.Errorf("restart %q allowed: %v", s, err)
		}
	}
	te.d.mu.Lock()
	for _, c := range te.d.containers {
		if c.labels[LabelService] == "api" {
			c.healthPlan = []string{"starting", "starting", "healthy"}
		}
	}
	te.d.mu.Unlock()
	j := te.run(t, "service.restart", `{"service":"api"}`)
	if j.State != jobs.Succeeded || len(te.d.restarts) != 1 || te.d.restarts[0] != "api" {
		t.Fatalf("%s %v %s", j.State, te.d.restarts, logsOf(t, te, j.ID))
	}
	te.d.mu.Lock()
	for _, c := range te.d.containers {
		if c.labels[LabelService] == "web" {
			c.healthPlan = []string{"starting", "unhealthy"}
		}
	}
	te.d.mu.Unlock()
	if j := te.run(t, "service.restart", `{"service":"web"}`); j.State != jobs.Failed || j.Steps[1].Status != jobs.StepFailed {
		t.Fatalf("unhealthy restart: %s", j.State)
	}
}

func TestMaintenanceOnOff(t *testing.T) {
	te := newTenv(t)
	if j := te.run(t, "maintenance.on", `{"message":"Planlı bakım 03:00-04:00"}`); j.State != jobs.Succeeded {
		t.Fatal(j.State)
	}
	flag := filepath.Join(te.home, "config", "caddy", "state", maintenanceFlag)
	st, err := os.Stat(flag)
	if err != nil || st.Mode().Perm() != 0o644 {
		t.Fatalf("flag file: %v %v", err, st)
	}
	m := te.svc.Maintenance()
	if !m.Enabled || m.By != "user:1" || m.Message == "" {
		t.Fatalf("%+v", m)
	}
	if j := te.run(t, "maintenance.on", `{}`); j.State != jobs.Succeeded { // idempotent
		t.Fatal(j.State)
	}
	if j := te.run(t, "maintenance.off", `{}`); j.State != jobs.Succeeded {
		t.Fatal(j.State)
	}
	if fileExists(flag) || te.svc.Maintenance().Enabled {
		t.Fatal("still in maintenance")
	}
	if _, _, err := te.eng.Submit(jobs.SubmitRequest{Type: "maintenance.on", Params: json.RawMessage(`{"message":"` + strings.Repeat("x", 501) + `"}`), RequestedBy: "u", Reason: "test reason"}); err == nil {
		t.Fatal("overlong message accepted")
	}
}

func TestServiceLogsRedactedAndScoped(t *testing.T) {
	te := newTenv(t)
	var got []StreamLine
	err := te.svc.ServiceLogs(context.Background(), "api", LogStreamOptions{Tail: 10}, func(l StreamLine) error { got = append(got, l); return nil })
	if err != nil || len(got) != 2 {
		t.Fatalf("%v %v", err, got)
	}
	joined := got[0].Line + got[1].Line
	if strings.Contains(joined, "hunter2") || strings.Contains(joined, "ayse@") || got[0].TS == "" {
		t.Fatalf("not redacted: %+v", got)
	}
	for _, bad := range []string{"../etc", "nope", "API;rm"} {
		if err := te.svc.ServiceLogs(context.Background(), bad, LogStreamOptions{}, func(StreamLine) error { return nil }); !IsNoService(err) {
			t.Errorf("%q: %v", bad, err)
		}
	}
}

// TestHeartbeatSchema pins the K28 payload: exactly these keys, nothing institution- or person-specific.
func TestHeartbeatSchema(t *testing.T) {
	te := newTenv(t)
	os.WriteFile(filepath.Join(te.home, "config", "installation-id"), []byte("5b0f7c1e-0000-4000-8000-000000000001\n"), 0o644)
	te.d.addService("rdlultra", "ayse-custom-sidecar", "none") // must not leak into components
	out := te.svc.HeartbeatPreview(context.Background())
	b, _ := json.Marshal(out["payload"])
	var m map[string]any
	json.Unmarshal(b, &m)
	keys := func(v any) []string {
		var ks []string
		for k := range v.(map[string]any) {
			ks = append(ks, k)
		}
		sort.Strings(ks)
		return ks
	}
	want := []string{"backup", "certificate", "channel", "components", "disk", "installationId", "schema", "sentAt", "version"}
	if !reflect.DeepEqual(keys(m), want) {
		t.Fatalf("payload keys %v", keys(m))
	}
	if !reflect.DeepEqual(keys(m["backup"]), []string{"lastSuccessAgeHours"}) || !reflect.DeepEqual(keys(m["certificate"]), []string{"daysLeft"}) || !reflect.DeepEqual(keys(m["disk"]), []string{"usedPercent"}) {
		t.Fatalf("nested keys: %v", m)
	}
	for k := range m["components"].(map[string]any) {
		if !allowedComponent[k] && k != "agent" {
			t.Fatalf("component %q leaked", k)
		}
	}
	s := string(b)
	for _, bad := range []string{"example.edu.tr", "@", "ayse"} {
		if strings.Contains(s, bad) {
			t.Fatalf("payload contains %q: %s", bad, s)
		}
	}
	if out["enabled"] != true {
		t.Fatal("heartbeat should default to enabled (K28)")
	}
	os.WriteFile(filepath.Join(te.home, "config", "heartbeat.disabled"), nil, 0o644)
	if te.svc.HeartbeatPreview(context.Background())["enabled"] != false {
		t.Fatal("opt-out ignored")
	}
}

func TestDiagBundleIsRedactedAndPathSafe(t *testing.T) {
	te := newTenv(t)
	cfgDir := filepath.Join(te.home, "config")
	os.WriteFile(filepath.Join(cfgDir, "ultra.env"), []byte("DOMAIN=x.edu.tr\nSMTP_PASSWORD=hunter2\nAPP_KEK_BASE64=c2VjcmV0c2VjcmV0c2VjcmV0c2VjcmV0c2VjcmV0MTIz\n"), 0o644)
	os.WriteFile(filepath.Join(te.home, "secrets", "kek.b64"), []byte("TOPSECRETKEKVALUE"), 0o600)
	// a planted symlink pointing at a secret must not be followed
	os.MkdirAll(filepath.Join(cfgDir, "caddy"), 0o755)
	os.Symlink(filepath.Join(te.home, "secrets", "kek.b64"), filepath.Join(cfgDir, "compose.yaml"))
	te.d.addService("rdlultra", "../../evil", "none", "x")
	j := te.run(t, "diag.bundle", `{"logLines":50}`)
	if j.State != jobs.Succeeded || j.Artifact == nil {
		t.Fatalf("%s %s", j.State, logsOf(t, te, j.ID))
	}
	p, err := te.eng.ArtifactPath(j)
	if err != nil {
		t.Fatal(err)
	}
	if st, _ := os.Stat(p); st.Mode().Perm() != 0o600 {
		t.Fatalf("bundle mode %v", st.Mode().Perm())
	}
	if sum, _ := FileSHA256(p); sum != j.Artifact.SHA256 {
		t.Fatal("sha mismatch")
	}
	zr, err := zip.OpenReader(p)
	if err != nil {
		t.Fatal(err)
	}
	defer zr.Close()
	var all strings.Builder
	names := map[string]bool{}
	for _, f := range zr.File {
		if strings.Contains(f.Name, "..") || strings.HasPrefix(f.Name, "/") || strings.Contains(f.Name, "\\") {
			t.Fatalf("unsafe entry %q", f.Name)
		}
		names[f.Name] = true
		rc, _ := f.Open()
		b, _ := io.ReadAll(rc)
		rc.Close()
		all.Write(b)
	}
	for _, want := range []string{"status.json", "manifest.json", "logs/api.log", "logs/evil.log", "config/ultra.env", "heartbeat-preview.json"} {
		if !names[want] {
			t.Errorf("missing entry %s (have %v)", want, names)
		}
	}
	if names["config/compose.yaml"] {
		t.Fatal("symlinked file included")
	}
	content := all.String()
	for _, secret := range []string{"hunter2", "TOPSECRETKEKVALUE", "c2VjcmV0c2VjcmV0", "ayse@uni.edu.tr"} {
		if strings.Contains(content, secret) {
			t.Fatalf("bundle leaks %q", secret)
		}
	}
}

func TestSafeEntryName(t *testing.T) {
	for in, want := range map[string]string{"../../etc/passwd": "etc_passwd", "api": "api", "": "unnamed", "..": "unnamed", "a/b\\c": "a_b_c"} {
		if got := SafeEntryName(in); got != want {
			t.Errorf("SafeEntryName(%q) = %q", in, got)
		}
	}
	z := &zipWriter{zw: zip.NewWriter(io.Discard)}
	for _, bad := range []string{"../x", "/abs", "a/../../b", "dir/"} {
		if err := z.add(bad, nil); err == nil {
			t.Errorf("zip entry %q accepted", bad)
		}
	}
}

func TestStatusDegradesWhenDockerDown(t *testing.T) {
	te := newTenv(t)
	te.d.down = true
	st := te.svc.Status(context.Background())
	if len(st.Problems) == 0 || st.Services == nil {
		t.Fatalf("%+v", st)
	}
	if st.Agent.Version == "" || st.Release["version"] != "0.2.0" {
		t.Fatalf("%+v", st.Agent)
	}
}

func TestCleanupRemovesJobContainers(t *testing.T) {
	te := newTenv(t)
	block := make(chan struct{})
	te.d.run = func(ctx context.Context, step string, spec docker.CreateSpec) ([]string, int) {
		select {
		case <-block:
		case <-ctx.Done():
		}
		return nil, 0
	}
	id, _ := te.d.Create(context.Background(), "rdlultra-job-j-20261105T150000Z-00000001-backup", docker.CreateSpec{Labels: map[string]string{LabelJob: "j-20261105T150000Z-00000001"}})
	te.d.Start(context.Background(), id)
	if err := te.svc.Cleanup(context.Background(), "j-20261105T150000Z-00000001"); err != nil {
		t.Fatal(err)
	}
	if _, err := te.d.find(id); !docker.IsNotFound(err) {
		t.Fatal("container survived cleanup")
	}
	te.d.down = true
	if err := te.svc.Cleanup(context.Background(), "x"); err == nil {
		t.Fatal("cleanup claimed success while Docker is unreachable")
	}
}

func TestStackDownUpOrder(t *testing.T) {
	te := newTenv(t)
	var order []string
	var stopped []string
	if err := te.svc.StackDown(context.Background(), func(f string, a ...any) { stopped = append(stopped, fmt.Sprintf(f, a...)) }); err != nil {
		t.Fatal(err)
	}
	for _, s := range stopped {
		order = append(order, strings.TrimPrefix(s, "stopping "))
	}
	want := []string{"backup", "caddy", "web", "api", "s3", "valkey", "postgres"}
	if !reflect.DeepEqual(order, want) {
		t.Fatalf("stop order %v", order)
	}
	for _, c := range te.d.containers {
		n := c.labels[LabelService]
		if (n == "ultra-agent" || n == "docker-socket-proxy") && c.state != "running" {
			t.Fatalf("%s stopped by stack down", n)
		}
	}
}
