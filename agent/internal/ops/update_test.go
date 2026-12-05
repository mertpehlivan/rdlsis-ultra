package ops

import (
	"archive/tar"
	"bytes"
	"compress/gzip"
	"context"
	"crypto/ecdsa"
	"crypto/elliptic"
	"crypto/rand"
	"crypto/sha256"
	"crypto/x509"
	"encoding/base64"
	"encoding/json"
	"encoding/pem"
	"fmt"
	"os"
	"path/filepath"
	"slices"
	"strings"
	"testing"
	"time"

	"rdlultra.net/agent/internal/docker"
	"rdlultra.net/agent/internal/jobs"
	"rdlultra.net/agent/internal/release"
)

// ---- signed test releases

type relSigner struct {
	key    *ecdsa.PrivateKey
	pubPEM []byte
}

func newRelSigner(t *testing.T) *relSigner {
	k, err := ecdsa.GenerateKey(elliptic.P256(), rand.Reader)
	if err != nil {
		t.Fatal(err)
	}
	der, _ := x509.MarshalPKIXPublicKey(&k.PublicKey)
	return &relSigner{key: k, pubPEM: pem.EncodeToMemory(&pem.Block{Type: "PUBLIC KEY", Bytes: der})}
}

func (s *relSigner) sign(t *testing.T, msg []byte) []byte {
	d := sha256.Sum256(msg)
	sig, err := ecdsa.SignASN1(rand.Reader, s.key, d[:])
	if err != nil {
		t.Fatal(err)
	}
	b, _ := json.Marshal(map[string]any{"mediaType": "application/vnd.dev.sigstore.bundle.v0.3+json",
		"messageSignature": map[string]any{"messageDigest": map[string]string{"algorithm": "SHA2_256", "digest": base64.StdEncoding.EncodeToString(d[:])},
			"signature": base64.StdEncoding.EncodeToString(sig)}})
	return b
}

// dg is a deterministic digest per (version, key).
func dg(version, key string, kind int) string {
	return fmt.Sprintf("sha256:%064x", sha256.Sum256([]byte(fmt.Sprintf("%s/%s/%d", version, key, kind))))
}

// relManifest builds a manifest of version; agentSame keeps the agent image of `from` (no agent hand-over).
func relManifest(version, minFrom, agentOf string) []byte {
	img := func(key, ref string) map[string]any {
		v := version
		if key == "agent" && agentOf != "" {
			v = agentOf
		}
		if key != "api" && key != "web" && key != "agent" && key != "backup" && key != "migrate" {
			v = "third" // third-party images do not change
		}
		return map[string]any{"ref": ref, "digest": dg(v, key, 0), "tag": "rdlultra/" + key + ":" + v,
			"platforms": map[string]any{"amd64": map[string]string{"manifestDigest": dg(v, key, 1), "configDigest": dg(v, key, 2)},
				"arm64": map[string]string{"manifestDigest": dg(v, key, 3), "configDigest": dg(v, key, 4)}}}
	}
	m := map[string]any{"schema": release.Schema, "version": version, "channel": "stable", "minFromVersion": minFrom,
		"releasedAt": "2026-12-01T10:00:00Z", "platforms": []string{"linux/amd64", "linux/arm64"},
		"images": map[string]any{"api": img("api", "ghcr.io/rdlultra/api"), "web": img("web", "ghcr.io/rdlultra/web"),
			"agent": img("agent", "ghcr.io/rdlultra/agent"), "backup": img("backup", "ghcr.io/rdlultra/backup"),
			"migrate": img("migrate", "ghcr.io/rdlultra/migrate")},
		"thirdParty": map[string]any{"postgres": img("postgres", "postgres"), "valkey": img("valkey", "valkey/valkey"),
			"seaweedfs": img("seaweedfs", "chrislusf/seaweedfs"), "caddy": img("caddy", "caddy"), "socketProxy": img("socketProxy", "tecnativa/docker-socket-proxy")},
		"changelog":      map[string]string{"tr": "Yeni sürüm " + version, "en": "New release " + version, "az": "Yeni buraxılış " + version},
		"migrationNotes": map[string]string{"tr": "", "en": "", "az": ""},
		"signing":        map[string]any{"cosignVersion": "v3.1.4", "transparencyLog": false},
	}
	b, _ := json.MarshalIndent(m, "", "  ")
	return b
}

