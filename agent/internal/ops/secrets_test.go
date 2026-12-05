package ops

import (
	"bytes"
	"context"
	"crypto/sha256"
	"encoding/base64"
	"encoding/json"
	"fmt"
	"os"
	"path/filepath"
	"strings"
	"sync"
	"testing"
	"time"

	"rdlultra.net/agent/internal/auth"
	"rdlultra.net/agent/internal/docker"
	"rdlultra.net/agent/internal/jobs"
)

// secretEnv: a tenv with the installed secrets layout (masters + per-service projections).
type secretEnv struct {
	*tenv
	mu    sync.Mutex
	steps []string
	// psqlOK decides the exit code of a psql step by the password it authenticates with (first stdin line)
	rolePassword string
	failProbe    int // fail the next n health-gate probes
}

func newSecretEnv(t *testing.T) *secretEnv {
	t.Helper()
	te := newTenv(t)
	te.svc.KeyUsage = &auth.KeyUsage{}
	te.svc.SecretSwitchTimeout = 2 * time.Second
	te.svc.KekResealTimeout = 5 * time.Second
	te.svc.KekConfirmTimeout = 300 * time.Millisecond
	sec := filepath.Join(te.home, "secrets")
	for _, d := range []string{"runtime/api", "runtime/postgres", "runtime/backup"} {
		if err := os.MkdirAll(filepath.Join(sec, d), 0o700); err != nil {
			t.Fatal(err)
		}
	}
	kek, _ := randKeyB64()
	agentKey, _ := randKeyB64()
	files := map[string]string{
		"db_password": "oldpassword", "runtime/api/DB_PASSWORD": "oldpassword", "runtime/postgres/POSTGRES_PASSWORD": "oldpassword",
		"runtime/backup/PGPASSWORD": "oldpassword", "kek.b64": kek, "runtime/api/APP_KEK_BASE64": kek,
		"agent_hmac.key": agentKey, "runtime/api/ULTRA_AGENT_HMAC_KEY": agentKey,
	}
	for rel, v := range files {
		if err := os.WriteFile(filepath.Join(sec, filepath.FromSlash(rel)), []byte(v+"\n"), 0o600); err != nil {
			t.Fatal(err)
		}
	}
	se := &secretEnv{tenv: te, rolePassword: "oldpassword"}
	te.d.run = func(ctx context.Context, step string, spec docker.CreateSpec) ([]string, int) {
		se.mu.Lock()
		defer se.mu.Unlock()
		se.steps = append(se.steps, step)
		switch step {
		case "probe":
			if se.failProbe > 0 {
				se.failProbe--
				return []string{"health gate: http://api:8080/actuator/health/readiness failed"}, 1
			}
			return []string{"ok"}, 0
		case "alter", "altercheck", "rbcheck", "rbalter":
		default:
			return []string{"unexpected step " + step}, 99
		}
		return nil, 0 // psql: decided after stdin arrives (see psqlExit)
	}
	return se
}

// psql steps: the fake checks the password (stdin line 1) against the role's and applies ALTER ROLE.
func (se *secretEnv) wirePsql(t *testing.T) {
	inner := se.d.run
	se.d.run = func(ctx context.Context, step string, spec docker.CreateSpec) ([]string, int) {
		out, code := inner(ctx, step, spec)
		if step != "alter" && step != "altercheck" && step != "rbcheck" && step != "rbalter" {
			return out, code
		}
		// stdin is attached and closed before start: read it
		var in []byte
		for i := 0; i < 200 && in == nil; i++ {
			in = se.d.stdinOf(step)
			if in == nil {
				time.Sleep(2 * time.Millisecond)
			}
		}
		pw, sql, _ := strings.Cut(string(in), "\n")
		se.mu.Lock()
		defer se.mu.Unlock()
		if !roleAccepts(se.rolePassword, pw) {
			return []string{"psql: error: password authentication failed for user \"rdlultra\""}, 2
		}
		if v, ok := strings.CutPrefix(sql, "ALTER ROLE rdlultra WITH PASSWORD '"); ok {
			se.rolePassword = strings.TrimSuffix(strings.TrimSpace(v), "';") // the SCRAM verifier, as PostgreSQL stores it
		}
		return nil, 0
	}
}

