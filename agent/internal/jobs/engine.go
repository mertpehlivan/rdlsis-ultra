package jobs

import (
	"bytes"
	"context"
	"encoding/json"
	"errors"
	"fmt"
	"log/slog"
	"net/http"
	"os"
	"path/filepath"
	"sort"
	"strings"
	"sync"
	"time"

	"rdlultra.net/agent/internal/fsutil"
	"rdlultra.net/agent/internal/problem"
	"rdlultra.net/agent/internal/redact"
)

// Op describes one operation of the closed list.
type Op struct {
	Type        string `json:"type"`
	Kind        string `json:"kind"` // job | query | stream
	Destructive bool   `json:"destructive"`
	FourEyes    bool   `json:"fourEyes"`
	// FourEyesWhen makes the operation four-eyes only for one parameter value ("param=value", e.g. "secret=kek"
	// for secret.rotate); FourEyes stays false for such operations.
	FourEyesWhen string `json:"fourEyesWhen,omitempty"`
	Implemented  bool   `json:"implemented"`
	Phase        string `json:"phase"`

	// Validate checks and normalises params (nil = params must be an empty object).
	Validate func(params json.RawMessage) (json.RawMessage, error) `json:"-"`
	// Run executes the job. It must return only once all work it started has stopped.
	Run func(ctx context.Context, jc *JobContext) (any, error) `json:"-"`
	// Recover cleans up after an agent restart interrupted the job (e.g. mark a partial backup FAILED).
	Recover func(ctx context.Context, j *Job, logf func(level, msg string)) error `json:"-"`
	// Resume decides the outcome of a job interrupted by an agent restart instead of the default FAILED/interrupted
	// (called after Cleanup, retried like Recover while it returns an error). An update (O5) uses it to roll an
	// interrupted update back, or to complete it after the agent handed over to its new version.
	Resume func(ctx context.Context, j *Job, logf func(level, msg string)) (*Outcome, error) `json:"-"`
	// AcceptsSecrets allows a submission to carry "secrets" (e.g. offsite credentials). They live only in memory
	// for the duration of the run: never persisted, never returned, and redacted from every log line of the job.
	AcceptsSecrets bool `json:"-"`
	// ValidateSecrets checks the secrets object (nil = any JSON object).
	ValidateSecrets func(secrets json.RawMessage) error `json:"-"`
	// CLIOnly: the operation is accepted only from the host CLI's unix socket (source "cli"), never from the panel
	// path (admin.reset_mfa, O7: the break-glass path for a locked-out administrator).
	CLIOnly bool `json:"cliOnly,omitempty"`
}

// ApprovalBreakGlass is the approval mode of a four-eyes operation started with the host CLI (root on the host,
// typed confirmation): only accepted from the unix socket (source "cli"), recorded and audited as break-glass.
const ApprovalBreakGlass = "break-glass"

// Outcome is the final state Resume chose for an interrupted job.
type Outcome struct {
	State  State
	Result any
	Error  *Error
}

// Sentinel errors returned by Run.
var (
	ErrCancelled  = errors.New("cancelled")
	errLockBroken = errors.New("lock broken")
	// ErrHandover: the agent is being replaced while the job waits for it (update.run, O5). The job is left RUNNING
	// with its lock and state; the next agent process finishes it through the operation's Resume hook.
	ErrHandover = errors.New("handed over to the next agent process")
)

// CodedError lets an operation choose the job error code.
type CodedError struct {
	Code string
	Err  error
}

func (e *CodedError) Error() string { return e.Err.Error() }
func (e *CodedError) Unwrap() error { return e.Err }

// RolledBackError marks a failure whose compensation restored the previous state.
type RolledBackError struct{ Err error }

func (e *RolledBackError) Error() string { return "rolled back: " + e.Err.Error() }
func (e *RolledBackError) Unwrap() error { return e.Err }

