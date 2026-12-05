package ops

import (
	"bufio"
	"context"
	"crypto/hmac"
	"crypto/sha256"
	"encoding/hex"
	"encoding/json"
	"errors"
	"fmt"
	"io"
	"io/fs"
	"os"
	"path/filepath"
	"regexp"
	"sort"
	"strings"
	"time"

	"rdlultra.net/agent/internal/docker"
	"rdlultra.net/agent/internal/fsutil"
	"rdlultra.net/agent/internal/jobs"
)

// Backup layout (infra/backup/backup.sh): <backups>/base/<TS>/{pgdata/base.tar.gz, pgdata/pg_wal.tar.gz,
// rdlultra.dump, objects.tar.gz, schema-version.txt}[.age|.enc], MANIFEST.sha256, MANIFEST.sha256.hmac;
// <backups>/base/LATEST; <backups>/base/<TS>/FAILED marks a failed run; <backups>/wal/ holds archived WAL.

var tsRe = regexp.MustCompile(`^[0-9]{8}T[0-9]{6}Z$`)

// ValidBackupID reports whether s is a backup timestamp id.
func ValidBackupID(s string) bool { return tsRe.MatchString(s) }

const (
	manifestName = "MANIFEST.sha256"
	hmacName     = "MANIFEST.sha256.hmac"
	failedMarker = "FAILED"
)

var markerFiles = map[string]bool{manifestName: true, hmacName: true, failedMarker: true}

// VerifyReport is the outcome of a manifest verification.
type VerifyReport struct {
	Backup                string       `json:"backup"`
	Status                string       `json:"status"` // valid | invalid
	VerifiedAt            time.Time    `json:"verifiedAt"`
	Files                 int          `json:"files"`
	SizeBytes             int64        `json:"sizeBytes"`
	Encryption            string       `json:"encryption"`
	ManifestAuthenticated bool         `json:"manifestAuthenticated"`
	TOCEntries            int          `json:"tocEntries"`
	HasSchemaHistory      bool         `json:"hasSchemaHistory"`
	DumpFile              string       `json:"dumpFile"`
	Problems              []string     `json:"problems"`
	Warnings              []string     `json:"warnings"`
	JobID                 string       `json:"jobId,omitempty"`
	Drill                 *DrillReport `json:"drill,omitempty"`
}

var manifestLineRe = regexp.MustCompile(`^([0-9a-f]{64}) [ *](.+)$`)

