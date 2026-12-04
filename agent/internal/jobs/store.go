package jobs

import (
	"bufio"
	"encoding/json"
	"errors"
	"fmt"
	"os"
	"path/filepath"
	"regexp"
	"sort"
	"strings"
	"sync"
	"time"

	"rdlultra.net/agent/internal/fsutil"
)

var idRe = regexp.MustCompile(`^j-[0-9]{8}T[0-9]{6}Z-[0-9a-f]{8}$`)

// ValidID reports whether s is a well-formed job id (also used to reject path tricks).
func ValidID(s string) bool { return idRe.MatchString(s) }

// Store persists jobs as one JSON document per job (atomic replace) plus an append-only JSON-lines log
// (fsync per line). The log file is the source of truth for sequence numbers.
type Store struct {
	dir string

	mu       sync.Mutex
	jobs     map[string]*Job
	logs     map[string]*os.File
	watchers map[string]chan struct{}
}

// OpenStore loads every job under dir/jobs.
func OpenStore(dir string) (*Store, error) {
	jd := filepath.Join(dir, "jobs")
	if err := fsutil.MkdirPrivate(jd, 0o700); err != nil {
		return nil, err
	}
	s := &Store{dir: jd, jobs: map[string]*Job{}, logs: map[string]*os.File{}, watchers: map[string]chan struct{}{}}
	entries, err := os.ReadDir(jd)
	if err != nil {
		return nil, err
	}
	for _, e := range entries {
		name := e.Name()
		if !strings.HasSuffix(name, ".json") {
			if strings.Contains(name, ".tmp-") { // leftovers of an interrupted atomic write
				_ = os.Remove(filepath.Join(jd, name))
			}
			continue
		}
		id := strings.TrimSuffix(name, ".json")
		if !ValidID(id) {
			continue
		}
		b, err := os.ReadFile(filepath.Join(jd, name))
		if err != nil {
			return nil, err
		}
		var j Job
		if err := json.Unmarshal(b, &j); err != nil {
			return nil, fmt.Errorf("job %s: %w", id, err)
		}
		last, err := lastSeq(filepath.Join(jd, id+".log.jsonl"))
		if err != nil {
			return nil, err
		}
		j.LastSeq = last
		s.jobs[id] = &j
	}
	return s, nil
}

// lastSeq reads the log and returns the last complete sequence number; a torn final line (crash mid-write) is
// truncated away so appends continue cleanly.
func lastSeq(path string) (int64, error) {
	f, err := os.OpenFile(path, os.O_RDWR, 0)
	if errors.Is(err, os.ErrNotExist) {
		return 0, nil
	}
	if err != nil {
		return 0, err
	}
	defer f.Close()
	var last, good int64
	r := bufio.NewReader(f)
	for {
		line, err := r.ReadBytes('\n')
		if err != nil { // EOF: nothing more, or a torn final line without newline
			break
		}
		var l LogLine
		if json.Unmarshal(line, &l) != nil {
			break
		}
		last = l.Seq
		good += int64(len(line))
	}
	if st, err := f.Stat(); err == nil && st.Size() != good {
		if err := f.Truncate(good); err != nil {
			return 0, err
		}
		_ = f.Sync()
	}
	return last, nil
}

// Save persists a copy of j.
func (s *Store) Save(j *Job) error {
	s.mu.Lock()
	defer s.mu.Unlock()
	return s.saveLocked(j)
}

func (s *Store) saveLocked(j *Job) error {
	c := j.clone()
	if cur, ok := s.jobs[j.ID]; ok && cur.LastSeq > c.LastSeq {
		c.LastSeq = cur.LastSeq
	}
	b, err := json.MarshalIndent(c, "", "  ")
	if err != nil {
		return err
	}
	if err := fsutil.WriteFileAtomic(filepath.Join(s.dir, j.ID+".json"), b, 0o600); err != nil {
		return err
	}
	s.jobs[j.ID] = c
	s.notifyLocked(j.ID)
	return nil
}

// Update applies fn to the stored job and persists it.
func (s *Store) Update(id string, fn func(*Job)) (*Job, error) {
	s.mu.Lock()
	defer s.mu.Unlock()
	cur, ok := s.jobs[id]
	if !ok {
		return nil, fmt.Errorf("job %s not found", id)
	}
	c := cur.clone()
	fn(c)
	if err := s.saveLocked(c); err != nil {
		return nil, err
	}
	return c.clone(), nil
}

