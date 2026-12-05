package jobs

import (
	"context"
	"encoding/json"
	"errors"
	"os"
	"path/filepath"
	"strings"
	"sync"
	"sync/atomic"
	"testing"
	"time"

	"rdlultra.net/agent/internal/problem"
)

type clock struct {
	mu sync.Mutex
	t  time.Time
}

func (c *clock) Now() time.Time { c.mu.Lock(); defer c.mu.Unlock(); return c.t }
func (c *clock) Add(d time.Duration) {
	c.mu.Lock()
	c.t = c.t.Add(d)
	c.mu.Unlock()
}

type env struct {
	dir   string
	clk   *clock
	store *Store
	lock  *LockManager
	eng   *Engine
}

func newEnv(t *testing.T, dir string, ops ...*Op) *env {
	t.Helper()
	if dir == "" {
		dir = t.TempDir()
	}
	clk := &clock{t: time.Date(2026, 11, 5, 14, 30, 0, 0, time.UTC)}
	st, err := OpenStore(dir)
	if err != nil {
		t.Fatal(err)
	}
	lk, err := NewLockManager(dir, 2*time.Hour, clk.Now)
	if err != nil {
		t.Fatal(err)
	}
	e := NewEngine(st, lk, ops, clk.Now)
	e.ArtifactsDir = filepath.Join(dir, "artifacts")
	e.RecoveryRetry = 10 * time.Millisecond
	// Jobs a test starts last (e.g. the final Submit in TestLockHeldAndIdempotency) may still be writing
	// state/log files when the test returns; wait for them before t.TempDir's cleanup removes the directory
	// (cleanups run LIFO, so this one runs first).
	t.Cleanup(func() {
		ctx, cancel := context.WithTimeout(context.Background(), 5*time.Second)
		defer cancel()
		e.Shutdown(ctx)
	})
	return &env{dir, clk, st, lk, e}
}

func waitTerminal(t *testing.T, e *Engine, id string) *Job {
	t.Helper()
	ctx, cancel := context.WithTimeout(context.Background(), 5*time.Second)
	defer cancel()
	for {
		j, _ := e.Store.Get(id)
		if j.State.Terminal() {
			e.Wait(ctx, id)
			j, _ = e.Store.Get(id)
			return j
		}
		select {
		case <-ctx.Done():
			t.Fatalf("job %s did not finish: %s", id, j.State)
		case <-e.Store.Watch(id):
		case <-time.After(20 * time.Millisecond):
		}
	}
}

func req(typ string) SubmitRequest {
	return SubmitRequest{Type: typ, RequestedBy: "user:1", Reason: "test reason", Source: "panel"}
}

func problemCode(err error) string {
	var p *problem.Problem
	if errors.As(err, &p) {
		return p.Code
	}
	return ""
}

func TestSuccessFailureAndLogSequence(t *testing.T) {
	ok := &Op{Type: "t.ok", Kind: "job", Destructive: true, Implemented: true, Run: func(ctx context.Context, jc *JobContext) (any, error) {
		for _, s := range []string{"one", "two"} {
			if err := jc.Step(s, func(context.Context) error { jc.Logf("info", "password=hunter2 in %s", s); return nil }); err != nil {
				return nil, err
			}
		}
		return map[string]int{"n": 2}, nil
	}}
	bad := &Op{Type: "t.bad", Kind: "job", Implemented: true, Run: func(ctx context.Context, jc *JobContext) (any, error) {
		return nil, jc.Step("boom", func(context.Context) error { return &CodedError{Code: "disk_full", Err: errors.New("no space")} })
	}}
	en := newEnv(t, "", ok, bad)
	j, created, err := en.eng.Submit(req("t.ok"))
	if err != nil || !created {
		t.Fatal(err)
	}
	j = waitTerminal(t, en.eng, j.ID)
	if j.State != Succeeded || len(j.Steps) != 2 || j.Steps[1].Status != StepSucceeded || string(j.Result) != `{"n":2}` {
		t.Fatalf("job %+v", j)
	}
	lines, _ := en.store.ReadLogs(j.ID, 0, 0)
	for i, l := range lines {
		if l.Seq != int64(i+1) {
			t.Fatalf("seq gap at %d: %d", i, l.Seq)
		}
		if strings.Contains(l.Msg, "hunter2") {
			t.Fatalf("secret persisted in job log: %s", l.Msg)
		}
	}
	if en.lock.Current() != nil {
		t.Fatal("lock not released")
	}
	j2, _, _ := en.eng.Submit(req("t.bad"))
	j2 = waitTerminal(t, en.eng, j2.ID)
	if j2.State != Failed || j2.Error.Code != "disk_full" || j2.Steps[0].Status != StepFailed {
		t.Fatalf("failed job %+v %+v", j2, j2.Error)
	}
}