// VerifyManifest checks a backup directory: manifest syntax, path safety, sha256 of every listed file, no
// unlisted files, no symlinks, HMAC authentication of the manifest (when a key is given), required artefacts
// present and non-empty. It does not open the archives (see the archive step).
func VerifyManifest(dir string, hmacKey []byte) *VerifyReport {
	r := &VerifyReport{Backup: filepath.Base(dir), Problems: []string{}, Warnings: []string{}, Encryption: "none"}
	fail := func(f string, a ...any) { r.Problems = append(r.Problems, fmt.Sprintf(f, a...)) }
	if _, err := os.Lstat(filepath.Join(dir, failedMarker)); err == nil {
		fail("backup run marked FAILED")
	}
	mb, err := os.ReadFile(filepath.Join(dir, manifestName))
	if err != nil {
		fail("manifest missing: %v", err)
		return r.done()
	}
	// authenticity of the manifest
	if hb, err := os.ReadFile(filepath.Join(dir, hmacName)); err == nil {
		want, ok := strings.CutPrefix(strings.TrimSpace(string(hb)), "hmac-sha256 ")
		switch {
		case !ok:
			fail("manifest HMAC file malformed")
		case len(hmacKey) == 0:
			r.Warnings = append(r.Warnings, "manifest HMAC present but no key available to check it")
		default:
			m := hmac.New(sha256.New, hmacKey)
			m.Write(mb)
			got := hex.EncodeToString(m.Sum(nil))
			if hmac.Equal([]byte(got), []byte(strings.ToLower(want))) {
				r.ManifestAuthenticated = true
			} else {
				fail("manifest HMAC mismatch (manifest altered or wrong key)")
			}
		}
	}
	listed := map[string]bool{}
	sc := bufio.NewScanner(strings.NewReader(string(mb)))
	for sc.Scan() {
		line := strings.TrimRight(sc.Text(), "\r")
		if line == "" {
			continue
		}
		m := manifestLineRe.FindStringSubmatch(line)
		if m == nil {
			fail("malformed manifest line %q", truncate(line, 120))
			continue
		}
		rel := strings.TrimPrefix(m[2], "./")
		p, err := fsutil.SafeJoin(dir, rel)
		if err != nil {
			fail("unsafe path in manifest: %q", truncate(rel, 120))
			continue
		}
		if listed[rel] {
			fail("duplicate manifest entry %s", rel)
			continue
		}
		listed[rel] = true
		st, err := os.Lstat(p)
		if err != nil {
			fail("listed file missing: %s", rel)
			continue
		}
		if !st.Mode().IsRegular() {
			fail("listed path is not a regular file: %s", rel)
			continue
		}
		sum, err := sha256File(p)
		if err != nil {
			fail("read %s: %v", rel, err)
			continue
		}
		if sum != m[1] {
			fail("checksum mismatch: %s", rel)
		}
		r.Files++
		r.SizeBytes += st.Size()
		switch {
		case strings.HasSuffix(rel, ".age"):
			r.Encryption = "age"
		case strings.HasSuffix(rel, ".enc") && r.Encryption != "age":
			r.Encryption = "legacy-aes-cbc"
		}
	}
	// nothing unlisted, no symlinks
	_ = filepath.WalkDir(dir, func(p string, d fs.DirEntry, err error) error {
		if err != nil {
			fail("walk: %v", err)
			return nil
		}
		rel, _ := filepath.Rel(dir, p)
		rel = filepath.ToSlash(rel)
		if d.Type()&fs.ModeSymlink != 0 {
			fail("symlink not allowed in a backup: %s", rel)
			return nil
		}
		if d.IsDir() || markerFiles[rel] {
			return nil
		}
		if !listed[rel] {
			fail("file not in manifest: %s", rel)
		}
		return nil
	})
	// required artefacts
	for _, base := range []string{"rdlultra.dump", "pgdata/base.tar.gz"} {
		found := false
		for _, suf := range []string{"", ".age", ".enc"} {
			if listed[base+suf] {
				found = true
				if base == "rdlultra.dump" {
					r.DumpFile = base + suf
				}
				if st, err := os.Stat(filepath.Join(dir, filepath.FromSlash(base+suf))); err == nil && st.Size() == 0 {
					fail("required artefact is empty: %s", base+suf)
				}
			}
		}
		if !found {
			fail("required artefact missing: %s", base)
		}
	}
	switch r.Encryption {
	case "age":
		// the current format always authenticates its manifest; a missing HMAC means tampering or a broken run
		if !fileExists(filepath.Join(dir, hmacName)) {
			fail("manifest is not authenticated (MANIFEST.sha256.hmac missing)")
		}
	case "legacy-aes-cbc":
		r.Warnings = append(r.Warnings, "legacy AES-CBC backup without authentication; take a new backup")
	case "none":
		r.Warnings = append(r.Warnings, "backup is not encrypted")
	}
	return r.done()
}

func (r *VerifyReport) done() *VerifyReport {
	r.Status = "valid"
	if len(r.Problems) > 0 {
		r.Status = "invalid"
	}
	return r
}

func truncate(s string, n int) string {
	if len(s) > n {
		return s[:n] + "…"
	}
	return s
}

func sha256File(p string) (string, error) {
	f, err := os.Open(p)
	if err != nil {
		return "", err
	}
	defer f.Close()
	h := sha256.New()
	if _, err := io.Copy(h, f); err != nil {
		return "", err
	}
	return hex.EncodeToString(h.Sum(nil)), nil
}

