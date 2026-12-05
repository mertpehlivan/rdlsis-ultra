package ops

import (
	"archive/tar"
	"archive/zip"
	"bytes"
	"context"
	"crypto/ecdsa"
	"crypto/elliptic"
	"crypto/rand"
	"crypto/x509"
	"crypto/x509/pkix"
	"encoding/hex"
	"encoding/json"
	"encoding/pem"
	"errors"
	"io"
	"math/big"
	"os"
	"path/filepath"
	"strings"
	"testing"
	"time"

	"rdlultra.net/agent/internal/docker"
	"rdlultra.net/agent/internal/jobs"
)

// ---- diagnostics: strict redaction (O7)

func TestDiagBundleStrictRedactionLeaksNothing(t *testing.T) {
	te := newTenv(t)
	const (
		kek     = "S2VLc2VlZGVkS0VLdmFsdWVGb3JUaGVMZWFrVGVzdDA="
		dbPass  = "seededDbPassw0rdXyZ"
		valkey  = "valkeySeededSecret77"
		smtp    = "smtpSeededSecret!42"
		email   = "ayse.yilmaz@uni.edu.tr"
		given   = "Ayşegül"
		family  = "Karabıyık"
		display = "Zeynep Çağlayan"
	)
	sec := filepath.Join(te.home, "secrets")
	os.WriteFile(filepath.Join(sec, "kek.b64"), []byte(kek+"\n"), 0o600)
	os.WriteFile(filepath.Join(sec, "db_password"), []byte(dbPass+"\n"), 0o600)
	os.WriteFile(filepath.Join(sec, "valkey_password"), []byte(valkey), 0o600)
	os.MkdirAll(filepath.Join(sec, "runtime", "valkey"), 0o700)
	os.WriteFile(filepath.Join(sec, "runtime", "valkey", "valkey.conf"), []byte("requirepass "+valkey+"\n"), 0o400)
	// the values appear verbatim (no key=value shape) in service logs and in a job log
	te.d.addService("rdlultra", "worker", "none",
		"connecting with "+dbPass+" to postgres",
		"cache auth "+valkey,
		"kek loaded "+kek,
		"smtp_password="+smtp+" host=mail.example",
		"mail to "+email+" failed",
		given+" "+family+" uploaded a publication",
		"profile of "+strings.ToUpper(family)+" updated by "+display)
	te.d.run = func(ctx context.Context, step string, spec docker.CreateSpec) ([]string, int) {
		switch step {
		case "names":
			return []string{given + " " + family + " ", display}, 0
		case "schema":
			return []string{"30|30"}, 0
		case "audit":
			return []string{"user.login|12", "person.update|3"}, 0
		}
		return nil, 0
	}
	j := te.run(t, "diag.bundle", `{"logLines":50}`)
	if j.State != jobs.Succeeded {
		t.Fatalf("%s %s", j.State, logsOf(t, te, j.ID))
	}
	p, _ := te.eng.ArtifactPath(j)
	zr, err := zip.OpenReader(p)
	if err != nil {
		t.Fatal(err)
	}
	defer zr.Close()
	var all strings.Builder
	names := map[string]bool{}
	for _, f := range zr.File {
		names[f.Name] = true
		rc, _ := f.Open()
		b, _ := io.ReadAll(rc)
		rc.Close()
		all.Write(b)
		all.WriteString("\n")
	}
	for _, want := range []string{"versions.json", "containers.json", "audit-summary.json", "logs/worker.log"} {
		if !names[want] {
			t.Errorf("missing %s (have %v)", want, names)
		}
	}
	content := all.String()
	for _, leak := range []string{kek, dbPass, valkey, smtp, email, given, family, strings.ToUpper(family), "Zeynep", "Çağlayan"} {
		if strings.Contains(content, leak) {
			t.Errorf("bundle leaks %q", leak)
		}
	}
	if !strings.Contains(content, "[NAME]") || !strings.Contains(content, "user.login") {
		t.Error("expected redacted names and the audit summary")
	}
	// the names never reach the job log either
	if l := logsOf(t, te, j.ID); strings.Contains(l, family) || strings.Contains(l, "Zeynep") {
		t.Fatalf("job log leaks a name: %s", l)
	}
}

