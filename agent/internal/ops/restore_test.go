package ops

import (
	"archive/tar"
	"bytes"
	"context"
	"crypto/aes"
	"crypto/cipher"
	"encoding/base64"
	"encoding/json"
	"errors"
	"io"
	"os"
	"path/filepath"
	"slices"
	"strings"
	"testing"
	"time"

	"rdlultra.net/agent/internal/docker"
	"rdlultra.net/agent/internal/jobs"
)

const testIdentity = "AGE-SECRET-KEY-1QQQQQQQQQQQQQQQQQQQQQQQQQQQQQQQQQQQQQQQQQQQQQQQQQQQQQQQQQQ\n"

// restoreEnv prepares a backup whose manifest finished an hour ago, a fresh WAL archive, the restore identity and
// named data volumes on postgres and s3.
func restoreEnv(t *testing.T) (*tenv, string) {
	t.Helper()
	te := newTenv(t)
	id := "20261105T120000Z"
	dir := writeBackup(t, te.home, id, goodFiles)
	old := time.Now().Add(-time.Hour)
	os.Chtimes(filepath.Join(dir, manifestName), old, old)
	os.WriteFile(filepath.Join(te.home, "backups", "wal", "000000010000000000000003"), []byte("wal"), 0o600)
	rs := filepath.Join(te.home, "secrets", "runtime", "restore")
	os.MkdirAll(rs, 0o700)
	os.WriteFile(filepath.Join(rs, "backup_identity.txt"), []byte(testIdentity), 0o600)
	for _, c := range te.d.containers {
		switch c.labels[LabelService] {
		case "postgres":
			c.mounts = map[string]string{pgDataPath: "rdlultra_pgdata"}
		case "s3":
			c.mounts = map[string]string{s3DataPath: "rdlultra_s3data"}
		}
	}
	return te, id
}

// restoreRun is the fake behaviour of every one-off container of a restore; fail names steps that exit non-zero.
func restoreRun(fail ...string) func(context.Context, string, docker.CreateSpec) ([]string, int) {
	return func(ctx context.Context, step string, spec docker.CreateSpec) ([]string, int) {
		if slices.Contains(fail, step) {
			return []string{"something broke"}, 3
		}
		switch step {
		case "measurepg", "measures3":
			return []string{"used=1024", "free=104857600"}, 0
		case "switchwal":
			return []string{"archived=000000010000000000000004"}, 0
		case "keeppg", "keeps3", "backpg", "backs3":
			return []string{"entries=42"}, 0
		case "extractpg", "extracts3":
			return []string{"files=17"}, 0
		case "waitrecovery":
			return []string{"replayed=2026-11-05T12:30:00Z", "timeline=2"}, 0
		case "finalize":
			return nil, 0
		}
		return []string{"unexpected step " + step}, 99
	}
}

func (f *fakeDocker) createdFor(step string) *docker.CreateSpec {
	f.mu.Lock()
	defer f.mu.Unlock()
	for i := len(f.created) - 1; i >= 0; i-- {
		if f.createdNames[i] == step {
			return &f.created[i]
		}
	}
	return nil
}

