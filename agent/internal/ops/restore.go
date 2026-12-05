package ops

import (
	"context"
	"encoding/json"
	"errors"
	"fmt"
	"os"
	"path/filepath"
	"strconv"
	"strings"
	"time"

	"rdlultra.net/agent/internal/docker"
	"rdlultra.net/agent/internal/fsutil"
	"rdlultra.net/agent/internal/jobs"
)

// backup.restore (agent-protocol §5, kurulum-yonetimi §7): the agent-side port of infra/backup/restore.sh (which
// stays as the break-glass path, K33). Steps:
//
//	preflight   verify the backup (manifest + HMAC), resolve the data volumes, measure disk, switch + archive WAL,
//	            check the target time against the archived WAL                                  (cancellable)
//	maintenance maintenance page on (remembered: switched off at the end only if it was off before)
//	stop        api, web, backup, s3, postgres stopped (caddy keeps serving the maintenance page)
//	keep        the current pgdata (and s3data) copied into new labelled volumes — never deleted by the agent
//	restore     data volume emptied, base backup + WAL decrypted as a stream into it (no plaintext file),
//	            recovery settings written; object store likewise
//	recover     postgres started, WAL replayed to the target time (or the end); deadline + crash detection
//	finalize    recovery settings removed from postgresql.auto.conf
//	start       every service started in dependency order, each must become healthy (health gate)
//	maintenance maintenance page off (if it was off before)
//
// From "maintenance" on every step is critical (a cancel no longer interrupts it). Any failure after "keep" puts the
// kept volumes back (step "rollback") and the job ends ROLLED_BACK; if that fails too, it ends FAILED with
// rollback_failed and maintenance stays on. An agent restart in the middle is recovered the same way (Recover hook,
// state file in agent/state/restore/<job>.json).

const (
	pgDataPath = "/var/lib/postgresql/data" // PGDATA of the postgres image (pgdata volume root)
	s3DataPath = "/data"                    // SeaweedFS data directory (s3data volume root)
	pgUser     = "70:70"
	rootUser   = "0:0"
	// root for the root-owned object store, with the backup group (70) to read /opt/rdlultra/backups (0750): the
	// one-off containers have no capability, so root cannot bypass directory permissions
	rootBackupUser = "0:70"
	// LabelKeptBeforeRestore marks a volume that holds the data as it was before a restore (value: restored backup).
	LabelKeptBeforeRestore = "net.rdlultra.kept-before-restore"
	// restoreServices are stopped for the swap, in dependency order (caddy and valkey keep running).
	restoreHealthTimeout = 10 * time.Minute
)

var restoreServices = []string{"postgres", "s3", "api", "web", "backup"}

type restoreParams struct {
	Backup     string `json:"backup"`
	TargetTime string `json:"targetTime,omitempty"`
}

func validateRestore(raw json.RawMessage) (json.RawMessage, error) {
	var p restoreParams
	if err := decodeParams(raw, &p); err != nil {
		return nil, err
	}
	if p.Backup == "" {
		return nil, errors.New("backup is required (\"latest\" or a timestamp id)")
	}
	if p.Backup != "latest" && !ValidBackupID(p.Backup) {
		return nil, errors.New("backup must be \"latest\" or a timestamp id like 20261105T023000Z")
	}
	if p.TargetTime != "" {
		t, err := time.Parse(time.RFC3339Nano, p.TargetTime)
		if err != nil {
			return nil, errors.New("targetTime must be an RFC 3339 time, e.g. 2026-11-05T14:30:00Z")
		}
		p.TargetTime = t.UTC().Truncate(time.Second).Format(time.RFC3339)
	}
	return json.Marshal(p)
}

// restoreState is persisted before every irreversible step so that an agent restart can put things back.
type restoreState struct {
	Backup           string   `json:"backup"`
	Phase            string   `json:"phase"` // maintenance | stopped | keeping | kept | swapping | started
	PGVolume         string   `json:"pgVolume"`
	S3Volume         string   `json:"s3Volume,omitempty"`
	KeptPG           string   `json:"keptPg,omitempty"`
	KeptS3           string   `json:"keptS3,omitempty"`
	RestoreObjects   bool     `json:"restoreObjects"`
	MaintenanceWasOn bool     `json:"maintenanceWasOn"`
	Stopped          []string `json:"stopped"`
}

func (s *Service) restoreStateFile(jobID string) string {
	return filepath.Join(s.Cfg.StateDir(), "restore", jobID+".json")
}

func (s *Service) saveRestoreState(jobID string, st *restoreState) error {
	dir := filepath.Join(s.Cfg.StateDir(), "restore")
	if err := fsutil.MkdirPrivate(dir, 0o700); err != nil {
		return err
	}
	b, _ := json.MarshalIndent(st, "", "  ")
	return fsutil.WriteFileAtomic(s.restoreStateFile(jobID), b, 0o600)
}

