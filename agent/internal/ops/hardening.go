package ops

import (
	"context"
	"crypto/x509"
	"encoding/json"
	"encoding/pem"
	"errors"
	"fmt"
	"io/fs"
	"net/http"
	"os"
	"path/filepath"
	"sort"
	"strconv"
	"strings"
	"time"

	"rdlultra.net/agent/internal/docker"
	"rdlultra.net/agent/internal/fsutil"
	"rdlultra.net/agent/internal/jobs"
	"rdlultra.net/agent/internal/release"
	"rdlultra.net/agent/internal/version"
)

// Hardening audit (O7, kurulum-yonetimi §8): job hardening.audit checks the installation against the hardening
// rules of the release and reports pass / warn / fail per check with a remediation. The agent checks what it can see
// (files under /opt/rdlultra, containers, images, certificates, backups, keys, retention leftovers); the host facts
// it cannot see from inside its container (sshd, firewall, NTP, listening sockets) are collected by the host CLI
// (`ultra audit`, root) and passed as hostFacts; the API adds the checks over its own data (MFA, setup token,
// offsite, the off-server KEK acknowledgement, erasure ledger copies) and runs the audit daily (OpsHardening).
//
// The result never contains secret values or personal data: file paths below /opt/rdlultra, counts, key ids,
// image references and durations only. Remediation texts are English here (CLI); the panel shows them in tr/en/az
// from packages/i18n by check id.

const (
	HardeningSchema = "rdlultra.hardening/v1"
	HPass           = "pass"
	HWarn           = "warn"
	HFail           = "fail"
	HSkip           = "skip" // not applicable or not measurable (e.g. host facts not supplied)

	// HostFactsMaxAge: host facts older than this are not used (the next `ultra audit` refreshes them).
	HostFactsMaxAge = 8 * 24 * time.Hour
	// DrillMaxAge: a restore drill must have passed within this window (91 days, kurulum-yonetimi §5).
	DrillMaxAge = 91 * 24 * time.Hour
	// KeptVolumeMaxAge: a volume kept before a restore/update must be reviewed and removed within this window.
	KeptVolumeMaxAge = 7 * 24 * time.Hour
)

// HCheck is one check of the audit.
type HCheck struct {
	ID          string         `json:"id"`
	Category    string         `json:"category"`
	Status      string         `json:"status"`
	Summary     string         `json:"summary"`
	Facts       map[string]any `json:"facts,omitempty"`
	Remediation string         `json:"remediation,omitempty"`
}

// HardeningResult is state/hardening/latest.json and the job result.
type HardeningResult struct {
	Schema       string         `json:"schema"`
	At           time.Time      `json:"at"`
	JobID        string         `json:"jobId,omitempty"`
	Version      string         `json:"version"`
	AgentVersion string         `json:"agentVersion"`
	Counts       map[string]int `json:"counts"`
	Checks       []HCheck       `json:"checks"`
	Prune        *PruneReport   `json:"prune"`
	HostFactsAt  *time.Time     `json:"hostFactsAt"`
}

// HostFacts are collected on the host by `ultra audit` (root) — see CollectHostFacts.
type HostFacts struct {
	CollectedAt time.Time `json:"collectedAt"`
	CLIVersion  string    `json:"cliVersion"`
	SSH         struct {
		Present                bool   `json:"present"`
		PermitRootLogin        string `json:"permitRootLogin"`
		PasswordAuthentication string `json:"passwordAuthentication"`
		Port                   int    `json:"port"`
	} `json:"ssh"`
	Firewall struct {
		Tool   string `json:"tool"` // ufw | firewalld | nftables | iptables | none | unknown
		Active bool   `json:"active"`
	} `json:"firewall"`
	NTP struct {
		Known        bool `json:"known"`
		Synchronized bool `json:"synchronized"`
	} `json:"ntp"`
	Listening []HostSocket `json:"listening"`
}

// HostSocket is one listening TCP socket of the host.
type HostSocket struct {
	Addr string `json:"addr"`
	Port int    `json:"port"`
}

type hardeningParams struct {
	HostFacts *HostFacts `json:"hostFacts,omitempty"`
}

func validateHardening(raw json.RawMessage) (json.RawMessage, error) {
	var p hardeningParams
	if err := decodeParams(raw, &p); err != nil {
		return nil, err
	}
	if f := p.HostFacts; f != nil {
		if len(f.Listening) > 4096 {
			return nil, errors.New("hostFacts.listening is too long")
		}
		for _, v := range []string{f.SSH.PermitRootLogin, f.SSH.PasswordAuthentication, f.Firewall.Tool, f.CLIVersion} {
			if len(v) > 64 || strings.ContainsAny(v, "\r\n\x00") {
				return nil, errors.New("hostFacts contains an invalid value")
			}
		}
		for _, l := range f.Listening {
			if len(l.Addr) > 64 || l.Port < 0 || l.Port > 65535 {
				return nil, errors.New("hostFacts.listening contains an invalid socket")
			}
		}
	}
	return json.Marshal(p)
}

func (s *Service) hardeningDir() string { return filepath.Join(s.Cfg.StateDir(), "hardening") }

// LatestHardening returns the last audit result (nil when none ran).
func (s *Service) LatestHardening() *HardeningResult {
	b, err := os.ReadFile(filepath.Join(s.hardeningDir(), "latest.json"))
	if err != nil {
		return nil
	}
	var r HardeningResult
	if json.Unmarshal(b, &r) != nil || r.Schema != HardeningSchema {
		return nil
	}
	return &r
}

func (s *Service) saveHostFacts(f *HostFacts) error {
	if err := fsutil.MkdirPrivate(s.hardeningDir(), 0o700); err != nil {
		return err
	}
	b, _ := json.MarshalIndent(f, "", "  ")
	return fsutil.WriteFileAtomic(filepath.Join(s.hardeningDir(), "host-facts.json"), b, 0o600)
}