// Engine runs jobs.
type Engine struct {
	Store        *Store
	Lock         *LockManager
	Now          func() time.Time
	ArtifactsDir string
	// Cleanup stops and removes everything a job started outside the agent process (labelled containers).
	// It must return nil only once nothing of the job is running anymore.
	Cleanup       func(ctx context.Context, jobID string) error
	RecoveryRetry time.Duration

	ops map[string]*Op

	mu       sync.Mutex
	running  map[string]*runHandle
	secrets  map[string]json.RawMessage // job id → secrets of a running job (memory only)
	literals map[string][]string        // job id → secret values redacted from its log lines
	closing  bool
	wg       sync.WaitGroup
}

type runHandle struct {
	cancel     context.CancelCauseFunc
	done       chan struct{}
	lockBroken bool
}

// NewEngine creates an engine for the given operations.
func NewEngine(store *Store, lock *LockManager, ops []*Op, now func() time.Time) *Engine {
	e := &Engine{Store: store, Lock: lock, Now: now, ops: map[string]*Op{}, running: map[string]*runHandle{},
		secrets: map[string]json.RawMessage{}, literals: map[string][]string{}, RecoveryRetry: 30 * time.Second}
	for _, op := range ops {
		e.ops[op.Type] = op
	}
	return e
}

// Op returns an operation definition.
func (e *Engine) Op(t string) (*Op, bool) { op, ok := e.ops[t]; return op, ok }

// Catalog lists all operations sorted by type.
func (e *Engine) Catalog() []*Op {
	out := make([]*Op, 0, len(e.ops))
	for _, op := range e.ops {
		out = append(out, op)
	}
	sort.Slice(out, func(i, j int) bool { return out[i].Type < out[j].Type })
	return out
}

// SubmitRequest is a job submission.
type SubmitRequest struct {
	Type         string          `json:"type"`
	Params       json.RawMessage `json:"params"`
	RequestedBy  string          `json:"requestedBy"`
	Reason       string          `json:"reason"`
	ApprovedBy   *string         `json:"approvedBy"`
	ApprovalMode *string         `json:"approvalMode"`
	// Secrets: only for operations with AcceptsSecrets; kept in memory for the run, never persisted or echoed.
	Secrets        json.RawMessage `json:"secrets,omitempty"`
	Source         string          `json:"-"`
	IdempotencyKey string          `json:"-"`
}

func compact(raw json.RawMessage) string {
	if len(bytes.TrimSpace(raw)) == 0 {
		return "{}"
	}
	var b bytes.Buffer
	if json.Compact(&b, raw) != nil {
		return string(raw)
	}
	return b.String()
}