// roleAccepts: plain password (initial state) or a SCRAM-SHA-256 verifier checked like PostgreSQL does.
func roleAccepts(stored, pw string) bool {
	if !strings.HasPrefix(stored, "SCRAM-SHA-256$") {
		return stored == pw
	}
	var iter int
	rest := strings.TrimPrefix(stored, "SCRAM-SHA-256$")
	head, _, _ := strings.Cut(rest, "$")
	it, saltB64, _ := strings.Cut(head, ":")
	if _, err := fmt.Sscanf(it, "%d", &iter); err != nil {
		return false
	}
	salt, _ := base64.StdEncoding.DecodeString(saltB64)
	v, err := scramVerifier(pw, salt, iter)
	return err == nil && v == stored
}

func (se *secretEnv) read(t *testing.T, rel string) string {
	t.Helper()
	b, err := os.ReadFile(filepath.Join(se.home, "secrets", filepath.FromSlash(rel)))
	if err != nil {
		return "<missing>"
	}
	return strings.TrimSpace(string(b))
}

func (se *secretEnv) submit(t *testing.T, secret string) *jobs.Job {
	t.Helper()
	req := jobs.SubmitRequest{Type: "secret.rotate", Params: json.RawMessage(`{"secret":"` + secret + `"}`), RequestedBy: "user:1", Reason: "rotation test", Source: "panel"}
	if secret == "kek" {
		a, m := "user:2", "four-eyes"
		req.ApprovedBy, req.ApprovalMode = &a, &m
	}
	j, _, err := se.eng.Submit(req)
	if err != nil {
		t.Fatalf("submit: %v", err)
	}
	return j
}

func (se *secretEnv) wait(t *testing.T, id string, timeout time.Duration) *jobs.Job {
	t.Helper()
	deadline := time.Now().Add(timeout)
	for time.Now().Before(deadline) {
		if cur, _ := se.eng.Store.Get(id); cur.State.Terminal() {
			ctx, cancel := context.WithTimeout(context.Background(), time.Second)
			se.eng.Wait(ctx, id)
			cancel()
			cur, _ = se.eng.Store.Get(id)
			return cur
		}
		time.Sleep(5 * time.Millisecond)
	}
	t.Fatalf("job %s did not finish:\n%s", id, logsOf(t, se.tenv, id))
	return nil
}

func (se *secretEnv) waitPhase(t *testing.T, id, phase string) {
	t.Helper()
	for i := 0; i < 1000; i++ {
		if st := se.svc.loadSecretState(id); st != nil && st.Phase == phase {
			return
		}
		time.Sleep(5 * time.Millisecond)
	}
	t.Fatalf("phase %s not reached:\n%s", phase, logsOf(t, se.tenv, id))
}

func TestValidateSecretRotate(t *testing.T) {
	for _, ok := range []string{`{"secret":"db"}`, `{"secret":"agent"}`, `{"secret":"kek"}`} {
		if _, err := validateSecretRotate(json.RawMessage(ok)); err != nil {
			t.Fatal(ok, err)
		}
	}
	for _, bad := range []string{`{}`, `{"secret":"smtp"}`, `{"secret":"kek","x":1}`} {
		if _, err := validateSecretRotate(json.RawMessage(bad)); err == nil {
			t.Fatal(bad)
		}
	}
	// four-eyes for the KEK only (K30)
	te := newTenv(t)
	op, _ := te.eng.Op("secret.rotate")
	if !op.RequiresFourEyes(json.RawMessage(`{"secret":"kek"}`)) || op.RequiresFourEyes(json.RawMessage(`{"secret":"db"}`)) {
		t.Fatal("four-eyes rule")
	}
}

func TestScramVerifierMatchesPostgres(t *testing.T) {
	// RFC 7677 test vector: user "user", password "pencil", salt W22ZaJ0SNY7soEsUEjb6gQ==, 4096 iterations
	salt, _ := base64.StdEncoding.DecodeString("W22ZaJ0SNY7soEsUEjb6gQ==")
	v, err := scramVerifier("pencil", salt, 4096)
	if err != nil {
		t.Fatal(err)
	}
	want := "SCRAM-SHA-256$4096:W22ZaJ0SNY7soEsUEjb6gQ==$WG5d8oPm3OtcPnkdi4Uo7BkeZkBFzpcXkuLmtbsT4qY=:wfPLwcE6nTWhTAmQ7tl2KeoiWGPlZqQxSrmfPwDl2dU="
	if v != want {
		t.Fatalf("got %s", v)
	}
}