func TestRestorePITRSuccess(t *testing.T) {
	te, id := restoreEnv(t)
	te.d.run = restoreRun()
	target := time.Now().Add(-10 * time.Minute).UTC().Truncate(time.Second)
	j := te.run(t, "backup.restore", `{"backup":"latest","targetTime":"`+target.Format(time.RFC3339)+`"}`)
	if j.State != jobs.Succeeded {
		t.Fatalf("%s %+v\n%s", j.State, j.Error, logsOf(t, te, j.ID))
	}
	want := []string{"preflight", "maintenance", "stop", "keep", "restore", "recover", "finalize", "start", "maintenance-off"}
	var got []string
	for _, s := range j.Steps {
		if s.Status != jobs.StepSucceeded {
			t.Fatalf("step %s %s", s.Name, s.Status)
		}
		got = append(got, s.Name)
	}
	if !slices.Equal(got, want) {
		t.Fatalf("steps %v", got)
	}
	var res map[string]any
	json.Unmarshal(j.Result, &res)
	if res["backup"] != id || res["targetTime"] != target.Format(time.RFC3339) || res["objectsRestored"] != true ||
		res["lastReplayedTransaction"] != "2026-11-05T12:30:00Z" {
		t.Fatalf("result %v", res)
	}
	kept, _ := res["keptVolumes"].([]any)
	if len(kept) != 2 || !strings.HasPrefix(kept[0].(string), "rdlultra_pgdata_before_restore_") || !strings.HasPrefix(kept[1].(string), "rdlultra_s3data_before_restore_") {
		t.Fatalf("kept %v", kept)
	}
	// kept volume: created with labels, as the data owner, without network
	keep := te.d.createdFor("keeppg")
	if keep == nil || keep.User != "70:70" || keep.NetworkMode != "none" {
		t.Fatalf("keeppg spec %+v", keep)
	}
	var dst *docker.Mount
	for i := range keep.Mounts {
		if keep.Mounts[i].Target == pgDataPath {
			dst = &keep.Mounts[i]
		}
	}
	if dst == nil || dst.VolumeOptions == nil || dst.VolumeOptions.Labels[LabelKeptBeforeRestore] != id || dst.VolumeOptions.Labels[LabelJob] != j.ID {
		t.Fatalf("kept volume mount %+v", dst)
	}
	// the WAL target reaches postgres in its own format; the database extraction runs as uid 70 without network
	ex := te.d.createdFor("extractpg")
	if !slices.Contains(ex.Env, "TARGET="+target.Format("2006-01-02 15:04:05")+"+00") || ex.User != "70:70" || ex.NetworkMode != "none" {
		t.Fatalf("extractpg spec %+v", ex)
	}
	if strings.Contains(strings.Join(ex.Entrypoint, " "), "AGE-SECRET") {
		t.Fatal("identity in the command line")
	}
	// the object store runs as root with group 70 (to traverse the backup directory, 0750 postgres:postgres) and gets
	// the identity only on stdin
	s3 := te.d.createdFor("extracts3")
	if s3.User != "0:70" || !s3.OpenStdin || string(te.d.stdinOf("extracts3")) != testIdentity {
		t.Fatalf("extracts3 spec %+v stdin %q", s3, te.d.stdinOf("extracts3"))
	}
	for _, e := range s3.Env {
		if strings.Contains(e, "AGE-SECRET") {
			t.Fatal("identity in the environment")
		}
	}
	if te.svc.Maintenance().Enabled {
		t.Fatal("maintenance still on")
	}
	if _, err := os.Stat(te.svc.restoreStateFile(j.ID)); !os.IsNotExist(err) {
		t.Fatal("restore state file left behind")
	}
	if left, _ := te.d.ListContainers(context.Background(), true, LabelJob+"="+j.ID); len(left) != 0 {
		t.Fatalf("%d job containers left", len(left))
	}
}

func TestRestoreTargetOutOfRange(t *testing.T) {
	for name, target := range map[string]string{
		"before the backup":    time.Now().Add(-2 * time.Hour).UTC().Format(time.RFC3339),
		"in the future":        time.Now().Add(time.Hour).UTC().Format(time.RFC3339),
		"after the newest WAL": time.Now().Add(30 * time.Second).UTC().Format(time.RFC3339),
	} {
		t.Run(name, func(t *testing.T) {
			te, _ := restoreEnv(t)
			old := time.Now().Add(-5 * time.Minute)
			os.Chtimes(filepath.Join(te.home, "backups", "wal", "000000010000000000000003"), old, old)
			te.d.run = restoreRun()
			j := te.run(t, "backup.restore", `{"backup":"latest","targetTime":"`+target+`"}`)
			if j.State != jobs.Failed || j.Error.Code != "target_out_of_range" {
				t.Fatalf("%s %+v", j.State, j.Error)
			}
			if te.d.createdFor("keeppg") != nil || te.svc.Maintenance().Enabled {
				t.Fatal("the restore changed something before failing its preflight")
			}
			for _, c := range te.d.containers {
				if c.labels[LabelService] == "postgres" && c.state != "running" {
					t.Fatal("postgres was stopped")
				}
			}
		})
	}
}

