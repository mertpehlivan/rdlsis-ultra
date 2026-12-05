package ops

import (
	"crypto/x509"
	"encoding/json"
	"encoding/pem"
	"errors"
	"fmt"
	"net"
	"net/netip"
	"net/url"
	"os"
	"path/filepath"
	"regexp"
	"strconv"
	"strings"
	"time"

	"rdlultra.net/agent/internal/fsutil"
)

// Infrastructure settings (agent-protocol §5.5, kurulum-yonetimi §3): one typed, closed document. The API owns and
// versions it; the agent renders the managed configuration files from its release's templates.

// SettingsSchema names the document and settings.json.
const SettingsSchema = "rdlultra.settings/v1"

// Settings is the infrastructure settings document.
type Settings struct {
	Site      SiteSettings        `json:"site"`
	TLS       TLSSettings         `json:"tls"`
	Proxy     ProxySettings       `json:"proxy"`
	Backup    BackupSettings      `json:"backup"`
	Resources map[string]Resource `json:"resources"`
	// Fleet (O8, K28) is the institution's heartbeat decision. Absent in documents written before O8: the agent then
	// sends nothing until the API records the decision (it carries the earlier panel setting over).
	Fleet *FleetSettings `json:"fleet,omitempty"`
}

// FleetSettings: whether the daily fleet heartbeat is sent (K28: default on, the institution can switch it off).
type FleetSettings struct {
	Heartbeat bool `json:"heartbeat"`
}

// SiteSettings: public names of the installation.
type SiteSettings struct {
	Domain            string   `json:"domain"`
	AdditionalDomains []string `json:"additionalDomains"`
	IPAccess          bool     `json:"ipAccess"`
}

// TLSSettings: how the site gets its certificate. Modes: acme, internal, external, custom (O6: an uploaded
// certificate, identified by the SHA-256 of its leaf; the private key never travels in the document, it lives only
// in the agent's certificate store on the host — see certs.go).
type TLSSettings struct {
	Mode             string   `json:"mode"`
	ACMEEmail        string   `json:"acmeEmail"`
	ACMECa           string   `json:"acmeCa"`
	ACMEDirectory    string   `json:"acmeDirectory"`
	ACMECaRoot       string   `json:"acmeCaRoot"`
	TrustedProxies   []string `json:"trustedProxies"`
	CustomCertSha256 string   `json:"customCertSha256"`
	CustomCaRoot     string   `json:"customCaRoot"`
}

// ProxySettings: outbound proxy of the agent's own downloads.
type ProxySettings struct {
	HTTPProxy string `json:"httpProxy"`
	NoProxy   string `json:"noProxy"`
}

// BackupSettings: nightly fallback backup time (UTC) and local retention.
type BackupSettings struct {
	Time          string `json:"time"`
	RetentionDays int    `json:"retentionDays"`
}

// Resource limits of one service.
type Resource struct {
	Memory string  `json:"memory"`
	CPUs   float64 `json:"cpus"`
}

// TLS modes and ACME CAs (closed enums).
const (
	TLSModeACME     = "acme"
	TLSModeInternal = "internal"
	TLSModeExternal = "external"
	TLSModeCustom   = "custom"

	ACMELetsEncrypt        = "letsencrypt"
	ACMELetsEncryptStaging = "letsencrypt-staging"
	ACMECustom             = "custom"

	letsEncryptStagingDirectory = "https://acme-staging-v02.api.letsencrypt.org/directory"
)

// resourceServices: services with limits, their env prefix (compose.prod.yaml) and default limits.
var resourceServices = []struct {
	Name, Env string
	Default   Resource
}{
	{"postgres", "PG", Resource{"4g", 2}},
	{"api", "API", Resource{"2g", 2}},
	{"web", "WEB", Resource{"1g", 1}},
	{"valkey", "VALKEY", Resource{"768m", 1}},
	{"s3", "S3", Resource{"1g", 1}},
	{"caddy", "CADDY", Resource{"512m", 1}},
	{"backup", "BACKUP", Resource{"1g", 1}},
}

// DefaultSettings is the document of a fresh installation without a domain.
func DefaultSettings() Settings {
	s := Settings{TLS: TLSSettings{Mode: TLSModeInternal}, Backup: BackupSettings{Time: "02:30", RetentionDays: 35}}
	s.normalize()
	return s
}

