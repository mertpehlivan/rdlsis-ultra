package ops

import (
	"bufio"
	"bytes"
	"context"
	"crypto/sha256"
	"encoding/hex"
	"encoding/json"
	"errors"
	"fmt"
	"os"
	"path/filepath"
	"regexp"
	"strconv"
	"strings"
	"text/template"
	"time"

	"rdlultra.net/agent/internal/docker"
	"rdlultra.net/agent/internal/fsutil"
	"rdlultra.net/agent/internal/jobs"
	"rdlultra.net/agent/internal/redact"
	"rdlultra.net/agent/internal/version"
)

// Rendering of the managed configuration files (agent-protocol §5.5). The only inputs are the typed settings
// document and the release's templates; the only outputs are the paths below.

const (
	outCaddyfile = "caddy/Caddyfile"
	outCaRoot    = "caddy/acme-ca-root.pem"
	outSettings  = settingsFile
	outEnv       = "ultra.env"

	tmplCaddyfile = "caddy/Caddyfile.tmpl"
	tmplSettings  = "config/settings.env.tmpl"
)

var envKeyRe = regexp.MustCompile(`^[A-Z][A-Z0-9_]*$`)

// configOutputs: every managed output in path order (baseSha256). settings.json is hashed but not listed in files.
var configOutputs = []string{outCaddyfile, outCaRoot, outCustomCaRoot, outCustomCert, outCustomKey, outSettings, outEnv}

// renderedOutputs: the outputs rendered from the settings (settings.json aside), in path order.
var renderedOutputs = []string{outCaddyfile, outCaRoot, outCustomCaRoot, outCustomCert, outCustomKey, outEnv}

// settingsEnvKeys are the ultra.env keys owned by the settings (every other line is kept byte for byte).
func settingsEnvKeys() map[string]bool {
	k := map[string]bool{}
	for _, n := range []string{"DOMAIN", "ACME_EMAIL", "SERVER_IP", "SITE_ADDRESS", "TLS_ARG", "DEFAULT_SNI", "PUBLIC_BASE_URL",
		"BACKUP_AT", "BACKUP_RETENTION_DAYS", "HTTP_PROXY", "HTTPS_PROXY", "NO_PROXY"} {
		k[n] = true
	}
	for _, rs := range resourceServices {
		k[rs.Env+"_MEM_LIMIT"], k[rs.Env+"_CPUS"] = true, true
	}
	return k
}

// envSettingsPart returns the settings-key lines of an env file (file order, trimmed).
func envSettingsPart(content []byte, keys map[string]bool) []byte {
	var b bytes.Buffer
	sc := bufio.NewScanner(bytes.NewReader(content))
	sc.Buffer(make([]byte, 64*1024), 1<<20)
	for sc.Scan() {
		l := strings.TrimSpace(sc.Text())
		if l == "" || strings.HasPrefix(l, "#") {
			continue
		}
		if k, _, ok := strings.Cut(l, "="); ok && keys[strings.TrimSpace(k)] {
			b.WriteString(l + "\n")
		}
	}
	return b.Bytes()
}

func parseEnvLines(content []byte) map[string]string {
	out := map[string]string{}
	for _, l := range strings.Split(string(content), "\n") {
		l = strings.TrimSpace(l)
		if l == "" || strings.HasPrefix(l, "#") {
			continue
		}
		if k, v, ok := strings.Cut(l, "="); ok {
			out[strings.TrimSpace(k)] = strings.TrimSpace(v)
		}
	}
	return out
}

func sha256Hex(b []byte) string {
	sum := sha256.Sum256(b)
	return hex.EncodeToString(sum[:])
}

// readOutput reads a managed output (nil = missing).
func readOutput(configDir, rel string) ([]byte, error) {
	b, err := os.ReadFile(filepath.Join(configDir, filepath.FromSlash(rel)))
	if errors.Is(err, os.ErrNotExist) {
		return nil, nil
	}
	return b, err
}

