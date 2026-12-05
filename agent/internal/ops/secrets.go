package ops

import (
	"context"
	"crypto/aes"
	"crypto/cipher"
	"crypto/hmac"
	"crypto/pbkdf2"
	"crypto/rand"
	"crypto/sha256"
	"encoding/base64"
	"encoding/hex"
	"encoding/json"
	"errors"
	"fmt"
	"os"
	"path/filepath"
	"regexp"
	"slices"
	"sort"
	"strings"
	"time"

	"rdlultra.net/agent/internal/auth"
	"rdlultra.net/agent/internal/fsutil"
	"rdlultra.net/agent/internal/jobs"
)

// secret.rotate (O6, agent-protocol §5.7): database password, agent key and key-encryption key (KEK). Every
// rotation is write-ahead (the new secret is persisted before it is used), two-phase (new added → users switch →
// old removed), persisted per phase (state/secret/<job>/state.json) and resumed after an agent restart.
//
// Files (root-only secrets directory, 0600) and their per-service projections (secrets/runtime/<service>/, the
// directory gates access; files written by the agent are root-owned 0444 because the agent cannot chown):
//
//	db_password            → runtime/api/DB_PASSWORD, runtime/postgres/POSTGRES_PASSWORD, runtime/backup/PGPASSWORD
//	agent_hmac.key         → runtime/api/ULTRA_AGENT_HMAC_KEY        (+ agent_hmac.next.key → …_NEXT during a rotation)
//	kek.b64                → runtime/api/APP_KEK_BASE64              (+ kek.next.b64 → APP_KEK_NEXT_BASE64)
//	kek_history.json       → runtime/api/APP_KEK_HISTORY             (retired KEKs, sealed with the current KEK)

const (
	fileDBPassword     = "db_password"
	fileAgentKey       = "agent_hmac.key"
	fileAgentKeyNext   = "agent_hmac.next.key"
	fileKek            = "kek.b64"
	fileKekNext        = "kek.next.b64"
	fileKekHistory     = "kek_history.json"
	rtDBPassword       = "api/DB_PASSWORD"
	rtPostgresPassword = "postgres/POSTGRES_PASSWORD"
	rtBackupPassword   = "backup/PGPASSWORD"
	rtAgentKey         = "api/ULTRA_AGENT_HMAC_KEY"
	rtAgentKeyNext     = "api/ULTRA_AGENT_HMAC_KEY_NEXT"
	rtKek              = "api/APP_KEK_BASE64"
	rtKekNext          = "api/APP_KEK_NEXT_BASE64"
	rtKekHistory       = "api/APP_KEK_HISTORY"

	kekHistorySchema = "rdlultra.kek-history/v1"
	// kekBackupMaxAge: a KEK rotation needs a valid backup at most this old (kurulum-yonetimi §5.4 "güncel yedek").
	kekBackupMaxAge = 26 * time.Hour
	// macGrace: tokens signed with a retired KEK (unsubscribe links in e-mails) stay valid this long (API side).
	macGrace = 90 * 24 * time.Hour
	dbRole   = "rdlultra"
)

var secretKinds = map[string]bool{"db": true, "agent": true, "kek": true}

type secretRotateParams struct {
	Secret string `json:"secret"`
}

func validateSecretRotate(raw json.RawMessage) (json.RawMessage, error) {
	var p secretRotateParams
	if err := decodeParams(raw, &p); err != nil {
		return nil, err
	}
	if !secretKinds[p.Secret] {
		return nil, errors.New(`secret must be "db", "agent" or "kek"`)
	}
	return json.Marshal(p)
}

// secretState is persisted before every irreversible change.
type secretState struct {
	Secret    string          `json:"secret"`
	Phase     string          `json:"phase"`
	OldID     string          `json:"oldId,omitempty"` // key id / kid (never a value)
	NewID     string          `json:"newId,omitempty"`
	StagedAt  time.Time       `json:"stagedAt,omitzero"`
	PhaseAt   time.Time       `json:"phaseAt,omitzero"`
	Snapshot  string          `json:"snapshot,omitempty"` // db: directory with the previous files
	Counts    json.RawMessage `json:"counts,omitempty"`
	Ledger    json.RawMessage `json:"ledger,omitempty"`
	Remaining json.RawMessage `json:"remaining,omitempty"`
	Warnings  []string        `json:"warnings,omitempty"`
	Cause     string          `json:"cause,omitempty"`
	Detail    string          `json:"detail,omitempty"`
	Result    any             `json:"result,omitempty"`
	// db: projections the write phase (may have) replaced, and whether the API was restarted with the new password
	Written      []string  `json:"written,omitempty"`
	APIRestarted bool      `json:"apiRestarted,omitempty"`
	StartedAt    time.Time `json:"startedAt"`
}

func (s *Service) secretJobDir(jobID string) string {
	return filepath.Join(s.Cfg.StateDir(), "secret", jobID)
}

func (s *Service) saveSecretState(jobID string, st *secretState) error {
	if err := fsutil.MkdirPrivate(s.secretJobDir(jobID), 0o700); err != nil {
		return err
	}
	st.PhaseAt = s.Now().UTC()
	b, _ := json.MarshalIndent(st, "", "  ")
	return fsutil.WriteFileAtomic(filepath.Join(s.secretJobDir(jobID), "state.json"), b, 0o600)
}

func (s *Service) loadSecretState(jobID string) *secretState {
	b, err := os.ReadFile(filepath.Join(s.secretJobDir(jobID), "state.json"))
	if err != nil {
		return nil
	}
	var st secretState
	if json.Unmarshal(b, &st) != nil {
		return nil
	}
	return &st
}

func (s *Service) secretPath(name string) string { return filepath.Join(s.Cfg.SecretsDir(), name) }
func (s *Service) runtimePath(rel string) string {
	return filepath.Join(s.Cfg.SecretsDir(), "runtime", filepath.FromSlash(rel))
}

// writeRuntime replaces a per-service projection; the service directory must exist (install.sh creates it).
func (s *Service) writeRuntime(rel string, data []byte) error {
	p := s.runtimePath(rel)
	if _, err := os.Stat(filepath.Dir(p)); err != nil {
		return fmt.Errorf("secret projection directory %s: %w", filepath.Dir(rel), err)
	}
	return fsutil.WriteFileAtomic(p, data, 0o444)
}