// normalize trims, lower-cases names, fills defaults and turns nil lists into empty ones (stable JSON and hashes).
func (s *Settings) normalize() {
	s.Site.Domain = strings.TrimSuffix(strings.ToLower(strings.TrimSpace(s.Site.Domain)), ".")
	add := []string{}
	for _, d := range s.Site.AdditionalDomains {
		add = append(add, strings.TrimSuffix(strings.ToLower(strings.TrimSpace(d)), "."))
	}
	s.Site.AdditionalDomains = add
	s.TLS.Mode = strings.TrimSpace(s.TLS.Mode)
	s.TLS.ACMEEmail = strings.TrimSpace(s.TLS.ACMEEmail)
	s.TLS.ACMECa = strings.TrimSpace(s.TLS.ACMECa)
	if s.TLS.Mode == TLSModeACME && s.TLS.ACMECa == "" {
		s.TLS.ACMECa = ACMELetsEncrypt
	}
	s.TLS.ACMEDirectory = strings.TrimSpace(s.TLS.ACMEDirectory)
	if strings.TrimSpace(s.TLS.ACMECaRoot) == "" {
		s.TLS.ACMECaRoot = ""
	} else {
		s.TLS.ACMECaRoot = strings.TrimSpace(strings.ReplaceAll(s.TLS.ACMECaRoot, "\r\n", "\n")) + "\n"
	}
	s.TLS.CustomCertSha256 = strings.ToLower(strings.TrimSpace(s.TLS.CustomCertSha256))
	if strings.TrimSpace(s.TLS.CustomCaRoot) == "" {
		s.TLS.CustomCaRoot = ""
	} else {
		s.TLS.CustomCaRoot = strings.TrimSpace(strings.ReplaceAll(s.TLS.CustomCaRoot, "\r\n", "\n")) + "\n"
	}
	tp := []string{}
	for _, p := range s.TLS.TrustedProxies {
		tp = append(tp, strings.TrimSpace(p))
	}
	s.TLS.TrustedProxies = tp
	s.Proxy.HTTPProxy = strings.TrimSpace(s.Proxy.HTTPProxy)
	s.Proxy.NoProxy = strings.ReplaceAll(strings.TrimSpace(s.Proxy.NoProxy), " ", "")
	s.Backup.Time = strings.TrimSpace(s.Backup.Time)
	if s.Backup.Time == "" {
		s.Backup.Time = "02:30"
	}
	if s.Backup.RetentionDays == 0 {
		s.Backup.RetentionDays = 35
	}
	if s.Resources == nil {
		s.Resources = map[string]Resource{}
	}
	for _, rs := range resourceServices {
		r, ok := s.Resources[rs.Name]
		if !ok {
			s.Resources[rs.Name] = rs.Default
			continue
		}
		r.Memory = strings.ToLower(strings.TrimSpace(r.Memory))
		if r.Memory == "" {
			r.Memory = rs.Default.Memory
		}
		if r.CPUs == 0 {
			r.CPUs = rs.Default.CPUs
		}
		s.Resources[rs.Name] = r
	}
}

// SettingsProblem is one validation finding (agent-protocol §5.5).
type SettingsProblem struct {
	Field  string `json:"field"`
	Code   string `json:"code"`
	Detail string `json:"detail"`
}

var (
	dnsLabelRe   = regexp.MustCompile(`^[a-z0-9]([a-z0-9-]{0,61}[a-z0-9])?$`)
	emailRe      = regexp.MustCompile(`^[A-Za-z0-9._%+-]{1,64}@[A-Za-z0-9.-]{1,253}\.[A-Za-z]{2,63}$`)
	backupTimeRe = regexp.MustCompile(`^([01][0-9]|2[0-3]):[0-5][0-9]$`)
	memoryRe     = regexp.MustCompile(`^[1-9][0-9]{0,5}[mg]$`)
	noProxyRe    = regexp.MustCompile(`^[A-Za-z0-9.,*:/_\[\]-]{0,1000}$`)
	// characters that could break out of a Caddyfile token or an env line
	unsafeTokenRe = regexp.MustCompile(`[\s{}"'` + "`" + `\\#;]`)
)

