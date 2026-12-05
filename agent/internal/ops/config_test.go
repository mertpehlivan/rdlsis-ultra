package ops

import (
	"bytes"
	"context"
	"crypto/ecdsa"
	"crypto/elliptic"
	"crypto/rand"
	"crypto/x509"
	"crypto/x509/pkix"
	"encoding/json"
	"encoding/pem"
	"math/big"
	"os"
	"path/filepath"
	"slices"
	"strings"
	"sync"
	"testing"
	"time"

	"rdlultra.net/agent/internal/docker"
	"rdlultra.net/agent/internal/jobs"
)

// The release's templates live in infra/ with the same layout as /usr/share/rdlultra/templates.
func templatesDir(t *testing.T) string {
	t.Helper()
	d, err := filepath.Abs(filepath.Join("..", "..", "..", "infra"))
	if err != nil {
		t.Fatal(err)
	}
	return d
}

func testCA(t *testing.T) string {
	t.Helper()
	k, _ := ecdsa.GenerateKey(elliptic.P256(), rand.Reader)
	tpl := &x509.Certificate{SerialNumber: big.NewInt(1), Subject: pkix.Name{CommonName: "Uni ACME Root"}, NotBefore: time.Now(),
		NotAfter: time.Now().Add(time.Hour), IsCA: true, BasicConstraintsValid: true}
	der, err := x509.CreateCertificate(rand.Reader, tpl, tpl, &k.PublicKey, k)
	if err != nil {
		t.Fatal(err)
	}
	return string(pem.EncodeToMemory(&pem.Block{Type: "CERTIFICATE", Bytes: der}))
}

func settingsJSON(t *testing.T, mut func(m map[string]any)) Settings {
	t.Helper()
	m := map[string]any{
		"site":   map[string]any{"domain": "arastirma.example.edu.tr", "additionalDomains": []string{}, "ipAccess": false},
		"tls":    map[string]any{"mode": "acme", "acmeEmail": "bilgiislem@example.edu.tr", "acmeCa": "letsencrypt"},
		"proxy":  map[string]any{"httpProxy": "", "noProxy": ""},
		"backup": map[string]any{"time": "02:30", "retentionDays": 35},
	}
	if mut != nil {
		mut(m)
	}
	b, _ := json.Marshal(m)
	st, err := ParseSettings(b)
	if err != nil {
		t.Fatal(err)
	}
	return st
}

func sub(m map[string]any, k string) map[string]any { return m[k].(map[string]any) }