func TestRestoreRejectsInvalidBackup(t *testing.T) {
	te, id := restoreEnv(t)
	os.WriteFile(filepath.Join(te.home, "backups", "base", id, "rdlultra.dump.age"), []byte("tampered"), 0o644)
	te.d.run = restoreRun()
	j := te.run(t, "backup.restore", `{"backup":"`+id+`"}`)
	if j.State != jobs.Failed || j.Error.Code != "backup_invalid" {
		t.Fatalf("%s %+v", j.State, j.Error)
	}
	if _, _, err := te.eng.Submit(jobs.SubmitRequest{Type: "backup.restore", Params: json.RawMessage(`{"backup":"x"}`), RequestedBy: "user:1", Reason: "r", Source: "panel"}); err == nil {
		t.Fatal("malformed backup id accepted")
	}
}

func TestRestoreFailureRollsBack(t *testing.T) {
	te, _ := restoreEnv(t)
	te.d.run = restoreRun("waitrecovery")
	j := te.run(t, "backup.restore", `{"backup":"latest"}`)
	if j.State != jobs.RolledBack {
		t.Fatalf("%s %+v\n%s", j.State, j.Error, logsOf(t, te, j.ID))
	}
	if !strings.Contains(j.Error.Detail, "restore_failed") {
		t.Fatalf("error %+v", j.Error)
	}
	back := te.d.createdFor("backpg")
	if back == nil || te.d.createdFor("backs3") == nil {
		t.Fatal("kept volumes were not copied back")
	}
	// copy back: from the kept volume into the original volume (no new volume)
	var from, to string
	for _, m := range back.Mounts {
		switch m.Target {
		case "/from":
			from = m.Source
		case pgDataPath:
			to = m.Source
			if m.VolumeOptions != nil {
				t.Fatal("copy-back creates a volume")
			}
		}
	}
	if !strings.HasPrefix(from, "rdlultra_pgdata_before_restore_") || to != "rdlultra_pgdata" {
		t.Fatalf("copy back %s → %s", from, to)
	}
	if te.svc.Maintenance().Enabled {
		t.Fatal("maintenance still on after a successful rollback")
	}
	if !strings.Contains(logsOf(t, te, j.ID), "postgres: ") {
		t.Fatal("postgres log tail missing from the job log")
	}
}

func TestRestoreRollbackFailureKeepsMaintenance(t *testing.T) {
	te, _ := restoreEnv(t)
	te.d.run = restoreRun("extractpg", "backpg")
	j := te.run(t, "backup.restore", `{"backup":"latest"}`)
	if j.State != jobs.Failed || j.Error.Code != "rollback_failed" {
		t.Fatalf("%s %+v", j.State, j.Error)
	}
	if !strings.Contains(j.Error.Detail, "rdlultra_pgdata_before_restore_") {
		t.Fatalf("kept volume not named: %s", j.Error.Detail)
	}
	if !te.svc.Maintenance().Enabled {
		t.Fatal("maintenance switched off although the data is not back")
	}
}

func TestRestoreFailureBeforeSwapOnlyRestarts(t *testing.T) {
	te, _ := restoreEnv(t)
	te.d.run = restoreRun("keeppg")
	j := te.run(t, "backup.restore", `{"backup":"latest"}`)
	if j.State != jobs.RolledBack {
		t.Fatalf("%s %+v", j.State, j.Error)
	}
	if te.d.createdFor("backpg") != nil || te.d.createdFor("extractpg") != nil {
		t.Fatal("data touched although the keep step failed")
	}
	for _, c := range te.d.containers {
		if c.labels[LabelService] == "api" && c.state != "running" {
			t.Fatal("api not started again")
		}
	}
}