func (s *Service) loadHostFacts() *HostFacts {
	b, err := os.ReadFile(filepath.Join(s.hardeningDir(), "host-facts.json"))
	if err != nil {
		return nil
	}
	var f HostFacts
	if json.Unmarshal(b, &f) != nil || s.Now().Sub(f.CollectedAt) > HostFactsMaxAge {
		return nil
	}
	return &f
}

func (s *Service) runHardening(ctx context.Context, jc *jobs.JobContext) (any, error) {
	var p hardeningParams
	_ = jc.Params(&p)
	res := &HardeningResult{Schema: HardeningSchema, JobID: jc.ID(), Version: s.Version(), AgentVersion: version.Version}
	if p.HostFacts != nil {
		f := *p.HostFacts
		if f.CollectedAt.IsZero() || f.CollectedAt.After(s.Now().Add(5*time.Minute)) {
			f.CollectedAt = s.Now().UTC()
		}
		if err := s.saveHostFacts(&f); err != nil {
			jc.Logf("warn", "host facts not stored: %v", err)
		}
	}
	if err := jc.Step("prune", func(context.Context) error {
		res.Prune = s.PruneState()
		for _, e := range res.Prune.Errors {
			jc.Logf("warn", "retention: %s", e)
		}
		jc.Logf("info", "retention removed %d key copies, %d config snapshots, %d secret snapshots",
			len(res.Prune.KeyCopies), len(res.Prune.ConfigSnapshots), len(res.Prune.SecretSnapshots))
		return nil
	}); err != nil {
		return nil, err
	}
	if err := jc.Step("checks", func(ctx context.Context) error {
		res.Checks = s.HardeningChecks(ctx, jc)
		return nil
	}); err != nil {
		return nil, err
	}
	res.At = s.Now().UTC().Truncate(time.Second)
	if f := s.loadHostFacts(); f != nil {
		t := f.CollectedAt
		res.HostFactsAt = &t
	}
	res.Counts = countChecks(res.Checks)
	if err := jc.Step("store", func(context.Context) error {
		if err := fsutil.MkdirPrivate(s.hardeningDir(), 0o700); err != nil {
			return err
		}
		b, _ := json.MarshalIndent(res, "", "  ")
		return fsutil.WriteFileAtomic(filepath.Join(s.hardeningDir(), "latest.json"), b, 0o600)
	}); err != nil {
		return nil, err
	}
	jc.Logf("info", "hardening audit: %d pass, %d warn, %d fail, %d skip", res.Counts[HPass], res.Counts[HWarn], res.Counts[HFail], res.Counts[HSkip])
	return res, nil
}

func countChecks(cs []HCheck) map[string]int {
	out := map[string]int{HPass: 0, HWarn: 0, HFail: 0, HSkip: 0}
	for _, c := range cs {
		out[c.Status]++
	}
	return out
}

// HardeningChecks runs every agent-side check (each one is independent; a check that cannot measure reports skip).
func (s *Service) HardeningChecks(ctx context.Context, jc runner) []HCheck {
	facts := s.loadHostFacts()
	var containers []docker.ContainerJSON
	if cs, err := s.D.ListContainers(ctx, true, LabelProject+"="+s.Cfg.Project); err == nil {
		for _, c := range cs {
			if in, err := s.D.Inspect(ctx, c.ID); err == nil {
				containers = append(containers, *in)
			}
		}
	}
	checks := []HCheck{
		s.checkSecretPermissions(),
		s.checkPublishedPorts(containers),
		s.checkHostPorts(facts),
		s.checkSocketProxyPolicy(),
		s.checkContainerHardening(containers),
		s.checkImagePins(containers),
		s.checkTLS(),
		s.checkHSTS(),
		s.checkBackupFresh(),
		s.checkRestoreDrill(),
		s.checkKekHistory(),
		s.checkKeptVolumes(ctx),
		s.checkSnapshotLeftovers(),
		s.checkClock(ctx, jc, facts),
		s.checkDisk(),
		s.checkAgentVersion(facts),
		s.checkHostActions(containers),
		s.checkSSH(facts),
		s.checkFirewall(facts),
	}
	return checks
}

func hc(id, cat, status, summary, fix string, facts map[string]any) HCheck {
	if status == HPass || status == HSkip {
		fix = ""
	}
	return HCheck{ID: id, Category: cat, Status: status, Summary: summary, Facts: facts, Remediation: fix}
}

// ---- files

