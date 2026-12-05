package ops

import (
	"archive/zip"
	"context"
	"crypto/sha256"
	"encoding/base64"
	"encoding/hex"
	"encoding/json"
	"encoding/pem"
	"fmt"
	"net/http"
	"os"
	"path/filepath"
	"slices"
	"strings"
	"sync"
	"testing"
	"time"

	"rdlultra.net/agent/internal/docker"
	"rdlultra.net/agent/internal/jobs"
	"rdlultra.net/agent/internal/problem"
)

const (
	testSession = "0f8c2d1e-3b4a-4c5d-8e9f-a0b1c2d3e4f5"
	testDBPass  = "Ultra-DB-pass-7781"
	testSrcPass = "rdlsis-ro-secret-991"
)

var testSessionKey = base64.StdEncoding.EncodeToString([]byte("0123456789abcdef0123456789abcdef"))

func newImportEnv(t *testing.T) *tenv {
	t.Helper()
	te := newTenv(t)
	te.svc.Cfg.MigrateImage = "ghcr.io/rdlultra/migrate:test"
	te.svc.Cfg.EgressNetwork = "rdlultra_egress"
	os.WriteFile(filepath.Join(te.home, "secrets", "db_password"), []byte(testDBPass+"\n"), 0o600)
	return te
}

func (te *tenv) sessDir() string { return filepath.Join(te.home, "import", testSession) }

// writeSnapshot makes the session look snapshotted.
func (te *tenv) writeSnapshot(t *testing.T) {
	t.Helper()
	os.MkdirAll(filepath.Join(te.sessDir(), "runs"), 0o770)
	os.WriteFile(filepath.Join(te.sessDir(), importSnapshot), []byte("encrypted"), 0o640)
}

func (te *tenv) submitImport(t *testing.T, typ, params, secrets string) *jobs.Job {
	t.Helper()
	req := jobs.SubmitRequest{Type: typ, Params: json.RawMessage(params), RequestedBy: "user:1", Reason: "rdl-sis import", Source: "panel"}
	if secrets != "" {
		req.Secrets = json.RawMessage(secrets)
	}
	if typ == "import.migrate" {
		approver, mode := "user:2", "four-eyes"
		req.ApprovedBy, req.ApprovalMode = &approver, &mode
	}
	j, _, err := te.eng.Submit(req)
	if err != nil {
		t.Fatalf("submit %s: %v", typ, err)
	}
	ctx, cancel := context.WithTimeout(context.Background(), 10*time.Second)
	defer cancel()
	te.eng.Wait(ctx, j.ID)
	cur, _ := te.eng.Store.Get(j.ID)
	return cur
}

// toolResult writes result.json (and extra files) into the run directory of the container's job.
func toolResult(t *testing.T, spec docker.CreateSpec, result string, extra map[string]string) {
	t.Helper()
	run := filepath.Join(spec.Mounts[0].Source, "runs", spec.Labels[LabelJob])
	if result != "" {
		if err := os.WriteFile(filepath.Join(run, "result.json"), []byte(result), 0o640); err != nil {
			t.Error(err)
		}
	}
	for n, c := range extra {
		os.WriteFile(filepath.Join(run, n), []byte(c), 0o640)
	}
}

func stepNames(j *jobs.Job) []string {
	var out []string
	for _, s := range j.Steps {
		out = append(out, s.Name+":"+string(s.Status))
	}
	return out
}

func indexOfStep(j *jobs.Job, name string) int {
	for i, s := range j.Steps {
		if s.Name == name {
			return i
		}
	}
	return -1
}

func testCaPem() string {
	return string(pem.EncodeToMemory(&pem.Block{Type: "CERTIFICATE", Bytes: []byte("not really DER but a PEM certificate block")}))
}

