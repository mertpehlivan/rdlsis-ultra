package ops

import (
	"context"
	"crypto"
	"crypto/ecdsa"
	"crypto/elliptic"
	"crypto/rand"
	"crypto/rsa"
	"crypto/x509"
	"crypto/x509/pkix"
	"encoding/json"
	"encoding/pem"
	"math/big"
	"os"
	"path/filepath"
	"slices"
	"strings"
	"testing"
	"time"

	"rdlultra.net/agent/internal/docker"
	"rdlultra.net/agent/internal/jobs"
)

// testPKI is a private CA with helpers to issue site certificates.
type testPKI struct {
	caKey  *ecdsa.PrivateKey
	ca     *x509.Certificate
	caPEM  string
	serial int64
}

func newPKI(t *testing.T) *testPKI {
	t.Helper()
	k, _ := ecdsa.GenerateKey(elliptic.P256(), rand.Reader)
	tpl := &x509.Certificate{SerialNumber: big.NewInt(1), Subject: pkix.Name{CommonName: "Uni Test Root"},
		NotBefore: time.Now().Add(-time.Hour), NotAfter: time.Now().Add(10 * 365 * 24 * time.Hour), IsCA: true,
		BasicConstraintsValid: true, KeyUsage: x509.KeyUsageCertSign}
	der, err := x509.CreateCertificate(rand.Reader, tpl, tpl, &k.PublicKey, k)
	if err != nil {
		t.Fatal(err)
	}
	ca, _ := x509.ParseCertificate(der)
	return &testPKI{caKey: k, ca: ca, caPEM: string(pem.EncodeToMemory(&pem.Block{Type: "CERTIFICATE", Bytes: der})), serial: 10}
}

type leafOpts struct {
	names              []string
	notBefore, notAfer time.Time
	key                crypto.Signer
	isCA               bool
	eku                []x509.ExtKeyUsage
}

// issue returns the leaf PEM (leaf + CA unless leafOnly) and the key PEM (PKCS#8).
func (p *testPKI) issue(t *testing.T, o leafOpts) (certPEM, keyPEM string) {
	t.Helper()
	if o.key == nil {
		o.key, _ = ecdsa.GenerateKey(elliptic.P256(), rand.Reader)
	}
	if o.notBefore.IsZero() {
		o.notBefore = time.Now().Add(-time.Hour)
	}
	if o.notAfer.IsZero() {
		o.notAfer = time.Now().Add(90 * 24 * time.Hour)
	}
	if o.eku == nil {
		o.eku = []x509.ExtKeyUsage{x509.ExtKeyUsageServerAuth}
	}
	p.serial++
	tpl := &x509.Certificate{SerialNumber: big.NewInt(p.serial), Subject: pkix.Name{CommonName: o.names[0]}, DNSNames: o.names,
		NotBefore: o.notBefore, NotAfter: o.notAfer, ExtKeyUsage: o.eku, IsCA: o.isCA, BasicConstraintsValid: true,
		KeyUsage: x509.KeyUsageDigitalSignature}
	der, err := x509.CreateCertificate(rand.Reader, tpl, p.ca, o.key.Public(), p.caKey)
	if err != nil {
		t.Fatal(err)
	}
	kd, _ := x509.MarshalPKCS8PrivateKey(o.key)
	return string(pem.EncodeToMemory(&pem.Block{Type: "CERTIFICATE", Bytes: der})),
		string(pem.EncodeToMemory(&pem.Block{Type: "PRIVATE KEY", Bytes: kd}))
}

func codes(ps []CertProblem) []string {
	out := []string{}
	for _, p := range ps {
		out = append(out, p.Code)
	}
	slices.Sort(out)
	return out
}