func removeIfExists(p string) error {
	if err := os.Remove(p); err != nil && !errors.Is(err, os.ErrNotExist) {
		return err
	}
	return nil
}

func readTrim(p string) (string, error) {
	b, err := os.ReadFile(p)
	if err != nil {
		return "", err
	}
	return strings.TrimSpace(string(b)), nil
}

const alnum = "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789"

func randAlnum(n int) (string, error) {
	out := make([]byte, 0, n)
	buf := make([]byte, 64)
	for len(out) < n {
		if _, err := rand.Read(buf); err != nil {
			return "", err
		}
		for _, b := range buf {
			if int(b) < 248 && len(out) < n { // 248 = 4 × 62: no modulo bias
				out = append(out, alnum[int(b)%62])
			}
		}
	}
	return string(out), nil
}

func randKeyB64() (string, error) {
	k := make([]byte, 32)
	if _, err := rand.Read(k); err != nil {
		return "", err
	}
	return base64.StdEncoding.EncodeToString(k), nil
}

// secretStep runs one phase: a critical job step during Run, a logged call during Resume.
type secretStep func(name string, fn func(ctx context.Context) error) error

func (s *Service) runSecretRotate(ctx context.Context, jc *jobs.JobContext) (any, error) {
	var p secretRotateParams
	_ = jc.Params(&p)
	step := func(name string, fn func(ctx context.Context) error) error { return jc.Critical(name, fn) }
	switch p.Secret {
	case "db":
		return s.runDBRotate(ctx, jc, step)
	case "agent":
		return s.runAgentKeyRotate(ctx, jc, step)
	default:
		return s.runKekRotate(ctx, jc, step)
	}
}

// resumeSecretRotate continues an interrupted rotation from its persisted phase.
func (s *Service) resumeSecretRotate(ctx context.Context, j *jobs.Job, logf func(level, msg string)) (*jobs.Outcome, error) {
	st := s.loadSecretState(j.ID)
	if st == nil || st.Phase == "" {
		logf("info", "nothing had been changed yet")
		return nil, nil
	}
	r := recoveryRunner{id: j.ID, logf: logf}
	step := func(name string, fn func(ctx context.Context) error) error {
		logf("info", "resuming: "+name)
		return fn(ctx)
	}
	logf("warn", fmt.Sprintf("the agent restarted during the %s rotation (phase %s): continuing", st.Secret, st.Phase))
	var res any
	var err error
	switch st.Secret {
	case "db":
		res, err = s.dbContinue(ctx, r, step, st)
	case "agent":
		res, err = s.agentKeyContinue(ctx, r, step, st)
	default:
		res, err = s.kekContinue(ctx, r, step, st)
	}
	return outcomeOf(res, err), nil
}

// outcomeOf maps a rotation's result/error to the recovered job's final state.
func outcomeOf(res any, err error) *jobs.Outcome {
	if err == nil {
		return &jobs.Outcome{State: jobs.Succeeded, Result: res}
	}
	var rb *jobs.RolledBackError
	if errors.As(err, &rb) {
		return &jobs.Outcome{State: jobs.RolledBack, Error: &jobs.Error{Code: "rolled_back", Detail: rb.Err.Error()}, Result: res}
	}
	code := "rotation_failed"
	var ce *jobs.CodedError
	if errors.As(err, &ce) {
		code = ce.Code
	}
	return &jobs.Outcome{State: jobs.Failed, Error: &jobs.Error{Code: code, Detail: err.Error()}, Result: res}
}

// ================================================================== KEK

// kekKid is the public id of a KEK: the first 8 hex digits of SHA-256("rdlultra-kek-id:" || key). The API
// computes the same id and writes it into every value it seals (net.rdlultra.shared.crypto.MasterKey).
func kekKid(key []byte) string {
	h := sha256.New()
	h.Write([]byte("rdlultra-kek-id:"))
	h.Write(key)
	return hex.EncodeToString(h.Sum(nil))[:8]
}

func decodeKek(text string) ([]byte, error) {
	k, err := base64.StdEncoding.DecodeString(strings.TrimSpace(text))
	if err != nil || len(k) != 32 {
		return nil, errors.New("KEK file is not 32 bytes of base64")
	}
	return k, nil
}

func (s *Service) readKekFile(name string) ([]byte, error) {
	t, err := readTrim(s.secretPath(name))
	if err != nil {
		return nil, err
	}
	return decodeKek(t)
}

// kekHistory is kek_history.json: retired KEKs, each sealed (AES-256-GCM, AAD "rdlultra-kek-history:<kid>") with
// the KEK named in sealedWith — the current KEK once a rotation is complete. With the current KEK and this file
// every earlier KEK can be recovered, so a backup made before a rotation stays restorable and readable.
type kekHistory struct {
	Schema     string            `json:"schema"`
	SealedWith string            `json:"sealedWith"`
	Entries    []kekHistoryEntry `json:"entries"`
}

type kekHistoryEntry struct {
	Kid       string    `json:"kid"`
	RetiredAt time.Time `json:"retiredAt"`
	Sealed    string    `json:"sealed"`
}

func historyAAD(kid string) []byte { return []byte("rdlultra-kek-history:" + kid) }

func gcmSeal(key, plain, aad []byte) ([]byte, error) {
	blk, err := aes.NewCipher(key)
	if err != nil {
		return nil, err
	}
	g, err := cipher.NewGCM(blk)
	if err != nil {
		return nil, err
	}
	nonce := make([]byte, g.NonceSize())
	if _, err := rand.Read(nonce); err != nil {
		return nil, err
	}
	return append(nonce, g.Seal(nil, nonce, plain, aad)...), nil
}

func gcmOpen(key, sealed, aad []byte) ([]byte, error) {
	blk, err := aes.NewCipher(key)
	if err != nil {
		return nil, err
	}
	g, err := cipher.NewGCM(blk)
	if err != nil {
		return nil, err
	}
	if len(sealed) < g.NonceSize()+g.Overhead() {
		return nil, errors.New("sealed value too short")
	}
	return g.Open(nil, sealed[:g.NonceSize()], sealed[g.NonceSize():], aad)
}

