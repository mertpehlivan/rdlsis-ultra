package ops

import (
	"archive/tar"
	"bytes"
	"context"
	"crypto/hmac"
	"crypto/sha256"
	"crypto/subtle"
	"encoding/base64"
	"encoding/hex"
	"encoding/json"
	"errors"
	"fmt"
	"io"
	"os"
	"path"
	"path/filepath"
	"regexp"
	"sort"
	"strings"
	"time"

	"rdlultra.net/agent/internal/auth"
	"rdlultra.net/agent/internal/docker"
	"rdlultra.net/agent/internal/fsutil"
	"rdlultra.net/agent/internal/jobs"
	"rdlultra.net/agent/internal/release"
	"rdlultra.net/agent/internal/version"
)

// Migration package (O7, kurulum-yonetimi §8, agent-protocol §5.9): everything needed to move an installation to a
// new server, in one file (*.ultra, a tar):
//
//	manifest.json   rdlultra.migration/v1 — versions, key ids, KDF parameters, the SHA-256 of every other entry;
//	                no secret value, no personal data
//	manifest.hmac   hex HMAC-SHA256 of manifest.json under the passphrase-derived MAC key
//	secrets.enc     passphrase-encrypted tar (migration_crypto.go): the bootstrap secrets (KEK, KEK history, DB /
//	                Valkey / S3 credentials, agent HMAC key, backup identity + recipients + HMAC key, public internal
//	                token), the certificate store (secrets/certs), config/caddy/tls (custom certificate, key, CA
//	                root), config/settings.json, config/installation-id, db-config.json (the active ops_setting
//	                document, app_setting with its KEK-sealed secrets, ops_backup_settings, ops_cert_state) and the
//	                erasure ledger (erasure-ledger.jsonl + head)
//	backup/<id>/... a full backup (top level and pgdata/) taken by the export (already age-encrypted, its own MANIFEST + HMAC)
//
// Export: job migration.export (four-eyes in the panel; root with typed confirmation on the CLI), passphrase in the
// job's in-memory secrets. Import on the new server: install.sh --restore runs `ultra migration unpack` (verify,
// decrypt, place files — before any secret is generated), starts the stack and runs `ultra migration import`
// (job migration.import prepare → backup.restore → migration.import finish).

const (
	MigrationSchema = "rdlultra.migration/v1"
	// migrationArtifactTTL: an exported package is removed from the host after this long (it holds every key).
	MigrationArtifactTTL = 24 * time.Hour
	ledgerPath           = "/var/lib/rdlultra/erasure-ledger"
	maxSecretsPayload    = 256 << 20
)

// migrationSecretFiles: top-level files of secrets/ carried by the package (setup_token is not: the target's own
// token is spent by the restored database's completed setup; staged *.next files make the export refuse). The
// fleet signing key (O8) travels with config/installation-id so that the board keeps recognising the installation.
var migrationSecretFiles = []string{"kek.b64", "kek_history.json", "db_password", "valkey_password", "s3_access_key",
	"s3_secret_key", "agent_hmac.key", "backup_hmac.key", "public_internal_token", "backup_identity.txt",
	"backup_recipients.txt", hbKeyFile}

// migrationRequiredSecrets must exist on the source.
var migrationRequiredSecrets = map[string]bool{"kek.b64": true, "db_password": true, "agent_hmac.key": true,
	"backup_hmac.key": true, "backup_identity.txt": true, "backup_recipients.txt": true}

// MigrationManifest is manifest.json.
type MigrationManifest struct {
	Schema    string    `json:"schema"`
	CreatedAt time.Time `json:"createdAt"`
	JobID     string    `json:"jobId"`
	Source    struct {
		InstallationID string `json:"installationId"`
		Version        string `json:"version"`
		Channel        string `json:"channel"`
		AgentVersion   string `json:"agentVersion"`
		Domain         string `json:"domain"`
		TLSMode        string `json:"tlsMode"`
		SettingsVer    int    `json:"settingsVersion"`
		SchemaVersion  string `json:"schemaVersion"`
	} `json:"source"`
	Keys struct {
		KekKid         string   `json:"kekKid"`
		KekHistoryKids []string `json:"kekHistoryKids"`
		AgentKeyID     string   `json:"agentKeyId"`
	} `json:"keys"`
	Backup struct {
		ID         string `json:"id"`
		Encryption string `json:"encryption"`
		Files      int    `json:"files"`
		SizeBytes  int64  `json:"sizeBytes"`
	} `json:"backup"`
	Crypto struct {
		KDF        string `json:"kdf"`
		Iterations int    `json:"iterations"`
		Salt       string `json:"salt"`
		Cipher     string `json:"cipher"`
		KeyCheck   string `json:"keyCheck"`
	} `json:"crypto"`
	Contents []string  `json:"contents"` // names inside secrets.enc (no values)
	Files    []MigFile `json:"files"`
}