// checkSecretPermissions: secrets/ and agent/ (state with snapshots) are root-only (no group/other bits), every
// top-level secret file is 0600 or stricter, every per-service projection directory is closed to group/other
// (its files are 0400/0444 inside a 0500 directory owned by the service uid), the custom private key is 0600.
func (s *Service) checkSecretPermissions() HCheck {
	const id, cat = "secrets_permissions", "files"
	var bad []string
	note := func(p, why string) {
		if r, err := filepath.Rel(s.Cfg.Home, p); err == nil {
			p = filepath.ToSlash(r)
		}
		if len(bad) < 50 {
			bad = append(bad, p+" ("+why+")")
		}
	}
	closed := func(p string, wantRoot bool) {
		st, err := os.Lstat(p)
		if err != nil {
			if !errors.Is(err, os.ErrNotExist) {
				note(p, err.Error())
			}
			return
		}
		if st.Mode()&os.ModeSymlink != 0 {
			note(p, "symlink")
			return
		}
		if st.Mode().Perm()&0o077 != 0 {
			note(p, fmt.Sprintf("mode %04o", st.Mode().Perm()))
		}
		if wantRoot {
			if uid, ok := fileOwner(st); ok && uid != 0 {
				note(p, "owner uid "+strconv.Itoa(uid))
			}
		}
	}
	secrets := s.Cfg.SecretsDir()
	if _, err := os.Stat(secrets); err != nil {
		return hc(id, cat, HSkip, "secrets directory not found", "", nil)
	}
	closed(secrets, true)
	closed(filepath.Join(s.Cfg.Home, "agent"), true)
	closed(s.Cfg.StateDir(), true)
	ents, _ := os.ReadDir(secrets)
	for _, e := range ents {
		p := filepath.Join(secrets, e.Name())
		if e.Name() == "runtime" {
			closed(p, true)
			svcs, _ := os.ReadDir(p)
			for _, sv := range svcs {
				closed(filepath.Join(p, sv.Name()), false)
			}
			continue
		}
		if e.IsDir() {
			_ = filepath.WalkDir(p, func(q string, d fs.DirEntry, err error) error {
				if err == nil {
					closed(q, true)
				}
				return nil
			})
			continue
		}
		closed(p, true)
	}
	closed(filepath.Join(s.Cfg.ConfigDir(), filepath.FromSlash(outCustomKey)), true)
	_ = filepath.WalkDir(s.Cfg.StateDir(), func(q string, d fs.DirEntry, err error) error {
		if err == nil && q != s.Cfg.StateDir() && (d.IsDir() || d.Type().IsRegular()) {
			if st, err := d.Info(); err == nil && st.Mode().Perm()&0o007 != 0 {
				note(q, fmt.Sprintf("mode %04o", st.Mode().Perm()))
			}
		}
		return nil
	})
	if len(bad) > 0 {
		return hc(id, cat, HFail, fmt.Sprintf("%d secret paths are readable beyond root", len(bad)),
			"chmod 0700 /opt/rdlultra/secrets /opt/rdlultra/agent; chmod 0600 the listed files (chown root:root); then run the audit again",
			map[string]any{"paths": bad})
	}
	return hc(id, cat, HPass, "secret files and directories are root-only", "", nil)
}

// ---- network

var allowedPublic = map[string]bool{"80/tcp": true, "443/tcp": true, "443/udp": true}

// checkPublishedPorts: only caddy publishes ports, and only 80/443.
func (s *Service) checkPublishedPorts(cs []docker.ContainerJSON) HCheck {
	const id, cat = "published_ports", "network"
	if cs == nil {
		return hc(id, cat, HSkip, "containers could not be listed", "", nil)
	}
	var bad, ok []string
	for _, c := range cs {
		svc := c.Config.Labels[LabelService]
		for port, binds := range c.NetworkSettings.Ports {
			for _, b := range binds {
				if b.HostPort == "" {
					continue
				}
				desc := fmt.Sprintf("%s %s→%s", svc, hostPortDesc(b), port)
				if svc == "caddy" && allowedPublic[port] && b.HostPort == strings.SplitN(port, "/", 2)[0] {
					ok = append(ok, desc)
					continue
				}
				bad = append(bad, desc)
			}
		}
		for port, binds := range c.HostConfig.PortBindings {
			if _, seen := c.NetworkSettings.Ports[port]; seen || c.State.Running {
				continue
			}
			for _, b := range binds {
				if b.HostPort != "" && !(svc == "caddy" && allowedPublic[port]) {
					bad = append(bad, fmt.Sprintf("%s %s→%s (configured)", svc, hostPortDesc(b), port))
				}
			}
		}
	}
	sort.Strings(bad)
	sort.Strings(ok)
	if len(bad) > 0 {
		return hc(id, cat, HFail, fmt.Sprintf("%d ports are published besides 80/443", len(bad)),
			"remove the extra `ports:` entries (compose.override.yaml or a manual `docker run -p`) and recreate the service; only caddy may publish 80 and 443",
			map[string]any{"ports": bad})
	}
	return hc(id, cat, HPass, "only caddy publishes 80/443", "", map[string]any{"ports": ok})
}

func hostPortDesc(b docker.PortBinding) string {
	ip := b.HostIP
	if ip == "" {
		ip = "0.0.0.0"
	}
	return ip + ":" + b.HostPort
}

// checkHostPorts: listening TCP sockets of the host on non-loopback addresses besides 80/443 and sshd (host facts).
func (s *Service) checkHostPorts(f *HostFacts) HCheck {
	const id, cat = "host_ports", "network"
	if f == nil {
		return hc(id, cat, HSkip, "host facts not collected (run `ultra audit` on the server)", "", nil)
	}
	allowed := map[int]bool{80: true, 443: true}
	if f.SSH.Port > 0 {
		allowed[f.SSH.Port] = true
	} else {
		allowed[22] = true
	}
	var extra []string
	seen := map[string]bool{}
	for _, l := range f.Listening {
		if isLoopback(l.Addr) || allowed[l.Port] {
			continue
		}
		k := l.Addr + ":" + strconv.Itoa(l.Port)
		if !seen[k] {
			seen[k] = true
			extra = append(extra, k)
		}
	}
	sort.Strings(extra)
	if len(extra) > 0 {
		st := HWarn
		if !f.Firewall.Active {
			st = HFail
		}
		return hc(id, cat, st, fmt.Sprintf("%d other TCP ports listen on public addresses", len(extra)),
			"stop the listed services or bind them to 127.0.0.1, and allow only 80, 443 and SSH in the host firewall",
			map[string]any{"sockets": extra, "firewallActive": f.Firewall.Active})
	}
	return hc(id, cat, HPass, "only 80, 443 and SSH listen on public addresses", "", nil)
}

func isLoopback(a string) bool {
	return strings.HasPrefix(a, "127.") || a == "::1" || a == "localhost"
}