func (s *Service) loadRestoreState(jobID string) *restoreState {
	b, err := os.ReadFile(s.restoreStateFile(jobID))
	if err != nil {
		return nil
	}
	var st restoreState
	if json.Unmarshal(b, &st) != nil {
		return nil
	}
	return &st
}

// decryptCmd returns the shell command that writes the plaintext of "$1" (artefact path incl. suffix) to stdout
// inside a job container; identity/passphrase at idPath. The plaintext only ever exists in a pipe.
func decryptCmd(encryption, idPath string) (cmd, suffix string) {
	switch encryption {
	case "age":
		return `age -d -i ` + idPath + ` "$1"`, ".age"
	case "legacy-aes-cbc":
		return `openssl enc -d -aes-256-cbc -pbkdf2 -iter 200000 -pass file:` + idPath + ` -in "$1"`, ".enc"
	default:
		return `cat "$1"`, ""
	}
}

// volumeOf returns the named volume mounted at dest in a service container ("" when the service or mount is absent).
func (s *Service) volumeOf(ctx context.Context, service, dest string) (string, string, error) {
	c, err := s.ServiceContainer(ctx, service)
	if IsNoService(err) {
		return "", "", nil
	}
	if err != nil {
		return "", "", err
	}
	in, err := s.D.Inspect(ctx, c.ID)
	if err != nil {
		return "", "", err
	}
	for _, m := range in.Mounts {
		if m.Destination == dest && m.Type == "volume" && m.Name != "" {
			return m.Name, in.State.Status, nil
		}
	}
	return "", in.State.Status, nil
}