func (s *Service) readKekHistory() (*kekHistory, error) {
	b, err := os.ReadFile(s.secretPath(fileKekHistory))
	if errors.Is(err, os.ErrNotExist) {
		return &kekHistory{Schema: kekHistorySchema, Entries: []kekHistoryEntry{}}, nil
	}
	if err != nil {
		return nil, err
	}
	var h kekHistory
	if err := json.Unmarshal(b, &h); err != nil || h.Schema != kekHistorySchema {
		return nil, fmt.Errorf("%s unreadable", fileKekHistory)
	}
	if h.Entries == nil {
		h.Entries = []kekHistoryEntry{}
	}
	return &h, nil
}

// openHistory returns every retired KEK by kid, opened with whichever of keys sealed the history.
func openHistory(h *kekHistory, keys ...[]byte) (map[string][]byte, error) {
	out := map[string][]byte{}
	if len(h.Entries) == 0 {
		return out, nil
	}
	var key []byte
	for _, k := range keys {
		if k != nil && kekKid(k) == h.SealedWith {
			key = k
		}
	}
	if key == nil {
		return nil, fmt.Errorf("%s is sealed with KEK %s, which is not available", fileKekHistory, h.SealedWith)
	}
	for _, e := range h.Entries {
		sealed, err := base64.StdEncoding.DecodeString(e.Sealed)
		if err != nil {
			return nil, fmt.Errorf("history entry %s: %w", e.Kid, err)
		}
		k, err := gcmOpen(key, sealed, historyAAD(e.Kid))
		if err != nil || kekKid(k) != e.Kid {
			return nil, fmt.Errorf("history entry %s cannot be opened", e.Kid)
		}
		out[e.Kid] = k
	}
	return out, nil
}

func (s *Service) runKekRotate(ctx context.Context, jc *jobs.JobContext, step secretStep) (any, error) {
	st := &secretState{Secret: "kek", StartedAt: s.Now().UTC()}
	if err := jc.Step("preflight", func(ctx context.Context) error { return s.kekPreflight(jc) }); err != nil {
		return nil, err
	}
	if err := step("generate", func(ctx context.Context) error { return s.kekGenerate(jc, st) }); err != nil {
		return nil, err
	}
	return s.kekContinue(ctx, jc, step, st)
}

func (s *Service) kekPreflight(jc runner) error {
	if _, err := s.readKekFile(fileKek); err != nil {
		return &jobs.CodedError{Code: "precheck_failed", Err: fmt.Errorf("current KEK: %w", err)}
	}
	if _, err := os.Stat(filepath.Dir(s.runtimePath(rtKek))); err != nil {
		return &jobs.CodedError{Code: "precheck_failed", Err: errors.New("the API's secret directory (secrets/runtime/api) is missing")}
	}
	list, err := s.Backups()
	if err != nil {
		return &jobs.CodedError{Code: "precheck_failed", Err: fmt.Errorf("backups: %w", err)}
	}
	for _, b := range list.Backups {
		if b.Status == "valid" && s.Now().Sub(b.CreatedAt) <= kekBackupMaxAge {
			jc.Logf("info", "recent valid backup: %s", b.ID)
			return nil
		}
	}
	return &jobs.CodedError{Code: "precheck_failed", Err: fmt.Errorf("no valid backup from the last %d hours: take a backup first", int(kekBackupMaxAge.Hours()))}
}

// kekGenerate writes the new KEK (write-ahead) and offers it to the API, which then seals new values with it and
// re-seals the existing ones. A next KEK left by an earlier, unfinished rotation is reused, never replaced.
func (s *Service) kekGenerate(jc runner, st *secretState) error {
	cur, err := s.readKekFile(fileKek)
	if err != nil {
		return err
	}
	st.OldID = kekKid(cur)
	next, err := s.readKekFile(fileKekNext)
	switch {
	case err == nil:
		jc.Logf("info", "continuing with the new KEK %s of an earlier, unfinished rotation", kekKid(next))
	case errors.Is(err, os.ErrNotExist):
		v, err := randKeyB64()
		if err != nil {
			return err
		}
		if err := fsutil.WriteSecret(s.secretPath(fileKekNext), []byte(v)); err != nil {
			return err
		}
		next, _ = decodeKek(v)
	default:
		return err
	}
	if kekKid(next) == st.OldID {
		return errors.New("the new KEK equals the current one")
	}
	st.NewID = kekKid(next)
	if err := s.writeRuntime(rtKekNext, []byte(base64.StdEncoding.EncodeToString(next))); err != nil {
		return err
	}
	st.Phase, st.StagedAt = "generated", s.Now().UTC()
	jc.Logf("info", "new KEK %s staged (current %s); the API now seals with it and re-seals every value", st.NewID, st.OldID)
	return s.saveSecretState(jc.ID(), st)
}

// kekReport is what the API posts (POST /v1/secrets/kek/report).
type kekReport struct {
	JobID     string                      `json:"jobId"`
	Phase     string                      `json:"phase"` // resealed | retired
	Kid       string                      `json:"kid"`
	Counts    map[string]map[string]int64 `json:"counts"`
	Ledger    map[string]any              `json:"ledger"`
	Remaining map[string]int64            `json:"remaining"`
	Error     string                      `json:"error"`
}

var kidRe = regexp.MustCompile(`^[0-9a-f]{8}$`)