// ---- secrets for verification

func (s *Service) readHMACKey() []byte {
	b, err := os.ReadFile(filepath.Join(s.Cfg.SecretsDir(), "backup_hmac.key"))
	if err != nil {
		return nil
	}
	k, err := hex.DecodeString(strings.TrimSpace(string(b)))
	if err != nil {
		return nil
	}
	return k
}

func (s *Service) verifyDir() string { return filepath.Join(s.Cfg.StateDir(), "backup-verify") }

func (s *Service) saveVerify(r *VerifyReport) error {
	if err := fsutil.MkdirPrivate(s.verifyDir(), 0o700); err != nil {
		return err
	}
	b, _ := json.MarshalIndent(r, "", "  ")
	return fsutil.WriteFileAtomic(filepath.Join(s.verifyDir(), r.Backup+".json"), b, 0o600)
}

func (s *Service) loadVerify(id string) *VerifyReport {
	b, err := os.ReadFile(filepath.Join(s.verifyDir(), id+".json"))
	if err != nil {
		return nil
	}
	var r VerifyReport
	if json.Unmarshal(b, &r) != nil {
		return nil
	}
	return &r
}

// ---- backup.list

// BackupEntry is one row of backup.list.
type BackupEntry struct {
	ID                    string     `json:"id"`
	CreatedAt             time.Time  `json:"createdAt"`
	CompletedAt           *time.Time `json:"completedAt"`
	SizeBytes             int64      `json:"sizeBytes"`
	Encryption            string     `json:"encryption"`
	Manifest              string     `json:"manifest"`
	ManifestAuthenticated bool       `json:"manifestAuthenticated"`
	SchemaVersion         string     `json:"schemaVersion"`
	Status                string     `json:"status"`
	VerifiedAt            *time.Time `json:"verifiedAt"`
	Problems              []string   `json:"problems"`
}

// BackupList is the backup.list payload.
type BackupList struct {
	Latest  string         `json:"latest"`
	WAL     map[string]any `json:"wal"`
	Backups []BackupEntry  `json:"backups"`
}

// Backups lists backups newest first.
func (s *Service) Backups() (*BackupList, error) {
	base := filepath.Join(s.Cfg.BackupsDir(), "base")
	out := &BackupList{Backups: []BackupEntry{}}
	if b, err := os.ReadFile(filepath.Join(base, "LATEST")); err == nil {
		out.Latest = strings.TrimSpace(string(b))
	}
	entries, err := os.ReadDir(base)
	if err != nil && !errors.Is(err, os.ErrNotExist) {
		return nil, err
	}
	for _, e := range entries {
		if !e.IsDir() || !ValidBackupID(e.Name()) {
			continue
		}
		out.Backups = append(out.Backups, s.backupEntry(filepath.Join(base, e.Name())))
	}
	sort.Slice(out.Backups, func(i, j int) bool { return out.Backups[i].ID > out.Backups[j].ID })
	out.WAL = walInfo(filepath.Join(s.Cfg.BackupsDir(), "wal"), s.Now())
	return out, nil
}

