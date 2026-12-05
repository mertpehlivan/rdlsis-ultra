package ops

import (
	"context"
	"crypto"
	"crypto/ecdsa"
	"crypto/ed25519"
	"crypto/elliptic"
	"crypto/rsa"
	"crypto/sha256"
	"crypto/x509"
	"encoding/hex"
	"encoding/json"
	"encoding/pem"
	"errors"
	"fmt"
	"os"
	"path/filepath"
	"sort"
	"strings"
	"time"

	"rdlultra.net/agent/internal/docker"
	"rdlultra.net/agent/internal/fsutil"
	"rdlultra.net/agent/internal/jobs"
	"rdlultra.net/agent/internal/redact"
)

// Certificates (O6, agent-protocol §5.6).
//
// cert.upload (POST /v1/certs/upload) validates a certificate chain + private key and stages them in the agent's
// certificate store on the host (secrets/certs/<sha256 of the leaf>/: chain.pem, key.pem 0600, meta.json; the
// secrets directory is root-only 0700). Nothing of the live site changes. The settings document then refers to the
// staged certificate by its fingerprint (tls.mode "custom", tls.customCertSha256) and config.apply renders it into
// the managed outputs caddy/tls/custom.crt + custom.key (0600) with the usual snapshot, health gate and rollback.
// The private key is never returned, logged, put into the settings document, the API's database or an export.
//
// cert.status (GET /v1/certs) probes the certificate the site really serves (through Caddy, from a throw-away
// container on the frontend network) for every site name: issuer, validity, SANs, fingerprint and whether the chain
// verifies (system roots + the configured CA root).

const (
	outCustomCert   = "caddy/tls/custom.crt"
	outCustomKey    = "caddy/tls/custom.key"
	outCustomCaRoot = "caddy/tls/custom-ca-root.pem"

	maxCertPEM = 64 << 10
	maxKeyPEM  = 16 << 10
	// certStoreKeep: staged certificates kept besides the one in use (older ones are pruned on upload).
	certStoreKeep = 5
	// certExpiresSoon: a warning at upload below this many days of validity.
	certExpiresSoon = 30
)

// CertProblem is one finding of a certificate validation (code is stable, detail is English).
type CertProblem struct {
	Code   string `json:"code"`
	Detail string `json:"detail"`
}

// CertInfo describes a certificate (leaf) and its key; never contains key material.
type CertInfo struct {
	Sha256      string    `json:"sha256"`
	Subject     string    `json:"subject"`
	Issuer      string    `json:"issuer"`
	Serial      string    `json:"serial"`
	NotBefore   time.Time `json:"notBefore"`
	NotAfter    time.Time `json:"notAfter"`
	DaysLeft    int       `json:"daysLeft"`
	SANs        []string  `json:"sans"`
	KeyType     string    `json:"keyType"`
	KeyBits     int       `json:"keyBits"`
	ChainLength int       `json:"chainLength"`
	SelfSigned  bool      `json:"selfSigned"`
	UploadedAt  time.Time `json:"uploadedAt,omitzero"`
}

// CertUploadResult answers cert.upload.
type CertUploadResult struct {
	OK       bool          `json:"ok"`
	Problems []CertProblem `json:"problems"`
	Warnings []CertProblem `json:"warnings"`
	Cert     *CertInfo     `json:"cert"`
	Domains  []string      `json:"domains"`
}

type certUploadRequest struct {
	CertPem   string   `json:"certPem"`
	KeyPem    string   `json:"keyPem"`
	CaRootPem string   `json:"caRootPem"`
	Domains   []string `json:"domains"`
}

// certBundle is a validated chain (leaf first) and its key.
type certBundle struct {
	Chain []*x509.Certificate
	Key   crypto.Signer
	Info  CertInfo
}

func leafFingerprint(c *x509.Certificate) string {
	sum := sha256.Sum256(c.Raw)
	return hex.EncodeToString(sum[:])
}

func keyDescription(pub any) (string, int) {
	switch k := pub.(type) {
	case *rsa.PublicKey:
		return "RSA", k.N.BitLen()
	case *ecdsa.PublicKey:
		return "ECDSA", k.Curve.Params().BitSize
	case ed25519.PublicKey:
		return "Ed25519", 256
	}
	return "unknown", 0
}