// Submit validates and starts a job. created=false means an idempotent replay of an existing job.
func (e *Engine) Submit(req SubmitRequest) (job *Job, created bool, err error) {
	op, ok := e.ops[req.Type]
	if !ok || op.Kind != "job" {
		return nil, false, problem.BadRequest("unknown_operation", fmt.Sprintf("unknown job type %q", req.Type))
	}
	if !op.Implemented {
		return nil, false, problem.NotImplemented(op.Type, op.Phase)
	}
	if req.RequestedBy = strings.TrimSpace(req.RequestedBy); req.RequestedBy == "" || len(req.RequestedBy) > 200 {
		return nil, false, problem.BadRequest("invalid_params", "requestedBy is required (≤ 200 chars)").
			With("errors", []map[string]string{{"field": "requestedBy", "message": "required"}})
	}
	req.Reason = strings.TrimSpace(req.Reason)
	if len(req.Reason) > 1000 {
		return nil, false, problem.BadRequest("invalid_params", "reason is longer than 1000 chars")
	}
	if op.Destructive && len([]rune(req.Reason)) < 5 {
		return nil, false, problem.Unprocessable("reason_required", "destructive operations need a written reason (≥ 5 chars)")
	}
	if req.ApprovalMode != nil && *req.ApprovalMode != "four-eyes" && *req.ApprovalMode != "single" &&
		!(*req.ApprovalMode == ApprovalBreakGlass && req.Source == "cli") {
		return nil, false, problem.BadRequest("invalid_params", "approvalMode must be four-eyes or single (break-glass only from the host CLI)")
	}
	if op.CLIOnly && req.Source != "cli" {
		return nil, false, problem.New(http.StatusForbidden, "cli_only", "Host CLI only",
			op.Type+" is available only through the host CLI (ultra) on the server")
	}
	params := json.RawMessage(compact(req.Params))
	if op.Validate != nil {
		if params, err = op.Validate(params); err != nil {
			return nil, false, problem.BadRequest("invalid_params", err.Error())
		}
	} else if string(params) != "{}" && string(params) != "null" {
		return nil, false, problem.BadRequest("invalid_params", "this operation takes no parameters")
	}
	secrets := bytes.TrimSpace(req.Secrets)
	if len(secrets) > 0 && string(secrets) != "null" {
		if !op.AcceptsSecrets {
			return nil, false, problem.BadRequest("invalid_params", "this operation takes no secrets")
		}
		var obj map[string]any
		if json.Unmarshal(secrets, &obj) != nil {
			return nil, false, problem.BadRequest("invalid_params", "secrets must be a JSON object")
		}
		if op.ValidateSecrets != nil {
			if err := op.ValidateSecrets(secrets); err != nil {
				return nil, false, problem.BadRequest("invalid_params", err.Error())
			}
		}
	} else {
		secrets = nil
	}
	if op.RequiresFourEyes(params) && req.ApprovedBy == nil && req.ApprovalMode == nil {
		return nil, false, problem.Unprocessable("approval_required", "four-eyes operation without approvedBy/approvalMode")
	}

	e.mu.Lock()
	defer e.mu.Unlock()
	if e.closing {
		return nil, false, problem.New(http.StatusServiceUnavailable, "shutting_down", "Agent is shutting down", "retry shortly")
	}
	now := e.Now()
	if k := req.IdempotencyKey; k != "" {
		if len(k) > 100 {
			return nil, false, problem.BadRequest("bad_request", "Idempotency-Key longer than 100 chars")
		}
		for _, j := range e.Store.List(Filter{}) {
			if j.IdempotencyKey == k && now.Sub(j.CreatedAt) < 24*time.Hour {
				if j.Type != req.Type || compact(j.Params) != compact(params) {
					return nil, false, problem.Conflict("idempotency_conflict", "Idempotency-Key reused for a different request")
				}
				return j, false, nil
			}
		}
	}
	j := &Job{
		ID: NewID(now), Type: req.Type, State: Queued, Destructive: op.Destructive, Params: params,
		Source: req.Source, RequestedBy: req.RequestedBy, Reason: req.Reason, ApprovedBy: req.ApprovedBy,
		ApprovalMode: req.ApprovalMode, IdempotencyKey: req.IdempotencyKey, CreatedAt: now, Steps: []Step{},
	}
	if op.Destructive {
		if err := e.Lock.Acquire(j.ID, j.Type, j.RequestedBy); err != nil {
			var held *ErrLockHeld
			if errors.As(err, &held) {
				return nil, false, e.lockHeldProblem(held)
			}
			return nil, false, problem.Internal("lock: " + err.Error())
		}
	}
	if err := e.Store.Save(j); err != nil {
		if op.Destructive {
			_ = e.Lock.Release(j.ID)
		}
		return nil, false, problem.Internal("persist job: " + err.Error())
	}
	if secrets != nil {
		e.secrets[j.ID] = append(json.RawMessage(nil), secrets...)
		e.literals[j.ID] = secretValues(secrets)
	}
	e.startLocked(j, op)
	got, _ := e.Store.Get(j.ID)
	return got, true, nil
}

// RequiresFourEyes reports whether a submission with these (validated) params needs approvedBy/approvalMode:
// always for FourEyes operations, and for FourEyesWhen operations when the named parameter has that value.
func (op *Op) RequiresFourEyes(params json.RawMessage) bool {
	if op.FourEyes {
		return true
	}
	k, v, ok := strings.Cut(op.FourEyesWhen, "=")
	if !ok {
		return false
	}
	var m map[string]any
	if json.Unmarshal(params, &m) != nil {
		return false
	}
	got, isString := m[k].(string)
	return isString && got == v
}

