package ops

import (
	"encoding/json"
	"errors"
	"fmt"
	"os"
	"path/filepath"
	"strings"
	"time"

	"rdlultra.net/agent/internal/fsutil"
	"rdlultra.net/agent/internal/jobs"
)

// Snapshots without key copies, and retention for the agent's state (O7, kurulum-yonetimi §11 O6 note).
//
// config.apply (state/config/<job>/before/) and update.run / update.rollback (state/update/<job>/config-before/)
// snapshot the managed configuration outputs so that a failure can put them back byte for byte. Since O6 one of
// them is the private key of an uploaded certificate (caddy/tls/custom.key). That key is byte-identical to the
// host certificate store entry it was rendered from (secrets/certs/<leaf sha256>/key.pem), so the snapshot keeps a
// reference instead of a copy: caddy/tls/custom.key.storeref = {store, sha256}. Putting the snapshot back reads the
// store entry and refuses it unless its SHA-256 matches. Only a key that is not in the store (never the case for a
// key the agent rendered) is copied, and such copies are scrubbed by the retention below once the job is settled.
//
// Retention (PruneState, at start and every 6 h, and at the start of every hardening.audit):
//   - state/config/<job>/: a settled job's key copies are removed at once; the whole directory after
//     SnapshotRetention (30 days);
//   - state/update/<job>/: key copies are removed after the 7-day rollback window (+1 day); the rest (rollback offer,
//     kept volume names) stays;
//   - state/secret/<job>/: the snapshot of the database password and its projections (before/) and staged values
//     are removed as soon as the rotation is settled (SUCCEEDED / ROLLED_BACK / CANCELLED); after a FAILED rotation
//     they stay for SecretSnapshotRetention (7 days) for a manual repair, then they are removed too. state.json and
//     the KEK reports (ids and counts only) are kept.

const (
	keyRefSuffix = ".storeref"
	// SnapshotRetention: settled config.apply snapshots are removed after this long.
	SnapshotRetention = 30 * 24 * time.Hour
	// SecretSnapshotRetention: snapshots of a FAILED secret rotation are removed after this long.
	SecretSnapshotRetention = 7 * 24 * time.Hour
	// updateKeyRetention: key copies inside an update snapshot outlive the 7-day rollback window by a day.
	updateKeyRetention = 8 * 24 * time.Hour
)

type keyRef struct {
	Store  string `json:"store"`  // directory name in secrets/certs (= leaf SHA-256)
	SHA256 string `json:"sha256"` // SHA-256 of the key file
}

// storeEntryFor finds the certificate store entry whose key.pem equals key ("" when none).
func (s *Service) storeEntryFor(key []byte) string {
	root := certStoreDir(s.Cfg.ConfigDir())
	ents, err := os.ReadDir(root)
	if err != nil {
		return ""
	}
	want := sha256Hex(key)
	for _, e := range ents {
		if !e.IsDir() || !sha256HexRe.MatchString(e.Name()) {
			continue
		}
		b, err := os.ReadFile(filepath.Join(root, e.Name(), "key.pem"))
		if err == nil && sha256Hex(b) == want {
			return e.Name()
		}
	}
	return ""
}

// writeSnapshotFile stores one output in a snapshot directory; the certificate key by reference when possible.
func (s *Service) writeSnapshotFile(dir, rel string, b []byte) error {
	p := filepath.Join(dir, filepath.FromSlash(rel))
	if err := fsutil.MkdirPrivate(filepath.Dir(p), 0o700); err != nil {
		return err
	}
	if rel == outCustomKey {
		if store := s.storeEntryFor(b); store != "" {
			ref, _ := json.Marshal(keyRef{Store: store, SHA256: sha256Hex(b)})
			return fsutil.WriteFileAtomic(p+keyRefSuffix, ref, 0o600)
		}
	}
	return fsutil.WriteFileAtomic(p, b, 0o600)
}