// envFor renders ultra.env lines pinning a manifest's images (as install.sh does online).
func envFor(t *testing.T, mb []byte) string {
	m, err := release.Parse(mb)
	if err != nil {
		t.Fatal(err)
	}
	var b strings.Builder
	b.WriteString("# rendered\nULTRA_PROJECT=rdlultra\nULTRA_VERSION=" + m.Version + "\nULTRA_CHANNEL=stable\n")
	for _, k := range release.Keys() {
		im, _ := m.Image(k)
		b.WriteString(release.EnvKey[k] + "=" + im.Ref + "@" + im.Digest + "\n")
	}
	b.WriteString("PUBLIC_BASE_URL=https://arastirma.example.edu.tr\n")
	return b.String()
}

type updEnv struct {
	*tenv
	sg       *relSigner
	old, new []byte
	calls    []string
	failStep string
	schema   []string // successive answers of the "schema" step
}

// updateEnv: installed 1.2.0 (online, digest-pinned), a signed 1.3.0 in the release cache, a valid backup.
func updateEnv(t *testing.T, agentChanges bool) *updEnv {
	t.Helper()
	te := newTenv(t)
	te.svc.UpdateDiskBase = 1
	cfg := te.svc.Cfg
	cfg.ReleaseKey = filepath.Join(te.home, "config", "cosign.pub")
	cfg.UpdatesDir = filepath.Join(te.home, "updates")
	cfg.RehearsalNetwork, cfg.FrontendNetwork, cfg.ProxyNetwork = "rdlultra_rehearsal", "rdlultra_frontend", "rdlultra_dockerproxy"
	cfg.HandoverTimeout, cfg.RestoreTimeout = time.Second, time.Second
	cfg.DockerHost = "tcp://docker-socket-proxy:2375"
	os.MkdirAll(cfg.UpdatesDir, 0o700)
	u := &updEnv{tenv: te, sg: newRelSigner(t), schema: []string{"42", "43", "43"}}
	os.WriteFile(cfg.ReleaseKey, u.sg.pubPEM, 0o644)
	u.old = relManifest("1.2.0", "1.1.0", "")
	agentOf := "1.2.0"
	if agentChanges {
		agentOf = ""
	}
	u.new = relManifest("1.3.0", "1.2.0", agentOf)
	os.WriteFile(filepath.Join(te.home, "config", "ultra.env"), []byte(envFor(t, u.old)), 0o640)
	os.WriteFile(filepath.Join(te.home, "config", "compose.yaml"), []byte("services: {} # 1.2.0\n"), 0o644)
	os.MkdirAll(filepath.Join(te.home, "config", "caddy"), 0o755)
	os.WriteFile(filepath.Join(te.home, "config", "caddy", "Caddyfile"), []byte("# caddy 1.2.0\n"), 0o644)
	cache := filepath.Join(te.home, "agent", "state", "updates", "releases")
	os.MkdirAll(cache, 0o700)
	os.WriteFile(filepath.Join(cache, "1.3.0.json"), u.new, 0o600)
	os.WriteFile(filepath.Join(cache, "1.3.0.json.sigstore.json"), u.sg.sign(t, u.new), 0o600)
	writeBackup(t, te.home, "20261104T020000Z", goodFiles)
	te.d.networks["rdlultra_rehearsal"] = true
	for _, c := range te.d.containers {
		if c.labels[LabelService] == "postgres" {
			c.mounts = map[string]string{pgDataPath: "rdlultra_pgdata"}
		}
		c.labels[composeLabelFiles] = filepath.Join(te.home, "config", "compose.yaml")
		c.labels[composeLabelEnv] = filepath.Join(te.home, "config", "ultra.env")
	}
	// the installed images are present locally
	m, _ := release.Parse(u.old)
	for _, k := range release.Keys() {
		im, _ := m.Image(k)
		te.d.addImage(im.Ref+"@"+im.Digest, dg("1.2.0", k, 2), im.Ref+"@"+im.Digest)
	}
	te.d.onPull = func(f *fakeDocker, ref string) error {
		f.addImage(ref, "sha256:"+fmt.Sprintf("%064x", len(ref)), ref)
		return nil
	}
	te.d.run = u.behaviour(t)
	return u
}