func TestDBRotateSuccess(t *testing.T) {
	se := newSecretEnv(t)
	se.wirePsql(t)
	j := se.wait(t, se.submit(t, "db").ID, 10*time.Second)
	if j.State != jobs.Succeeded {
		t.Fatalf("%s %+v\n%s", j.State, j.Error, logsOf(t, se.tenv, j.ID))
	}
	pw := se.read(t, "db_password")
	if pw == "oldpassword" || len(pw) != 32 {
		t.Fatalf("master not rotated (%d chars)", len(pw))
	}
	for _, rel := range []string{"runtime/api/DB_PASSWORD", "runtime/postgres/POSTGRES_PASSWORD", "runtime/backup/PGPASSWORD"} {
		if se.read(t, rel) != pw {
			t.Fatalf("%s not rotated", rel)
		}
	}
	if se.read(t, "db_password.next") != "<missing>" {
		t.Fatal("next file left behind")
	}
	alter := string(se.d.stdinOf("alter"))
	if !strings.HasPrefix(alter, "oldpassword\nALTER ROLE rdlultra WITH PASSWORD 'SCRAM-SHA-256$4096:") || strings.Contains(alter, pw) {
		t.Fatal("the ALTER statement must carry a SCRAM verifier, never the password")
	}
	logs := logsOf(t, se.tenv, j.ID)
	if strings.Contains(logs, pw) || strings.Contains(logs, "oldpassword") {
		t.Fatal("a password is in the job log")
	}
	if !strings.Contains(strings.Join(se.d.restarts, ","), "api") {
		t.Fatal("api not restarted")
	}
	var res map[string]any
	_ = json.Unmarshal(j.Result, &res)
	if res["secret"] != "db" {
		t.Fatalf("%v", res)
	}
}

func TestDBRotateWriteFailureRollsBack(t *testing.T) {
	se := newSecretEnv(t)
	se.wirePsql(t)
	// the backup projection cannot be replaced (a directory in its place): after ALTER ROLE and the API's file
	p := filepath.Join(se.home, "secrets", "runtime", "backup", "PGPASSWORD")
	os.Remove(p)
	os.MkdirAll(filepath.Join(p, "blocker"), 0o700)
	// keep a snapshot so the projection counts as installed
	j := se.submit(t, "db")
	// the snapshot reads the directory and fails → nothing changed: precheck-like failure
	j = se.wait(t, j.ID, 10*time.Second)
	if j.State != jobs.Failed {
		t.Fatalf("%s %+v", j.State, j.Error)
	}
	if se.read(t, "db_password") != "oldpassword" || se.rolePassword != "oldpassword" {
		t.Fatal("something changed")
	}

	// a failure after the ALTER: health gate fails after the restart → files back, role back, api restarted again
	os.RemoveAll(p)
	os.WriteFile(p, []byte("oldpassword\n"), 0o600)
	se.failProbe = 1
	restartsBefore := len(se.d.restarts)
	j = se.wait(t, se.submit(t, "db").ID, 10*time.Second)
	if j.State != jobs.RolledBack {
		t.Fatalf("%s %+v\n%s", j.State, j.Error, logsOf(t, se.tenv, j.ID))
	}
	for _, rel := range []string{"db_password", "runtime/api/DB_PASSWORD", "runtime/postgres/POSTGRES_PASSWORD", "runtime/backup/PGPASSWORD"} {
		if se.read(t, rel) != "oldpassword" {
			t.Fatalf("%s not restored", rel)
		}
	}
	if !roleAccepts(se.rolePassword, "oldpassword") || !strings.Contains(string(se.d.stdinOf("rbalter")), "ALTER ROLE") {
		t.Fatal("role password not set back")
	}
	if len(se.d.restarts)-restartsBefore != 2 {
		t.Fatalf("api restarts %v", se.d.restarts[restartsBefore:])
	}
}