func TestImportParamValidation(t *testing.T) {
	conn := func(mut string) string {
		return `{"session":"` + testSession + `","mode":"test","source":{"kind":"connection","host":"db.uni.edu.tr","port":5432,"database":"rdlsis","username":"ro_user","tls":"require"` + mut + `},"smtp":true}`
	}
	good := []string{conn(""), conn(`,"caPem":` + jsonStr(testCaPem())),
		`{"session":"` + testSession + `","mode":"snapshot","source":{"kind":"upload"},"smtp":false}`}
	for _, g := range good {
		if _, err := validateImportSource(json.RawMessage(g)); err != nil {
			t.Errorf("rejected %s: %v", g, err)
		}
	}
	bad := map[string]string{
		"upper-case session":  strings.Replace(conn(""), testSession, strings.ToUpper(testSession), 1),
		"bad mode":            strings.Replace(conn(""), `"test"`, `"drop"`, 1),
		"host injection":      strings.Replace(conn(""), "db.uni.edu.tr", "db.uni.edu.tr/x?a=b", 1),
		"port":                strings.Replace(conn(""), "5432", "70000", 1),
		"database":            strings.Replace(conn(""), `"rdlsis"`, `"rdl sis"`, 1),
		"username":            strings.Replace(conn(""), `"ro_user"`, `"ro&user=x"`, 1),
		"tls":                 strings.Replace(conn(""), `"require"`, `"allow"`, 1),
		"ca not a cert":       conn(`,"caPem":` + jsonStr(string(pem.EncodeToMemory(&pem.Block{Type: "PRIVATE KEY", Bytes: []byte("k")})))),
		"ca garbage":          conn(`,"caPem":"hello"`),
		"ca too big":          conn(`,"caPem":` + jsonStr(strings.Repeat(testCaPem(), 300))),
		"unknown field":       conn(`,"password":"x"`),
		"upload with host":    `{"session":"` + testSession + `","mode":"snapshot","source":{"kind":"upload","host":"x"}}`,
		"upload test":         `{"session":"` + testSession + `","mode":"test","source":{"kind":"upload"}}`,
		"unknown source kind": `{"session":"` + testSession + `","mode":"test","source":{"kind":"ftp"}}`,
	}
	for name, b := range bad {
		if _, err := validateImportSource(json.RawMessage(b)); err == nil {
			t.Errorf("%s accepted", name)
		}
	}

	plan := func(opts, cm string) string {
		return `{"session":"` + testSession + `","options":` + opts + `,"codeMap":` + cm + `}`
	}
	okOpts := `{"locale":"tr","passwords":"keep","migrationDate":"2026-12-01"}`
	okMap := `[{"domain":"staff_position","value":"Uzman","code":"inst:specialist","skip":false},{"domain":"staff_position","value":"Okutman","code":null,"skip":true}]`
	if _, err := validateImportPlan(json.RawMessage(plan(okOpts, okMap))); err != nil {
		t.Fatal(err)
	}
	norm, err := validateImportPlan(json.RawMessage(plan(`{"locale":"az","passwords":"invite"}`, "null")))
	if err != nil || !strings.Contains(string(norm), `"codeMap":[]`) {
		t.Fatalf("null code map: %s %v", norm, err)
	}
	if _, err := validateImportMigrate(json.RawMessage(strings.TrimSuffix(plan(okOpts, okMap), "}") + `,"maintenance":true,"resumeOf":"j-20261205T101500Z-0a1b2c3d"}`)); err != nil {
		t.Fatal(err)
	}
	many := make([]string, 5001)
	for i := range many {
		many[i] = fmt.Sprintf(`{"domain":"d_x","value":"v%d","code":null,"skip":false}`, i)
	}
	badPlans := map[string]string{
		"locale":         plan(`{"locale":"de","passwords":"keep"}`, "[]"),
		"passwords":      plan(`{"locale":"tr","passwords":"reset"}`, "[]"),
		"date":           plan(`{"locale":"tr","passwords":"keep","migrationDate":"2026-13-01"}`, "[]"),
		"date format":    plan(`{"locale":"tr","passwords":"keep","migrationDate":"1.12.2026"}`, "[]"),
		"domain":         plan(okOpts, `[{"domain":"Staff","value":"x","code":null,"skip":false}]`),
		"code":           plan(okOpts, `[{"domain":"staff_position","value":"x","code":"INST:X","skip":false}]`),
		"value too long": plan(okOpts, `[{"domain":"staff_position","value":"`+strings.Repeat("ş", 501)+`","code":null,"skip":false}]`),
		"duplicate":      plan(okOpts, `[{"domain":"a_b","value":"x","code":null,"skip":true},{"domain":"a_b","value":"x","code":null,"skip":false}]`),
		"too many":       plan(okOpts, "["+strings.Join(many, ",")+"]"),
		"plan maint":     strings.TrimSuffix(plan(okOpts, "[]"), "}") + `,"maintenance":true}`,
		"unknown entry":  plan(okOpts, `[{"domain":"a_b","value":"x","code":null,"skip":false,"x":1}]`),
	}
	for name, b := range badPlans {
		if _, err := validateImportPlan(json.RawMessage(b)); err == nil {
			t.Errorf("plan %s accepted", name)
		}
	}
	if _, err := validateImportMigrate(json.RawMessage(strings.TrimSuffix(plan(okOpts, "[]"), "}") + `,"resumeOf":"../../etc"}`)); err == nil {
		t.Error("bad resumeOf accepted")
	}
	if _, err := validateImportCleanup(json.RawMessage(`{"session":"../x"}`)); err == nil {
		t.Error("cleanup with a path accepted")
	}

	// secrets
	if err := validateImportSourceSecrets(json.RawMessage(`{"sessionKey":"` + testSessionKey + `","password":"p"}`)); err != nil {
		t.Fatal(err)
	}
	for name, s := range map[string]string{
		"short key":      `{"sessionKey":"` + base64.StdEncoding.EncodeToString([]byte("short")) + `"}`,
		"not base64":     `{"sessionKey":"!!!"}`,
		"long password":  `{"password":"` + strings.Repeat("p", 1025) + `"}`,
		"unknown secret": `{"sessionKey":"` + testSessionKey + `","token":"x"}`,
	} {
		if err := validateImportSourceSecrets(json.RawMessage(s)); err == nil {
			t.Errorf("source secrets %s accepted", name)
		}
	}
	if err := validateImportRunSecrets(json.RawMessage(`{"sessionKey":"` + testSessionKey + `","password":"p"}`)); err == nil {
		t.Error("plan accepted a source password")
	}
}

func jsonStr(s string) string { b, _ := json.Marshal(s); return string(b) }