// lockHeldProblem is 409 lock_held with the holder (agent-protocol §3): the lock (job id, operation type,
// acquiredAt, heartbeatAt, requestedBy, stale) plus the same facts as top-level members for simple clients.
func (e *Engine) lockHeldProblem(held *ErrLockHeld) *problem.Problem {
	v := held.View
	if v.RequestedBy == "" { // lock written by an older agent: the holder's job record knows the requester
		if j, ok := e.Store.Get(v.JobID); ok {
			v.RequestedBy = j.RequestedBy
		}
	}
	p := problem.Conflict("lock_held", held.Error()).With("lock", v).
		With("jobId", v.JobID).With("operation", v.Type).With("acquiredAt", v.AcquiredAt)
	if v.RequestedBy != "" {
		p = p.With("requestedBy", v.RequestedBy)
	}
	return p
}

func (e *Engine) startLocked(j *Job, op *Op) {
	ctx, cancel := context.WithCancelCause(context.Background())
	h := &runHandle{cancel: cancel, done: make(chan struct{})}
	e.running[j.ID] = h
	e.wg.Add(1)
	go func() {
		defer e.wg.Done()
		defer close(h.done)
		e.run(ctx, j.ID, op, h)
	}()
}

func (e *Engine) run(ctx context.Context, id string, op *Op, h *runHandle) {
	j, err := e.Store.Update(id, func(j *Job) { j.State = Running; j.StartedAt = ptr(e.Now()) })
	if err != nil {
		slog.Error("job start", "job", id, "err", err)
		return
	}
	jc := &JobContext{e: e, id: id, ctx: ctx, params: j.Params}
	jc.Logf("info", "%s started by %s (%s)", j.Type, j.RequestedBy, j.Source)
	result, runErr := func() (res any, err error) {
		defer func() {
			if r := recover(); r != nil {
				err = &CodedError{Code: "internal", Err: fmt.Errorf("panic: %v", r)}
			}
		}()
		return op.Run(ctx, jc)
	}()
	e.finish(id, h, result, runErr)
}

func (e *Engine) finish(id string, h *runHandle, result any, runErr error) {
	if errors.Is(runErr, ErrHandover) {
		e.appendLog(id, "", "warn", "agent stopping during the hand-over; the next agent process completes this job")
		e.Store.CloseLog(id)
		e.mu.Lock()
		delete(e.running, id)
		delete(e.secrets, id)
		delete(e.literals, id)
		e.mu.Unlock()
		return
	}
	e.mu.Lock()
	lockBroken := h != nil && h.lockBroken
	e.mu.Unlock()
	var resJSON json.RawMessage
	if result != nil {
		resJSON, _ = json.Marshal(result)
	}
	j, _ := e.Store.Update(id, func(j *Job) {
		now := e.Now()
		j.FinishedAt = &now
		j.Result = resJSON
		cancelled := j.Cancel != nil && (errors.Is(runErr, ErrCancelled) || errors.Is(runErr, context.Canceled))
		var rb *RolledBackError
		var ce *CodedError
		switch {
		case runErr == nil:
			j.State = Succeeded
		case lockBroken:
			j.State = Failed
			j.Error = &Error{Code: "lock_broken", Detail: "the operations lock was broken while this job was hung"}
		case cancelled:
			j.State = Cancelled
		case errors.As(runErr, &rb):
			j.State = RolledBack
			j.Error = &Error{Code: "rolled_back", Detail: e.redactJob(id, rb.Err.Error())}
		case errors.As(runErr, &ce):
			j.State = Failed
			j.Error = &Error{Code: ce.Code, Detail: e.redactJob(id, ce.Err.Error())}
		default:
			j.State = Failed
			j.Error = &Error{Code: "failed", Detail: e.redactJob(id, runErr.Error())}
		}
		for i := range j.Steps {
			if j.Steps[i].Status == StepRunning || j.Steps[i].Status == StepPending {
				j.Steps[i].FinishedAt = &now
				if j.State == Cancelled {
					j.Steps[i].Status = StepCancelled
				} else {
					j.Steps[i].Status = StepFailed
				}
			}
		}
	})
	if j != nil {
		msg := "finished: " + string(j.State)
		if j.Error != nil {
			msg += " (" + j.Error.Code + ": " + j.Error.Detail + ")"
		}
		e.appendLog(id, "", levelFor(j.State), msg)
	}
	_ = e.Lock.Release(id)
	e.Store.CloseLog(id)
	e.mu.Lock()
	delete(e.running, id)
	delete(e.secrets, id)
	delete(e.literals, id)
	e.mu.Unlock()
}