func TestDBRotateResumeAfterAlter(t *testing.T) {
	se := newSecretEnv(t)
	se.wirePsql(t)
	// state as left by an agent killed right after ALTER ROLE
	id := "j-resume-db"
	snap := filepath.Join(se.svc.secretJobDir(id), "before")
	os.MkdirAll(snap, 0o700)
	for rel, name := range map[string]string{"db_password": "db_password", "runtime/api/DB_PASSWORD": "api__DB_PASSWORD",
		"runtime/postgres/POSTGRES_PASSWORD": "postgres__POSTGRES_PASSWORD", "runtime/backup/PGPASSWORD": "backup__PGPASSWORD"} {
		b, _ := os.ReadFile(filepath.Join(se.home, "secrets", rel))
		os.WriteFile(filepath.Join(snap, name), b, 0o600)
	}
	os.WriteFile(filepath.Join(se.home, "secrets", "db_password.next"), []byte("newpassword0123456789012345678901"), 0o600)
	se.rolePassword = "newpassword0123456789012345678901"
	st := &secretState{Secret: "db", Phase: "altering", Snapshot: snap, StartedAt: time.Now()}
	if err := se.svc.saveSecretState(id, st); err != nil {
		t.Fatal(err)
	}
	var logs []string
	out, err := se.svc.resumeSecretRotate(context.Background(), &jobs.Job{ID: id, Type: "secret.rotate"}, func(l, m string) { logs = append(logs, m) })
	if err != nil || out == nil || out.State != jobs.Succeeded {
		t.Fatalf("%v %+v %v", err, out, logs)
	}
	if se.read(t, "runtime/api/DB_PASSWORD") != "newpassword0123456789012345678901" || se.read(t, "db_password") != "newpassword0123456789012345678901" {
		t.Fatal("not completed")
	}
}

func TestAgentKeyRotationTwoKeyOverlap(t *testing.T) {
	se := newSecretEnv(t)
	oldKey, _ := auth.DecodeKey([]byte(se.read(t, "agent_hmac.key")))
	j := se.submit(t, "agent")
	se.waitPhase(t, j.ID, "staged")
	next := se.read(t, "runtime/api/ULTRA_AGENT_HMAC_KEY_NEXT")
	if next == "<missing>" || next != se.read(t, "agent_hmac.next.key") {
		t.Fatal("next key not staged for the API")
	}
	nk, _ := auth.DecodeKey([]byte(next))
	se.svc.KeyUsage.Seen(auth.KeyID(nk), time.Now()) // the API signs with the new key
	j = se.wait(t, j.ID, 10*time.Second)
	if j.State != jobs.Succeeded {
		t.Fatalf("%s %+v\n%s", j.State, j.Error, logsOf(t, se.tenv, j.ID))
	}
	if se.read(t, "agent_hmac.key") != next || se.read(t, "runtime/api/ULTRA_AGENT_HMAC_KEY") != next ||
		se.read(t, "agent_hmac.next.key") != "<missing>" || se.read(t, "runtime/api/ULTRA_AGENT_HMAC_KEY_NEXT") != "<missing>" {
		t.Fatal("not promoted")
	}
	var res map[string]any
	_ = json.Unmarshal(j.Result, &res)
	if res["oldKeyId"] != auth.KeyID(oldKey) || res["newKeyId"] != auth.KeyID(nk) {
		t.Fatalf("%v", res)
	}
	if strings.Contains(logsOf(t, se.tenv, j.ID), next) {
		t.Fatal("key in the log")
	}
}

func TestAgentKeyRotationNotSwitchedRollsBack(t *testing.T) {
	se := newSecretEnv(t)
	se.svc.SecretSwitchTimeout = 200 * time.Millisecond
	old := se.read(t, "agent_hmac.key")
	j := se.wait(t, se.submit(t, "agent").ID, 10*time.Second)
	if j.State != jobs.RolledBack || !strings.Contains(j.Error.Detail, "api_not_switched") {
		t.Fatalf("%s %+v", j.State, j.Error)
	}
	if se.read(t, "agent_hmac.key") != old || se.read(t, "agent_hmac.next.key") != "<missing>" || se.read(t, "runtime/api/ULTRA_AGENT_HMAC_KEY_NEXT") != "<missing>" {
		t.Fatal("not withdrawn")
	}
}