func TestValidateBundleCodes(t *testing.T) {
	p := newPKI(t)
	site := []string{"arastirma.example.edu.tr"}
	good, goodKey := p.issue(t, leafOpts{names: site})
	other, otherKey := p.issue(t, leafOpts{names: site})
	expired, expiredKey := p.issue(t, leafOpts{names: site, notBefore: time.Now().Add(-48 * time.Hour), notAfer: time.Now().Add(-time.Hour)})
	future, futureKey := p.issue(t, leafOpts{names: site, notBefore: time.Now().Add(48 * time.Hour)})
	soon, soonKey := p.issue(t, leafOpts{names: site, notAfer: time.Now().Add(10 * 24 * time.Hour)})
	caLeaf, caLeafKey := p.issue(t, leafOpts{names: site, isCA: true})
	client, clientKey := p.issue(t, leafOpts{names: site, eku: []x509.ExtKeyUsage{x509.ExtKeyUsageClientAuth}})
	weak, _ := rsa.GenerateKey(rand.Reader, 1024)
	weakCert, weakKey := p.issue(t, leafOpts{names: site, key: weak})
	p224, _ := ecdsa.GenerateKey(elliptic.P224(), rand.Reader)
	p224Cert, p224Key := p.issue(t, leafOpts{names: site, key: p224})
	_ = otherKey
	cases := []struct {
		name, cert, key, root string
		problems, warnings    []string
	}{
		{"valid with root", good + p.caPEM, goodKey, p.caPEM, []string{}, []string{}},
		{"valid leaf only, root given", good, goodKey, p.caPEM, []string{}, []string{}},
		{"private CA without root", good + p.caPEM, goodKey, "", []string{}, []string{"chain_untrusted"}},
		{"key mismatch", good, clientKey, p.caPEM, []string{"key_mismatch"}, []string{}},
		{"other cert's key", other, goodKey, p.caPEM, []string{"key_mismatch"}, []string{}},
		{"expired", expired, expiredKey, p.caPEM, []string{"cert_expired"}, []string{"chain_untrusted"}},
		{"not yet valid", future, futureKey, p.caPEM, []string{"cert_not_yet_valid"}, []string{"chain_untrusted"}},
		{"wrong SAN", good, goodKey, p.caPEM, []string{"san_mismatch"}, []string{}},
		{"chain order", p.caPEM + good, goodKey, p.caPEM, []string{"chain_order", "key_mismatch", "not_server_cert", "san_mismatch"}, []string{"self_signed"}},
		{"intermediate first", good + good, goodKey, p.caPEM, []string{"chain_order"}, []string{}},
		{"CA as leaf", caLeaf, caLeafKey, p.caPEM, []string{"not_server_cert"}, []string{}},
		{"client cert", client, clientKey, p.caPEM, []string{"not_server_cert"}, []string{"chain_untrusted"}},
		{"weak RSA", weakCert, weakKey, p.caPEM, []string{"key_weak"}, []string{}},
		{"P-224", p224Cert, p224Key, p.caPEM, []string{"key_unsupported"}, []string{}},
		{"expires soon", soon, soonKey, p.caPEM, []string{}, []string{"expires_soon"}},
		{"no cert", "", goodKey, "", []string{"cert_missing"}, []string{}},
		{"no key", good, "", p.caPEM, []string{"key_missing"}, []string{}},
		{"garbage cert", "hello", goodKey, "", []string{"cert_invalid"}, []string{}},
		{"key in cert field", goodKey, goodKey, "", []string{"cert_invalid"}, []string{}},
		{"garbage key", good, "-----BEGIN PRIVATE KEY-----\nAAAA\n-----END PRIVATE KEY-----\n", p.caPEM, []string{"key_invalid"}, []string{}},
		{"encrypted key", good, "-----BEGIN ENCRYPTED PRIVATE KEY-----\nAAAA\n-----END ENCRYPTED PRIVATE KEY-----\n", p.caPEM, []string{"key_encrypted"}, []string{}},
		{"bad root", good, goodKey, "nope", []string{"ca_root_invalid"}, []string{"chain_untrusted"}},
		{"too large", strings.Repeat("A", maxCertPEM+1), goodKey, "", []string{"too_large"}, []string{}},
	}
	for _, c := range cases {
		t.Run(c.name, func(t *testing.T) {
			names := site
			if c.name == "wrong SAN" {
				names = []string{"arastirma.example.edu.tr", "rdl.example.edu.tr"}
			}
			_, ps, ws := validateBundle(c.cert, c.key, c.root, names, time.Now())
			if got := codes(ps); !slices.Equal(got, c.problems) {
				t.Fatalf("problems %v, want %v (%v)", got, c.problems, ps)
			}
			if got := codes(ws); !slices.Equal(got, c.warnings) {
				t.Fatalf("warnings %v, want %v (%v)", got, c.warnings, ws)
			}
		})
	}
}