func (s *Service) backupEntry(dir string) BackupEntry {
	id := filepath.Base(dir)
	t, _ := time.Parse("20060102T150405Z", id)
	e := BackupEntry{ID: id, CreatedAt: t, Encryption: "none", Manifest: "missing", Status: "unverified", Problems: []string{}}
	_ = filepath.WalkDir(dir, func(p string, d fs.DirEntry, err error) error {
		if err == nil && d.Type().IsRegular() {
			if info, err := d.Info(); err == nil {
				e.SizeBytes += info.Size()
			}
			switch {
			case strings.HasSuffix(p, ".age"):
				e.Encryption = "age"
			case strings.HasSuffix(p, ".enc") && e.Encryption != "age":
				e.Encryption = "legacy-aes-cbc"
			}
		}
		return nil
	})
	if b, err := os.ReadFile(filepath.Join(dir, "schema-version.txt")); err == nil {
		e.SchemaVersion, _, _ = strings.Cut(strings.TrimSpace(string(b)), "|")
	}
	mst, merr := os.Stat(filepath.Join(dir, manifestName))
	if merr == nil {
		e.Manifest = "present"
		e.CompletedAt = s.completedAt(dir)
	}
	_, herr := os.Stat(filepath.Join(dir, hmacName))
	switch {
	case fileExists(filepath.Join(dir, failedMarker)):
		e.Status = "failed"
	case merr != nil:
		e.Status = "incomplete"
	default:
		if v := s.loadVerify(id); v != nil && !v.VerifiedAt.Before(mst.ModTime().Truncate(time.Second)) {
			e.Status = v.Status
			vt := v.VerifiedAt
			e.VerifiedAt = &vt
			e.ManifestAuthenticated = v.ManifestAuthenticated
			e.Problems = v.Problems
		}
	}
	_ = herr
	return e
}

func fileExists(p string) bool { _, err := os.Lstat(p); return err == nil }

func walInfo(dir string, now time.Time) map[string]any {
	entries, err := os.ReadDir(dir)
	if err != nil {
		return nil
	}
	var newest time.Time
	n := 0
	for _, e := range entries {
		if info, err := e.Info(); err == nil && info.Mode().IsRegular() {
			n++
			if info.ModTime().After(newest) {
				newest = info.ModTime()
			}
		}
	}
	if n == 0 {
		return map[string]any{"segments": 0}
	}
	return map[string]any{"newest": newest.UTC().Truncate(time.Second), "ageSeconds": int64(now.Sub(newest).Seconds()), "segments": n}
}

func (s *Service) backupSummary() *BackupSummary {
	bl, err := s.Backups()
	if err != nil {
		return nil
	}
	sum := &BackupSummary{Latest: bl.Latest}
	now := s.Now()
	for _, b := range bl.Backups {
		if b.ID == bl.Latest {
			sum.LatestStatus = b.Status
			age := int64(now.Sub(b.CreatedAt).Seconds())
			sum.LatestAgeSeconds = &age
		}
	}
	if len(bl.Backups) > 0 && bl.Backups[0].Status == "failed" {
		sum.LastFailed = true
	}
	if fileExists(filepath.Join(s.Cfg.BackupsDir(), "base", "LAST_FAILED")) {
		sum.LastFailed = true
	}
	if bl.WAL != nil {
		if a, ok := bl.WAL["ageSeconds"].(int64); ok {
			sum.WALAgeSeconds = &a
			sum.RPOOk = a <= 15*60
		}
	}
	return sum
}

// ---- backup.run

func (s *Service) backupDirs() map[string]bool {
	out := map[string]bool{}
	entries, _ := os.ReadDir(filepath.Join(s.Cfg.BackupsDir(), "base"))
	for _, e := range entries {
		if e.IsDir() && ValidBackupID(e.Name()) {
			out[e.Name()] = true
		}
	}
	return out
}

func (s *Service) markFailed(id, why string) {
	p := filepath.Join(s.Cfg.BackupsDir(), "base", id, failedMarker)
	_ = fsutil.WriteFileAtomic(p, []byte(why+"\n"), 0o644)
}