func TestImportSourceConnectionContainer(t *testing.T) {
	te := newImportEnv(t)
	te.d.run = func(ctx context.Context, step string, spec docker.CreateSpec) ([]string, int) {
		if step != "source" {
			return nil, 1
		}
		toolResult(t, spec, `{"ok":true,"command":"check-source","readOnly":true,"schema":{"status":"supported"},"counts":{"users":7},"error":null}`, nil)
		return []string{"@@phase connect", "connected to PostgreSQL 15.8", "@@phase check", "stderr:WARN role has no write privileges", "@@phase NOT A PHASE", "done"}, 0
	}
	params := `{"session":"` + testSession + `","mode":"test","source":{"kind":"connection","host":"db.uni.edu.tr","port":5433,"database":"rdlsis","username":"ro_user","tls":"verify-full","caPem":` + jsonStr(testCaPem()) + `},"smtp":true}`
	j := te.submitImport(t, "import.source", params, `{"password":"`+testSrcPass+`","sessionKey":"`+testSessionKey+`"}`)
	if j.State != jobs.Succeeded {
		t.Fatalf("%s %+v\n%s", j.State, j.Error, logsOf(t, te, j.ID))
	}
	var res map[string]any
	json.Unmarshal(j.Result, &res)
	if res["command"] != "check-source" || res["counts"].(map[string]any)["users"] != float64(7) {
		t.Fatalf("result not passed through: %s", j.Result)
	}
	if got := stepNames(j); !slices.Equal(got, []string{"connect:SUCCEEDED", "check:SUCCEEDED"}) {
		t.Fatalf("steps %v", got)
	}
	if len(te.d.created) != 1 {
		t.Fatalf("%d containers", len(te.d.created))
	}
	spec := te.d.created[0]
	wantCmd := []string{"check-source", "--secrets-stdin", "--source-url", "jdbc:postgresql://db.uni.edu.tr:5433/rdlsis?sslmode=verify-full&sslrootcert=/tmp/source-ca.pem",
		"--source-user", "ro_user", "--out", "/work/runs/" + j.ID, "--smtp"}
	if spec.Image != "ghcr.io/rdlultra/migrate:test" || spec.User != "70:0" || spec.NetworkMode != "rdlultra_egress" ||
		!slices.Equal(spec.Entrypoint, []string{importToolBin}) || !slices.Equal(spec.Cmd, wantCmd) || spec.MemoryBytes != 2<<30 || !spec.OpenStdin {
		t.Fatalf("spec %+v", spec)
	}
	if len(spec.Mounts) != 1 || spec.Mounts[0].Target != "/work" || spec.Mounts[0].ReadOnly || spec.Mounts[0].Source != filepath.ToSlash(te.sessDir()) || spec.Mounts[0].Type != "bind" {
		t.Fatalf("mounts %+v", spec.Mounts)
	}
	all := strings.Join(append(append([]string{}, spec.Env...), spec.Cmd...), " ")
	if strings.Contains(all, testSrcPass) || strings.Contains(all, testSessionKey) || strings.Contains(all, "BEGIN CERTIFICATE") {
		t.Fatal("secret in env or command")
	}
	var in map[string]string
	if err := json.Unmarshal(te.d.stdinOf("source"), &in); err != nil {
		t.Fatal(err)
	}
	if in["sourcePassword"] != testSrcPass || in["snapshotKey"] != testSessionKey || !strings.Contains(in["sourceCaPem"], "BEGIN CERTIFICATE") || in["targetPassword"] != "" {
		t.Fatalf("stdin %v", in)
	}
	logs := logsOf(t, te, j.ID)
	if strings.Contains(logs, testSrcPass) || strings.Contains(logs, testSessionKey) {
		t.Fatal("secret in job log")
	}
	if !strings.Contains(logs, "connected to PostgreSQL 15.8") || !strings.Contains(logs, "@@phase NOT A PHASE") {
		t.Fatalf("tool output missing from the log:\n%s", logs)
	}
	lines, _ := te.eng.Store.ReadLogs(j.ID, 0, 0)
	for _, l := range lines {
		if strings.Contains(l.Msg, "role has no write privileges") && (l.Level != "warn" || l.Step != "check") {
			t.Fatalf("stderr line %+v", l)
		}
	}
	for p, want := range map[string]os.FileMode{filepath.Join(te.home, "import"): 0o750, te.sessDir(): 0o770, filepath.Join(te.sessDir(), "runs", j.ID): 0o770} {
		if st, err := os.Stat(p); err != nil || st.Mode().Perm() != want {
			t.Fatalf("%s: %v %v", p, err, st)
		}
	}
}

func TestImportSourceUploadSnapshot(t *testing.T) {
	te := newImportEnv(t)
	te.d.run = func(ctx context.Context, step string, spec docker.CreateSpec) ([]string, int) {
		toolResult(t, spec, `{"ok":true,"command":"snapshot","snapshot":{"bytes":9},"error":null}`, nil)
		return []string{"@@phase restore", "@@phase snapshot"}, 0
	}
	params := `{"session":"` + testSession + `","mode":"snapshot","source":{"kind":"upload"},"smtp":false}`
	// no upload yet
	if j := te.submitImport(t, "import.source", params, `{"sessionKey":"`+testSessionKey+`"}`); j.State != jobs.Failed || j.Error.Code != "no_upload" {
		t.Fatalf("%s %+v", j.State, j.Error)
	}
	os.WriteFile(filepath.Join(te.sessDir(), importDump), []byte("PGDMP..."), 0o640)
	// a snapshot needs the session key
	if j := te.submitImport(t, "import.source", params, `{}`); j.State != jobs.Failed || j.Error.Code != "secrets_missing" {
		t.Fatalf("%s %+v", j.State, j.Error)
	}
	j := te.submitImport(t, "import.source", params, `{"sessionKey":"`+testSessionKey+`"}`)
	if j.State != jobs.Succeeded {
		t.Fatalf("%s %+v\n%s", j.State, j.Error, logsOf(t, te, j.ID))
	}
	spec := te.d.created[len(te.d.created)-1]
	want := []string{"snapshot", "--secrets-stdin", "--from-dump", "/work/source.dump", "--snapshot", "/work/snapshot.bin", "--out", "/work/runs/" + j.ID}
	if spec.NetworkMode != "none" || !slices.Equal(spec.Cmd, want) {
		t.Fatalf("network %s cmd %v", spec.NetworkMode, spec.Cmd)
	}
	var in map[string]string
	json.Unmarshal(te.d.stdinOf("source"), &in)
	if len(in) != 1 || in["snapshotKey"] != testSessionKey {
		t.Fatalf("stdin %v", in)
	}
	if got := stepNames(j); !slices.Equal(got, []string{"restore:SUCCEEDED", "snapshot:SUCCEEDED"}) {
		t.Fatalf("steps %v", got)
	}
}