// redactJob applies the job's secret literals and the pattern rules.
func (e *Engine) redactJob(id, msg string) string {
	e.mu.Lock()
	lits := e.literals[id]
	e.mu.Unlock()
	return redact.Line(redact.Literals(msg, lits))
}

// secretValues collects every string value of a secrets object (and, for multi-line values such as PEM keys, each
// non-trivial line), so none of them can appear in a log line.
func secretValues(raw json.RawMessage) []string {
	var m map[string]any
	if json.Unmarshal(raw, &m) != nil {
		return nil
	}
	var out []string
	for _, v := range m {
		s, ok := v.(string)
		if !ok || s == "" {
			continue
		}
		out = append(out, s)
		if strings.Contains(s, "\n") {
			for _, l := range strings.Split(strings.ReplaceAll(s, "\r", ""), "\n") {
				if l = strings.TrimSpace(l); len(l) >= 8 {
					out = append(out, l)
				}
			}
		}
	}
	return out
}

func levelFor(s State) string {
	if s == Succeeded {
		return "info"
	}
	return "error"
}

func (e *Engine) appendLog(id, step, level, msg string) {
	if _, err := e.Store.AppendLog(id, LogLine{TS: e.Now(), Level: level, Step: step, Msg: e.redactJob(id, msg)}); err != nil {
		slog.Error("job log append", "job", id, "err", err)
	}
	e.Lock.Beat(id)
}

// Cancel records a cancel request and signals the job. The job keeps RUNNING until its work has stopped.
func (e *Engine) Cancel(id, by, reason string) (*Job, error) {
	if strings.TrimSpace(by) == "" {
		return nil, problem.BadRequest("invalid_params", "requestedBy is required")
	}
	e.mu.Lock()
	h := e.running[id]
	e.mu.Unlock()
	j, ok := e.Store.Get(id)
	if !ok {
		return nil, problem.NotFound("job " + id)
	}
	if j.State.Terminal() {
		return nil, problem.Conflict("job_terminal", "job already finished: "+string(j.State))
	}
	j, err := e.Store.Update(id, func(j *Job) {
		if j.Cancel == nil {
			j.Cancel = &CancelInfo{RequestedBy: by, Reason: reason, RequestedAt: e.Now()}
		}
	})
	if err != nil {
		return nil, problem.Internal(err.Error())
	}
	e.appendLog(id, "", "warn", "cancel requested by "+by+": "+reason)
	if h != nil {
		h.cancel(ErrCancelled)
	}
	return j, nil
}

// BreakLock breaks a stale lock and cancels the hung holder.
func (e *Engine) BreakLock(by, reason string) (*LockView, error) {
	v, err := e.Lock.Break(by, reason)
	switch {
	case errors.Is(err, ErrReasonMissing):
		return nil, problem.Unprocessable("reason_required", err.Error())
	case errors.Is(err, ErrNoLock):
		return nil, problem.New(http.StatusNotFound, "lock_not_held", "No lock is held", "no operations lock is held")
	case errors.Is(err, ErrLockNotStale):
		return nil, problem.Conflict("lock_not_stale", "the lock holder is still making progress").With("lock", v)
	case err != nil:
		return nil, problem.Internal(err.Error())
	}
	e.mu.Lock()
	h := e.running[v.JobID]
	if h != nil {
		h.lockBroken = true
	}
	e.mu.Unlock()
	if h != nil {
		e.appendLog(v.JobID, "", "error", "operations lock broken by "+by+": "+reason)
		h.cancel(errLockBroken)
	}
	return v, nil
}