// checkSocketProxyPolicy: the installed docker-socket-proxy policy equals the template of the agent's release, and
// the proxy runs with it (it reads the file only at start).
func (s *Service) checkSocketProxyPolicy() HCheck {
	const id, cat = "socket_proxy_policy", "network"
	rel := filepath.Join("socket-proxy", "haproxy.cfg.template")
	inst, err := os.ReadFile(filepath.Join(s.Cfg.ConfigDir(), rel))
	if err != nil {
		return hc(id, cat, HFail, "installed socket proxy policy is missing",
			"reinstall the policy: `sudo ultra config apply` or re-run install.sh for the installed version", nil)
	}
	tmpl, err := os.ReadFile(filepath.Join(s.Cfg.TemplatesDir, rel))
	if err != nil {
		return hc(id, cat, HSkip, "release template not available to compare", "", nil)
	}
	facts := map[string]any{"installedSha256": sha256Hex(inst)[:16], "templateSha256": sha256Hex(tmpl)[:16]}
	if sha256Hex(inst) != sha256Hex(tmpl) {
		return hc(id, cat, HFail, "the socket proxy policy differs from the release template",
			"restore the release policy (re-run install.sh or `ultra update` to the installed version), then `cd /opt/rdlultra/config && docker compose up -d --force-recreate docker-socket-proxy`",
			facts)
	}
	return hc(id, cat, HPass, "socket proxy policy matches the release template", "", facts)
}

// ---- containers

// rootServices may run as uid 0 (documented in compose.prod.yaml: no capabilities except the listed ones).
var rootServices = map[string]bool{"s3": true, "caddy": true, "backup": true, "docker-socket-proxy": true, "ultra-agent": true}

// allowedCaps are the only capabilities added back after cap_drop ALL.
var allowedCaps = map[string]map[string]bool{"caddy": {"NET_BIND_SERVICE": true}, "ultra-agent": {"DAC_OVERRIDE": true}}

func (s *Service) checkContainerHardening(cs []docker.ContainerJSON) HCheck {
	const id, cat = "container_hardening", "containers"
	if cs == nil {
		return hc(id, cat, HSkip, "containers could not be listed", "", nil)
	}
	var bad []string
	n := 0
	for _, c := range cs {
		svc := c.Config.Labels[LabelService]
		if svc == "" || strings.HasPrefix(strings.TrimPrefix(c.Name, "/"), "rdlultra-job-") {
			continue
		}
		n++
		h := c.HostConfig
		if h.Privileged {
			bad = append(bad, svc+": privileged")
		}
		if !h.ReadonlyRootfs {
			bad = append(bad, svc+": writable root filesystem")
		}
		if !containsFold(h.CapDrop, "ALL") {
			bad = append(bad, svc+": capabilities not dropped")
		}
		for _, cp := range h.CapAdd {
			cp = strings.TrimPrefix(strings.ToUpper(cp), "CAP_")
			if !allowedCaps[svc][cp] {
				bad = append(bad, svc+": capability "+cp)
			}
		}
		nnp := false
		for _, o := range h.SecurityOpt {
			if strings.HasPrefix(o, "no-new-privileges") && !strings.HasSuffix(o, "false") {
				nnp = true
			}
		}
		if !nnp {
			bad = append(bad, svc+": no-new-privileges missing")
		}
		if u := strings.SplitN(c.Config.User, ":", 2)[0]; (u == "0" || u == "root") && !rootServices[svc] {
			bad = append(bad, svc+": runs as root")
		}
		if h.NetworkMode == "host" {
			bad = append(bad, svc+": host network")
		}
	}
	sort.Strings(bad)
	if len(bad) > 0 {
		return hc(id, cat, HFail, fmt.Sprintf("%d hardening settings are missing", len(bad)),
			"remove local overrides of compose.yaml (privileged, cap_add, read_only: false, user: root) and recreate the services with `docker compose up -d`",
			map[string]any{"problems": bad})
	}
	return hc(id, cat, HPass, fmt.Sprintf("%d service containers: read-only, no capabilities, no-new-privileges, non-root where possible", n), "", map[string]any{"containers": n})
}

func containsFold(a []string, v string) bool {
	for _, x := range a {
		if strings.EqualFold(x, v) {
			return true
		}
	}
	return false
}

// serviceImageEnv: compose service → its ultra.env image line.
var serviceImageEnv = map[string]string{"postgres": "POSTGRES_IMAGE", "valkey": "VALKEY_IMAGE", "s3": "SEAWEEDFS_IMAGE",
	"api": "API_IMAGE", "web": "WEB_IMAGE", "caddy": "CADDY_IMAGE", "backup": "BACKUP_IMAGE",
	"docker-socket-proxy": "SOCKET_PROXY_IMAGE", "ultra-agent": "AGENT_IMAGE"}

// checkImagePins: every image line of ultra.env is pinned by digest (or a verified local image id after an offline
// install), equals the signed release manifest of the installed version, and the running containers use it.
func (s *Service) checkImagePins(cs []docker.ContainerJSON) HCheck {
	const id, cat = "image_pins", "images"
	env := s.currentEnv()
	var bad []string
	for _, k := range release.Keys() {
		v := env[release.EnvKey[k]]
		if !strings.Contains(v, "@sha256:") && !strings.HasPrefix(v, "sha256:") {
			bad = append(bad, release.EnvKey[k]+" is not pinned by digest")
		}
	}
	m, sigNote := s.installedManifest()
	facts := map[string]any{"signature": sigNote}
	if m != nil {
		facts["manifestVersion"] = m.Version
		for _, k := range release.Keys() {
			im, ok := m.Image(k)
			v := env[release.EnvKey[k]]
			if !ok || v == "" {
				continue
			}
			if strings.HasPrefix(v, "sha256:") {
				if !release.LocalIDMatches(im, s.Arch(), v) {
					bad = append(bad, release.EnvKey[k]+" is not the signed image")
				}
				continue
			}
			if !strings.HasSuffix(v, "@"+im.Digest) {
				bad = append(bad, release.EnvKey[k]+" differs from the signed release manifest")
			}
		}
	}
	for _, c := range cs {
		svc := c.Config.Labels[LabelService]
		key, ok := serviceImageEnv[svc]
		if !ok || !c.State.Running || env[key] == "" {
			continue
		}
		if c.Config.Image != env[key] {
			bad = append(bad, svc+" runs an image other than "+key)
		}
	}
	sort.Strings(bad)
	if len(bad) > 0 {
		return hc(id, cat, HFail, fmt.Sprintf("%d image pinning problems", len(bad)),
			"run `sudo ultra update --version <installed version>` (or re-run install.sh) to restore the signed, digest-pinned images; do not edit *_IMAGE lines by hand",
			mergeFacts(facts, map[string]any{"problems": bad}))
	}
	if m == nil {
		return hc(id, cat, HWarn, "images are pinned by digest; the signed release manifest could not be verified",
			"run update.check (Sistem → Güncellemeler) so the agent caches the signed manifest of the installed version", facts)
	}
	return hc(id, cat, HPass, "every image is pinned by digest and matches the signed release manifest", "", facts)
}

