package ops

import (
	"archive/tar"
	"compress/gzip"
	"context"
	"crypto/rand"
	"encoding/hex"
	"encoding/json"
	"errors"
	"fmt"
	"io"
	"log/slog"
	"os"
	"path"
	"path/filepath"
	"regexp"
	"runtime"
	"sort"
	"strings"
	"sync"
	"time"

	"rdlultra.net/agent/internal/docker"
	"rdlultra.net/agent/internal/fsutil"
	"rdlultra.net/agent/internal/jobs"
	"rdlultra.net/agent/internal/release"
)

// update.check (agent-protocol §5, kurulum-yonetimi §6): signed release manifests from the release site (online) or
// from offline bundles the operator puts into /opt/rdlultra/updates. Nothing is ever cached, offered or run unless
// its manifest verified against the release public key (K29); images are later run only by the digests (online) or
// content-addressed image ids (offline) that manifest names.
//
// The agent has no network egress: the two small files (manifest + Sigstore bundle, ≤ 1 MiB each) are fetched by a
// one-off container of the backup image on the egress network and verified here. Verified manifests are cached in
// agent/state/updates/releases/ (re-verified on every read).

// UpdateCheck is the answer of GET /v1/updates.
type UpdateCheck struct {
	Current     string           `json:"current"`
	Channel     string           `json:"channel"`
	Arch        string           `json:"arch"`
	CheckedAt   *time.Time       `json:"checkedAt"`
	CheckError  *jobs.Error      `json:"checkError"`
	Available   []UpdateRelease  `json:"available"`
	Latest      *UpdateRelease   `json:"latest"`
	Offline     []OfflineBundle  `json:"offline"`
	Checks      []PreCheck       `json:"checks"`
	LastUpdate  *UpdateRecord    `json:"lastUpdate"`
	Rollback    RollbackOffer    `json:"rollback"`
	ReleasesURL string           `json:"releasesUrl"`
	Running     *RunningUpdateID `json:"running"`
}

// RunningUpdateID names an update or rollback job in progress.
type RunningUpdateID struct {
	JobID string `json:"jobId"`
	Type  string `json:"type"`
}

// UpdateRelease is one verified release newer than the installed one.
type UpdateRelease struct {
	Version          string                 `json:"version"`
	Channel          string                 `json:"channel"`
	ReleasedAt       string                 `json:"releasedAt"`
	MinFromVersion   string                 `json:"minFromVersion"`
	Eligible         bool                   `json:"eligible"`
	IneligibleReason string                 `json:"ineligibleReason,omitempty"`
	Patch            bool                   `json:"patch"`
	Changelog        release.Notes          `json:"changelog"`
	MigrationNotes   release.Notes          `json:"migrationNotes"`
	Images           map[string]string      `json:"images"`
	Changed          []string               `json:"changed"`
	Signature        *release.SignatureInfo `json:"signature"`
	Source           string                 `json:"source"` // online | offline
	Bundle           string                 `json:"bundle,omitempty"`
}

// OfflineBundle is a file in the updates directory.
type OfflineBundle struct {
	File    string `json:"file"`
	Size    int64  `json:"size"`
	Version string `json:"version,omitempty"`
	Valid   bool   `json:"valid"`
	Error   string `json:"error,omitempty"`
}

// PreCheck is one update pre-condition (shown in the panel before an update is started).
type PreCheck struct {
	Name   string `json:"name"`
	OK     bool   `json:"ok"`
	Detail string `json:"detail,omitempty"`
}

// RollbackOffer: manual rollback to the version before the last successful update (7 days).
type RollbackOffer struct {
	Available bool       `json:"available"`
	ToVersion string     `json:"toVersion,omitempty"`
	FromJob   string     `json:"fromJob,omitempty"`
	Until     *time.Time `json:"until,omitempty"`
	Mode      string     `json:"mode,omitempty"` // images | data
	Reason    string     `json:"reason,omitempty"`
}

const (
	rollbackWindow = 7 * 24 * time.Hour
	maxBundles     = 20
)