// MigFile is one tar entry after the manifest.
type MigFile struct {
	Path   string `json:"path"`
	Size   int64  `json:"size"`
	SHA256 string `json:"sha256"`
}

type migrationExportParams struct{}

type migrationSecrets struct {
	Passphrase string `json:"passphrase"`
}

func validateMigrationExport(raw json.RawMessage) (json.RawMessage, error) {
	var p migrationExportParams
	if err := decodeParams(raw, &p); err != nil {
		return nil, err
	}
	return json.Marshal(p)
}

// ValidatePassphrase: 12–1024 bytes, not only whitespace.
func ValidatePassphrase(p string) error {
	if len(strings.TrimSpace(p)) < 12 {
		return errors.New("the passphrase must be at least 12 characters")
	}
	if len(p) > 1024 {
		return errors.New("the passphrase is longer than 1024 bytes")
	}
	return nil
}

func validateMigrationSecrets(raw json.RawMessage) error {
	var s migrationSecrets
	dec := json.NewDecoder(bytes.NewReader(raw))
	dec.DisallowUnknownFields()
	if err := dec.Decode(&s); err != nil {
		return errors.New("secrets must be {\"passphrase\": \"…\"}")
	}
	return ValidatePassphrase(s.Passphrase)
}

func (s *Service) migrationDir() string { return filepath.Join(s.Cfg.StateDir(), "migration") }

// ---- export