func TestUploadCertStoresKeyOnHostOnly(t *testing.T) {
	te := newTenv(t)
	p := newPKI(t)
	cert, key := p.issue(t, leafOpts{names: []string{"arastirma.example.edu.tr"}})
	body, _ := json.Marshal(map[string]any{"certPem": cert + p.caPEM, "keyPem": key, "caRootPem": p.caPEM, "domains": []string{"arastirma.example.edu.tr"}})
	res, err := te.svc.UploadCert(body)
	if err != nil || !res.OK || res.Cert == nil {
		t.Fatalf("%v %+v", err, res)
	}
	out, _ := json.Marshal(res)
	if strings.Contains(string(out), "PRIVATE KEY") || strings.Contains(string(out), strings.Split(key, "\n")[1]) {
		t.Fatal("the response carries the key")
	}
	dir := filepath.Join(te.home, "secrets", "certs", res.Cert.Sha256)
	fi, err := os.Stat(filepath.Join(dir, "key.pem"))
	if err != nil || (fi.Mode().Perm()&0o077 != 0 && os.Getenv("GOOS") != "windows") {
		t.Fatalf("key file %v %v", err, fi)
	}
	if info := readStoredInfo(filepath.Join(te.home, "config"), res.Cert.Sha256); info == nil || info.UploadedAt.IsZero() {
		t.Fatalf("meta %+v", info)
	}
	// a refused upload stores nothing
	bad, _ := json.Marshal(map[string]any{"certPem": cert, "keyPem": key, "domains": []string{"other.example.edu.tr"}})
	res2, err := te.svc.UploadCert(bad)
	if err != nil || res2.OK || codes(res2.Problems)[0] != "san_mismatch" {
		t.Fatalf("%v %+v", err, res2)
	}
	ents, _ := os.ReadDir(filepath.Join(te.home, "secrets", "certs"))
	if len(ents) != 1 {
		t.Fatalf("store has %d entries", len(ents))
	}
	// unknown fields and bad names are invalid_params
	for _, b := range []string{`{"certPem":"x","evil":1}`, `{"certPem":"x","domains":["a b"]}`} {
		if _, err := te.svc.UploadCert([]byte(b)); err == nil {
			t.Fatalf("%s accepted", b)
		}
	}
	// pruning keeps the newest entries
	for i := 0; i < certStoreKeep+2; i++ {
		c, k := p.issue(t, leafOpts{names: []string{"arastirma.example.edu.tr"}})
		b, _ := json.Marshal(map[string]any{"certPem": c, "keyPem": k, "caRootPem": p.caPEM, "domains": []string{"arastirma.example.edu.tr"}})
		if r, err := te.svc.UploadCert(b); err != nil || !r.OK {
			t.Fatal(err, r)
		}
		time.Sleep(10 * time.Millisecond)
	}
	ents, _ = os.ReadDir(filepath.Join(te.home, "secrets", "certs"))
	if len(ents) != certStoreKeep {
		t.Fatalf("store keeps %d entries, want %d", len(ents), certStoreKeep)
	}
}

