package ops

import (
	"bufio"
	"bytes"
	"os"
	"path/filepath"
	"strings"

	"rdlultra.net/agent/internal/fsutil"
)

// ultra.env (/opt/rdlultra/config/ultra.env, rendered by install.sh): KEY=value lines, no secrets. The agent reads it
// for the installed version and image pins (its own environment goes stale after an update) and rewrites only the
// image lines and ULTRA_VERSION during an update (O5), atomically, keeping every other line as it is.

// EnvFile returns the path of ultra.env.
func (s *Service) EnvFile() string { return filepath.Join(s.Cfg.ConfigDir(), "ultra.env") }

// readEnv parses KEY=value lines (comments and blank lines ignored; no quoting, as install.sh writes it).
func readEnv(path string) map[string]string {
	out := map[string]string{}
	b, err := os.ReadFile(path)
	if err != nil {
		return out
	}
	sc := bufio.NewScanner(bytes.NewReader(b))
	sc.Buffer(make([]byte, 64*1024), 1<<20)
	for sc.Scan() {
		l := strings.TrimSpace(sc.Text())
		if l == "" || strings.HasPrefix(l, "#") {
			continue
		}
		if k, v, ok := strings.Cut(l, "="); ok {
			out[strings.TrimSpace(k)] = strings.TrimSpace(v)
		}
	}
	return out
}

// setEnv returns the file content with the given keys replaced (or appended when missing).
func setEnv(content []byte, values map[string]string) []byte {
	lines := strings.Split(strings.TrimRight(string(content), "\n"), "\n")
	done := map[string]bool{}
	for i, l := range lines {
		t := strings.TrimSpace(l)
		if t == "" || strings.HasPrefix(t, "#") {
			continue
		}
		k, _, ok := strings.Cut(t, "=")
		if !ok {
			continue
		}
		k = strings.TrimSpace(k)
		if v, want := values[k]; want {
			lines[i] = k + "=" + v
			done[k] = true
		}
	}
	keys := make([]string, 0, len(values))
	for k := range values {
		if !done[k] {
			keys = append(keys, k)
		}
	}
	sortStrings(keys)
	for _, k := range keys {
		lines = append(lines, k+"="+values[k])
	}
	return []byte(strings.Join(lines, "\n") + "\n")
}

// writeEnvValues rewrites ultra.env with the given keys changed (atomic, mode 0640 as install.sh writes it).
func (s *Service) writeEnvValues(values map[string]string) error {
	b, err := os.ReadFile(s.EnvFile())
	if err != nil {
		return err
	}
	return fsutil.WriteFileAtomic(s.EnvFile(), setEnv(b, values), 0o640)
}

// envValue reads one key of ultra.env, falling back to def.
func (s *Service) envValue(key, def string) string {
	if v := readEnv(s.EnvFile())[key]; v != "" {
		return v
	}
	return def
}

// Version is the installed release (ultra.env, else the agent's environment).
func (s *Service) Version() string { return s.envValue("ULTRA_VERSION", s.Cfg.Version) }

// Channel is the configured release channel.
func (s *Service) Channel() string { return s.envValue("ULTRA_CHANNEL", s.Cfg.Channel) }

// BackupImage is the pinned backup image of the installed release (ultra.env, else ULTRA_BACKUP_IMAGE).
func (s *Service) BackupImage() string { return s.envValue("BACKUP_IMAGE", s.Cfg.BackupImage) }

// MigrateImage is the pinned rdl-sis migration tool image of the installed release (ultra.env, else
// ULTRA_MIGRATE_IMAGE), so update.run switches the import jobs to the new tool without recreating the agent.
func (s *Service) MigrateImage() string { return s.envValue("MIGRATE_IMAGE", s.Cfg.MigrateImage) }

func sortStrings(a []string) {
	for i := 1; i < len(a); i++ {
		for j := i; j > 0 && a[j] < a[j-1]; j-- {
			a[j], a[j-1] = a[j-1], a[j]
		}
	}
}