// configHash is baseSha256: SHA-256 over "path NUL sha256(content) LF" of every managed output in path order;
// ultra.env contributes only its settings keys, a missing file "path NUL - LF".
func configHash(configDir string) (string, error) {
	h := sha256.New()
	keys := settingsEnvKeys()
	for _, p := range configOutputs {
		b, err := readOutput(configDir, p)
		if err != nil {
			return "", err
		}
		sum := "-"
		if b != nil {
			if p == outEnv {
				b = envSettingsPart(b, keys)
			}
			sum = sha256Hex(b)
		}
		fmt.Fprintf(h, "%s\x00%s\n", p, sum)
	}
	return hex.EncodeToString(h.Sum(nil)), nil
}

// ---- template data

type caddyData struct {
	Version           int
	Domain            string
	AdditionalDomains []string
	ServerIP          string
	IPAccess          bool
	Mode              string
	External          bool
	ACMEEmail         string
	ACMEDirectory     string
	CaRoot            bool
	TrustedProxies    []string
	DefaultSNI        string
}

type envResource struct{ Env, Memory, CPUs string }

type envData struct {
	Domain, ACMEEmail, ServerIP, SiteAddress, TLSArg, DefaultSNI, PublicBaseURL string
	BackupAt                                                                    string
	RetentionDays                                                               int
	HTTPProxy, NoProxy                                                          string
	Resources                                                                   []envResource
}

// hostOf formats an address for a URL (IPv6 in brackets).
func hostOf(ip string) string {
	if strings.Contains(ip, ":") {
		return "[" + ip + "]"
	}
	return ip
}

func defaultSNI(st Settings, serverIP string) string {
	if st.Site.Domain == "" || st.Site.IPAccess {
		return serverIP
	}
	return st.Site.Domain
}

// siteURL is the public address of the site (PUBLIC_BASE_URL).
func siteURL(st Settings, serverIP string) string {
	if st.Site.Domain != "" {
		return "https://" + st.Site.Domain
	}
	return "https://" + hostOf(serverIP)
}

func acmeDirectory(t TLSSettings) string {
	switch {
	case t.Mode != TLSModeACME:
		return ""
	case t.ACMECa == ACMELetsEncryptStaging:
		return letsEncryptStagingDirectory
	case t.ACMECa == ACMECustom:
		return t.ACMEDirectory
	}
	return ""
}

func caRootOf(st Settings) []byte {
	if st.TLS.Mode == TLSModeACME && st.TLS.ACMECa == ACMECustom && st.TLS.ACMECaRoot != "" {
		return []byte(st.TLS.ACMECaRoot)
	}
	return nil
}

// rendered: the new content of every managed output (nil = the file must not exist), settings.json aside.
type rendered struct {
	Caddyfile []byte
	CaRoot    []byte
	EnvValues map[string]string
	// custom TLS mode (O6): the uploaded chain and key from the certificate store, the optional CA root
	CustomCert, CustomKey, CustomCaRoot []byte
}

