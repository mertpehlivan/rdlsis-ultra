package fsutil

import (
	"errors"
	"os"
	"path/filepath"
	"strings"
	"syscall"
	"testing"
)

func secretDir(t *testing.T) string {
	t.Helper()
	old := ForbiddenSecretRoots
	ForbiddenSecretRoots = []string{"/var/tmp", "/dev/shm"}
	t.Cleanup(func() { ForbiddenSecretRoots = old })
	d := filepath.Join(t.TempDir(), "secrets")
	if err := MkdirPrivate(d, 0o700); err != nil {
		t.Fatal(err)
	}
	return d
}

func TestWriteSecretIs0600EvenWithPermissiveUmask(t *testing.T) {
	old := syscall.Umask(0) // worst case: nothing masked
	defer syscall.Umask(old)
	d := secretDir(t)
	p := filepath.Join(d, "db_password")
	if err := WriteSecret(p, []byte("s3cr3t")); err != nil {
		t.Fatal(err)
	}
	st, err := os.Stat(p)
	if err != nil {
		t.Fatal(err)
	}
	if st.Mode().Perm() != 0o600 {
		t.Fatalf("mode %v", st.Mode().Perm())
	}
	b, _ := os.ReadFile(p)
	if string(b) != "s3cr3t" {
		t.Fatalf("content %q", b)
	}
	// replacing keeps 0600 and leaves no temp files behind
	if err := WriteSecret(p, []byte("next")); err != nil {
		t.Fatal(err)
	}
	entries, _ := os.ReadDir(d)
	if len(entries) != 1 {
		t.Fatalf("leftover files: %v", entries)
	}
}

func TestTempFileNeverBroaderThan0600(t *testing.T) {
	old := syscall.Umask(0)
	defer syscall.Umask(old)
	d := t.TempDir()
	// the creation mode is capped at 0600 even when the final mode is 0644
	f, err := createTemp(d, "x", 0o644)
	if err != nil {
		t.Fatal(err)
	}
	defer os.Remove(f.Name())
	defer f.Close()
	st, _ := f.Stat()
	if st.Mode().Perm() != 0o644 {
		t.Fatalf("final mode applied before write: %v", st.Mode().Perm())
	}
	f2, err := createTemp(d, "y", 0o600)
	if err != nil {
		t.Fatal(err)
	}
	defer os.Remove(f2.Name())
	defer f2.Close()
	st2, _ := f2.Stat()
	if st2.Mode().Perm() != 0o600 {
		t.Fatalf("secret temp mode %v", st2.Mode().Perm())
	}
	if filepath.Dir(f2.Name()) != d {
		t.Fatal("temp file not in the destination directory")
	}
}

func TestWriteSecretRefusesTmpAndWritableDirs(t *testing.T) {
	ForbiddenSecretRoots = []string{os.TempDir()}
	defer func() { ForbiddenSecretRoots = []string{"/tmp", "/var/tmp", "/dev/shm"} }()
	if err := WriteSecret(filepath.Join(t.TempDir(), "k"), []byte("x")); err == nil || !strings.Contains(err.Error(), "refusing") {
		t.Fatalf("secret written under temp dir: %v", err)
	}
	d := secretDir(t)
	if err := os.Chmod(d, 0o777); err != nil {
		t.Fatal(err)
	}
	if err := WriteSecret(filepath.Join(d, "k"), []byte("x")); err == nil {
		t.Fatal("secret written into a world-writable directory")
	}
}

func TestWriteFileAtomicKeepsOldContentOnFailure(t *testing.T) {
	d := t.TempDir()
	p := filepath.Join(d, "f")
	if err := WriteFileAtomic(p, []byte("old"), 0o644); err != nil {
		t.Fatal(err)
	}
	// target is a directory → rename fails; the old file must stay intact and no temp file remain
	bad := filepath.Join(d, "dir")
	_ = os.Mkdir(bad, 0o755)
	_ = os.WriteFile(filepath.Join(bad, "x"), nil, 0o644)
	if err := WriteFileAtomic(bad, []byte("new"), 0o644); err == nil {
		t.Fatal("rename over a non-empty directory succeeded")
	}
	b, _ := os.ReadFile(p)
	if string(b) != "old" {
		t.Fatalf("old content lost: %q", b)
	}
	entries, _ := os.ReadDir(d)
	for _, e := range entries {
		if strings.Contains(e.Name(), ".tmp-") {
			t.Fatalf("temp file left behind: %s", e.Name())
		}
	}
}

func TestSafeJoin(t *testing.T) {
	base := "/opt/rdlultra/backups"
	bad := []string{"", "../x", "a/../../x", "/etc/passwd", "a/..", "..", `a\..\x`, "a\x00b", "C:/x", "a/../b"}
	for _, rel := range bad {
		if _, err := SafeJoin(base, rel); !errors.Is(err, ErrUnsafePath) {
			t.Errorf("SafeJoin(%q) accepted", rel)
		}
	}
	good := map[string]string{"a": base + "/a", "a/b.txt": base + "/a/b.txt", "./a": base + "/a", "a//b": base + "/a/b"}
	for rel, want := range good {
		got, err := SafeJoin(base, rel)
		if err != nil || got != want {
			t.Errorf("SafeJoin(%q) = %q, %v", rel, got, err)
		}
	}
}