func (u *updEnv) behaviour(t *testing.T) func(context.Context, string, docker.CreateSpec) ([]string, int) {
	return func(ctx context.Context, step string, spec docker.CreateSpec) ([]string, int) {
		u.d.mu.Lock()
		u.calls = append(u.calls, step)
		u.d.mu.Unlock()
		if step == u.failStep {
			u.d.mu.Lock()
			u.failStep = "" // fails once: the rollback's own health gate then passes
			u.d.mu.Unlock()
			return []string{"stderr:simulated failure of " + step}, 3
		}
		switch step {
		case "backup":
			u.d.mu.Lock()
			n := len(u.calls)
			u.d.mu.Unlock()
			writeBackup(t, u.home, fmt.Sprintf("20261205T03%04dZ", n), goodFiles)
			return []string{"done"}, 0
		case "verify":
			return []string{"215; 1259 16390 TABLE public flyway_schema_history rdlultra", "216; 1259 16400 TABLE public person rdlultra"}, 0
		case "agentcheck":
			return []string{"1.3.0"}, 0
		case "templates":
			d := spec.Mounts[0].Source
			os.MkdirAll(filepath.Join(d, "caddy"), 0o755)
			os.MkdirAll(filepath.Join(d, "backup"), 0o755)
			os.WriteFile(filepath.Join(d, "compose.prod.yaml"), []byte("services: {} # 1.3.0\n"), 0o644)
			os.WriteFile(filepath.Join(d, "caddy", "Caddyfile"), []byte("# caddy 1.3.0\n"), 0o644)
			os.WriteFile(filepath.Join(d, "backup", "backup.sh"), []byte("#!/bin/sh\n"), 0o644)
			return nil, 0
		case "rdb", "rvk", "rapi":
			<-ctx.Done() // long-running until removed
			return nil, 137
		case "rschema":
			return []string{"schema=43"}, 0
		case "schema":
			u.d.mu.Lock()
			v := u.schema[0]
			if len(u.schema) > 1 {
				u.schema = u.schema[1:]
			}
			u.d.mu.Unlock()
			return []string{"schema=" + v}, 0
		case "switchwal":
			return []string{"archived=000000010000000000000004"}, 0
		case "keeppg", "backpg", "datapg":
			return []string{"entries=42"}, 0
		case "walaside", "walback":
			return []string{"moved=2"}, 0
		case "compose1", "compose2", "compose3":
			u.d.mu.Lock()
			for _, c := range u.d.containers {
				if slices.Contains(spec.Cmd, c.labels[LabelService]) {
					c.state = "running"
				}
			}
			u.d.mu.Unlock()
			return nil, 0
		case "probe":
			return []string{"ok http://api:8080/actuator/health/readiness", "ok http://api:8080/actuator/health/signin"}, 0
		case "handover":
			for _, m := range spec.Mounts {
				if m.Target == "/handover" {
					os.WriteFile(filepath.Join(m.Source, "agent-ack"), []byte("x"), 0o600)
					os.WriteFile(filepath.Join(m.Source, "handover-result"), []byte("ok\n"), 0o600)
				}
			}
			return nil, 0
		}
		return []string{"unexpected step " + step}, 99
	}
}

func (u *updEnv) env() map[string]string {
	return readEnv(filepath.Join(u.home, "config", "ultra.env"))
}

func TestUpdateCheckListsVerifiedReleases(t *testing.T) {
	u := updateEnv(t, false)
	res, err := u.svc.CheckUpdates(context.Background(), false, "", "")
	if err != nil {
		t.Fatal(err)
	}
	if res.Current != "1.2.0" || len(res.Available) != 1 || res.Latest == nil || res.Latest.Version != "1.3.0" || !res.Latest.Eligible {
		t.Fatalf("unexpected check %+v", res)
	}
	if res.Latest.Changelog.TR == "" || !res.Latest.Signature.Verified || res.Latest.Source != "online" {
		t.Fatalf("release view %+v", res.Latest)
	}
	if slices.Contains(res.Latest.Changed, "postgres") || !slices.Contains(res.Latest.Changed, "api") {
		t.Fatalf("changed images %v", res.Latest.Changed)
	}
	for _, c := range res.Checks {
		if !c.OK {
			t.Fatalf("pre-check %+v", c)
		}
	}
	// a cache file that no longer verifies is dropped, never offered
	cache := filepath.Join(u.home, "agent", "state", "updates", "releases", "1.3.0.json")
	os.WriteFile(cache, bytes.Replace(u.new, []byte(dg("1.3.0", "api", 0)), []byte(dg("evil", "api", 0)), 1), 0o600)
	res, _ = u.svc.CheckUpdates(context.Background(), false, "", "")
	if len(res.Available) != 0 || fileExists(cache) {
		t.Fatalf("tampered cache offered: %+v", res.Available)
	}
}