var checkMu sync.Mutex

func (s *Service) updatesStateDir() string { return filepath.Join(s.Cfg.StateDir(), "updates") }
func (s *Service) releaseCacheDir() string { return filepath.Join(s.updatesStateDir(), "releases") }

// Arch is the Docker platform architecture of this host.
func (s *Service) Arch() string { return runtime.GOARCH }

func (s *Service) releaseKey() ([]byte, error) {
	b, err := os.ReadFile(s.Cfg.ReleaseKey)
	if err != nil || len(b) == 0 {
		return nil, &jobs.CodedError{Code: "not_configured", Err: fmt.Errorf("release public key %s is not readable", s.Cfg.ReleaseKey)}
	}
	return b, nil
}

type checkRecord struct {
	CheckedAt  time.Time   `json:"checkedAt"`
	CheckError *jobs.Error `json:"checkError"`
}

// CheckUpdates answers update.check. refresh fetches the channel manifest (and version's manifest when given) from
// the release site first; otherwise the cached, verified manifests and the offline bundles are evaluated.
func (s *Service) CheckUpdates(ctx context.Context, refresh bool, channel, version string) (*UpdateCheck, error) {
	checkMu.Lock()
	defer checkMu.Unlock()
	if channel == "" {
		channel = s.Channel()
	}
	if channel != "stable" && channel != "lts" {
		return nil, &jobs.CodedError{Code: "invalid_params", Err: errors.New("channel must be stable or lts")}
	}
	if version != "" && !release.IsSemver(version) {
		return nil, &jobs.CodedError{Code: "invalid_params", Err: errors.New("version must be X.Y.Z")}
	}
	key, err := s.releaseKey()
	if err != nil {
		return nil, err
	}
	recPath := filepath.Join(s.updatesStateDir(), "check-"+channel+".json")
	if refresh {
		rec := checkRecord{CheckedAt: s.Now().UTC().Truncate(time.Second)}
		paths := []string{"channels/" + channel + ".json"}
		if version != "" {
			paths = append(paths, "releases/"+version+".json")
		}
		for _, p := range paths {
			if err := s.fetchManifest(ctx, p, key); err != nil {
				code := "unreachable"
				var ce *jobs.CodedError
				if errors.As(err, &ce) {
					code = ce.Code
				} else if errors.Is(err, release.ErrSignature) {
					code = "signature_invalid"
				}
				rec.CheckError = &jobs.Error{Code: code, Detail: err.Error()}
				slog.Warn("update check failed", "path", p, "err", err)
				break
			}
		}
		_ = fsutil.MkdirPrivate(s.updatesStateDir(), 0o700)
		b, _ := json.Marshal(rec)
		_ = fsutil.WriteFileAtomic(recPath, b, 0o600)
	}
	out := &UpdateCheck{Current: s.Version(), Channel: channel, Arch: s.Arch(), Available: []UpdateRelease{},
		Offline: []OfflineBundle{}, ReleasesURL: s.Cfg.ReleasesURL}
	if b, err := os.ReadFile(recPath); err == nil {
		var rec checkRecord
		if json.Unmarshal(b, &rec) == nil {
			t := rec.CheckedAt
			out.CheckedAt, out.CheckError = &t, rec.CheckError
		}
	}
	cur := s.currentEnv()
	seen := map[string]bool{}
	for _, c := range s.cachedManifests(key) {
		if release.Compare(c.m.Version, out.Current) <= 0 && release.IsSemver(out.Current) {
			continue
		}
		if c.m.Channel != channel && version != c.m.Version {
			continue
		}
		seen[c.m.Version] = true
		out.Available = append(out.Available, s.describe(c.m, c.sig, "online", "", cur))
	}
	for _, b := range s.scanBundles(key) {
		out.Offline = append(out.Offline, b.info)
		if !b.info.Valid || b.m == nil || seen[b.m.Version] || (release.IsSemver(out.Current) && release.Compare(b.m.Version, out.Current) <= 0) {
			continue
		}
		seen[b.m.Version] = true
		out.Available = append(out.Available, s.describe(b.m, b.sig, "offline", b.info.File, cur))
	}
	sort.Slice(out.Available, func(i, j int) bool { return release.Compare(out.Available[i].Version, out.Available[j].Version) > 0 })
	for i := range out.Available {
		if out.Available[i].Eligible {
			out.Latest = &out.Available[i]
			break
		}
	}
	if out.Latest == nil && len(out.Available) > 0 {
		out.Latest = &out.Available[0]
	}
	out.Checks = s.preChecks(ctx, "")
	out.LastUpdate = s.lastUpdate()
	out.Rollback = s.rollbackOffer()
	if s.Engine != nil {
		for _, id := range s.Engine.RunningIDs() {
			if j, ok := s.Engine.Store.Get(id); ok && (j.Type == "update.run" || j.Type == "update.rollback") {
				out.Running = &RunningUpdateID{JobID: j.ID, Type: j.Type}
			}
		}
	}
	return out, nil
}