func describeCert(chain []*x509.Certificate, now time.Time) CertInfo {
	c := chain[0]
	kt, kb := keyDescription(c.PublicKey)
	sans := append([]string{}, c.DNSNames...)
	for _, ip := range c.IPAddresses {
		sans = append(sans, ip.String())
	}
	return CertInfo{Sha256: leafFingerprint(c), Subject: c.Subject.String(), Issuer: c.Issuer.String(),
		Serial: c.SerialNumber.Text(16), NotBefore: c.NotBefore.UTC(), NotAfter: c.NotAfter.UTC(),
		DaysLeft: daysLeft(c.NotAfter, now), SANs: sans, KeyType: kt, KeyBits: kb, ChainLength: len(chain),
		SelfSigned: c.CheckSignatureFrom(c) == nil && c.Subject.String() == c.Issuer.String()}
}

func daysLeft(notAfter, now time.Time) int {
	d := notAfter.Sub(now)
	if d < 0 {
		return -int((-d).Hours()/24) - 1
	}
	return int(d.Hours() / 24)
}

// parseCertChain reads every CERTIFICATE block (anything else, e.g. a key pasted into the certificate field, is an
// error: the key must never be stored as "certificate").
func parseCertChain(text string) ([]*x509.Certificate, *CertProblem) {
	if strings.TrimSpace(text) == "" {
		return nil, &CertProblem{"cert_missing", "no certificate given"}
	}
	if len(text) > maxCertPEM {
		return nil, &CertProblem{"too_large", "the certificate chain is larger than 64 KiB"}
	}
	rest := []byte(text)
	var out []*x509.Certificate
	for {
		var b *pem.Block
		b, rest = pem.Decode(rest)
		if b == nil {
			break
		}
		if b.Type != "CERTIFICATE" {
			return nil, &CertProblem{"cert_invalid", fmt.Sprintf("PEM block %q is not a certificate", b.Type)}
		}
		c, err := x509.ParseCertificate(b.Bytes)
		if err != nil {
			return nil, &CertProblem{"cert_invalid", fmt.Sprintf("certificate %d: %v", len(out)+1, err)}
		}
		out = append(out, c)
	}
	if len(out) == 0 || strings.TrimSpace(string(rest)) != "" {
		return nil, &CertProblem{"cert_invalid", "not a PEM certificate chain"}
	}
	if len(out) > 10 {
		return nil, &CertProblem{"chain_order", "more than 10 certificates in the chain"}
	}
	return out, nil
}

// parsePrivateKey reads one unencrypted PEM private key (PKCS#8, PKCS#1 RSA or SEC 1 EC).
func parsePrivateKey(text string) (crypto.Signer, *CertProblem) {
	if strings.TrimSpace(text) == "" {
		return nil, &CertProblem{"key_missing", "no private key given"}
	}
	if len(text) > maxKeyPEM {
		return nil, &CertProblem{"too_large", "the private key is larger than 16 KiB"}
	}
	b, rest := pem.Decode([]byte(text))
	if b == nil {
		return nil, &CertProblem{"key_invalid", "not a PEM private key"}
	}
	if b.Type == "ENCRYPTED PRIVATE KEY" || b.Headers["Proc-Type"] != "" {
		return nil, &CertProblem{"key_encrypted", "the private key is protected with a passphrase; upload it unencrypted"}
	}
	if strings.TrimSpace(string(rest)) != "" {
		return nil, &CertProblem{"key_invalid", "more than one PEM block in the private key field"}
	}
	var key any
	var err error
	switch b.Type {
	case "PRIVATE KEY":
		key, err = x509.ParsePKCS8PrivateKey(b.Bytes)
	case "RSA PRIVATE KEY":
		key, err = x509.ParsePKCS1PrivateKey(b.Bytes)
	case "EC PRIVATE KEY":
		key, err = x509.ParseECPrivateKey(b.Bytes)
	default:
		return nil, &CertProblem{"key_invalid", fmt.Sprintf("PEM block %q is not a private key", b.Type)}
	}
	if err != nil {
		return nil, &CertProblem{"key_invalid", "the private key cannot be parsed"}
	}
	s, ok := key.(crypto.Signer)
	if !ok {
		return nil, &CertProblem{"key_unsupported", "unsupported private key type"}
	}
	return s, nil
}