func TestSettingsValidation(t *testing.T) {
	ca := testCA(t)
	cases := []struct {
		name   string
		mut    func(m map[string]any)
		ip     string
		fields []string // field:code expected (exactly)
	}{
		{"valid acme", nil, "203.0.113.10", nil},
		{"valid no domain", func(m map[string]any) { sub(m, "site")["domain"] = ""; sub(m, "tls")["mode"] = "internal" }, "203.0.113.10", nil},
		{"no domain needs internal", func(m map[string]any) { sub(m, "site")["domain"] = "" }, "203.0.113.10", []string{"tls.mode:not_allowed"}},
		{"no domain no ip", func(m map[string]any) { sub(m, "site")["domain"] = ""; sub(m, "tls")["mode"] = "internal" }, "", []string{"site.domain:required"}},
		{"bad domain", func(m map[string]any) { sub(m, "site")["domain"] = "Bad_Name" }, "1.2.3.4", []string{"site.domain:invalid"}},
		{"ip as domain", func(m map[string]any) { sub(m, "site")["domain"] = "203.0.113.10" }, "1.2.3.4", []string{"site.domain:invalid"}},
		{"single label", func(m map[string]any) { sub(m, "site")["domain"] = "localhost" }, "1.2.3.4", []string{"site.domain:invalid"}},
		{"duplicate additional", func(m map[string]any) {
			sub(m, "site")["additionalDomains"] = []string{"www.arastirma.example.edu.tr", "arastirma.example.edu.tr"}
		}, "1.2.3.4", []string{"site.additionalDomains[1]:duplicate"}},
		{"too many additional", func(m map[string]any) {
			var a []string
			for i := 0; i < 11; i++ {
				a = append(a, "w"+string(rune('a'+i))+".example.edu.tr")
			}
			sub(m, "site")["additionalDomains"] = a
		}, "1.2.3.4", []string{"site.additionalDomains:too_many"}},
		{"unknown mode", func(m map[string]any) { sub(m, "tls")["mode"] = "bogus" }, "1.2.3.4", []string{"tls.mode:invalid"}},
		{"custom needs a fingerprint", func(m map[string]any) { sub(m, "tls")["mode"] = "custom" }, "1.2.3.4", []string{"tls.customCertSha256:required"}},
		{"custom fingerprint is hex", func(m map[string]any) {
			sub(m, "tls")["mode"] = "custom"
			sub(m, "tls")["customCertSha256"] = "xyz"
		}, "1.2.3.4", []string{"tls.customCertSha256:invalid"}},
		{"custom ok", func(m map[string]any) {
			sub(m, "tls")["mode"] = "custom"
			sub(m, "tls")["customCertSha256"] = strings.Repeat("ab", 32)
		}, "1.2.3.4", nil},
		{"custom root invalid", func(m map[string]any) {
			sub(m, "tls")["mode"] = "custom"
			sub(m, "tls")["customCertSha256"] = strings.Repeat("ab", 32)
			sub(m, "tls")["customCaRoot"] = "not a pem"
		}, "1.2.3.4", []string{"tls.customCaRoot:invalid"}},
		{"fingerprint only with custom", func(m map[string]any) { sub(m, "tls")["customCertSha256"] = strings.Repeat("ab", 32) }, "1.2.3.4", []string{"tls.customCertSha256:not_allowed"}},
		{"acme needs email", func(m map[string]any) { sub(m, "tls")["acmeEmail"] = "" }, "1.2.3.4", []string{"tls.acmeEmail:required"}},
		{"bad email", func(m map[string]any) { sub(m, "tls")["acmeEmail"] = "x y@z" }, "1.2.3.4", []string{"tls.acmeEmail:invalid"}},
		{"custom ca needs directory", func(m map[string]any) { sub(m, "tls")["acmeCa"] = "custom" }, "1.2.3.4", []string{"tls.acmeDirectory:required"}},
		{"custom ca http directory", func(m map[string]any) {
			sub(m, "tls")["acmeCa"] = "custom"
			sub(m, "tls")["acmeDirectory"] = "http://acme.uni.edu.tr/dir"
		}, "1.2.3.4", []string{"tls.acmeDirectory:invalid"}},
		{"custom ca ok", func(m map[string]any) {
			sub(m, "tls")["acmeCa"] = "custom"
			sub(m, "tls")["acmeDirectory"] = "https://acme.uni.edu.tr/directory"
			sub(m, "tls")["acmeCaRoot"] = ca
		}, "1.2.3.4", nil},
		{"custom root not pem", func(m map[string]any) {
			sub(m, "tls")["acmeCa"] = "custom"
			sub(m, "tls")["acmeDirectory"] = "https://acme.uni.edu.tr/directory"
			sub(m, "tls")["acmeCaRoot"] = "-----BEGIN PRIVATE KEY-----\nAAAA\n-----END PRIVATE KEY-----\n"
		}, "1.2.3.4", []string{"tls.acmeCaRoot:invalid"}},
		{"root only with custom", func(m map[string]any) { sub(m, "tls")["acmeCaRoot"] = ca }, "1.2.3.4", []string{"tls.acmeCaRoot:not_allowed"}},
		{"external needs proxies", func(m map[string]any) { sub(m, "tls")["mode"] = "external" }, "1.2.3.4", []string{"tls.trustedProxies:required"}},
		{"external bad proxy", func(m map[string]any) {
			sub(m, "tls")["mode"] = "external"
			sub(m, "tls")["trustedProxies"] = []string{"10.0.0.0/8", "not-an-ip"}
		}, "1.2.3.4", []string{"tls.trustedProxies[1]:invalid"}},
		{"proxies only external", func(m map[string]any) { sub(m, "tls")["trustedProxies"] = []string{"10.0.0.1"} }, "1.2.3.4", []string{"tls.trustedProxies:not_allowed"}},
		{"proxy with credentials", func(m map[string]any) { sub(m, "proxy")["httpProxy"] = "http://u:p@proxy:3128" }, "1.2.3.4", []string{"proxy.httpProxy:invalid"}},
		{"proxy ok", func(m map[string]any) {
			sub(m, "proxy")["httpProxy"] = "http://proxy.uni.edu.tr:3128"
			sub(m, "proxy")["noProxy"] = "localhost,10.0.0.0/8,.uni.edu.tr"
		}, "1.2.3.4", nil},
		{"backup time", func(m map[string]any) { sub(m, "backup")["time"] = "25:00" }, "1.2.3.4", []string{"backup.time:invalid"}},
		{"retention", func(m map[string]any) { sub(m, "backup")["retentionDays"] = 4000 }, "1.2.3.4", []string{"backup.retentionDays:out_of_range"}},
		{"resources", func(m map[string]any) {
			m["resources"] = map[string]any{"postgres": map[string]any{"memory": "32m", "cpus": 2}, "api": map[string]any{"memory": "2x", "cpus": 100}}
		}, "1.2.3.4", []string{"resources.postgres.memory:out_of_range", "resources.api.memory:invalid", "resources.api.cpus:out_of_range"}},
		{"unknown service", func(m map[string]any) {
			m["resources"] = map[string]any{"mysql": map[string]any{"memory": "1g", "cpus": 1}}
		}, "1.2.3.4", []string{"resources.mysql:not_allowed"}},
	}
	for _, c := range cases {
		t.Run(c.name, func(t *testing.T) {
			st := settingsJSON(t, c.mut)
			var got []string
			for _, p := range st.Validate(c.ip) {
				got = append(got, p.Field+":"+p.Code)
			}
			slices.Sort(got)
			want := slices.Clone(c.fields)
			slices.Sort(want)
			if !slices.Equal(got, want) {
				t.Fatalf("problems %v, want %v", got, want)
			}
		})
	}
	// unknown fields are rejected outright
	if _, err := ParseSettings([]byte(`{"site":{"domain":"a.b","evil":true}}`)); err == nil {
		t.Fatal("unknown field accepted")
	}
	// defaults are filled
	st := settingsJSON(t, nil)
	if st.Resources["postgres"].Memory != "4g" || st.Resources["valkey"].Memory != "768m" || st.Resources["caddy"].CPUs != 1 {
		t.Fatalf("resource defaults %v", st.Resources)
	}
}

// renderModes: one document per TLS mode (and option) — also used for the manual `caddy validate` run.
func renderModes(t *testing.T) map[string]Settings {
	ca := testCA(t)
	return map[string]Settings{
		"acme-letsencrypt": settingsJSON(t, func(m map[string]any) {
			sub(m, "site")["additionalDomains"] = []string{"www.arastirma.example.edu.tr", "rdl.example.edu.tr"}
		}),
		"acme-staging": settingsJSON(t, func(m map[string]any) { sub(m, "tls")["acmeCa"] = "letsencrypt-staging" }),
		"acme-custom": settingsJSON(t, func(m map[string]any) {
			sub(m, "tls")["acmeCa"] = "custom"
			sub(m, "tls")["acmeDirectory"] = "https://acme.uni.edu.tr/acme/directory"
			sub(m, "tls")["acmeCaRoot"] = ca
		}),
		"internal-ipaccess": settingsJSON(t, func(m map[string]any) { sub(m, "tls")["mode"] = "internal"; sub(m, "site")["ipAccess"] = true }),
		"no-domain":         settingsJSON(t, func(m map[string]any) { sub(m, "site")["domain"] = ""; sub(m, "tls")["mode"] = "internal" }),
		"external": settingsJSON(t, func(m map[string]any) {
			sub(m, "tls")["mode"] = "external"
			sub(m, "tls")["acmeEmail"] = ""
			sub(m, "tls")["trustedProxies"] = []string{"10.20.0.0/16", "192.0.2.7"}
			sub(m, "site")["additionalDomains"] = []string{"www.arastirma.example.edu.tr"}
		}),
	}
}

