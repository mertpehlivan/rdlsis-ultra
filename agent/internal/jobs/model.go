// Package jobs is the agent's persistent job engine: state machine, durable store, heartbeat lock, cancellation
// that is reported only once work has really stopped, and recovery after an agent restart.
package jobs

import (
	"crypto/rand"
	"encoding/hex"
	"encoding/json"
	"time"
)

// State of a job.
type State string

// Job states (agent-protocol §4).
const (
	Queued     State = "QUEUED"
	Running    State = "RUNNING"
	Succeeded  State = "SUCCEEDED"
	Failed     State = "FAILED"
	Cancelled  State = "CANCELLED"
	RolledBack State = "ROLLED_BACK"
)

// Terminal reports whether s is final.
func (s State) Terminal() bool {
	return s == Succeeded || s == Failed || s == Cancelled || s == RolledBack
}

// StepStatus of a step.
type StepStatus string

// Step statuses.
const (
	StepPending   StepStatus = "PENDING"
	StepRunning   StepStatus = "RUNNING"
	StepSucceeded StepStatus = "SUCCEEDED"
	StepFailed    StepStatus = "FAILED"
	StepSkipped   StepStatus = "SKIPPED"
	StepCancelled StepStatus = "CANCELLED"
)

// Step is one recorded phase of a job.
type Step struct {
	Name       string     `json:"name"`
	Status     StepStatus `json:"status"`
	StartedAt  *time.Time `json:"startedAt"`
	FinishedAt *time.Time `json:"finishedAt"`
	Detail     string     `json:"detail"`
}

// CancelInfo records a cancel request.
type CancelInfo struct {
	RequestedBy string    `json:"requestedBy"`
	Reason      string    `json:"reason"`
	RequestedAt time.Time `json:"requestedAt"`
}

// Error is the terminal error of a job.
type Error struct {
	Code   string `json:"code"`
	Detail string `json:"detail"`
}

// Artifact is a file produced by a job.
type Artifact struct {
	Name   string `json:"name"`
	Size   int64  `json:"size"`
	SHA256 string `json:"sha256"`
}

// Job is the persisted record.
type Job struct {
	ID             string          `json:"id"`
	Type           string          `json:"type"`
	State          State           `json:"state"`
	Destructive    bool            `json:"destructive"`
	Params         json.RawMessage `json:"params"`
	Source         string          `json:"source"`
	RequestedBy    string          `json:"requestedBy"`
	Reason         string          `json:"reason"`
	ApprovedBy     *string         `json:"approvedBy"`
	ApprovalMode   *string         `json:"approvalMode"`
	IdempotencyKey string          `json:"idempotencyKey,omitempty"`
	CreatedAt      time.Time       `json:"createdAt"`
	StartedAt      *time.Time      `json:"startedAt"`
	FinishedAt     *time.Time      `json:"finishedAt"`
	Steps          []Step          `json:"steps"`
	LastSeq        int64           `json:"lastSeq"`
	Cancel         *CancelInfo     `json:"cancel"`
	Result         json.RawMessage `json:"result"`
	Error          *Error          `json:"error"`
	Artifact       *Artifact       `json:"artifact"`
}

func (j *Job) clone() *Job {
	c := *j
	c.Steps = append([]Step(nil), j.Steps...)
	if j.Cancel != nil {
		cc := *j.Cancel
		c.Cancel = &cc
	}
	if j.Error != nil {
		e := *j.Error
		c.Error = &e
	}
	if j.Artifact != nil {
		a := *j.Artifact
		c.Artifact = &a
	}
	return &c
}

// LogLine is one job log entry.
type LogLine struct {
	Seq   int64     `json:"seq"`
	TS    time.Time `json:"ts"`
	Level string    `json:"level"`
	Step  string    `json:"step,omitempty"`
	Msg   string    `json:"msg"`
}

// NewID returns a time-sortable job id: j-20261105T143000Z-1a2b3c4d.
func NewID(now time.Time) string {
	var b [4]byte
	_, _ = rand.Read(b[:])
	return "j-" + now.UTC().Format("20060102T150405Z") + "-" + hex.EncodeToString(b[:])
}

func ptr[T any](v T) *T { return &v }
