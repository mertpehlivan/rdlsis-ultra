package ops

import (
	"bytes"
	"context"
	"encoding/json"
	"errors"
	"fmt"
	"os"
	"path/filepath"
	"sort"
	"strings"
	"time"

	"rdlultra.net/agent/internal/docker"
	"rdlultra.net/agent/internal/fsutil"
	"rdlultra.net/agent/internal/jobs"
)

// Import of a migration package on the new server (O7). Two halves:
//
//   - UnpackMigration runs in the host CLI (`ultra migration unpack`, called by install.sh --restore before any secret
//     is generated): verifies and decrypts the package, writes the backup into backups/base/<id>, the secrets into
//     secrets/, the certificate store, config/caddy/tls, config/settings.json (with the new domain when it changes)
//     and config/installation-id, and stages the erasure ledger and db-config.json in agent/state/migration/import/.
//   - job migration.import (CLI only) with phase "prepare" stops postgres/api/web/backup, clears the new server's own
//     WAL archive (another database system: its segments would collide with the imported ones) and loads the staged
//     ledger into the erasure ledger volume; then the CLI runs backup.restore of the packaged backup (break-glass);
//     phase "finish" checks the restored configuration rows against db-config.json and records imported.json.

// UnpackOptions for UnpackMigration.
type UnpackOptions struct {
	Home          string
	Package       string
	Passphrase    string
	TargetVersion string // release being installed ("" = no version policy)
	Domain        string // new public domain ("" = keep)
	Force         bool   // replace differing existing secrets (an earlier, abandoned install on this server)
	Now           func() time.Time
}

// UnpackResult reports what was placed.
type UnpackResult struct {
	BackupID        string   `json:"backupId"`
	SourceVersion   string   `json:"sourceVersion"`
	SourceDomain    string   `json:"sourceDomain"`
	Domain          string   `json:"domain"`
	DomainChanged   bool     `json:"domainChanged"`
	TLSMode         string   `json:"tlsMode"`
	TLSModeChanged  bool     `json:"tlsModeChanged"`
	SettingsVersion int      `json:"settingsVersion"`
	KekKid          string   `json:"kekKid"`
	Files           int      `json:"files"`
	Notes           []string `json:"notes"`
}

// pendingImport is agent/state/migration/pending.json.
type pendingImport struct {
	UnpackResult
	SourceInstallationID string    `json:"sourceInstallationId"`
	UnpackedAt           time.Time `json:"unpackedAt"`
	Prepared             bool      `json:"prepared"`
	PreparedAt           time.Time `json:"preparedAt,omitzero"`
}