func mergeFacts(a, b map[string]any) map[string]any {
	for k, v := range b {
		a[k] = v
	}
	return a
}

// installedManifest: the verified manifest of the installed version (agent cache / offline bundles, else the copy
// install.sh verified into agent/release/), with a note on how the signature was established.
func (s *Service) installedManifest() (*release.Manifest, string) {
	if m, _, _, err := s.manifestFor(s.Version()); err == nil {
		return m, "verified"
	}
	key, err := s.releaseKey()
	if err != nil {
		return nil, "no release key"
	}
	dir := filepath.Join(s.Cfg.Home, "agent", "release")
	mb, err1 := readCapped(filepath.Join(dir, "release.json"))
	bb, err2 := readCapped(filepath.Join(dir, "release.json.sigstore.json"))
	if err1 != nil || err2 != nil {
		return nil, "manifest not available"
	}
	m, _, err := release.VerifyManifest(mb, bb, key)
	if err != nil {
		return nil, "signature invalid: " + truncate(err.Error(), 120)
	}
	if m.Version != s.Version() {
		return nil, "manifest is for " + m.Version
	}
	return m, "verified"
}

// ---- TLS

func (s *Service) installedTLS() (Settings, bool) {
	in, err := installedSettings(s.Cfg.ConfigDir())
	if err != nil {
		return Settings{}, false
	}
	return in.Settings, true
}

// checkTLS: the certificate in use is valid for at least 30 days (14 = fail); internal mode warns (browsers do not
// trust the internal CA unless its root is distributed); external mode is not measurable here.
func (s *Service) checkTLS() HCheck {
	const id, cat = "tls", "tls"
	st, ok := s.installedTLS()
	if !ok {
		return hc(id, cat, HSkip, "settings unreadable", "", nil)
	}
	facts := map[string]any{"mode": st.TLS.Mode}
	days := func(d int) HCheck {
		facts["daysLeft"] = d
		switch {
		case d < 14:
			return hc(id, cat, HFail, fmt.Sprintf("certificate expires in %d days", d),
				certFix(st.TLS.Mode), facts)
		case d < 30:
			return hc(id, cat, HWarn, fmt.Sprintf("certificate expires in %d days", d), certFix(st.TLS.Mode), facts)
		}
		return hc(id, cat, HPass, fmt.Sprintf("%s certificate valid for %d days", st.TLS.Mode, d), "", facts)
	}
	switch st.TLS.Mode {
	case TLSModeCustom:
		b, err := os.ReadFile(filepath.Join(s.Cfg.ConfigDir(), filepath.FromSlash(outCustomCert)))
		if err != nil {
			return hc(id, cat, HFail, "custom certificate file is missing", certFix(st.TLS.Mode), facts)
		}
		blk, _ := pem.Decode(b)
		if blk == nil {
			return hc(id, cat, HFail, "custom certificate unreadable", certFix(st.TLS.Mode), facts)
		}
		c, err := x509.ParseCertificate(blk.Bytes)
		if err != nil {
			return hc(id, cat, HFail, "custom certificate unreadable", certFix(st.TLS.Mode), facts)
		}
		return days(daysLeft(c.NotAfter, s.Now()))
	case TLSModeACME:
		cs := s.certState()
		if cs == nil {
			return hc(id, cat, HWarn, "no ACME certificate issued yet",
				"check that the domain resolves to this server and ports 80/443 are reachable; see Sistem → Sertifika", facts)
		}
		return days(cs.DaysLeft)
	case TLSModeInternal:
		return hc(id, cat, HWarn, "internal CA: browsers warn unless its root certificate is distributed",
			"distribute the internal root (Sistem → Sertifika → CA kökü) to client devices, or switch to ACME/custom TLS", facts)
	case TLSModeExternal:
		return hc(id, cat, HSkip, "TLS terminates at an external proxy (not measurable here)", "", facts)
	}
	return hc(id, cat, HSkip, "unknown TLS mode", "", facts)
}

func certFix(mode string) string {
	if mode == TLSModeCustom {
		return "upload a renewed certificate (Sistem → Sertifika) and apply the configuration"
	}
	return "check Caddy logs (`ultra logs caddy`): ACME renewal is failing; verify DNS and ports 80/443"
}

// checkHSTS: the rendered Caddyfile sends Strict-Transport-Security.
func (s *Service) checkHSTS() HCheck {
	const id, cat = "hsts", "tls"
	st, ok := s.installedTLS()
	if ok && st.TLS.Mode == TLSModeExternal {
		return hc(id, cat, HSkip, "TLS terminates at an external proxy: set HSTS there", "", nil)
	}
	b, err := os.ReadFile(filepath.Join(s.Cfg.ConfigDir(), filepath.FromSlash(outCaddyfile)))
	if err != nil {
		return hc(id, cat, HFail, "Caddyfile is missing", "apply the configuration (Sistem → Yapılandırma)", nil)
	}
	if !strings.Contains(string(b), "Strict-Transport-Security") {
		return hc(id, cat, HFail, "HSTS header is not configured",
			"restore the managed Caddyfile: apply the configuration again (manual edits are overwritten)", nil)
	}
	return hc(id, cat, HPass, "HSTS is sent (max-age one year)", "", nil)
}