func TestAgentKeyRotationResumesAfterRestart(t *testing.T) {
	se := newSecretEnv(t)
	// state as left by an agent restarted during "staged": the new process has a fresh usage table and accepts both
	old := se.read(t, "agent_hmac.key")
	next, _ := randKeyB64()
	os.WriteFile(filepath.Join(se.home, "secrets", "agent_hmac.next.key"), []byte(next), 0o600)
	os.WriteFile(filepath.Join(se.home, "secrets", "runtime", "api", "ULTRA_AGENT_HMAC_KEY_NEXT"), []byte(next), 0o444)
	ok, _ := auth.DecodeKey([]byte(old))
	nk, _ := auth.DecodeKey([]byte(next))
	st := &secretState{Secret: "agent", Phase: "staged", OldID: auth.KeyID(ok), NewID: auth.KeyID(nk), StagedAt: time.Now(), StartedAt: time.Now()}
	_ = se.svc.saveSecretState("j-resumed", st)
	out, err := se.svc.resumeSecretRotate(context.Background(), &jobs.Job{ID: "j-other", Type: "secret.rotate"}, func(string, string) {})
	if err != nil || out != nil { // no state for another id: nothing had been changed
		t.Fatalf("%v %+v", err, out)
	}
	usage := se.svc.KeyUsage
	go func() {
		time.Sleep(50 * time.Millisecond)
		usage.Seen(auth.KeyID(nk), time.Now()) // the API (re-)reads its files and signs with the new key
	}()
	out, err = se.svc.resumeSecretRotate(context.Background(), &jobs.Job{ID: "j-resumed", Type: "secret.rotate"}, func(string, string) {})
	if err != nil || out.State != jobs.Succeeded {
		t.Fatalf("%v %+v", err, out)
	}
	if se.read(t, "agent_hmac.key") != next || se.read(t, "agent_hmac.next.key") != "<missing>" {
		t.Fatal("not promoted after resume")
	}
}

func validBackupNow(t *testing.T, se *secretEnv) {
	id := time.Now().UTC().Format("20060102T150405Z")
	writeBackup(t, se.home, id, goodFiles)
	if err := se.svc.saveVerify(&VerifyReport{Backup: id, Status: "valid", VerifiedAt: time.Now().Add(time.Minute)}); err != nil {
		t.Fatal(err)
	}
}