func TestUpdateCheckOnlineFetch(t *testing.T) {
	u := updateEnv(t, false)
	os.RemoveAll(filepath.Join(u.home, "agent", "state", "updates", "releases"))
	sig := u.sg.sign(t, u.new)
	tampered := false
	u.d.run = func(ctx context.Context, step string, spec docker.CreateSpec) ([]string, int) {
		if step != "fetch" {
			return nil, 99
		}
		if spec.NetworkMode != "bridge" || !slices.Contains(spec.Env, "REL=channels/stable.json") {
			return []string{"stderr:wrong spec"}, 9
		}
		body := u.new
		if tampered {
			body = bytes.Replace(body, []byte(`"1.3.0"`), []byte(`"1.3.9"`), 1)
		}
		os.WriteFile(filepath.Join(spec.Mounts[0].Source, "m.json"), body, 0o600)
		os.WriteFile(filepath.Join(spec.Mounts[0].Source, "m.sig"), sig, 0o600)
		return nil, 0
	}
	u.svc.Cfg.EgressNetwork = "bridge"
	u.svc.Cfg.ReleasesURL = "https://get.example"
	res, err := u.svc.CheckUpdates(context.Background(), true, "stable", "")
	if err != nil || res.CheckError != nil || res.Latest == nil || res.Latest.Version != "1.3.0" {
		t.Fatalf("online check: %v %+v", err, res)
	}
	os.RemoveAll(filepath.Join(u.home, "agent", "state", "updates", "releases"))
	tampered = true
	res, err = u.svc.CheckUpdates(context.Background(), true, "stable", "")
	if err != nil || res.CheckError == nil || res.CheckError.Code != "signature_invalid" || len(res.Available) != 0 {
		t.Fatalf("tampered download accepted: %v %+v", err, res)
	}
}