// validDomain: lower-case DNS name with at least two labels, not an IP address.
func validDomain(d string) bool {
	if d == "" || len(d) > 253 || net.ParseIP(d) != nil {
		return false
	}
	labels := strings.Split(d, ".")
	if len(labels) < 2 {
		return false
	}
	for _, l := range labels {
		if !dnsLabelRe.MatchString(l) {
			return false
		}
	}
	// the last label must not be all digits (no IP-looking names)
	_, err := strconv.Atoi(labels[len(labels)-1])
	return err != nil
}

func memoryMiB(m string) int64 {
	n, err := strconv.ParseInt(m[:len(m)-1], 10, 64)
	if err != nil {
		return 0
	}
	if strings.HasSuffix(m, "g") {
		return n * 1024
	}
	return n
}

// validHTTPSURL: https URL with a host, without user info, query or Caddyfile-breaking characters.
func validHTTPSURL(s string, schemes ...string) bool {
	if s == "" || len(s) > 500 || unsafeTokenRe.MatchString(s) {
		return false
	}
	u, err := url.Parse(s)
	if err != nil || u.Host == "" || u.User != nil || u.RawQuery != "" || u.Fragment != "" {
		return false
	}
	for _, sc := range schemes {
		if u.Scheme == sc {
			return true
		}
	}
	return false
}

// validateCaRoot: a PEM bundle of certificates only (≤ 64 KiB).
func validateCaRoot(pemText string) error {
	if len(pemText) > 64<<10 {
		return errors.New("larger than 64 KiB")
	}
	rest := []byte(pemText)
	n := 0
	for {
		var b *pem.Block
		b, rest = pem.Decode(rest)
		if b == nil {
			break
		}
		if b.Type != "CERTIFICATE" {
			return fmt.Errorf("PEM block %q is not a certificate", b.Type)
		}
		if _, err := x509.ParseCertificate(b.Bytes); err != nil {
			return fmt.Errorf("certificate %d: %v", n+1, err)
		}
		n++
	}
	if n == 0 || strings.TrimSpace(string(rest)) != "" {
		return errors.New("not a PEM certificate bundle")
	}
	return nil
}

