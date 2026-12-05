package jobs

import (
	"context"
	"errors"
	"fmt"
	"regexp"
	"strings"
	"sync"
)

// Phases records the steps a running tool announces itself (O9: "@@phase <name>" lines on the migration tool's
// output) as job steps: at most one is open at a time; Next closes the open one as succeeded and opens the next,
// Close ends the open one with the outcome of the run. Safe to use from the goroutine that reads the tool's output
// while the job goroutine waits for the container.
type Phases struct {
	jc   *JobContext
	mu   sync.Mutex
	open string
	n    int
}

// MaxPhases bounds the steps one tool run can record.
const MaxPhases = 64

var phaseNameRe = regexp.MustCompile(`^[a-z][a-z0-9_-]{0,39}$`)

// ValidPhaseName reports whether s can be a step name announced by a tool.
func ValidPhaseName(s string) bool { return phaseNameRe.MatchString(s) }

// Phases starts recording tool-announced steps for this job.
func (jc *JobContext) Phases() *Phases { return &Phases{jc: jc} }

// Next closes the open phase (succeeded) and opens name. It returns false (and records nothing) for an invalid
// name or once MaxPhases steps were recorded; announcing the open phase again is a no-op.
func (p *Phases) Next(name string) bool {
	if !ValidPhaseName(name) {
		return false
	}
	p.mu.Lock()
	defer p.mu.Unlock()
	if name == p.open {
		return true
	}
	if p.n >= MaxPhases {
		return false
	}
	p.closeLocked(nil)
	now := p.jc.e.Now()
	if _, err := p.jc.e.Store.Update(p.jc.id, func(j *Job) {
		j.Steps = append(j.Steps, Step{Name: name, Status: StepRunning, StartedAt: &now})
	}); err != nil {
		return false
	}
	p.open = name
	p.n++
	p.jc.e.appendLog(p.jc.id, name, "info", "step "+name+" started")
	return true
}

// Current is the open phase ("" if none).
func (p *Phases) Current() string {
	p.mu.Lock()
	defer p.mu.Unlock()
	return p.open
}

// Logf appends a redacted log line tagged with the open phase.
func (p *Phases) Logf(level, format string, args ...any) {
	p.mu.Lock()
	step := p.open
	p.mu.Unlock()
	p.jc.e.appendLog(p.jc.id, step, level, fmt.Sprintf(format, args...))
}

// Close ends the open phase: succeeded for a nil error, cancelled for a cancellation, failed otherwise.
func (p *Phases) Close(err error) {
	p.mu.Lock()
	defer p.mu.Unlock()
	p.closeLocked(err)
}

func (p *Phases) closeLocked(err error) {
	if p.open == "" {
		return
	}
	name := p.open
	p.open = ""
	status, detail := StepSucceeded, ""
	switch {
	case err == nil:
	case errors.Is(err, ErrCancelled) || errors.Is(err, context.Canceled):
		status, detail = StepCancelled, "cancelled"
	default:
		status, detail = StepFailed, p.jc.e.redactJob(p.jc.id, err.Error())
	}
	end := p.jc.e.Now()
	_, _ = p.jc.e.Store.Update(p.jc.id, func(j *Job) {
		for i := len(j.Steps) - 1; i >= 0; i-- {
			if j.Steps[i].Name == name && j.Steps[i].Status == StepRunning {
				j.Steps[i].Status, j.Steps[i].Detail, j.Steps[i].FinishedAt = status, detail, &end
				break
			}
		}
	})
	level := "info"
	if status != StepSucceeded {
		level = "error"
	}
	p.jc.e.appendLog(p.jc.id, name, level, "step "+name+" "+strings.ToLower(string(status)))
}