func TestRecoverRestoreAfterAgentRestart(t *testing.T) {
	te, id := restoreEnv(t)
	te.d.run = restoreRun()
	if err := te.svc.setMaintenance("j-1", "restore"); err != nil {
		t.Fatal(err)
	}
	st := &restoreState{Backup: id, Phase: "swapping", PGVolume: "rdlultra_pgdata", S3Volume: "rdlultra_s3data",
		KeptPG: "rdlultra_pgdata_before_restore_X", KeptS3: "rdlultra_s3data_before_restore_X", RestoreObjects: true}
	if err := te.svc.saveRestoreState("j-1", st); err != nil {
		t.Fatal(err)
	}
	var logs []string
	err := te.svc.recoverRestore(context.Background(), &jobs.Job{ID: "j-1"}, func(l, m string) { logs = append(logs, m) })
	if err != nil {
		t.Fatalf("%v\n%s", err, strings.Join(logs, "\n"))
	}
	if te.d.createdFor("backpg") == nil || te.d.createdFor("backs3") == nil {
		t.Fatal("previous data not put back")
	}
	if te.svc.Maintenance().Enabled {
		t.Fatal("maintenance still on")
	}
	if te.svc.loadRestoreState("j-1") != nil {
		t.Fatal("state file left")
	}
	// nothing recorded → nothing to do
	if err := te.svc.recoverRestore(context.Background(), &jobs.Job{ID: "j-2"}, func(string, string) {}); err != nil {
		t.Fatal(err)
	}
}

func verifyTOC() []string {
	return []string{";", "215; 1259 16390 TABLE public flyway_schema_history rdlultra", "216; 1259 16400 TABLE public person rdlultra"}
}

func TestDrill(t *testing.T) {
	for _, tc := range []struct {
		name, schema string
		rto          string
		ok           bool
	}{{"passes", "42", "37", true}, {"schema mismatch", "41", "37", false}, {"rto exceeded", "42", "9000", false}} {
		t.Run(tc.name, func(t *testing.T) {
			te, id := restoreEnv(t)
			te.d.run = func(ctx context.Context, step string, spec docker.CreateSpec) ([]string, int) {
				switch step {
				case "verify":
					return verifyTOC(), 0
				case "drill":
					if spec.NetworkMode != "none" || spec.User != "70:70" {
						return []string{"bad spec"}, 9
					}
					return []string{"schema=" + tc.schema, "count.people=3", "count.institutions=1", "count.records=-1", "lastwrite=2026-11-05T11:59:00Z", "rto=" + tc.rto}, 0
				}
				return nil, 1
			}
			j := te.run(t, "backup.verify", `{"backup":"latest","drill":true}`)
			var res struct {
				Drill *DrillReport `json:"drill"`
			}
			json.Unmarshal(j.Result, &res)
			if res.Drill == nil {
				t.Fatalf("no drill result: %s %+v %s", j.State, j.Error, j.Result)
			}
			if tc.ok != (j.State == jobs.Succeeded) || res.Drill.Passed != tc.ok {
				t.Fatalf("%s %+v %+v", j.State, j.Error, res.Drill)
			}
			if !tc.ok && j.Error.Code != "drill_failed" {
				t.Fatalf("error %+v", j.Error)
			}
			if res.Drill.ExpectedSchemaVersion != "42" || res.Drill.Counts["people"] != 3 || res.Drill.RPOSeconds == nil || !*res.Drill.RPOOk {
				t.Fatalf("drill %+v", res.Drill)
			}
			if v := te.svc.loadVerify(id); v == nil || v.Drill == nil || v.Drill.Passed != tc.ok {
				t.Fatal("drill not recorded with the verification")
			}
		})
	}
}