func TestRenderTLSModes(t *testing.T) {
	tmpl := templatesDir(t)
	out := os.Getenv("ULTRA_RENDER_OUT") // manual check: caddy validate of every rendered file
	for name, st := range renderModes(t) {
		if ps := st.Validate("203.0.113.10"); len(ps) > 0 {
			t.Fatalf("%s: %v", name, ps)
		}
		r, err := renderTemplates(tmpl, st, 3, "203.0.113.10")
		if err != nil {
			t.Fatalf("%s: %v", name, err)
		}
		cf := string(r.Caddyfile)
		has := func(s ...string) {
			t.Helper()
			for _, x := range s {
				if !strings.Contains(cf, x) {
					t.Fatalf("%s: Caddyfile lacks %q:\n%s", name, x, cf)
				}
			}
		}
		hasNot := func(s ...string) {
			t.Helper()
			for _, x := range s {
				if strings.Contains(cf, x) {
					t.Fatalf("%s: Caddyfile must not contain %q:\n%s", name, x, cf)
				}
			}
		}
		// behaviour kept in every mode: maintenance, routes, headers, proxy header hygiene
		has("admin off", "@maintenance_api", "@maintenance_page", "handle /oai", "rewrite * /api/v1/public/oai", "reverse_proxy api:8080",
			"handle /actuator/*", "reverse_proxy web:3000", "Strict-Transport-Security", "header_up -Forwarded", "header_up X-Forwarded-Host {host}",
			"import site")
		hasNot("{$", "<no value>")
		switch name {
		case "acme-letsencrypt":
			has("default_sni arastirma.example.edu.tr", "\narastirma.example.edu.tr {\n\ttls bilgiislem@example.edu.tr\n\timport site",
				"www.arastirma.example.edu.tr, rdl.example.edu.tr {", "redir https://arastirma.example.edu.tr{uri} permanent",
				"header_up X-Forwarded-For {remote_host}")
			hasNot("https://203.0.113.10", "trusted_proxies", " ca ")
		case "acme-staging":
			has("ca https://acme-staging-v02.api.letsencrypt.org/directory")
			hasNot("ca_root")
		case "acme-custom":
			has("ca https://acme.uni.edu.tr/acme/directory", "ca_root /etc/caddy/acme-ca-root.pem")
			if r.CaRoot == nil || !strings.Contains(string(r.CaRoot), "BEGIN CERTIFICATE") {
				t.Fatal("custom CA root not rendered")
			}
		case "internal-ipaccess":
			has("default_sni 203.0.113.10", "arastirma.example.edu.tr {\n\ttls internal", "https://203.0.113.10 {\n\ttls internal\n\timport site")
		case "no-domain":
			has("default_sni 203.0.113.10", "https://203.0.113.10 {")
			hasNot("arastirma.example.edu.tr")
		case "external":
			has("trusted_proxies static 10.20.0.0/16 192.0.2.7", "client_ip_headers X-Forwarded-For", "http://arastirma.example.edu.tr {",
				"http://www.arastirma.example.edu.tr {", "header_up X-Forwarded-For {client_ip}", "header_up X-Forwarded-Proto https")
			hasNot("tls ", "{remote_host}")
		}
		if name != "acme-custom" && r.CaRoot != nil {
			t.Fatalf("%s: CA root rendered", name)
		}
		env := r.EnvValues
		if env["SERVER_IP"] != "203.0.113.10" || env["PG_MEM_LIMIT"] != "4g" || env["VALKEY_CPUS"] != "1" || env["BACKUP_AT"] != "02:30" ||
			env["BACKUP_RETENTION_DAYS"] != "35" {
			t.Fatalf("%s: env %v", name, env)
		}
		switch name {
		case "no-domain":
			if env["PUBLIC_BASE_URL"] != "https://203.0.113.10" || env["SITE_ADDRESS"] != "https://203.0.113.10" || env["TLS_ARG"] != "internal" || env["DOMAIN"] != "" {
				t.Fatalf("no-domain env %v", env)
			}
		case "acme-letsencrypt":
			if env["PUBLIC_BASE_URL"] != "https://arastirma.example.edu.tr" || env["TLS_ARG"] != "bilgiislem@example.edu.tr" || env["DEFAULT_SNI"] != "arastirma.example.edu.tr" {
				t.Fatalf("acme env %v", env)
			}
		}
		if out != "" {
			d := filepath.Join(out, name)
			os.MkdirAll(d, 0o755)
			os.WriteFile(filepath.Join(d, "Caddyfile"), r.Caddyfile, 0o644)
			if r.CaRoot != nil {
				os.WriteFile(filepath.Join(d, "acme-ca-root.pem"), r.CaRoot, 0o644)
			}
		}
	}
}

func TestUnifiedDiff(t *testing.T) {
	a := "1\n2\n3\n4\n5\n6\n7\n8\n9\n10\n"
	b := "1\n2\n3\n4\nfive\n6\n7\n8\n9\n10\n11\n"
	got := unifiedDiff("x", a, b)
	want := "--- a/x\n+++ b/x\n@@ -2,9 +2,10 @@\n 2\n 3\n 4\n-5\n+five\n 6\n 7\n 8\n 9\n 10\n+11\n"
	if got != want {
		t.Fatalf("diff\n%s\nwant\n%s", got, want)
	}
	if unifiedDiff("x", a, a) != "" {
		t.Fatal("equal texts must give no diff")
	}
	if got := unifiedDiff("x", "", "new\n"); got != "--- a/x\n+++ b/x\n@@ -0,0 +1 @@\n+new\n" {
		t.Fatalf("create diff %q", got)
	}
	// two distant changes → two hunks
	long := strings.Repeat("l\n", 30)
	if n := strings.Count(unifiedDiff("x", "a\n"+long+"z\n", "A\n"+long+"Z\n"), "@@ -"); n != 2 {
		t.Fatalf("%d hunks", n)
	}
}

// configEnv: an installed 0.3.0 with ultra.env (image pins + pre-O3 settings keys), compose files and labels.
type cfgEnv struct {
	*tenv
	mu       sync.Mutex
	calls    []string
	fail     map[string][]string // step → output lines (exit 1) on its next run
	probeOut func(spec docker.CreateSpec) []string
}