func (s *Service) runBackup(ctx context.Context, jc *jobs.JobContext) (any, error) {
	start := s.Now()
	if err := jc.Step("preflight", func(ctx context.Context) error {
		if s.BackupImage() == "" {
			return &jobs.CodedError{Code: "not_configured", Err: errors.New("ULTRA_BACKUP_IMAGE is not set")}
		}
		pg, err := s.ServiceContainer(ctx, "postgres")
		if err != nil {
			return fmt.Errorf("postgres: %w", err)
		}
		in, err := s.D.Inspect(ctx, pg.ID)
		if err != nil {
			return err
		}
		if in.State.Status != "running" || in.Health() == "unhealthy" {
			return fmt.Errorf("postgres is %s/%s", in.State.Status, in.Health())
		}
		need := uint64(2 << 30)
		if bl, err := s.Backups(); err == nil {
			for _, b := range bl.Backups {
				if b.Status == "valid" {
					need = max(need, uint64(float64(b.SizeBytes)*1.3))
					break
				}
			}
		}
		if du, err := diskUsage(s.Cfg.BackupsDir()); err == nil && du.FreeBytes < need {
			return &jobs.CodedError{Code: "disk_full", Err: fmt.Errorf("only %d MiB free on the backup disk, need ≥ %d MiB", du.FreeBytes>>20, need>>20)}
		}
		return nil
	}); err != nil {
		return nil, err
	}
	id, rep, err := s.takeBackup(ctx, jc)
	if err != nil {
		return nil, err
	}
	return map[string]any{"backup": id, "sizeBytes": rep.SizeBytes, "status": rep.Status, "durationSeconds": int(s.Now().Sub(start).Seconds())}, nil
}

// takeBackup runs backup.sh in a one-off container (step "backup") and verifies the result (steps manifest,
// archive, record); a partial or unverifiable backup is marked FAILED. Shared by backup.run and update.run (O5).
func (s *Service) takeBackup(ctx context.Context, jc *jobs.JobContext) (string, *VerifyReport, error) {
	before := s.backupDirs()
	var id string
	runErr := jc.Step("backup", func(ctx context.Context) error {
		spec := docker.CreateSpec{
			Image:      s.BackupImage(),
			Entrypoint: []string{"/bin/sh", "/scripts/backup.sh"},
			// uid 0 without capabilities (CapDrop ALL): can read the root-owned object store; writes to the
			// backup directories through group 70 (base/ and wal/ are 0770 postgres:postgres)
			User: "0:70",
			Env: []string{
				"PGHOST=postgres", "PGUSER=rdlultra", "PGDATABASE=rdlultra",
				"PGPASSWORD_FILE=/run/secrets/ultra/PGPASSWORD",
				"BACKUP_AGE_RECIPIENTS_FILE=/run/secrets/ultra/backup_recipients.txt",
				"BACKUP_HMAC_KEY_FILE=/run/secrets/ultra/backup_hmac.key",
				"BACKUP_RETENTION_DAYS=" + s.RetentionDays(),
			},
			Mounts: []docker.Mount{
				mountOf(s.Cfg.BackupsMount, "/backup", false),
				mountOf(s.Cfg.BackupScriptsMount, "/scripts", true),
				mountOf(s.Cfg.BackupSecretsMount, "/run/secrets/ultra", true),
				mountOf("volume:"+s.Cfg.S3Volume, "/s3data", true),
			},
			NetworkMode: s.Cfg.StackNetwork,
		}
		code, err := s.runOneOff(ctx, jc, "backup", spec, nil)
		for d := range s.backupDirs() {
			if !before[d] {
				id = d
			}
		}
		if err != nil {
			return err
		}
		if code != 0 {
			return fmt.Errorf("backup.sh exited with code %d", code)
		}
		if id == "" {
			return errors.New("backup.sh finished but no new backup directory appeared")
		}
		return nil
	})
	if runErr != nil {
		if id != "" {
			s.markFailed(id, "backup job "+jc.ID()+" failed: "+runErr.Error())
			jc.Logf("error", "partial backup %s marked FAILED", id)
		}
		return "", nil, runErr
	}
	rep, err := s.verify(ctx, jc, id)
	if err != nil {
		s.markFailed(id, "verification failed: "+err.Error())
		return "", nil, err
	}
	return id, rep, nil
}