func (s *Service) runMigrationExport(ctx context.Context, jc *jobs.JobContext) (any, error) {
	var sec migrationSecrets
	if err := jc.Secrets(&sec); err != nil || ValidatePassphrase(sec.Passphrase) != nil {
		return nil, &jobs.CodedError{Code: "invalid_params", Err: errors.New("a passphrase of at least 12 characters is required (secrets.passphrase)")}
	}
	jc.Redact(sec.Passphrase)
	work := filepath.Join(s.migrationDir(), "work-"+jc.ID())
	defer os.RemoveAll(work)
	m := &MigrationManifest{Schema: MigrationSchema, JobID: jc.ID()}
	inner := map[string][]byte{}

	if err := jc.Step("preflight", func(ctx context.Context) error {
		for _, n := range []string{fileKekNext, fileAgentKeyNext} {
			if fileExists(s.secretPath(n)) {
				return &jobs.CodedError{Code: "conflict", Err: fmt.Errorf("a key rotation is unfinished (%s exists): complete or roll it back first", n)}
			}
		}
		for n := range migrationRequiredSecrets {
			if !fileExists(s.secretPath(n)) {
				return &jobs.CodedError{Code: "not_configured", Err: fmt.Errorf("secrets/%s is missing", n)}
			}
		}
		in, err := installedSettings(s.Cfg.ConfigDir())
		if err != nil {
			return err
		}
		m.Source.Version, m.Source.Channel, m.Source.AgentVersion = s.Version(), s.Channel(), version.Version
		m.Source.Domain, m.Source.TLSMode, m.Source.SettingsVer = in.Settings.Site.Domain, in.Settings.TLS.Mode, in.Version
		if b, err := os.ReadFile(filepath.Join(s.Cfg.ConfigDir(), "installation-id")); err == nil {
			m.Source.InstallationID = strings.TrimSpace(string(b))
		}
		k, err := s.readKekFile(fileKek)
		if err != nil {
			return err
		}
		m.Keys.KekKid = kekKid(k)
		m.Keys.KekHistoryKids = []string{}
		if h, err := s.readKekHistory(); err == nil {
			for _, e := range h.Entries {
				m.Keys.KekHistoryKids = append(m.Keys.KekHistoryKids, e.Kid)
			}
		} else {
			return err
		}
		if ak, err := s.readAgentKey(fileAgentKey); err == nil {
			m.Keys.AgentKeyID = auth.KeyID(ak)
		}
		if d, err := diskUsage(s.Cfg.Home); err == nil {
			if sum := s.backupSummary(); sum != nil && sum.Latest != "" {
				for _, b := range mustBackups(s) {
					if b.ID == sum.Latest && uint64(b.SizeBytes)*3 > d.FreeBytes {
						return &jobs.CodedError{Code: "disk_full", Err: fmt.Errorf("about %d MiB free; the backup and the package need about %d MiB", d.FreeBytes>>20, uint64(b.SizeBytes)*3>>20)}
					}
				}
			}
		}
		jc.Logf("info", "exporting %s (settings v%d, KEK %s with %d retired keys)", m.Source.Version, m.Source.SettingsVer, m.Keys.KekKid, len(m.Keys.KekHistoryKids))
		return nil
	}); err != nil {
		return nil, err
	}

	var backupID string
	if err := jc.Step("backup", func(ctx context.Context) error {
		id, rep, err := s.takeBackup(ctx, jc)
		if err != nil {
			return err
		}
		backupID = id
		m.Backup.ID, m.Backup.Encryption, m.Backup.Files, m.Backup.SizeBytes = id, rep.Encryption, rep.Files, rep.SizeBytes
		if b, err := os.ReadFile(filepath.Join(s.Cfg.BackupsDir(), "base", id, "schema-version.txt")); err == nil {
			m.Source.SchemaVersion, _, _ = strings.Cut(strings.TrimSpace(string(b)), "|")
		}
		return nil
	}); err != nil {
		return nil, err
	}

	if err := jc.Step("collect", func(ctx context.Context) error {
		for _, n := range migrationSecretFiles {
			b, err := os.ReadFile(s.secretPath(n))
			if errors.Is(err, os.ErrNotExist) {
				continue
			}
			if err != nil {
				return err
			}
			inner["secrets/"+n] = b
		}
		if err := collectTree(certStoreDir(s.Cfg.ConfigDir()), "secrets/certs", inner); err != nil {
			return err
		}
		if err := collectTree(filepath.Join(s.Cfg.ConfigDir(), "caddy", "tls"), "config/caddy/tls", inner); err != nil {
			return err
		}
		for _, n := range []string{"settings.json", "installation-id"} {
			if b, err := os.ReadFile(filepath.Join(s.Cfg.ConfigDir(), n)); err == nil {
				inner["config/"+n] = b
			}
		}
		if err := fsutil.MkdirPrivate(work, 0o700); err != nil {
			return err
		}
		out := filepath.Join(work, "out")
		if err := os.MkdirAll(out, 0o700); err != nil {
			return err
		}
		if err := os.Chmod(out, 0o777); err != nil { // the job containers run as the data owners; the parent is 0700
			return err
		}
		if err := s.exportDBConfig(ctx, jc, out); err != nil {
			return fmt.Errorf("database settings: %w", err)
		}
		b, err := os.ReadFile(filepath.Join(out, "db-config.json"))
		if err != nil || !json.Valid(bytes.TrimSpace(b)) {
			return errors.New("database settings export is not valid JSON")
		}
		inner["db-config.json"] = bytes.TrimSpace(b)
		_ = os.Remove(filepath.Join(out, "db-config.json"))
		n, err := s.copyLedgerOut(ctx, jc, out)
		if err != nil {
			return fmt.Errorf("erasure ledger: %w", err)
		}
		for _, f := range []string{"erasure-ledger.jsonl", "erasure-ledger.head"} {
			if b, err := os.ReadFile(filepath.Join(out, f)); err == nil {
				inner["ledger/"+f] = b
			}
		}
		jc.Logf("info", "collected %d files (%d secret files, erasure ledger: %d files)", len(inner), len(migrationSecretFiles), n)
		return nil
	}); err != nil {
		return nil, err
	}

	var art jobs.Artifact
	if err := jc.Step("package", func(ctx context.Context) error {
		dir, err := jc.ArtifactDir()
		if err != nil {
			return err
		}
		inst := SafeEntryName(m.Source.InstallationID)
		if len(inst) > 8 {
			inst = inst[:8]
		}
		name := "rdlultra-migration-" + inst + "-" + s.Now().UTC().Format("20060102T150405Z") + ".ultra"
		p := filepath.Join(dir, name)
		if err := s.writeMigrationPackage(p, m, inner, sec.Passphrase, backupID); err != nil {
			_ = os.Remove(p)
			return err
		}
		sum, err := sha256File(p)
		if err != nil {
			return err
		}
		st, err := os.Stat(p)
		if err != nil {
			return err
		}
		art = jobs.Artifact{Name: name, Size: st.Size(), SHA256: sum}
		jc.Logf("info", "package %s: %d bytes, sha256 %s; it is removed from this server after 24 hours", name, st.Size(), sum)
		return jc.SetArtifact(art)
	}); err != nil {
		return nil, err
	}
	for k := range inner { // drop plaintext copies early
		delete(inner, k)
	}
	return map[string]any{"artifact": art, "backup": backupID, "version": m.Source.Version, "kekKid": m.Keys.KekKid,
		"kekHistoryKids": m.Keys.KekHistoryKids, "expiresAt": s.Now().Add(MigrationArtifactTTL).UTC().Truncate(time.Second),
		"reminder": "after the new server is running: shut this server down (or stop its stack) and point DNS to the new server"}, nil
}