// checkKeyStrength: RSA 2048–8192 bits, ECDSA P-256/P-384 (what browsers accept); Ed25519 certificates are not
// accepted by browsers.
func checkKeyStrength(pub any) *CertProblem {
	switch k := pub.(type) {
	case *rsa.PublicKey:
		if k.N.BitLen() < 2048 {
			return &CertProblem{"key_weak", fmt.Sprintf("RSA key of %d bits (at least 2048)", k.N.BitLen())}
		}
		if k.N.BitLen() > 8192 {
			return &CertProblem{"key_unsupported", fmt.Sprintf("RSA key of %d bits (at most 8192)", k.N.BitLen())}
		}
	case *ecdsa.PublicKey:
		if k.Curve != elliptic.P256() && k.Curve != elliptic.P384() {
			return &CertProblem{"key_unsupported", "ECDSA curve " + k.Curve.Params().Name + " (P-256 or P-384)"}
		}
	default:
		kt, _ := keyDescription(pub)
		return &CertProblem{"key_unsupported", kt + " keys are not accepted by browsers (RSA or ECDSA P-256/P-384)"}
	}
	return nil
}

// systemRoots is the trust store used for the "chain verifies" check (the agent image carries the CA bundle).
var systemRoots = func() *x509.CertPool {
	p, err := x509.SystemCertPool()
	if err != nil || p == nil {
		return x509.NewCertPool()
	}
	return p
}

// validateBundle checks a certificate chain and key for the given site names. Problems block the upload (and an
// apply); warnings do not. caRoot (optional PEM) is added to the roots of the trust check.
func validateBundle(certPEM, keyPEM, caRoot string, domains []string, now time.Time) (*certBundle, []CertProblem, []CertProblem) {
	problems, warnings := []CertProblem{}, []CertProblem{}
	chain, p := parseCertChain(certPEM)
	if p != nil {
		problems = append(problems, *p)
	}
	key, kp := parsePrivateKey(keyPEM)
	if kp != nil {
		problems = append(problems, *kp)
	}
	var roots *x509.CertPool
	if strings.TrimSpace(caRoot) != "" {
		if err := validateCaRoot(caRoot); err != nil {
			problems = append(problems, CertProblem{"ca_root_invalid", err.Error()})
		} else {
			roots = systemRoots()
			roots.AppendCertsFromPEM([]byte(caRoot))
		}
	}
	if chain == nil {
		return nil, problems, warnings
	}
	leaf := chain[0]
	b := &certBundle{Chain: chain, Key: key, Info: describeCert(chain, now)}
	if pp := checkKeyStrength(leaf.PublicKey); pp != nil {
		problems = append(problems, *pp)
	}
	if key != nil {
		type equaler interface{ Equal(crypto.PublicKey) bool }
		if e, ok := leaf.PublicKey.(equaler); !ok || !e.Equal(key.Public()) {
			problems = append(problems, CertProblem{"key_mismatch", "the private key does not belong to the certificate"})
		}
	}
	for i := 0; i+1 < len(chain); i++ {
		if err := chain[i].CheckSignatureFrom(chain[i+1]); err != nil {
			problems = append(problems, CertProblem{"chain_order", fmt.Sprintf(
				"certificate %d (%s) is not issued by certificate %d (%s); order the chain leaf first, then each issuer",
				i+1, chain[i].Subject.CommonName, i+2, chain[i+1].Subject.CommonName)})
			break
		}
	}
	if leaf.IsCA {
		problems = append(problems, CertProblem{"not_server_cert", "the first certificate is a CA certificate, not the site certificate"})
	} else if len(leaf.ExtKeyUsage) > 0 && !hasServerAuth(leaf.ExtKeyUsage) {
		problems = append(problems, CertProblem{"not_server_cert", "the certificate is not valid for TLS server authentication (extended key usage)"})
	}
	for i, c := range chain {
		who := "the certificate"
		if i > 0 {
			who = fmt.Sprintf("chain certificate %d (%s)", i+1, c.Subject.CommonName)
		}
		switch {
		case now.After(c.NotAfter):
			problems = append(problems, CertProblem{"cert_expired", fmt.Sprintf("%s expired on %s", who, c.NotAfter.UTC().Format(time.RFC3339))})
		case now.Before(c.NotBefore):
			problems = append(problems, CertProblem{"cert_not_yet_valid", fmt.Sprintf("%s is valid from %s", who, c.NotBefore.UTC().Format(time.RFC3339))})
		}
	}
	var missing []string
	for _, d := range domains {
		if d != "" && leaf.VerifyHostname(d) != nil {
			missing = append(missing, d)
		}
	}
	if len(missing) > 0 {
		problems = append(problems, CertProblem{"san_mismatch", "the certificate does not cover: " + strings.Join(missing, ", ")})
	}
	if b.Info.SelfSigned {
		warnings = append(warnings, CertProblem{"self_signed", "the certificate is self-signed"})
	}
	if roots == nil {
		roots = systemRoots()
	}
	inter := x509.NewCertPool()
	for _, c := range chain[1:] {
		inter.AddCert(c)
	}
	if _, err := leaf.Verify(x509.VerifyOptions{Roots: roots, Intermediates: inter, CurrentTime: now,
		KeyUsages: []x509.ExtKeyUsage{x509.ExtKeyUsageServerAuth}}); err != nil {
		warnings = append(warnings, CertProblem{"chain_untrusted", "the chain does not verify against the public roots or the given CA root: " +
			err.Error() + " — the site check of the apply would fail; add the CA root"})
	}
	if left := leaf.NotAfter.Sub(now); left > 0 && left < certExpiresSoon*24*time.Hour {
		warnings = append(warnings, CertProblem{"expires_soon", fmt.Sprintf("the certificate expires in %d days", daysLeft(leaf.NotAfter, now))})
	}
	return b, problems, warnings
}