func TestDiagRedactorWords(t *testing.T) {
	r := &diagRedactor{names: map[string]bool{"can": true, "yılmaz": true, "ışık": true}}
	got := r.Text("we can fix it; Can Yılmaz and IŞIK left; cannot")
	if got != "we can fix it; [NAME] [NAME] and [NAME] left; cannot" {
		t.Fatalf("%q", got)
	}
}

// ---- migration package

func testCert(t *testing.T, names ...string) (certPEM, keyPEM []byte) {
	t.Helper()
	k, _ := ecdsa.GenerateKey(elliptic.P256(), rand.Reader)
	tpl := &x509.Certificate{SerialNumber: big.NewInt(7), Subject: pkix.Name{CommonName: names[0]}, DNSNames: names,
		NotBefore: time.Now().Add(-time.Hour), NotAfter: time.Now().Add(90 * 24 * time.Hour),
		ExtKeyUsage: []x509.ExtKeyUsage{x509.ExtKeyUsageServerAuth}}
	der, err := x509.CreateCertificate(rand.Reader, tpl, tpl, &k.PublicKey, k)
	if err != nil {
		t.Fatal(err)
	}
	kb, _ := x509.MarshalPKCS8PrivateKey(k)
	return pem.EncodeToMemory(&pem.Block{Type: "CERTIFICATE", Bytes: der}), pem.EncodeToMemory(&pem.Block{Type: "PRIVATE KEY", Bytes: kb})
}

// buildPackage writes a package from a fake source installation and returns its path.
func buildPackage(t *testing.T, te *tenv, pass string, version string, mutate func(m *MigrationManifest)) string {
	t.Helper()
	old := MigrationKDFIterations
	MigrationKDFIterations = 100000
	t.Cleanup(func() { MigrationKDFIterations = old })
	te.svc.Cfg.Version = version
	id := "20261201T020000Z"
	writeBackup(t, te.home, id, map[string]string{"pgdata/base.tar.gz.age": "AGE-BASE", "pgdata/pg_wal.tar.gz.age": "AGE-WAL",
		"rdlultra.dump.age": "AGE-DUMP", "schema-version.txt": "30|x"})
	certPEM, keyPEM := testCert(t, "arastirma.example.edu.tr")
	inner := map[string][]byte{
		"secrets/kek.b64":                                        []byte("a2VrLWtlay1rZWsta2VrLWtlay1rZWsta2VrLWtlazA=\n"),
		"secrets/db_password":                                    []byte("pw\n"),
		"secrets/agent_hmac.key":                                 []byte("aGtleQ==\n"),
		"secrets/backup_identity.txt":                            []byte("AGE-SECRET-KEY-1XYZ\n"),
		"secrets/certs/" + strings.Repeat("ab", 32) + "/key.pem": keyPEM,
		"config/caddy/tls/custom.crt":                            certPEM,
		"config/caddy/tls/custom.key":                            keyPEM,
		"config/installation-id":                                 []byte("inst-1234\n"),
		"config/settings.json":                                   installedJSON(&InstalledSettings{Schema: SettingsSchema, Version: 4, Source: "applied", Settings: migCustomSettings()}),
		"db-config.json":                                         []byte(`{"opsSetting":{"version":4},"appSetting":[{"section":"mail","version":2}]}`),
		"ledger/erasure-ledger.jsonl":                            []byte(`{"seq":1}` + "\n"),
		"ledger/erasure-ledger.head":                             []byte("abc\n"),
	}
	m := &MigrationManifest{Schema: MigrationSchema, JobID: "j-1"}
	m.Source.Version, m.Source.Domain, m.Source.TLSMode, m.Source.SettingsVer = version, "arastirma.example.edu.tr", TLSModeCustom, 4
	m.Keys.KekKid = "kid1"
	m.Backup.ID = id
	if mutate != nil {
		mutate(m)
	}
	p := filepath.Join(t.TempDir(), "pkg.ultra")
	if err := te.svc.writeMigrationPackage(p, m, inner, pass, id); err != nil {
		t.Fatal(err)
	}
	return p
}