const installedEnv = "# RDL Ultra 0.3.0\nULTRA_VERSION=0.3.0\nULTRA_PROJECT=rdlultra\nAPI_IMAGE=ghcr.io/rdlultra/api@sha256:aa\nCADDY_IMAGE=caddy:2-alpine\n" +
	"BACKUP_IMAGE=backup:test\nDOMAIN=\nACME_EMAIL=\nSERVER_IP=203.0.113.10\nSITE_ADDRESS=https://203.0.113.10\nTLS_ARG=internal\n" +
	"DEFAULT_SNI=203.0.113.10\nPUBLIC_BASE_URL=https://203.0.113.10\nBACKUP_AT=02:30\n"

func configEnv(t *testing.T) *cfgEnv {
	t.Helper()
	te := newTenv(t)
	cfg := te.svc.Cfg
	cfg.TemplatesDir = templatesDir(t)
	cfg.ConfigSiteTimeout = 10 * time.Second
	cfg.FrontendNetwork, cfg.ProxyNetwork, cfg.DockerHost = "rdlultra_frontend", "rdlultra_dockerproxy", "tcp://docker-socket-proxy:2375"
	conf := filepath.Join(te.home, "config")
	os.WriteFile(filepath.Join(conf, "ultra.env"), []byte(installedEnv), 0o640)
	os.WriteFile(filepath.Join(conf, "compose.yaml"), []byte("services: {}\n"), 0o644)
	os.WriteFile(filepath.Join(conf, "caddy", "Caddyfile"), []byte("# legacy Caddyfile\n{$SITE_ADDRESS} {\n}\n"), 0o644)
	for _, c := range te.d.containers {
		c.labels[composeLabelFiles] = filepath.Join(conf, "compose.yaml")
		c.labels[composeLabelEnv] = filepath.Join(conf, "ultra.env")
	}
	ce := &cfgEnv{tenv: te, fail: map[string][]string{}}
	te.d.run = func(ctx context.Context, step string, spec docker.CreateSpec) ([]string, int) {
		ce.mu.Lock()
		ce.calls = append(ce.calls, step)
		out, failing := ce.fail[step]
		delete(ce.fail, step)
		po := ce.probeOut
		ce.mu.Unlock()
		if failing {
			return out, 1
		}
		switch step {
		case "caddycheck", "composecheck", "probe", "recreate", "rollbackrecreate", "resumerecreate":
			return nil, 0
		case "siteprobe", "rollbackprobe", "resumeprobe":
			if po != nil {
				return po(spec), 0
			}
			var lines []string
			for _, e := range spec.Env {
				if v, ok := strings.CutPrefix(e, "TARGETS="); ok {
					for _, l := range strings.Split(v, "\n") {
						lines = append(lines, "ok|"+strings.SplitN(l, "|", 2)[0]+"|HTTP 200")
					}
				}
			}
			return lines, 0
		}
		return []string{"unexpected step " + step}, 99
	}
	return ce
}

func (ce *cfgEnv) called(step string) bool {
	ce.mu.Lock()
	defer ce.mu.Unlock()
	return slices.Contains(ce.calls, step)
}

func (ce *cfgEnv) snapshotFiles(t *testing.T) map[string][]byte {
	t.Helper()
	out := map[string][]byte{}
	for _, rel := range configOutputs {
		b, err := readOutput(filepath.Join(ce.home, "config"), rel)
		if err != nil {
			t.Fatal(err)
		}
		out[rel] = b
	}
	return out
}

func (ce *cfgEnv) render(t *testing.T, version int, st Settings) *RenderResult {
	t.Helper()
	b, _ := json.Marshal(map[string]any{"settingsVersion": version, "settings": st})
	res, err := ce.svc.RenderConfig(context.Background(), b)
	if err != nil {
		t.Fatal(err)
	}
	return res
}

func TestConfigCurrentDerivedAndRender(t *testing.T) {
	ce := configEnv(t)
	cur, err := ce.svc.ConfigCurrent()
	if err != nil {
		t.Fatal(err)
	}
	if cur.Source != "derived" || cur.SettingsVersion != 0 || cur.Settings.TLS.Mode != "internal" || cur.Settings.Site.Domain != "" ||
		cur.Host["serverIp"] != "203.0.113.10" || len(cur.BaseSha256) != 64 || cur.AppliedAt != nil {
		t.Fatalf("current %+v", cur)
	}
	before := ce.snapshotFiles(t)
	res := ce.render(t, 1, settingsJSON(t, nil))
	if !res.Valid || res.BaseSha256 != cur.BaseSha256 || len(res.Problems) != 0 || len(res.Checks) != 3 {
		t.Fatalf("render %+v", res)
	}
	byPath := map[string]FileChange{}
	for _, f := range res.Files {
		byPath[f.Path] = f
	}
	if byPath["caddy/Caddyfile"].Action != "update" || !strings.Contains(byPath["caddy/Caddyfile"].Diff, "+arastirma.example.edu.tr {") ||
		byPath["ultra.env"].Action != "update" || !strings.Contains(byPath["ultra.env"].Diff, "+DOMAIN=arastirma.example.edu.tr") ||
		strings.Contains(byPath["ultra.env"].Diff, "API_IMAGE") || strings.Contains(byPath["ultra.env"].Diff, "ULTRA_VERSION") {
		t.Fatalf("files %+v", res.Files)
	}
	if _, listed := byPath["caddy/acme-ca-root.pem"]; listed {
		t.Fatal("absent CA root listed")
	}
	if !slices.Contains(res.Services, "caddy") || slices.Contains(res.Services, "api") {
		t.Fatalf("services %v", res.Services)
	}
	// validation containers: caddy image without network, compose helper without network, rendered files mounted read-only
	cs := ce.d.createdFor("caddycheck")
	if cs == nil || cs.Image != "caddy:2-alpine" || cs.NetworkMode != "none" || !cs.Mounts[0].ReadOnly || cs.Mounts[0].Target != "/etc/caddy" {
		t.Fatalf("caddy check spec %+v", cs)
	}
	// `tls internal` provisions the local CA during validate: Caddy's data directory must be writable (O3 lab finding)
	if cs.Tmpfs["/data"] == "" || cs.Tmpfs["/config"] == "" {
		t.Fatalf("caddy check without a writable /data and /config: %+v", cs.Tmpfs)
	}
	cc := ce.d.createdFor("composecheck")
	if cc == nil || cc.Image != "backup:test" || cc.NetworkMode != "none" || !strings.Contains(strings.Join(cc.Env, " "), "ENV_FILE="+filepath.Join(ce.home, "agent", "state", "config")) {
		t.Fatalf("compose check spec %+v", cc)
	}
	// nothing written, scratch files gone
	after := ce.snapshotFiles(t)
	for k := range before {
		if !bytes.Equal(before[k], after[k]) {
			t.Fatalf("render wrote %s", k)
		}
	}
	if ents, _ := os.ReadDir(filepath.Join(ce.home, "agent", "state", "config")); len(ents) != 0 {
		t.Fatalf("scratch files left: %v", ents)
	}

	// schema problems: no files, no containers
	n := len(ce.d.created)
	bad := settingsJSON(t, func(m map[string]any) { sub(m, "tls")["acmeEmail"] = "" })
	res = ce.render(t, 1, bad)
	if res.Valid || len(res.Problems) != 1 || res.Problems[0].Field != "tls.acmeEmail" || len(res.Files) != 0 || len(ce.d.created) != n {
		t.Fatalf("invalid render %+v", res)
	}
	// caddy rejects the file → caddy_invalid with the (redacted) output
	ce.fail["caddycheck"] = []string{"Error: adapting config using caddyfile: unrecognized directive: tlz"}
	res = ce.render(t, 1, settingsJSON(t, nil))
	if res.Valid || len(res.Problems) != 1 || res.Problems[0].Code != "caddy_invalid" || !strings.Contains(res.Problems[0].Detail, "unrecognized directive") {
		t.Fatalf("caddy invalid %+v", res)
	}
	// Docker down → docker_unavailable, not valid
	ce.d.down = true
	res = ce.render(t, 1, settingsJSON(t, nil))
	ce.d.down = false
	if res.Valid || res.Checks[1].Detail != "docker_unavailable" || res.Checks[2].Detail != "docker_unavailable" {
		t.Fatalf("docker down %+v", res.Checks)
	}
	// strict request shape
	if _, err := ce.svc.RenderConfig(context.Background(), []byte(`{"settingsVersion":-1,"settings":{}}`)); err == nil {
		t.Fatal("negative version accepted")
	}
	if _, err := ce.svc.RenderConfig(context.Background(), []byte(`{"settingsVersion":1,"settings":{"site":{"x":1}}}`)); err == nil {
		t.Fatal("unknown field accepted")
	}
}