// ---- offsite

const s3Target = `{"kind":"s3","endpoint":"https://s3.example.org","region":"eu-central-1","bucket":"uni-backups","prefix":"rdl/prod","pathStyle":true}`
const sftpTarget = `{"kind":"sftp","host":"backup.example.org","port":2222,"username":"rdl","path":"/srv/rdl","hostKey":"ssh-ed25519 AAAAC3NzaC1lZDI1NTE5AAAAIOMqqnkVzrm0SdG6UOoqKLsabgH5C9okWi0dh2l9GKJl"}`

func (te *tenv) submitSecrets(t *testing.T, typ, params, secrets string) *jobs.Job {
	t.Helper()
	j, _, err := te.eng.Submit(jobs.SubmitRequest{Type: typ, Params: json.RawMessage(params), Secrets: json.RawMessage(secrets), RequestedBy: "user:1", Reason: "offsite", Source: "panel"})
	if err != nil {
		t.Fatalf("submit: %v", err)
	}
	ctx, cancel := context.WithTimeout(context.Background(), 10*time.Second)
	defer cancel()
	te.eng.Wait(ctx, j.ID)
	cur, _ := te.eng.Store.Get(j.ID)
	return cur
}

func TestOffsiteCopySecretsStayInMemory(t *testing.T) {
	te, id := restoreEnv(t)
	te.svc.Cfg.EgressNetwork = "bridge"
	old1, old2 := "20250101T000000Z", "20250201T000000Z"
	te.d.run = func(ctx context.Context, step string, spec docker.CreateSpec) ([]string, int) {
		switch step {
		case "copy":
			// a misbehaving tool echoing its configuration must not leak it
			return []string{"stderr:secret_access_key = wJalrXUtnFEMI/K7MDENG/bPxRfiCYEXAMPLEKEY", "checked=1"}, 0
		case "list":
			return []string{"dir=" + old1, "dir=" + old2, "dir=" + id, "dir=junk"}, 0
		case "purge":
			return []string{"purged=x"}, 0
		}
		return nil, 1
	}
	secret := `{"accessKeyId":"AKIAIOSFODNN7EXAMPLE","secretAccessKey":"wJalrXUtnFEMI/K7MDENG/bPxRfiCYEXAMPLEKEY"}`
	j := te.submitSecrets(t, "backup.offsite", `{"mode":"copy","backup":"latest","target":`+s3Target+`,"retentionDays":30}`, secret)
	if j.State != jobs.Succeeded {
		t.Fatalf("%s %+v\n%s", j.State, j.Error, logsOf(t, te, j.ID))
	}
	var res map[string]any
	json.Unmarshal(j.Result, &res)
	if res["backup"] != id || !strings.Contains(res["remote"].(string), "uni-backups/rdl/prod") {
		t.Fatalf("result %v", res)
	}
	if del, _ := res["retentionDeleted"].([]any); len(del) != 2 {
		t.Fatalf("retention %v", res["retentionDeleted"])
	}
	cp := te.d.createdFor("copy")
	if cp.NetworkMode != "bridge" || cp.User != "70:70" || !cp.OpenStdin {
		t.Fatalf("copy spec %+v", cp)
	}
	conf := string(te.d.stdinOf("copy"))
	if !strings.Contains(conf, "secret_access_key = wJalrXUtnFEMI/K7MDENG/bPxRfiCYEXAMPLEKEY") || !strings.Contains(conf, "force_path_style = true") {
		t.Fatalf("config on stdin %q", conf)
	}
	all, _ := json.Marshal(te.d.created)
	jobFile, _ := os.ReadFile(filepath.Join(te.svc.Cfg.StateDir(), "jobs", j.ID+".json"))
	stored, _ := json.Marshal(j)
	for _, leak := range []string{"wJalrXUtnFEMI", "AKIAIOSFODNN7EXAMPLE"} {
		for where, text := range map[string]string{"logs": logsOf(t, te, j.ID), "specs": string(all), "job": string(stored), "job file": string(jobFile)} {
			if strings.Contains(text, leak) {
				t.Fatalf("secret %s found in %s", leak, where)
			}
		}
	}
	if !strings.Contains(logsOf(t, te, j.ID), "[REDACTED]") {
		t.Fatal("the echoed secret was not redacted")
	}
	purge := te.d.createdFor("purge")
	if !slices.Contains(purge.Env, "EXPIRED="+old1+" "+old2) {
		t.Fatalf("purge env %v", purge.Env)
	}
}