func TestImportNotConfiguredAndConnectionNeedsPassword(t *testing.T) {
	te := newImportEnv(t)
	params := `{"session":"` + testSession + `","mode":"test","source":{"kind":"connection","host":"db","port":5432,"database":"d","username":"u","tls":"disable"},"smtp":false}`
	if j := te.submitImport(t, "import.source", params, `{"sessionKey":"`+testSessionKey+`"}`); j.State != jobs.Failed || j.Error.Code != "secrets_missing" {
		t.Fatalf("%s %+v", j.State, j.Error)
	}
	te.svc.Cfg.MigrateImage = ""
	if j := te.submitImport(t, "import.source", params, `{"password":"x"}`); j.State != jobs.Failed || j.Error.Code != "not_configured" {
		t.Fatalf("%s %+v", j.State, j.Error)
	}
	if len(te.d.created) != 0 {
		t.Fatal("container started")
	}
}

const planParams = `{"session":"` + testSession + `","options":{"locale":"tr","passwords":"invite","migrationDate":"2026-12-01"},"codeMap":[{"domain":"staff_position","value":"Uzman","code":"inst:specialist","skip":false}]}`

func TestImportPlanContainerArtifactAndCodeMap(t *testing.T) {
	te := newImportEnv(t)
	// no snapshot yet
	if j := te.submitImport(t, "import.plan", planParams, `{"sessionKey":"`+testSessionKey+`"}`); j.State != jobs.Failed || j.Error.Code != "no_session" {
		t.Fatalf("%s %+v", j.State, j.Error)
	}
	os.MkdirAll(filepath.Join(te.sessDir(), "runs"), 0o770)
	if j := te.submitImport(t, "import.plan", planParams, `{"sessionKey":"`+testSessionKey+`"}`); j.State != jobs.Failed || j.Error.Code != "no_snapshot" {
		t.Fatalf("%s %+v", j.State, j.Error)
	}
	te.writeSnapshot(t)
	var codeMap []byte
	var codeMapMode os.FileMode
	te.d.run = func(ctx context.Context, step string, spec docker.CreateSpec) ([]string, int) {
		p := filepath.Join(spec.Mounts[0].Source, "runs", spec.Labels[LabelJob], "code-map.json")
		codeMap, _ = os.ReadFile(p)
		if st, err := os.Stat(p); err == nil {
			codeMapMode = st.Mode().Perm()
		}
		toolResult(t, spec, `{"ok":true,"command":"plan","blocking":[],"codeGaps":[],"diff":{"unexplained":0},"error":null}`,
			map[string]string{"report.md": "# Rapor\n", "issues.csv": "severity,code\n"})
		os.Symlink("/etc/passwd", filepath.Join(spec.Mounts[0].Source, "runs", spec.Labels[LabelJob], "evil.csv"))
		return []string{"@@phase preflight", "@@phase units", "@@phase report"}, 0
	}
	j := te.submitImport(t, "import.plan", planParams, `{"sessionKey":"`+testSessionKey+`"}`)
	if j.State != jobs.Succeeded {
		t.Fatalf("%s %+v\n%s", j.State, j.Error, logsOf(t, te, j.ID))
	}
	spec := te.d.created[len(te.d.created)-1]
	out := "/work/runs/" + j.ID
	want := []string{"plan", "--secrets-stdin", "--snapshot", "/work/snapshot.bin", "--target-url", "jdbc:postgresql://postgres:5432/rdlultra",
		"--target-user", "rdlultra", "--out", out, "--code-map", out + "/code-map.json", "--locale", "tr", "--passwords", "invite", "--migration-date", "2026-12-01"}
	if spec.NetworkMode != "rdlultra_backend" || spec.User != "70:0" || spec.MemoryBytes != 3<<30 || !slices.Equal(spec.Cmd, want) {
		t.Fatalf("spec %+v", spec)
	}
	if strings.Contains(strings.Join(append(spec.Env, spec.Cmd...), " "), testDBPass) {
		t.Fatal("db password in env or command")
	}
	var in map[string]string
	json.Unmarshal(te.d.stdinOf("plan"), &in)
	if len(in) != 2 || in["targetPassword"] != testDBPass || in["snapshotKey"] != testSessionKey {
		t.Fatalf("stdin %v", in)
	}
	var cm []codeMapEntry
	if err := json.Unmarshal(codeMap, &cm); err != nil || len(cm) != 1 || *cm[0].Code != "inst:specialist" || codeMapMode != 0o640 {
		t.Fatalf("code map %s (%v) mode %o", codeMap, err, codeMapMode)
	}
	if strings.Contains(logsOf(t, te, j.ID), testDBPass) {
		t.Fatal("db password in log")
	}
	if got := stepNames(j); !slices.Equal(got, []string{"preflight:SUCCEEDED", "units:SUCCEEDED", "report:SUCCEEDED"}) {
		t.Fatalf("steps %v", got)
	}
	if j.Artifact == nil || j.Artifact.Name != "rdlultra-import-plan-"+j.ID+".zip" {
		t.Fatalf("artifact %+v", j.Artifact)
	}
	zr, err := zip.OpenReader(filepath.Join(te.home, "agent", "artifacts", j.ID, j.Artifact.Name))
	if err != nil {
		t.Fatal(err)
	}
	defer zr.Close()
	var names []string
	for _, f := range zr.File {
		names = append(names, f.Name)
	}
	if !slices.Equal(names, []string{"issues.csv", "report.md", "result.json"}) {
		t.Fatalf("zip entries %v", names)
	}
}