// Wait blocks until job id is no longer running in this process (test helper and CLI support).
func (e *Engine) Wait(ctx context.Context, id string) {
	e.mu.Lock()
	h := e.running[id]
	e.mu.Unlock()
	if h == nil {
		return
	}
	select {
	case <-h.done:
	case <-ctx.Done():
	}
}

// RunningIDs lists jobs currently executing.
func (e *Engine) RunningIDs() []string {
	e.mu.Lock()
	defer e.mu.Unlock()
	out := make([]string, 0, len(e.running))
	for id := range e.running {
		out = append(out, id)
	}
	sort.Strings(out)
	return out
}

// Recover is called once at start: interrupted RUNNING jobs are cleaned up and closed, QUEUED jobs are started,
// and a lock whose holder is not active is released. Cleanup that fails (e.g. Docker unreachable) is retried in
// the background; until it succeeds the job stays RUNNING and keeps the lock, because we cannot prove its work stopped.
func (e *Engine) Recover(ctx context.Context) {
	for _, j := range e.Store.List(Filter{}) {
		switch j.State {
		case Running:
			e.mu.Lock()
			e.running[j.ID] = &runHandle{cancel: func(error) {}, done: make(chan struct{})}
			e.mu.Unlock()
			e.wg.Add(1)
			go func(j *Job) {
				defer e.wg.Done()
				e.recoverInterrupted(ctx, j)
			}(j)
		case Queued:
			op, ok := e.ops[j.Type]
			if !ok || !op.Implemented {
				e.closeInterrupted(j.ID, Failed, &Error{Code: "unknown_operation", Detail: "operation not available in this agent version"})
				continue
			}
			if op.Destructive {
				if err := e.Lock.Acquire(j.ID, j.Type, j.RequestedBy); err != nil {
					e.closeInterrupted(j.ID, Failed, &Error{Code: "lock_held", Detail: err.Error()})
					continue
				}
			}
			e.mu.Lock()
			e.startLocked(j, op)
			e.mu.Unlock()
		}
	}
	if v := e.Lock.Current(); v != nil {
		j, ok := e.Store.Get(v.JobID)
		if !ok || j.State.Terminal() {
			slog.Warn("releasing orphaned operations lock", "job", v.JobID)
			_ = e.Lock.Release(v.JobID)
		}
	}
}

func (e *Engine) recoverInterrupted(ctx context.Context, j *Job) {
	defer func() {
		e.mu.Lock()
		if h := e.running[j.ID]; h != nil {
			close(h.done)
		}
		delete(e.running, j.ID)
		e.mu.Unlock()
	}()
	e.appendLog(j.ID, "", "warn", "agent restarted while this job was running; recovering")
	retry := e.RecoveryRetry
	var out *Outcome
	for attempt := 1; ; attempt++ {
		var err error
		out, err = e.recoverOnce(ctx, j)
		if err == nil {
			break
		}
		e.appendLog(j.ID, "", "error", fmt.Sprintf("recovery attempt %d failed (job stays RUNNING until its work is confirmed stopped): %v", attempt, err))
		select {
		case <-ctx.Done():
			return
		case <-time.After(retry):
		}
	}
	if out != nil {
		var res json.RawMessage
		if out.Result != nil {
			res, _ = json.Marshal(out.Result)
		}
		e.closeWith(j.ID, out.State, out.Error, res)
		_ = e.Lock.Release(j.ID)
		return
	}
	state := Failed
	jerr := &Error{Code: "interrupted", Detail: "the agent restarted during the job; partial work was cleaned up"}
	if j.Cancel != nil {
		state, jerr = Cancelled, nil
	}
	e.closeInterrupted(j.ID, state, jerr)
	_ = e.Lock.Release(j.ID)
}