// UnpackMigration verifies the package and places its contents (see above). Root only.
func UnpackMigration(o UnpackOptions) (*UnpackResult, error) {
	if o.Now == nil {
		o.Now = time.Now
	}
	home := filepath.Clean(o.Home)
	secretsDir := filepath.Join(home, "secrets")
	configDir := filepath.Join(home, "config")
	stage := filepath.Join(home, "agent", "state", "migration")
	baseDir := filepath.Join(home, "backups", "base")
	for _, d := range []string{secretsDir, configDir, baseDir} {
		if st, err := os.Stat(d); err != nil || !st.IsDir() {
			return nil, fmt.Errorf("%s does not exist (run the installer's directory step first)", d)
		}
	}
	if fileExists(filepath.Join(stage, "imported.json")) && !o.Force {
		return nil, migErr("conflict", "this server already imported a migration package (agent/state/migration/imported.json)")
	}
	f, err := os.Open(o.Package)
	if err != nil {
		return nil, err
	}
	defer f.Close()
	mc, err := OpenMigrationPackage(f, o.Passphrase, o.TargetVersion, baseDir)
	if err != nil {
		return nil, err
	}
	ok := false
	defer func() {
		if !ok && mc.BackupDir != "" {
			_ = os.RemoveAll(mc.BackupDir)
		}
	}()
	m := mc.Manifest
	res := &UnpackResult{BackupID: m.Backup.ID, SourceVersion: m.Source.Version, SourceDomain: m.Source.Domain,
		Domain: m.Source.Domain, TLSMode: m.Source.TLSMode, SettingsVersion: m.Source.SettingsVer, KekKid: m.Keys.KekKid, Notes: []string{}}

	// conflicts first: nothing is written while a differing secret exists
	var conflicts []string
	for name, b := range mc.Secrets {
		if !strings.HasPrefix(name, "secrets/") || name == "secrets/"+hbKeyFile {
			continue // the fleet key follows the carried installation id (a key made on the new host is replaced)
		}
		dst := filepath.Join(home, filepath.FromSlash(name))
		if cur, err := os.ReadFile(dst); err == nil && !bytes.Equal(bytes.TrimSpace(cur), bytes.TrimSpace(b)) {
			conflicts = append(conflicts, name)
		}
	}
	sort.Strings(conflicts)
	if len(conflicts) > 0 && !o.Force {
		return nil, migErr("conflict", "this server already has different secrets (%s); unpack only on a fresh server, or pass --force to replace them", strings.Join(conflicts, ", "))
	}

	// the settings document, with the new domain
	var settingsDoc []byte
	if b, ok := mc.Secrets["config/settings.json"]; ok {
		var in InstalledSettings
		if err := json.Unmarshal(b, &in); err != nil || in.Schema != SettingsSchema {
			return nil, migErr("invalid_package", "config/settings.json is not %s", SettingsSchema)
		}
		in.Settings.normalize()
		if o.Domain != "" && !strings.EqualFold(o.Domain, in.Settings.Site.Domain) {
			if !validDomain(o.Domain) {
				return nil, migErr("invalid_params", "--domain %q is not a valid host name", o.Domain)
			}
			res.DomainChanged = true
			in.Settings.Site.Domain = strings.ToLower(o.Domain)
			in.Settings.Site.AdditionalDomains = []string{}
			res.Notes = append(res.Notes, fmt.Sprintf("domain changed from %s to %s; additional names dropped", res.SourceDomain, in.Settings.Site.Domain))
			if in.Settings.TLS.Mode == TLSModeCustom && !customCertCovers(mc.Secrets["config/caddy/tls/custom.crt"], siteNames(in.Settings), o.Now()) {
				if in.Settings.TLS.ACMEEmail != "" {
					in.Settings.TLS.Mode = TLSModeACME
				} else {
					in.Settings.TLS.Mode = TLSModeInternal
				}
				in.Settings.TLS.CustomCertSha256 = ""
				res.TLSModeChanged = true
				res.Notes = append(res.Notes, "the uploaded certificate does not cover the new domain: TLS mode switched to "+in.Settings.TLS.Mode+" (upload a new certificate in Sistem → Sertifika)")
			}
			in.Version++
			in.Source = "migration"
			in.AppliedAt = o.Now().UTC().Truncate(time.Second)
			in.JobID = ""
		}
		res.Domain, res.TLSMode, res.SettingsVersion = in.Settings.Site.Domain, in.Settings.TLS.Mode, in.Version
		settingsDoc = installedJSON(&in)
	}

	// place the files
	write := func(rel string, b []byte, mode os.FileMode) error {
		p := filepath.Join(home, filepath.FromSlash(rel))
		if err := os.MkdirAll(filepath.Dir(p), 0o700); err != nil {
			return err
		}
		if err := fsutil.WriteFileAtomic(p, b, mode); err != nil {
			return err
		}
		res.Files++
		return nil
	}
	names := make([]string, 0, len(mc.Secrets))
	for n := range mc.Secrets {
		names = append(names, n)
	}
	sort.Strings(names)
	for _, name := range names {
		b := mc.Secrets[name]
		var err error
		switch {
		case strings.HasPrefix(name, "secrets/"):
			err = write(name, b, 0o600)
		case name == "config/caddy/tls/custom.key":
			err = write(name, b, 0o600)
		case strings.HasPrefix(name, "config/caddy/tls/"), name == "config/installation-id":
			err = write(name, b, 0o644)
		case name == "config/settings.json":
			err = write(name, settingsDoc, 0o644)
		case name == "db-config.json":
			err = write("agent/state/migration/import/db-config.json", b, 0o600)
		case strings.HasPrefix(name, "ledger/"):
			err = write("agent/state/migration/import/"+name, b, 0o600)
		}
		if err != nil {
			return nil, err
		}
	}
	for _, d := range []string{secretsDir, filepath.Join(secretsDir, "certs"), filepath.Join(home, "agent"), stage} {
		if dirExists(d) {
			_ = os.Chmod(d, 0o700)
		}
	}
	_ = filepath.WalkDir(filepath.Join(secretsDir, "certs"), func(p string, d os.DirEntry, err error) error {
		if err == nil && d.IsDir() {
			_ = os.Chmod(p, 0o700)
		}
		return nil
	})
	// backup files: root:70, 0750 / 0640 like the backup service writes them. The modes are set explicitly: the CLI
	// runs with umask 077, which would leave 0700/0600 and the restore (group 70) unable to read pgdata/ (lab finding)
	root := os.Geteuid() == 0
	_ = filepath.WalkDir(mc.BackupDir, func(p string, d os.DirEntry, err error) error {
		if err != nil {
			return nil
		}
		if d.IsDir() {
			_ = os.Chmod(p, 0o750)
		} else if d.Type().IsRegular() {
			_ = os.Chmod(p, 0o640)
		}
		if root {
			_ = os.Chown(p, 0, 70)
		}
		return nil
	})
	p := pendingImport{UnpackResult: *res, SourceInstallationID: m.Source.InstallationID, UnpackedAt: o.Now().UTC().Truncate(time.Second)}
	pb, _ := json.MarshalIndent(p, "", "  ")
	if err := fsutil.MkdirPrivate(stage, 0o700); err != nil {
		return nil, err
	}
	if err := fsutil.WriteFileAtomic(filepath.Join(stage, "pending.json"), pb, 0o600); err != nil {
		return nil, err
	}
	ok = true
	return res, nil
}