// describe turns a verified manifest into the panel's view.
func (s *Service) describe(m *release.Manifest, sig *release.SignatureInfo, source, bundle string, cur map[string]string) UpdateRelease {
	ok, reason := release.Eligibility(s.Version(), m, s.Arch())
	r := UpdateRelease{Version: m.Version, Channel: m.Channel, ReleasedAt: m.ReleasedAt, MinFromVersion: m.MinFromVersion,
		Eligible: ok, IneligibleReason: reason, Patch: release.IsPatch(s.Version(), m.Version), Changelog: m.Changelog,
		MigrationNotes: m.MigrationNotes, Images: map[string]string{}, Changed: []string{}, Signature: sig, Source: source, Bundle: bundle}
	for _, k := range release.Keys() {
		im, _ := m.Image(k)
		r.Images[k] = im.Digest
		if !strings.Contains(cur[release.EnvKey[k]], im.Digest) {
			r.Changed = append(r.Changed, k)
		}
	}
	return r
}

func (s *Service) currentEnv() map[string]string { return readEnv(s.EnvFile()) }

type cachedRelease struct {
	m   *release.Manifest
	sig *release.SignatureInfo
	raw []byte
}

// cachedManifests re-verifies every cached manifest (a tampered cache file is dropped).
func (s *Service) cachedManifests(key []byte) []cachedRelease {
	var out []cachedRelease
	entries, _ := os.ReadDir(s.releaseCacheDir())
	for _, e := range entries {
		n := e.Name()
		if !strings.HasSuffix(n, ".json") || strings.HasSuffix(n, ".sigstore.json") {
			continue
		}
		mb, err1 := os.ReadFile(filepath.Join(s.releaseCacheDir(), n))
		bb, err2 := os.ReadFile(filepath.Join(s.releaseCacheDir(), n+".sigstore.json"))
		if err1 != nil || err2 != nil {
			continue
		}
		m, sig, err := release.VerifyManifest(mb, bb, key)
		if err != nil || n != m.Version+".json" {
			slog.Warn("dropping cached release manifest that no longer verifies", "file", n, "err", err)
			_ = os.Remove(filepath.Join(s.releaseCacheDir(), n))
			_ = os.Remove(filepath.Join(s.releaseCacheDir(), n+".sigstore.json"))
			continue
		}
		out = append(out, cachedRelease{m: m, sig: sig, raw: mb})
	}
	return out
}

// manifestFor returns a verified manifest of version (cache or offline bundle).
func (s *Service) manifestFor(version string) (*release.Manifest, *release.SignatureInfo, string, error) {
	key, err := s.releaseKey()
	if err != nil {
		return nil, nil, "", err
	}
	for _, c := range s.cachedManifests(key) {
		if c.m.Version == version {
			return c.m, c.sig, "", nil
		}
	}
	for _, b := range s.scanBundles(key) {
		if b.info.Valid && b.m != nil && b.m.Version == version {
			return b.m, b.sig, b.info.File, nil
		}
	}
	return nil, nil, "", &jobs.CodedError{Code: "release_unknown", Err: fmt.Errorf("no verified release manifest for %s (run update.check first)", version)}
}