func (e *Engine) recoverOnce(ctx context.Context, j *Job) (*Outcome, error) {
	if e.Cleanup != nil {
		if err := e.Cleanup(ctx, j.ID); err != nil {
			return nil, fmt.Errorf("cleanup: %w", err)
		}
	}
	op, ok := e.ops[j.Type]
	logf := func(level, msg string) { e.appendLog(j.ID, "recover", level, msg) }
	if ok && op.Recover != nil {
		if err := op.Recover(ctx, j, logf); err != nil {
			return nil, err
		}
	}
	if ok && op.Resume != nil {
		return op.Resume(ctx, j, logf)
	}
	return nil, nil
}

func (e *Engine) closeInterrupted(id string, state State, jerr *Error) {
	e.closeWith(id, state, jerr, nil)
}

// closeWith ends a recovered job; steps left running take the outcome (succeeded, cancelled or failed).
func (e *Engine) closeWith(id string, state State, jerr *Error, result json.RawMessage) {
	_, _ = e.Store.Update(id, func(j *Job) {
		now := e.Now()
		j.State, j.Error, j.FinishedAt = state, jerr, &now
		if result != nil {
			j.Result = result
		}
		for i := range j.Steps {
			if j.Steps[i].Status == StepRunning || j.Steps[i].Status == StepPending {
				j.Steps[i].FinishedAt = &now
				switch state {
				case Succeeded:
					j.Steps[i].Status = StepSucceeded
					j.Steps[i].Detail = "completed after an agent restart"
				case Cancelled:
					j.Steps[i].Status = StepCancelled
					j.Steps[i].Detail = "interrupted: agent restarted"
				default:
					j.Steps[i].Status = StepFailed
					j.Steps[i].Detail = "interrupted: agent restarted"
				}
			}
		}
	})
	msg := "finished: " + string(state)
	if jerr != nil {
		msg += " (" + jerr.Code + ": " + e.redactJob(id, jerr.Detail) + ")"
	}
	e.appendLog(id, "", levelFor(state), msg+" (recovered after agent restart)")
	e.Store.CloseLog(id)
}

// Closing reports whether the agent is shutting down.
func (e *Engine) Closing() bool {
	e.mu.Lock()
	defer e.mu.Unlock()
	return e.closing
}

// Shutdown stops accepting jobs and waits for running ones until ctx expires (they are recovered on next start).
func (e *Engine) Shutdown(ctx context.Context) {
	e.mu.Lock()
	e.closing = true
	e.mu.Unlock()
	done := make(chan struct{})
	go func() { e.wg.Wait(); close(done) }()
	select {
	case <-done:
	case <-ctx.Done():
	}
}

// JobContext is handed to Op.Run.
type JobContext struct {
	e      *Engine
	id     string
	ctx    context.Context
	params json.RawMessage
	step   string
}

// ID of the job.
func (jc *JobContext) ID() string { return jc.id }

// Params decodes the job parameters.
func (jc *JobContext) Params(v any) error { return json.Unmarshal(jc.params, v) }

// Logf appends a redacted log line (and beats the lock).
func (jc *JobContext) Logf(level, format string, args ...any) {
	jc.e.appendLog(jc.id, jc.step, level, fmt.Sprintf(format, args...))
}

// ErrNoSecrets: the job was submitted without secrets, or they were lost (agent restart: secrets are never persisted).
var ErrNoSecrets = errors.New("job secrets not available")

// Secrets decodes the job's in-memory secrets.
func (jc *JobContext) Secrets(v any) error {
	jc.e.mu.Lock()
	raw, ok := jc.e.secrets[jc.id]
	jc.e.mu.Unlock()
	if !ok {
		return ErrNoSecrets
	}
	return json.Unmarshal(raw, v)
}

// Redact adds values that must never appear in this job's log lines or error detail.
func (jc *JobContext) Redact(values ...string) {
	jc.e.mu.Lock()
	jc.e.literals[jc.id] = append(jc.e.literals[jc.id], values...)
	jc.e.mu.Unlock()
}