func migCustomSettings() Settings {
	st := DefaultSettings()
	st.Site.Domain = "arastirma.example.edu.tr"
	st.TLS.Mode = TLSModeCustom
	st.TLS.ACMEEmail = "bilgiislem@example.edu.tr"
	st.TLS.CustomCertSha256 = strings.Repeat("ab", 32)
	return st
}

func openPkg(t *testing.T, p, pass, target string) (*MigrationContents, error) {
	t.Helper()
	f, err := os.Open(p)
	if err != nil {
		t.Fatal(err)
	}
	defer f.Close()
	return OpenMigrationPackage(f, pass, target, "")
}

func migCode(err error) string {
	var me *MigrationError
	if errors.As(err, &me) {
		return me.Code
	}
	return ""
}

func TestMigrationPackageRoundTripAndRefusals(t *testing.T) {
	te := newTenv(t)
	const pass = "correct horse battery staple"
	p := buildPackage(t, te, pass, "1.4.0", nil)
	mc, err := openPkg(t, p, pass, "1.4.2")
	if err != nil {
		t.Fatal(err)
	}
	if string(mc.Secrets["secrets/db_password"]) != "pw\n" || mc.Manifest.Backup.ID != "20261201T020000Z" {
		t.Fatalf("%+v", mc.Manifest)
	}
	// the manifest and the tar never carry a secret in clear
	raw, _ := os.ReadFile(p)
	for _, s := range []string{"AGE-SECRET-KEY", "a2VrLWtlay1r", "PRIVATE KEY", "inst-1234", "bilgiislem"} {
		if bytes.Contains(raw, []byte(s)) {
			t.Errorf("package leaks %q in clear", s)
		}
	}
	if _, err := openPkg(t, p, "wrong passphrase!!", ""); migCode(err) != "wrong_passphrase" {
		t.Fatalf("wrong passphrase: %v", err)
	}
	if _, err := openPkg(t, p, pass, "2.0.0"); migCode(err) != "version_incompatible" {
		t.Fatalf("cross-major: %v", err)
	}
	if _, err := openPkg(t, p, pass, "1.3.9"); migCode(err) != "version_incompatible" {
		t.Fatalf("older target: %v", err)
	}
	// tampering: one byte in each region
	entries := tarEntries(t, raw)
	for _, name := range []string{"manifest.json", "secrets.enc", "backup/20261201T020000Z/pgdata/base.tar.gz.age"} {
		bad := flipIn(t, raw, entries[name])
		q := filepath.Join(t.TempDir(), "bad.ultra")
		os.WriteFile(q, bad, 0o600)
		_, err := openPkg(t, q, pass, "")
		if c := migCode(err); c != "tampered" && !(name == "manifest.json" && (c == "wrong_passphrase" || c == "invalid_package")) {
			t.Errorf("tampered %s accepted or misreported: %v", name, err)
		}
	}
	// truncation
	q := filepath.Join(t.TempDir(), "short.ultra")
	os.WriteFile(q, raw[:len(raw)-2048], 0o600)
	if _, err := openPkg(t, q, pass, ""); migCode(err) != "tampered" {
		t.Errorf("truncated package: %v", err)
	}
}

type span struct{ off, n int }

func tarEntries(t *testing.T, raw []byte) map[string]span {
	t.Helper()
	out := map[string]span{}
	r := bytes.NewReader(raw)
	tr := tar.NewReader(r)
	for {
		h, err := tr.Next()
		if err == io.EOF {
			return out
		}
		if err != nil {
			t.Fatal(err)
		}
		off := len(raw) - r.Len()
		out[h.Name] = span{off, int(h.Size)}
	}
}

func flipIn(t *testing.T, raw []byte, s span) []byte {
	t.Helper()
	if s.n == 0 {
		t.Fatal("empty span")
	}
	b := append([]byte(nil), raw...)
	b[s.off+s.n/2] ^= 0x01
	return b
}

