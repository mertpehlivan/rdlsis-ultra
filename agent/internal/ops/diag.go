package ops

import (
	"archive/zip"
	"context"
	"crypto/sha256"
	"encoding/hex"
	"encoding/json"
	"errors"
	"fmt"
	"io"
	"os"
	"path/filepath"
	"regexp"
	"strings"
	"time"

	"rdlultra.net/agent/internal/fsutil"
	"rdlultra.net/agent/internal/jobs"
	"rdlultra.net/agent/internal/redact"
	"rdlultra.net/agent/internal/version"
)

type diagParams struct {
	LogLines int `json:"logLines,omitempty"`
}

func validateDiag(raw json.RawMessage) (json.RawMessage, error) {
	var p diagParams
	if err := decodeParams(raw, &p); err != nil {
		return nil, err
	}
	if p.LogLines == 0 {
		p.LogLines = 500
	}
	if p.LogLines < 1 || p.LogLines > 5000 {
		return nil, errors.New("logLines must be between 1 and 5000")
	}
	return json.Marshal(p)
}

// diagConfigFiles is the closed list of configuration files a bundle may contain (relative to the config dir).
// Secrets live in another directory and are never read here.
var diagConfigFiles = []string{"compose.yaml", "ultra.env", "caddy/Caddyfile", "install-state", "release-manifest.json"}

var entrySafeRe = regexp.MustCompile(`[^A-Za-z0-9._-]+`)

// SafeEntryName turns an untrusted name into one path component usable inside the zip.
func SafeEntryName(s string) string {
	s = entrySafeRe.ReplaceAllString(s, "_")
	s = strings.Trim(s, "._")
	if s == "" {
		s = "unnamed"
	}
	if len(s) > 80 {
		s = s[:80]
	}
	return s
}

// zipWriter only accepts clean relative entry names.
type zipWriter struct {
	zw      *zip.Writer
	entries []string
	now     time.Time
}

func (z *zipWriter) add(name string, data []byte) error {
	if _, err := fsutil.SafeJoin("/bundle", name); err != nil || strings.HasSuffix(name, "/") {
		return fmt.Errorf("refusing zip entry %q", name)
	}
	w, err := z.zw.CreateHeader(&zip.FileHeader{Name: name, Method: zip.Deflate, Modified: z.now})
	if err != nil {
		return err
	}
	if _, err := w.Write(data); err != nil {
		return err
	}
	z.entries = append(z.entries, name)
	return nil
}

func (z *zipWriter) addJSON(name string, v any) error {
	b, err := json.MarshalIndent(v, "", "  ")
	if err != nil {
		return err
	}
	return z.add(name, []byte(redact.Text(string(b))))
}

// readConfigFile reads an allow-listed config file without following symlinks.
func readConfigFile(configDir, rel string) ([]byte, error) {
	p, err := fsutil.SafeJoin(configDir, rel)
	if err != nil {
		return nil, err
	}
	st, err := os.Lstat(p)
	if err != nil {
		return nil, err
	}
	if !st.Mode().IsRegular() {
		return nil, fmt.Errorf("%s is not a regular file (symlinks are not followed)", rel)
	}
	if st.Size() > 1<<20 {
		return nil, fmt.Errorf("%s is larger than 1 MiB", rel)
	}
	root, err := os.OpenRoot(configDir) // second line of defence: no escape from configDir
	if err != nil {
		return nil, err
	}
	defer root.Close()
	f, err := root.Open(filepath.FromSlash(rel))
	if err != nil {
		return nil, err
	}
	defer f.Close()
	return io.ReadAll(io.LimitReader(f, 1<<20))
}

var envSecretKeyRe = regexp.MustCompile(`(?i)(password|passwd|secret|token|key|kek|passphrase|credential)`)

// redactEnv drops the values of secret-looking keys entirely, then redacts the rest.
func redactEnv(s string) string {
	lines := strings.Split(s, "\n")
	for i, l := range lines {
		k, _, ok := strings.Cut(l, "=")
		if ok && !strings.HasPrefix(strings.TrimSpace(k), "#") && envSecretKeyRe.MatchString(k) {
			lines[i] = k + "=[REDACTED]"
		}
	}
	return redact.Text(strings.Join(lines, "\n"))
}

