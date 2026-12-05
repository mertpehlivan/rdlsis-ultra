//go:build unix

package ops

import (
	"os"
	"path/filepath"
	"syscall"
	"testing"
)

// The host CLI runs with umask 077: the unpacked backup must still be group-readable (0750/0640) for the restore,
// which reads it as group 70 (lab finding: pgdata/ stayed 0700 and the restore's extract step was denied).
func TestUnpackMigrationBackupModesUnderUmask077(t *testing.T) {
	src := newTenv(t)
	const pass = "umask test passphrase"
	p := buildPackage(t, src, pass, "1.4.0", nil)
	home := t.TempDir()
	for _, d := range []string{"secrets", "config", "backups/base", "agent/state"} {
		os.MkdirAll(filepath.Join(home, d), 0o700)
	}
	old := syscall.Umask(0o077)
	defer syscall.Umask(old)
	if _, err := UnpackMigration(UnpackOptions{Home: home, Package: p, Passphrase: pass, TargetVersion: "1.4.0"}); err != nil {
		t.Fatal(err)
	}
	b := filepath.Join(home, "backups", "base", "20261201T020000Z")
	for rel, mode := range map[string]os.FileMode{".": 0o750, "pgdata": 0o750, "pgdata/base.tar.gz.age": 0o640,
		"pgdata/pg_wal.tar.gz.age": 0o640, "rdlultra.dump.age": 0o640, "MANIFEST.sha256": 0o640} {
		st, err := os.Stat(filepath.Join(b, filepath.FromSlash(rel)))
		if err != nil || st.Mode().Perm() != mode {
			t.Errorf("%s: want %o, got %v %v", rel, mode, st, err)
		}
	}
	if st, err := os.Stat(filepath.Join(home, "secrets", "kek.b64")); err != nil || st.Mode().Perm() != 0o600 {
		t.Errorf("kek.b64: %v %v", st, err)
	}
}