func TestStreamCipherChunks(t *testing.T) {
	key := bytes.Repeat([]byte{7}, 32)
	for _, n := range []int{0, 1, migChunk - 1, migChunk, migChunk + 1, 3 * migChunk} {
		plain := bytes.Repeat([]byte{0x5a}, n)
		enc, err := sealStream(key, plain)
		if err != nil {
			t.Fatal(err)
		}
		got, err := openStream(key, enc)
		if err != nil || !bytes.Equal(got, plain) {
			t.Fatalf("n=%d: %v", n, err)
		}
		if n >= migChunk { // dropping the final chunk must not verify
			if _, err := openStream(key, enc[:len(migMagic)+migChunk+16]); err == nil && n > migChunk {
				t.Fatalf("n=%d: truncated stream accepted", n)
			}
		}
	}
}

func TestUnpackMigrationPlacesFilesAndChangesDomain(t *testing.T) {
	src := newTenv(t)
	const pass = "another long passphrase"
	p := buildPackage(t, src, pass, "1.4.0", nil)
	home := t.TempDir()
	for _, d := range []string{"secrets", "config", "backups/base", "agent/state"} {
		os.MkdirAll(filepath.Join(home, d), 0o700)
	}
	res, err := UnpackMigration(UnpackOptions{Home: home, Package: p, Passphrase: pass, TargetVersion: "1.4.0", Domain: "yeni.example.edu.tr"})
	if err != nil {
		t.Fatal(err)
	}
	if !res.DomainChanged || !res.TLSModeChanged || res.TLSMode != TLSModeACME || res.SettingsVersion != 5 {
		t.Fatalf("%+v", res)
	}
	in, err := readInstalled(filepath.Join(home, "config"))
	if err != nil || in.Settings.Site.Domain != "yeni.example.edu.tr" || in.Source != "migration" || in.Settings.TLS.CustomCertSha256 != "" {
		t.Fatalf("%+v %v", in, err)
	}
	for rel, mode := range map[string]os.FileMode{"secrets/kek.b64": 0o600, "config/caddy/tls/custom.key": 0o600, "config/caddy/tls/custom.crt": 0o644,
		"backups/base/20261201T020000Z/pgdata/base.tar.gz.age": 0o640, "agent/state/migration/import/ledger/erasure-ledger.jsonl": 0o600,
		"agent/state/migration/pending.json": 0o600} {
		st, err := os.Stat(filepath.Join(home, rel))
		if err != nil || st.Mode().Perm() != mode {
			t.Errorf("%s: %v %v", rel, err, st)
		}
	}
	// the physical base backup lives in pgdata/ (lab finding: a package without it failed the restore preflight)
	key, _ := hex.DecodeString(hmacKeyHex)
	if r := VerifyManifest(filepath.Join(home, "backups", "base", "20261201T020000Z"), key); r.Status != "valid" {
		t.Fatalf("unpacked backup does not verify: %+v", r)
	}
	// a second server state with a different KEK is refused
	home2 := t.TempDir()
	for _, d := range []string{"secrets", "config", "backups/base", "agent/state"} {
		os.MkdirAll(filepath.Join(home2, d), 0o700)
	}
	os.WriteFile(filepath.Join(home2, "secrets", "kek.b64"), []byte("other"), 0o600)
	if _, err := UnpackMigration(UnpackOptions{Home: home2, Package: p, Passphrase: pass}); migCode(err) != "conflict" {
		t.Fatalf("conflict expected: %v", err)
	}
	if fileExists(filepath.Join(home2, "backups/base/20261201T020000Z")) {
		t.Fatal("a refused unpack left the backup behind")
	}
	// same domain keeps the custom certificate
	home3 := t.TempDir()
	for _, d := range []string{"secrets", "config", "backups/base", "agent/state"} {
		os.MkdirAll(filepath.Join(home3, d), 0o700)
	}
	res, err = UnpackMigration(UnpackOptions{Home: home3, Package: p, Passphrase: pass})
	if err != nil || res.DomainChanged || res.TLSMode != TLSModeCustom || res.SettingsVersion != 4 {
		t.Fatalf("%+v %v", res, err)
	}
}