// renderTemplates renders a validated document with the templates in dir.
func renderTemplates(dir string, st Settings, settingsVersion int, serverIP string) (*rendered, error) {
	funcs := template.FuncMap{"join": strings.Join}
	ct, err := template.New("Caddyfile.tmpl").Funcs(funcs).ParseFiles(filepath.Join(dir, filepath.FromSlash(tmplCaddyfile)))
	if err != nil {
		return nil, fmt.Errorf("template %s: %w", tmplCaddyfile, err)
	}
	et, err := template.New("settings.env.tmpl").Funcs(funcs).ParseFiles(filepath.Join(dir, filepath.FromSlash(tmplSettings)))
	if err != nil {
		return nil, fmt.Errorf("template %s: %w", tmplSettings, err)
	}
	t := st.TLS
	cd := caddyData{Version: settingsVersion, Domain: st.Site.Domain, AdditionalDomains: st.Site.AdditionalDomains,
		ServerIP: hostOf(serverIP), IPAccess: st.Site.IPAccess, Mode: t.Mode, External: t.Mode == TLSModeExternal,
		ACMEEmail: t.ACMEEmail, ACMEDirectory: acmeDirectory(t), CaRoot: caRootOf(st) != nil, TrustedProxies: t.TrustedProxies,
		DefaultSNI: defaultSNI(st, serverIP)}
	if cd.DefaultSNI == "" {
		cd.DefaultSNI = "localhost"
	}
	var cb bytes.Buffer
	if err := ct.Execute(&cb, cd); err != nil {
		return nil, fmt.Errorf("render %s: %w", tmplCaddyfile, err)
	}
	tlsArg := "internal"
	if t.Mode == TLSModeACME {
		tlsArg = t.ACMEEmail
	}
	siteAddr := st.Site.Domain
	if siteAddr == "" {
		siteAddr = "https://" + hostOf(serverIP)
	}
	ed := envData{Domain: st.Site.Domain, ACMEEmail: t.ACMEEmail, ServerIP: serverIP, SiteAddress: siteAddr, TLSArg: tlsArg,
		DefaultSNI: defaultSNI(st, serverIP), PublicBaseURL: siteURL(st, serverIP), BackupAt: st.Backup.Time,
		RetentionDays: st.Backup.RetentionDays, HTTPProxy: st.Proxy.HTTPProxy, NoProxy: st.Proxy.NoProxy}
	for _, rs := range resourceServices {
		r := st.Resources[rs.Name]
		ed.Resources = append(ed.Resources, envResource{Env: rs.Env, Memory: r.Memory, CPUs: strconv.FormatFloat(r.CPUs, 'f', -1, 64)})
	}
	var eb bytes.Buffer
	if err := et.Execute(&eb, ed); err != nil {
		return nil, fmt.Errorf("render %s: %w", tmplSettings, err)
	}
	vals := map[string]string{}
	for _, l := range strings.Split(eb.String(), "\n") {
		l = strings.TrimSpace(l)
		if l == "" || strings.HasPrefix(l, "#") {
			continue
		}
		k, v, ok := strings.Cut(l, "=")
		if !ok || !envKeyRe.MatchString(k) || strings.ContainsAny(v, "\r\n") {
			return nil, fmt.Errorf("render %s: invalid line %q", tmplSettings, l)
		}
		vals[k] = v
	}
	var customRoot []byte
	if t.Mode == TLSModeCustom && t.CustomCaRoot != "" {
		customRoot = []byte(t.CustomCaRoot)
	}
	return &rendered{Caddyfile: cb.Bytes(), CaRoot: caRootOf(st), EnvValues: vals, CustomCaRoot: customRoot}, nil
}

// mergeEnv returns ultra.env with the settings keys replaced (cur nil = a new file of the settings keys only).
func mergeEnv(cur []byte, vals map[string]string) []byte {
	if len(bytes.TrimSpace(cur)) == 0 {
		keys := make([]string, 0, len(vals))
		for k := range vals {
			keys = append(keys, k)
		}
		sortStrings(keys)
		var b strings.Builder
		for _, k := range keys {
			b.WriteString(k + "=" + vals[k] + "\n")
		}
		return []byte(b.String())
	}
	return setEnv(cur, vals)
}

// ---- plan: what an apply would change

// FileChange is one managed output in a render result.
type FileChange struct {
	Path   string `json:"path"`
	Action string `json:"action"` // create | update | delete | unchanged
	Sha256 string `json:"sha256"`
	Diff   string `json:"diff"`
}

type configPlan struct {
	Settings        Settings
	SettingsVersion int
	ServerIP        string
	BaseSha256      string
	// New content of the files (nil = absent); ultra.env is the whole merged file.
	New      map[string][]byte
	Current  map[string][]byte
	Files    []FileChange
	Services []string
	Changed  []string // outputs whose content changes (settings.json aside)
}