func customCertCovers(certPEM []byte, names []string, now time.Time) bool {
	chain, prob := parseCertChain(string(certPEM))
	if prob != nil || len(chain) == 0 || now.After(chain[0].NotAfter) {
		return false
	}
	for _, n := range names {
		if chain[0].VerifyHostname(n) != nil {
			return false
		}
	}
	return len(names) > 0
}

// ---- job migration.import

type migrationImportParams struct {
	Phase string `json:"phase"` // prepare | finish
}

func validateMigrationImport(raw json.RawMessage) (json.RawMessage, error) {
	var p migrationImportParams
	if err := decodeParams(raw, &p); err != nil {
		return nil, err
	}
	if p.Phase != "prepare" && p.Phase != "finish" {
		return nil, errors.New(`phase must be "prepare" or "finish"`)
	}
	return json.Marshal(p)
}

func (s *Service) loadPending() (*pendingImport, error) {
	b, err := os.ReadFile(filepath.Join(s.migrationDir(), "pending.json"))
	if err != nil {
		return nil, &jobs.CodedError{Code: "not_found", Err: errors.New("no unpacked migration package (run `ultra migration unpack` first)")}
	}
	var p pendingImport
	if err := json.Unmarshal(b, &p); err != nil || !ValidBackupID(p.BackupID) {
		return nil, errors.New("pending.json unreadable")
	}
	return &p, nil
}

func (s *Service) savePending(p *pendingImport) error {
	b, _ := json.MarshalIndent(p, "", "  ")
	return fsutil.WriteFileAtomic(filepath.Join(s.migrationDir(), "pending.json"), b, 0o600)
}

func (s *Service) runMigrationImport(ctx context.Context, jc *jobs.JobContext) (any, error) {
	var p migrationImportParams
	_ = jc.Params(&p)
	pend, err := s.loadPending()
	if err != nil {
		return nil, err
	}
	if p.Phase == "finish" {
		return s.finishImport(ctx, jc, pend)
	}
	logf := func(f string, a ...any) { jc.Logf("info", f, a...) }
	if err := jc.Critical("stop", func(ctx context.Context) error {
		return s.StopServices(ctx, logf, "postgres", "api", "web", "backup")
	}); err != nil {
		return nil, err
	}
	removed := 0
	if err := jc.Critical("wal", func(context.Context) error {
		dir := filepath.Join(s.Cfg.BackupsDir(), "wal")
		ents, err := os.ReadDir(dir)
		if err != nil && !errors.Is(err, os.ErrNotExist) {
			return err
		}
		for _, e := range ents {
			if err := os.RemoveAll(filepath.Join(dir, e.Name())); err != nil {
				return err
			}
			removed++
		}
		jc.Logf("info", "this server's own WAL archive cleared (%d entries): the imported database continues its own timeline", removed)
		return nil
	}); err != nil {
		return nil, err
	}
	ledgerFiles := 0
	if err := jc.Critical("ledger", func(ctx context.Context) error {
		src := filepath.Join(s.migrationDir(), "import", "ledger")
		ents, _ := os.ReadDir(src)
		if len(ents) == 0 {
			jc.Logf("warn", "the package has no erasure ledger (no erasure was ever recorded on the source)")
			return nil
		}
		vol, owner, err := s.ledgerVolume(ctx, jc)
		if err != nil {
			return err
		}
		// the job container runs as the ledger owner: the staged copy is opened up for the copy only
		_ = os.Chmod(src, 0o755)
		for _, e := range ents {
			_ = os.Chmod(filepath.Join(src, e.Name()), 0o644)
		}
		defer func() {
			for _, e := range ents {
				_ = os.Chmod(filepath.Join(src, e.Name()), 0o600)
			}
			_ = os.Chmod(src, 0o700)
		}()
		spec := s.toolSpec(owner, "", `set -eu; rm -f /ledger/erasure-ledger.jsonl /ledger/erasure-ledger.head /ledger/erasure-ledger.jsonl.pre-*
n=0; for f in /in/*; do cp "$f" /ledger/; chmod 0600 "/ledger/$(basename "$f")"; n=$((n+1)); done; echo "files=$n"`,
			docker.Mount{Type: "volume", Source: vol, Target: "/ledger"},
			docker.Mount{Type: "bind", Source: filepath.ToSlash(src), Target: "/in", ReadOnly: true})
		var out []string
		if err := s.runTool(ctx, jc, "ledger", spec, &out, nil); err != nil {
			return err
		}
		_, _ = fmt.Sscanf(keyValues(out)["files"], "%d", &ledgerFiles)
		jc.Logf("info", "erasure ledger loaded into %s (%d files)", vol, ledgerFiles)
		return nil
	}); err != nil {
		return nil, err
	}
	pend.Prepared, pend.PreparedAt = true, s.Now().UTC().Truncate(time.Second)
	if err := s.savePending(pend); err != nil {
		return nil, err
	}
	jc.Logf("info", "prepared: next, restore backup %s (`ultra migration import` does it)", pend.BackupID)
	return map[string]any{"backup": pend.BackupID, "walEntriesRemoved": removed, "ledgerFiles": ledgerFiles}, nil
}