// KekReport records the API's report for a running KEK rotation (synchronous; the waiting step picks it up).
func (s *Service) KekReport(body []byte) error {
	var r kekReport
	if err := decodeParams(body, &r); err != nil {
		return &jobs.CodedError{Code: "invalid_params", Err: err}
	}
	if r.Phase != "resealed" && r.Phase != "retired" {
		return &jobs.CodedError{Code: "invalid_params", Err: errors.New(`phase must be "resealed" or "retired"`)}
	}
	if !kidRe.MatchString(r.Kid) || len(r.Counts) > 50 || len(r.Remaining) > 50 || len(r.Error) > 1000 {
		return &jobs.CodedError{Code: "invalid_params", Err: errors.New("kid, counts or error out of bounds")}
	}
	j, ok := s.Engine.Store.Get(r.JobID)
	if !ok || j.Type != "secret.rotate" || j.State != jobs.Running {
		return &jobs.CodedError{Code: "not_found", Err: errors.New("no running KEK rotation with this job id")}
	}
	st := s.loadSecretState(j.ID)
	if st == nil || st.Secret != "kek" || st.NewID != r.Kid {
		return &jobs.CodedError{Code: "kek_phase_mismatch", Err: errors.New("the report does not match the running rotation (key id)")}
	}
	want := map[string]string{"resealed": "generated", "retired": "promoted"}[r.Phase]
	if st.Phase != want {
		return &jobs.CodedError{Code: "kek_phase_mismatch", Err: fmt.Errorf("the rotation is in phase %s, not waiting for %q", st.Phase, r.Phase)}
	}
	b, _ := json.Marshal(r)
	return fsutil.WriteFileAtomic(filepath.Join(s.secretJobDir(j.ID), "report-"+r.Phase+".json"), b, 0o600)
}

// waitReport polls for the API's report of phase until timeout (beating the lock).
func (s *Service) waitReport(ctx context.Context, jc runner, jobID, phase string, timeout time.Duration) (*kekReport, error) {
	p := filepath.Join(s.secretJobDir(jobID), "report-"+phase+".json")
	deadline := time.Now().Add(timeout)
	last := time.Time{}
	for {
		if b, err := os.ReadFile(p); err == nil {
			var r kekReport
			if json.Unmarshal(b, &r) == nil {
				return &r, nil
			}
		}
		if time.Now().After(deadline) {
			return nil, nil
		}
		if time.Since(last) > 5*time.Minute {
			jc.Logf("info", "waiting for the API (%s)", phase)
			last = time.Now()
		}
		jc.Beat()
		select {
		case <-ctx.Done():
			return nil, jobs.ErrCancelled
		case <-time.After(s.PollEvery):
		}
	}
}

// kekContinue runs the phases after generate: reseal (the API re-seals every value with the new KEK), promote
// (the new KEK becomes current, the old one is sealed into the history), confirm (the API reports that it loaded
// the promoted keys and nothing is left under the old KEK).
func (s *Service) kekContinue(ctx context.Context, jc runner, step secretStep, st *secretState) (any, error) {
	if st.Phase == "generated" {
		if err := step("reseal", func(ctx context.Context) error {
			r, err := s.waitReport(ctx, jc, jc.ID(), "resealed", s.KekResealTimeout)
			if err != nil {
				return err
			}
			if r == nil {
				return &jobs.CodedError{Code: "reseal_timeout", Err: fmt.Errorf("the API did not report the re-sealing within %s; both KEKs stay available — submit the rotation again to continue with the same new KEK", s.KekResealTimeout)}
			}
			if r.Error != "" {
				return &jobs.CodedError{Code: "reseal_failed", Err: fmt.Errorf("the API could not re-seal: %s; both KEKs stay available — submit the rotation again to continue", r.Error)}
			}
			st.Counts, _ = json.Marshal(r.Counts)
			st.Ledger, _ = json.Marshal(r.Ledger)
			for _, purpose := range sortedKeys(r.Counts) {
				c := r.Counts[purpose]
				jc.Logf("info", "re-sealed %s: %d re-sealed, %d already current, %d shredded, %d unreadable", purpose,
					c["resealed"], c["current"], c["shredded"], c["unreadable"])
				if c["unreadable"] > 0 {
					st.Warnings = append(st.Warnings, fmt.Sprintf("%s: %d value(s) no key opens (left untouched)", purpose, c["unreadable"]))
				}
			}
			st.Phase = "resealed"
			return s.saveSecretState(jc.ID(), st)
		}); err != nil {
			return nil, err
		}
	}
	if st.Phase == "resealed" {
		if err := step("promote", func(ctx context.Context) error {
			if err := s.kekPromote(jc, st); err != nil {
				return err
			}
			st.Phase = "promoted"
			return s.saveSecretState(jc.ID(), st)
		}); err != nil {
			return nil, err
		}
	}
	if st.Phase == "promoted" {
		if err := step("confirm", func(ctx context.Context) error {
			r, err := s.waitReport(ctx, jc, jc.ID(), "retired", s.KekConfirmTimeout)
			if err != nil {
				return err
			}
			switch {
			case r == nil:
				st.Warnings = append(st.Warnings, "api_not_confirmed: the API did not confirm the promoted keys in time (it re-seals any remaining value on its own)")
			case r.Error != "":
				st.Warnings = append(st.Warnings, "api_reported: "+r.Error)
			default:
				st.Remaining, _ = json.Marshal(r.Remaining)
				var left int64
				for _, n := range r.Remaining {
					left += n
				}
				if left > 0 {
					st.Warnings = append(st.Warnings, fmt.Sprintf("%d value(s) still under a retired KEK (the API keeps re-sealing them)", left))
				}
			}
			st.Phase = "done"
			return nil
		}); err != nil {
			return nil, err
		}
	}
	res := map[string]any{"secret": "kek", "oldKid": st.OldID, "newKid": st.NewID, "counts": raw(st.Counts),
		"ledger": raw(st.Ledger), "remaining": raw(st.Remaining), "macGraceUntil": st.PhaseAt.Add(macGrace).Truncate(time.Second),
		"warnings": orEmpty(st.Warnings), "durationSeconds": int(s.Now().Sub(st.StartedAt).Seconds())}
	if h, err := s.readKekHistory(); err == nil {
		res["historyEntries"] = len(h.Entries)
	}
	st.Result = res
	_ = s.saveSecretState(jc.ID(), st)
	return res, nil
}

func raw(b json.RawMessage) any {
	if len(b) == 0 {
		return nil
	}
	return b
}

func orEmpty(a []string) []string {
	if a == nil {
		return []string{}
	}
	return a
}

func sortedKeys[V any](m map[string]V) []string {
	k := make([]string, 0, len(m))
	for x := range m {
		k = append(k, x)
	}
	sort.Strings(k)
	return k
}