func TestImportPlanCodedErrors(t *testing.T) {
	te := newImportEnv(t)
	te.writeSnapshot(t)
	cases := []struct {
		name, result string
		exit         int
		code         string
	}{
		{"blocking", `{"ok":false,"command":"plan","blocking":["target_not_empty"],"error":{"code":"target_not_empty","detail":"the target has data"}}`, 2, "preflight_blocking"},
		{"tool code", `{"ok":false,"command":"plan","blocking":[],"error":{"code":"snapshot_key_mismatch","detail":"wrong key"}}`, 1, "snapshot_key_mismatch"},
		{"no result", "", 1, "import_failed"},
		{"bad result", `[1,2]`, 1, "import_failed"},
		{"ok without result", "", 0, "import_failed"},
	}
	for _, c := range cases {
		te.d.run = func(ctx context.Context, step string, spec docker.CreateSpec) ([]string, int) {
			toolResult(t, spec, c.result, nil)
			return []string{"@@phase preflight"}, c.exit
		}
		j := te.submitImport(t, "import.plan", planParams, `{"sessionKey":"`+testSessionKey+`"}`)
		if j.State != jobs.Failed || j.Error.Code != c.code {
			t.Fatalf("%s: %s %+v", c.name, j.State, j.Error)
		}
		if c.name == "tool code" && (j.Error.Detail != "wrong key" || !strings.Contains(string(j.Result), "snapshot_key_mismatch")) {
			t.Fatalf("%s: detail %q result %s", c.name, j.Error.Detail, j.Result)
		}
		if c.exit != 0 && j.Steps[0].Status != jobs.StepFailed {
			t.Fatalf("%s: phase %+v", c.name, j.Steps[0])
		}
	}
}

func migrateParams(maint bool, resumeOf string) string {
	p := strings.TrimSuffix(planParams, "}") + fmt.Sprintf(`,"maintenance":%v`, maint)
	if resumeOf != "" {
		p += `,"resumeOf":"` + resumeOf + `"`
	}
	return p + "}"
}

// migrateFake: backup + verify succeed; the migrate container records whether maintenance was on.
func migrateFake(t *testing.T, te *tenv, exit int, maintDuring *bool) {
	te.d.run = func(ctx context.Context, step string, spec docker.CreateSpec) ([]string, int) {
		switch step {
		case "backup":
			writeBackup(t, te.home, "20261205T090000Z", goodFiles)
			return []string{"backup done"}, 0
		case "verify":
			return []string{"215; 1259 16390 TABLE public flyway_schema_history rdlultra"}, 0
		case "migrate":
			*maintDuring = te.svc.Maintenance().Enabled
			if exit == 0 {
				toolResult(t, spec, `{"ok":true,"command":"migrate","runId":"r1","counts":{"people":{"person.created":7}},"error":null}`, map[string]string{"report.md": "ok"})
			} else {
				toolResult(t, spec, `{"ok":false,"command":"migrate","error":{"code":"records_failed","detail":"constraint violation"}}`, nil)
			}
			return []string{"@@phase preflight", "@@phase units", "@@phase people"}, exit
		}
		return nil, 1
	}
}

func TestImportMigrateBackupMaintenanceOrder(t *testing.T) {
	te := newImportEnv(t)
	te.writeSnapshot(t)
	var during bool
	migrateFake(t, te, 0, &during)
	j := te.submitImport(t, "import.migrate", migrateParams(true, ""), `{"sessionKey":"`+testSessionKey+`"}`)
	if j.State != jobs.Succeeded {
		t.Fatalf("%s %+v\n%s", j.State, j.Error, logsOf(t, te, j.ID))
	}
	if !during || te.svc.Maintenance().Enabled {
		t.Fatalf("maintenance during=%v after=%v", during, te.svc.Maintenance().Enabled)
	}
	b, mon, pf, moff := indexOfStep(j, "backup"), indexOfStep(j, "maintenance-on"), indexOfStep(j, "preflight"), indexOfStep(j, "maintenance-off")
	if b < 0 || !(b < mon && mon < pf && pf < moff) {
		t.Fatalf("step order %v", stepNames(j))
	}
	var res map[string]any
	json.Unmarshal(j.Result, &res)
	m, _ := res["maintenance"].(map[string]any)
	if res["backupId"] != "20261205T090000Z" || res["runId"] != "r1" || m["turnedOn"] != true || m["turnedOff"] != true {
		t.Fatalf("result %s", j.Result)
	}
	st := te.svc.loadMigrateState(te.sessDir())
	if st == nil || st.BackupID != "20261205T090000Z" || st.BackupJob != j.ID || st.MaintenanceJob != "" {
		t.Fatalf("state %+v", st)
	}
	if j.Artifact == nil || j.Artifact.Name != "rdlultra-import-migrate-"+j.ID+".zip" {
		t.Fatalf("artifact %+v", j.Artifact)
	}
	var in map[string]string
	json.Unmarshal(te.d.stdinOf("migrate"), &in)
	if in["targetPassword"] != testDBPass || in["snapshotKey"] != testSessionKey {
		t.Fatalf("stdin %v", in)
	}
	// four-eyes and destructive: no approval → refused
	if _, _, err := te.eng.Submit(jobs.SubmitRequest{Type: "import.migrate", Params: json.RawMessage(migrateParams(false, "")), Secrets: json.RawMessage(`{"sessionKey":"` + testSessionKey + `"}`), RequestedBy: "user:1", Reason: "import", Source: "panel"}); err == nil {
		t.Fatal("import.migrate without approval accepted")
	}
}