func mustBackups(s *Service) []BackupEntry {
	bl, err := s.Backups()
	if err != nil {
		return nil
	}
	return bl.Backups
}

// collectTree adds every regular file below root (no symlinks) under prefix.
func collectTree(root, prefix string, into map[string][]byte) error {
	return filepath.WalkDir(root, func(p string, d os.DirEntry, err error) error {
		if err != nil {
			if errors.Is(err, os.ErrNotExist) {
				return nil
			}
			return err
		}
		if d.Type()&os.ModeSymlink != 0 {
			return fmt.Errorf("%s is a symlink", p)
		}
		if !d.Type().IsRegular() {
			return nil
		}
		rel, err := filepath.Rel(root, p)
		if err != nil {
			return err
		}
		b, err := os.ReadFile(p)
		if err != nil {
			return err
		}
		into[prefix+"/"+filepath.ToSlash(rel)] = b
		return nil
	})
}

// dbConfigSQL writes the configuration rows the package carries (informative copy: the database itself travels in
// the backup) to /out/db-config.json.
const dbConfigSQL = `\o /out/db-config.json
select json_build_object(
  'opsSetting', (select json_build_object('version', version, 'state', state, 'source', source, 'settings', settings)
                 from ops_setting where state in ('APPLIED', 'INSTALLED') order by version desc limit 1),
  'appSetting', (select coalesce(json_agg(json_build_object('section', section, 'value', value, 'version', version,
                 'secretSealed', translate(encode(secret, 'base64'), E'\n', ''))), '[]'::json) from app_setting),
  'backupSettings', (select coalesce(json_agg(row_to_json(b)), '[]'::json) from ops_backup_settings b),
  'certState', (select coalesce(json_agg(row_to_json(c)), '[]'::json) from ops_cert_state c));
\o
`

func (s *Service) exportDBConfig(ctx context.Context, jc runner, out string) error {
	pw, err := readTrim(s.secretPath(fileDBPassword))
	if err != nil {
		return err
	}
	script := `set -eu
IFS= read -r PGPASSWORD
export PGPASSWORD
exec psql -X -q -A -t -v ON_ERROR_STOP=1 -h postgres -U "$1" -d "$1" -f -`
	spec := s.toolSpec(pgUser, s.Cfg.StackNetwork, script, docker.Mount{Type: "bind", Source: filepath.ToSlash(out), Target: "/out"})
	spec.Cmd = []string{dbRole}
	spec.MemoryBytes = 256 << 20
	return s.runTool(ctx, jc, "dbconfig", spec, nil, []byte(pw+"\n"+dbConfigSQL))
}

// ledgerOwner: uid:gid owning the erasure ledger volume root (read by a capability-less root container).
func (s *Service) ledgerVolume(ctx context.Context, jc runner) (vol, owner string, err error) {
	vol, _, err = s.volumeOf(ctx, "api", ledgerPath)
	if err != nil {
		return "", "", err
	}
	if vol == "" {
		return "", "", errors.New("the api service has no erasure ledger volume")
	}
	var out []string
	spec := s.toolSpec(rootUser, "", `stat -c 'owner=%u:%g' /ledger`, docker.Mount{Type: "volume", Source: vol, Target: "/ledger", ReadOnly: true})
	if err := s.runTool(ctx, jc, "ledgerowner", spec, &out, nil); err != nil {
		return "", "", err
	}
	owner = keyValues(out)["owner"]
	if !regexp.MustCompile(`^[0-9]+:[0-9]+$`).MatchString(owner) {
		return "", "", fmt.Errorf("unexpected ledger volume owner %q", owner)
	}
	return vol, owner, nil
}