// ---- backup

func (s *Service) checkBackupFresh() HCheck {
	const id, cat = "backup_fresh", "backup"
	sum := s.backupSummary()
	if sum == nil || sum.Latest == "" || sum.LatestAgeSeconds == nil {
		return hc(id, cat, HFail, "no successful backup",
			"run a backup now (`sudo ultra backup` or Sistem → Yedekler) and check the backup service logs", nil)
	}
	age := time.Duration(*sum.LatestAgeSeconds) * time.Second
	facts := map[string]any{"latest": sum.Latest, "ageHours": int(age.Hours()), "rpoOk": sum.RPOOk}
	if sum.WALAgeSeconds != nil {
		facts["walAgeMinutes"] = *sum.WALAgeSeconds / 60
	}
	switch {
	case age > 48*time.Hour:
		return hc(id, cat, HFail, fmt.Sprintf("last backup is %d hours old", int(age.Hours())),
			"check the backup service (`ultra logs backup`) and run a backup now", facts)
	case age > 26*time.Hour || sum.LastFailed || !sum.RPOOk:
		why := fmt.Sprintf("last backup is %d hours old", int(age.Hours()))
		if sum.LastFailed {
			why = "the most recent backup attempt failed"
		} else if !sum.RPOOk {
			why = "WAL archiving is behind the 15-minute RPO"
		}
		return hc(id, cat, HWarn, why, "check the backup service (`ultra logs backup`) and run a backup", facts)
	}
	return hc(id, cat, HPass, fmt.Sprintf("last backup %d hours ago, WAL archiving current", int(age.Hours())), "", facts)
}

// LastDrill is the newest passed restore drill (nil when none).
func (s *Service) LastDrill() *DrillReport {
	ents, _ := os.ReadDir(s.verifyDir())
	var best *DrillReport
	for _, e := range ents {
		if !strings.HasSuffix(e.Name(), ".json") {
			continue
		}
		r := s.loadVerify(strings.TrimSuffix(e.Name(), ".json"))
		if r == nil || r.Drill == nil || !r.Drill.Passed {
			continue
		}
		if best == nil || r.Drill.At.After(best.At) {
			best = r.Drill
		}
	}
	return best
}

func (s *Service) checkRestoreDrill() HCheck {
	const id, cat = "restore_drill", "backup"
	d := s.LastDrill()
	fix := "run a restore drill: Sistem → Yedekler → Doğrula (geri yükleme tatbikatı) on the newest backup"
	if d == nil {
		return hc(id, cat, HFail, "no restore drill has passed", fix, nil)
	}
	age := s.Now().Sub(d.At)
	facts := map[string]any{"at": d.At.UTC().Truncate(time.Second), "ageDays": int(age.Hours() / 24)}
	switch {
	case age > DrillMaxAge:
		return hc(id, cat, HFail, fmt.Sprintf("last passed drill is %d days old (limit 91)", int(age.Hours()/24)), fix, facts)
	case age > DrillMaxAge-14*24*time.Hour:
		return hc(id, cat, HWarn, fmt.Sprintf("last passed drill is %d days old; due within two weeks", int(age.Hours()/24)), fix, facts)
	}
	return hc(id, cat, HPass, fmt.Sprintf("last restore drill passed %d days ago", int(age.Hours()/24)), "", facts)
}

// ---- keys

// checkKekHistory: the current KEK is readable and the history of retired KEKs is sealed with it; whether a copy
// is kept off the server is the administrator's acknowledgement (API check kek_offsite_ack, keyed by these ids).
func (s *Service) checkKekHistory() HCheck {
	const id, cat = "kek_history", "keys"
	k, err := s.readKekFile(fileKek)
	if err != nil {
		return hc(id, cat, HFail, "KEK unreadable", "restore secrets/kek.b64 from the off-server copy (kurulum-yonetimi §6)", nil)
	}
	cur := kekKid(k)
	h, err := s.readKekHistory()
	if err != nil {
		return hc(id, cat, HFail, "KEK history unreadable",
			"restore secrets/kek_history.json from the off-server copy; without it data sealed with retired keys is unreadable",
			map[string]any{"currentKid": cur})
	}
	kids := []string{}
	for _, e := range h.Entries {
		kids = append(kids, e.Kid)
	}
	facts := map[string]any{"currentKid": cur, "historyKids": kids, "historySha256": historyDigest(s)}
	if len(h.Entries) > 0 && h.SealedWith != cur {
		return hc(id, cat, HFail, "KEK history is not sealed with the current KEK",
			"finish or roll back the pending KEK rotation (Sistem → Gizli anahtarlar)", facts)
	}
	if fileExists(s.secretPath(fileKekNext)) && !s.rotationRunning("kek") {
		return hc(id, cat, HWarn, "a staged next KEK is left over from an unfinished rotation",
			"complete the KEK rotation or let its rollback finish (Sistem → Gizli anahtarlar)", facts)
	}
	return hc(id, cat, HPass, fmt.Sprintf("current KEK %s, %d retired keys in the history", cur, len(kids)), "", facts)
}

func historyDigest(s *Service) string {
	b, err := os.ReadFile(s.secretPath(fileKekHistory))
	if err != nil {
		return ""
	}
	return sha256Hex(b)[:16]
}

func (s *Service) rotationRunning(secret string) bool {
	if s.Engine == nil {
		return false
	}
	for _, id := range s.Engine.RunningIDs() {
		if j, ok := s.Engine.Store.Get(id); ok && j.Type == "secret.rotate" {
			var p secretRotateParams
			_ = json.Unmarshal(j.Params, &p)
			if p.Secret == secret {
				return true
			}
		}
	}
	return false
}