func TestImportMigrateToolFailureTurnsMaintenanceOff(t *testing.T) {
	te := newImportEnv(t)
	te.writeSnapshot(t)
	var during bool
	migrateFake(t, te, 1, &during)
	j := te.submitImport(t, "import.migrate", migrateParams(true, ""), `{"sessionKey":"`+testSessionKey+`"}`)
	if j.State != jobs.Failed || j.Error.Code != "records_failed" {
		t.Fatalf("%s %+v", j.State, j.Error)
	}
	if !during || te.svc.Maintenance().Enabled {
		t.Fatalf("maintenance during=%v after=%v", during, te.svc.Maintenance().Enabled)
	}
	if moff := indexOfStep(j, "maintenance-off"); moff < 0 || j.Steps[moff].Status != jobs.StepSucceeded || moff < indexOfStep(j, "people") {
		t.Fatalf("steps %v", stepNames(j))
	}
	var res map[string]any
	json.Unmarshal(j.Result, &res)
	m, _ := res["maintenance"].(map[string]any)
	if res["backupId"] != "20261205T090000Z" || m["turnedOff"] != true || res["command"] != "migrate" {
		t.Fatalf("result %s", j.Result)
	}
}

func TestImportMigrateKeepsOperatorMaintenance(t *testing.T) {
	te := newImportEnv(t)
	te.writeSnapshot(t)
	te.svc.setMaintenance("j-20261205T080000Z-00000000", "operator")
	var during bool
	migrateFake(t, te, 0, &during)
	j := te.submitImport(t, "import.migrate", migrateParams(true, ""), `{"sessionKey":"`+testSessionKey+`"}`)
	if j.State != jobs.Succeeded || !te.svc.Maintenance().Enabled {
		t.Fatalf("%s maintenance=%v", j.State, te.svc.Maintenance().Enabled)
	}
	var res map[string]any
	json.Unmarshal(j.Result, &res)
	if m := res["maintenance"].(map[string]any); m["turnedOn"] != false || m["turnedOff"] != false {
		t.Fatalf("result %s", j.Result)
	}
}

func TestImportMigrateResumeSkipsBackup(t *testing.T) {
	te := newImportEnv(t)
	te.writeSnapshot(t)
	writeBackup(t, te.home, "20261205T070000Z", goodFiles)
	// the interrupted job had switched maintenance on
	prev := "j-20261205T070000Z-0a0b0c0d"
	te.svc.setMaintenance(prev, "import.migrate")
	te.svc.saveMigrateState(te.sessDir(), &migrateState{BackupID: "20261205T070000Z", BackupJob: prev, MaintenanceJob: prev})
	var during bool
	migrateFake(t, te, 0, &during)
	j := te.submitImport(t, "import.migrate", migrateParams(true, prev), `{"sessionKey":"`+testSessionKey+`"}`)
	if j.State != jobs.Succeeded {
		t.Fatalf("%s %+v\n%s", j.State, j.Error, logsOf(t, te, j.ID))
	}
	if j.Steps[0].Name != "backup" || j.Steps[0].Status != jobs.StepSkipped {
		t.Fatalf("steps %v", stepNames(j))
	}
	for _, n := range te.d.createdNames {
		if n == "backup" {
			t.Fatal("a new backup was taken on resume")
		}
	}
	var res map[string]any
	json.Unmarshal(j.Result, &res)
	m := res["maintenance"].(map[string]any)
	if res["backupId"] != "20261205T070000Z" || m["turnedOff"] != true || te.svc.Maintenance().Enabled || !during {
		t.Fatalf("result %s maintenance=%v", j.Result, te.svc.Maintenance().Enabled)
	}

	// a recorded backup that no longer verifies is not trusted: a new one is taken
	os.WriteFile(filepath.Join(te.home, "backups", "base", "20261205T070000Z", "rdlultra.dump.age"), []byte("tampered"), 0o644)
	j2 := te.submitImport(t, "import.migrate", migrateParams(false, j.ID), `{"sessionKey":"`+testSessionKey+`"}`)
	if j2.State != jobs.Succeeded || j2.Steps[0].Name != "backup" || j2.Steps[0].Status != jobs.StepSucceeded {
		t.Fatalf("%s steps %v", j2.State, stepNames(j2))
	}
	json.Unmarshal(j2.Result, &res)
	if res["backupId"] != "20261205T090000Z" {
		t.Fatalf("result %s", j2.Result)
	}
	if mon := j2.Steps[indexOfStep(j2, "maintenance-on")]; mon.Status != jobs.StepSkipped {
		t.Fatalf("maintenance-on %+v", mon)
	}
}

func TestImportMigrateCancelTurnsMaintenanceOff(t *testing.T) {
	te := newImportEnv(t)
	te.writeSnapshot(t)
	started := make(chan struct{})
	var once sync.Once
	te.d.run = func(ctx context.Context, step string, spec docker.CreateSpec) ([]string, int) {
		switch step {
		case "backup":
			writeBackup(t, te.home, "20261205T090000Z", goodFiles)
			return nil, 0
		case "verify":
			return []string{"215; 1259 16390 TABLE public flyway_schema_history rdlultra"}, 0
		}
		once.Do(func() { close(started) })
		<-ctx.Done()
		return nil, 137
	}
	approver, mode := "user:2", "four-eyes"
	j, _, err := te.eng.Submit(jobs.SubmitRequest{Type: "import.migrate", Params: json.RawMessage(migrateParams(true, "")), Secrets: json.RawMessage(`{"sessionKey":"` + testSessionKey + `"}`),
		RequestedBy: "user:1", Reason: "rdl-sis import", Source: "panel", ApprovedBy: &approver, ApprovalMode: &mode})
	if err != nil {
		t.Fatal(err)
	}
	<-started
	if !te.svc.Maintenance().Enabled {
		t.Fatal("maintenance not on while migrating")
	}
	te.eng.Cancel(j.ID, "user:1", "stop")
	ctx, cancel := context.WithTimeout(context.Background(), 5*time.Second)
	defer cancel()
	te.eng.Wait(ctx, j.ID)
	cur, _ := te.eng.Store.Get(j.ID)
	if cur.State != jobs.Cancelled || te.svc.Maintenance().Enabled {
		t.Fatalf("%s maintenance=%v", cur.State, te.svc.Maintenance().Enabled)
	}
}