func TestValidationAndNotImplemented(t *testing.T) {
	later := &Op{Type: "update.run", Kind: "job", Destructive: true, Phase: "O5"}
	four := &Op{Type: "t.restore", Kind: "job", Destructive: true, FourEyes: true, Implemented: true,
		Run: func(context.Context, *JobContext) (any, error) { return nil, nil }}
	en := newEnv(t, "", later, four)
	if _, _, err := en.eng.Submit(req("update.run")); problemCode(err) != "not_implemented" {
		t.Fatalf("got %v", err)
	}
	if _, _, err := en.eng.Submit(req("nope")); problemCode(err) != "unknown_operation" {
		t.Fatalf("got %v", err)
	}
	r := req("t.restore")
	if _, _, err := en.eng.Submit(r); problemCode(err) != "approval_required" {
		t.Fatalf("got %v", err)
	}
	r.Reason = ""
	mode := "single"
	r.ApprovalMode = &mode
	if _, _, err := en.eng.Submit(r); problemCode(err) != "reason_required" {
		t.Fatalf("got %v", err)
	}
	r = req("t.restore")
	r.RequestedBy = ""
	if _, _, err := en.eng.Submit(r); problemCode(err) != "invalid_params" {
		t.Fatalf("got %v", err)
	}
	r = req("t.restore")
	r.ApprovalMode = &mode
	r.Params = json.RawMessage(`{"x":1}`)
	if _, _, err := en.eng.Submit(r); problemCode(err) != "invalid_params" {
		t.Fatalf("params accepted for a parameterless op: %v", err)
	}
}

func blockingOp(typ string, release chan struct{}, started chan struct{}, ignoreCtx bool) *Op {
	return &Op{Type: typ, Kind: "job", Destructive: true, Implemented: true, Validate: func(p json.RawMessage) (json.RawMessage, error) { return p, nil }, Run: func(ctx context.Context, jc *JobContext) (any, error) {
		return nil, jc.Step("work", func(ctx context.Context) error {
			close(started)
			if ignoreCtx { // simulates a child process that takes time to stop
				<-release
				if ctx.Err() != nil {
					return ErrCancelled
				}
				return nil
			}
			select {
			case <-release:
				return nil
			case <-ctx.Done():
				return ErrCancelled
			}
		})
	}}
}

func TestLockHeldAndIdempotency(t *testing.T) {
	release, started := make(chan struct{}), make(chan struct{})
	en := newEnv(t, "", blockingOp("t.block", release, started, false))
	r := req("t.block")
	r.IdempotencyKey = "k1"
	j1, created, err := en.eng.Submit(r)
	if err != nil || !created {
		t.Fatal(err)
	}
	<-started
	// same key → same job, no second run
	j1b, created, err := en.eng.Submit(r)
	if err != nil || created || j1b.ID != j1.ID {
		t.Fatalf("idempotent replay: %v %v %v", j1b, created, err)
	}
	r2 := r
	r2.Params = json.RawMessage(`{"a":1}`)
	if _, _, err := en.eng.Submit(r2); problemCode(err) != "idempotency_conflict" {
		t.Fatalf("got %v", err)
	}
	// different key → lock held
	r3 := req("t.block")
	_, _, err = en.eng.Submit(r3)
	var p *problem.Problem
	if !errors.As(err, &p) || p.Code != "lock_held" || p.Extensions["lock"].(LockView).JobID != j1.ID {
		t.Fatalf("got %v", err)
	}
	// the holder is named: job id, operation, acquiredAt and requester (top level and inside lock)
	if p.Extensions["jobId"] != j1.ID || p.Extensions["operation"] != "t.block" || p.Extensions["requestedBy"] != "user:1" ||
		p.Extensions["lock"].(LockView).RequestedBy != "user:1" || p.Extensions["acquiredAt"].(time.Time).IsZero() {
		t.Fatalf("lock_held extensions: %+v", p.Extensions)
	}
	close(release)
	waitTerminal(t, en.eng, j1.ID)
	if _, _, err := en.eng.Submit(r3); err != nil {
		t.Fatalf("lock not released: %v", err)
	}
}