// kekPromote: history (old KEK added, everything sealed with the new KEK) → current KEK = new → next removed.
// Idempotent: every crash point leaves the API with all keys it needs (it reads current, next and history).
func (s *Service) kekPromote(jc runner, st *secretState) error {
	cur, err := s.readKekFile(fileKek)
	if err != nil {
		return err
	}
	next, nerr := s.readKekFile(fileKekNext)
	if nerr != nil && !errors.Is(nerr, os.ErrNotExist) {
		return nerr
	}
	if kekKid(cur) == st.NewID { // promoted already (crash after the switch): finish the clean-up
		if err := s.writeRuntime(rtKek, []byte(base64.StdEncoding.EncodeToString(cur))); err != nil {
			return err
		}
		if err := removeIfExists(s.runtimePath(rtKekNext)); err != nil {
			return err
		}
		return removeIfExists(s.secretPath(fileKekNext))
	}
	if nerr != nil || kekKid(next) != st.NewID {
		return fmt.Errorf("the staged KEK %s is missing", st.NewID)
	}
	h, err := s.readKekHistory()
	if err != nil {
		return err
	}
	old, err := openHistory(h, cur, next)
	if err != nil {
		return err
	}
	retiredAt := map[string]time.Time{}
	for _, e := range h.Entries {
		retiredAt[e.Kid] = e.RetiredAt
	}
	if _, ok := old[kekKid(cur)]; !ok {
		old[kekKid(cur)] = cur
		retiredAt[kekKid(cur)] = s.Now().UTC().Truncate(time.Second)
	}
	nh := &kekHistory{Schema: kekHistorySchema, SealedWith: st.NewID, Entries: []kekHistoryEntry{}}
	for _, kid := range sortedKeys(old) {
		sealed, err := gcmSeal(next, old[kid], historyAAD(kid))
		if err != nil {
			return err
		}
		nh.Entries = append(nh.Entries, kekHistoryEntry{Kid: kid, RetiredAt: retiredAt[kid], Sealed: base64.StdEncoding.EncodeToString(sealed)})
	}
	sort.Slice(nh.Entries, func(i, j int) bool { return nh.Entries[i].RetiredAt.Before(nh.Entries[j].RetiredAt) })
	hb, _ := json.MarshalIndent(nh, "", "  ")
	if err := fsutil.WriteSecret(s.secretPath(fileKekHistory), hb); err != nil {
		return err
	}
	if err := s.writeRuntime(rtKekHistory, hb); err != nil {
		return err
	}
	nb := []byte(base64.StdEncoding.EncodeToString(next))
	if err := fsutil.WriteSecret(s.secretPath(fileKek), nb); err != nil {
		return err
	}
	if err := s.writeRuntime(rtKek, nb); err != nil {
		return err
	}
	if err := removeIfExists(s.runtimePath(rtKekNext)); err != nil {
		return err
	}
	if err := removeIfExists(s.secretPath(fileKekNext)); err != nil {
		return err
	}
	jc.Logf("info", "KEK %s is current; %s retired into the KEK history (%d entries, sealed with the current KEK)",
		st.NewID, st.OldID, len(nh.Entries))
	return nil
}

// ================================================================== agent key

func (s *Service) runAgentKeyRotate(ctx context.Context, jc *jobs.JobContext, step secretStep) (any, error) {
	st := &secretState{Secret: "agent", StartedAt: s.Now().UTC()}
	if err := jc.Step("preflight", func(ctx context.Context) error {
		if _, err := s.readAgentKey(fileAgentKey); err != nil {
			return &jobs.CodedError{Code: "precheck_failed", Err: fmt.Errorf("current agent key: %w", err)}
		}
		if _, err := os.Stat(filepath.Dir(s.runtimePath(rtAgentKey))); err != nil {
			return &jobs.CodedError{Code: "precheck_failed", Err: errors.New("the API's secret directory (secrets/runtime/api) is missing")}
		}
		return nil
	}); err != nil {
		return nil, err
	}
	if err := step("stage", func(ctx context.Context) error {
		cur, _ := s.readAgentKey(fileAgentKey)
		st.OldID = auth.KeyID(cur)
		next, err := s.readAgentKey(fileAgentKeyNext)
		if errors.Is(err, os.ErrNotExist) {
			v, err := randKeyB64()
			if err != nil {
				return err
			}
			if err := fsutil.WriteSecret(s.secretPath(fileAgentKeyNext), []byte(v)); err != nil {
				return err
			}
			next, _ = auth.DecodeKey([]byte(v))
		} else if err != nil {
			return err
		}
		st.NewID = auth.KeyID(next)
		if err := s.writeRuntime(rtAgentKeyNext, []byte(base64.StdEncoding.EncodeToString(next))); err != nil {
			return err
		}
		st.Phase, st.StagedAt = "staged", s.Now().UTC()
		jc.Logf("info", "new agent key %s accepted alongside %s; waiting for the API to switch", st.NewID, st.OldID)
		return s.saveSecretState(jc.ID(), st)
	}); err != nil {
		return nil, err
	}
	return s.agentKeyContinue(ctx, jc, step, st)
}

func (s *Service) readAgentKey(name string) ([]byte, error) {
	b, err := os.ReadFile(s.secretPath(name))
	if err != nil {
		return nil, err
	}
	return auth.DecodeKey(b)
}

// usedSince waits until the API authenticated a request with key id kid after since.
func (s *Service) usedSince(ctx context.Context, jc runner, kid string, since time.Time, timeout time.Duration) (bool, error) {
	deadline := time.Now().Add(timeout)
	for {
		if s.KeyUsage.LastSeen(kid).After(since) {
			return true, nil
		}
		if time.Now().After(deadline) {
			return false, nil
		}
		jc.Beat()
		select {
		case <-ctx.Done():
			return false, jobs.ErrCancelled
		case <-time.After(s.PollEvery):
		}
	}
}