// Beat signals progress during long silent waits.
func (jc *JobContext) Beat() { jc.e.Lock.Beat(jc.id) }

// CancelRequested reports whether a cancel was requested.
func (jc *JobContext) CancelRequested() bool { return jc.ctx.Err() != nil }

// Step runs fn as a recorded step. fn must return only when the work it started has stopped. A cancel requested
// before the step starts skips it with ErrCancelled.
func (jc *JobContext) Step(name string, fn func(ctx context.Context) error) error {
	return jc.step0(name, jc.ctx, fn)
}

// Skip records a step that was not needed (status SKIPPED with the reason as detail).
func (jc *JobContext) Skip(name, detail string) {
	now := jc.e.Now()
	_, _ = jc.e.Store.Update(jc.id, func(j *Job) {
		j.Steps = append(j.Steps, Step{Name: name, Status: StepSkipped, StartedAt: &now, FinishedAt: &now, Detail: detail})
	})
	jc.Logf("info", "step %s skipped: %s", name, detail)
}

// Critical runs a step that ignores cancellation (it completes; the cancel takes effect afterwards).
func (jc *JobContext) Critical(name string, fn func(ctx context.Context) error) error {
	return jc.step0(name, context.WithoutCancel(jc.ctx), fn)
}

func (jc *JobContext) step0(name string, ctx context.Context, fn func(ctx context.Context) error) error {
	if jc.ctx.Err() != nil {
		return ErrCancelled
	}
	now := jc.e.Now()
	if _, err := jc.e.Store.Update(jc.id, func(j *Job) {
		j.Steps = append(j.Steps, Step{Name: name, Status: StepRunning, StartedAt: &now})
	}); err != nil {
		return err
	}
	jc.step = name
	jc.Logf("info", "step %s started", name)
	err := fn(ctx)
	status, detail := StepSucceeded, ""
	switch {
	case err == nil:
	case errors.Is(err, ErrHandover):
		// the step stays RUNNING: the next agent process closes it with the job's outcome (Resume)
		jc.Logf("info", "step %s handed over to the next agent process", name)
		jc.step = ""
		return err
	case jc.ctx.Err() != nil && (errors.Is(err, context.Canceled) || errors.Is(err, ErrCancelled)):
		// only an explicit "I have stopped" from the step counts as cancelled; any other error stays a failure
		status, detail = StepCancelled, "cancelled"
		err = ErrCancelled
	default:
		status, detail = StepFailed, jc.e.redactJob(jc.id, err.Error())
	}
	end := jc.e.Now()
	_, _ = jc.e.Store.Update(jc.id, func(j *Job) {
		for i := len(j.Steps) - 1; i >= 0; i-- {
			if j.Steps[i].Name == name && j.Steps[i].Status == StepRunning {
				j.Steps[i].Status, j.Steps[i].Detail, j.Steps[i].FinishedAt = status, detail, &end
				break
			}
		}
	})
	jc.Logf(map[bool]string{true: "info", false: "error"}[status == StepSucceeded], "step %s %s", name, strings.ToLower(string(status)))
	jc.step = ""
	return err
}

// ArtifactDir returns (and creates, 0700) the job's artifact directory.
func (jc *JobContext) ArtifactDir() (string, error) {
	d := filepath.Join(jc.e.ArtifactsDir, jc.id)
	return d, fsutil.MkdirPrivate(d, 0o700)
}

// SetArtifact records the produced file.
func (jc *JobContext) SetArtifact(a Artifact) error {
	_, err := jc.e.Store.Update(jc.id, func(j *Job) { j.Artifact = &a })
	return err
}

// ArtifactPath resolves the artifact file of a job.
func (e *Engine) ArtifactPath(j *Job) (string, error) {
	if j.Artifact == nil {
		return "", os.ErrNotExist
	}
	return fsutil.SafeJoin(filepath.Join(e.ArtifactsDir, j.ID), j.Artifact.Name)
}