func customSettings(t *testing.T, sha, root string) Settings {
	return settingsJSON(t, func(m map[string]any) {
		sub(m, "tls")["mode"] = "custom"
		sub(m, "tls")["acmeEmail"] = ""
		sub(m, "tls")["acmeCa"] = "letsencrypt" // the panel may keep it; ignored for custom
		sub(m, "tls")["customCertSha256"] = sha
		sub(m, "tls")["customCaRoot"] = root
	})
}

func TestConfigApplyCustomCertificate(t *testing.T) {
	ce := configEnv(t)
	p := newPKI(t)
	cert, key := p.issue(t, leafOpts{names: []string{"arastirma.example.edu.tr"}})
	body, _ := json.Marshal(map[string]any{"certPem": cert + p.caPEM, "keyPem": key, "caRootPem": p.caPEM, "domains": []string{"arastirma.example.edu.tr"}})
	up, err := ce.svc.UploadCert(body)
	if err != nil || !up.OK {
		t.Fatal(err, up)
	}
	// unknown fingerprint: not_found
	r := ce.render(t, 1, customSettings(t, strings.Repeat("0", 64), p.caPEM))
	if r.Valid || len(r.Problems) == 0 || r.Problems[0].Code != "not_found" {
		t.Fatalf("unknown fingerprint: %+v", r.Problems)
	}
	st := customSettings(t, up.Cert.Sha256, p.caPEM)
	r = ce.render(t, 1, st)
	if !r.Valid {
		t.Fatalf("render %+v", r.Problems)
	}
	var keyChange *FileChange
	for i, f := range r.Files {
		if f.Path == outCustomKey {
			keyChange = &r.Files[i]
		}
	}
	if keyChange == nil || keyChange.Sha256 != "" || strings.Contains(keyChange.Diff, "PRIVATE") {
		t.Fatalf("key change %+v", keyChange)
	}
	var sawPin bool
	ce.probeOut = func(spec docker.CreateSpec) []string {
		var lines []string
		for _, e := range spec.Env {
			if v, ok := strings.CutPrefix(e, "TARGETS="); ok {
				for _, l := range strings.Split(v, "\n") {
					f := strings.Split(l, "|")
					if len(f) == 6 && f[3] == "cacert" && f[4] == "/c/tls/custom-ca-root.pem" && f[5] == up.Cert.Sha256 {
						sawPin = true
					}
					lines = append(lines, "ok|"+f[0]+"|HTTP 200")
				}
			}
		}
		return lines
	}
	j := ce.apply(t, 1, st, r.BaseSha256)
	if j.State != jobs.Succeeded {
		t.Fatalf("%s %+v\n%s", j.State, j.Error, logsOf(t, ce.tenv, j.ID))
	}
	if !sawPin {
		t.Fatal("the site check did not verify the uploaded certificate (cacert + pin)")
	}
	conf := filepath.Join(ce.home, "config")
	caddy, _ := os.ReadFile(filepath.Join(conf, "caddy", "Caddyfile"))
	if !strings.Contains(string(caddy), "tls /etc/caddy/tls/custom.crt /etc/caddy/tls/custom.key") {
		t.Fatalf("Caddyfile:\n%s", caddy)
	}
	kb, err := os.ReadFile(filepath.Join(conf, "caddy", "tls", "custom.key"))
	if err != nil || !strings.Contains(string(kb), "PRIVATE KEY") {
		t.Fatal("key not written", err)
	}
	if fi, _ := os.Stat(filepath.Join(conf, "caddy", "tls", "custom.key")); fi.Mode().Perm() != 0o600 && fi.Mode().Perm()&0o077 != 0 {
		t.Fatalf("key mode %v", fi.Mode())
	}
	if logs := logsOf(t, ce.tenv, j.ID); strings.Contains(logs, strings.Split(key, "\n")[1]) {
		t.Fatal("the key is in the job log")
	}

	// a second certificate whose site check fails (served certificate does not verify) rolls back to the first
	cert2, key2 := p.issue(t, leafOpts{names: []string{"arastirma.example.edu.tr"}})
	body, _ = json.Marshal(map[string]any{"certPem": cert2, "keyPem": key2, "domains": []string{"arastirma.example.edu.tr"}})
	up2, err := ce.svc.UploadCert(body)
	if err != nil || !up2.OK || codes(up2.Warnings)[0] != "chain_untrusted" {
		t.Fatal(err, up2)
	}
	before := ce.snapshotFiles(t)
	st2 := customSettings(t, up2.Cert.Sha256, "")
	r2 := ce.render(t, 2, st2)
	if !r2.Valid {
		t.Fatalf("%+v", r2.Problems)
	}
	ce.probeOut = func(spec docker.CreateSpec) []string {
		return []string{"fail|arastirma.example.edu.tr|curl: (60) SSL certificate problem: unable to get local issuer certificate"}
	}
	j2 := ce.apply(t, 2, st2, r2.BaseSha256)
	if j2.State != jobs.RolledBack {
		t.Fatalf("%s %+v\n%s", j2.State, j2.Error, logsOf(t, ce.tenv, j2.ID))
	}
	after := ce.snapshotFiles(t)
	for rel, b := range before {
		if string(after[rel]) != string(b) {
			t.Fatalf("%s not restored", rel)
		}
	}
}