func (s *Service) runRestore(ctx context.Context, jc *jobs.JobContext) (any, error) {
	var p restoreParams
	_ = jc.Params(&p)
	start := s.Now()
	st := &restoreState{}
	var rep *VerifyReport
	var id string
	var target time.Time

	// ---- preflight (cancellable: nothing has changed yet)
	if err := jc.Step("preflight", func(ctx context.Context) error {
		if s.BackupImage() == "" {
			return &jobs.CodedError{Code: "not_configured", Err: errors.New("ULTRA_BACKUP_IMAGE is not set")}
		}
		var err error
		if id, err = s.resolveBackupID(p.Backup); err != nil {
			return err
		}
		dir := filepath.Join(s.Cfg.BackupsDir(), "base", id)
		rep = VerifyManifest(dir, s.readHMACKey())
		for _, pr := range rep.Problems {
			jc.Logf("error", "%s", pr)
		}
		if rep.Status != "valid" {
			return &jobs.CodedError{Code: "backup_invalid", Err: fmt.Errorf("backup %s failed verification (%d problems)", id, len(rep.Problems))}
		}
		jc.Logf("info", "backup %s verified: %d files, %d bytes, encryption %s, manifest authenticated %v", id, rep.Files, rep.SizeBytes, rep.Encryption, rep.ManifestAuthenticated)
		if rep.Encryption == "age" && !rep.ManifestAuthenticated {
			return &jobs.CodedError{Code: "backup_invalid", Err: errors.New("manifest HMAC could not be checked (backup_hmac.key missing?)")}
		}
		completed := s.completedAt(dir)
		if p.TargetTime != "" {
			target, _ = time.Parse(time.RFC3339, p.TargetTime)
			if completed != nil && target.Before(*completed) {
				return &jobs.CodedError{Code: "target_out_of_range", Err: fmt.Errorf("target time %s is before the end of backup %s (%s)", p.TargetTime, id, completed.Format(time.RFC3339))}
			}
			if target.After(s.Now().Add(time.Minute)) {
				return &jobs.CodedError{Code: "target_out_of_range", Err: fmt.Errorf("target time %s is in the future", p.TargetTime)}
			}
		}
		st.Backup = id
		st.RestoreObjects = fileExists(filepath.Join(dir, "objects.tar.gz"+suffixOf(rep.Encryption)))
		pgVol, pgState, err := s.volumeOf(ctx, "postgres", pgDataPath)
		if err != nil {
			return fmt.Errorf("postgres: %w", err)
		}
		if pgVol == "" {
			return &jobs.CodedError{Code: "not_configured", Err: errors.New("postgres has no named data volume at " + pgDataPath + " (external database? K31: restore is not managed by the agent)")}
		}
		st.PGVolume = pgVol
		if st.RestoreObjects {
			s3Vol, _, err := s.volumeOf(ctx, "s3", s3DataPath)
			if err != nil {
				return fmt.Errorf("s3: %w", err)
			}
			if s3Vol == "" {
				jc.Logf("warn", "the backup contains objects but no s3 data volume was found; objects are not restored")
				st.RestoreObjects = false
			}
			st.S3Volume = s3Vol
		}
		jc.Logf("info", "data volumes: postgres %s, object store %s", st.PGVolume, orDash(st.S3Volume))
		// disk: the kept copies need the current size again, the restored data roughly 3× the compressed backup
		pgKB, freeKB, err := s.measure(ctx, jc, "measurepg", st.PGVolume, pgDataPath, pgUser)
		if err != nil {
			return fmt.Errorf("measure %s: %w", st.PGVolume, err)
		}
		needKB := pgKB + uint64(rep.SizeBytes/1024)*3 + 512*1024
		if st.RestoreObjects {
			s3KB, _, err := s.measure(ctx, jc, "measures3", st.S3Volume, s3DataPath, rootUser)
			if err != nil {
				return fmt.Errorf("measure %s: %w", st.S3Volume, err)
			}
			needKB += s3KB
		}
		jc.Logf("info", "database volume %d MiB, free %d MiB, needed about %d MiB", pgKB>>10, freeKB>>10, needKB>>10)
		if freeKB < needKB {
			return &jobs.CodedError{Code: "disk_full", Err: fmt.Errorf("only %d MiB free for the Docker volumes, the restore needs about %d MiB (the current data is kept)", freeKB>>10, needKB>>10)}
		}
		// the newest WAL must be in the archive before postgres stops (point-in-time up to "now")
		if pgState == "running" {
			if err := s.switchWAL(ctx, jc); err != nil {
				jc.Logf("warn", "could not switch and archive the current WAL segment: %v", err)
			}
		}
		if !target.IsZero() {
			wal := walInfo(filepath.Join(s.Cfg.BackupsDir(), "wal"), s.Now())
			newest, _ := wal["newest"].(time.Time)
			if newest.IsZero() || target.After(newest.Add(5*time.Second)) {
				return &jobs.CodedError{Code: "target_out_of_range", Err: fmt.Errorf("target time %s is after the newest archived WAL (%s)", p.TargetTime, fmtTime(newest))}
			}
		}
		return nil
	}); err != nil {
		return nil, err
	}
	if jc.CancelRequested() {
		return nil, jobs.ErrCancelled
	}
	jc.Logf("info", "from here on the restore runs to completion (or puts the current data back); cancel requests are ignored")

	// ---- maintenance on
	if err := jc.Critical("maintenance", func(context.Context) error {
		cur := s.Maintenance()
		st.MaintenanceWasOn = cur.Enabled
		st.Phase = "maintenance"
		if err := s.saveRestoreState(jc.ID(), st); err != nil {
			return err
		}
		if cur.Enabled {
			jc.Logf("info", "maintenance mode already on")
			return nil
		}
		return s.setMaintenance(jc.ID(), "restore")
	}); err != nil {
		return nil, s.restoreFailed(ctx, jc, st, err)
	}

	// ---- stop
	if err := jc.Critical("stop", func(ctx context.Context) error {
		st.Phase = "stopped"
		if err := s.saveRestoreState(jc.ID(), st); err != nil {
			return err
		}
		return s.StopServices(ctx, func(f string, a ...any) { jc.Logf("info", f, a...) }, restoreServices...)
	}); err != nil {
		return nil, s.restoreFailed(ctx, jc, st, err)
	}

	// ---- keep the current data under new names
	if err := jc.Critical("keep", func(ctx context.Context) error {
		ts := s.Now().UTC().Format("20060102T150405Z")
		st.KeptPG = s.Cfg.Project + "_pgdata_before_restore_" + ts
		if st.RestoreObjects {
			st.KeptS3 = s.Cfg.Project + "_s3data_before_restore_" + ts
		}
		st.Phase = "keeping"
		if err := s.saveRestoreState(jc.ID(), st); err != nil {
			return err
		}
		if err := s.copyVolume(ctx, jc, "keeppg", st.PGVolume, st.KeptPG, pgDataPath, pgUser, id, true); err != nil {
			return err
		}
		jc.Logf("info", "current database kept in volume %s", st.KeptPG)
		if st.RestoreObjects {
			if err := s.copyVolume(ctx, jc, "keeps3", st.S3Volume, st.KeptS3, s3DataPath, rootUser, id, true); err != nil {
				return err
			}
			jc.Logf("info", "current object store kept in volume %s", st.KeptS3)
		}
		st.Phase = "kept"
		return s.saveRestoreState(jc.ID(), st)
	}); err != nil {
		return nil, s.restoreFailed(ctx, jc, st, err)
	}

	// ---- restore
	if err := jc.Critical("restore", func(ctx context.Context) error {
		st.Phase = "swapping"
		if err := s.saveRestoreState(jc.ID(), st); err != nil {
			return err
		}
		if err := s.extractDatabase(ctx, jc, id, rep.Encryption, p.TargetTime, st.PGVolume); err != nil {
			return err
		}
		if st.RestoreObjects {
			return s.extractObjects(ctx, jc, id, rep.Encryption, st.S3Volume)
		}
		return nil
	}); err != nil {
		return nil, s.restoreFailed(ctx, jc, st, err)
	}

	// ---- recover (WAL replay)
	var replayed string
	if err := jc.Critical("recover", func(ctx context.Context) error {
		var err error
		replayed, err = s.recoverDatabase(ctx, jc)
		return err
	}); err != nil {
		return nil, s.restoreFailed(ctx, jc, st, err)
	}

	// ---- finalize
	if err := jc.Critical("finalize", func(ctx context.Context) error {
		return s.removeRecoverySettings(ctx, jc, st.PGVolume)
	}); err != nil {
		return nil, s.restoreFailed(ctx, jc, st, err)
	}

	// ---- start + health gate
	if err := jc.Critical("start", func(ctx context.Context) error {
		return s.stackUpFor(ctx, jc, restoreHealthTimeout)
	}); err != nil {
		return nil, s.restoreFailed(ctx, jc, st, err)
	}
	st.Phase = "started"
	_ = s.saveRestoreState(jc.ID(), st)

	// ---- maintenance off (only if we switched it on)
	if !st.MaintenanceWasOn {
		if err := jc.Critical("maintenance-off", func(context.Context) error { return s.clearMaintenance() }); err != nil {
			jc.Logf("error", "maintenance mode could not be switched off: %v", err)
		}
	}
	_ = os.Remove(s.restoreStateFile(jc.ID()))
	kept := []string{st.KeptPG}
	if st.KeptS3 != "" {
		kept = append(kept, st.KeptS3)
	}
	res := map[string]any{"backup": id, "targetTime": nilIfEmpty(p.TargetTime), "keptVolumes": kept,
		"objectsRestored": st.RestoreObjects, "durationSeconds": int(s.Now().Sub(start).Seconds()), "rolledBack": false}
	if replayed != "" {
		res["lastReplayedTransaction"] = replayed
	}
	jc.Logf("info", "restore of %s finished in %ds; the previous data stays in %s (remove it yourself once you no longer need it)",
		id, res["durationSeconds"], strings.Join(kept, ", "))
	return res, nil
}