func TestMigrationExportNeedsPassphraseAndFourEyes(t *testing.T) {
	te := newTenv(t)
	req := jobs.SubmitRequest{Type: "migration.export", Params: json.RawMessage(`{}`), RequestedBy: "user:1", Reason: "move server", Source: "panel",
		Secrets: json.RawMessage(`{"passphrase":"short"}`)}
	if _, _, err := te.eng.Submit(req); err == nil || !strings.Contains(err.Error(), "12 characters") {
		t.Fatalf("short passphrase accepted: %v", err)
	}
	req.Secrets = json.RawMessage(`{"passphrase":"a long enough passphrase"}`)
	if _, _, err := te.eng.Submit(req); err == nil || !strings.Contains(err.Error(), "approval") {
		t.Fatalf("export without approval accepted: %v", err)
	}
	bg := ApprovalBreakGlassForTest()
	req.ApprovalMode = &bg
	if _, _, err := te.eng.Submit(req); err == nil || !strings.Contains(err.Error(), "break-glass") {
		t.Fatalf("break-glass from the panel accepted: %v", err)
	}
}

func ApprovalBreakGlassForTest() string { return jobs.ApprovalBreakGlass }

// ---- admin.reset_mfa

func TestResetMFAIsCLIOnlyAndValidated(t *testing.T) {
	te := newTenv(t)
	sum := strings.Repeat("a", 64)
	req := jobs.SubmitRequest{Type: "admin.reset_mfa", Params: json.RawMessage(`{"email":"admin@uni.edu.tr","tokenSha256":"` + sum + `"}`),
		RequestedBy: "user:1", Reason: "lost phone", Source: "panel"}
	if _, _, err := te.eng.Submit(req); err == nil || !strings.Contains(err.Error(), "cli") {
		t.Fatalf("panel reset accepted: %v", err)
	}
	req.Source = "cli"
	req.Params = json.RawMessage(`{"email":"x'; drop table user_account; --@a.b","tokenSha256":"` + sum + `"}`)
	if _, _, err := te.eng.Submit(req); err == nil {
		t.Fatal("injection-shaped e-mail accepted")
	}
	os.WriteFile(filepath.Join(te.home, "secrets", "db_password"), []byte("pw"), 0o600)
	var sql string
	te.d.run = func(ctx context.Context, step string, spec docker.CreateSpec) ([]string, int) {
		switch step {
		case "ready":
			return []string{"1"}, 0
		case "lookup":
			return []string{"0b7c2f9e-1111-4222-8333-944455556666|ACTIVE|t"}, 0
		}
		return nil, 0
	}
	req.Params = json.RawMessage(`{"email":"Admin@Uni.edu.tr","tokenSha256":"` + sum + `"}`)
	req.RequestedBy, req.Reason = "cli:root@host", "lost phone; it's urgent"
	j, _, err := te.eng.Submit(req)
	if err != nil {
		t.Fatal(err)
	}
	te.eng.Wait(context.Background(), j.ID)
	j, _ = te.eng.Store.Get(j.ID)
	if j.State != jobs.Succeeded {
		t.Fatalf("%s %s", j.State, logsOf(t, te, j.ID))
	}
	sql = string(te.d.stdinOf("reset"))
	for _, want := range []string{"ops.break_glass.mfa_reset", "INSERT INTO ops_break_glass", "'MFA_ENROLMENT', '" + sum + "'",
		"sessions_valid_from = now()", "'lost phone; it''s urgent'", "'cli:root@host'"} {
		if !strings.Contains(sql, want) {
			t.Errorf("reset SQL lacks %q:\n%s", want, sql)
		}
	}
}

// ---- snapshots and retention

