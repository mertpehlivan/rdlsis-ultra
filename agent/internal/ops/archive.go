package ops

import (
	"archive/tar"
	"bufio"
	"fmt"
	"io"
	"os"
	"path/filepath"
	"strings"
	"time"

	"rdlultra.net/agent/internal/problem"
)

// backup.download (agent-protocol §5, O4): one verified, encrypted backup as an uncompressed USTAR stream of exactly
// the files its manifest lists plus the manifest and its HMAC — still encrypted, nothing else of the backup disk.
// The API issues the one-time link and audits; the agent only serves a backup id that verifies at request time.

// BackupArchive is a prepared archive of one backup.
type BackupArchive struct {
	ID    string
	Size  int64
	dir   string
	files []archiveFile
}

type archiveFile struct {
	rel  string
	size int64
	mod  time.Time
}

// ArchiveName is the download file name of a backup.
func (a *BackupArchive) ArchiveName() string { return "rdlultra-backup-" + a.ID + ".tar" }

// PrepareBackupArchive verifies the backup now and computes the exact stream length.
func (s *Service) PrepareBackupArchive(id string) (*BackupArchive, error) {
	if !ValidBackupID(id) {
		return nil, problem.BadRequest("invalid_backup", "backup must be a timestamp id like 20261105T023000Z")
	}
	dir := filepath.Join(s.Cfg.BackupsDir(), "base", id)
	if !fileExists(dir) {
		return nil, problem.NotFound("backup " + id + " not found")
	}
	rep := VerifyManifest(dir, s.readHMACKey())
	if rep.Status != "valid" {
		return nil, problem.Conflict("backup_invalid", "backup "+id+" does not verify: "+strings.Join(rep.Problems, "; "))
	}
	if rep.Encryption == "none" {
		return nil, problem.Conflict("backup_unencrypted", "backup "+id+" is not encrypted; only encrypted backups can be downloaded")
	}
	rels, err := manifestFiles(dir)
	if err != nil {
		return nil, err
	}
	rels = append(rels, manifestName)
	if fileExists(filepath.Join(dir, hmacName)) {
		rels = append(rels, hmacName)
	}
	a := &BackupArchive{ID: id, dir: dir}
	for _, rel := range rels {
		st, err := os.Lstat(filepath.Join(dir, filepath.FromSlash(rel)))
		if err != nil || !st.Mode().IsRegular() {
			return nil, problem.Conflict("backup_invalid", "backup file "+rel+" is not a regular file")
		}
		f := archiveFile{rel: rel, size: st.Size(), mod: st.ModTime().UTC().Truncate(time.Second)}
		if len(a.prefixed(rel)) > 255 {
			return nil, problem.Conflict("backup_invalid", "backup file name too long: "+rel)
		}
		a.files = append(a.files, f)
		a.Size += 512 + (f.size+511)/512*512
	}
	a.Size += 1024 // two zero blocks end the archive
	return a, nil
}

func (a *BackupArchive) prefixed(rel string) string { return "rdlultra-backup-" + a.ID + "/" + rel }

// manifestFiles lists the paths of a (verified) manifest.
func manifestFiles(dir string) ([]string, error) {
	f, err := os.Open(filepath.Join(dir, manifestName))
	if err != nil {
		return nil, err
	}
	defer f.Close()
	var out []string
	sc := bufio.NewScanner(f)
	for sc.Scan() {
		line := strings.TrimSpace(sc.Text())
		if line == "" {
			continue
		}
		m := manifestLineRe.FindStringSubmatch(line)
		if m == nil {
			return nil, fmt.Errorf("malformed manifest line")
		}
		out = append(out, strings.TrimPrefix(m[2], "./"))
	}
	return out, sc.Err()
}

// WriteTo streams the archive. A file that changed size since PrepareBackupArchive aborts the stream (the
// receiver then sees a short body against the announced Content-Length).
func (a *BackupArchive) WriteTo(w io.Writer) (int64, error) {
	cw := &countingWriter{w: w}
	tw := tar.NewWriter(cw)
	for _, f := range a.files {
		hdr := &tar.Header{
			Typeflag: tar.TypeReg, Name: a.prefixed(f.rel), Size: f.size, Mode: 0o600, ModTime: f.mod,
			Uname: "rdlultra", Gname: "rdlultra", Format: tar.FormatUSTAR,
		}
		if err := tw.WriteHeader(hdr); err != nil {
			return cw.n, err
		}
		in, err := os.Open(filepath.Join(a.dir, filepath.FromSlash(f.rel)))
		if err != nil {
			return cw.n, err
		}
		n, err := io.Copy(tw, io.LimitReader(in, f.size))
		in.Close()
		if err != nil {
			return cw.n, err
		}
		if n != f.size {
			return cw.n, fmt.Errorf("%s changed while streaming", f.rel)
		}
	}
	if err := tw.Close(); err != nil {
		return cw.n, err
	}
	return cw.n, nil
}

type countingWriter struct {
	w io.Writer
	n int64
}

func (c *countingWriter) Write(p []byte) (int, error) {
	n, err := c.w.Write(p)
	c.n += int64(n)
	return n, err
}