func TestKekRotationEndToEnd(t *testing.T) {
	se := newSecretEnv(t)
	oldB64 := se.read(t, "kek.b64")
	oldKey, _ := decodeKek(oldB64)
	// no recent valid backup → precheck_failed, nothing generated
	j := se.wait(t, se.submit(t, "kek").ID, 10*time.Second)
	if j.State != jobs.Failed || j.Error.Code != "precheck_failed" || se.read(t, "kek.next.b64") != "<missing>" {
		t.Fatalf("%s %+v", j.State, j.Error)
	}
	validBackupNow(t, se)
	j = se.submit(t, "kek")
	se.waitPhase(t, j.ID, "generated")
	nextB64 := se.read(t, "runtime/api/APP_KEK_NEXT_BASE64")
	nextKey, err := decodeKek(nextB64)
	if err != nil || nextB64 != se.read(t, "kek.next.b64") {
		t.Fatal("next KEK not offered", err)
	}
	st := se.svc.SecretStatus()
	kek := st["kek"].(map[string]any)
	if kek["currentKid"] != kekKid(oldKey) || kek["nextKid"] != kekKid(nextKey) || kek["rotation"] == nil {
		t.Fatalf("%v", kek)
	}
	if b, _ := json.Marshal(st); bytes.Contains(b, []byte(nextB64)) || bytes.Contains(b, []byte(oldB64)) {
		t.Fatal("status carries a key")
	}
	// wrong reports are refused
	for _, r := range []map[string]any{
		{"jobId": j.ID, "phase": "resealed", "kid": "00000000"},
		{"jobId": j.ID, "phase": "retired", "kid": kekKid(nextKey)},
		{"jobId": "j-nope", "phase": "resealed", "kid": kekKid(nextKey)},
		{"jobId": j.ID, "phase": "bogus", "kid": kekKid(nextKey)},
	} {
		b, _ := json.Marshal(r)
		if err := se.svc.KekReport(b); err == nil {
			t.Fatalf("accepted %v", r)
		}
	}
	counts := map[string]map[string]int64{"person-data-key": {"resealed": 8, "current": 0, "shredded": 2, "unreadable": 0},
		"mfa-secret": {"resealed": 1}}
	b, _ := json.Marshal(map[string]any{"jobId": j.ID, "phase": "resealed", "kid": kekKid(nextKey), "counts": counts,
		"ledger": map[string]any{"entries": 3, "rechained": true}})
	if err := se.svc.KekReport(b); err != nil {
		t.Fatal(err)
	}
	se.waitPhase(t, j.ID, "promoted")
	if se.read(t, "kek.b64") != nextB64 || se.read(t, "runtime/api/APP_KEK_BASE64") != nextB64 ||
		se.read(t, "kek.next.b64") != "<missing>" || se.read(t, "runtime/api/APP_KEK_NEXT_BASE64") != "<missing>" {
		t.Fatal("not promoted")
	}
	b, _ = json.Marshal(map[string]any{"jobId": j.ID, "phase": "retired", "kid": kekKid(nextKey), "counts": counts, "remaining": map[string]int64{}})
	if err := se.svc.KekReport(b); err != nil {
		t.Fatal(err)
	}
	j = se.wait(t, j.ID, 10*time.Second)
	if j.State != jobs.Succeeded {
		t.Fatalf("%s %+v\n%s", j.State, j.Error, logsOf(t, se.tenv, j.ID))
	}
	// the history holds the old KEK, sealed with the new one; the runtime copy is identical
	h, err := se.svc.readKekHistory()
	if err != nil || h.SealedWith != kekKid(nextKey) || len(h.Entries) != 1 || h.Entries[0].Kid != kekKid(oldKey) {
		t.Fatalf("%v %+v", err, h)
	}
	if se.read(t, "runtime/api/APP_KEK_HISTORY") != se.read(t, "kek_history.json") {
		t.Fatal("history not projected")
	}
	keys, err := openHistory(h, nextKey)
	if err != nil || !bytes.Equal(keys[kekKid(oldKey)], oldKey) {
		t.Fatal("old KEK not recoverable", err)
	}
	if _, err := openHistory(h, oldKey); err == nil {
		t.Fatal("history opened with the wrong key")
	}
	var res map[string]any
	_ = json.Unmarshal(j.Result, &res)
	if res["oldKid"] != kekKid(oldKey) || res["newKid"] != kekKid(nextKey) || res["historyEntries"] != float64(1) || res["counts"] == nil {
		t.Fatalf("%v", res)
	}
	logs := logsOf(t, se.tenv, j.ID)
	if strings.Contains(logs, nextB64) || strings.Contains(logs, oldB64) {
		t.Fatal("a KEK is in the log")
	}

	// a second rotation keeps both earlier KEKs in the history
	k1 := nextKey
	j = se.submit(t, "kek")
	se.waitPhase(t, j.ID, "generated")
	k2, _ := decodeKek(se.read(t, "kek.next.b64"))
	b, _ = json.Marshal(map[string]any{"jobId": j.ID, "phase": "resealed", "kid": kekKid(k2), "counts": counts})
	if err := se.svc.KekReport(b); err != nil {
		t.Fatal(err)
	}
	j = se.wait(t, j.ID, 10*time.Second) // no "retired" report: a warning only
	if j.State != jobs.Succeeded || !strings.Contains(string(j.Result), "api_not_confirmed") {
		t.Fatalf("%s %s", j.State, j.Result)
	}
	h, _ = se.svc.readKekHistory()
	keys, err = openHistory(h, k2)
	if err != nil || len(keys) != 2 || !bytes.Equal(keys[kekKid(oldKey)], oldKey) || !bytes.Equal(keys[kekKid(k1)], k1) {
		t.Fatalf("history after two rotations: %v %d", err, len(keys))
	}
}