func (ce *cfgEnv) apply(t *testing.T, version int, st Settings, expect string) *jobs.Job {
	t.Helper()
	b, _ := json.Marshal(map[string]any{"settingsVersion": version, "settings": st, "expectSha256": expect})
	return ce.run(t, "config.apply", string(b))
}

func TestConfigApplySuccess(t *testing.T) {
	ce := configEnv(t)
	cur, _ := ce.svc.ConfigCurrent()
	st := settingsJSON(t, func(m map[string]any) {
		sub(m, "site")["additionalDomains"] = []string{"www.arastirma.example.edu.tr"}
		m["resources"] = map[string]any{"api": map[string]any{"memory": "3g", "cpus": 2}}
	})
	j := ce.apply(t, 2, st, cur.BaseSha256)
	if j.State != jobs.Succeeded {
		t.Fatalf("%s %+v\n%s", j.State, j.Error, logsOf(t, ce.tenv, j.ID))
	}
	var names []string
	for _, s := range j.Steps {
		names = append(names, s.Name+":"+string(s.Status))
	}
	if strings.Join(names, " ") != "render:SUCCEEDED validate:SUCCEEDED write:SUCCEEDED recreate:SUCCEEDED health:SUCCEEDED" {
		t.Fatalf("steps %v", names)
	}
	var res configApplyResult
	json.Unmarshal(j.Result, &res)
	if res.SettingsVersion != 2 || res.RolledBack || !slices.Equal(res.Services, []string{"api", "caddy"}) || len(res.Probes) != 2 ||
		!slices.Contains(res.Files, "caddy/Caddyfile") || !slices.Contains(res.Files, "ultra.env") {
		t.Fatalf("result %+v", res)
	}
	if res.Probes[0].URL != "https://arastirma.example.edu.tr/api/v1/setup/status" || !res.Probes[0].OK || res.Probes[1].URL != "https://www.arastirma.example.edu.tr/" {
		t.Fatalf("probes %+v", res.Probes)
	}
	cf, _ := os.ReadFile(filepath.Join(ce.home, "config", "caddy", "Caddyfile"))
	env := readEnv(filepath.Join(ce.home, "config", "ultra.env"))
	if !strings.Contains(string(cf), "arastirma.example.edu.tr {") || env["DOMAIN"] != "arastirma.example.edu.tr" || env["API_MEM_LIMIT"] != "3g" ||
		env["API_IMAGE"] != "ghcr.io/rdlultra/api@sha256:aa" || env["ULTRA_VERSION"] != "0.3.0" {
		t.Fatalf("files not written: %v\n%s", env, cf)
	}
	raw, _ := os.ReadFile(filepath.Join(ce.home, "config", "ultra.env"))
	if !strings.HasPrefix(string(raw), "# RDL Ultra 0.3.0\nULTRA_VERSION=0.3.0\nULTRA_PROJECT=rdlultra\n") {
		t.Fatalf("other ultra.env lines not kept:\n%s", raw)
	}
	if fi, _ := os.Stat(filepath.Join(ce.home, "config", "ultra.env")); fi.Mode().Perm() != 0o640 {
		t.Fatalf("ultra.env mode %v", fi.Mode())
	}
	// recreate: compose helper through the proxy network with --force-recreate of exactly the affected services
	rc := ce.d.createdFor("recreate")
	if rc == nil || rc.NetworkMode != "rdlultra_dockerproxy" || !slices.Equal(rc.Cmd, []string{"--force-recreate", "api", "caddy"}) || !rc.Mounts[0].ReadOnly {
		t.Fatalf("recreate spec %+v", rc)
	}
	// site probe on the frontend network, resolving the site to Caddy, system roots for Let's Encrypt
	sp := ce.d.createdFor("siteprobe")
	if sp == nil || sp.NetworkMode != "rdlultra_frontend" || !slices.Contains(sp.Env, "TIMEOUT=10") ||
		!strings.Contains(strings.Join(sp.Env, "\n"), "https://arastirma.example.edu.tr/api/v1/setup/status|arastirma.example.edu.tr:443:caddy:443|200|system") {
		t.Fatalf("site probe spec %+v", sp)
	}
	cur2, _ := ce.svc.ConfigCurrent()
	if cur2.Source != "applied" || cur2.SettingsVersion != 2 || cur2.JobID == nil || *cur2.JobID != j.ID || cur2.AppliedAt == nil ||
		cur2.Settings.Site.Domain != "arastirma.example.edu.tr" || cur2.BaseSha256 == cur.BaseSha256 {
		t.Fatalf("current after apply %+v", cur2)
	}
	// the agent now reads the domain and the retention from ultra.env
	if ce.svc.Domain() != "arastirma.example.edu.tr" || ce.svc.RetentionDays() != "35" {
		t.Fatal("domain/retention not read from ultra.env")
	}

	// same document again: nothing to recreate → recreate SKIPPED, the hash of the files is unchanged except settings.json
	j = ce.apply(t, 3, st, cur2.BaseSha256)
	if j.State != jobs.Succeeded || j.Steps[3].Name != "recreate" || j.Steps[3].Status != jobs.StepSkipped {
		t.Fatalf("re-apply %s %+v %+v", j.State, j.Error, j.Steps)
	}

	// stale preview → config_conflict, nothing changed
	before := ce.snapshotFiles(t)
	j = ce.apply(t, 4, settingsJSON(t, nil), cur.BaseSha256)
	if j.State != jobs.Failed || j.Error.Code != "config_conflict" {
		t.Fatalf("conflict %s %+v", j.State, j.Error)
	}
	for k, v := range ce.snapshotFiles(t) {
		if !bytes.Equal(before[k], v) {
			t.Fatalf("conflict changed %s", k)
		}
	}
	// a document the agent rejects → config_invalid before anything is written
	cur3, _ := ce.svc.ConfigCurrent()
	j = ce.apply(t, 4, settingsJSON(t, func(m map[string]any) { sub(m, "tls")["acmeEmail"] = "" }), cur3.BaseSha256)
	if j.State != jobs.Failed || j.Error.Code != "config_invalid" || !strings.Contains(j.Error.Detail, "tls.acmeEmail") {
		t.Fatalf("invalid %s %+v", j.State, j.Error)
	}
	ce.fail["composecheck"] = []string{"service \"caddy\" refers to undefined network"}
	j = ce.apply(t, 4, settingsJSON(t, nil), cur3.BaseSha256)
	if j.State != jobs.Failed || j.Error.Code != "config_invalid" || !strings.Contains(j.Error.Detail, "undefined network") {
		t.Fatalf("compose invalid %s %+v", j.State, j.Error)
	}
	// parameter shape
	if _, _, err := ce.eng.Submit(jobs.SubmitRequest{Type: "config.apply", Params: json.RawMessage(`{"settingsVersion":0,"settings":{},"expectSha256":"x"}`),
		RequestedBy: "user:1", Reason: "test run"}); err == nil {
		t.Fatal("bad params accepted")
	}
}