func (s *Service) agentKeyContinue(ctx context.Context, jc runner, step secretStep, st *secretState) (any, error) {
	if st.Phase == "staged" {
		switched := false
		if err := step("switch", func(ctx context.Context) error {
			ok, err := s.usedSince(ctx, jc, st.NewID, st.StagedAt.Add(-time.Second), s.SecretSwitchTimeout)
			if err != nil {
				return err
			}
			switched = ok
			if ok {
				jc.Logf("info", "the API signs with the new key %s", st.NewID)
				st.Phase = "switched"
				return s.saveSecretState(jc.ID(), st)
			}
			return nil
		}); err != nil {
			return nil, err
		}
		if !switched {
			// nothing was revoked: withdraw the new key, the old one stays
			st.Cause, st.Detail = "api_not_switched", fmt.Sprintf("the API did not use the new key within %s", s.SecretSwitchTimeout)
			if err := step("rollback", func(ctx context.Context) error {
				if err := removeIfExists(s.runtimePath(rtAgentKeyNext)); err != nil {
					return err
				}
				if err := removeIfExists(s.secretPath(fileAgentKeyNext)); err != nil {
					return err
				}
				st.Phase = "rolledback"
				return s.saveSecretState(jc.ID(), st)
			}); err != nil {
				return nil, &jobs.CodedError{Code: "rollback_failed", Err: err}
			}
			return map[string]any{"rolledBack": true, "cause": st.Cause}, &jobs.RolledBackError{Err: errors.New(st.Cause + ": " + st.Detail)}
		}
	}
	if st.Phase == "rolledback" {
		return map[string]any{"rolledBack": true, "cause": st.Cause}, &jobs.RolledBackError{Err: errors.New(st.Cause + ": " + st.Detail)}
	}
	var promotedAt time.Time
	if st.Phase == "switched" {
		if err := step("promote", func(ctx context.Context) error {
			next, err := s.readAgentKey(fileAgentKeyNext)
			if errors.Is(err, os.ErrNotExist) {
				cur, cerr := s.readAgentKey(fileAgentKey)
				if cerr == nil && auth.KeyID(cur) == st.NewID { // promoted already
					next, err = cur, nil
				}
			}
			if err != nil {
				return err
			}
			if auth.KeyID(next) != st.NewID {
				return fmt.Errorf("the staged agent key %s is missing", st.NewID)
			}
			b := []byte(base64.StdEncoding.EncodeToString(next))
			if err := fsutil.WriteSecret(s.secretPath(fileAgentKey), b); err != nil {
				return err
			}
			if err := s.writeRuntime(rtAgentKey, b); err != nil {
				return err
			}
			if err := removeIfExists(s.runtimePath(rtAgentKeyNext)); err != nil {
				return err
			}
			if err := removeIfExists(s.secretPath(fileAgentKeyNext)); err != nil {
				return err
			}
			promotedAt = s.Now()
			jc.Logf("info", "agent key %s is current; %s is revoked", st.NewID, st.OldID)
			st.Phase = "promoted"
			return s.saveSecretState(jc.ID(), st)
		}); err != nil {
			return nil, err
		}
	}
	if st.Phase == "promoted" {
		if promotedAt.IsZero() {
			promotedAt = st.PhaseAt
		}
		_ = step("verify", func(ctx context.Context) error {
			ok, err := s.usedSince(ctx, jc, st.NewID, promotedAt, s.SecretSwitchTimeout)
			if err != nil {
				return err
			}
			if !ok {
				st.Warnings = append(st.Warnings, "no request with the new key after the old one was revoked (the API may be idle)")
			}
			st.Phase = "done"
			return nil
		})
	}
	res := map[string]any{"secret": "agent", "oldKeyId": st.OldID, "newKeyId": st.NewID, "warnings": orEmpty(st.Warnings),
		"durationSeconds": int(s.Now().Sub(st.StartedAt).Seconds())}
	st.Phase, st.Result = "done", res
	_ = s.saveSecretState(jc.ID(), st)
	return res, nil
}

// ================================================================== database password

// scramVerifier is PostgreSQL's SCRAM-SHA-256 password verifier (what psql's \password sends): the statement that
// sets the password never contains the password itself, even if the server logs it.
func scramVerifier(password string, salt []byte, iter int) (string, error) {
	salted, err := pbkdf2.Key(sha256.New, password, salt, iter, 32)
	if err != nil {
		return "", err
	}
	mac := func(key []byte, msg string) []byte {
		m := hmac.New(sha256.New, key)
		m.Write([]byte(msg))
		return m.Sum(nil)
	}
	stored := sha256.Sum256(mac(salted, "Client Key"))
	server := mac(salted, "Server Key")
	b64 := base64.StdEncoding.EncodeToString
	return fmt.Sprintf("SCRAM-SHA-256$%d:%s$%s:%s", iter, b64(salt), b64(stored[:]), b64(server)), nil
}

func alterRoleSQL(password string) (string, error) {
	salt := make([]byte, 16)
	if _, err := rand.Read(salt); err != nil {
		return "", err
	}
	v, err := scramVerifier(password, salt, 4096)
	if err != nil {
		return "", err
	}
	return "ALTER ROLE " + dbRole + " WITH PASSWORD '" + v + "';\n", nil
}

// psqlScript: the first stdin line is the password to connect with, the rest is SQL (nothing in env or argv).
const psqlScript = `set -eu
IFS= read -r PGPASSWORD
export PGPASSWORD
exec psql -X -q -v ON_ERROR_STOP=1 -h postgres -U "$1" -d "$1" -f -`

// psql runs SQL as the application role, authenticating with password; returns the exit code.
func (s *Service) psql(ctx context.Context, jc runner, step, password, sql string) (int, error) {
	spec := s.toolSpec("70:70", s.Cfg.StackNetwork, psqlScript)
	spec.Cmd = []string{dbRole}
	spec.MemoryBytes = 256 << 20
	return s.runOneOffStdin(ctx, jc, step, spec, nil, []byte(password+"\n"+sql))
}

// dbRuntime: the projections of the database password, in write order (the API's first).
var dbRuntime = []string{rtDBPassword, rtPostgresPassword, rtBackupPassword}

func snapName(rel string) string { return strings.ReplaceAll(rel, "/", "__") }