// BuildDiagBundle writes the redacted bundle to path and returns the entry names.
func (s *Service) BuildDiagBundle(ctx context.Context, path string, logLines int, logf func(string, ...any)) ([]string, error) {
	f, err := os.OpenFile(path, os.O_WRONLY|os.O_CREATE|os.O_EXCL, 0o600)
	if err != nil {
		return nil, err
	}
	ok := false
	defer func() {
		_ = f.Close()
		if !ok {
			_ = os.Remove(path)
		}
	}()
	z := &zipWriter{zw: zip.NewWriter(f), now: s.Now()}
	add := func(err error) {
		if err != nil {
			logf("warn: %v", err)
		}
	}
	add(z.addJSON("status.json", s.Status(ctx)))
	if bl, err := s.Backups(); err == nil {
		add(z.addJSON("backups.json", bl))
	}
	add(z.addJSON("heartbeat-preview.json", s.HeartbeatPreview(ctx)))
	if s.Engine != nil {
		add(z.addJSON("lock.json", s.Engine.Lock.Current()))
		type jobSummary struct {
			ID, Type, State, Source string
			CreatedAt               time.Time
			Error                   *jobs.Error
		}
		var js []jobSummary
		for _, j := range s.Engine.Store.List(jobs.Filter{Limit: 50}) {
			js = append(js, jobSummary{j.ID, j.Type, string(j.State), j.Source, j.CreatedAt, j.Error})
		}
		add(z.addJSON("jobs.json", js))
	}
	if names, err := s.ServiceNames(ctx); err == nil {
		for _, n := range names {
			var b strings.Builder
			_ = s.ServiceLogs(ctx, n, LogStreamOptions{Tail: logLines}, func(l StreamLine) error {
				fmt.Fprintf(&b, "%s %s %s\n", l.TS, l.Stream, l.Line)
				return nil
			})
			add(z.add("logs/"+SafeEntryName(n)+".log", []byte(b.String())))
		}
	} else {
		logf("warn: services unavailable: %v", err)
	}
	for _, rel := range diagConfigFiles {
		b, err := readConfigFile(s.Cfg.ConfigDir(), rel)
		if err != nil {
			if !errors.Is(err, os.ErrNotExist) {
				logf("warn: skipped config/%s: %v", rel, err)
			}
			continue
		}
		add(z.add("config/"+strings.ReplaceAll(rel, "/", "_"), []byte(redactEnv(string(b)))))
	}
	add(z.addJSON("manifest.json", map[string]any{
		"schema": "rdlultra.diag/v1", "generatedAt": s.Now().UTC(), "agentVersion": version.Version,
		"release": s.Cfg.Version, "entries": z.entries,
		"note": "Redacted automatically. Secrets, database contents and backups are never included.",
	}))
	if err := z.zw.Close(); err != nil {
		return nil, err
	}
	if err := f.Sync(); err != nil {
		return nil, err
	}
	ok = true
	return z.entries, nil
}

func (s *Service) runDiag(ctx context.Context, jc *jobs.JobContext) (any, error) {
	var p diagParams
	_ = jc.Params(&p)
	dir, err := jc.ArtifactDir()
	if err != nil {
		return nil, err
	}
	name := "ultra-diag-" + s.Now().UTC().Format("20060102T150405Z") + ".zip"
	path := filepath.Join(dir, name)
	var entries []string
	if err := jc.Step("collect", func(ctx context.Context) error {
		var err error
		entries, err = s.BuildDiagBundle(ctx, path, p.LogLines, func(f string, a ...any) { jc.Logf("warn", f, a...) })
		return err
	}); err != nil {
		return nil, err
	}
	if err := jc.Step("package", func(context.Context) error {
		sum, err := sha256File(path)
		if err != nil {
			return err
		}
		st, err := os.Stat(path)
		if err != nil {
			return err
		}
		jc.Logf("info", "bundle %s: %d entries, %d bytes, sha256 %s", name, len(entries), st.Size(), sum)
		return jc.SetArtifact(jobs.Artifact{Name: name, Size: st.Size(), SHA256: sum})
	}); err != nil {
		return nil, err
	}
	return map[string]any{"entries": len(entries)}, nil
}

// fileSHA256 is exported for the artifact download header.
func FileSHA256(p string) (string, error) {
	f, err := os.Open(p)
	if err != nil {
		return "", err
	}
	defer f.Close()
	h := sha256.New()
	_, err = io.Copy(h, f)
	return hex.EncodeToString(h.Sum(nil)), err
}