func TestImportSessionBusyAndCleanup(t *testing.T) {
	te := newImportEnv(t)
	te.writeSnapshot(t)
	os.WriteFile(filepath.Join(te.sessDir(), importDump), []byte("x"), 0o640)
	os.Symlink(filepath.Join(te.home, "secrets"), filepath.Join(te.sessDir(), "link"))
	started := make(chan struct{})
	release := make(chan struct{})
	te.d.run = func(ctx context.Context, step string, spec docker.CreateSpec) ([]string, int) {
		close(started)
		<-release
		toolResult(t, spec, `{"ok":true,"command":"plan"}`, nil)
		return nil, 0
	}
	j, _, err := te.eng.Submit(jobs.SubmitRequest{Type: "import.plan", Params: json.RawMessage(planParams), Secrets: json.RawMessage(`{"sessionKey":"` + testSessionKey + `"}`), RequestedBy: "user:1", Reason: "plan", Source: "panel"})
	if err != nil {
		t.Fatal(err)
	}
	<-started
	if c := te.submitImport(t, "import.cleanup", `{"session":"`+testSession+`"}`, ""); c.State != jobs.Failed || c.Error.Code != "session_busy" {
		t.Fatalf("cleanup while planning: %s %+v", c.State, c.Error)
	}
	if _, err := te.svc.UploadStart([]byte(`{"session":"` + testSession + `","size":10,"sha256":"` + strings.Repeat("a", 64) + `"}`)); !isProblem(err, http.StatusConflict, "session_busy") {
		t.Fatalf("upload while planning: %v", err)
	}
	close(release)
	ctx, cancel := context.WithTimeout(context.Background(), 5*time.Second)
	defer cancel()
	te.eng.Wait(ctx, j.ID)
	c := te.submitImport(t, "import.cleanup", `{"session":"`+testSession+`"}`, "")
	if c.State != jobs.Succeeded {
		t.Fatalf("%s %+v", c.State, c.Error)
	}
	if _, err := os.Lstat(te.sessDir()); !os.IsNotExist(err) {
		t.Fatal("session directory still there")
	}
	if _, err := os.Stat(filepath.Join(te.home, "secrets", "db_password")); err != nil {
		t.Fatal("cleanup followed a symlink")
	}
	if c := te.submitImport(t, "import.cleanup", `{"session":"`+testSession+`"}`, ""); c.State != jobs.Succeeded || !strings.Contains(string(c.Result), `"removed":false`) {
		t.Fatalf("second cleanup: %s %s", c.State, c.Result)
	}
}

func isProblem(err error, status int, code string) bool {
	p, ok := err.(*problem.Problem)
	return ok && p.Status == status && p.Code == code
}