func (s *Service) runDBRotate(ctx context.Context, jc *jobs.JobContext, step secretStep) (any, error) {
	st := &secretState{Secret: "db", StartedAt: s.Now().UTC(), Snapshot: filepath.Join(s.secretJobDir(jc.ID()), "before")}
	if err := jc.Step("preflight", func(ctx context.Context) error {
		if _, err := readTrim(s.secretPath(fileDBPassword)); err != nil {
			return &jobs.CodedError{Code: "precheck_failed", Err: fmt.Errorf("current database password: %w", err)}
		}
		if _, err := os.Stat(s.runtimePath(rtDBPassword)); err != nil {
			return &jobs.CodedError{Code: "precheck_failed", Err: fmt.Errorf("the API's password file: %w", err)}
		}
		for _, name := range []string{"postgres", "api"} {
			c, err := s.ServiceContainer(ctx, name)
			if err != nil || c.State != "running" {
				return &jobs.CodedError{Code: "precheck_failed", Err: fmt.Errorf("service %s is not running (K31: an external database is rotated by its own administrators)", name)}
			}
		}
		return nil
	}); err != nil {
		return nil, err
	}
	if err := step("prepare", func(ctx context.Context) error {
		old, _ := readTrim(s.secretPath(fileDBPassword))
		if err := fsutil.MkdirPrivate(st.Snapshot, 0o700); err != nil {
			return err
		}
		b, err := os.ReadFile(s.secretPath(fileDBPassword))
		if err != nil {
			return err
		}
		if err := fsutil.WriteFileAtomic(filepath.Join(st.Snapshot, fileDBPassword), b, 0o600); err != nil {
			return err
		}
		for _, rel := range dbRuntime {
			b, err := os.ReadFile(s.runtimePath(rel))
			if errors.Is(err, os.ErrNotExist) && rel != rtDBPassword {
				continue // postgres/backup projections are optional (external database, K31)
			}
			if err != nil {
				return err
			}
			if err := fsutil.WriteFileAtomic(filepath.Join(st.Snapshot, snapName(rel)), b, 0o600); err != nil {
				return err
			}
		}
		pw, err := randAlnum(32)
		if err != nil {
			return err
		}
		jc.Redact(old, pw)
		if err := fsutil.WriteSecret(s.secretPath(fileDBPassword+".next"), []byte(pw)); err != nil {
			return err
		}
		st.Phase = "prepared"
		return s.saveSecretState(jc.ID(), st)
	}); err != nil {
		return nil, err // nothing changed yet
	}
	return s.dbContinue(ctx, jc, step, st)
}

func (s *Service) dbSnapshotValue(st *secretState) (string, error) {
	b, err := os.ReadFile(filepath.Join(st.Snapshot, fileDBPassword))
	return strings.TrimSpace(string(b)), err
}

// dbContinue: alter (role password, SCRAM verifier) → write (projections, then master) → restart (API + health
// gate). Any failure after prepare rolls back; every phase is persisted first and resumable.
func (s *Service) dbContinue(ctx context.Context, jc runner, step secretStep, st *secretState) (any, error) {
	switch st.Phase {
	case "rollingback", "rolledback":
		return s.dbRollback(ctx, jc, step, st, st.Cause, errors.New(st.Detail))
	case "done":
		return st.Result, nil
	}
	old, err := s.dbSnapshotValue(st)
	if err != nil {
		return nil, &jobs.CodedError{Code: "rollback_failed", Err: fmt.Errorf("snapshot of the previous password: %w", err)}
	}
	pw, err := readTrim(s.secretPath(fileDBPassword + ".next"))
	if err != nil {
		return s.dbRollback(ctx, jc, step, st, "rotation_failed", fmt.Errorf("new password file: %w", err))
	}
	if jr, ok := jc.(*jobs.JobContext); ok {
		jr.Redact(old, pw)
	}
	if st.Phase == "prepared" || st.Phase == "altering" {
		if err := step("alter", func(ctx context.Context) error {
			st.Phase = "altering" // from here on the server may hold either password
			if err := s.saveSecretState(jc.ID(), st); err != nil {
				return err
			}
			sql, err := alterRoleSQL(pw)
			if err != nil {
				return err
			}
			code, err := s.psql(ctx, jc, "alter", old, sql)
			if err == nil && code != 0 {
				// interrupted after the change earlier? then the new password already works
				if c2, e2 := s.psql(ctx, jc, "altercheck", pw, "SELECT 1;\n"); e2 == nil && c2 == 0 {
					code = 0
				} else {
					err = fmt.Errorf("ALTER ROLE failed (psql exit code %d)", code)
				}
			}
			if err != nil {
				return err
			}
			jc.Logf("info", "database role password changed (a SCRAM-SHA-256 verifier was sent; the password is in no statement)")
			st.Phase = "altered"
			return s.saveSecretState(jc.ID(), st)
		}); err != nil {
			return s.dbRollback(ctx, jc, step, st, "rotation_failed", err)
		}
	}
	if st.Phase == "altered" {
		if err := step("write", func(ctx context.Context) error {
			b := []byte(pw)
			for _, rel := range dbRuntime {
				if _, err := os.Stat(filepath.Join(st.Snapshot, snapName(rel))); err != nil {
					continue // not projected on this host
				}
				if !slices.Contains(st.Written, rel) {
					st.Written = append(st.Written, rel) // write-ahead: a crash mid-write restores it too
					if err := s.saveSecretState(jc.ID(), st); err != nil {
						return err
					}
				}
				if err := s.writeRuntime(rel, b); err != nil {
					return fmt.Errorf("%s: %w", rel, err)
				}
			}
			if err := fsutil.WriteSecret(s.secretPath(fileDBPassword), b); err != nil {
				return err
			}
			st.Phase = "written"
			return s.saveSecretState(jc.ID(), st)
		}); err != nil {
			return s.dbRollback(ctx, jc, step, st, "rotation_failed", err)
		}
	}
	if st.Phase == "written" {
		if err := step("restart", func(ctx context.Context) error {
			st.APIRestarted = true
			if err := s.saveSecretState(jc.ID(), st); err != nil {
				return err
			}
			if err := s.restartAndWait(ctx, jc, "api"); err != nil {
				return err
			}
			return s.healthGate(ctx, jc, s.BackupImage())
		}); err != nil {
			return s.dbRollback(ctx, jc, step, st, "rotation_failed", fmt.Errorf("health gate: %w", err))
		}
		_ = removeIfExists(s.secretPath(fileDBPassword + ".next"))
		st.Phase = "done"
	}
	res := map[string]any{"secret": "db", "restarted": []string{"api"}, "durationSeconds": int(s.Now().Sub(st.StartedAt).Seconds())}
	st.Result = res
	_ = s.saveSecretState(jc.ID(), st)
	return res, nil
}