func hasServerAuth(us []x509.ExtKeyUsage) bool {
	for _, u := range us {
		if u == x509.ExtKeyUsageServerAuth || u == x509.ExtKeyUsageAny {
			return true
		}
	}
	return false
}

// ---- certificate store (host only)

// certStoreDir: <home>/secrets/certs (root-only). configDir is <home>/config.
func certStoreDir(configDir string) string {
	return filepath.Join(filepath.Dir(filepath.Clean(configDir)), "secrets", "certs")
}

func chainPEM(chain []*x509.Certificate) []byte {
	var b []byte
	for _, c := range chain {
		b = append(b, pem.EncodeToMemory(&pem.Block{Type: "CERTIFICATE", Bytes: c.Raw})...)
	}
	return b
}

// storeBundle writes a validated bundle into the store (key first, 0600; meta last = the entry is complete).
func storeBundle(configDir string, b *certBundle, now time.Time) error {
	der, err := x509.MarshalPKCS8PrivateKey(b.Key)
	if err != nil {
		return err
	}
	root := certStoreDir(configDir)
	dir := filepath.Join(root, b.Info.Sha256)
	if err := fsutil.MkdirPrivate(root, 0o700); err != nil {
		return err
	}
	if err := fsutil.MkdirPrivate(dir, 0o700); err != nil {
		return err
	}
	if err := fsutil.WriteSecret(filepath.Join(dir, "key.pem"), pem.EncodeToMemory(&pem.Block{Type: "PRIVATE KEY", Bytes: der})); err != nil {
		return err
	}
	if err := fsutil.WriteFileAtomic(filepath.Join(dir, "chain.pem"), chainPEM(b.Chain), 0o600); err != nil {
		return err
	}
	info := b.Info
	info.UploadedAt = now.UTC() // full precision: the store is pruned by upload order
	meta, _ := json.MarshalIndent(info, "", "  ")
	return fsutil.WriteFileAtomic(filepath.Join(dir, "meta.json"), meta, 0o600)
}