func TestImportUploadChunksAndComplete(t *testing.T) {
	te := newImportEnv(t)
	data := []byte("PGDMP" + strings.Repeat("rdl-sis custom dump bytes ", 100))
	sum := sha256.Sum256(data)
	start := func(sha string, size int) (map[string]any, error) {
		return te.svc.UploadStart([]byte(fmt.Sprintf(`{"session":%q,"size":%d,"sha256":%q}`, testSession, size, sha)))
	}
	if _, err := start(hex.EncodeToString(sum[:]), 0); !isProblem(err, 400, "invalid_params") {
		t.Fatalf("size 0: %v", err)
	}
	if _, err := start("xyz", len(data)); !isProblem(err, 400, "invalid_params") {
		t.Fatalf("bad sha: %v", err)
	}
	if _, err := te.svc.UploadStart([]byte(`{"session":"` + testSession + `","size":1,"sha256":"` + strings.Repeat("a", 64) + `","x":1}`)); !isProblem(err, 400, "invalid_params") {
		t.Fatalf("unknown field: %v", err)
	}
	if _, err := te.svc.UploadChunk(testSession, 0, data[:10]); !isProblem(err, 404, "no_upload") {
		t.Fatalf("chunk before start: %v", err)
	}
	res, err := start(strings.ToUpper(hex.EncodeToString(sum[:])), len(data))
	if err != nil || res["received"] != 0 || res["chunkMax"] != UploadChunkMax || res["session"] != testSession {
		t.Fatalf("start %v %v", res, err)
	}
	n, err := te.svc.UploadChunk(testSession, 0, data[:1000])
	if err != nil || n != 1000 {
		t.Fatalf("chunk 1: %d %v", n, err)
	}
	// replayed / out-of-order chunk
	_, err = te.svc.UploadChunk(testSession, 0, data[:1000])
	if p, ok := err.(*problem.Problem); !ok || p.Status != 409 || p.Code != "offset_mismatch" || p.Extensions["received"] != int64(1000) {
		t.Fatalf("offset mismatch: %v", err)
	}
	if _, err := te.svc.UploadComplete(testSession, []byte(`{}`)); !isProblem(err, 409, "upload_incomplete") {
		t.Fatalf("early complete: %v", err)
	}
	if _, err := te.svc.UploadChunk(testSession, 1000, append(append([]byte{}, data[1000:]...), 'x')); !isProblem(err, 422, "size_exceeded") {
		t.Fatalf("beyond size: %v", err)
	}
	if _, err := te.svc.UploadChunk(testSession, 1000, make([]byte, UploadChunkMax+1)); !isProblem(err, 400, "invalid_params") {
		t.Fatalf("oversized chunk: %v", err)
	}
	// bytes of a write whose state was never saved are dropped
	f, _ := os.OpenFile(filepath.Join(te.sessDir(), uploadPartFile), os.O_APPEND|os.O_WRONLY, 0)
	f.Write([]byte("garbage"))
	f.Close()
	if n, err = te.svc.UploadChunk(testSession, 1000, data[1000:]); err != nil || n != int64(len(data)) {
		t.Fatalf("chunk 2: %d %v", n, err)
	}
	if _, err := te.svc.UploadComplete(testSession, []byte(`{"x":1}`)); !isProblem(err, 400, "invalid_params") {
		t.Fatalf("complete with fields: %v", err)
	}
	res, err = te.svc.UploadComplete(testSession, []byte(`{}`))
	if err != nil || res["format"] != "custom" || res["size"] != int64(len(data)) || res["sha256"] != hex.EncodeToString(sum[:]) {
		t.Fatalf("complete %v %v", res, err)
	}
	dump := filepath.Join(te.sessDir(), importDump)
	if st, err := os.Stat(dump); err != nil || st.Mode().Perm() != 0o640 || st.Size() != int64(len(data)) {
		t.Fatalf("dump %v %v", st, err)
	}
	if b, _ := os.ReadFile(dump); string(b) != string(data) {
		t.Fatal("dump content differs")
	}
	if _, err := os.Stat(filepath.Join(te.sessDir(), uploadStateFile)); !os.IsNotExist(err) {
		t.Fatal("upload state left")
	}

	// plain SQL, wrong checksum
	plain := []byte("-- PostgreSQL database dump\nSET client_encoding = 'UTF8';\n")
	if _, err := start(strings.Repeat("0", 64), len(plain)); err != nil {
		t.Fatal(err)
	}
	te.svc.UploadChunk(testSession, 0, plain)
	if _, err := te.svc.UploadComplete(testSession, nil); !isProblem(err, 422, "checksum_mismatch") {
		t.Fatalf("checksum: %v", err)
	}
	if _, err := os.Stat(filepath.Join(te.sessDir(), uploadPartFile)); !os.IsNotExist(err) {
		t.Fatal("mismatching upload kept")
	}
	ps := sha256.Sum256(plain)
	start(hex.EncodeToString(ps[:]), len(plain))
	te.svc.UploadChunk(testSession, 0, plain)
	if res, err := te.svc.UploadComplete(testSession, nil); err != nil || res["format"] != "plain" {
		t.Fatalf("plain: %v %v", res, err)
	}

	// checksum only known at the end (the API streams the browser upload through)
	if _, err := start("", len(plain)); err != nil {
		t.Fatal(err)
	}
	te.svc.UploadChunk(testSession, 0, plain)
	if _, err := te.svc.UploadComplete(testSession, []byte(`{}`)); !isProblem(err, 400, "invalid_params") {
		t.Fatalf("no checksum at all: %v", err)
	}
	if _, err := te.svc.UploadComplete(testSession, []byte(`{"sha256":"`+strings.Repeat("1", 64)+`"}`)); !isProblem(err, 422, "checksum_mismatch") {
		t.Fatalf("late checksum mismatch: %v", err)
	}
	start("", len(plain))
	te.svc.UploadChunk(testSession, 0, plain)
	if res, err := te.svc.UploadComplete(testSession, []byte(`{"sha256":"`+hex.EncodeToString(ps[:])+`"}`)); err != nil || res["sha256"] != hex.EncodeToString(ps[:]) {
		t.Fatalf("late checksum: %v %v", res, err)
	}

	// delete is idempotent and removes the dump
	if err := te.svc.UploadDelete(testSession); err != nil {
		t.Fatal(err)
	}
	if _, err := os.Stat(dump); !os.IsNotExist(err) {
		t.Fatal("dump not deleted")
	}
	if err := te.svc.UploadDelete(testSession); err != nil {
		t.Fatal(err)
	}
	if err := te.svc.UploadDelete("not-a-uuid"); !isProblem(err, 400, "invalid_params") {
		t.Fatalf("bad session: %v", err)
	}
}

func TestImportUploadRefusesSymlinkedSession(t *testing.T) {
	te := newImportEnv(t)
	os.MkdirAll(filepath.Join(te.home, "import"), 0o750)
	target := t.TempDir()
	os.Symlink(target, te.sessDir())
	if _, err := te.svc.UploadStart([]byte(`{"session":"` + testSession + `","size":10,"sha256":"` + strings.Repeat("a", 64) + `"}`)); err == nil {
		t.Fatal("upload into a symlinked session directory accepted")
	}
	if entries, _ := os.ReadDir(target); len(entries) != 0 {
		t.Fatalf("wrote through the symlink: %v", entries)
	}
}

func TestImportCatalogue(t *testing.T) {
	te := newImportEnv(t)
	want := map[string]bool{"import.source": false, "import.plan": false, "import.migrate": false, "import.cleanup": false, "import.upload": false}
	for _, op := range te.eng.Catalog() {
		if _, ok := want[op.Type]; !ok {
			continue
		}
		want[op.Type] = true
		if op.Phase != "O9" || !op.Implemented {
			t.Errorf("%s: %+v", op.Type, op)
		}
		switch op.Type {
		case "import.migrate":
			if !op.FourEyes || !op.Destructive || !op.AcceptsSecrets || op.Kind != "job" {
				t.Errorf("import.migrate classification %+v", op)
			}
		case "import.upload":
			if op.Kind != "query" {
				t.Errorf("import.upload kind %s", op.Kind)
			}
		default:
			if op.FourEyes || op.Destructive || op.Kind != "job" {
				t.Errorf("%s classification %+v", op.Type, op)
			}
		}
	}
	for k, seen := range want {
		if !seen {
			t.Errorf("%s missing from the catalogue", k)
		}
	}
}