func TestConfigApplyHealthGateRollsBack(t *testing.T) {
	ce := configEnv(t)
	// an applied version 4 with a CA root of a custom ACME CA is installed
	st4 := settingsJSON(t, func(m map[string]any) {
		sub(m, "tls")["acmeCa"] = "custom"
		sub(m, "tls")["acmeDirectory"] = "https://acme.uni.edu.tr/acme/directory"
		sub(m, "tls")["acmeCaRoot"] = testCA(t)
	})
	cur, _ := ce.svc.ConfigCurrent()
	if j := ce.apply(t, 4, st4, cur.BaseSha256); j.State != jobs.Succeeded {
		t.Fatalf("setup %s %+v", j.State, j.Error)
	}
	sp := ce.d.createdFor("siteprobe")
	if !strings.Contains(strings.Join(sp.Env, "\n"), "|cacert") || sp.Mounts[0].Target != "/c" || !sp.Mounts[0].ReadOnly {
		t.Fatalf("custom CA probe %+v", sp)
	}
	before := ce.snapshotFiles(t)
	if before["caddy/acme-ca-root.pem"] == nil {
		t.Fatal("CA root not written")
	}
	cur, _ = ce.svc.ConfigCurrent()
	// version 5: back to Let's Encrypt (the root is removed) — but the new site never answers
	ce.probeOut = func(spec docker.CreateSpec) []string {
		if strings.Contains(strings.Join(spec.Env, " "), "|system") {
			return []string{"fail|https://arastirma.example.edu.tr/api/v1/setup/status|curl: (35) TLS connect error"}
		}
		return []string{"ok|https://arastirma.example.edu.tr/api/v1/setup/status|HTTP 200"}
	}
	st5 := settingsJSON(t, func(m map[string]any) { sub(m, "site")["ipAccess"] = true })
	j := ce.apply(t, 5, st5, cur.BaseSha256)
	if j.State != jobs.RolledBack || j.Error.Code != "rolled_back" || !strings.HasPrefix(j.Error.Detail, "health_gate_failed: ") ||
		!strings.Contains(j.Error.Detail, "TLS connect error") {
		t.Fatalf("%s %+v\n%s", j.State, j.Error, logsOf(t, ce.tenv, j.ID))
	}
	var res configRolledBackResult
	json.Unmarshal(j.Result, &res)
	if !res.RolledBack || res.Cause != "health_gate_failed" || res.SettingsVersion != 5 || res.RestoredVersion != 4 {
		t.Fatalf("result %s", j.Result)
	}
	// every managed output byte for byte as before (the removed CA root is back)
	after := ce.snapshotFiles(t)
	for k := range before {
		if !bytes.Equal(before[k], after[k]) {
			t.Fatalf("%s not restored:\n%s\n---\n%s", k, before[k], after[k])
		}
	}
	if !ce.called("rollbackrecreate") || !ce.called("rollbackprobe") {
		t.Fatalf("rollback steps %v", ce.calls)
	}
	if rc := ce.d.createdFor("rollbackrecreate"); !slices.Equal(rc.Cmd, []string{"--force-recreate", "caddy"}) {
		t.Fatalf("rollback recreate %v", rc.Cmd)
	}
	last := j.Steps[len(j.Steps)-1]
	if last.Name != "rollback" || last.Status != jobs.StepSucceeded {
		t.Fatalf("steps %+v", j.Steps)
	}

	// recreate failure → ROLLED_BACK recreate_failed
	cur, _ = ce.svc.ConfigCurrent()
	ce.probeOut = nil
	ce.fail["recreate"] = []string{"stderr:Error response from daemon: port is already allocated"}
	j = ce.apply(t, 5, st5, cur.BaseSha256)
	if j.State != jobs.RolledBack || !strings.HasPrefix(j.Error.Detail, "recreate_failed: ") {
		t.Fatalf("recreate failure %s %+v", j.State, j.Error)
	}
	// the rollback fails too → FAILED rollback_failed naming the snapshot
	cur, _ = ce.svc.ConfigCurrent()
	ce.fail["recreate"] = []string{"boom"}
	ce.fail["rollbackrecreate"] = []string{"boom again"}
	j = ce.apply(t, 5, st5, cur.BaseSha256)
	if j.State != jobs.Failed || j.Error.Code != "rollback_failed" || !strings.Contains(j.Error.Detail, "agent/state/config/"+j.ID+"/before") {
		t.Fatalf("rollback failure %s %+v", j.State, j.Error)
	}
}