// planConfig renders st against the installed files in configDir.
func planConfig(templates, configDir string, st Settings, settingsVersion int, serverIP string) (*configPlan, error) {
	base, err := configHash(configDir)
	if err != nil {
		return nil, err
	}
	r, err := renderTemplates(templates, st, settingsVersion, serverIP)
	if err != nil {
		return nil, err
	}
	if st.TLS.Mode == TLSModeCustom {
		chain, key, err := loadStored(configDir, st.TLS.CustomCertSha256)
		if err != nil {
			return nil, fmt.Errorf("certificate store: %w", err)
		}
		if chain == nil {
			return nil, fmt.Errorf("the uploaded certificate %s… is not in the certificate store; upload it again", st.TLS.CustomCertSha256[:12])
		}
		r.CustomCert, r.CustomKey = chain, key
	}
	p := &configPlan{Settings: st, SettingsVersion: settingsVersion, ServerIP: serverIP, BaseSha256: base,
		New: map[string][]byte{}, Current: map[string][]byte{}, Files: []FileChange{}, Services: []string{}, Changed: []string{}}
	for _, o := range renderedOutputs {
		if p.Current[o], err = readOutput(configDir, o); err != nil {
			return nil, err
		}
	}
	p.New[outCaddyfile] = r.Caddyfile
	p.New[outCaRoot] = r.CaRoot
	p.New[outCustomCaRoot] = r.CustomCaRoot
	p.New[outCustomCert] = r.CustomCert
	p.New[outCustomKey] = r.CustomKey
	p.New[outEnv] = mergeEnv(p.Current[outEnv], r.EnvValues)
	keys := settingsEnvKeys()
	for k := range r.EnvValues {
		keys[k] = true
	}
	services := map[string]bool{}
	for _, o := range renderedOutputs {
		cur, nw := p.Current[o], p.New[o]
		fc := FileChange{Path: o}
		curCmp, newCmp := cur, nw
		if o == outEnv {
			curCmp, newCmp = envSettingsPart(cur, keys), envSettingsPart(nw, keys)
		}
		switch {
		case cur == nil && nw == nil:
			continue
		case cur == nil:
			fc.Action = "create"
		case nw == nil:
			fc.Action = "delete"
		case bytes.Equal(curCmp, newCmp):
			fc.Action = "unchanged"
		default:
			fc.Action = "update"
		}
		if nw != nil && o != outCustomKey {
			fc.Sha256 = sha256Hex(newCmp)
		}
		if fc.Action != "unchanged" {
			if o == outCustomKey {
				fc.Diff = "(private key: content not shown)"
			} else {
				fc.Diff = unifiedDiff(o, string(curCmp), string(newCmp))
			}
			p.Changed = append(p.Changed, o)
			if o != outEnv {
				services["caddy"] = true
			}
		}
		p.Files = append(p.Files, fc)
	}
	oldVals := parseEnvLines(p.Current[outEnv])
	for k, v := range r.EnvValues {
		old, ok := oldVals[k]
		if !ok {
			old = composeDefault(k) // a missing key is the compose file default
		}
		if old != v {
			if svc := serviceOfEnvKey(k); svc != "" {
				services[svc] = true
			}
		}
	}
	for _, name := range StackOrder {
		if services[name] {
			p.Services = append(p.Services, name)
		}
	}
	return p, nil
}

// serviceOfEnvKey: which service a settings key of ultra.env is applied by ("" = none, read at use).
func serviceOfEnvKey(k string) string {
	switch k {
	case "DOMAIN", "ACME_EMAIL", "SITE_ADDRESS", "TLS_ARG", "DEFAULT_SNI":
		return "caddy"
	case "BACKUP_AT", "BACKUP_RETENTION_DAYS":
		return "backup"
	}
	for _, rs := range resourceServices {
		if k == rs.Env+"_MEM_LIMIT" || k == rs.Env+"_CPUS" {
			return rs.Name
		}
	}
	return ""
}

// ---- config.current

// ConfigCurrent is GET /v1/config.
type ConfigCurrent struct {
	SettingsVersion int            `json:"settingsVersion"`
	Source          string         `json:"source"` // applied | derived | bootstrap
	AppliedAt       *string        `json:"appliedAt"`
	JobID           *string        `json:"jobId"`
	Settings        Settings       `json:"settings"`
	BaseSha256      string         `json:"baseSha256"`
	Host            map[string]any `json:"host"`
	Templates       string         `json:"templates"`
}

// installedSettings returns the installed document: settings.json, else derived from ultra.env.
func installedSettings(configDir string) (*InstalledSettings, error) {
	in, err := readInstalled(configDir)
	if err == nil {
		return in, nil
	}
	if !errors.Is(err, os.ErrNotExist) {
		return nil, err
	}
	env := readEnv(filepath.Join(configDir, outEnv))
	return &InstalledSettings{Schema: SettingsSchema, Version: 0, Source: "derived", Settings: deriveSettings(env)}, nil
}