func TestOffsiteTestSFTP(t *testing.T) {
	te, _ := restoreEnv(t)
	te.svc.Cfg.EgressNetwork = "bridge"
	te.d.run = func(ctx context.Context, step string, spec docker.CreateSpec) ([]string, int) {
		if step != "test" {
			return nil, 1
		}
		for _, e := range spec.Env {
			if tok, ok := strings.CutPrefix(e, "TOKEN="); ok {
				return []string{"read=" + tok, "deleted=1"}, 0
			}
		}
		return nil, 1
	}
	key := "-----BEGIN OPENSSH PRIVATE KEY-----\nb3BlbnNzaC1rZXktdjEAAAAABG5vbmUAAAAEbm9uZQAAAAAAAAABAAAAMwAAAAtzc2gtZW\nQyNTUxOQAAACDjKqp5Fc65tEnRulDqKiy7Gm4B+QvaJFotHYdpfRiiZQAAAJgAAAAAAAAAAA\n-----END OPENSSH PRIVATE KEY-----\n"
	sec, _ := json.Marshal(map[string]string{"password": "s3cr3t-Passw0rd", "privateKey": key})
	j := te.submitSecrets(t, "backup.offsite", `{"mode":"test","target":`+sftpTarget+`}`, string(sec))
	if j.State != jobs.Succeeded {
		t.Fatalf("%s %+v\n%s", j.State, j.Error, logsOf(t, te, j.ID))
	}
	conf := string(te.d.stdinOf("test"))
	if !strings.Contains(conf, "type = sftp") || !strings.Contains(conf, "port = 2222") || !strings.Contains(conf, `key_pem = -----BEGIN OPENSSH PRIVATE KEY-----\nb3Bl`) ||
		strings.Contains(conf, "s3cr3t-Passw0rd") || strings.Count(conf, "\n") != 12 || !strings.Contains(conf, "host_key_algorithms = ssh-ed25519\n") {
		t.Fatalf("config %q", conf)
	}
	spec := te.d.createdFor("test")
	if !slices.Contains(spec.Env, "KNOWN_HOSTS=[backup.example.org]:2222 ssh-ed25519 AAAAC3NzaC1lZDI1NTE5AAAAIOMqqnkVzrm0SdG6UOoqKLsabgH5C9okWi0dh2l9GKJl") {
		t.Fatalf("env %v", spec.Env)
	}
	if strings.Contains(logsOf(t, te, j.ID), "s3cr3t") {
		t.Fatal("password in the log")
	}
}