func (s *Service) copyLedgerOut(ctx context.Context, jc runner, out string) (int, error) {
	vol, owner, err := s.ledgerVolume(ctx, jc)
	if err != nil {
		return 0, err
	}
	spec := s.toolSpec(owner, "", `set -eu; n=0; for f in /ledger/erasure-ledger.jsonl /ledger/erasure-ledger.head; do
  if [ -f "$f" ]; then cp "$f" /out/; n=$((n+1)); fi; done; echo "files=$n"`,
		docker.Mount{Type: "volume", Source: vol, Target: "/ledger", ReadOnly: true},
		docker.Mount{Type: "bind", Source: filepath.ToSlash(out), Target: "/out"})
	var lines []string
	if err := s.runTool(ctx, jc, "ledger", spec, &lines, nil); err != nil {
		return 0, err
	}
	n := 0
	_, _ = fmt.Sscanf(keyValues(lines)["files"], "%d", &n)
	return n, nil
}

// innerTar builds the secrets tar deterministically (sorted names, fixed times, mode 0600).
func innerTar(files map[string][]byte, at time.Time) ([]byte, []string, error) {
	names := make([]string, 0, len(files))
	for n := range files {
		names = append(names, n)
	}
	sort.Strings(names)
	var buf bytes.Buffer
	tw := tar.NewWriter(&buf)
	for _, n := range names {
		if err := tw.WriteHeader(&tar.Header{Name: n, Mode: 0o600, Size: int64(len(files[n])), ModTime: at, Typeflag: tar.TypeReg, Format: tar.FormatPAX}); err != nil {
			return nil, nil, err
		}
		if _, err := tw.Write(files[n]); err != nil {
			return nil, nil, err
		}
	}
	if err := tw.Close(); err != nil {
		return nil, nil, err
	}
	return buf.Bytes(), names, nil
}

func (s *Service) writeMigrationPackage(p string, m *MigrationManifest, inner map[string][]byte, passphrase, backupID string) error {
	now := s.Now().UTC().Truncate(time.Second)
	m.CreatedAt = now
	plain, names, err := innerTar(inner, now)
	if err != nil {
		return err
	}
	m.Contents = names
	salt, err := randomBytes(16)
	if err != nil {
		return err
	}
	keys, err := deriveMigrationKeys(passphrase, salt, MigrationKDFIterations)
	if err != nil {
		return err
	}
	enc, err := sealStream(keys.enc, plain)
	clear(plain)
	if err != nil {
		return err
	}
	m.Crypto.KDF, m.Crypto.Iterations, m.Crypto.Salt = "pbkdf2-hmac-sha256", MigrationKDFIterations, base64.StdEncoding.EncodeToString(salt)
	m.Crypto.Cipher, m.Crypto.KeyCheck = "aes-256-gcm-stream64k", base64.StdEncoding.EncodeToString(keys.keyCheck())
	es := sha256.Sum256(enc)
	m.Files = []MigFile{{Path: "secrets.enc", Size: int64(len(enc)), SHA256: hex.EncodeToString(es[:])}}
	bdir := filepath.Join(s.Cfg.BackupsDir(), "base", backupID)
	bfiles, err := backupPackageFiles(bdir)
	if err != nil {
		return err
	}
	for _, rel := range bfiles {
		fp := filepath.Join(bdir, filepath.FromSlash(rel))
		sum, err := sha256File(fp)
		if err != nil {
			return err
		}
		st, err := os.Stat(fp)
		if err != nil {
			return err
		}
		m.Files = append(m.Files, MigFile{Path: "backup/" + backupID + "/" + rel, Size: st.Size(), SHA256: sum})
	}
	mb, err := json.MarshalIndent(m, "", "  ")
	if err != nil {
		return err
	}
	mac := hex.EncodeToString(keys.hmac(mb))
	f, err := os.OpenFile(p, os.O_WRONLY|os.O_CREATE|os.O_EXCL, 0o600)
	if err != nil {
		return err
	}
	defer f.Close()
	tw := tar.NewWriter(f)
	put := func(name string, b []byte) error {
		if err := tw.WriteHeader(&tar.Header{Name: name, Mode: 0o600, Size: int64(len(b)), ModTime: now, Typeflag: tar.TypeReg, Format: tar.FormatPAX}); err != nil {
			return err
		}
		_, err := tw.Write(b)
		return err
	}
	if err := put("manifest.json", mb); err != nil {
		return err
	}
	if err := put("manifest.hmac", []byte(mac+"\n")); err != nil {
		return err
	}
	if err := put("secrets.enc", enc); err != nil {
		return err
	}
	for i, n := range bfiles {
		mf := m.Files[i+1]
		if err := tw.WriteHeader(&tar.Header{Name: mf.Path, Mode: 0o600, Size: mf.Size, ModTime: now, Typeflag: tar.TypeReg, Format: tar.FormatPAX}); err != nil {
			return err
		}
		src, err := os.Open(filepath.Join(bdir, filepath.FromSlash(n)))
		if err != nil {
			return err
		}
		h := sha256.New()
		_, err = io.Copy(io.MultiWriter(tw, h), io.LimitReader(src, mf.Size))
		src.Close()
		if err != nil {
			return err
		}
		if hex.EncodeToString(h.Sum(nil)) != mf.SHA256 {
			return fmt.Errorf("backup file %s changed while it was packaged", n)
		}
	}
	if err := tw.Close(); err != nil {
		return err
	}
	return f.Sync()
}