// Validate checks a normalised document; serverIP is the host fact (SERVER_IP).
func (s *Settings) Validate(serverIP string) []SettingsProblem {
	var ps []SettingsProblem
	add := func(field, code, detail string) {
		ps = append(ps, SettingsProblem{Field: field, Code: code, Detail: detail})
	}
	d := s.Site.Domain
	if d != "" && !validDomain(d) {
		add("site.domain", "invalid", "a lower-case DNS name with at least two labels")
	}
	if len(s.Site.AdditionalDomains) > 10 {
		add("site.additionalDomains", "too_many", "at most 10 additional names")
	}
	seen := map[string]bool{d: true}
	for i, a := range s.Site.AdditionalDomains {
		f := fmt.Sprintf("site.additionalDomains[%d]", i)
		switch {
		case !validDomain(a):
			add(f, "invalid", "a lower-case DNS name with at least two labels")
		case seen[a]:
			add(f, "duplicate", a+" is listed twice")
		}
		seen[a] = true
	}
	if d == "" {
		if len(s.Site.AdditionalDomains) > 0 {
			add("site.additionalDomains", "not_allowed", "additional names need a domain")
		}
		if s.TLS.Mode != TLSModeInternal {
			add("tls.mode", "not_allowed", "without a domain only the temporary self-signed certificate (internal) is possible")
		}
		if serverIP == "" {
			add("site.domain", "required", "the server address is unknown (SERVER_IP); a domain is required")
		}
	}
	if s.Site.IPAccess && serverIP == "" {
		add("site.ipAccess", "not_allowed", "the server address is unknown (SERVER_IP)")
	}
	t := s.TLS
	switch t.Mode {
	case TLSModeACME, TLSModeInternal, TLSModeExternal, TLSModeCustom:
	case "":
		add("tls.mode", "required", "acme, internal, external or custom")
	default:
		add("tls.mode", "invalid", "acme, internal, external or custom")
	}
	if t.Mode == TLSModeCustom {
		switch {
		case t.CustomCertSha256 == "":
			add("tls.customCertSha256", "required", "the SHA-256 fingerprint of an uploaded certificate (cert.upload)")
		case !sha256HexRe.MatchString(t.CustomCertSha256):
			add("tls.customCertSha256", "invalid", "64 lower-case hex digits")
		}
		if t.CustomCaRoot != "" {
			if err := validateCaRoot(t.CustomCaRoot); err != nil {
				add("tls.customCaRoot", "invalid", err.Error())
			}
		}
	} else {
		if t.CustomCertSha256 != "" {
			add("tls.customCertSha256", "not_allowed", "only with the custom TLS mode")
		}
		if t.CustomCaRoot != "" {
			add("tls.customCaRoot", "not_allowed", "only with the custom TLS mode")
		}
	}
	if t.ACMEEmail != "" && !emailRe.MatchString(t.ACMEEmail) {
		add("tls.acmeEmail", "invalid", "an e-mail address")
	}
	if t.Mode == TLSModeACME {
		if t.ACMEEmail == "" {
			add("tls.acmeEmail", "required", "the ACME account address")
		}
		switch t.ACMECa {
		case ACMELetsEncrypt, ACMELetsEncryptStaging:
		case ACMECustom:
			if t.ACMEDirectory == "" {
				add("tls.acmeDirectory", "required", "the https:// directory URL of the ACME CA")
			} else if !validHTTPSURL(t.ACMEDirectory, "https") {
				add("tls.acmeDirectory", "invalid", "an https:// URL without credentials or query")
			}
			if t.ACMECaRoot != "" {
				if err := validateCaRoot(t.ACMECaRoot); err != nil {
					add("tls.acmeCaRoot", "invalid", err.Error())
				}
			}
		default:
			add("tls.acmeCa", "invalid", "letsencrypt, letsencrypt-staging or custom")
		}
	}
	if t.ACMECa != ACMECustom || t.Mode != TLSModeACME {
		if t.ACMEDirectory != "" {
			add("tls.acmeDirectory", "not_allowed", "only with acmeCa custom")
		}
		if t.ACMECaRoot != "" {
			add("tls.acmeCaRoot", "not_allowed", "only with acmeCa custom")
		}
	}
	if t.Mode != TLSModeACME && t.ACMECa != "" && t.ACMECa != ACMELetsEncrypt && t.ACMECa != ACMELetsEncryptStaging && t.ACMECa != ACMECustom {
		add("tls.acmeCa", "invalid", "letsencrypt, letsencrypt-staging or custom")
	}
	if t.Mode == TLSModeExternal {
		if len(t.TrustedProxies) == 0 {
			add("tls.trustedProxies", "required", "addresses (CIDR) of the TLS-terminating proxy")
		}
		if len(t.TrustedProxies) > 20 {
			add("tls.trustedProxies", "too_many", "at most 20 entries")
		}
		for i, p := range t.TrustedProxies {
			if _, err := netip.ParsePrefix(p); err != nil {
				if _, err := netip.ParseAddr(p); err != nil {
					add(fmt.Sprintf("tls.trustedProxies[%d]", i), "invalid", "an IP address or CIDR")
				}
			}
		}
	} else if len(t.TrustedProxies) > 0 {
		add("tls.trustedProxies", "not_allowed", "only with the external TLS mode")
	}
	if s.Proxy.HTTPProxy != "" && !validHTTPSURL(s.Proxy.HTTPProxy, "http", "https") {
		add("proxy.httpProxy", "invalid", "an http:// or https:// URL without credentials")
	} else if s.Proxy.HTTPProxy != "" {
		if u, _ := url.Parse(s.Proxy.HTTPProxy); u != nil && u.Path != "" && u.Path != "/" {
			add("proxy.httpProxy", "invalid", "no path")
		}
	}
	if !noProxyRe.MatchString(s.Proxy.NoProxy) {
		add("proxy.noProxy", "invalid", "a comma-separated list of host names, addresses or CIDRs")
	}
	if !backupTimeRe.MatchString(s.Backup.Time) {
		add("backup.time", "invalid", "HH:MM (UTC)")
	}
	if s.Backup.RetentionDays < 1 || s.Backup.RetentionDays > 3650 {
		add("backup.retentionDays", "out_of_range", "1–3650 days")
	}
	known := map[string]bool{}
	for _, rs := range resourceServices {
		known[rs.Name] = true
		r := s.Resources[rs.Name]
		f := "resources." + rs.Name
		if !memoryRe.MatchString(r.Memory) {
			add(f+".memory", "invalid", "e.g. 512m or 4g")
		} else if memoryMiB(r.Memory) < 64 {
			add(f+".memory", "out_of_range", "at least 64m")
		}
		if r.CPUs < 0.25 || r.CPUs > 64 {
			add(f+".cpus", "out_of_range", "0.25–64")
		}
	}
	for name := range s.Resources {
		if !known[name] {
			add("resources."+name, "not_allowed", "unknown service")
		}
	}
	return ps
}