func TestConfigApplyResumeRollsBack(t *testing.T) {
	ce := configEnv(t)
	before := ce.snapshotFiles(t)
	cur, _ := ce.svc.ConfigCurrent()
	plan, ps, err := ce.svc.planFor(settingsJSON(t, nil), 1)
	if err != nil || len(ps) > 0 {
		t.Fatal(err, ps)
	}
	// the agent died after write: state persisted, files already replaced
	j := &jobs.Job{ID: "j-20261205T030000Z-00000009", Type: "config.apply"}
	st := &configState{SettingsVersion: 1, Snapshot: filepath.Join(ce.svc.configJobDir(j.ID), "before"), Services: plan.Services, Files: plan.Changed}
	st.Missing, st.RestoredVersion, _ = ce.svc.snapshotOutputs(st.Snapshot)
	st.Phase = "written"
	ce.svc.saveConfigState(j.ID, st)
	if err := ce.svc.writePlan(plan, j.ID, time.Now()); err != nil {
		t.Fatal(err)
	}
	if c2, _ := ce.svc.ConfigCurrent(); c2.BaseSha256 == cur.BaseSha256 {
		t.Fatal("files not changed by the simulated write")
	}
	out, err := ce.svc.resumeConfigApply(context.Background(), j, func(string, string) {})
	if err != nil || out == nil || out.State != jobs.RolledBack || out.Error.Code != "rolled_back" || !strings.HasPrefix(out.Error.Detail, "interrupted: ") {
		t.Fatalf("resume %v %+v", err, out)
	}
	if r := out.Result.(*configRolledBackResult); r.Cause != "interrupted" || r.RestoredVersion != 0 || r.SettingsVersion != 1 {
		t.Fatalf("result %+v", r)
	}
	for k, v := range ce.snapshotFiles(t) {
		if !bytes.Equal(before[k], v) {
			t.Fatalf("%s not restored", k)
		}
	}
	if _, err := os.Stat(filepath.Join(ce.home, "config", "settings.json")); !os.IsNotExist(err) {
		t.Fatal("settings.json written by the interrupted apply not removed")
	}
	if !ce.called("resumerecreate") {
		t.Fatalf("services not recreated: %v", ce.calls)
	}
	// nothing written yet → default outcome (FAILED / interrupted)
	j2 := &jobs.Job{ID: "j-20261205T030000Z-00000010", Type: "config.apply"}
	if out, err := ce.svc.resumeConfigApply(context.Background(), j2, func(string, string) {}); err != nil || out != nil {
		t.Fatalf("resume before write %v %+v", err, out)
	}
	// finished but not closed → SUCCEEDED with its result
	j3 := &jobs.Job{ID: "j-20261205T030000Z-00000011", Type: "config.apply"}
	ce.svc.saveConfigState(j3.ID, &configState{Phase: "done", Result: map[string]any{"settingsVersion": 1}})
	if out, err := ce.svc.resumeConfigApply(context.Background(), j3, func(string, string) {}); err != nil || out.State != jobs.Succeeded {
		t.Fatalf("resume done %v %+v", err, out)
	}
}

func TestBootstrapIdempotent(t *testing.T) {
	dir := t.TempDir()
	tmpl := templatesDir(t)
	// existing ultra.env from install.sh (image pins etc.) is merged, other lines kept
	os.WriteFile(filepath.Join(dir, "ultra.env"), []byte("ULTRA_VERSION=0.3.0\nAPI_IMAGE=ghcr.io/rdlultra/api@sha256:aa\n"), 0o640)
	now := time.Date(2026, 12, 4, 10, 0, 0, 0, time.UTC)
	res, err := Bootstrap(BootstrapOptions{Templates: tmpl, ConfigDir: dir, Domain: "arastirma.example.edu.tr", Email: "bilgiislem@example.edu.tr",
		ServerIP: "203.0.113.10", HTTPProxy: "http://proxy.uni.edu.tr:3128", Now: now})
	if err != nil {
		t.Fatal(err)
	}
	if res.Source != "bootstrap" || res.SettingsVersion != 0 || len(res.Written) != 3 || len(res.Warnings) != 0 {
		t.Fatalf("first run %+v", res)
	}
	env := readEnv(filepath.Join(dir, "ultra.env"))
	if env["ULTRA_VERSION"] != "0.3.0" || env["API_IMAGE"] == "" || env["DOMAIN"] != "arastirma.example.edu.tr" || env["HTTPS_PROXY"] != "http://proxy.uni.edu.tr:3128" ||
		env["SERVER_IP"] != "203.0.113.10" || env["PUBLIC_BASE_URL"] != "https://arastirma.example.edu.tr" || env["TLS_ARG"] != "bilgiislem@example.edu.tr" {
		t.Fatalf("env %v", env)
	}
	in, err := readInstalled(dir)
	if err != nil || in.Source != "bootstrap" || in.Version != 0 || in.Settings.TLS.Mode != "acme" || !in.AppliedAt.Equal(now) {
		t.Fatalf("settings.json %+v %v", in, err)
	}
	snap := map[string][]byte{}
	for _, rel := range configOutputs {
		snap[rel], _ = readOutput(dir, rel)
	}
	// second run with other flags: the stored settings win, nothing changes, a warning names the ignored flags
	res, err = Bootstrap(BootstrapOptions{Templates: tmpl, ConfigDir: dir, Domain: "other.example.org", Email: "x@example.org", ServerIP: "203.0.113.10"})
	if err != nil || len(res.Written) != 0 || len(res.Warnings) != 1 || !strings.Contains(res.Warnings[0], "--domain, --email ignored") {
		t.Fatalf("second run %+v %v", res, err)
	}
	for _, rel := range configOutputs {
		if b, _ := readOutput(dir, rel); !bytes.Equal(b, snap[rel]) {
			t.Fatalf("%s changed by the re-run", rel)
		}
	}
	// IP-only installation
	dir2 := t.TempDir()
	if res, err := Bootstrap(BootstrapOptions{Templates: tmpl, ConfigDir: dir2, ServerIP: "198.51.100.4"}); err != nil || res.Source != "bootstrap" {
		t.Fatalf("ip-only %+v %v", res, err)
	}
	cf, _ := os.ReadFile(filepath.Join(dir2, "caddy", "Caddyfile"))
	if !strings.Contains(string(cf), "https://198.51.100.4 {") || !strings.Contains(string(cf), "default_sni 198.51.100.4") {
		t.Fatalf("ip-only Caddyfile\n%s", cf)
	}
	if _, err := Bootstrap(BootstrapOptions{Templates: tmpl, ConfigDir: t.TempDir(), Domain: "a.example.org", ServerIP: "198.51.100.4"}); err == nil ||
		!strings.Contains(err.Error(), "tls.acmeEmail") {
		t.Fatalf("domain without e-mail: %v", err)
	}
	if _, err := Bootstrap(BootstrapOptions{Templates: tmpl, ConfigDir: t.TempDir(), ServerIP: "nope"}); err == nil {
		t.Fatal("bad server ip accepted")
	}
}