// ConfigCurrent answers config.current.
func (s *Service) ConfigCurrent() (*ConfigCurrent, error) {
	dir := s.Cfg.ConfigDir()
	in, err := installedSettings(dir)
	if err != nil {
		return nil, err
	}
	base, err := configHash(dir)
	if err != nil {
		return nil, err
	}
	c := &ConfigCurrent{SettingsVersion: in.Version, Source: in.Source, Settings: in.Settings, BaseSha256: base,
		Host: map[string]any{"serverIp": serverIPOf(readEnv(s.EnvFile()))}, Templates: version.Version}
	if c.Source == "" {
		c.Source = "applied"
	}
	if in.Source != "derived" && !in.AppliedAt.IsZero() {
		at := in.AppliedAt.UTC().Format("2006-01-02T15:04:05Z")
		c.AppliedAt = &at
	}
	if in.JobID != "" {
		c.JobID = &in.JobID
	}
	return c, nil
}

// ---- config.render

// Check is one validation check of a render.
type Check struct {
	Name   string `json:"name"`
	OK     bool   `json:"ok"`
	Detail string `json:"detail"`
}

// RenderResult answers config.render.
type RenderResult struct {
	Valid           bool              `json:"valid"`
	SettingsVersion int               `json:"settingsVersion"`
	BaseSha256      string            `json:"baseSha256"`
	Files           []FileChange      `json:"files"`
	Services        []string          `json:"services"`
	Checks          []Check           `json:"checks"`
	Problems        []SettingsProblem `json:"problems"`
}

type renderRequest struct {
	SettingsVersion *int            `json:"settingsVersion"`
	Settings        json.RawMessage `json:"settings"`
}

// parseSettingsParam decodes the settings member strictly.
func parseSettingsParam(raw json.RawMessage) (Settings, error) {
	if len(bytes.TrimSpace(raw)) == 0 || string(bytes.TrimSpace(raw)) == "null" {
		return Settings{}, errors.New("settings is required")
	}
	st, err := ParseSettings(raw)
	if err != nil {
		return st, fmt.Errorf("settings: %w", err)
	}
	return st, nil
}

// RenderConfig answers POST /v1/config/render. A returned *jobs.CodedError with code invalid_params is a 400.
func (s *Service) RenderConfig(ctx context.Context, body []byte) (*RenderResult, error) {
	var req renderRequest
	if err := decodeParams(body, &req); err != nil {
		return nil, &jobs.CodedError{Code: "invalid_params", Err: err}
	}
	if req.SettingsVersion == nil || *req.SettingsVersion < 0 {
		return nil, &jobs.CodedError{Code: "invalid_params", Err: errors.New("settingsVersion must be an integer ≥ 0")}
	}
	st, err := parseSettingsParam(req.Settings)
	if err != nil {
		return nil, &jobs.CodedError{Code: "invalid_params", Err: err}
	}
	plan, problems, err := s.planFor(st, *req.SettingsVersion)
	if err != nil {
		return nil, err
	}
	res := &RenderResult{SettingsVersion: *req.SettingsVersion, Files: []FileChange{}, Services: []string{}, Problems: problems}
	if base, err := configHash(s.Cfg.ConfigDir()); err == nil {
		res.BaseSha256 = base
	}
	if len(problems) > 0 {
		res.Checks = []Check{{Name: "schema", OK: false, Detail: fmt.Sprintf("%d problem(s)", len(problems))},
			{Name: "caddy", OK: false, Detail: "not run (schema problems)"}, {Name: "compose", OK: false, Detail: "not run (schema problems)"}}
		return res, nil
	}
	res.BaseSha256, res.Files, res.Services = plan.BaseSha256, plan.Files, plan.Services
	res.Checks = append([]Check{{Name: "schema", OK: true}}, s.validatePlan(ctx, queryRunner{id: "render-" + randHex(4)}, plan)...)
	res.Valid = true
	for _, c := range res.Checks {
		if !c.OK {
			res.Valid = false
			code := c.Name + "_invalid"
			if c.Detail != "docker_unavailable" {
				res.Problems = append(res.Problems, SettingsProblem{Field: "", Code: code, Detail: c.Detail})
			}
		}
	}
	return res, nil
}