func TestKekRotationResealTimeoutKeepsBothAndResumes(t *testing.T) {
	se := newSecretEnv(t)
	se.svc.KekResealTimeout = 100 * time.Millisecond
	validBackupNow(t, se)
	oldB64 := se.read(t, "kek.b64")
	j := se.wait(t, se.submit(t, "kek").ID, 10*time.Second)
	if j.State != jobs.Failed || j.Error.Code != "reseal_timeout" {
		t.Fatalf("%s %+v", j.State, j.Error)
	}
	next := se.read(t, "kek.next.b64")
	if se.read(t, "kek.b64") != oldB64 || next == "<missing>" || se.read(t, "runtime/api/APP_KEK_NEXT_BASE64") != next {
		t.Fatal("both KEKs must stay available")
	}
	// resubmitting continues with the same new KEK
	se.svc.KekResealTimeout = 5 * time.Second
	j = se.submit(t, "kek")
	se.waitPhase(t, j.ID, "generated")
	if se.read(t, "kek.next.b64") != next {
		t.Fatal("a new next KEK replaced the staged one")
	}
	nk, _ := decodeKek(next)
	b, _ := json.Marshal(map[string]any{"jobId": j.ID, "phase": "resealed", "kid": kekKid(nk), "counts": map[string]any{}})
	if err := se.svc.KekReport(b); err != nil {
		t.Fatal(err)
	}
	if j = se.wait(t, j.ID, 10*time.Second); j.State != jobs.Succeeded || se.read(t, "kek.b64") != next {
		t.Fatalf("%s %+v", j.State, j.Error)
	}
}

func TestKekPromoteIsIdempotent(t *testing.T) {
	se := newSecretEnv(t)
	oldKey, _ := decodeKek(se.read(t, "kek.b64"))
	nb, _ := randKeyB64()
	nk, _ := decodeKek(nb)
	os.WriteFile(filepath.Join(se.home, "secrets", "kek.next.b64"), []byte(nb), 0o600)
	st := &secretState{Secret: "kek", Phase: "resealed", OldID: kekKid(oldKey), NewID: kekKid(nk), StartedAt: time.Now()}
	jc := recoveryRunner{id: "j-promote", logf: func(string, string) {}}
	if err := se.svc.kekPromote(jc, st); err != nil {
		t.Fatal(err)
	}
	h1 := se.read(t, "kek_history.json")
	// crash after the switch, before the clean-up: run again
	os.WriteFile(filepath.Join(se.home, "secrets", "runtime", "api", "APP_KEK_NEXT_BASE64"), []byte(nb), 0o444)
	if err := se.svc.kekPromote(jc, st); err != nil {
		t.Fatal(err)
	}
	if se.read(t, "kek_history.json") != h1 || se.read(t, "runtime/api/APP_KEK_NEXT_BASE64") != "<missing>" {
		t.Fatal("second promote changed the history or left the next key")
	}
	// resume from "promoted" without the API's confirmation: succeeds with a warning
	st.Phase = "promoted"
	se.svc.saveSecretState("j-promote", st)
	out, err := se.svc.resumeSecretRotate(context.Background(), &jobs.Job{ID: "j-promote", Type: "secret.rotate"}, func(string, string) {})
	if err != nil || out.State != jobs.Succeeded {
		t.Fatalf("%v %+v", err, out)
	}
}

func TestKekKidIsStable(t *testing.T) {
	// the API computes the same id (MasterKeyTest): sha256("rdlultra-kek-id:" || key)[:4] in hex
	key := bytes.Repeat([]byte{7}, 32)
	sum := sha256.Sum256(append([]byte("rdlultra-kek-id:"), key...))
	if kekKid(key) != strings.ToLower(base16(sum[:4])) || kekKid(key) != "71807ae6" {
		t.Fatal(kekKid(key))
	}
}

func base16(b []byte) string {
	const hexd = "0123456789abcdef"
	out := make([]byte, 0, len(b)*2)
	for _, c := range b {
		out = append(out, hexd[c>>4], hexd[c&15])
	}
	return string(out)
}