func randHex(n int) string {
	b := make([]byte, n)
	_, _ = rand.Read(b)
	return hex.EncodeToString(b)
}

// queryRunner lets a query (not a job) run a one-off container.
type queryRunner struct{ id string }

func (q queryRunner) ID() string { return q.id }
func (q queryRunner) Logf(level, format string, args ...any) {
	slog.Info("update.check", "level", level, "msg", fmt.Sprintf(format, args...))
}
func (q queryRunner) Beat() {}

var releasePathRe = regexp.MustCompile(`^(channels/(stable|lts)|releases/[0-9]+\.[0-9]+\.[0-9]+)\.json$`)

// fetchManifest downloads <path> and <path>.sigstore.json into a fresh directory (one-off container on the egress
// network, 1 MiB cap), verifies them and caches the manifest under its version.
func (s *Service) fetchManifest(ctx context.Context, p string, key []byte) error {
	if !releasePathRe.MatchString(p) {
		return fmt.Errorf("invalid release path %q", p)
	}
	img := s.BackupImage()
	if img == "" {
		return &jobs.CodedError{Code: "not_configured", Err: errors.New("BACKUP_IMAGE is not set")}
	}
	dir := filepath.Join(s.updatesStateDir(), "download", randHex(8))
	if err := fsutil.MkdirPrivate(dir, 0o700); err != nil {
		return err
	}
	defer os.RemoveAll(dir)
	proto := "=https"
	if s.Cfg.ReleasesAllowHTTP {
		proto = "=http,https"
	}
	script := `set -eu
get() {
  if command -v curl >/dev/null 2>&1; then
    curl -fsS --max-filesize 1048576 --max-time 30 --proto "$PROTO" -o "$2" "$1"
  else
    wget -q -T 30 -O "$2" "$1"
  fi
  [ "$(wc -c < "$2")" -le 1048576 ] || { echo "$1 is larger than 1 MiB" >&2; exit 3; }
}
get "$BASE/$REL" /out/m.json
get "$BASE/$REL.sigstore.json" /out/m.sig`
	env := []string{"BASE=" + s.Cfg.ReleasesURL, "REL=" + p, "PROTO=" + proto}
	env = append(env, s.proxyEnv()...)
	spec := docker.CreateSpec{
		Image: img, Entrypoint: []string{"/bin/sh", "-c", script, "fetch"}, User: rootUser, Env: env,
		Mounts:      []docker.Mount{{Type: "bind", Source: filepath.ToSlash(dir), Target: "/out"}},
		NetworkMode: s.Cfg.EgressNetwork, MemoryBytes: 256 << 20,
	}
	cctx, cancel := context.WithTimeout(ctx, 90*time.Second)
	defer cancel()
	if err := s.runTool(cctx, queryRunner{id: "check-" + randHex(4)}, "fetch", spec, nil, nil); err != nil {
		return fmt.Errorf("download of %s/%s failed: %w", s.Cfg.ReleasesURL, p, err)
	}
	mb, err := readCapped(filepath.Join(dir, "m.json"))
	if err != nil {
		return err
	}
	bb, err := readCapped(filepath.Join(dir, "m.sig"))
	if err != nil {
		return err
	}
	m, _, err := release.VerifyManifest(mb, bb, key)
	if err != nil {
		return err
	}
	if strings.HasPrefix(p, "releases/") && p != "releases/"+m.Version+".json" {
		return &jobs.CodedError{Code: "signature_invalid", Err: fmt.Errorf("%s contains the manifest of %s", p, m.Version)}
	}
	if strings.HasPrefix(p, "channels/") && "channels/"+m.Channel+".json" != p {
		return &jobs.CodedError{Code: "signature_invalid", Err: fmt.Errorf("%s contains a %s manifest", p, m.Channel)}
	}
	if err := fsutil.MkdirPrivate(s.releaseCacheDir(), 0o700); err != nil {
		return err
	}
	if err := fsutil.WriteFileAtomic(filepath.Join(s.releaseCacheDir(), m.Version+".json.sigstore.json"), bb, 0o600); err != nil {
		return err
	}
	return fsutil.WriteFileAtomic(filepath.Join(s.releaseCacheDir(), m.Version+".json"), mb, 0o600)
}