func (s *Service) finishImport(ctx context.Context, jc *jobs.JobContext, pend *pendingImport) (any, error) {
	var checks []string
	if err := jc.Step("verify", func(ctx context.Context) error {
		b, err := os.ReadFile(filepath.Join(s.migrationDir(), "import", "db-config.json"))
		if err != nil {
			jc.Logf("warn", "db-config.json not staged: configuration rows are not compared")
			return nil
		}
		var want struct {
			OpsSetting *struct {
				Version int `json:"version"`
			} `json:"opsSetting"`
			AppSetting []struct {
				Section string `json:"section"`
				Version int    `json:"version"`
			} `json:"appSetting"`
		}
		if err := json.Unmarshal(b, &want); err != nil {
			return fmt.Errorf("db-config.json: %w", err)
		}
		lines, err := s.psqlQuery(ctx, jc, "verify", `select 'ops=' || coalesce((select max(version) from ops_setting where state in ('APPLIED','INSTALLED')), 0);
select 'app=' || section || ':' || version from app_setting order by section;`)
		if err != nil {
			return err
		}
		got := map[string]bool{}
		opsVer := ""
		for _, l := range lines {
			if v, ok := strings.CutPrefix(l, "ops="); ok {
				opsVer = v
			}
			if v, ok := strings.CutPrefix(l, "app="); ok {
				got[v] = true
			}
		}
		if want.OpsSetting != nil && opsVer != fmt.Sprint(want.OpsSetting.Version) {
			return fmt.Errorf("restored infrastructure settings are version %s, the package has %d", opsVer, want.OpsSetting.Version)
		}
		for _, a := range want.AppSetting {
			k := fmt.Sprintf("%s:%d", a.Section, a.Version)
			if !got[k] {
				return fmt.Errorf("application settings section %s (version %d) not found after the restore", a.Section, a.Version)
			}
			checks = append(checks, "app_setting "+k)
		}
		checks = append(checks, "ops_setting v"+opsVer)
		return nil
	}); err != nil {
		return nil, err
	}
	rec := map[string]any{"importedAt": s.Now().UTC().Truncate(time.Second), "backup": pend.BackupID,
		"sourceVersion": pend.SourceVersion, "sourceDomain": pend.SourceDomain, "sourceInstallationId": pend.SourceInstallationID,
		"domain": pend.Domain, "domainChanged": pend.DomainChanged, "tlsMode": pend.TLSMode, "tlsModeChanged": pend.TLSModeChanged,
		"settingsVersion": pend.SettingsVersion, "kekKid": pend.KekKid, "checks": checks, "notes": pend.Notes, "jobId": jc.ID()}
	if err := jc.Step("record", func(context.Context) error {
		b, _ := json.MarshalIndent(rec, "", "  ")
		if err := fsutil.WriteFileAtomic(filepath.Join(s.migrationDir(), "imported.json"), b, 0o600); err != nil {
			return err
		}
		_ = os.RemoveAll(filepath.Join(s.migrationDir(), "import"))
		return os.Remove(filepath.Join(s.migrationDir(), "pending.json"))
	}); err != nil {
		return nil, err
	}
	jc.Logf("info", "migration imported (backup %s from %s); now shut the old server down and point DNS to this one", pend.BackupID, pend.SourceVersion)
	return rec, nil
}