// ParseSettings decodes a document strictly (unknown fields rejected) and normalises it.
func ParseSettings(raw []byte) (Settings, error) {
	var s Settings
	if err := decodeParams(raw, &s); err != nil {
		return s, err
	}
	s.normalize()
	return s, nil
}

// ---- settings.json: the installed document

// InstalledSettings is config/settings.json.
type InstalledSettings struct {
	Schema    string    `json:"schema"`
	Version   int       `json:"version"`
	Source    string    `json:"source"` // applied | bootstrap
	AppliedAt time.Time `json:"appliedAt"`
	JobID     string    `json:"jobId,omitempty"`
	Settings  Settings  `json:"settings"`
}

const settingsFile = "settings.json"

func readInstalled(configDir string) (*InstalledSettings, error) {
	b, err := os.ReadFile(filepath.Join(configDir, settingsFile))
	if err != nil {
		return nil, err
	}
	var in InstalledSettings
	if err := json.Unmarshal(b, &in); err != nil {
		return nil, fmt.Errorf("%s: %w", settingsFile, err)
	}
	if in.Schema != SettingsSchema {
		return nil, fmt.Errorf("%s: unknown schema %q", settingsFile, in.Schema)
	}
	in.Settings.normalize()
	return &in, nil
}

func installedJSON(in *InstalledSettings) []byte {
	b, _ := json.MarshalIndent(in, "", "  ")
	return append(b, '\n')
}

func writeInstalled(configDir string, in *InstalledSettings) error {
	return fsutil.WriteFileAtomic(filepath.Join(configDir, settingsFile), installedJSON(in), 0o644)
}

// deriveSettings builds the document of an installation that never applied settings, from ultra.env (pre-O3
// installer output): DOMAIN, ACME_EMAIL, TLS_ARG=internal, BACKUP_*, HTTP_PROXY, limits.
func deriveSettings(env map[string]string) Settings {
	s := DefaultSettings()
	s.Site.Domain = strings.ToLower(env["DOMAIN"])
	s.TLS.ACMEEmail = env["ACME_EMAIL"]
	switch {
	case s.Site.Domain == "":
		s.TLS.Mode = TLSModeInternal
	case env["TLS_ARG"] == "internal":
		s.TLS.Mode = TLSModeInternal
	default:
		s.TLS.Mode = TLSModeACME
		s.TLS.ACMECa = ACMELetsEncrypt
		if s.TLS.ACMEEmail == "" && strings.Contains(env["TLS_ARG"], "@") {
			s.TLS.ACMEEmail = env["TLS_ARG"]
		}
	}
	if v := env["BACKUP_AT"]; v != "" {
		s.Backup.Time = v
	}
	if n, err := strconv.Atoi(env["BACKUP_RETENTION_DAYS"]); err == nil && n > 0 {
		s.Backup.RetentionDays = n
	}
	s.Proxy.HTTPProxy = env["HTTP_PROXY"]
	s.Proxy.NoProxy = env["NO_PROXY"]
	for _, rs := range resourceServices {
		r := s.Resources[rs.Name]
		if v := env[rs.Env+"_MEM_LIMIT"]; v != "" {
			r.Memory = strings.ToLower(v)
		}
		if v, err := strconv.ParseFloat(env[rs.Env+"_CPUS"], 64); err == nil && v > 0 {
			r.CPUs = v
		}
		s.Resources[rs.Name] = r
	}
	s.normalize()
	return s
}

// serverIPOf: SERVER_IP, else the address of an IP-mode installation (SITE_ADDRESS=https://<ip>, DEFAULT_SNI=<ip>).
func serverIPOf(env map[string]string) string {
	if ip := env["SERVER_IP"]; net.ParseIP(ip) != nil {
		return ip
	}
	if ip := strings.TrimPrefix(env["SITE_ADDRESS"], "https://"); net.ParseIP(ip) != nil {
		return ip
	}
	if ip := env["DEFAULT_SNI"]; net.ParseIP(ip) != nil {
		return ip
	}
	return ""
}