func TestOffsiteSecretsRules(t *testing.T) {
	te, _ := restoreEnv(t)
	te.d.run = func(context.Context, string, docker.CreateSpec) ([]string, int) { return nil, 0 }
	// secrets only where the operation takes them
	if _, _, err := te.eng.Submit(jobs.SubmitRequest{Type: "backup.verify", Params: json.RawMessage(`{}`), Secrets: json.RawMessage(`{"a":"b"}`), RequestedBy: "user:1", Reason: "r", Source: "panel"}); err == nil {
		t.Fatal("secrets accepted for backup.verify")
	}
	for _, bad := range []string{`{"password":"with space"}`, `{"privateKey":"not a key"}`, `{"other":"x"}`, `[1]`} {
		if _, _, err := te.eng.Submit(jobs.SubmitRequest{Type: "backup.offsite", Params: json.RawMessage(`{"mode":"test","target":` + sftpTarget + `}`), Secrets: json.RawMessage(bad), RequestedBy: "user:1", Reason: "r", Source: "panel"}); err == nil {
			t.Fatalf("secrets %s accepted", bad)
		}
	}
	// no secrets → the job fails without starting anything
	j := te.run(t, "backup.offsite", `{"mode":"test","target":`+s3Target+`}`)
	if j.State != jobs.Failed || j.Error.Code != "secrets_missing" || len(te.d.created) != 0 {
		t.Fatalf("%s %+v", j.State, j.Error)
	}
}

func TestOffsiteValidation(t *testing.T) {
	good := []string{
		`{"mode":"copy","target":` + s3Target + `}`,
		`{"mode":"test","target":{"kind":"s3","endpoint":"http://minio:9000","bucket":"b-1","pathStyle":true}}`,
		`{"mode":"copy","backup":"20261105T120000Z","retentionDays":90,"target":` + sftpTarget + `}`,
	}
	for _, g := range good {
		if _, err := validateOffsite(json.RawMessage(g)); err != nil {
			t.Fatalf("%s: %v", g, err)
		}
	}
	bad := []string{
		`{"mode":"sync","target":` + s3Target + `}`,
		`{"mode":"test","backup":"latest","target":` + s3Target + `}`,
		`{"mode":"copy","target":{"kind":"s3","endpoint":"ftp://x","bucket":"bucket"}}`,
		`{"mode":"copy","target":{"kind":"s3","endpoint":"https://user:pw@x.org","bucket":"bucket"}}`,
		`{"mode":"copy","target":{"kind":"s3","endpoint":"https://x.org/path","bucket":"bucket"}}`,
		`{"mode":"copy","target":{"kind":"s3","endpoint":"https://x.org","bucket":"Bad_Bucket"}}`,
		`{"mode":"copy","target":{"kind":"s3","endpoint":"https://x.org","bucket":"bucket","prefix":"../etc"}}`,
		`{"mode":"copy","target":{"kind":"s3","endpoint":"https://x.org","bucket":"bucket","prefix":"a\nb"}}`,
		`{"mode":"copy","target":{"kind":"sftp","host":"h.org","username":"u","path":"/p"}}`,
		`{"mode":"copy","target":{"kind":"sftp","host":"h.org;rm","username":"u","path":"/p","hostKey":"ssh-ed25519 AAAAC3NzaC1lZDI1NTE5AAAAIOMqqnkV"}}`,
		`{"mode":"copy","target":{"kind":"sftp","host":"h.org","username":"u","path":"/p/../q","hostKey":"ssh-ed25519 AAAAC3NzaC1lZDI1NTE5AAAAIOMqqnkV"}}`,
		`{"mode":"copy","retentionDays":-1,"target":` + s3Target + `}`,
		`{"mode":"copy","target":` + s3Target + `,"extra":1}`,
	}
	for _, b := range bad {
		if _, err := validateOffsite(json.RawMessage(b)); err == nil {
			t.Fatalf("accepted %s", b)
		}
	}
}

func TestRcloneObscureRoundTrip(t *testing.T) {
	ob, err := rcloneObscure("p@ss=wörd")
	if err != nil {
		t.Fatal(err)
	}
	raw, err := base64.RawURLEncoding.DecodeString(ob)
	if err != nil || len(raw) != aes.BlockSize+len("p@ss=wörd") {
		t.Fatalf("%v %d", err, len(raw))
	}
	block, _ := aes.NewCipher(rcloneObscureKey)
	plain := make([]byte, len(raw)-aes.BlockSize)
	cipher.NewCTR(block, raw[:aes.BlockSize]).XORKeyStream(plain, raw[aes.BlockSize:])
	if string(plain) != "p@ss=wörd" {
		t.Fatalf("got %q", plain)
	}
}