func TestUpdateRunSuccessAndRollbackOffer(t *testing.T) {
	u := updateEnv(t, false)
	j := u.run(t, "update.run", `{"version":"1.3.0"}`)
	if j.State != jobs.Succeeded {
		t.Fatalf("%s %+v\n%s", j.State, j.Error, logsOf(t, u.tenv, j.ID))
	}
	env := u.env()
	m, _ := release.Parse(u.new)
	if env["ULTRA_VERSION"] != "1.3.0" || env["API_IMAGE"] != "ghcr.io/rdlultra/api@"+m.Images["api"].Digest || env["PUBLIC_BASE_URL"] == "" {
		t.Fatalf("ultra.env not pinned to 1.3.0: %v", env)
	}
	if b, _ := os.ReadFile(filepath.Join(u.home, "config", "compose.yaml")); !strings.Contains(string(b), "1.3.0") {
		t.Fatal("templates of 1.3.0 not installed")
	}
	for _, step := range []string{"backup", "rdb", "rapi", "rschema", "switchwal", "keeppg", "compose1", "compose2", "compose3", "probe"} {
		if !slices.Contains(u.calls, step) {
			t.Fatalf("step %s did not run: %v", step, u.calls)
		}
	}
	if slices.Contains(u.calls, "handover") || slices.Contains(u.calls, "backpg") {
		t.Fatalf("unexpected steps %v", u.calls)
	}
	// compose helper: through the proxy network, config read-only, never the proxy or the agent
	spec := u.d.createdFor("compose3")
	if spec.NetworkMode != "rdlultra_dockerproxy" || !spec.Mounts[0].ReadOnly || slices.Contains(spec.Cmd, "docker-socket-proxy") || slices.Contains(spec.Cmd, "ultra-agent") {
		t.Fatalf("compose helper spec %+v", spec)
	}
	if spec.Image != env["BACKUP_IMAGE"] {
		t.Fatalf("helper must be the new backup image, got %s", spec.Image)
	}
	// rehearsal API: new image, scheduling disabled, own database, rehearsal network
	api := u.d.createdFor("rapi")
	if api.Image != env["API_IMAGE"] || api.NetworkMode != "rdlultra_rehearsal" || !slices.Contains(api.Env, "APP_SCHEDULING_ENABLED=false") ||
		!slices.Contains(api.Env, "DB_URL=jdbc:postgresql://rdlultra-job-"+j.ID+"-rdb:5432/rdlultra") {
		t.Fatalf("rehearsal api spec %+v", api)
	}
	if u.svc.Maintenance().Enabled {
		t.Fatal("maintenance left on")
	}
	var res map[string]any
	json.Unmarshal(j.Result, &res)
	if res["schemaBefore"] != "42" || res["schemaAfter"] != "43" || res["agentUpdated"] != false {
		t.Fatalf("result %v", res)
	}
	offer := u.svc.rollbackOffer()
	if !offer.Available || offer.ToVersion != "1.2.0" || offer.Mode != "data" {
		t.Fatalf("rollback offer %+v", offer)
	}

	// manual rollback (four-eyes): data mode puts the cold copy back and moves the WAL of 1.3.0 aside
	u.calls = nil
	u.schema = []string{"43", "42"}
	approver, mode := "user:2", "four-eyes"
	jb, _, err := u.eng.Submit(jobs.SubmitRequest{Type: "update.rollback", Params: json.RawMessage(`{}`), RequestedBy: "user:1", Reason: "regression in 1.3.0",
		Source: "panel", ApprovedBy: &approver, ApprovalMode: &mode})
	if err != nil {
		t.Fatal(err)
	}
	ctx, cancel := context.WithTimeout(context.Background(), 10*time.Second)
	defer cancel()
	u.eng.Wait(ctx, jb.ID)
	jb, _ = u.eng.Store.Get(jb.ID)
	if jb.State != jobs.Succeeded {
		t.Fatalf("rollback %s %+v\n%s", jb.State, jb.Error, logsOf(t, u.tenv, jb.ID))
	}
	if u.env()["ULTRA_VERSION"] != "1.2.0" || !strings.Contains(u.env()["API_IMAGE"], dg("1.2.0", "api", 0)) {
		t.Fatalf("not rolled back: %v", u.env())
	}
	if b, _ := os.ReadFile(filepath.Join(u.home, "config", "compose.yaml")); !strings.Contains(string(b), "1.2.0") {
		t.Fatal("configuration of 1.2.0 not restored")
	}
	if !slices.Contains(u.calls, "datapg") || !slices.Contains(u.calls, "walaside") {
		t.Fatalf("data rollback steps missing: %v", u.calls)
	}
	if u.svc.rollbackOffer().Available {
		t.Fatal("rollback still offered after rolling back")
	}
}

func TestUpdateRollbackNeedsFourEyes(t *testing.T) {
	u := updateEnv(t, false)
	_, _, err := u.eng.Submit(jobs.SubmitRequest{Type: "update.rollback", Params: json.RawMessage(`{}`), RequestedBy: "user:1", Reason: "regression", Source: "panel"})
	if err == nil || !strings.Contains(err.Error(), "four-eyes") {
		t.Fatalf("rollback without approval accepted: %v", err)
	}
}

func TestUpdateHealthFailureRollsBack(t *testing.T) {
	u := updateEnv(t, false)
	u.failStep = "probe"
	before, _ := os.ReadFile(filepath.Join(u.home, "config", "ultra.env"))
	j := u.run(t, "update.run", `{"version":"1.3.0"}`)
	if j.State != jobs.RolledBack || !strings.Contains(j.Error.Detail, "health_gate_failed") {
		t.Fatalf("%s %+v\n%s", j.State, j.Error, logsOf(t, u.tenv, j.ID))
	}
	after, _ := os.ReadFile(filepath.Join(u.home, "config", "ultra.env"))
	if !bytes.Equal(before, after) {
		t.Fatalf("ultra.env not restored:\n%s", after)
	}
	if b, _ := os.ReadFile(filepath.Join(u.home, "config", "compose.yaml")); !strings.Contains(string(b), "1.2.0") {
		t.Fatal("configuration not restored")
	}
	for _, step := range []string{"backpg", "walaside"} {
		if !slices.Contains(u.calls, step) {
			t.Fatalf("rollback step %s missing: %v", step, u.calls)
		}
	}
	if j.Artifact == nil || !strings.HasPrefix(j.Artifact.Name, "ultra-diag-") {
		t.Fatalf("no diagnostic bundle attached: %+v", j.Artifact)
	}
	if u.svc.Maintenance().Enabled {
		t.Fatal("maintenance left on after a successful rollback")
	}
	if h := u.svc.history(); len(h) != 1 || h[0].State != string(jobs.RolledBack) || u.svc.rollbackOffer().Available {
		t.Fatalf("history %+v", h)
	}
}