func TestCancelReportedOnlyAfterWorkStopped(t *testing.T) {
	release, started := make(chan struct{}), make(chan struct{})
	en := newEnv(t, "", blockingOp("t.slow", release, started, true))
	j, _, _ := en.eng.Submit(req("t.slow"))
	<-started
	if _, err := en.eng.Cancel(j.ID, "user:2", "wrong button"); err != nil {
		t.Fatal(err)
	}
	time.Sleep(50 * time.Millisecond)
	cur, _ := en.store.Get(j.ID)
	if cur.State != Running || cur.Cancel == nil || cur.Cancel.RequestedBy != "user:2" {
		t.Fatalf("job reported %s before its work stopped", cur.State)
	}
	if en.lock.Current() == nil {
		t.Fatal("lock released while the work is still running")
	}
	close(release) // the "process" finally stops
	cur = waitTerminal(t, en.eng, j.ID)
	if cur.State != Cancelled || cur.Steps[0].Status != StepCancelled {
		t.Fatalf("state %s step %s", cur.State, cur.Steps[0].Status)
	}
	if _, err := en.eng.Cancel(j.ID, "user:2", "again"); problemCode(err) != "job_terminal" {
		t.Fatalf("got %v", err)
	}
}

func TestCancelAfterCompletionKeepsRealState(t *testing.T) {
	gate := make(chan struct{})
	op := &Op{Type: "t.race", Kind: "job", Implemented: true, Run: func(ctx context.Context, jc *JobContext) (any, error) {
		err := jc.Step("only", func(context.Context) error { <-gate; return nil }) // finishes regardless of ctx
		return "done", err
	}}
	en := newEnv(t, "", op)
	j, _, _ := en.eng.Submit(req("t.race"))
	time.Sleep(20 * time.Millisecond)
	_, _ = en.eng.Cancel(j.ID, "user:1", "late")
	close(gate)
	if got := waitTerminal(t, en.eng, j.ID); got.State != Succeeded {
		t.Fatalf("state %s", got.State)
	}
}

func TestStaleLockBreakRequiresStalenessAndReason(t *testing.T) {
	release, started := make(chan struct{}), make(chan struct{})
	en := newEnv(t, "", blockingOp("t.hung", release, started, true))
	j, _, _ := en.eng.Submit(req("t.hung"))
	<-started
	if _, err := en.eng.BreakLock("user:9", "it looks stuck to me"); problemCode(err) != "lock_not_stale" {
		t.Fatalf("fresh lock broken: %v", err)
	}
	en.clk.Add(2*time.Hour + time.Minute) // no heartbeat for > staleAfter
	if v := en.lock.Current(); v == nil || !v.Stale {
		t.Fatalf("lock not stale: %+v", v)
	}
	if _, err := en.eng.BreakLock("user:9", "short"); problemCode(err) != "reason_required" {
		t.Fatalf("break without reason: %v", err)
	}
	v, err := en.eng.BreakLock("user:9", "backup hung for two hours, ticket #42")
	if err != nil || v.JobID != j.ID {
		t.Fatalf("break: %v %v", v, err)
	}
	if en.lock.Current() != nil {
		t.Fatal("lock still held")
	}
	hist, _ := os.ReadFile(filepath.Join(en.dir, "lock-history.jsonl"))
	if !strings.Contains(string(hist), "ticket #42") || !strings.Contains(string(hist), j.ID) {
		t.Fatalf("history: %s", hist)
	}
	close(release)
	got := waitTerminal(t, en.eng, j.ID)
	if got.State != Failed || got.Error.Code != "lock_broken" {
		t.Fatalf("hung job ended as %s %+v", got.State, got.Error)
	}
}