// readSnapshotFile reads one output back from a snapshot (resolving a key reference); os.ErrNotExist when absent.
func (s *Service) readSnapshotFile(dir, rel string) ([]byte, error) {
	p := filepath.Join(dir, filepath.FromSlash(rel))
	b, err := os.ReadFile(p)
	if err == nil || !errors.Is(err, os.ErrNotExist) || rel != outCustomKey {
		return b, err
	}
	return s.resolveKeyRef(p + keyRefSuffix)
}

func (s *Service) resolveKeyRef(refPath string) ([]byte, error) {
	rb, err := os.ReadFile(refPath)
	if err != nil {
		return nil, err
	}
	var ref keyRef
	if err := json.Unmarshal(rb, &ref); err != nil || !sha256HexRe.MatchString(ref.Store) {
		return nil, fmt.Errorf("snapshot key reference %s is malformed", filepath.Base(refPath))
	}
	key, err := os.ReadFile(filepath.Join(certStoreDir(s.Cfg.ConfigDir()), ref.Store, "key.pem"))
	if err != nil {
		return nil, fmt.Errorf("the certificate store no longer holds the key of %s…: %w", ref.Store[:12], err)
	}
	if sha256Hex(key) != ref.SHA256 {
		return nil, fmt.Errorf("the certificate store key of %s… does not match the snapshot", ref.Store[:12])
	}
	return key, nil
}

// PruneReport says what PruneState removed.
type PruneReport struct {
	KeyCopies       []string `json:"keyCopies"`       // snapshot copies of the certificate key removed
	ConfigSnapshots []string `json:"configSnapshots"` // whole config.apply snapshot directories removed
	SecretSnapshots []string `json:"secretSnapshots"` // secret rotation snapshots (database passwords) removed
	Errors          []string `json:"errors"`
}

// Removed reports whether anything was removed.
func (r *PruneReport) Removed() int {
	return len(r.KeyCopies) + len(r.ConfigSnapshots) + len(r.SecretSnapshots)
}

// jobSettled: terminal job and when it finished (unknown jobs count as settled long ago).
func (s *Service) jobSettled(id string) (settled bool, state jobs.State, finished time.Time) {
	if s.Engine == nil {
		return true, "", time.Time{}
	}
	j, ok := s.Engine.Store.Get(id)
	if !ok {
		return true, "", time.Time{}
	}
	if !j.State.Terminal() {
		return false, j.State, time.Time{}
	}
	if j.FinishedAt != nil {
		finished = *j.FinishedAt
	}
	return true, j.State, finished
}

// PruneState applies the retention rules above.
func (s *Service) PruneState() *PruneReport {
	rep := &PruneReport{KeyCopies: []string{}, ConfigSnapshots: []string{}, SecretSnapshots: []string{}, Errors: []string{}}
	now := s.Now()
	rel := func(p string) string {
		r, err := filepath.Rel(s.Cfg.Home, p)
		if err != nil {
			return p
		}
		return filepath.ToSlash(r)
	}
	remove := func(p string, into *[]string) {
		if err := os.RemoveAll(p); err != nil {
			rep.Errors = append(rep.Errors, rel(p)+": "+err.Error())
			return
		}
		*into = append(*into, rel(p))
	}
	// config.apply snapshots
	for _, dir := range subdirs(filepath.Join(s.Cfg.StateDir(), "config")) {
		settled, _, finished := s.jobSettled(filepath.Base(dir))
		if !settled {
			continue
		}
		if !finished.IsZero() && now.Sub(finished) > SnapshotRetention || finished.IsZero() && olderThan(dir, now, SnapshotRetention) {
			remove(dir, &rep.ConfigSnapshots)
			continue
		}
		if k := filepath.Join(dir, "before", filepath.FromSlash(outCustomKey)); fileExists(k) {
			remove(k, &rep.KeyCopies)
		}
	}
	// update snapshots: only the key copies, after the rollback window
	for _, dir := range subdirs(filepath.Join(s.Cfg.StateDir(), "update")) {
		settled, _, finished := s.jobSettled(filepath.Base(dir))
		if !settled || (!finished.IsZero() && now.Sub(finished) <= updateKeyRetention) || (finished.IsZero() && !olderThan(dir, now, updateKeyRetention)) {
			continue
		}
		for _, sub := range []string{"config-before", "config-after"} {
			if k := filepath.Join(dir, sub, filepath.FromSlash(outCustomKey)); fileExists(k) {
				remove(k, &rep.KeyCopies)
			}
		}
	}
	// secret rotation snapshots
	for _, dir := range subdirs(filepath.Join(s.Cfg.StateDir(), "secret")) {
		settled, state, finished := s.jobSettled(filepath.Base(dir))
		if !settled {
			continue
		}
		keep := state == jobs.Failed && (finished.IsZero() && !olderThan(dir, now, SecretSnapshotRetention) || !finished.IsZero() && now.Sub(finished) <= SecretSnapshotRetention)
		if keep {
			continue
		}
		for _, p := range secretSnapshotPaths(dir) {
			remove(p, &rep.SecretSnapshots)
		}
	}
	return rep
}