func TestUpdateRehearsalFailureChangesNothing(t *testing.T) {
	u := updateEnv(t, false)
	u.d.run = func(ctx context.Context, step string, spec docker.CreateSpec) ([]string, int) {
		if step == "rapi" {
			return []string{"stderr:Flyway migration V28 failed"}, 1 // the API exits: never ready
		}
		return u.behaviour(t)(ctx, step, spec)
	}
	before, _ := os.ReadFile(filepath.Join(u.home, "config", "ultra.env"))
	j := u.run(t, "update.run", `{"version":"1.3.0"}`)
	if j.State != jobs.Failed || j.Error.Code != "rehearsal_failed" {
		t.Fatalf("%s %+v\n%s", j.State, j.Error, logsOf(t, u.tenv, j.ID))
	}
	after, _ := os.ReadFile(filepath.Join(u.home, "config", "ultra.env"))
	if !bytes.Equal(before, after) || slices.Contains(u.calls, "switchwal") || u.svc.Maintenance().Enabled {
		t.Fatal("a failed rehearsal must not touch production")
	}
}

func TestUpdateRefusals(t *testing.T) {
	u := updateEnv(t, false)
	if j := u.run(t, "update.run", `{"version":"1.4.0"}`); j.State != jobs.Failed || j.Error.Code != "release_unknown" {
		t.Fatalf("unknown release: %s %+v", j.State, j.Error)
	}
	if j := u.run(t, "update.run", `{"version":"1.3.0","patchOnly":true}`); j.State != jobs.Failed || j.Error.Code != "not_eligible" {
		t.Fatalf("patch-only: %s %+v", j.State, j.Error)
	}
	w := `{"version":"1.3.0","window":{"start":"2020-01-05T03:00:00Z","end":"2020-01-05T05:00:00Z"}}`
	if j := u.run(t, "update.run", w); j.State != jobs.Failed || j.Error.Code != "window_closed" {
		t.Fatalf("window: %s %+v", j.State, j.Error)
	}
	// a wrong digest after the pull is never run
	u.d.onPull = func(f *fakeDocker, ref string) error {
		f.addImage(ref, "sha256:"+strings.Repeat("e", 64), "evil/image@sha256:"+strings.Repeat("e", 64))
		return nil
	}
	j := u.run(t, "update.run", `{"version":"1.3.0"}`)
	if j.State != jobs.Failed || j.Error.Code != "digest_mismatch" || slices.Contains(u.calls, "backup") {
		t.Fatalf("digest mismatch: %s %+v %v", j.State, j.Error, u.calls)
	}
}

// bundleFile writes an offline bundle (images.tar, release.json, release.json.sigstore.json) like
// make-offline-bundle.sh.
func bundleFile(t *testing.T, dir string, manifest, sig []byte) string {
	p := filepath.Join(dir, "rdlultra-1.3.0-offline-linux-amd64.tar.gz")
	var buf bytes.Buffer
	gz := gzip.NewWriter(&buf)
	tw := tar.NewWriter(gz)
	for _, f := range []struct {
		name string
		data []byte
	}{{"images.tar", bytes.Repeat([]byte("x"), 4096)}, {"release.json.sigstore.json", sig}, {"release.json", manifest}} {
		tw.WriteHeader(&tar.Header{Name: f.name, Mode: 0o644, Size: int64(len(f.data)), Typeflag: tar.TypeReg})
		tw.Write(f.data)
	}
	tw.Close()
	gz.Close()
	os.WriteFile(p, buf.Bytes(), 0o644)
	return p
}