// recoverBackup runs after an agent restart interrupted backup.run: every backup directory created during the
// job that has no successful verification is marked FAILED, so it can never be listed or restored as valid.
func (s *Service) recoverBackup(ctx context.Context, j *jobs.Job, logf func(string, string)) error {
	from := j.CreatedAt.Add(-time.Minute)
	if j.StartedAt != nil {
		from = j.StartedAt.Add(-time.Minute)
	}
	for id := range s.backupDirs() {
		t, err := time.Parse("20060102T150405Z", id)
		if err != nil || t.Before(from.UTC().Truncate(time.Second)) {
			continue
		}
		if v := s.loadVerify(id); v != nil && v.Status == "valid" {
			continue
		}
		s.markFailed(id, "backup job "+j.ID+" was interrupted by an agent restart")
		logf("warn", "backup "+id+" was incomplete and is marked FAILED")
	}
	return nil
}

// ---- backup.verify

type verifyParams struct {
	Backup string `json:"backup"`
	Drill  bool   `json:"drill,omitempty"`
}

func validateVerify(raw json.RawMessage) (json.RawMessage, error) {
	var p verifyParams
	if err := decodeParams(raw, &p); err != nil {
		return nil, err
	}
	if p.Backup == "" {
		p.Backup = "latest"
	}
	if p.Backup != "latest" && !ValidBackupID(p.Backup) {
		return nil, errors.New("backup must be \"latest\" or a timestamp id like 20261105T023000Z")
	}
	return json.Marshal(p)
}

func (s *Service) runVerify(ctx context.Context, jc *jobs.JobContext) (any, error) {
	var p verifyParams
	_ = jc.Params(&p)
	id := p.Backup
	if id == "latest" {
		b, err := os.ReadFile(filepath.Join(s.Cfg.BackupsDir(), "base", "LATEST"))
		if err != nil {
			return nil, &jobs.CodedError{Code: "not_found", Err: errors.New("no LATEST backup pointer")}
		}
		id = strings.TrimSpace(string(b))
		if !ValidBackupID(id) {
			return nil, &jobs.CodedError{Code: "invalid_backup", Err: errors.New("LATEST pointer is malformed")}
		}
	}
	if !fileExists(filepath.Join(s.Cfg.BackupsDir(), "base", id)) {
		return nil, &jobs.CodedError{Code: "not_found", Err: fmt.Errorf("backup %s not found", id)}
	}
	rep, err := s.verify(ctx, jc, id)
	if rep == nil {
		return nil, err
	}
	res := map[string]any{"backup": id, "status": rep.Status, "files": rep.Files, "tocEntries": rep.TOCEntries, "problems": rep.Problems, "warnings": rep.Warnings}
	if err != nil || !p.Drill {
		return res, err
	}
	var dr *DrillReport
	drillErr := jc.Step("drill", func(ctx context.Context) error {
		var e error
		dr, e = s.runDrill(ctx, jc, id, rep)
		return e
	})
	if dr != nil {
		rep.Drill = dr
		_ = s.saveVerify(rep)
		res["drill"] = dr
	}
	return res, drillErr
}