func TestParseCertProbe(t *testing.T) {
	p := newPKI(t)
	cert, _ := p.issue(t, leafOpts{names: []string{"arastirma.example.edu.tr"}, notAfer: time.Now().Add(5 * 24 * time.Hour)})
	lines := []string{"@@target|arastirma.example.edu.tr|domain"}
	lines = append(lines, strings.Split(strings.TrimSpace(cert+p.caPEM), "\n")...)
	lines = append(lines, "@@verify|0 (ok)", "@@target|www.example.edu.tr|additional", "@@verify|no answer: connect refused",
		"@@target|203.0.113.10|ip")
	lines = append(lines, strings.Split(strings.TrimSpace(cert), "\n")...)
	lines = append(lines, "@@verify|21 (unable to verify the first certificate)")
	ts := parseCertProbe(lines, time.Now())
	if len(ts) != 3 {
		t.Fatalf("%+v", ts)
	}
	a := ts[0]
	if !a.OK || !a.NameOK || !a.ChainOK || a.Leaf == nil || a.Leaf.DaysLeft > 5 || a.Leaf.DaysLeft < 4 || len(a.Chain) != 1 {
		t.Fatalf("%+v", a)
	}
	if ts[1].OK || ts[1].Leaf != nil || !strings.Contains(ts[1].Error, "connect refused") {
		t.Fatalf("%+v", ts[1])
	}
	if ts[2].OK || ts[2].ChainOK || ts[2].NameOK {
		t.Fatalf("%+v", ts[2])
	}
}

func TestCertStatusProbesServedCertificates(t *testing.T) {
	ce := configEnv(t)
	p := newPKI(t)
	cert, _ := p.issue(t, leafOpts{names: []string{"arastirma.example.edu.tr"}, notAfer: time.Now().Add(10 * 24 * time.Hour)})
	st := settingsJSON(t, nil)
	b, _ := json.Marshal(InstalledSettings{Schema: SettingsSchema, Version: 1, Settings: st})
	if err := os.WriteFile(filepath.Join(ce.home, "config", "settings.json"), b, 0o644); err != nil {
		t.Fatal(err)
	}
	ce.tenv.d.run = func(_ context.Context, step string, spec docker.CreateSpec) ([]string, int) {
		if step != "certprobe" {
			return nil, 99
		}
		out := []string{"@@target|arastirma.example.edu.tr|domain"}
		out = append(out, strings.Split(strings.TrimSpace(cert), "\n")...)
		return append(out, "@@verify|0 (ok)"), 0
	}
	res, err := ce.svc.CertStatusNow(context.Background())
	if err != nil {
		t.Fatal(err)
	}
	if len(res.Targets) != 1 || !res.ACME.Stuck || !strings.Contains(res.ACME.Detail, "overdue") {
		t.Fatalf("%+v", res)
	}
}