// Get returns a copy of a job.
func (s *Store) Get(id string) (*Job, bool) {
	s.mu.Lock()
	defer s.mu.Unlock()
	j, ok := s.jobs[id]
	if !ok {
		return nil, false
	}
	return j.clone(), true
}

// Filter selects jobs for List.
type Filter struct {
	Type   string
	State  State
	Before string
	Limit  int
}

// List returns jobs newest first.
func (s *Store) List(f Filter) []*Job {
	s.mu.Lock()
	defer s.mu.Unlock()
	var out []*Job
	for _, j := range s.jobs {
		if f.Type != "" && j.Type != f.Type || f.State != "" && j.State != f.State || f.Before != "" && j.ID >= f.Before {
			continue
		}
		out = append(out, j.clone())
	}
	sort.Slice(out, func(a, b int) bool { return out[a].ID > out[b].ID })
	if f.Limit > 0 && len(out) > f.Limit {
		out = out[:f.Limit]
	}
	return out
}

// AppendLog durably appends a line and assigns its sequence number.
func (s *Store) AppendLog(id string, l LogLine) (LogLine, error) {
	s.mu.Lock()
	defer s.mu.Unlock()
	j, ok := s.jobs[id]
	if !ok {
		return l, fmt.Errorf("job %s not found", id)
	}
	f := s.logs[id]
	if f == nil {
		var err error
		f, err = os.OpenFile(filepath.Join(s.dir, id+".log.jsonl"), os.O_WRONLY|os.O_CREATE|os.O_APPEND, 0o600)
		if err != nil {
			return l, err
		}
		s.logs[id] = f
	}
	l.Seq = j.LastSeq + 1
	b, err := json.Marshal(l)
	if err != nil {
		return l, err
	}
	if err := fsutil.AppendDurable(f, append(b, '\n')); err != nil {
		return l, err
	}
	j.LastSeq = l.Seq
	s.notifyLocked(id)
	return l, nil
}

// CloseLog releases the log file handle of a finished job.
func (s *Store) CloseLog(id string) {
	s.mu.Lock()
	defer s.mu.Unlock()
	if f := s.logs[id]; f != nil {
		_ = f.Close()
		delete(s.logs, id)
	}
}

// ReadLogs returns up to limit lines with seq > after.
func (s *Store) ReadLogs(id string, after int64, limit int) ([]LogLine, error) {
	f, err := os.Open(filepath.Join(s.dir, id+".log.jsonl"))
	if errors.Is(err, os.ErrNotExist) {
		return nil, nil
	}
	if err != nil {
		return nil, err
	}
	defer f.Close()
	var out []LogLine
	sc := bufio.NewScanner(f)
	sc.Buffer(make([]byte, 64<<10), 1<<20)
	for sc.Scan() {
		var l LogLine
		if json.Unmarshal(sc.Bytes(), &l) != nil {
			break // torn tail
		}
		if l.Seq > after {
			out = append(out, l)
			if limit > 0 && len(out) >= limit {
				break
			}
		}
	}
	return out, nil
}

// Watch returns a channel closed at the next change (state or log) of job id.
func (s *Store) Watch(id string) <-chan struct{} {
	s.mu.Lock()
	defer s.mu.Unlock()
	ch, ok := s.watchers[id]
	if !ok {
		ch = make(chan struct{})
		s.watchers[id] = ch
	}
	return ch
}

func (s *Store) notifyLocked(id string) {
	if ch, ok := s.watchers[id]; ok {
		close(ch)
		delete(s.watchers, id)
	}
}

// Prune removes terminal jobs finished before cutoff (job record, log and artifacts dir under artifactsRoot).
func (s *Store) Prune(cutoff time.Time, artifactsRoot string) int {
	s.mu.Lock()
	defer s.mu.Unlock()
	n := 0
	for id, j := range s.jobs {
		if !j.State.Terminal() || j.FinishedAt == nil || !j.FinishedAt.Before(cutoff) {
			continue
		}
		_ = os.Remove(filepath.Join(s.dir, id+".log.jsonl"))
		_ = os.Remove(filepath.Join(s.dir, id+".json"))
		if artifactsRoot != "" {
			_ = os.RemoveAll(filepath.Join(artifactsRoot, id))
		}
		delete(s.jobs, id)
		n++
	}
	return n
}