// ---- leftovers

// checkKeptVolumes: data volumes kept before a restore or update are a full copy of the database (personal data);
// they must be reviewed and removed (warn while younger than 7 days, then fail).
func (s *Service) checkKeptVolumes(ctx context.Context) HCheck {
	const id, cat = "kept_volumes", "leftovers"
	var vols []docker.Volume
	for _, l := range []string{LabelKeptBeforeRestore, LabelKeptBeforeUpdate} {
		vs, err := s.D.ListVolumes(ctx, l)
		if err != nil {
			return hc(id, cat, HSkip, "volumes could not be listed", "", nil)
		}
		vols = append(vols, vs...)
	}
	if len(vols) == 0 {
		return hc(id, cat, HPass, "no kept data volumes", "", nil)
	}
	st := HWarn
	var names []string
	for _, v := range vols {
		age := time.Duration(0)
		if t, err := time.Parse(time.RFC3339, v.CreatedAt); err == nil {
			age = s.Now().Sub(t)
		}
		if age > KeptVolumeMaxAge {
			st = HFail
		}
		names = append(names, fmt.Sprintf("%s (%d days)", v.Name, int(age.Hours()/24)))
	}
	sort.Strings(names)
	return hc(id, cat, st, fmt.Sprintf("%d data volumes kept before a restore/update", len(vols)),
		"once the restored/updated system is confirmed, remove them: `docker volume rm <name>` (they hold a full copy of the database)",
		map[string]any{"volumes": names})
}

func (s *Service) checkSnapshotLeftovers() HCheck {
	const id, cat = "snapshot_leftovers", "leftovers"
	l := s.Leftovers()
	if n := len(l.KeyCopies) + len(l.SecretSnapshots); n > 0 {
		return hc(id, cat, HFail, fmt.Sprintf("%d snapshot copies of keys or passwords remain after their retention", n),
			"the retention could not remove them: check the agent log (`ultra job <audit job id>`) and remove the listed paths as root",
			map[string]any{"keyCopies": l.KeyCopies, "secretSnapshots": l.SecretSnapshots})
	}
	return hc(id, cat, HPass, "no key or password copies left in snapshots", "", nil)
}

// ---- host

// checkClock compares the server clock with the release site's Date header (one-off container on the egress
// network) and reports the host's NTP state from the host facts.
func (s *Service) checkClock(ctx context.Context, jc runner, f *HostFacts) HCheck {
	const id, cat = "clock", "host"
	facts := map[string]any{}
	if f != nil && f.NTP.Known {
		facts["ntpSynchronized"] = f.NTP.Synchronized
	}
	skew, err := s.clockSkew(ctx, jc)
	if err != nil {
		facts["reference"] = "unavailable"
		if f != nil && f.NTP.Known && !f.NTP.Synchronized {
			return hc(id, cat, HWarn, "NTP is not synchronized", "enable time sync: `timedatectl set-ntp true` (systemd-timesyncd or chrony)", facts)
		}
		if f != nil && f.NTP.Known {
			return hc(id, cat, HPass, "NTP synchronized (no external reference reachable)", "", facts)
		}
		return hc(id, cat, HSkip, "clock not measurable (no reference reachable, no host facts)", "", facts)
	}
	facts["skewSeconds"] = int(skew.Round(time.Second).Seconds())
	abs := skew
	if abs < 0 {
		abs = -abs
	}
	fix := "enable time sync: `timedatectl set-ntp true` (systemd-timesyncd or chrony); TOTP and certificates depend on it"
	switch {
	case abs > 60*time.Second:
		return hc(id, cat, HFail, fmt.Sprintf("clock is off by %ds", int(abs.Seconds())), fix, facts)
	case abs > 5*time.Second || (f != nil && f.NTP.Known && !f.NTP.Synchronized):
		return hc(id, cat, HWarn, fmt.Sprintf("clock is off by %ds or NTP is not synchronized", int(abs.Seconds())), fix, facts)
	}
	return hc(id, cat, HPass, fmt.Sprintf("clock within %ds of the release site", int(abs.Seconds())), "", facts)
}

// clockSkew = local - reference (the release site's Date header, corrected by half the round trip).
func (s *Service) clockSkew(ctx context.Context, jc runner) (time.Duration, error) {
	if s.Cfg.ReleasesURL == "" || s.BackupImage() == "" {
		return 0, errors.New("no reference")
	}
	script := `curl -sSI --max-time 10 "$BASE/" 2>/dev/null | tr -d '\r' | sed -n 's/^[Dd]ate: //p' | head -n 1`
	env := append([]string{"BASE=" + s.Cfg.ReleasesURL}, s.proxyEnv()...)
	spec := docker.CreateSpec{Image: s.BackupImage(), Entrypoint: []string{"/bin/sh", "-c", script, "clock"}, User: "65534:65534",
		Env: env, NetworkMode: s.Cfg.EgressNetwork, MemoryBytes: 64 << 20}
	cctx, cancel := context.WithTimeout(ctx, 45*time.Second)
	defer cancel()
	var out []string
	t0 := s.Now()
	if err := s.runTool(cctx, jc, "clock", spec, &out, nil); err != nil {
		return 0, err
	}
	t1 := s.Now()
	for _, l := range out {
		if ref, err := http.ParseTime(strings.TrimSpace(l)); err == nil {
			// the container start dominates the round trip; take the end minus a second as the local reading
			local := t1.Add(-time.Second)
			if local.Before(t0) {
				local = t0
			}
			return local.Sub(ref), nil
		}
	}
	return 0, errors.New("no Date header")
}