// planFor validates st and plans it against the installation (problems → no plan).
func (s *Service) planFor(st Settings, settingsVersion int) (*configPlan, []SettingsProblem, error) {
	serverIP := serverIPOf(readEnv(s.EnvFile()))
	problems := st.Validate(serverIP)
	if problems == nil {
		problems = []SettingsProblem{}
	}
	if len(problems) == 0 && st.TLS.Mode == TLSModeCustom {
		_, _, ps, err := customOutputs(s.Cfg.ConfigDir(), st, s.Now())
		if err != nil {
			return nil, nil, err
		}
		problems = append(problems, ps...)
	}
	if len(problems) > 0 {
		return nil, problems, nil
	}
	plan, err := planConfig(s.Cfg.TemplatesDir, s.Cfg.ConfigDir(), st, settingsVersion, serverIP)
	if err != nil {
		return nil, nil, err
	}
	return plan, problems, nil
}

// ---- validation in throw-away containers (network none)

const composeCheckScript = `set -eu
args=""
for f in $COMPOSE_FILES; do args="$args -f $f"; done
# shellcheck disable=SC2086
docker compose -p "$PROJECT" $args --env-file "$ENV_FILE" config -q 2>&1`

// validatePlan runs the caddy and compose checks on the rendered files; nothing under config/ is written.
func (s *Service) validatePlan(ctx context.Context, jc runner, p *configPlan) []Check {
	caddy, compose := Check{Name: "caddy"}, Check{Name: "compose"}
	if err := s.D.Ping(ctx); err != nil {
		caddy.Detail, compose.Detail = "docker_unavailable", "docker_unavailable"
		return []Check{caddy, compose}
	}
	dir := filepath.Join(s.Cfg.StateDir(), "config", "check-"+jc.ID())
	defer os.RemoveAll(dir)
	write := func(rel string, b []byte) error {
		if b == nil {
			return nil
		}
		path := filepath.Join(dir, filepath.FromSlash(rel))
		if err := os.MkdirAll(filepath.Dir(path), 0o755); err != nil {
			return err
		}
		return fsutil.WriteFileAtomic(path, b, outputMode(rel))
	}
	for _, o := range renderedOutputs {
		if err := write(o, p.New[o]); err != nil {
			caddy.Detail, compose.Detail = "scratch files: "+err.Error(), "scratch files: "+err.Error()
			return []Check{caddy, compose}
		}
	}
	caddy.OK, caddy.Detail = s.runCheck(ctx, jc, "caddycheck", docker.CreateSpec{
		Image: s.envValue("CADDY_IMAGE", "caddy:2-alpine"),
		// only errors in the detail (the template's explicit header_up lines make Caddy warn on every run)
		Entrypoint: []string{"/bin/sh", "-c", caddyValidateScript},
		User:       rootUser, NetworkMode: "none", MemoryBytes: 256 << 20,
		// `tls internal` makes validate provision the local CA, which writes to Caddy's data directory
		Tmpfs: map[string]string{"/tmp": "rw,noexec,nosuid,size=16m", "/data": "rw,noexec,nosuid,size=16m",
			"/config": "rw,noexec,nosuid,size=4m"},
		Mounts: []docker.Mount{{Type: "bind", Source: filepath.ToSlash(filepath.Join(dir, "caddy")), Target: "/etc/caddy", ReadOnly: true}},
	})
	files, _, err := s.composeFiles(ctx)
	if err != nil {
		compose.Detail = err.Error()
		return []Check{caddy, compose}
	}
	spec := s.composeSpec(s.BackupImage(), files, filepath.Join(dir, outEnv), composeCheckScript, nil, false)
	spec.NetworkMode = "none"
	spec.Mounts = append(spec.Mounts, docker.Mount{Type: "bind", Source: filepath.ToSlash(dir), Target: dir, ReadOnly: true})
	compose.OK, compose.Detail = s.runCheck(ctx, jc, "composecheck", spec)
	return []Check{caddy, compose}
}

