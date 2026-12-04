// Package fsutil holds the only file-writing primitives the agent uses: atomic replace (temp file in the same
// directory + fsync + rename + directory fsync), secret files that are 0600 from the moment they exist, durable
// appends, and path joins that cannot escape their base directory.
package fsutil

import (
	"crypto/rand"
	"encoding/hex"
	"errors"
	"fmt"
	"os"
	"path/filepath"
	"strings"
)

// ForbiddenSecretRoots are directories secrets must never be written to (shared temp dirs, BUG-111).
// Tests may replace it.
var ForbiddenSecretRoots = []string{"/tmp", "/var/tmp", "/dev/shm"}

// WriteFileAtomic replaces path with data. The temporary file is created in the destination directory with perm
// (never broader: O_EXCL + explicit fchmod before any byte is written), fsynced, renamed over the target, and the
// directory is fsynced so the rename itself is durable. Readers see either the old or the new content.
func WriteFileAtomic(path string, data []byte, perm os.FileMode) error {
	dir := filepath.Dir(path)
	tmp, err := createTemp(dir, filepath.Base(path), perm)
	if err != nil {
		return err
	}
	name := tmp.Name()
	ok := false
	defer func() {
		if !ok {
			_ = tmp.Close()
			_ = os.Remove(name)
		}
	}()
	if _, err := tmp.Write(data); err != nil {
		return fmt.Errorf("write %s: %w", name, err)
	}
	if err := tmp.Sync(); err != nil {
		return fmt.Errorf("fsync %s: %w", name, err)
	}
	if err := tmp.Close(); err != nil {
		return err
	}
	if err := os.Rename(name, path); err != nil {
		return fmt.Errorf("rename %s: %w", path, err)
	}
	ok = true
	return SyncDir(dir)
}

// WriteSecret writes a secret file atomically with mode 0600. It refuses shared temp directories and parent
// directories that other users can write to.
func WriteSecret(path string, data []byte) error {
	abs, err := filepath.Abs(path)
	if err != nil {
		return err
	}
	for _, root := range ForbiddenSecretRoots {
		if abs == root || strings.HasPrefix(abs, root+string(filepath.Separator)) {
			return fmt.Errorf("refusing to write secret under %s", root)
		}
	}
	st, err := os.Stat(filepath.Dir(abs))
	if err != nil {
		return err
	}
	if st.Mode().Perm()&0o022 != 0 {
		return fmt.Errorf("refusing to write secret: directory %s is group/world writable (%v)", filepath.Dir(abs), st.Mode().Perm())
	}
	return WriteFileAtomic(abs, data, 0o600)
}

func createTemp(dir, base string, perm os.FileMode) (*os.File, error) {
	for i := 0; i < 10; i++ {
		var b [8]byte
		if _, err := rand.Read(b[:]); err != nil {
			return nil, err
		}
		name := filepath.Join(dir, "."+base+".tmp-"+hex.EncodeToString(b[:]))
		// Creation mode 0600 at most: the file is never broader than the final mode, even for an instant.
		f, err := os.OpenFile(name, os.O_WRONLY|os.O_CREATE|os.O_EXCL, perm&0o600)
		if errors.Is(err, os.ErrExist) {
			continue
		}
		if err != nil {
			return nil, err
		}
		if err := f.Chmod(perm); err != nil { // exact final mode, independent of umask
			_ = f.Close()
			_ = os.Remove(name)
			return nil, err
		}
		return f, nil
	}
	return nil, errors.New("could not create a unique temporary file")
}

// SyncDir fsyncs a directory so that renames and creations inside it survive a crash.
func SyncDir(dir string) error {
	d, err := os.Open(dir)
	if err != nil {
		return err
	}
	defer d.Close()
	if err := d.Sync(); err != nil && !isUnsupportedSync(err) {
		return err
	}
	return nil
}

// AppendDurable appends one record to an open file and fsyncs it.
func AppendDurable(f *os.File, data []byte) error {
	if _, err := f.Write(data); err != nil {
		return err
	}
	return f.Sync()
}

// MkdirPrivate creates dir (and parents) with mode perm and fixes the mode if it already existed.
func MkdirPrivate(dir string, perm os.FileMode) error {
	if err := os.MkdirAll(dir, perm); err != nil {
		return err
	}
	return os.Chmod(dir, perm)
}

// ErrUnsafePath is returned when a relative path would leave its base directory.
var ErrUnsafePath = errors.New("unsafe path")

// SafeJoin joins base and an untrusted relative path. Absolute paths, drive letters, backslashes, NUL bytes and
// any ".." component are rejected outright (no "cleaning into" a safe path), and the result is checked to stay
// below base.
func SafeJoin(base, rel string) (string, error) {
	if rel == "" || strings.ContainsAny(rel, "\\\x00:") || strings.HasPrefix(rel, "/") {
		return "", fmt.Errorf("%w: %q", ErrUnsafePath, rel)
	}
	for _, part := range strings.Split(rel, "/") {
		if part == ".." {
			return "", fmt.Errorf("%w: %q", ErrUnsafePath, rel)
		}
	}
	cleanBase := filepath.Clean(base)
	joined := filepath.Join(cleanBase, filepath.FromSlash(rel))
	r, err := filepath.Rel(cleanBase, joined)
	if err != nil || r == ".." || strings.HasPrefix(r, ".."+string(filepath.Separator)) || filepath.IsAbs(r) {
		return "", fmt.Errorf("%w: %q", ErrUnsafePath, rel)
	}
	return joined, nil
}