func TestSnapshotKeepsKeyByReferenceAndPrunes(t *testing.T) {
	te := newTenv(t)
	_, keyPEM := testCert(t, "a.example.edu.tr")
	store := strings.Repeat("cd", 32)
	sd := filepath.Join(te.home, "secrets", "certs", store)
	os.MkdirAll(sd, 0o700)
	os.WriteFile(filepath.Join(sd, "key.pem"), keyPEM, 0o600)
	dir := filepath.Join(te.home, "agent", "state", "config", "j-20261101T000000Z-00000001", "before")
	if err := te.svc.writeSnapshotFile(dir, outCustomKey, keyPEM); err != nil {
		t.Fatal(err)
	}
	if fileExists(filepath.Join(dir, filepath.FromSlash(outCustomKey))) || !fileExists(filepath.Join(dir, filepath.FromSlash(outCustomKey)+keyRefSuffix)) {
		t.Fatal("key stored as a copy instead of a reference")
	}
	b, err := te.svc.readSnapshotFile(dir, outCustomKey)
	if err != nil || !bytes.Equal(b, keyPEM) {
		t.Fatalf("reference not resolved: %v", err)
	}
	// a key that is not in the store is copied, and removed by the retention once the job is settled (unknown job)
	other := filepath.Join(te.home, "agent", "state", "config", "j-20261102T000000Z-00000002", "before")
	te.svc.writeSnapshotFile(other, outCustomKey, []byte("NOT-IN-STORE"))
	sec := filepath.Join(te.home, "agent", "state", "secret", "j-20261103T000000Z-00000003")
	os.MkdirAll(filepath.Join(sec, "before"), 0o700)
	os.WriteFile(filepath.Join(sec, "before", "db_password"), []byte("old-db-password"), 0o600)
	os.WriteFile(filepath.Join(sec, "db_password.next"), []byte("new-db-password"), 0o600)
	os.WriteFile(filepath.Join(sec, "state.json"), []byte(`{}`), 0o600)
	if l := te.svc.Leftovers(); len(l.KeyCopies) != 1 || len(l.SecretSnapshots) != 1 {
		t.Fatalf("leftovers before prune: %+v", l)
	}
	rep := te.svc.PruneState()
	if len(rep.KeyCopies) != 1 || len(rep.SecretSnapshots) != 2 {
		t.Fatalf("%+v", rep)
	}
	if fileExists(filepath.Join(sec, "before")) || !fileExists(filepath.Join(sec, "state.json")) {
		t.Fatal("secret snapshot not pruned or state removed")
	}
	if l := te.svc.Leftovers(); len(l.KeyCopies)+len(l.SecretSnapshots) != 0 {
		t.Fatalf("leftovers after prune: %+v", l)
	}
	// a tampered store entry is refused when the snapshot is put back
	os.WriteFile(filepath.Join(sd, "key.pem"), []byte("changed"), 0o600)
	if _, err := te.svc.readSnapshotFile(dir, outCustomKey); err == nil {
		t.Fatal("mismatching store key accepted")
	}
}

// ---- hardening audit