func (s *Service) checkDisk() HCheck {
	const id, cat = "disk", "host"
	d, err := diskUsage(s.Cfg.Home)
	if err != nil {
		return hc(id, cat, HSkip, "disk usage not measurable", "", nil)
	}
	free := 100 - d.UsedPercent
	facts := map[string]any{"freePercent": int(free), "freeGiB": d.FreeBytes >> 30}
	fix := "free space: remove old kept volumes and images (`docker image prune`), lower backup retention or grow the disk"
	switch {
	case free < 10:
		return hc(id, cat, HFail, fmt.Sprintf("only %d%% disk space free", int(free)), fix, facts)
	case free < 20:
		return hc(id, cat, HWarn, fmt.Sprintf("%d%% disk space free", int(free)), fix, facts)
	}
	return hc(id, cat, HPass, fmt.Sprintf("%d%% disk space free", int(free)), "", facts)
}

// checkAgentVersion: the running agent (and the host CLI, from the host facts) belongs to the installed release.
func (s *Service) checkAgentVersion(f *HostFacts) HCheck {
	const id, cat = "agent_version", "agent"
	facts := map[string]any{"installed": s.Version(), "agent": version.Version}
	if f != nil && f.CLIVersion != "" {
		facts["cli"] = f.CLIVersion
	}
	if version.Version != s.Version() && version.Version != "dev" {
		return hc(id, cat, HFail, fmt.Sprintf("agent %s runs, release %s is installed", version.Version, s.Version()),
			"recreate the agent with the installed image: `cd /opt/rdlultra/config && docker compose up -d ultra-agent`", facts)
	}
	if f != nil && f.CLIVersion != "" && f.CLIVersion != version.Version {
		return hc(id, cat, HWarn, fmt.Sprintf("host CLI %s differs from agent %s", f.CLIVersion, version.Version),
			"reinstall the host CLI: `docker cp $(docker compose ps -q ultra-agent):/usr/local/bin/ultra-agent /usr/local/bin/ultra`", facts)
	}
	return hc(id, cat, HPass, "agent matches the installed release", "", facts)
}

// checkHostActions: actions an update left for root on the host (agent-protocol §7: a changed socket proxy policy
// or image) that are still pending — the proxy has not been recreated since.
func (s *Service) checkHostActions(cs []docker.ContainerJSON) HCheck {
	const id, cat = "host_actions", "agent"
	last := s.lastUpdate()
	if last == nil {
		return hc(id, cat, HPass, "no update has run", "", nil)
	}
	st := s.loadUpdateState(last.JobID)
	if st == nil || len(st.HostActions) == 0 {
		return hc(id, cat, HPass, "no pending host actions", "", nil)
	}
	var proxy *docker.ContainerJSON
	for i := range cs {
		if cs[i].Config.Labels[LabelService] == "docker-socket-proxy" {
			proxy = &cs[i]
		}
	}
	var pending []string
	for _, a := range st.HostActions {
		switch a {
		case "socket-proxy-policy":
			started := time.Time{}
			if proxy != nil {
				started, _ = time.Parse(time.RFC3339Nano, proxy.State.StartedAt)
			}
			if proxy == nil || !started.After(last.At) {
				pending = append(pending, a)
			}
		case "socket-proxy-image":
			if proxy == nil || proxy.Config.Image != s.currentEnv()["SOCKET_PROXY_IMAGE"] {
				pending = append(pending, a)
			}
		default:
			pending = append(pending, a)
		}
	}
	if len(pending) > 0 {
		return hc(id, cat, HFail, fmt.Sprintf("%d host actions of update %s are pending", len(pending), last.JobID),
			"as root on the server: `cd /opt/rdlultra/config && docker compose up -d --force-recreate docker-socket-proxy`",
			map[string]any{"actions": pending, "job": last.JobID})
	}
	return hc(id, cat, HPass, "host actions of the last update are done", "", nil)
}

func (s *Service) checkSSH(f *HostFacts) HCheck {
	const id, cat = "ssh", "host"
	if f == nil {
		return hc(id, cat, HSkip, "host facts not collected (run `ultra audit` on the server)", "", nil)
	}
	if !f.SSH.Present {
		return hc(id, cat, HPass, "no SSH server", "", nil)
	}
	facts := map[string]any{"permitRootLogin": f.SSH.PermitRootLogin, "passwordAuthentication": f.SSH.PasswordAuthentication, "port": f.SSH.Port}
	var bad []string
	if p := strings.ToLower(f.SSH.PermitRootLogin); p == "yes" {
		bad = append(bad, "root login with password allowed")
	}
	if strings.ToLower(f.SSH.PasswordAuthentication) == "yes" {
		bad = append(bad, "password authentication enabled")
	}
	if len(bad) > 0 {
		st := HWarn
		if strings.ToLower(f.SSH.PermitRootLogin) == "yes" {
			st = HFail
		}
		return hc(id, cat, st, strings.Join(bad, "; "),
			"in /etc/ssh/sshd_config set `PermitRootLogin prohibit-password` (or no) and `PasswordAuthentication no` after installing SSH keys; `systemctl reload ssh`",
			facts)
	}
	return hc(id, cat, HPass, "SSH: key-only, no root password login", "", facts)
}

func (s *Service) checkFirewall(f *HostFacts) HCheck {
	const id, cat = "firewall", "host"
	if f == nil {
		return hc(id, cat, HSkip, "host facts not collected (run `ultra audit` on the server)", "", nil)
	}
	facts := map[string]any{"tool": f.Firewall.Tool, "active": f.Firewall.Active}
	if !f.Firewall.Active {
		return hc(id, cat, HWarn, "no active host firewall",
			"enable a firewall allowing only SSH, 80 and 443 (e.g. `ufw allow OpenSSH && ufw allow 80,443/tcp && ufw allow 443/udp && ufw enable`); note Docker-published ports bypass ufw, which is why only caddy publishes",
			facts)
	}
	return hc(id, cat, HPass, "host firewall active ("+f.Firewall.Tool+")", "", facts)
}