// runCheck runs one validation container; detail = the redacted tail of its output on failure.
func (s *Service) runCheck(ctx context.Context, jc runner, step string, spec docker.CreateSpec) (bool, string) {
	var out []string
	code, err := s.runOneOff(ctx, jc, step, spec, &out)
	if err != nil {
		if ctx.Err() != nil {
			return false, "timed out"
		}
		return false, "docker_unavailable: " + redact.Line(err.Error())
	}
	if code == 0 {
		return true, ""
	}
	if len(out) > 20 {
		out = out[len(out)-20:]
	}
	detail := redact.Text(strings.TrimSpace(strings.Join(out, "\n")))
	if detail == "" {
		detail = fmt.Sprintf("exit code %d", code)
	}
	if len(detail) > 4000 {
		detail = detail[len(detail)-4000:]
	}
	return false, detail
}

// ---- site probe

type probeTarget struct {
	URL, Connect, Expect, Verify string // Expect 200 | any (2xx/3xx); Verify system | cacert | staging | insecure | none
	// CaFile: root bundle for Verify cacert (under /c = config/caddy); Pin: SHA-256 of the leaf the site must serve
	CaFile, Pin string
}

// Probe is one site probe result.
type Probe struct {
	URL    string `json:"url"`
	OK     bool   `json:"ok"`
	Detail string `json:"detail"`
}

func siteTargets(st Settings, serverIP string) []probeTarget {
	var ts []probeTarget
	verify, caFile, pin := "insecure", "", ""
	if st.TLS.Mode == TLSModeCustom {
		// the uploaded certificate must be served and verify (public roots, or the given CA root)
		verify, pin = "system", st.TLS.CustomCertSha256
		if st.TLS.CustomCaRoot != "" {
			verify, caFile = "cacert", "/c/tls/custom-ca-root.pem"
		}
	}
	if st.TLS.Mode == TLSModeACME {
		switch st.TLS.ACMECa {
		case ACMELetsEncryptStaging:
			verify = "staging"
		case ACMECustom:
			if st.TLS.ACMECaRoot != "" {
				verify, caFile = "cacert", "/c/acme-ca-root.pem"
			} else {
				verify = "system"
			}
		default:
			verify = "system"
		}
	}
	if d := st.Site.Domain; d != "" {
		if st.TLS.Mode == TLSModeExternal {
			ts = append(ts, probeTarget{URL: "http://" + d + "/api/v1/setup/status", Connect: d + ":80:caddy:80", Expect: "200", Verify: "none"})
			for _, a := range st.Site.AdditionalDomains {
				ts = append(ts, probeTarget{URL: "http://" + a + "/", Connect: a + ":80:caddy:80", Expect: "any", Verify: "none"})
			}
		} else {
			ts = append(ts, probeTarget{URL: "https://" + d + "/api/v1/setup/status", Connect: d + ":443:caddy:443", Expect: "200", Verify: verify, CaFile: caFile, Pin: pin})
			for _, a := range st.Site.AdditionalDomains {
				ts = append(ts, probeTarget{URL: "https://" + a + "/", Connect: a + ":443:caddy:443", Expect: "any", Verify: verify, CaFile: caFile, Pin: pin})
			}
		}
	}
	if (st.Site.Domain == "" || st.Site.IPAccess) && serverIP != "" {
		h := hostOf(serverIP)
		ts = append(ts, probeTarget{URL: "https://" + h + "/api/v1/setup/status", Connect: h + ":443:caddy:443", Expect: "200", Verify: "insecure"})
	}
	return ts
}

// caddyValidateScript validates the scratch Caddyfile; its output keeps errors and drops Caddy's info/warn lines.
const caddyValidateScript = `out=$(caddy validate --config /etc/caddy/Caddyfile --adapter caddyfile 2>&1); rc=$?
printf '%s\n' "$out" | grep -v -e '"level":"info"' -e '"level":"warn"'
exit $rc`