func readCapped(p string) ([]byte, error) {
	f, err := os.Open(p)
	if err != nil {
		return nil, err
	}
	defer f.Close()
	b, err := io.ReadAll(io.LimitReader(f, release.MaxManifestBytes+1))
	if err != nil {
		return nil, err
	}
	if len(b) > release.MaxManifestBytes {
		return nil, errors.New("file larger than 1 MiB")
	}
	return b, nil
}

// ---- offline bundles (infra/release/make-offline-bundle.sh: images.tar, release.json(.sigstore.json), cosign)

type bundleScan struct {
	info OfflineBundle
	m    *release.Manifest
	sig  *release.SignatureInfo
	key  string
}

var (
	bundleMu    sync.Mutex
	bundleCache = map[string]bundleScan{}
)

// scanBundles lists the offline bundles (verified once per file name, size and modification time).
func (s *Service) scanBundles(key []byte) []bundleScan {
	entries, err := os.ReadDir(s.Cfg.UpdatesDir)
	if err != nil {
		return nil
	}
	var out []bundleScan
	for _, e := range entries {
		n := e.Name()
		if !e.Type().IsRegular() || !(strings.HasSuffix(n, ".tar.gz") || strings.HasSuffix(n, ".tgz") || strings.HasSuffix(n, ".tar")) {
			continue
		}
		if len(out) >= maxBundles {
			break
		}
		fi, err := e.Info()
		if err != nil {
			continue
		}
		ck := fmt.Sprintf("%s|%d|%d|%x", n, fi.Size(), fi.ModTime().UnixNano(), key[:min(len(key), 16)])
		bundleMu.Lock()
		c, ok := bundleCache[ck]
		bundleMu.Unlock()
		if !ok {
			c = bundleScan{info: OfflineBundle{File: n, Size: fi.Size()}, key: ck}
			mb, bb, err := readBundleManifest(filepath.Join(s.Cfg.UpdatesDir, n))
			if err == nil {
				c.m, c.sig, err = release.VerifyManifest(mb, bb, key)
			}
			if err != nil {
				c.info.Error = err.Error()
				c.m = nil
			} else {
				c.info.Valid, c.info.Version = true, c.m.Version
			}
			bundleMu.Lock()
			bundleCache[ck] = c
			bundleMu.Unlock()
		}
		out = append(out, c)
	}
	return out
}

// bundleReader iterates the entries of a bundle (gzip or plain tar) with the same safety rules as install.sh:
// regular files and directories only, no absolute paths, no "..", at most 10000 entries.
func bundleReader(p string, fn func(name string, r io.Reader) (stop bool, err error)) error {
	f, err := os.Open(p)
	if err != nil {
		return err
	}
	defer f.Close()
	var r io.Reader = f
	if !strings.HasSuffix(p, ".tar") {
		gz, err := gzip.NewReader(f)
		if err != nil {
			return fmt.Errorf("not a gzip archive: %w", err)
		}
		defer gz.Close()
		r = gz
	}
	tr := tar.NewReader(r)
	for n := 0; ; n++ {
		h, err := tr.Next()
		if errors.Is(err, io.EOF) {
			return nil
		}
		if err != nil {
			return fmt.Errorf("bundle is not a valid tar archive: %w", err)
		}
		if n >= 10000 {
			return errors.New("bundle has too many entries")
		}
		name := strings.TrimPrefix(h.Name, "./")
		if strings.HasPrefix(name, "/") || strings.Contains("/"+name+"/", "/../") {
			return fmt.Errorf("unsafe path in bundle: %s", h.Name)
		}
		switch h.Typeflag {
		case tar.TypeDir:
			continue
		case tar.TypeReg:
		default:
			return fmt.Errorf("entry type not allowed in bundle: %s", h.Name)
		}
		stop, err := fn(path.Clean(name), tr)
		if err != nil || stop {
			return err
		}
	}
}