func TestUpdateOfflineBundle(t *testing.T) {
	u := updateEnv(t, false)
	os.RemoveAll(filepath.Join(u.home, "agent", "state", "updates", "releases"))
	bundleFile(t, u.svc.Cfg.UpdatesDir, u.new, u.sg.sign(t, u.new))
	m, _ := release.Parse(u.new)
	arch := u.svc.Arch()
	u.d.onLoad = func(f *fakeDocker) {
		for _, k := range release.Keys() {
			im, _ := m.Image(k)
			f.addImage(im.Tag, im.Platforms[arch].ConfigDigest, "")
		}
	}
	res, err := u.svc.CheckUpdates(context.Background(), false, "", "")
	if err != nil || res.Latest == nil || res.Latest.Source != "offline" || len(res.Offline) != 1 || !res.Offline[0].Valid {
		t.Fatalf("offline check: %v %+v", err, res)
	}
	j := u.run(t, "update.run", `{"version":"1.3.0"}`)
	if j.State != jobs.Succeeded || u.d.loads != 1 {
		t.Fatalf("%s %+v loads=%d\n%s", j.State, j.Error, u.d.loads, logsOf(t, u.tenv, j.ID))
	}
	if got := u.env()["API_IMAGE"]; got != m.Images["api"].Platforms[arch].ConfigDigest {
		t.Fatalf("offline update must pin the verified image id, got %s", got)
	}
}

func TestUpdateOfflineRefusesWrongIDsAndTamperedBundles(t *testing.T) {
	u := updateEnv(t, false)
	os.RemoveAll(filepath.Join(u.home, "agent", "state", "updates", "releases"))
	bundleFile(t, u.svc.Cfg.UpdatesDir, u.new, u.sg.sign(t, u.new))
	u.d.onLoad = func(f *fakeDocker) { // the archive carries other images than the manifest names
		m, _ := release.Parse(u.new)
		for _, k := range release.Keys() {
			im, _ := m.Image(k)
			f.addImage(im.Tag, dg("evil", k, 2), "")
		}
	}
	j := u.run(t, "update.run", `{"version":"1.3.0"}`)
	if j.State != jobs.Failed || j.Error.Code != "digest_mismatch" || slices.Contains(u.calls, "backup") {
		t.Fatalf("wrong image ids accepted: %s %+v", j.State, j.Error)
	}
	// tampered manifest inside a bundle: listed as invalid, never offered
	os.RemoveAll(u.svc.Cfg.UpdatesDir)
	os.MkdirAll(u.svc.Cfg.UpdatesDir, 0o700)
	bundleFile(t, u.svc.Cfg.UpdatesDir, bytes.Replace(u.new, []byte(`Yeni`), []byte(`Kötü`), 1), u.sg.sign(t, u.new))
	res, _ := u.svc.CheckUpdates(context.Background(), false, "", "")
	if len(res.Available) != 0 || len(res.Offline) != 1 || res.Offline[0].Valid || res.Offline[0].Error == "" {
		t.Fatalf("tampered bundle offered: %+v", res)
	}
}

func TestUpdateAgentHandover(t *testing.T) {
	u := updateEnv(t, true)
	j := u.run(t, "update.run", `{"version":"1.3.0"}`)
	if j.State != jobs.Succeeded {
		t.Fatalf("%s %+v\n%s", j.State, j.Error, logsOf(t, u.tenv, j.ID))
	}
	var res map[string]any
	json.Unmarshal(j.Result, &res)
	if res["agentUpdated"] != true || !slices.Contains(u.calls, "agentcheck") {
		t.Fatalf("agent not handed over: %v %v", res, u.calls)
	}
	spec := u.d.createdFor("handover")
	if !spec.AutoRemove || spec.Labels[LabelJob] != "" || spec.Labels[LabelHelper] != j.ID || spec.Mounts[0].ReadOnly {
		t.Fatalf("hand-over helper spec %+v", spec)
	}
	if !slices.Contains(spec.Env, "PREV=ghcr.io/rdlultra/agent@"+dg("1.2.0", "agent", 0)) {
		t.Fatalf("hand-over helper does not know the previous agent: %v", spec.Env)
	}
}