// loadStored reads a store entry (nil, nil when it does not exist).
func loadStored(configDir, sha string) (chain, key []byte, err error) {
	if !sha256HexRe.MatchString(sha) {
		return nil, nil, fmt.Errorf("invalid fingerprint")
	}
	dir := filepath.Join(certStoreDir(configDir), sha)
	if _, err := os.Stat(filepath.Join(dir, "meta.json")); errors.Is(err, os.ErrNotExist) {
		return nil, nil, nil
	}
	if chain, err = os.ReadFile(filepath.Join(dir, "chain.pem")); err != nil {
		return nil, nil, err
	}
	if key, err = os.ReadFile(filepath.Join(dir, "key.pem")); err != nil {
		return nil, nil, err
	}
	return chain, key, nil
}

func readStoredInfo(configDir, sha string) *CertInfo {
	b, err := os.ReadFile(filepath.Join(certStoreDir(configDir), sha, "meta.json"))
	if err != nil {
		return nil
	}
	var in CertInfo
	if json.Unmarshal(b, &in) != nil {
		return nil
	}
	return &in
}

// pruneStore keeps the newest certStoreKeep entries and every fingerprint in keep.
func pruneStore(configDir string, keep map[string]bool) {
	root := certStoreDir(configDir)
	ents, err := os.ReadDir(root)
	if err != nil {
		return
	}
	type ent struct {
		name string
		at   time.Time
	}
	var all []ent
	for _, e := range ents {
		if !e.IsDir() || !sha256HexRe.MatchString(e.Name()) {
			continue
		}
		at := time.Time{}
		if in := readStoredInfo(configDir, e.Name()); in != nil {
			at = in.UploadedAt
		}
		all = append(all, ent{e.Name(), at})
	}
	sort.Slice(all, func(i, j int) bool { return all[i].at.After(all[j].at) })
	for i, e := range all {
		if i < certStoreKeep || keep[e.name] {
			continue
		}
		_ = os.RemoveAll(filepath.Join(root, e.name))
	}
}

// siteNames: the names a certificate must cover (domain + additional names).
func siteNames(st Settings) []string {
	if st.Site.Domain == "" {
		return []string{}
	}
	return append([]string{st.Site.Domain}, st.Site.AdditionalDomains...)
}

// UploadCert answers POST /v1/certs/upload: validate, then stage in the store. domains default to the installed
// site names. A *jobs.CodedError with code invalid_params is a 400.
func (s *Service) UploadCert(body []byte) (*CertUploadResult, error) {
	var req certUploadRequest
	if err := decodeParams(body, &req); err != nil {
		return nil, &jobs.CodedError{Code: "invalid_params", Err: err}
	}
	dir := s.Cfg.ConfigDir()
	domains := []string{}
	for _, d := range req.Domains {
		d = strings.TrimSuffix(strings.ToLower(strings.TrimSpace(d)), ".")
		if d == "" {
			continue
		}
		if !validDomain(d) || len(domains) >= 11 {
			return nil, &jobs.CodedError{Code: "invalid_params", Err: fmt.Errorf("domains: %q is not a DNS name (at most 11 names)", d)}
		}
		domains = append(domains, d)
	}
	in, _ := installedSettings(dir)
	if len(req.Domains) == 0 && in != nil {
		domains = siteNames(in.Settings)
	}
	b, problems, warnings := validateBundle(req.CertPem, req.KeyPem, req.CaRootPem, domains, s.Now())
	res := &CertUploadResult{Problems: problems, Warnings: warnings, Domains: domains}
	if b != nil {
		info := b.Info
		res.Cert = &info
	}
	if len(problems) > 0 || b == nil || b.Key == nil {
		return res, nil
	}
	if err := storeBundle(dir, b, s.Now()); err != nil {
		return nil, fmt.Errorf("certificate store: %w", err)
	}
	keep := map[string]bool{b.Info.Sha256: true}
	if in != nil && in.Settings.TLS.CustomCertSha256 != "" {
		keep[in.Settings.TLS.CustomCertSha256] = true
	}
	pruneStore(dir, keep)
	res.OK = true
	return res, nil
}

