package ops

// O9: rdl-sis import. The migration tool (image ULTRA_MIGRATE_IMAGE) runs in one-off job containers, never
// dual-homed: the source container (import.source) reaches the old rdl-sis database over the egress network (or
// no network at all for an uploaded dump) and writes an encrypted snapshot; the target containers (import.plan,
// import.migrate) read that snapshot on the stack network and write Ultra. Each session has a host directory
// /opt/rdlultra/import/<session>/ (0770 root:root, containers run as uid 70 gid 0), mounted at /work and nothing
// else. Secrets reach the tool only on stdin; the tool reports progress with "@@phase <name>" lines (recorded as
// job steps) and its outcome in /work/runs/<job>/result.json (passed through as the job result).

import (
	"archive/zip"
	"bytes"
	"context"
	"encoding/base64"
	"encoding/json"
	"encoding/pem"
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

const (
	importUser        = "70:0"
	importToolBin     = "/opt/migrate/bin/migrate-rdlsis"
	importTargetURL   = "jdbc:postgresql://postgres:5432/rdlultra"
	importTargetUser  = "rdlultra"
	importResultMax   = 8 << 20
	importSourceMem   = 2 << 30
	importTargetMem   = 3 << 30
	importCodeMapMax  = 5000
	importArtifactMax = 512 << 20
	migrateStateFile  = "migrate-state.json"
	importSnapshot    = "snapshot.bin"
	importDump        = "source.dump"
)

var (
	sessionRe     = regexp.MustCompile(`^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$`)
	importDBRe    = regexp.MustCompile(`^[A-Za-z0-9_.$-]{1,63}$`)
	codeDomainRe  = regexp.MustCompile(`^[a-z][a-z0-9_]{1,63}$`)
	refCodeRe     = regexp.MustCompile(`^[a-z]+:[a-z0-9_.-]{1,120}$`)
	jobIDRe       = regexp.MustCompile(`^j-[0-9]{8}T[0-9]{6}Z-[0-9a-f]{8}$`)
	toolErrCodeRe = regexp.MustCompile(`^[a-z][a-z0-9_]{1,63}$`)
)

// ValidSession reports whether s is an import session id (lower-case UUID).
func ValidSession(s string) bool { return sessionRe.MatchString(s) }

// ---- parameters

type importSourceSpec struct {
	Kind     string `json:"kind"`
	Host     string `json:"host,omitempty"`
	Port     int    `json:"port,omitempty"`
	Database string `json:"database,omitempty"`
	Username string `json:"username,omitempty"`
	TLS      string `json:"tls,omitempty"`
	CaPem    string `json:"caPem,omitempty"`
}

type importSourceParams struct {
	Session string           `json:"session"`
	Mode    string           `json:"mode"`
	Source  importSourceSpec `json:"source"`
	Smtp    bool             `json:"smtp"`
}

type importOptions struct {
	Locale        string `json:"locale"`
	Passwords     string `json:"passwords"`
	MigrationDate string `json:"migrationDate,omitempty"`
}

type codeMapEntry struct {
	Domain string  `json:"domain"`
	Value  string  `json:"value"`
	Code   *string `json:"code"`
	Skip   bool    `json:"skip"`
}

type importRunParams struct {
	Session string         `json:"session"`
	Options importOptions  `json:"options"`
	CodeMap []codeMapEntry `json:"codeMap"`
}

type importMigrateParams struct {
	importRunParams
	Maintenance bool   `json:"maintenance"`
	ResumeOf    string `json:"resumeOf,omitempty"`
}

type importCleanupParams struct {
	Session string `json:"session"`
}

type importSecrets struct {
	SessionKey string `json:"sessionKey,omitempty"`
	Password   string `json:"password,omitempty"`
}

func validateImportSource(raw json.RawMessage) (json.RawMessage, error) {
	var p importSourceParams
	if err := decodeParams(raw, &p); err != nil {
		return nil, err
	}
	if !ValidSession(p.Session) {
		return nil, errors.New("session must be a lower-case UUID")
	}
	if p.Mode != "test" && p.Mode != "snapshot" {
		return nil, errors.New("mode must be test or snapshot")
	}
	src := &p.Source
	switch src.Kind {
	case "connection":
		if !hostRe.MatchString(src.Host) {
			return nil, errors.New("source.host: not a valid host name or IPv4 address")
		}
		if src.Port < 1 || src.Port > 65535 {
			return nil, errors.New("source.port must be 1-65535")
		}
		if !importDBRe.MatchString(src.Database) {
			return nil, errors.New("source.database: 1-63 characters [A-Za-z0-9_.$-]")
		}
		if !importDBRe.MatchString(src.Username) {
			return nil, errors.New("source.username: 1-63 characters [A-Za-z0-9_.$-]")
		}
		switch src.TLS {
		case "disable", "prefer", "require", "verify-full":
		default:
			return nil, errors.New("source.tls must be disable, prefer, require or verify-full")
		}
		if src.CaPem != "" {
			if err := validateCaPem(src.CaPem); err != nil {
				return nil, err
			}
		}
	case "upload":
		if src.Host != "" || src.Port != 0 || src.Database != "" || src.Username != "" || src.TLS != "" || src.CaPem != "" {
			return nil, errors.New("an upload source takes no connection fields")
		}
		if p.Mode == "test" {
			return nil, errors.New("mode test needs a connection source (an uploaded dump is checked by mode snapshot)")
		}
	default:
		return nil, errors.New("source.kind must be connection or upload")
	}
	return json.Marshal(p)
}

func validateCaPem(s string) error {
	if len(s) > 16<<10 {
		return errors.New("source.caPem larger than 16 KiB")
	}
	rest := []byte(s)
	n := 0
	for {
		var b *pem.Block
		b, rest = pem.Decode(rest)
		if b == nil {
			break
		}
		if b.Type != "CERTIFICATE" {
			return fmt.Errorf("source.caPem: unexpected PEM block %q (only CERTIFICATE)", b.Type)
		}
		n++
	}
	if n == 0 || strings.TrimSpace(string(rest)) != "" {
		return errors.New("source.caPem must be one or more PEM CERTIFICATE blocks")
	}
	return nil
}

func validateRunParams(p *importRunParams) error {
	if !ValidSession(p.Session) {
		return errors.New("session must be a lower-case UUID")
	}
	switch p.Options.Locale {
	case "tr", "en", "az":
	default:
		return errors.New("options.locale must be tr, en or az")
	}
	if p.Options.Passwords != "keep" && p.Options.Passwords != "invite" {
		return errors.New("options.passwords must be keep or invite")
	}
	if d := p.Options.MigrationDate; d != "" {
		if _, err := time.Parse("2006-01-02", d); err != nil || len(d) != 10 {
			return errors.New("options.migrationDate must be YYYY-MM-DD")
		}
	}
	if len(p.CodeMap) > importCodeMapMax {
		return fmt.Errorf("codeMap has more than %d entries", importCodeMapMax)
	}
	seen := map[string]bool{}
	for i, e := range p.CodeMap {
		if !codeDomainRe.MatchString(e.Domain) {
			return fmt.Errorf("codeMap[%d].domain: 2-64 characters [a-z0-9_], starting with a letter", i)
		}
		if len([]rune(e.Value)) > 500 || strings.ContainsRune(e.Value, 0) {
			return fmt.Errorf("codeMap[%d].value longer than 500 characters", i)
		}
		if e.Code != nil && !refCodeRe.MatchString(*e.Code) {
			return fmt.Errorf("codeMap[%d].code must look like <list>:<code> or be null", i)
		}
		k := e.Domain + "\x00" + e.Value
		if seen[k] {
			return fmt.Errorf("codeMap[%d]: duplicate decision for %s %q", i, e.Domain, e.Value)
		}
		seen[k] = true
	}
	if p.CodeMap == nil {
		p.CodeMap = []codeMapEntry{}
	}
	return nil
}

func validateImportPlan(raw json.RawMessage) (json.RawMessage, error) {
	var p importRunParams
	if err := decodeParams(raw, &p); err != nil {
		return nil, err
	}
	if err := validateRunParams(&p); err != nil {
		return nil, err
	}
	return json.Marshal(p)
}

func validateImportMigrate(raw json.RawMessage) (json.RawMessage, error) {
	var p importMigrateParams
	if err := decodeParams(raw, &p); err != nil {
		return nil, err
	}
	if err := validateRunParams(&p.importRunParams); err != nil {
		return nil, err
	}
	if p.ResumeOf != "" && !jobIDRe.MatchString(p.ResumeOf) {
		return nil, errors.New("resumeOf must be an agent job id")
	}
	return json.Marshal(p)
}

func validateImportCleanup(raw json.RawMessage) (json.RawMessage, error) {
	var p importCleanupParams
	if err := decodeParams(raw, &p); err != nil {
		return nil, err
	}
	if !ValidSession(p.Session) {
		return nil, errors.New("session must be a lower-case UUID")
	}
	return json.Marshal(p)
}

func decodeImportSecrets(raw json.RawMessage, allowPassword bool) (*importSecrets, error) {
	var sec importSecrets
	if err := decodeParams(raw, &sec); err != nil {
		return nil, fmt.Errorf("secrets: %w", err)
	}
	if sec.SessionKey != "" {
		k, err := base64.StdEncoding.DecodeString(sec.SessionKey)
		if err != nil || len(k) != 32 {
			return nil, errors.New("secrets.sessionKey must be base64 of exactly 32 bytes")
		}
	}
	if sec.Password != "" && !allowPassword {
		return nil, errors.New("secrets: unknown field \"password\"")
	}
	if len(sec.Password) > 1024 {
		return nil, errors.New("secrets.password longer than 1024 bytes")
	}
	return &sec, nil
}

func validateImportSourceSecrets(raw json.RawMessage) error {
	_, err := decodeImportSecrets(raw, true)
	return err
}

func validateImportRunSecrets(raw json.RawMessage) error {
	_, err := decodeImportSecrets(raw, false)
	return err
}

func secretsMissing(why string) error {
	return &jobs.CodedError{Code: "secrets_missing", Err: errors.New(why + " (the agent never stores secrets; submit the job again)")}
}

// ---- session directories

func (s *Service) importSessionDir(session string) string {
	return filepath.Join(s.Cfg.ImportDir(), session)
}

// ensureRealDir creates dir (mode perm, set explicitly: no umask) and refuses an existing symlink or non-directory.
func ensureRealDir(dir string, perm os.FileMode) error {
	fi, err := os.Lstat(dir)
	if errors.Is(err, os.ErrNotExist) {
		if err := os.Mkdir(dir, perm); err != nil && !errors.Is(err, os.ErrExist) {
			return err
		}
		fi, err = os.Lstat(dir)
	}
	if err != nil {
		return err
	}
	if fi.Mode()&os.ModeSymlink != 0 || !fi.IsDir() {
		return fmt.Errorf("%s is not a directory", dir)
	}
	return os.Chmod(dir, perm)
}

// realDir reports whether every given path is a directory that is not a symlink.
func realDirs(paths ...string) error {
	for _, p := range paths {
		fi, err := os.Lstat(p)
		if err != nil {
			return err
		}
		if fi.Mode()&os.ModeSymlink != 0 || !fi.IsDir() {
			return fmt.Errorf("%s is not a directory", p)
		}
	}
	return nil
}

// regularFile reports whether p is a regular file (not a symlink).
func regularFile(p string) (fs.FileInfo, error) {
	fi, err := os.Lstat(p)
	if err != nil {
		return nil, err
	}
	if !fi.Mode().IsRegular() {
		return nil, fmt.Errorf("%s is not a regular file", p)
	}
	return fi, nil
}

// readRegular reads a regular file written by a job container (never through a symlink), at most max bytes.
func readRegular(p string, max int64) ([]byte, error) {
	fi, err := regularFile(p)
	if err != nil {
		return nil, err
	}
	f, err := os.Open(p)
	if err != nil {
		return nil, err
	}
	defer f.Close()
	if st, err := f.Stat(); err != nil || !os.SameFile(fi, st) {
		return nil, fmt.Errorf("%s changed while opening", p)
	}
	b, err := io.ReadAll(io.LimitReader(f, max+1))
	if err != nil {
		return nil, err
	}
	if int64(len(b)) > max {
		return nil, fmt.Errorf("%s larger than %d bytes", p, max)
	}
	return b, nil
}

// prepareSession makes sure the session directory (and runs/) exists: parent 0750, session dirs 0770.
func (s *Service) prepareSession(session string, create bool) (string, error) {
	if err := os.MkdirAll(s.Cfg.Home, 0o755); err != nil {
		return "", err
	}
	if err := ensureRealDir(s.Cfg.ImportDir(), 0o750); err != nil {
		return "", err
	}
	dir := s.importSessionDir(session)
	if !create {
		if err := realDirs(dir); err != nil {
			return "", &jobs.CodedError{Code: "no_session", Err: fmt.Errorf("import session %s has no directory on the server", session)}
		}
	}
	if err := ensureRealDir(dir, 0o770); err != nil {
		return "", err
	}
	if err := ensureRealDir(filepath.Join(dir, "runs"), 0o770); err != nil {
		return "", err
	}
	return dir, nil
}

// sessionBusy reports another running import job of the same session.
func (s *Service) sessionBusy(session, self string) string {
	if s.Engine == nil {
		return ""
	}
	for _, id := range s.Engine.RunningIDs() {
		if id == self {
			continue
		}
		j, ok := s.Engine.Store.Get(id)
		if !ok || !strings.HasPrefix(j.Type, "import.") {
			continue
		}
		var p struct {
			Session string `json:"session"`
		}
		if json.Unmarshal(j.Params, &p) == nil && p.Session == session {
			return id
		}
	}
	return ""
}

func (s *Service) checkSessionFree(session, self string) error {
	if other := s.sessionBusy(session, self); other != "" {
		return &jobs.CodedError{Code: "session_busy", Err: fmt.Errorf("import job %s of this session is still running", other)}
	}
	return nil
}

// ---- tool runs

// importRun is one tool invocation.
type importRun struct {
	step    string // container step name (source | plan | migrate)
	network string
	memory  int64
	args    []string
	secrets map[string]string
}

// runImportTool runs the tool in the session directory, turning "@@phase" lines into steps; it returns the exit
// code and the parsed result.json (nil when missing or unreadable).
func (s *Service) runImportTool(ctx context.Context, jc *jobs.JobContext, sessDir string, r importRun) (int, map[string]any, error) {
	stdin, _ := json.Marshal(r.secrets)
	defer clear(stdin)
	spec := docker.CreateSpec{
		Image:       s.MigrateImage(),
		Entrypoint:  []string{importToolBin},
		Cmd:         r.args,
		Env:         []string{"HOME=/tmp"},
		User:        importUser,
		Mounts:      []docker.Mount{{Type: "bind", Source: filepath.ToSlash(sessDir), Target: "/work"}},
		NetworkMode: r.network,
		MemoryBytes: r.memory,
	}
	ph := jc.Phases()
	onLine := func(stream, line string) {
		line = strings.TrimRight(line, "\r")
		if stream != "stderr" {
			if name, ok := strings.CutPrefix(line, "@@phase "); ok && ph.Next(strings.TrimSpace(name)) {
				return
			}
			ph.Logf("info", "%s", line)
			return
		}
		ph.Logf("warn", "%s", line)
	}
	code, err := s.runOneOffLines(ctx, jc, r.step, spec, stdin, onLine)
	switch {
	case err != nil:
		ph.Close(err)
		return code, nil, err
	case code != 0:
		ph.Close(fmt.Errorf("migration tool exited with code %d", code))
	default:
		ph.Close(nil)
	}
	res, rerr := readToolResult(sessDir, jc.ID())
	if rerr != nil && !errors.Is(rerr, os.ErrNotExist) {
		jc.Logf("warn", "result.json unusable: %v", rerr)
	}
	return code, res, nil
}

func readToolResult(sessDir, jobID string) (map[string]any, error) {
	runs := filepath.Join(sessDir, "runs")
	runDir := filepath.Join(runs, jobID)
	if err := realDirs(sessDir, runs, runDir); err != nil {
		return nil, err
	}
	b, err := readRegular(filepath.Join(runDir, "result.json"), importResultMax)
	if err != nil {
		return nil, err
	}
	var m map[string]any
	if err := json.Unmarshal(b, &m); err != nil || m == nil {
		return nil, errors.New("result.json is not a JSON object")
	}
	return m, nil
}

// toolError maps a failed tool run to the job error code.
func toolError(code int, res map[string]any) error {
	detail := fmt.Sprintf("migration tool exited with code %d", code)
	ec := ""
	if e, ok := res["error"].(map[string]any); ok {
		if c, ok := e["code"].(string); ok && toolErrCodeRe.MatchString(strings.ToLower(c)) {
			ec = strings.ToLower(c)
		}
		if d, ok := e["detail"].(string); ok && strings.TrimSpace(d) != "" {
			if r := []rune(d); len(r) > 1000 {
				d = string(r[:1000]) + "…"
			}
			detail = d
		}
	}
	if b, ok := res["blocking"].([]any); ok && code == 2 && len(b) > 0 {
		ec = "preflight_blocking"
	}
	if ec == "" {
		ec = "import_failed"
	}
	if res == nil {
		detail += " and wrote no usable result.json"
	}
	return &jobs.CodedError{Code: ec, Err: errors.New(detail)}
}

// jobResult hands a result map to the engine (nil map → no result).
func jobResult(res map[string]any, err error) (any, error) {
	if res == nil {
		return nil, err
	}
	return res, err
}

// finishTool turns exit code + result into the job outcome.
func finishTool(code int, res map[string]any) (map[string]any, error) {
	if code != 0 {
		return res, toolError(code, res)
	}
	if res == nil {
		return nil, &jobs.CodedError{Code: "import_failed", Err: errors.New("migration tool succeeded but wrote no usable result.json")}
	}
	return res, nil
}

func (s *Service) newRunDir(sessDir, jobID string) (string, error) {
	d := filepath.Join(sessDir, "runs", jobID)
	_ = os.RemoveAll(d) // a stale directory of the same job id (cannot normally exist)
	if err := ensureRealDir(d, 0o770); err != nil {
		return "", err
	}
	return d, nil
}

// ---- import.source

func (s *Service) runImportSource(ctx context.Context, jc *jobs.JobContext) (any, error) {
	var p importSourceParams
	_ = jc.Params(&p)
	var sec importSecrets
	if err := jc.Secrets(&sec); err != nil {
		return nil, secretsMissing("the session key / source password are not available")
	}
	conn := p.Source.Kind == "connection"
	if conn && sec.Password == "" {
		return nil, secretsMissing("a connection source needs the source password")
	}
	if p.Mode == "snapshot" && sec.SessionKey == "" {
		return nil, secretsMissing("a snapshot needs the session key")
	}
	if s.MigrateImage() == "" {
		return nil, &jobs.CodedError{Code: "not_configured", Err: errors.New("ULTRA_MIGRATE_IMAGE is not set")}
	}
	if err := s.checkSessionFree(p.Session, jc.ID()); err != nil {
		return nil, err
	}
	sessDir, err := s.prepareSession(p.Session, true)
	if err != nil {
		return nil, err
	}
	if !conn {
		if _, err := regularFile(filepath.Join(sessDir, importDump)); err != nil {
			return nil, &jobs.CodedError{Code: "no_upload", Err: errors.New("no completed dump upload in this session")}
		}
	}
	if _, err := s.newRunDir(sessDir, jc.ID()); err != nil {
		return nil, err
	}
	out := "/work/runs/" + jc.ID()
	r := importRun{step: "source", network: "none", memory: importSourceMem, secrets: map[string]string{}}
	if sec.SessionKey != "" {
		r.secrets["snapshotKey"] = sec.SessionKey
	}
	cmd := "snapshot"
	if p.Mode == "test" {
		cmd = "check-source"
	}
	r.args = []string{cmd, "--secrets-stdin"}
	if conn {
		src := p.Source
		url := fmt.Sprintf("jdbc:postgresql://%s:%d/%s?sslmode=%s", src.Host, src.Port, src.Database, src.TLS)
		if src.CaPem != "" {
			url += "&sslrootcert=/tmp/source-ca.pem"
			r.secrets["sourceCaPem"] = src.CaPem
		}
		r.secrets["sourcePassword"] = sec.Password
		r.network = s.Cfg.EgressNetwork
		r.args = append(r.args, "--source-url", url, "--source-user", src.Username)
	} else {
		r.args = append(r.args, "--from-dump", "/work/"+importDump)
	}
	if p.Mode == "snapshot" {
		r.args = append(r.args, "--snapshot", "/work/"+importSnapshot)
	}
	r.args = append(r.args, "--out", out)
	if p.Smtp {
		r.args = append(r.args, "--smtp")
	}
	jc.Logf("info", "%s of session %s (%s source, network %s)", cmd, p.Session, p.Source.Kind, r.network)
	code, res, err := s.runImportTool(ctx, jc, sessDir, r)
	if err != nil {
		return nil, err
	}
	return jobResult(finishTool(code, res))
}

// ---- import.plan / import.migrate

// targetPrep checks what a plan or migrate needs and returns the session directory and the secrets for stdin.
func (s *Service) targetPrep(jc *jobs.JobContext, p *importRunParams) (string, map[string]string, error) {
	var sec importSecrets
	if err := jc.Secrets(&sec); err != nil || sec.SessionKey == "" {
		return "", nil, secretsMissing("the session key is not available")
	}
	if s.MigrateImage() == "" {
		return "", nil, &jobs.CodedError{Code: "not_configured", Err: errors.New("ULTRA_MIGRATE_IMAGE is not set")}
	}
	if err := s.checkSessionFree(p.Session, jc.ID()); err != nil {
		return "", nil, err
	}
	sessDir, err := s.prepareSession(p.Session, false)
	if err != nil {
		return "", nil, err
	}
	if _, err := regularFile(filepath.Join(sessDir, importSnapshot)); err != nil {
		return "", nil, &jobs.CodedError{Code: "no_snapshot", Err: errors.New("this session has no source snapshot yet")}
	}
	pw, err := readTrim(s.secretPath(fileDBPassword))
	if err != nil || pw == "" {
		return "", nil, &jobs.CodedError{Code: "not_configured", Err: errors.New("the database password (secrets/db_password) is not readable")}
	}
	jc.Redact(pw)
	return sessDir, map[string]string{"snapshotKey": sec.SessionKey, "targetPassword": pw}, nil
}

// runTarget writes the code map, runs plan or migrate and packages the run directory as the job artifact.
func (s *Service) runTarget(ctx context.Context, jc *jobs.JobContext, cmd, sessDir string, p *importRunParams, secrets map[string]string) (map[string]any, error) {
	runDir, err := s.newRunDir(sessDir, jc.ID())
	if err != nil {
		return nil, err
	}
	cm, _ := json.MarshalIndent(p.CodeMap, "", "  ")
	if err := fsutil.WriteFileAtomic(filepath.Join(runDir, "code-map.json"), cm, 0o640); err != nil {
		return nil, err
	}
	date := p.Options.MigrationDate
	if date == "" {
		date = s.Now().UTC().Format("2006-01-02")
	}
	out := "/work/runs/" + jc.ID()
	r := importRun{step: cmd, network: s.Cfg.StackNetwork, memory: importTargetMem, secrets: secrets, args: []string{
		cmd, "--secrets-stdin", "--snapshot", "/work/" + importSnapshot, "--target-url", importTargetURL,
		"--target-user", importTargetUser, "--out", out, "--code-map", out + "/code-map.json",
		"--locale", p.Options.Locale, "--passwords", p.Options.Passwords, "--migration-date", date,
	}}
	jc.Logf("info", "%s of session %s (%d code map decisions)", cmd, p.Session, len(p.CodeMap))
	code, res, err := s.runImportTool(ctx, jc, sessDir, r)
	if err != nil {
		return nil, err
	}
	if aerr := s.importArtifact(jc, cmd, sessDir); aerr != nil {
		jc.Logf("warn", "report package not created: %v", aerr)
	}
	return finishTool(code, res)
}

func (s *Service) runImportPlan(ctx context.Context, jc *jobs.JobContext) (any, error) {
	var p importRunParams
	_ = jc.Params(&p)
	sessDir, secrets, err := s.targetPrep(jc, &p)
	if err != nil {
		return nil, err
	}
	defer clearMap(secrets)
	return jobResult(s.runTarget(ctx, jc, "plan", sessDir, &p, secrets))
}

func clearMap(m map[string]string) {
	for k := range m {
		delete(m, k)
	}
}

// migrateState is persisted in the session directory so a continuation (resumeOf) after an agent restart reuses the
// pre-migration backup and knows that maintenance mode was switched on by the import.
type migrateState struct {
	BackupID       string    `json:"backupId"`
	BackupJob      string    `json:"backupJob"`
	MaintenanceJob string    `json:"maintenanceJob,omitempty"`
	UpdatedAt      time.Time `json:"updatedAt"`
}

func (s *Service) loadMigrateState(sessDir string) *migrateState {
	b, err := readRegular(filepath.Join(sessDir, migrateStateFile), 64<<10)
	if err != nil {
		return nil
	}
	var st migrateState
	if json.Unmarshal(b, &st) != nil || !ValidBackupID(st.BackupID) || !jobIDRe.MatchString(st.BackupJob) {
		return nil
	}
	if st.MaintenanceJob != "" && !jobIDRe.MatchString(st.MaintenanceJob) {
		st.MaintenanceJob = ""
	}
	return &st
}

func (s *Service) saveMigrateState(sessDir string, st *migrateState) error {
	st.UpdatedAt = s.Now().UTC().Truncate(time.Second)
	b, _ := json.MarshalIndent(st, "", "  ")
	return fsutil.WriteFileAtomic(filepath.Join(sessDir, migrateStateFile), b, 0o640)
}

// backupValid re-verifies a recorded backup (manifest + HMAC) before it is trusted as the rollback point.
func (s *Service) backupValid(id string) bool {
	if !ValidBackupID(id) {
		return false
	}
	dir := filepath.Join(s.Cfg.BackupsDir(), "base", id)
	if realDirs(dir) != nil {
		return false
	}
	return VerifyManifest(dir, s.readHMACKey()).Status == "valid"
}

func (s *Service) runImportMigrate(ctx context.Context, jc *jobs.JobContext) (any, error) {
	var p importMigrateParams
	_ = jc.Params(&p)
	sessDir, secrets, err := s.targetPrep(jc, &p.importRunParams)
	if err != nil {
		return nil, err
	}
	defer clearMap(secrets)

	// 1. pre-migration backup (reused by a continuation when it still verifies)
	var st *migrateState
	if p.ResumeOf != "" {
		st = s.loadMigrateState(sessDir)
	}
	if st != nil && s.backupValid(st.BackupID) {
		jc.Skip("backup", fmt.Sprintf("continuation of %s: reusing the verified pre-migration backup %s (job %s)", p.ResumeOf, st.BackupID, st.BackupJob))
	} else {
		if p.ResumeOf != "" {
			jc.Logf("warn", "continuation of %s: no verified pre-migration backup recorded; taking a new one", p.ResumeOf)
		}
		if s.BackupImage() == "" {
			return nil, &jobs.CodedError{Code: "not_configured", Err: errors.New("ULTRA_BACKUP_IMAGE is not set (the pre-migration backup is mandatory)")}
		}
		prev := st
		id, _, err := s.takeBackup(ctx, jc)
		if err != nil {
			if errors.Is(err, jobs.ErrCancelled) {
				return nil, err
			}
			return nil, &jobs.CodedError{Code: "backup_failed", Err: fmt.Errorf("pre-migration backup: %w", err)}
		}
		st = &migrateState{BackupID: id, BackupJob: jc.ID()}
		if prev != nil {
			st.MaintenanceJob = prev.MaintenanceJob
		}
		if err := s.saveMigrateState(sessDir, st); err != nil {
			return nil, fmt.Errorf("record the pre-migration backup: %w", err)
		}
	}
	maint := map[string]bool{"turnedOn": false, "turnedOff": false}
	result := func(res map[string]any) map[string]any {
		out := map[string]any{}
		for k, v := range res {
			out[k] = v
		}
		out["backupId"] = st.BackupID
		out["maintenance"] = maint
		return out
	}

	// 2. maintenance mode (only switched off at the end when this import switched it on)
	owned := false
	if p.Maintenance {
		err := jc.Critical("maintenance-on", func(context.Context) error {
			cur := s.Maintenance()
			switch {
			case cur.Enabled && st.MaintenanceJob != "" && strings.HasPrefix(cur.By, "job:"+st.MaintenanceJob+" "):
				owned = true
				jc.Logf("info", "maintenance mode still on from the interrupted import job %s", st.MaintenanceJob)
			case cur.Enabled:
				jc.Logf("info", "maintenance mode was already on (not switched by this import): it stays on afterwards")
			default:
				if err := s.setMaintenance(jc.ID(), "import.migrate"); err != nil {
					return err
				}
				owned = true
			}
			return nil
		})
		if err != nil {
			return result(nil), err
		}
		if owned {
			maint["turnedOn"] = true
			st.MaintenanceJob = jc.ID()
			if cur := s.Maintenance(); !strings.HasPrefix(cur.By, "job:"+jc.ID()+" ") {
				_ = s.setMaintenance(jc.ID(), "import.migrate") // re-owned by this continuation
			}
			if err := s.saveMigrateState(sessDir, st); err != nil {
				jc.Logf("warn", "migrate state not saved: %v", err)
			}
		}
	} else {
		jc.Skip("maintenance-on", "not requested")
	}

	// 3. the tool
	res, toolErr := s.runTarget(ctx, jc, "migrate", sessDir, &p.importRunParams, secrets)

	// 4. maintenance off — also after a tool failure or a cancel
	switch {
	case owned:
		off := func(context.Context) error { return s.clearMaintenance() }
		var err error
		if jc.CancelRequested() {
			// a cancelled job runs no further steps: switch off without recording one
			if err = off(context.Background()); err == nil {
				jc.Logf("info", "maintenance mode switched off after the cancel")
			}
		} else {
			err = jc.Critical("maintenance-off", off)
		}
		if err != nil {
			jc.Logf("error", "maintenance mode could not be switched off: %v", err)
			if toolErr == nil {
				toolErr = &jobs.CodedError{Code: "maintenance_off_failed", Err: err}
			}
		} else {
			maint["turnedOff"] = true
			st.MaintenanceJob = ""
			if err := s.saveMigrateState(sessDir, st); err != nil {
				jc.Logf("warn", "migrate state not saved: %v", err)
			}
		}
	case p.Maintenance:
		jc.Skip("maintenance-off", "maintenance mode was not switched on by this import")
	default:
		jc.Skip("maintenance-off", "not requested")
	}
	return result(res), toolErr
}

// importArtifact zips the run directory (tool reports; not the code map the agent wrote) as the job artifact.
func (s *Service) importArtifact(jc *jobs.JobContext, cmd, sessDir string) error {
	runs := filepath.Join(sessDir, "runs")
	runDir := filepath.Join(runs, jc.ID())
	if err := realDirs(sessDir, runs, runDir); err != nil {
		return err
	}
	type entry struct {
		rel string
		fi  fs.FileInfo
	}
	var files []entry
	var total int64
	err := filepath.WalkDir(runDir, func(p string, d fs.DirEntry, err error) error {
		if err != nil {
			return err
		}
		if d.Type()&fs.ModeSymlink != 0 {
			return nil // never followed
		}
		if d.IsDir() {
			return nil
		}
		rel, err := filepath.Rel(runDir, p)
		if err != nil {
			return err
		}
		rel = filepath.ToSlash(rel)
		if rel == "code-map.json" || !d.Type().IsRegular() {
			return nil
		}
		fi, err := d.Info()
		if err != nil {
			return err
		}
		if total += fi.Size(); total > importArtifactMax || len(files) >= 1000 {
			return errors.New("run directory too large to package")
		}
		files = append(files, entry{rel, fi})
		return nil
	})
	if err != nil {
		return err
	}
	sort.Slice(files, func(i, j int) bool { return files[i].rel < files[j].rel })
	dir, err := jc.ArtifactDir()
	if err != nil {
		return err
	}
	name := "rdlultra-import-" + cmd + "-" + jc.ID() + ".zip"
	path := filepath.Join(dir, name)
	f, err := os.OpenFile(path, os.O_CREATE|os.O_TRUNC|os.O_WRONLY, 0o600)
	if err != nil {
		return err
	}
	ok := false
	defer func() {
		if !ok {
			_ = f.Close()
			_ = os.Remove(path)
		}
	}()
	zw := zip.NewWriter(f)
	now := s.Now()
	for _, e := range files {
		b, err := readRegular(filepath.Join(runDir, filepath.FromSlash(e.rel)), importArtifactMax)
		if err != nil {
			return err
		}
		w, err := zw.CreateHeader(&zip.FileHeader{Name: e.rel, Method: zip.Deflate, Modified: now})
		if err != nil {
			return err
		}
		if _, err := io.Copy(w, bytes.NewReader(b)); err != nil {
			return err
		}
	}
	if err := zw.Close(); err != nil {
		return err
	}
	if err := f.Sync(); err != nil {
		return err
	}
	if err := f.Close(); err != nil {
		return err
	}
	ok = true
	sum, err := sha256File(path)
	if err != nil {
		return err
	}
	st, err := os.Stat(path)
	if err != nil {
		return err
	}
	jc.Logf("info", "report package %s: %d files, %d bytes", name, len(files), st.Size())
	return jc.SetArtifact(jobs.Artifact{Name: name, Size: st.Size(), SHA256: sum})
}

// ---- import.cleanup

func (s *Service) runImportCleanup(ctx context.Context, jc *jobs.JobContext) (any, error) {
	var p importCleanupParams
	_ = jc.Params(&p)
	if err := s.checkSessionFree(p.Session, jc.ID()); err != nil {
		return nil, err
	}
	dir := s.importSessionDir(p.Session)
	removed := false
	err := jc.Step("remove", func(context.Context) error {
		s.uploadMu.Lock()
		defer s.uploadMu.Unlock()
		if _, err := os.Lstat(dir); errors.Is(err, os.ErrNotExist) {
			jc.Logf("info", "session directory already gone")
			return nil
		}
		// RemoveAll never follows symlinks: a link planted by a job container is removed, not its target
		if err := os.RemoveAll(dir); err != nil {
			return err
		}
		removed = true
		return nil
	})
	if err != nil {
		return nil, err
	}
	return map[string]any{"session": p.Session, "removed": removed}, nil
}