// TestUpdateResume: an agent restart in the middle of the swap rolls the update back; one after the health gate
// completes it; the new agent acknowledges a hand-over.
func TestUpdateResume(t *testing.T) {
	u := updateEnv(t, false)
	st := &updateState{Kind: "update", From: "1.2.0", To: "1.3.0", Phase: "swapped", PGVolume: "rdlultra_pgdata", KeptPG: "rdlultra_pgdata_before_update_x",
		LastWAL: "000000010000000000000004", HelperImage: "backup:new", Warnings: []string{}}
	st.ConfigBefore = filepath.Join(u.home, "snap")
	if err := u.svc.snapshotConfig(st.ConfigBefore); err != nil {
		t.Fatal(err)
	}
	original, _ := os.ReadFile(filepath.Join(u.home, "config", "ultra.env"))
	os.WriteFile(filepath.Join(u.home, "config", "ultra.env"), []byte("ULTRA_VERSION=1.3.0\n"), 0o640)
	u.svc.setMaintenance("j-x", "update")
	j := &jobs.Job{ID: "j-20261205T030000Z-00000001", Type: "update.run"}
	u.svc.saveUpdateState(j.ID, st)
	out, err := u.svc.resumeUpdate(context.Background(), j, func(string, string) {})
	if err != nil || out == nil || out.State != jobs.RolledBack {
		t.Fatalf("resume during swap: %v %+v", err, out)
	}
	if b, _ := os.ReadFile(filepath.Join(u.home, "config", "ultra.env")); !bytes.Equal(b, original) || u.svc.Maintenance().Enabled {
		t.Fatal("interrupted update not rolled back")
	}
	if !slices.Contains(u.calls, "backpg") || !slices.Contains(u.calls, "walaside") {
		t.Fatalf("rollback steps %v", u.calls)
	}

	// after the health gate: completed forward
	st2 := *st
	st2.Phase = "healthy"
	j2 := &jobs.Job{ID: "j-20261205T030000Z-00000002", Type: "update.run"}
	u.svc.saveUpdateState(j2.ID, &st2)
	u.svc.setMaintenance("j-x", "update")
	out, err = u.svc.resumeUpdate(context.Background(), j2, func(string, string) {})
	if err != nil || out.State != jobs.Succeeded || u.svc.Maintenance().Enabled {
		t.Fatalf("resume after health: %v %+v", err, out)
	}

	// hand-over: this agent runs the new image → acknowledges
	st3 := *st
	st3.Phase, st3.AgentFrom, st3.AgentTo = "agent-handover", "ghcr.io/rdlultra/agent@"+dg("1.2.0", "agent", 0), "ghcr.io/rdlultra/agent@"+dg("1.3.0", "agent", 0)
	u.d.addImage(st3.AgentTo, "sha256:"+strings.Repeat("a", 64), st3.AgentTo)
	u.d.selfImage = "sha256:" + strings.Repeat("a", 64)
	j3 := &jobs.Job{ID: "j-20261205T030000Z-00000003", Type: "update.run"}
	u.svc.saveUpdateState(j3.ID, &st3)
	out, err = u.svc.resumeUpdate(context.Background(), j3, func(string, string) {})
	if err != nil || out.State != jobs.Succeeded || !fileExists(filepath.Join(u.svc.updateDir(j3.ID), "agent-ack")) {
		t.Fatalf("hand-over ack: %v %+v", err, out)
	}
	if r, _ := out.Result.(map[string]any); r["agentUpdated"] != true {
		t.Fatalf("result %v", out.Result)
	}
}

func TestEnvFileRewrite(t *testing.T) {
	in := []byte("# comment\nULTRA_VERSION=1.2.0\nAPI_IMAGE=a@sha256:1\nDOMAIN=x\n")
	out := string(setEnv(in, map[string]string{"ULTRA_VERSION": "1.3.0", "API_IMAGE": "b@sha256:2", "NEW_KEY": "v"}))
	if out != "# comment\nULTRA_VERSION=1.3.0\nAPI_IMAGE=b@sha256:2\nDOMAIN=x\nNEW_KEY=v\n" {
		t.Fatalf("got %q", out)
	}
	if inferMirror("mirror.local:5000/api@sha256:1", "ghcr.io/rdlultra/api") != "mirror.local:5000" ||
		inferMirror("ghcr.io/rdlultra/api@sha256:1", "ghcr.io/rdlultra/api") != "" || inferMirror("sha256:abc", "ghcr.io/rdlultra/api") != "" {
		t.Fatal("inferMirror")
	}
}