// customOutputs renders the custom-mode files from the store (re-validated for the settings' names).
func customOutputs(configDir string, st Settings, now time.Time) (cert, key []byte, problems []SettingsProblem, err error) {
	chain, k, err := loadStored(configDir, st.TLS.CustomCertSha256)
	if err != nil {
		return nil, nil, nil, err
	}
	if chain == nil {
		return nil, nil, []SettingsProblem{{Field: "tls.customCertSha256", Code: "not_found",
			Detail: "no uploaded certificate with this fingerprint; upload it again"}}, nil
	}
	_, ps, _ := validateBundle(string(chain), string(k), st.TLS.CustomCaRoot, siteNames(st), now)
	for _, p := range ps {
		problems = append(problems, SettingsProblem{Field: "tls.customCertSha256", Code: p.Code, Detail: p.Detail})
	}
	return chain, k, problems, nil
}

// ---- cert.status: probe of the served certificates

// CertTarget is the served certificate of one site name.
type CertTarget struct {
	Name        string      `json:"name"`
	Kind        string      `json:"kind"` // domain | additional | ip
	OK          bool        `json:"ok"`
	Error       string      `json:"error"`
	Leaf        *CertInfo   `json:"leaf"`
	Chain       []ChainCert `json:"chain"`
	ChainOK     bool        `json:"chainOk"`
	ChainDetail string      `json:"chainDetail"`
	NameOK      bool        `json:"nameOk"`
}

// ChainCert is one certificate the server sent after the leaf.
type ChainCert struct {
	Subject  string    `json:"subject"`
	Issuer   string    `json:"issuer"`
	NotAfter time.Time `json:"notAfter"`
}

// CertStatus answers GET /v1/certs.
type CertStatus struct {
	CheckedAt time.Time    `json:"checkedAt"`
	Mode      string       `json:"mode"`
	Targets   []CertTarget `json:"targets"`
	Installed *CertInfo    `json:"installed"`
	ACME      ACMEState    `json:"acme"`
}

// ACMEState: stuck = an ACME certificate that should have been renewed already (Caddy renews when a third of
// the lifetime is left, ~30 days for 90-day certificates) or a served certificate that is not from the CA.
type ACMEState struct {
	Stuck  bool   `json:"stuck"`
	Detail string `json:"detail"`
}

// acmeStuckDays: an ACME certificate with fewer days left is considered not renewing.
const acmeStuckDays = 20

// certProbeScript prints, per target, a header line and the PEM chain the server sent plus openssl's verification.
const certProbeScript = `set -u
printf '%s\n' "$TARGETS" | while IFS='|' read -r name kind port cafile; do
  [ -n "$name" ] || continue
  echo "@@target|$name|$kind"
  ca=""
  [ -n "$cafile" ] && [ -f "$cafile" ] && ca="-CAfile $cafile"
  sni="-servername $name"
  [ "$kind" = ip ] && sni=""
  # shellcheck disable=SC2086
  out=$(timeout 20 openssl s_client -connect "caddy:$port" $sni -showcerts $ca </dev/null 2>/tmp/err)
  printf '%s\n' "$out" | sed -n '/-----BEGIN CERTIFICATE-----/,/-----END CERTIFICATE-----/p'
  v=$(printf '%s\n' "$out" | sed -n 's/^ *Verify return code: //p' | tail -n 1)
  [ -n "$v" ] || v="no answer: $(head -c 200 /tmp/err | tr '\n|' '  ')"
  echo "@@verify|$v"
done`

type certProbeTarget struct{ Name, Kind, CaFile string }

func certProbeTargets(st Settings, serverIP string) []certProbeTarget {
	var ts []certProbeTarget
	ca := ""
	switch {
	case st.TLS.Mode == TLSModeCustom && st.TLS.CustomCaRoot != "":
		ca = "/c/tls/custom-ca-root.pem"
	case st.TLS.Mode == TLSModeACME && st.TLS.ACMECa == ACMECustom && st.TLS.ACMECaRoot != "":
		ca = "/c/acme-ca-root.pem"
	}
	if st.TLS.Mode != TLSModeExternal && st.Site.Domain != "" {
		ts = append(ts, certProbeTarget{st.Site.Domain, "domain", ca})
		for _, a := range st.Site.AdditionalDomains {
			ts = append(ts, certProbeTarget{a, "additional", ca})
		}
	}
	if (st.Site.Domain == "" || st.Site.IPAccess) && serverIP != "" {
		ts = append(ts, certProbeTarget{serverIP, "ip", ""})
	}
	return ts
}