func suffixOf(encryption string) string {
	_, suf := decryptCmd(encryption, "")
	return suf
}

func nilIfEmpty(s string) any {
	if s == "" {
		return nil
	}
	return s
}

func orDash(s string) string {
	if s == "" {
		return "–"
	}
	return s
}

func fmtTime(t time.Time) string {
	if t.IsZero() {
		return "none"
	}
	return t.UTC().Format(time.RFC3339)
}

func (s *Service) resolveBackupID(id string) (string, error) {
	if id == "latest" {
		b, err := os.ReadFile(filepath.Join(s.Cfg.BackupsDir(), "base", "LATEST"))
		if err != nil {
			return "", &jobs.CodedError{Code: "not_found", Err: errors.New("no LATEST backup pointer")}
		}
		id = strings.TrimSpace(string(b))
		if !ValidBackupID(id) {
			return "", &jobs.CodedError{Code: "invalid_backup", Err: errors.New("LATEST pointer is malformed")}
		}
	}
	if !ValidBackupID(id) || !fileExists(filepath.Join(s.Cfg.BackupsDir(), "base", id)) {
		return "", &jobs.CodedError{Code: "not_found", Err: fmt.Errorf("backup %s not found", id)}
	}
	return id, nil
}

// completedAt is the time the backup run finished (manifest written last): the earliest point a restore from this
// backup can reach.
func (s *Service) completedAt(dir string) *time.Time {
	st, err := os.Stat(filepath.Join(dir, manifestName))
	if err != nil {
		return nil
	}
	t := st.ModTime().UTC().Truncate(time.Second).Add(time.Second)
	return &t
}

func (s *Service) setMaintenance(jobID, why string) error {
	now := s.Now().UTC().Truncate(time.Second)
	m := MaintenanceState{Enabled: true, Since: &now, Message: "", By: "job:" + jobID + " (" + why + ")"}
	if err := fsutil.MkdirPrivate(s.Cfg.MaintenanceDir(), 0o755); err != nil {
		return err
	}
	b, _ := json.Marshal(m)
	return fsutil.WriteFileAtomic(filepath.Join(s.Cfg.MaintenanceDir(), maintenanceFlag), b, 0o644)
}