var backupFileRe = regexp.MustCompile(`^[A-Za-z0-9][A-Za-z0-9._-]{0,127}$`)

// backupPackageFiles lists the regular files of a backup directory as slash-separated relative paths: the top level
// (dump, objects, MANIFEST) and one level of subdirectories (pgdata/: the physical base backup and its WAL, which the
// MANIFEST lists and a restore needs). Links, deeper levels and unexpected names fail the export instead of producing
// an incomplete package.
func backupPackageFiles(bdir string) ([]string, error) {
	var out []string
	err := filepath.WalkDir(bdir, func(p string, d os.DirEntry, err error) error {
		if err != nil {
			return err
		}
		rel, err := filepath.Rel(bdir, p)
		if err != nil {
			return err
		}
		if rel == "." {
			return nil
		}
		rel = filepath.ToSlash(rel)
		parts := strings.Split(rel, "/")
		for _, seg := range parts {
			if !backupFileRe.MatchString(seg) {
				return fmt.Errorf("backup %s: unexpected name %q", filepath.Base(bdir), rel)
			}
		}
		switch {
		case d.IsDir() && len(parts) == 1:
			return nil
		case d.Type().IsRegular() && len(parts) <= 2:
			out = append(out, rel)
			return nil
		}
		return fmt.Errorf("backup %s: unexpected entry %q (only files and one level of directories are packaged)", filepath.Base(bdir), rel)
	})
	if err != nil {
		return nil, err
	}
	if len(out) == 0 {
		return nil, fmt.Errorf("backup %s has no files", filepath.Base(bdir))
	}
	return out, nil
}

// ---- verify / unpack (host CLI; no agent and no Docker needed)

// MigrationProblem codes: wrong_passphrase, tampered, version_incompatible, invalid_package.
type MigrationError struct {
	Code string
	Err  error
}

func (e *MigrationError) Error() string { return e.Code + ": " + e.Err.Error() }
func (e *MigrationError) Unwrap() error { return e.Err }

func migErr(code string, f string, a ...any) error {
	return &MigrationError{Code: code, Err: fmt.Errorf(f, a...)}
}

// MigrationContents is a verified, decrypted package.
type MigrationContents struct {
	Manifest *MigrationManifest
	Secrets  map[string][]byte // inner tar entries
	// BackupDir: where the backup files were written (unpack), "" for verify only
	BackupDir string
}

var migPathRe = regexp.MustCompile(`^(secrets\.enc|backup/[0-9]{8}T[0-9]{6}Z/([A-Za-z0-9][A-Za-z0-9._-]{0,127}/)?[A-Za-z0-9][A-Za-z0-9._-]{0,127})$`)

// VersionAllowed: the target release may import a package of source: same major, target not older.
func VersionAllowed(source, target string) error {
	if !release.IsSemver(source) || !release.IsSemver(target) {
		return migErr("version_incompatible", "versions %q → %q are not comparable", source, target)
	}
	if strings.Split(source, ".")[0] != strings.Split(target, ".")[0] {
		return migErr("version_incompatible", "the package is from %s; %s is a different major version: install %s.x on the new server first, then update", source, target, strings.Split(source, ".")[0])
	}
	if release.Compare(target, source) < 0 {
		return migErr("version_incompatible", "the package is from %s, newer than the release to install (%s): install %s or newer", source, target, source)
	}
	return nil
}