func TestBreakWithoutLockIsLockNotHeld(t *testing.T) {
	en := newEnv(t, "")
	_, err := en.eng.BreakLock("user:9", "nothing should be locked now")
	var p *problem.Problem
	if !errors.As(err, &p) || p.Code != "lock_not_held" || p.Status != 404 {
		t.Fatalf("got %v", err)
	}
}

func TestLockHeldNamesRequesterOfOldLockFile(t *testing.T) {
	release, started := make(chan struct{}), make(chan struct{})
	en := newEnv(t, "", blockingOp("t.block", release, started, false))
	r := req("t.block")
	r.RequestedBy = "cli:root"
	j1, _, err := en.eng.Submit(r)
	if err != nil {
		t.Fatal(err)
	}
	<-started
	// simulate a lock.json written by an older agent (no requestedBy): the job record supplies it
	en.lock.mu.Lock()
	en.lock.cur.RequestedBy = ""
	en.lock.mu.Unlock()
	_, _, err = en.eng.Submit(req("t.block"))
	var p *problem.Problem
	if !errors.As(err, &p) || p.Code != "lock_held" || p.Extensions["requestedBy"] != "cli:root" ||
		p.Extensions["lock"].(LockView).RequestedBy != "cli:root" || p.Extensions["jobId"] != j1.ID {
		t.Fatalf("got %v %+v", err, p)
	}
	close(release)
	waitTerminal(t, en.eng, j1.ID)
}

func TestFourEyesWhenParam(t *testing.T) {
	op := &Op{Type: "secret.rotate", FourEyesWhen: "secret=kek"}
	for params, want := range map[string]bool{`{"secret":"kek"}`: true, `{"secret":"db"}`: false, `{}`: false, `null`: false, `{"secret":1}`: false} {
		if got := op.RequiresFourEyes(json.RawMessage(params)); got != want {
			t.Errorf("%s: got %v", params, got)
		}
	}
	if !(&Op{FourEyes: true}).RequiresFourEyes(json.RawMessage(`{}`)) {
		t.Error("FourEyes must always require approval")
	}
	kek := &Op{Type: "t.rotate", Kind: "job", Implemented: true, FourEyesWhen: "secret=kek",
		Validate: func(p json.RawMessage) (json.RawMessage, error) { return p, nil },
		Run:      func(ctx context.Context, jc *JobContext) (any, error) { return nil, nil }}
	en := newEnv(t, "", kek)
	r := req("t.rotate")
	r.Params = json.RawMessage(`{"secret":"kek"}`)
	if _, _, err := en.eng.Submit(r); problemCode(err) != "approval_required" {
		t.Fatalf("kek without approval: %v", err)
	}
	r.Params = json.RawMessage(`{"secret":"db"}`)
	j, _, err := en.eng.Submit(r)
	if err != nil {
		t.Fatalf("db rotation needs no second approver: %v", err)
	}
	waitTerminal(t, en.eng, j.ID)
}

func TestHeartbeatKeepsLockFresh(t *testing.T) {
	en := newEnv(t, "")
	if err := en.lock.Acquire("j-20261105T143000Z-00000001", "t", "user:7"); err != nil {
		t.Fatal(err)
	}
	for i := 0; i < 5; i++ {
		en.clk.Add(time.Hour)
		en.lock.Beat("j-20261105T143000Z-00000001")
	}
	if en.lock.Current().Stale {
		t.Fatal("beating lock reported stale")
	}
	en.lock.Beat("j-20261105T143000Z-ffffffff") // a non-holder cannot keep it alive
	en.clk.Add(3 * time.Hour)
	if !en.lock.Current().Stale {
		t.Fatal("silent lock not stale")
	}
}