func (s *Service) clearMaintenance() error {
	err := os.Remove(filepath.Join(s.Cfg.MaintenanceDir(), maintenanceFlag))
	if err != nil && !errors.Is(err, os.ErrNotExist) {
		return err
	}
	return fsutil.SyncDir(s.Cfg.MaintenanceDir())
}

// toolSpec is a one-off container of the backup image without network unless given.
func (s *Service) toolSpec(user, network string, script string, mounts ...docker.Mount) docker.CreateSpec {
	if network == "" {
		network = "none"
	}
	return docker.CreateSpec{
		Image:       s.BackupImage(),
		Entrypoint:  []string{"/bin/sh", "-c", script, "tool"},
		User:        user,
		Mounts:      mounts,
		NetworkMode: network,
		MemoryBytes: 1 << 30,
	}
}

func (s *Service) runTool(ctx context.Context, jc runner, step string, spec docker.CreateSpec, capture *[]string, stdin []byte) error {
	code, err := s.runOneOffStdin(ctx, jc, step, spec, capture, stdin)
	if err != nil {
		return err
	}
	if code != 0 {
		return fmt.Errorf("%s exited with code %d", step, code)
	}
	return nil
}

// measure returns used and free KiB of a volume (du + df inside a throw-away container).
func (s *Service) measure(ctx context.Context, jc runner, step, volume, path, user string) (used, free uint64, err error) {
	var out []string
	spec := s.toolSpec(user, "", `set -e; echo "used=$(du -sk "$1" | cut -f1)"; echo "free=$(df -Pk "$1" | tail -n 1 | awk '{print $4}')"`,
		docker.Mount{Type: "volume", Source: volume, Target: path, ReadOnly: true})
	spec.Cmd = []string{path}
	if err := s.runTool(ctx, jc, step, spec, &out, nil); err != nil {
		return 0, 0, err
	}
	kv := keyValues(out)
	used, _ = strconv.ParseUint(kv["used"], 10, 64)
	free, _ = strconv.ParseUint(kv["free"], 10, 64)
	return used, free, nil
}

func keyValues(lines []string) map[string]string {
	m := map[string]string{}
	for _, l := range lines {
		if k, v, ok := strings.Cut(strings.TrimSpace(l), "="); ok && k != "" {
			m[k] = v
		}
	}
	return m
}

// psqlPrelude reads the database password from the backup secrets (uid 0) into the psql environment.
const psqlPrelude = `set -eu; PGPASSWORD=$(cat /run/secrets/ultra/PGPASSWORD); export PGPASSWORD PGHOST=postgres PGUSER=rdlultra PGDATABASE=rdlultra; q() { psql -XAtc "$1"; }; `

// switchWAL closes the current WAL segment and waits until postgres has archived it.
func (s *Service) switchWAL(ctx context.Context, jc runner) error {
	script := psqlPrelude + `seg=$(q "select pg_walfile_name(pg_switch_wal())"); i=0
until [ "$(q "select coalesce(last_archived_wal, '') >= '$seg' from pg_stat_archiver")" = t ]; do
  i=$((i + 1)); [ $i -le 60 ] || { echo "WAL segment $seg not archived after 120 s" >&2; exit 4; }; sleep 2
done
echo "archived=$seg"`
	var out []string
	spec := s.toolSpec(rootUser, s.Cfg.StackNetwork, script, mountOf(s.Cfg.BackupSecretsMount, "/run/secrets/ultra", true))
	if err := s.runTool(ctx, jc, "switchwal", spec, &out, nil); err != nil {
		return err
	}
	jc.Logf("info", "current WAL segment archived (%s)", keyValues(out)["archived"])
	return nil
}

// copyVolume copies every file of one volume into another (created with labels when new). Run as the owner of
// the data (no capabilities in job containers): postgres files as uid 70, object store files as root.
func (s *Service) copyVolume(ctx context.Context, jc runner, step, from, to, path, user, backupID string, newVolume bool) error {
	var opts *docker.VolumeOptions
	if newVolume {
		opts = &docker.VolumeOptions{Labels: map[string]string{
			LabelManaged: "true", LabelKeptBeforeRestore: backupID, LabelJob: jc.ID(), "net.rdlultra.project": s.Cfg.Project}}
	}
	return s.copyVolumeWith(ctx, jc, step, from, to, path, user, opts)
}