func readBundleManifest(p string) (manifest, bundle []byte, err error) {
	err = bundleReader(p, func(name string, r io.Reader) (bool, error) {
		switch name {
		case "release.json", "release.json.sigstore.json":
			b, err := io.ReadAll(io.LimitReader(r, release.MaxManifestBytes+1))
			if err != nil {
				return true, err
			}
			if len(b) > release.MaxManifestBytes {
				return true, fmt.Errorf("%s larger than 1 MiB", name)
			}
			if name == "release.json" {
				manifest = b
			} else {
				bundle = b
			}
		}
		return manifest != nil && bundle != nil, nil
	})
	if err == nil && (manifest == nil || bundle == nil) {
		err = errors.New("bundle has no release.json and release.json.sigstore.json")
	}
	return manifest, bundle, err
}

// ---- pre-checks

// preChecks evaluates the conditions an update needs (self: the job asking, excluded from the running-job check).
func (s *Service) preChecks(ctx context.Context, self string) []PreCheck {
	var out []PreCheck
	// last backup
	if bl, err := s.Backups(); err != nil || len(bl.Backups) == 0 {
		out = append(out, PreCheck{Name: "last_backup", OK: false, Detail: "no backup found"})
	} else {
		b := bl.Backups[0]
		// the newest backup must not have failed (nightly backups of the fallback scheduler are "unverified" until checked)
		out = append(out, PreCheck{Name: "last_backup", OK: b.Status == "valid" || b.Status == "unverified", Detail: b.ID + " " + b.Status})
	}
	// disk: a new backup (≈ the last one × 1.3) + images and headroom (UpdateDiskBase) on the installation disk
	need := s.UpdateDiskBase
	if bl, err := s.Backups(); err == nil {
		for _, b := range bl.Backups {
			if b.Status == "valid" {
				need += uint64(float64(b.SizeBytes) * 1.3)
				break
			}
		}
	}
	if du, err := diskUsage(s.Cfg.Home); err == nil {
		out = append(out, PreCheck{Name: "disk", OK: du.FreeBytes >= need, Detail: fmt.Sprintf("%d MiB free, %d MiB needed", du.FreeBytes>>20, need>>20)})
	} else {
		out = append(out, PreCheck{Name: "disk", OK: false, Detail: err.Error()})
	}
	// other jobs and the operations lock
	busy := []string{}
	if s.Engine != nil {
		for _, id := range s.Engine.RunningIDs() {
			if id != self {
				if j, ok := s.Engine.Store.Get(id); ok {
					busy = append(busy, j.Type+" "+id)
				}
			}
		}
		if v := s.Engine.Lock.Current(); v != nil && v.JobID != self {
			busy = append(busy, "lock "+v.Type+" "+v.JobID)
		}
	}
	out = append(out, PreCheck{Name: "no_running_jobs", OK: len(busy) == 0, Detail: strings.Join(busy, ", ")})
	// Docker reachable
	err := s.D.Ping(ctx)
	out = append(out, PreCheck{Name: "docker", OK: err == nil, Detail: errString(err)})
	return out
}

func errString(err error) string {
	if err == nil {
		return ""
	}
	return err.Error()
}

// proxyEnv: the outbound proxy of the settings (HTTP_PROXY / NO_PROXY in ultra.env, read at use) for the agent's
// own downloads (release check, offsite copy); the proxy is used for https too.
func (s *Service) proxyEnv() []string {
	var env []string
	if p := s.envValue("HTTPS_PROXY", s.envValue("HTTP_PROXY", "")); p != "" {
		env = append(env, "HTTPS_PROXY="+p, "https_proxy="+p, "HTTP_PROXY="+p, "http_proxy="+p)
	}
	if v := s.envValue("NO_PROXY", ""); v != "" {
		env = append(env, "NO_PROXY="+v, "no_proxy="+v)
	}
	return env
}