func TestOffsiteExpired(t *testing.T) {
	now := time.Date(2026, 11, 5, 12, 0, 0, 0, time.UTC)
	got := offsiteExpired([]string{"dir=20260101T000000Z", "dir=20261101T000000Z", "dir=20260201T000000Z", "dir=bad"}, "20261101T000000Z", now, 30)
	if !slices.Equal(got, []string{"20260101T000000Z", "20260201T000000Z"}) {
		t.Fatalf("%v", got)
	}
	// the newest remaining copy is never deleted, even when old
	if got := offsiteExpired([]string{"dir=20250101T000000Z"}, "x", now, 30); len(got) != 0 {
		t.Fatalf("%v", got)
	}
}

// ---- download archive

func TestBackupArchive(t *testing.T) {
	te, id := restoreEnv(t)
	a, err := te.svc.PrepareBackupArchive(id)
	if err != nil {
		t.Fatal(err)
	}
	var buf bytes.Buffer
	n, err := a.WriteTo(&buf)
	if err != nil || n != a.Size || int64(buf.Len()) != a.Size {
		t.Fatalf("%v: wrote %d, announced %d, buffer %d", err, n, a.Size, buf.Len())
	}
	tr := tar.NewReader(&buf)
	got := map[string]string{}
	for {
		h, err := tr.Next()
		if errors.Is(err, io.EOF) {
			break
		}
		if err != nil {
			t.Fatal(err)
		}
		b, _ := io.ReadAll(tr)
		got[h.Name] = string(b)
	}
	prefix := "rdlultra-backup-" + id + "/"
	for name, content := range goodFiles {
		if got[prefix+name] != content {
			t.Fatalf("%s: %q", name, got[prefix+name])
		}
	}
	if _, ok := got[prefix+manifestName]; !ok || len(got) != len(goodFiles)+2 {
		t.Fatalf("entries %v", len(got))
	}
	// invalid ids, unknown, tampered and unencrypted backups are refused
	for _, bad := range []string{"../etc", "20991231T000000Z"} {
		if _, err := te.svc.PrepareBackupArchive(bad); err == nil {
			t.Fatalf("%s accepted", bad)
		}
	}
	os.WriteFile(filepath.Join(te.home, "backups", "base", id, "objects.tar.gz.age"), []byte("x"), 0o644)
	if _, err := te.svc.PrepareBackupArchive(id); err == nil {
		t.Fatal("tampered backup accepted")
	}
	writeBackup(t, te.home, "20261106T000000Z", map[string]string{"rdlultra.dump": "plain", "schema-version.txt": "42"})
	if _, err := te.svc.PrepareBackupArchive("20261106T000000Z"); err == nil {
		t.Fatal("unencrypted backup accepted")
	}
}

func TestBackupListHasCompletedAt(t *testing.T) {
	te, id := restoreEnv(t)
	bl, _ := te.svc.Backups()
	if len(bl.Backups) != 1 || bl.Backups[0].ID != id || bl.Backups[0].CompletedAt == nil || bl.Backups[0].CompletedAt.Before(bl.Backups[0].CreatedAt) {
		t.Fatalf("%+v", bl.Backups)
	}
}

func TestHostKeyAlgorithms(t *testing.T) {
	for in, want := range map[string]string{
		"ssh-ed25519 AAAAC3Nz":         "ssh-ed25519",
		"ssh-rsa AAAAB3Nz":             "rsa-sha2-512 rsa-sha2-256 ssh-rsa",
		"ecdsa-sha2-nistp256 AAAAE2Vj": "ecdsa-sha2-nistp256",
	} {
		if got := hostKeyAlgorithms(in); got != want {
			t.Errorf("%s: %q, want %q", in, got, want)
		}
	}
}