// copyVolumeWith copies a volume; opts (labels) apply when Docker creates the target volume.
func (s *Service) copyVolumeWith(ctx context.Context, jc runner, step, from, to, path, user string, opts *docker.VolumeOptions) error {
	dst := docker.Mount{Type: "volume", Source: to, Target: path, VolumeOptions: opts}
	script := `set -eu; D="$1"
find "$D" -mindepth 1 -delete
cp -a /from/. "$D"/
chmod 0700 "$D" 2>/dev/null || true
a=$(cd /from && find . | wc -l); b=$(cd "$D" && find . | wc -l)
[ "$a" = "$b" ] || { echo "copy incomplete: $a entries in the source, $b in the copy" >&2; exit 5; }
echo "entries=$a"`
	if path == s3DataPath {
		script = strings.Replace(script, `chmod 0700 "$D" 2>/dev/null || true`, ``, 1)
	}
	spec := s.toolSpec(user, "", script, docker.Mount{Type: "volume", Source: from, Target: "/from", ReadOnly: true}, dst)
	spec.Cmd = []string{path}
	var out []string
	if err := s.runTool(ctx, jc, step, spec, &out, nil); err != nil {
		return fmt.Errorf("copy %s → %s: %w", from, to, err)
	}
	jc.Logf("info", "copied %s → %s (%s entries)", from, to, keyValues(out)["entries"])
	return nil
}

// extractDatabase empties the pgdata volume and streams the decrypted base backup and its WAL into it, then writes
// the recovery settings (restore_command from the WAL archive, optional recovery_target_time, promote).
func (s *Service) extractDatabase(ctx context.Context, jc runner, id, encryption, target, volume string) error {
	dec, suf := decryptCmd(encryption, idPathFor(encryption))
	pgTarget := ""
	if target != "" {
		t, _ := time.Parse(time.RFC3339, target)
		pgTarget = t.UTC().Format("2006-01-02 15:04:05") + "+00"
	}
	script := `set -eu; set -o pipefail
D=` + pgDataPath + `; B=/backup/base/$BACKUP_ID
dec() { ` + dec + `; }
find "$D" -mindepth 1 -delete
dec "$B/pgdata/base.tar.gz` + suf + `" | tar -xzf - -C "$D"
mkdir -p "$D/pg_wal"
dec "$B/pgdata/pg_wal.tar.gz` + suf + `" | tar -xzf - -C "$D/pg_wal"
rm -f "$D/postmaster.pid" "$D/recovery.signal" "$D/standby.signal"
touch "$D/recovery.signal"
sed -i -e '/^restore_command/d' -e '/^recovery_target/d' "$D/postgresql.auto.conf" 2>/dev/null || true
echo "restore_command = 'cp /backup/wal/%f %p'" >> "$D/postgresql.auto.conf"
if [ -n "$TARGET" ]; then echo "recovery_target_time = '$TARGET'" >> "$D/postgresql.auto.conf"; fi
echo "recovery_target_action = 'promote'" >> "$D/postgresql.auto.conf"
chmod 0700 "$D"
echo "files=$(find "$D" -type f | wc -l)"`
	spec := s.toolSpec(pgUser, "", script,
		docker.Mount{Type: "volume", Source: volume, Target: pgDataPath},
		mountOf(s.Cfg.BackupsMount, "/backup", true),
		mountOf(s.Cfg.RestoreSecretsMount, "/run/secrets/ultra", true))
	spec.Env = []string{"BACKUP_ID=" + id, "TARGET=" + pgTarget}
	var out []string
	if err := s.runTool(ctx, jc, "extractpg", spec, &out, nil); err != nil {
		return fmt.Errorf("database: %w", err)
	}
	if pgTarget != "" {
		jc.Logf("info", "database files restored (%s files); WAL will be replayed up to %s", keyValues(out)["files"], pgTarget)
	} else {
		jc.Logf("info", "database files restored (%s files); WAL will be replayed to the end of the archive", keyValues(out)["files"])
	}
	return nil
}

func idPathFor(encryption string) string {
	if encryption == "legacy-aes-cbc" {
		return "/run/secrets/ultra/BACKUP_PASSPHRASE"
	}
	return "/run/secrets/ultra/backup_identity.txt"
}