// TestUpdateRendersInstalledSettings: an update renders the new release's Caddyfile.tmpl with the installed
// settings — a domain set in the panel survives it — and its rollback restores the previous rendering.
func TestUpdateRendersInstalledSettings(t *testing.T) {
	u := updateEnv(t, false)
	conf := filepath.Join(u.home, "config")
	b, _ := os.ReadFile(filepath.Join(conf, "ultra.env"))
	os.WriteFile(filepath.Join(conf, "ultra.env"), append(b, []byte("SERVER_IP=203.0.113.10\n")...), 0o640)
	st := settingsJSON(t, func(m map[string]any) { sub(m, "site")["domain"] = "panel.example.edu.tr" })
	writeInstalled(conf, &InstalledSettings{Schema: SettingsSchema, Version: 7, Source: "applied", AppliedAt: time.Now(), JobID: "j-x", Settings: st})
	tmpl := templatesDir(t)
	inner := u.d.run
	u.d.run = func(ctx context.Context, step string, spec docker.CreateSpec) ([]string, int) {
		out, code := inner(ctx, step, spec)
		if step == "templates" { // the 1.3.0 agent image carries the O3 templates
			d := spec.Mounts[0].Source
			for _, rel := range []string{tmplCaddyfile, tmplSettings} {
				src, _ := os.ReadFile(filepath.Join(tmpl, filepath.FromSlash(rel)))
				os.MkdirAll(filepath.Dir(filepath.Join(d, filepath.FromSlash(rel))), 0o755)
				os.WriteFile(filepath.Join(d, filepath.FromSlash(rel)), src, 0o644)
			}
		}
		return out, code
	}
	j := u.run(t, "update.run", `{"version":"1.3.0"}`)
	if j.State != jobs.Succeeded {
		t.Fatalf("%s %+v\n%s", j.State, j.Error, logsOf(t, u.tenv, j.ID))
	}
	cf, _ := os.ReadFile(filepath.Join(conf, "caddy", "Caddyfile"))
	env := u.env()
	if !strings.Contains(string(cf), "panel.example.edu.tr {") || strings.Contains(string(cf), "# caddy 1.3.0") ||
		env["DOMAIN"] != "panel.example.edu.tr" || env["ULTRA_VERSION"] != "1.3.0" || env["PUBLIC_BASE_URL"] != "https://panel.example.edu.tr" {
		t.Fatalf("installed settings not rendered by the update:\n%s\n%v", cf, env)
	}
	if in, _ := readInstalled(conf); in == nil || in.Version != 7 {
		t.Fatal("settings.json changed by the update")
	}
	snap := filepath.Join(u.svc.updateDir(j.ID), "config-before")
	if old, _ := os.ReadFile(filepath.Join(snap, "caddy", "Caddyfile")); string(old) != "# caddy 1.2.0\n" {
		t.Fatalf("snapshot Caddyfile %q", old)
	}
	if !fileExists(filepath.Join(snap, "settings.json")) {
		t.Fatal("settings.json not in the update snapshot")
	}
}

func TestDeriveSettingsFromLegacyEnv(t *testing.T) {
	st := deriveSettings(map[string]string{"DOMAIN": "Arastirma.Example.edu.tr", "ACME_EMAIL": "a@b.edu.tr", "TLS_ARG": "a@b.edu.tr",
		"BACKUP_AT": "03:15", "BACKUP_RETENTION_DAYS": "14", "HTTP_PROXY": "http://p:3128", "PG_MEM_LIMIT": "8G", "API_CPUS": "4"})
	if st.Site.Domain != "arastirma.example.edu.tr" || st.TLS.Mode != "acme" || st.TLS.ACMECa != "letsencrypt" || st.Backup.Time != "03:15" ||
		st.Backup.RetentionDays != 14 || st.Proxy.HTTPProxy != "http://p:3128" || st.Resources["postgres"].Memory != "8g" || st.Resources["api"].CPUs != 4 {
		t.Fatalf("%+v", st)
	}
	st = deriveSettings(map[string]string{"DOMAIN": "a.example.org", "TLS_ARG": "internal"})
	if st.TLS.Mode != "internal" {
		t.Fatal("TLS_ARG=internal")
	}
	if serverIPOf(map[string]string{"SITE_ADDRESS": "https://198.51.100.4"}) != "198.51.100.4" || serverIPOf(map[string]string{"DEFAULT_SNI": "a.b"}) != "" {
		t.Fatal("serverIPOf")
	}
}