// secretSnapshotPaths: what of a rotation directory holds secret values (before/ and staged copies).
func secretSnapshotPaths(dir string) []string {
	var out []string
	if dirExists(filepath.Join(dir, "before")) {
		out = append(out, filepath.Join(dir, "before"))
	}
	ents, _ := os.ReadDir(dir)
	for _, e := range ents {
		n := e.Name()
		if n == "state.json" || n == "before" || strings.HasPrefix(n, "report-") {
			continue
		}
		out = append(out, filepath.Join(dir, n))
	}
	return out
}

// LeftoverReport lists what the retention should have removed but is still there (hardening audit).
type LeftoverReport struct {
	KeyCopies       []string `json:"keyCopies"`
	SecretSnapshots []string `json:"secretSnapshots"`
}

// Leftovers finds certificate key copies in snapshots of settled jobs and secret snapshots of settled rotations.
func (s *Service) Leftovers() *LeftoverReport {
	out := &LeftoverReport{KeyCopies: []string{}, SecretSnapshots: []string{}}
	now := s.Now()
	for _, base := range []string{"config", "update"} {
		for _, dir := range subdirs(filepath.Join(s.Cfg.StateDir(), base)) {
			settled, _, finished := s.jobSettled(filepath.Base(dir))
			if !settled {
				continue
			}
			if base == "update" && (finished.IsZero() && !olderThan(dir, now, updateKeyRetention) || !finished.IsZero() && now.Sub(finished) <= updateKeyRetention) {
				continue
			}
			_ = filepath.WalkDir(dir, func(p string, d os.DirEntry, err error) error {
				if err == nil && !d.IsDir() && d.Name() == "custom.key" {
					if r, err := filepath.Rel(s.Cfg.Home, p); err == nil {
						out.KeyCopies = append(out.KeyCopies, filepath.ToSlash(r))
					}
				}
				return nil
			})
		}
	}
	for _, dir := range subdirs(filepath.Join(s.Cfg.StateDir(), "secret")) {
		settled, state, finished := s.jobSettled(filepath.Base(dir))
		if !settled || state == jobs.Failed && (finished.IsZero() || now.Sub(finished) <= SecretSnapshotRetention) {
			continue
		}
		if ps := secretSnapshotPaths(dir); len(ps) > 0 {
			if r, err := filepath.Rel(s.Cfg.Home, dir); err == nil {
				out.SecretSnapshots = append(out.SecretSnapshots, filepath.ToSlash(r))
			}
		}
	}
	return out
}

func subdirs(root string) []string {
	ents, err := os.ReadDir(root)
	if err != nil {
		return nil
	}
	var out []string
	for _, e := range ents {
		if e.IsDir() && strings.HasPrefix(e.Name(), "j-") {
			out = append(out, filepath.Join(root, e.Name()))
		}
	}
	return out
}

func olderThan(p string, now time.Time, d time.Duration) bool {
	st, err := os.Stat(p)
	return err == nil && now.Sub(st.ModTime()) > d
}
