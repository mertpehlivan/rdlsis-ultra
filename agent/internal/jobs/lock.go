package jobs

import (
	"encoding/json"
	"errors"
	"fmt"
	"os"
	"path/filepath"
	"strings"
	"sync"
	"time"

	"rdlultra.net/agent/internal/fsutil"
)

// Lock is the single operations lock held by a destructive job.
type Lock struct {
	JobID       string    `json:"jobId"`
	Type        string    `json:"type"`
	AcquiredAt  time.Time `json:"acquiredAt"`
	HeartbeatAt time.Time `json:"heartbeatAt"`
	// RequestedBy is the holder's requester ("user:<uuid>" from the panel, "cli:<user>" on the host); empty in
	// lock files written by agents before 2026-12-04.
	RequestedBy string `json:"requestedBy,omitempty"`
}

// LockView is Lock plus derived staleness.
type LockView struct {
	Lock
	Stale             bool `json:"stale"`
	StaleAfterSeconds int  `json:"staleAfterSeconds"`
}

// ErrLockHeld is returned when another job holds the lock.
type ErrLockHeld struct{ View LockView }

func (e *ErrLockHeld) Error() string {
	return fmt.Sprintf("%s (%s) holds the operations lock", e.View.Type, e.View.JobID)
}

// Errors of Break.
var (
	ErrLockNotStale  = errors.New("lock is not stale")
	ErrNoLock        = errors.New("no lock is held")
	ErrReasonMissing = errors.New("a written reason of at least 10 characters is required")
)

// LockManager persists the lock in lock.json (atomic replace) and keeps a history of breaks.
type LockManager struct {
	dir        string
	staleAfter time.Duration
	now        func() time.Time
	beatEvery  time.Duration

	mu       sync.Mutex
	cur      *Lock
	lastSave time.Time
}

// NewLockManager loads an existing lock from dir.
func NewLockManager(dir string, staleAfter time.Duration, now func() time.Time) (*LockManager, error) {
	m := &LockManager{dir: dir, staleAfter: staleAfter, now: now, beatEvery: 15 * time.Second}
	b, err := os.ReadFile(m.path())
	switch {
	case errors.Is(err, os.ErrNotExist):
	case err != nil:
		return nil, err
	default:
		var l Lock
		if err := json.Unmarshal(b, &l); err != nil {
			return nil, fmt.Errorf("lock.json: %w", err)
		}
		if l.JobID != "" {
			m.cur = &l
		}
	}
	return m, nil
}

func (m *LockManager) path() string { return filepath.Join(m.dir, "lock.json") }

func (m *LockManager) persistLocked() error {
	var b []byte
	if m.cur == nil {
		b = []byte("{}\n")
	} else {
		b, _ = json.MarshalIndent(m.cur, "", "  ")
	}
	m.lastSave = m.now()
	return fsutil.WriteFileAtomic(m.path(), b, 0o600)
}

func (m *LockManager) viewLocked() *LockView {
	if m.cur == nil {
		return nil
	}
	return &LockView{Lock: *m.cur, Stale: m.now().Sub(m.cur.HeartbeatAt) > m.staleAfter, StaleAfterSeconds: int(m.staleAfter.Seconds())}
}

// Current returns the lock (nil if free).
func (m *LockManager) Current() *LockView {
	m.mu.Lock()
	defer m.mu.Unlock()
	return m.viewLocked()
}

// Acquire takes the lock for jobID; a stale lock is NOT taken over implicitly (it must be broken with a reason).
func (m *LockManager) Acquire(jobID, typ, requestedBy string) error {
	m.mu.Lock()
	defer m.mu.Unlock()
	if m.cur != nil && m.cur.JobID != jobID {
		return &ErrLockHeld{View: *m.viewLocked()}
	}
	now := m.now()
	m.cur = &Lock{JobID: jobID, Type: typ, AcquiredAt: now, HeartbeatAt: now, RequestedBy: requestedBy}
	return m.persistLocked()
}

// Beat advances the heartbeat of the holder (persisted at most every beatEvery).
func (m *LockManager) Beat(jobID string) {
	m.mu.Lock()
	defer m.mu.Unlock()
	if m.cur == nil || m.cur.JobID != jobID {
		return
	}
	m.cur.HeartbeatAt = m.now()
	if m.now().Sub(m.lastSave) >= m.beatEvery {
		_ = m.persistLocked()
	}
}

// Release frees the lock if jobID holds it.
func (m *LockManager) Release(jobID string) error {
	m.mu.Lock()
	defer m.mu.Unlock()
	if m.cur == nil || m.cur.JobID != jobID {
		return nil
	}
	m.cur = nil
	return m.persistLocked()
}

// Break removes a stale lock. The reason is mandatory and the break is appended to lock-history.jsonl.
func (m *LockManager) Break(by, reason string) (*LockView, error) {
	m.mu.Lock()
	defer m.mu.Unlock()
	if len(strings.TrimSpace(reason)) < 10 {
		return nil, ErrReasonMissing
	}
	v := m.viewLocked()
	if v == nil {
		return nil, ErrNoLock
	}
	if !v.Stale {
		return v, ErrLockNotStale
	}
	rec, _ := json.Marshal(map[string]any{"event": "lock_broken", "at": m.now(), "by": by, "reason": reason, "lock": v})
	f, err := os.OpenFile(filepath.Join(m.dir, "lock-history.jsonl"), os.O_WRONLY|os.O_CREATE|os.O_APPEND, 0o600)
	if err != nil {
		return nil, err
	}
	err = fsutil.AppendDurable(f, append(rec, '\n'))
	_ = f.Close()
	if err != nil {
		return nil, err
	}
	m.cur = nil
	return v, m.persistLocked()
}