// extractObjects restores the object store. It runs as root with group 70 (the object store files are root-owned;
// the backups are readable by group 70) and cannot read the restore secrets (owned by the postgres uid, 0400): the
// agent hands the identity over stdin; it lives only in the container's tmpfs.
func (s *Service) extractObjects(ctx context.Context, jc runner, id, encryption, volume string) error {
	var secret []byte
	if encryption != "none" {
		name := "backup_identity.txt"
		if encryption == "legacy-aes-cbc" {
			name = "BACKUP_PASSPHRASE"
		}
		b, err := s.readRestoreSecret(name)
		if err != nil {
			return fmt.Errorf("objects: %w", err)
		}
		secret = b
	}
	dec, suf := decryptCmd(encryption, "/tmp/id")
	script := `set -eu; set -o pipefail; umask 077
cat > /tmp/id
dec() { ` + dec + `; }
find /data -mindepth 1 -delete
dec "/backup/base/$BACKUP_ID/objects.tar.gz` + suf + `" | tar -xzf - -C /data
rm -f /tmp/id
echo "files=$(find /data -type f | wc -l)"`
	spec := s.toolSpec(rootBackupUser, "", script,
		docker.Mount{Type: "volume", Source: volume, Target: "/data"},
		mountOf(s.Cfg.BackupsMount, "/backup", true))
	spec.Env = []string{"BACKUP_ID=" + id}
	if secret == nil {
		secret = []byte{}
	}
	var out []string
	if err := s.runTool(ctx, jc, "extracts3", spec, &out, secret); err != nil {
		return fmt.Errorf("objects: %w", err)
	}
	jc.Logf("info", "object store restored (%s files)", keyValues(out)["files"])
	return nil
}

func (s *Service) readRestoreSecret(name string) ([]byte, error) {
	for _, dir := range []string{s.Cfg.RestoreSecretsMount, s.Cfg.SecretsDir()} {
		if strings.HasPrefix(dir, "volume:") {
			continue
		}
		if b, err := os.ReadFile(filepath.Join(dir, name)); err == nil && len(b) > 0 {
			return b, nil
		}
	}
	return nil, fmt.Errorf("restore secret %s not readable", name)
}

// recoverDatabase starts postgres and waits (deadline ULTRA_RESTORE_TIMEOUT) until it has left recovery; a
// postgres container that exits or restarts meanwhile fails the step at once with its last log lines.
func (s *Service) recoverDatabase(ctx context.Context, jc runner) (string, error) {
	pg, err := s.ServiceContainer(ctx, "postgres")
	if err != nil {
		return "", err
	}
	jc.Logf("info", "starting postgres for WAL replay (deadline %s)", s.Cfg.RestoreTimeout)
	if err := s.D.Start(ctx, pg.ID); err != nil {
		return "", fmt.Errorf("start postgres: %w", err)
	}
	restarts := 0
	if in, err := s.D.Inspect(ctx, pg.ID); err == nil {
		restarts = in.RestartCount
	}
	wctx, cancel := context.WithCancelCause(ctx)
	defer cancel(nil)
	crashed := make(chan error, 1)
	go func() {
		for {
			select {
			case <-wctx.Done():
				return
			case <-time.After(s.PollEvery):
			}
			in, err := s.D.Inspect(wctx, pg.ID)
			if err != nil {
				continue
			}
			if in.State.Status == "exited" || in.State.Status == "dead" || in.State.Status == "restarting" || in.RestartCount > restarts {
				crashed <- fmt.Errorf("postgres %s during recovery (exit code %d)", in.State.Status, in.State.ExitCode)
				cancel(errPostgresDown)
				return
			}
		}
	}()
	timeout := int(s.Cfg.RestoreTimeout.Seconds())
	script := psqlPrelude + `end=$(( $(date +%s) + ` + strconv.Itoa(timeout) + ` ))
while :; do
  r=$(q "select pg_is_in_recovery()" 2>/dev/null || true)
  [ "$r" = f ] && break
  [ "$(date +%s)" -le "$end" ] || { echo "recovery did not finish within ` + strconv.Itoa(timeout) + ` s" >&2; exit 3; }
  sleep 2
done
echo "replayed=$(q "select coalesce(to_char(pg_last_xact_replay_timestamp() at time zone 'UTC', 'YYYY-MM-DD\"T\"HH24:MI:SS\"Z\"'), '')")"
echo "timeline=$(q "select timeline_id from pg_control_checkpoint()")"`
	spec := s.toolSpec(rootUser, s.Cfg.StackNetwork, script, mountOf(s.Cfg.BackupSecretsMount, "/run/secrets/ultra", true))
	var out []string
	runErr := s.runTool(wctx, jc, "waitrecovery", spec, &out, nil)
	select {
	case cerr := <-crashed:
		s.tailLogs(context.WithoutCancel(ctx), jc, pg.ID, 30)
		return "", &jobs.CodedError{Code: "restore_failed", Err: fmt.Errorf("%w (target before the end of the backup, or WAL missing from the archive?)", cerr)}
	default:
	}
	if runErr != nil {
		s.tailLogs(context.WithoutCancel(ctx), jc, pg.ID, 30)
		return "", &jobs.CodedError{Code: "restore_failed", Err: fmt.Errorf("WAL replay: %w", runErr)}
	}
	kv := keyValues(out)
	jc.Logf("info", "recovery finished: database promoted on timeline %s, last replayed transaction %s", orDash(kv["timeline"]), orDash(kv["replayed"]))
	return kv["replayed"], nil
}