func (s *Service) restartAndWait(ctx context.Context, jc runner, name string) error {
	c, err := s.ServiceContainer(ctx, name)
	if err != nil {
		return err
	}
	jc.Logf("info", "restarting %s", name)
	if err := s.D.Restart(context.WithoutCancel(ctx), c.ID, 30*time.Second); err != nil {
		return err
	}
	_, err = s.waitHealthyFor(ctx, jc, c.ID, updateHealthTimeout)
	return err
}

// dbRollback: the previous files back (master + every projection the rotation wrote), the role's password set back
// (with whichever password still authenticates), the API restarted if it had been restarted with the new password,
// health gate → ROLLED_BACK. Idempotent (resumed after an agent restart).
func (s *Service) dbRollback(ctx context.Context, jc runner, step secretStep, st *secretState, code string, cause error) (any, error) {
	rolledBack := func() (any, error) {
		return map[string]any{"rolledBack": true, "cause": st.Cause}, &jobs.RolledBackError{Err: fmt.Errorf("%s: %s", st.Cause, st.Detail)}
	}
	if st.Phase == "rolledback" {
		return rolledBack()
	}
	if st.Phase != "rollingback" {
		st.Cause, st.Detail = code, cause.Error()
		jc.Logf("error", "%s: rolling back", st.Detail)
	}
	st.Phase = "rollingback"
	_ = s.saveSecretState(jc.ID(), st)
	err := step("rollback", func(ctx context.Context) error {
		old, err := s.dbSnapshotValue(st)
		if err != nil {
			return err
		}
		pw, _ := readTrim(s.secretPath(fileDBPassword + ".next"))
		if jr, ok := jc.(*jobs.JobContext); ok {
			jr.Redact(old, pw)
		}
		for _, rel := range st.Written {
			b, err := os.ReadFile(filepath.Join(st.Snapshot, snapName(rel)))
			if err != nil {
				return err
			}
			if err := s.writeRuntime(rel, b); err != nil {
				return fmt.Errorf("restore %s: %w", rel, err)
			}
		}
		if err := fsutil.WriteSecret(s.secretPath(fileDBPassword), []byte(old)); err != nil {
			return fmt.Errorf("restore %s: %w", fileDBPassword, err)
		}
		jc.Logf("info", "previous password files restored")
		// the role: if the previous password no longer authenticates, set it back with the new one
		code, err := s.psql(ctx, jc, "rbcheck", old, "SELECT 1;\n")
		if err != nil {
			return err
		}
		if code != 0 {
			if pw == "" {
				return errors.New("the previous password no longer authenticates and the new one is unknown")
			}
			sql, err := alterRoleSQL(old)
			if err != nil {
				return err
			}
			c, err := s.psql(ctx, jc, "rbalter", pw, sql)
			if err != nil {
				return err
			}
			if c != 0 {
				return fmt.Errorf("setting the previous password back failed (psql exit code %d)", c)
			}
			jc.Logf("info", "database role password set back to the previous one")
		}
		if st.APIRestarted {
			if err := s.restartAndWait(ctx, jc, "api"); err != nil {
				return err
			}
		}
		if err := s.healthGate(ctx, jc, s.BackupImage()); err != nil {
			return fmt.Errorf("health gate after the rollback: %w", err)
		}
		_ = removeIfExists(s.secretPath(fileDBPassword + ".next"))
		st.Phase = "rolledback"
		return s.saveSecretState(jc.ID(), st)
	})
	if err != nil {
		return nil, &jobs.CodedError{Code: "rollback_failed", Err: fmt.Errorf("%s; the rollback failed too: %v (previous files: agent/state/secret/%s/before)", st.Detail, err, jc.ID())}
	}
	return rolledBack()
}

// ================================================================== secret.status

// SecretStatus answers GET /v1/secrets: key ids (never values), the KEK history and running rotations.
func (s *Service) SecretStatus() map[string]any {
	kek := map[string]any{"currentKid": nil, "nextKid": nil, "history": []any{}, "historySealedWith": nil, "macGraceDays": int(macGrace.Hours() / 24)}
	if k, err := s.readKekFile(fileKek); err == nil {
		kek["currentKid"] = kekKid(k)
	}
	if k, err := s.readKekFile(fileKekNext); err == nil {
		kek["nextKid"] = kekKid(k)
	}
	if h, err := s.readKekHistory(); err == nil {
		var es []any
		for _, e := range h.Entries {
			es = append(es, map[string]any{"kid": e.Kid, "retiredAt": e.RetiredAt})
		}
		if es != nil {
			kek["history"] = es
		}
		if h.SealedWith != "" {
			kek["historySealedWith"] = h.SealedWith
		}
	} else {
		kek["historyProblem"] = err.Error()
	}
	agentKey := map[string]any{"currentId": nil, "nextId": nil}
	if k, err := s.readAgentKey(fileAgentKey); err == nil {
		agentKey["currentId"] = auth.KeyID(k)
	}
	if k, err := s.readAgentKey(fileAgentKeyNext); err == nil {
		agentKey["nextId"] = auth.KeyID(k)
	}
	out := map[string]any{"kek": kek, "agentKey": agentKey, "db": map[string]any{}}
	if s.Engine != nil {
		for _, id := range s.Engine.RunningIDs() {
			j, ok := s.Engine.Store.Get(id)
			if !ok || j.Type != "secret.rotate" {
				continue
			}
			st := s.loadSecretState(id)
			rot := map[string]any{"jobId": id, "phase": "", "startedAt": j.StartedAt}
			if st != nil {
				rot["phase"], rot["oldId"], rot["newId"] = st.Phase, st.OldID, st.NewID
			}
			var p secretRotateParams
			_ = json.Unmarshal(j.Params, &p)
			switch p.Secret {
			case "kek":
				kek["rotation"] = rot
			case "agent":
				agentKey["rotation"] = rot
			case "db":
				out["db"] = map[string]any{"rotation": rot}
			}
		}
	}
	return out
}