// TestCrashMidStepRecovery simulates the agent being killed while a destructive job is inside a step: the job
// file says RUNNING, the lock is held, the log ends with a torn line. A new engine must clean up the job's
// containers, run the op's recovery hook, close the job FAILED/interrupted, release the lock and accept new work.
func TestCrashMidStepRecovery(t *testing.T) {
	dir := t.TempDir()
	var recovered atomic.Int32
	mk := func(release chan struct{}, started chan struct{}) *Op {
		op := blockingOp("t.backup", release, started, false)
		op.Recover = func(ctx context.Context, j *Job, logf func(string, string)) error {
			recovered.Add(1)
			logf("warn", "partial output marked FAILED")
			return nil
		}
		return op
	}
	// --- first life: start and "crash" (abandon the engine without finishing the job)
	rel1, st1 := make(chan struct{}), make(chan struct{})
	en1 := newEnv(t, dir, mk(rel1, st1))
	j, _, err := en1.eng.Submit(req("t.backup"))
	if err != nil {
		t.Fatal(err)
	}
	<-st1
	// torn final log line, as if killed mid-write
	f, _ := os.OpenFile(filepath.Join(dir, "jobs", j.ID+".log.jsonl"), os.O_WRONLY|os.O_APPEND, 0)
	f.WriteString(`{"seq":99,"ts":"2026-`)
	f.Close()
	snapshot, _ := os.ReadFile(filepath.Join(dir, "jobs", j.ID+".json"))
	lockSnap, _ := os.ReadFile(filepath.Join(dir, "lock.json"))

	// --- second life on a copy of the state as it was at the crash
	dir2 := t.TempDir()
	os.MkdirAll(filepath.Join(dir2, "jobs"), 0o700)
	os.WriteFile(filepath.Join(dir2, "jobs", j.ID+".json"), snapshot, 0o600)
	logb, _ := os.ReadFile(filepath.Join(dir, "jobs", j.ID+".log.jsonl"))
	os.WriteFile(filepath.Join(dir2, "jobs", j.ID+".log.jsonl"), logb, 0o600)
	os.WriteFile(filepath.Join(dir2, "lock.json"), lockSnap, 0o600)
	close(rel1)

	var cleanups atomic.Int32
	en2 := newEnv(t, dir2, mk(make(chan struct{}), make(chan struct{})))
	en2.eng.Cleanup = func(ctx context.Context, id string) error {
		if id != j.ID {
			t.Errorf("cleanup for %s", id)
		}
		if cleanups.Add(1) < 3 {
			return errors.New("docker-socket-proxy unreachable") // retried; the job must stay RUNNING meanwhile
		}
		return nil
	}
	if got, _ := en2.store.Get(j.ID); got.State != Running || en2.lock.Current() == nil {
		t.Fatalf("precondition: %s lock=%v", got.State, en2.lock.Current())
	}
	en2.eng.Recover(context.Background())
	got := waitTerminal(t, en2.eng, j.ID)
	if got.State != Failed || got.Error.Code != "interrupted" {
		t.Fatalf("state %s %+v", got.State, got.Error)
	}
	if got.Steps[0].Status != StepFailed || !strings.Contains(got.Steps[0].Detail, "interrupted") {
		t.Fatalf("step %+v", got.Steps[0])
	}
	if cleanups.Load() != 3 || recovered.Load() != 1 {
		t.Fatalf("cleanups=%d recovered=%d", cleanups.Load(), recovered.Load())
	}
	if en2.lock.Current() != nil {
		t.Fatal("lock not released after recovery")
	}
	lines, _ := en2.store.ReadLogs(j.ID, 0, 0)
	for i, l := range lines {
		if l.Seq != int64(i+1) {
			t.Fatalf("sequence broken after torn line: %d at %d", l.Seq, i)
		}
	}
	// new destructive work is accepted
	if _, _, err := en2.eng.Submit(req("t.backup")); err != nil {
		t.Fatalf("new job after recovery: %v", err)
	}
}