var errPostgresDown = errors.New("postgres stopped during recovery")

// tailLogs copies a service container's last (redacted) log lines into the job log.
func (s *Service) tailLogs(ctx context.Context, jc runner, id string, n int) {
	_ = s.D.Logs(ctx, id, docker.LogOptions{Tail: n}, func(l docker.LogLine) error {
		jc.Logf("warn", "postgres: %s", l.Line)
		return nil
	})
}

func (s *Service) removeRecoverySettings(ctx context.Context, jc runner, volume string) error {
	script := `set -eu; D=` + pgDataPath + `
sed -i -e '/^restore_command/d' -e '/^recovery_target/d' "$D/postgresql.auto.conf"
rm -f "$D/recovery.signal"`
	spec := s.toolSpec(pgUser, "", script, docker.Mount{Type: "volume", Source: volume, Target: pgDataPath})
	if err := s.runTool(ctx, jc, "finalize", spec, nil, nil); err != nil {
		return err
	}
	jc.Logf("info", "recovery settings removed from postgresql.auto.conf")
	return nil
}

// restoreFailed rolls back after a failed step: ROLLED_BACK when the previous data is back and the stack healthy,
// FAILED/rollback_failed otherwise (maintenance stays on; the kept volumes are named in the log and the error).
func (s *Service) restoreFailed(ctx context.Context, jc *jobs.JobContext, st *restoreState, cause error) error {
	jc.Logf("error", "restore failed: %v", cause)
	var rbErr error
	_ = jc.Critical("rollback", func(ctx context.Context) error {
		rbErr = s.rollbackRestore(context.WithoutCancel(ctx), jc, st)
		return rbErr
	})
	if rbErr != nil {
		kept := strings.TrimSpace(st.KeptPG + " " + st.KeptS3)
		return &jobs.CodedError{Code: "rollback_failed", Err: fmt.Errorf("restore failed (%v) and putting the previous data back failed too (%v); the previous data is kept in volume(s) %s; maintenance mode stays on", cause, rbErr, orDash(kept))}
	}
	_ = os.Remove(s.restoreStateFile(jc.ID()))
	var ce *jobs.CodedError
	if errors.As(cause, &ce) {
		return &jobs.RolledBackError{Err: fmt.Errorf("%s: %w", ce.Code, cause)}
	}
	return &jobs.RolledBackError{Err: cause}
}

// rollbackRestore puts the kept volumes back (if the swap had begun) and starts the stack again.
func (s *Service) rollbackRestore(ctx context.Context, jc runner, st *restoreState) error {
	if st.Phase == "swapping" || st.Phase == "started" {
		if st.KeptPG == "" {
			return errors.New("no kept database volume recorded")
		}
		jc.Logf("warn", "putting the previous data back from %s", st.KeptPG)
		if err := s.StopServices(ctx, func(f string, a ...any) { jc.Logf("info", f, a...) }, restoreServices...); err != nil {
			return err
		}
		if err := s.copyVolume(ctx, jc, "backpg", st.KeptPG, st.PGVolume, pgDataPath, pgUser, st.Backup, false); err != nil {
			return err
		}
		if st.KeptS3 != "" && st.S3Volume != "" {
			if err := s.copyVolume(ctx, jc, "backs3", st.KeptS3, st.S3Volume, s3DataPath, rootUser, st.Backup, false); err != nil {
				return err
			}
		}
	} else {
		jc.Logf("info", "the data was not touched yet; starting the services again")
	}
	if err := s.stackUpFor(ctx, jc, restoreHealthTimeout); err != nil {
		return err
	}
	if !st.MaintenanceWasOn {
		if err := s.clearMaintenance(); err != nil {
			return err
		}
	}
	jc.Logf("info", "previous state restored and healthy")
	return nil
}

// recoverRestore runs after an agent restart interrupted a restore: the previous data is put back (if the swap had
// begun), the stack started and maintenance switched off again if the restore had switched it on.
func (s *Service) recoverRestore(ctx context.Context, j *jobs.Job, logf func(string, string)) error {
	st := s.loadRestoreState(j.ID)
	if st == nil {
		logf("info", "the restore had not changed anything yet")
		return nil
	}
	r := recoveryRunner{id: j.ID, logf: logf}
	if st.Phase == "started" {
		if !st.MaintenanceWasOn {
			_ = s.clearMaintenance()
		}
		logf("warn", "the restore had already completed; the restored data stays in place")
	} else if err := s.rollbackRestore(ctx, r, st); err != nil {
		return err
	}
	return os.Remove(s.restoreStateFile(j.ID))
}