const siteProbeScript = `set -u
end=$(( $(date +%s) + TIMEOUT ))
printf '%s\n' "$TARGETS" | while IFS='|' read -r url connect expect verify cafile pin; do
  [ -n "$url" ] || continue
  while :; do
    case "$verify" in
      cacert) tls="--cacert $cafile" ;;
      staging|insecure) tls="-k" ;;
      *) tls="" ;;
    esac
    # shellcheck disable=SC2086
    code=$(curl -sS -o /dev/null -w '%{http_code}' --max-time 15 --connect-to "$connect" $tls "$url" 2>/tmp/probe.err) || true
    [ -n "$code" ] || code=000
    ok=0
    case "$expect:$code" in
      200:200|any:2??|any:3??) ok=1 ;;
    esac
    detail="HTTP $code"
    if [ "$ok" = 1 ] && [ "$verify" = staging ]; then
      host=${connect%%:*}
      issuer=$(openssl s_client -connect caddy:443 -servername "$host" </dev/null 2>/dev/null | openssl x509 -noout -issuer 2>/dev/null)
      case "$issuer" in
        *STAGING*) detail="HTTP $code, $issuer" ;;
        *) ok=0; detail="certificate not issued by the Let's Encrypt staging CA ($issuer)" ;;
      esac
    fi
    if [ "$ok" = 1 ] && [ -n "$pin" ]; then
      host=${connect%%:*}
      served=$(openssl s_client -connect caddy:443 -servername "$host" </dev/null 2>/dev/null | openssl x509 -outform DER 2>/dev/null | sha256sum | cut -d' ' -f1)
      if [ "$served" != "$pin" ]; then ok=0; detail="served certificate $(printf '%.12s' "$served") is not the uploaded $(printf '%.12s' "$pin")"; fi
    fi
    if [ "$ok" = 1 ]; then echo "ok|$url|$detail"; break; fi
    if [ "$code" = 000 ]; then detail=$(head -c 300 /tmp/probe.err | tr '\n|' '  '); fi
    if [ "$(date +%s)" -ge "$end" ]; then echo "fail|$url|$detail"; break; fi
    sleep 5
  done
done`

// siteProbe checks the site through Caddy from a throw-away container on the frontend network, retrying until
// timeout (certificate issuance happens here).
func (s *Service) siteProbe(ctx context.Context, jc runner, step string, st Settings, serverIP string, timeout time.Duration) ([]Probe, error) {
	ts := siteTargets(st, serverIP)
	if len(ts) == 0 {
		return []Probe{}, nil
	}
	var lines []string
	for _, t := range ts {
		lines = append(lines, strings.Join([]string{t.URL, t.Connect, t.Expect, t.Verify, t.CaFile, t.Pin}, "|"))
	}
	spec := s.toolSpec(rootUser, s.Cfg.FrontendNetwork, siteProbeScript,
		docker.Mount{Type: "bind", Source: filepath.ToSlash(filepath.Join(s.Cfg.ConfigDir(), "caddy")), Target: "/c", ReadOnly: true})
	spec.Env = []string{"TARGETS=" + strings.Join(lines, "\n"), "TIMEOUT=" + strconv.Itoa(int(timeout.Seconds()))}
	cctx, cancel := context.WithTimeout(ctx, timeout+time.Duration(len(ts))*30*time.Second+time.Minute)
	defer cancel()
	var out []string
	if err := s.runTool(cctx, jc, step, spec, &out, nil); err != nil {
		return nil, err
	}
	probes := []Probe{}
	seen := map[string]bool{}
	for _, l := range out {
		parts := strings.SplitN(l, "|", 3)
		if len(parts) != 3 || (parts[0] != "ok" && parts[0] != "fail") {
			continue
		}
		seen[parts[1]] = true
		probes = append(probes, Probe{URL: parts[1], OK: parts[0] == "ok", Detail: redact.Line(parts[2])})
	}
	for _, t := range ts {
		if !seen[t.URL] {
			probes = append(probes, Probe{URL: t.URL, OK: false, Detail: "no answer from the probe"})
		}
	}
	return probes, nil
}

func probesFailed(ps []Probe) []string {
	var f []string
	for _, p := range ps {
		if !p.OK {
			f = append(f, p.URL+" ("+p.Detail+")")
		}
	}
	return f
}

// composeDefault is the value compose.prod.yaml uses for a settings key that ultra.env does not set.
func composeDefault(k string) string {
	switch k {
	case "BACKUP_AT":
		return "02:30"
	case "BACKUP_RETENTION_DAYS":
		return "35"
	}
	for _, rs := range resourceServices {
		switch k {
		case rs.Env + "_MEM_LIMIT":
			return rs.Default.Memory
		case rs.Env + "_CPUS":
			return strconv.FormatFloat(rs.Default.CPUs, 'f', -1, 64)
		}
	}
	return ""
}