// OpenMigrationPackage verifies a package and decrypts its secrets. With backupDest set, the backup files are
// written below it (backupDest/<id>/…, files 0640, directories 0750) while they are hashed; on any error nothing
// written there is left behind. targetVersion "" skips the version policy.
func OpenMigrationPackage(r io.Reader, passphrase, targetVersion, backupDest string) (*MigrationContents, error) {
	tr := tar.NewReader(r)
	next := func(want string, max int64) ([]byte, error) {
		h, err := tr.Next()
		if err != nil {
			return nil, migErr("invalid_package", "not a migration package (%v)", err)
		}
		if h.Name != want || h.Typeflag != tar.TypeReg || h.Size > max {
			return nil, migErr("invalid_package", "expected %s, found %q", want, h.Name)
		}
		return io.ReadAll(io.LimitReader(tr, max))
	}
	mb, err := next("manifest.json", 1<<20)
	if err != nil {
		return nil, err
	}
	macHex, err := next("manifest.hmac", 256)
	if err != nil {
		return nil, err
	}
	var m MigrationManifest
	if err := json.Unmarshal(mb, &m); err != nil || m.Schema != MigrationSchema {
		return nil, migErr("invalid_package", "manifest.json is not %s", MigrationSchema)
	}
	salt, err := base64.StdEncoding.DecodeString(m.Crypto.Salt)
	if err != nil || m.Crypto.KDF != "pbkdf2-hmac-sha256" || m.Crypto.Cipher != "aes-256-gcm-stream64k" {
		return nil, migErr("invalid_package", "unknown package encryption")
	}
	keys, err := deriveMigrationKeys(passphrase, salt, m.Crypto.Iterations)
	if err != nil {
		return nil, &MigrationError{Code: "wrong_passphrase", Err: ErrWrongPassphrase}
	}
	kc, _ := base64.StdEncoding.DecodeString(m.Crypto.KeyCheck)
	if subtle.ConstantTimeCompare(kc, keys.keyCheck()) != 1 {
		return nil, &MigrationError{Code: "wrong_passphrase", Err: ErrWrongPassphrase}
	}
	gotMac, err := hex.DecodeString(strings.TrimSpace(string(macHex)))
	if err != nil || !hmac.Equal(gotMac, keys.hmac(mb)) {
		return nil, &MigrationError{Code: "tampered", Err: fmt.Errorf("manifest authentication failed: %w", ErrTampered)}
	}
	if targetVersion != "" {
		if err := VersionAllowed(m.Source.Version, targetVersion); err != nil {
			return nil, err
		}
	}
	want := map[string]MigFile{}
	for _, f := range m.Files {
		if !migPathRe.MatchString(f.Path) || (strings.HasPrefix(f.Path, "backup/") && !strings.HasPrefix(f.Path, "backup/"+m.Backup.ID+"/")) {
			return nil, migErr("tampered", "manifest lists an invalid path %q", f.Path)
		}
		want[f.Path] = f
	}
	out := &MigrationContents{Manifest: &m}
	var written []string
	cleanup := func() {
		for i := len(written) - 1; i >= 0; i-- {
			_ = os.RemoveAll(written[i])
		}
	}
	var enc []byte
	seen := map[string]bool{}
	for {
		h, err := tr.Next()
		if err == io.EOF {
			break
		}
		if err != nil {
			cleanup()
			return nil, migErr("tampered", "archive damaged: %v", err)
		}
		f, ok := want[h.Name]
		if !ok || seen[h.Name] || h.Typeflag != tar.TypeReg || h.Size != f.Size {
			cleanup()
			return nil, migErr("tampered", "unexpected entry %q", h.Name)
		}
		seen[h.Name] = true
		hs := sha256.New()
		var dst io.Writer = io.Discard
		var file *os.File
		if h.Name == "secrets.enc" {
			if h.Size > maxSecretsPayload {
				cleanup()
				return nil, migErr("tampered", "secrets.enc too large")
			}
			buf := bytes.NewBuffer(make([]byte, 0, h.Size))
			if _, err := io.Copy(io.MultiWriter(buf, hs), tr); err != nil {
				cleanup()
				return nil, migErr("tampered", "read %s: %v", h.Name, err)
			}
			enc = buf.Bytes()
		} else {
			if backupDest != "" {
				dir := filepath.Join(backupDest, m.Backup.ID)
				if len(written) == 0 {
					if _, err := os.Lstat(dir); err == nil {
						return nil, migErr("conflict", "backup %s already exists in %s", m.Backup.ID, backupDest)
					}
					if err := os.MkdirAll(dir, 0o750); err != nil {
						return nil, err
					}
					written = append(written, dir)
				}
				// migPathRe allows one subdirectory (pgdata/); every segment starts with a letter or digit
				rel := strings.TrimPrefix(h.Name, "backup/"+m.Backup.ID+"/")
				if sub := path.Dir(rel); sub != "." {
					if err := os.MkdirAll(filepath.Join(dir, filepath.FromSlash(sub)), 0o750); err != nil {
						cleanup()
						return nil, err
					}
				}
				file, err = os.OpenFile(filepath.Join(dir, filepath.FromSlash(rel)), os.O_WRONLY|os.O_CREATE|os.O_EXCL, 0o640)
				if err != nil {
					cleanup()
					return nil, err
				}
				dst = file
			}
			_, err := io.Copy(io.MultiWriter(dst, hs), tr)
			if file != nil {
				if err == nil {
					err = file.Sync()
				}
				if cerr := file.Close(); err == nil {
					err = cerr
				}
			}
			if err != nil {
				cleanup()
				return nil, migErr("tampered", "read %s: %v", h.Name, err)
			}
		}
		if hex.EncodeToString(hs.Sum(nil)) != f.SHA256 {
			cleanup()
			return nil, &MigrationError{Code: "tampered", Err: fmt.Errorf("%s: SHA-256 mismatch: %w", h.Name, ErrTampered)}
		}
	}
	for p := range want {
		if !seen[p] {
			cleanup()
			return nil, migErr("tampered", "%s is missing from the package", p)
		}
	}
	plain, err := openStream(keys.enc, enc)
	if err != nil {
		cleanup()
		return nil, &MigrationError{Code: "tampered", Err: fmt.Errorf("secrets.enc: %w", err)}
	}
	out.Secrets = map[string][]byte{}
	itr := tar.NewReader(bytes.NewReader(plain))
	for {
		h, err := itr.Next()
		if err == io.EOF {
			break
		}
		if err != nil || h.Typeflag != tar.TypeReg || !safeInnerName(h.Name) {
			cleanup()
			return nil, migErr("tampered", "secrets archive entry %q rejected", h.Name)
		}
		b, err := io.ReadAll(io.LimitReader(itr, maxSecretsPayload))
		if err != nil {
			cleanup()
			return nil, migErr("tampered", "secrets archive: %v", err)
		}
		out.Secrets[h.Name] = b
	}
	for _, n := range []string{"secrets/kek.b64", "secrets/db_password", "secrets/agent_hmac.key", "secrets/backup_identity.txt"} {
		if _, ok := out.Secrets[n]; !ok {
			cleanup()
			return nil, migErr("invalid_package", "%s is missing from the package", n)
		}
	}
	if backupDest != "" {
		out.BackupDir = filepath.Join(backupDest, m.Backup.ID)
	}
	return out, nil
}

var innerNameRe = regexp.MustCompile(`^(secrets/[A-Za-z0-9._-]+|secrets/certs/[0-9a-f]{64}/[A-Za-z0-9._-]+|config/caddy/tls/[A-Za-z0-9._-]+|config/(settings\.json|installation-id)|db-config\.json|ledger/erasure-ledger\.(jsonl|head))$`)

func safeInnerName(n string) bool {
	return innerNameRe.MatchString(n) && !strings.Contains(n, "..")
}

// ---- status

// MigrationStatus: the packages present on this host and the import record (migration.status).
func (s *Service) MigrationStatus() map[string]any {
	out := map[string]any{"imported": nil, "pending": nil, "artifactTtlHours": int(MigrationArtifactTTL.Hours())}
	for k, f := range map[string]string{"imported": "imported.json", "pending": "pending.json"} {
		if b, err := os.ReadFile(filepath.Join(s.migrationDir(), f)); err == nil {
			var v map[string]any
			if json.Unmarshal(b, &v) == nil {
				out[k] = v
			}
		}
	}
	return out
}