func TestRecoveryHonoursEarlierCancelAndRestartsQueued(t *testing.T) {
	dir := t.TempDir()
	en := newEnv(t, dir)
	now := en.clk.Now()
	running := &Job{ID: NewID(now), Type: "t.x", State: Running, Destructive: true, CreatedAt: now, StartedAt: &now,
		Steps: []Step{{Name: "s", Status: StepRunning, StartedAt: &now}}, Cancel: &CancelInfo{RequestedBy: "u", Reason: "r", RequestedAt: now}}
	queued := &Job{ID: NewID(now.Add(time.Second)), Type: "t.q", State: Queued, CreatedAt: now, Steps: []Step{}}
	_ = en.store.Save(running)
	_ = en.store.Save(queued)
	ran := make(chan struct{})
	opQ := &Op{Type: "t.q", Kind: "job", Implemented: true, Run: func(context.Context, *JobContext) (any, error) { close(ran); return nil, nil }}
	opX := &Op{Type: "t.x", Kind: "job", Destructive: true, Implemented: true}
	en2 := newEnv(t, dir, opQ, opX)
	en2.eng.Recover(context.Background())
	<-ran
	if got := waitTerminal(t, en2.eng, running.ID); got.State != Cancelled || got.Steps[0].Status != StepCancelled {
		t.Fatalf("cancelled-then-crashed job: %s", got.State)
	}
	if got := waitTerminal(t, en2.eng, queued.ID); got.State != Succeeded {
		t.Fatalf("queued job: %s", got.State)
	}
}

func TestOrphanLockReleasedAtStart(t *testing.T) {
	dir := t.TempDir()
	en := newEnv(t, dir)
	_ = en.lock.Acquire("j-20261105T143000Z-deadbeef", "t.gone", "")
	en2 := newEnv(t, dir)
	en2.eng.Recover(context.Background())
	if en2.lock.Current() != nil {
		t.Fatal("lock of an unknown job kept")
	}
}

func TestPanicBecomesFailure(t *testing.T) {
	op := &Op{Type: "t.panic", Kind: "job", Destructive: true, Implemented: true, Run: func(context.Context, *JobContext) (any, error) {
		panic("boom")
	}}
	en := newEnv(t, "", op)
	j, _, _ := en.eng.Submit(req("t.panic"))
	if got := waitTerminal(t, en.eng, j.ID); got.State != Failed || got.Error.Code != "internal" {
		t.Fatalf("%s %+v", got.State, got.Error)
	}
	if en.lock.Current() != nil {
		t.Fatal("lock leaked after panic")
	}
}

// An update hands over to the next agent process: the hand-over step must not be recorded as failed; the next
// process closes it with the outcome its Resume hook decides.
func TestHandoverStepClosedByNextAgent(t *testing.T) {
	dir := t.TempDir()
	mk := func() *Op {
		return &Op{Type: "t.update", Kind: "job", Destructive: true, Implemented: true,
			Validate: func(p json.RawMessage) (json.RawMessage, error) { return p, nil },
			Run: func(ctx context.Context, jc *JobContext) (any, error) {
				if err := jc.Step("swap", func(ctx context.Context) error { return nil }); err != nil {
					return nil, err
				}
				return nil, jc.Critical("agent", func(ctx context.Context) error { return ErrHandover })
			},
			Resume: func(ctx context.Context, j *Job, logf func(string, string)) (*Outcome, error) {
				return &Outcome{State: Succeeded, Result: map[string]any{"agentUpdated": true}}, nil
			}}
	}
	en1 := newEnv(t, dir, mk())
	j, _, err := en1.eng.Submit(req("t.update"))
	if err != nil {
		t.Fatal(err)
	}
	ctx, cancel := context.WithTimeout(context.Background(), 5*time.Second)
	defer cancel()
	en1.eng.Wait(ctx, j.ID)
	got, _ := en1.store.Get(j.ID)
	if got.State != Running || len(got.Steps) != 2 || got.Steps[1].Status != StepRunning || en1.lock.Current() == nil {
		t.Fatalf("after hand-over: %s %+v lock=%v", got.State, got.Steps, en1.lock.Current())
	}
	en2 := newEnv(t, dir, mk())
	en2.eng.Recover(context.Background())
	got = waitTerminal(t, en2.eng, j.ID)
	if got.State != Succeeded || got.Steps[1].Status != StepSucceeded || got.Steps[0].Status != StepSucceeded {
		t.Fatalf("after resume: %s %+v", got.State, got.Steps)
	}
	if en2.lock.Current() != nil {
		t.Fatal("lock not released after the resumed job")
	}
}