// parseCertProbe turns the probe output into targets.
func parseCertProbe(lines []string, now time.Time) []CertTarget {
	var out []CertTarget
	var cur *CertTarget
	var pemBuf strings.Builder
	flush := func(verify string) {
		if cur == nil {
			return
		}
		chain, perr := parseCertChain(pemBuf.String())
		switch {
		case perr != nil:
			cur.Error = "no certificate received: " + verify
		default:
			info := describeCert(chain, now)
			cur.Leaf = &info
			for _, c := range chain[1:] {
				cur.Chain = append(cur.Chain, ChainCert{Subject: c.Subject.String(), Issuer: c.Issuer.String(), NotAfter: c.NotAfter.UTC()})
			}
			cur.NameOK = chain[0].VerifyHostname(cur.Name) == nil
			cur.ChainOK = strings.HasPrefix(verify, "0 ")
			cur.ChainDetail = verify
			cur.OK = cur.NameOK && cur.ChainOK && now.Before(chain[0].NotAfter)
		}
		if cur.Chain == nil {
			cur.Chain = []ChainCert{}
		}
		out = append(out, *cur)
		cur = nil
		pemBuf.Reset()
	}
	for _, l := range lines {
		switch {
		case strings.HasPrefix(l, "@@target|"):
			parts := strings.SplitN(l, "|", 3)
			if len(parts) == 3 {
				cur = &CertTarget{Name: parts[1], Kind: parts[2]}
			}
		case strings.HasPrefix(l, "@@verify|"):
			flush(redact.Line(strings.TrimPrefix(l, "@@verify|")))
		case cur != nil:
			pemBuf.WriteString(l + "\n")
		}
	}
	return out
}

// CertStatusNow probes the served certificates (synchronous, ≤ 60 s).
func (s *Service) CertStatusNow(ctx context.Context) (*CertStatus, error) {
	dir := s.Cfg.ConfigDir()
	in, err := installedSettings(dir)
	if err != nil {
		return nil, err
	}
	st := in.Settings
	now := s.Now()
	res := &CertStatus{CheckedAt: now.UTC().Truncate(time.Second), Mode: st.TLS.Mode, Targets: []CertTarget{}}
	if st.TLS.Mode == TLSModeCustom {
		res.Installed = readStoredInfo(dir, st.TLS.CustomCertSha256)
		if res.Installed != nil {
			res.Installed.DaysLeft = daysLeft(res.Installed.NotAfter, now)
		}
	}
	ts := certProbeTargets(st, serverIPOf(readEnv(s.EnvFile())))
	if len(ts) > 0 {
		var lines []string
		for _, t := range ts {
			lines = append(lines, strings.Join([]string{t.Name, t.Kind, "443", t.CaFile}, "|"))
		}
		spec := s.toolSpec(rootUser, s.Cfg.FrontendNetwork, certProbeScript,
			docker.Mount{Type: "bind", Source: filepath.ToSlash(filepath.Join(dir, "caddy")), Target: "/c", ReadOnly: true})
		spec.Env = []string{"TARGETS=" + strings.Join(lines, "\n")}
		cctx, cancel := context.WithTimeout(ctx, time.Duration(len(ts))*25*time.Second+30*time.Second)
		defer cancel()
		var out []string
		if err := s.runTool(cctx, queryRunner{id: "certs-" + randHex(4)}, "certprobe", spec, &out, nil); err != nil {
			return nil, err
		}
		res.Targets = parseCertProbe(out, now)
	}
	if st.TLS.Mode == TLSModeACME {
		for _, t := range res.Targets {
			if t.Kind == "ip" {
				continue
			}
			switch {
			case t.Leaf == nil:
				res.ACME = ACMEState{Stuck: true, Detail: t.Name + ": no certificate served"}
			case t.Leaf.DaysLeft < acmeStuckDays:
				res.ACME = ACMEState{Stuck: true, Detail: fmt.Sprintf("%s: %d days left, renewal is overdue", t.Name, t.Leaf.DaysLeft)}
			case !t.NameOK:
				res.ACME = ACMEState{Stuck: true, Detail: t.Name + ": the served certificate does not cover the name (not yet issued?)"}
			}
			if res.ACME.Stuck {
				break
			}
		}
	}
	return res, nil
}