func TestHardeningAuditFindsAndClears(t *testing.T) {
	te := newTenv(t)
	sec := filepath.Join(te.home, "secrets")
	os.Chmod(sec, 0o700)
	os.WriteFile(filepath.Join(sec, "kek.b64"), []byte("a2VrLWtlay1rZWsta2VrLWtlay1rZWsta2VrLWtlazA=\n"), 0o600)
	os.Chmod(filepath.Join(te.home, "agent"), 0o700)
	os.Chmod(filepath.Join(te.home, "agent", "state"), 0o700)
	for _, c := range te.d.containers {
		c.host = docker.HostConfig{ReadonlyRootfs: true, CapDrop: []string{"ALL"}, SecurityOpt: []string{"no-new-privileges:true"}}
		if c.labels[LabelService] == "caddy" {
			c.host.CapAdd = []string{"NET_BIND_SERVICE"}
			c.ports = map[string][]docker.PortBinding{"443/tcp": {{HostIP: "0.0.0.0", HostPort: "443"}}, "80/tcp": {{HostPort: "80"}}}
		}
		if c.labels[LabelService] == "api" {
			c.user = "1001"
		}
	}
	byID := func(r *HardeningResult) map[string]HCheck {
		m := map[string]HCheck{}
		for _, c := range r.Checks {
			m[c.ID] = c
		}
		return m
	}
	audit := func(params string) map[string]HCheck {
		j := te.run(t, "hardening.audit", params)
		if j.State != jobs.Succeeded {
			t.Fatalf("%s %s", j.State, logsOf(t, te, j.ID))
		}
		r := te.svc.LatestHardening()
		if r == nil || r.JobID != j.ID {
			t.Fatal("latest.json not written")
		}
		return byID(r)
	}
	c := audit(`{}`)
	for _, id := range []string{"secrets_permissions", "published_ports", "container_hardening", "kept_volumes", "snapshot_leftovers"} {
		if c[id].Status != HPass {
			t.Errorf("%s: %+v", id, c[id])
		}
	}
	if c["ssh"].Status != HSkip || c["host_ports"].Status != HSkip {
		t.Errorf("host checks without facts: %+v %+v", c["ssh"], c["host_ports"])
	}
	// break things: world-readable secret, an extra published port, a privileged container, an old kept volume
	os.Chmod(filepath.Join(sec, "kek.b64"), 0o644)
	for _, ct := range te.d.containers {
		if ct.labels[LabelService] == "postgres" {
			ct.ports = map[string][]docker.PortBinding{"5432/tcp": {{HostIP: "0.0.0.0", HostPort: "5432"}}}
			ct.host.Privileged = true
		}
	}
	te.d.volumes = []docker.Volume{{Name: "rdlultra_pgdata_before_restore_20261101T000000Z", CreatedAt: time.Now().Add(-10 * 24 * time.Hour).UTC().Format(time.RFC3339),
		Labels: map[string]string{LabelKeptBeforeRestore: "20261101T000000Z"}}}
	facts := `{"hostFacts":{"collectedAt":"` + time.Now().UTC().Format(time.RFC3339) + `","ssh":{"present":true,"permitRootLogin":"yes","passwordAuthentication":"yes","port":22},` +
		`"firewall":{"tool":"none","active":false},"ntp":{"known":true,"synchronized":true},"listening":[{"addr":"0.0.0.0","port":5432},{"addr":"127.0.0.1","port":7701},{"addr":"0.0.0.0","port":443}]}}`
	c = audit(facts)
	for _, id := range []string{"secrets_permissions", "published_ports", "container_hardening", "kept_volumes", "ssh", "host_ports"} {
		if c[id].Status != HFail || c[id].Remediation == "" {
			t.Errorf("%s should fail with a remediation: %+v", id, c[id])
		}
	}
	if c["firewall"].Status != HWarn {
		t.Errorf("firewall: %+v", c["firewall"])
	}
	// fix them again
	os.Chmod(filepath.Join(sec, "kek.b64"), 0o600)
	for _, ct := range te.d.containers {
		if ct.labels[LabelService] == "postgres" {
			ct.ports, ct.host.Privileged = nil, false
		}
	}
	te.d.volumes = nil
	c = audit(`{}`)
	for _, id := range []string{"secrets_permissions", "published_ports", "container_hardening", "kept_volumes"} {
		if c[id].Status != HPass {
			t.Errorf("%s after the fix: %+v", id, c[id])
		}
	}
	if c["ssh"].Status != HFail { // stored host facts are reused until the next `ultra audit`
		t.Errorf("ssh facts not reused: %+v", c["ssh"])
	}
}

func TestListeningParser(t *testing.T) {
	p := filepath.Join(t.TempDir(), "tcp")
	os.WriteFile(p, []byte(`  sl  local_address rem_address   st tx_queue rx_queue tr tm->when retrnsmt   uid  timeout inode
   0: 00000000:01BB 00000000:0000 0A 00000000:00000000 00:00000000 00000000     0        0 1 1 0000000000000000 100 0 0 10 0
   1: 0100007F:1E15 00000000:0000 0A 00000000:00000000 00:00000000 00000000     0        0 2 1 0000000000000000 100 0 0 10 0
   2: 0100007F:1E16 0100007F:1E15 01 00000000:00000000 00:00000000 00000000     0        0 3 1 0000000000000000 100 0 0 10 0
`), 0o644)
	got := listening(p, false)
	if len(got) != 2 || got[0] != (HostSocket{"0.0.0.0", 443}) || got[1] != (HostSocket{"127.0.0.1", 7701}) {
		t.Fatalf("%+v", got)
	}
}