// verify runs the manifest step and the archive step and records the result.
func (s *Service) verify(ctx context.Context, jc *jobs.JobContext, id string) (*VerifyReport, error) {
	dir := filepath.Join(s.Cfg.BackupsDir(), "base", id)
	var rep *VerifyReport
	if err := jc.Step("manifest", func(ctx context.Context) error {
		rep = VerifyManifest(dir, s.readHMACKey())
		rep.JobID = jc.ID()
		for _, w := range rep.Warnings {
			jc.Logf("warn", "%s", w)
		}
		for _, p := range rep.Problems {
			jc.Logf("error", "%s", p)
		}
		jc.Logf("info", "%d files, %d bytes, encryption %s, manifest authenticated: %v", rep.Files, rep.SizeBytes, rep.Encryption, rep.ManifestAuthenticated)
		if rep.Status != "valid" {
			return fmt.Errorf("manifest verification failed (%d problems)", len(rep.Problems))
		}
		return nil
	}); err != nil {
		if rep != nil {
			rep.VerifiedAt = s.Now().UTC().Truncate(time.Second)
			_ = s.saveVerify(rep)
		}
		return rep, err
	}
	archErr := jc.Step("archive", func(ctx context.Context) error {
		n, hasHistory, err := s.pgRestoreList(ctx, jc, id, rep)
		rep.TOCEntries, rep.HasSchemaHistory = n, hasHistory
		if err != nil {
			return err
		}
		if n == 0 {
			return errors.New("pg_restore --list found no entries")
		}
		if !hasHistory {
			rep.Warnings = append(rep.Warnings, "dump has no flyway_schema_history table")
		}
		jc.Logf("info", "pg_restore --list: %d TOC entries", n)
		return nil
	})
	if archErr != nil {
		if errors.Is(archErr, jobs.ErrCancelled) {
			return rep, archErr // a cancelled check says nothing about the backup
		}
		rep.Problems = append(rep.Problems, "archive check: "+archErr.Error())
	}
	rep.done()
	rep.VerifiedAt = s.Now().UTC().Truncate(time.Second)
	if err := jc.Step("record", func(context.Context) error { return s.saveVerify(rep) }); err != nil {
		return rep, err
	}
	if rep.Status != "valid" {
		return rep, &jobs.CodedError{Code: "backup_invalid", Err: fmt.Errorf("backup %s is invalid: %s", id, strings.Join(rep.Problems, "; "))}
	}
	return rep, nil
}

// pgRestoreList reads the dump's table of contents in a throw-away container (no network, read-only mounts).
func (s *Service) pgRestoreList(ctx context.Context, jc *jobs.JobContext, id string, rep *VerifyReport) (int, bool, error) {
	if s.BackupImage() == "" {
		return 0, false, errors.New("ULTRA_BACKUP_IMAGE is not set")
	}
	dump := "/backup/base/" + id + "/" + rep.DumpFile
	// Pass 1 reads the whole archive (authenticated decryption + every data block decompressed, SQL to /dev/null);
	// pass 2 prints the table of contents. pg_restore --list stops reading early, so pass 2 runs without pipefail
	// (the decrypting side would otherwise report SIGPIPE).
	var dec string
	switch {
	case strings.HasSuffix(rep.DumpFile, ".age"):
		dec = `age -d -i /run/secrets/ultra/backup_identity.txt "$1"`
	case strings.HasSuffix(rep.DumpFile, ".enc"):
		dec = `openssl enc -d -aes-256-cbc -pbkdf2 -iter 200000 -pass file:/run/secrets/ultra/BACKUP_PASSPHRASE -in "$1"`
	default:
		dec = `cat "$1"`
	}
	script := `set -eo pipefail; ` + dec + ` | pg_restore -f /dev/null; set +o pipefail; ` + dec + ` | pg_restore --list`
	spec := docker.CreateSpec{
		Image:      s.BackupImage(),
		Entrypoint: []string{"/bin/sh", "-c", script, "verify"},
		Cmd:        []string{dump},
		User:       "70:70",
		Mounts: []docker.Mount{
			mountOf(s.Cfg.BackupsMount, "/backup", true),
			mountOf(s.Cfg.RestoreSecretsMount, "/run/secrets/ultra", true),
		},
		NetworkMode: "none",
		MemoryBytes: 1 << 30,
	}
	var out []string
	code, err := s.runOneOff(ctx, jc, "verify", spec, &out)
	if err != nil {
		return 0, false, err
	}
	if code != 0 {
		return 0, false, fmt.Errorf("pg_restore --list exited with code %d", code)
	}
	n, hist := 0, false
	for _, l := range out {
		l = strings.TrimSpace(l)
		if l == "" || strings.HasPrefix(l, ";") {
			continue
		}
		n++
		if strings.Contains(l, " TABLE ") && strings.Contains(l, "flyway_schema_history") {
			hist = true
		}
	}
	return n, hist, nil
}
