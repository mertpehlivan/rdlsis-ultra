// Package fleet is the vendor-side fleet board of K28 (kurulum-yonetimi §9): it receives the signed daily heartbeat
// of each installation (agent/internal/heartbeat), keeps the exact bytes, and shows them to an operator. It is view
// only: there is no action, no command and no channel back to an installation.
//
// Storage is a data directory, deliberately without a database server or CGO driver (the agent module stays free
// of third-party dependencies and the volume is tiny: one ~600-byte document per installation per day):
//
//	index.json                 installations: enrolled key, last accepted sentAt, last seen, latest payload
//	labels.json                operator-local labels (never part of any payload)
//	history/<installationId>.jsonl
//	                           one line per accepted heartbeat: {"receivedAt": RFC 3339, "payload": "<exact body>"}
//
// index.json and labels.json are replaced atomically (temp file + fsync + rename + directory fsync); history files
// are appended with fsync and compacted to the newest HistoryCap entries. No client address and no request header
// besides what is listed above is ever written.
package fleet

import (
	"bufio"
	"bytes"
	"crypto/ed25519"
	"encoding/base64"
	"encoding/json"
	"errors"
	"fmt"
	"os"
	"path/filepath"
	"regexp"
	"sort"
	"sync"
	"time"

	"rdlultra.net/agent/internal/fsutil"
	"rdlultra.net/agent/internal/heartbeat"
)

// HistoryCap is the number of heartbeats kept per installation (about three years of daily sends; tests lower it).
var HistoryCap = 1000

// MaxLabelLen bounds an operator label (runes).
const MaxLabelLen = 80

var idRe = regexp.MustCompile(`^[0-9a-f]{8}-[0-9a-f]{4}-4[0-9a-f]{3}-[89ab][0-9a-f]{3}-[0-9a-f]{12}$`)

// ValidID reports whether id has the installation id format of the schema.
func ValidID(id string) bool { return idRe.MatchString(id) }

// Installation is one entry of index.json.
type Installation struct {
	ID          string    `json:"id"`
	PublicKey   string    `json:"publicKey"` // base64 ed25519; empty after `ultra-fleet forget`
	Fingerprint string    `json:"fingerprint"`
	EnrolledAt  time.Time `json:"enrolledAt"`
	LastSentAt  string    `json:"lastSentAt"`
	LastSeen    time.Time `json:"lastSeen"`
	Latest      string    `json:"latest"` // exact body of the newest accepted heartbeat
	Accepted    int       `json:"accepted"`
}

// Entry is one history line.
type Entry struct {
	ReceivedAt time.Time `json:"receivedAt"`
	Payload    string    `json:"payload"`
}

type indexFile struct {
	Schema        string                   `json:"schema"`
	Installations map[string]*Installation `json:"installations"`
}

const indexSchema = "rdlultra.fleet-index/v1"

// Store is the data directory.
type Store struct {
	dir string
	mu  sync.Mutex
	idx map[string]*Installation
	// identity of index.json as last read or written: an outside change (ultra-fleet forget) is reloaded
	idxStamp stamp
	labels   map[string]string
	counts   map[string]int // history lines per installation (lazily counted)
}

type stamp struct {
	mod  time.Time
	size int64
}

func statStamp(p string) stamp {
	fi, err := os.Stat(p)
	if err != nil {
		return stamp{}
	}
	return stamp{fi.ModTime(), fi.Size()}
}

// OpenStore opens (and creates) a data directory.
func OpenStore(dir string) (*Store, error) {
	if err := os.MkdirAll(filepath.Join(dir, "history"), 0o750); err != nil {
		return nil, err
	}
	s := &Store{dir: dir, labels: map[string]string{}, counts: map[string]int{}}
	if err := s.loadIndex(); err != nil {
		return nil, err
	}
	if b, err := os.ReadFile(s.path("labels.json")); err == nil {
		if err := json.Unmarshal(b, &s.labels); err != nil {
			return nil, fmt.Errorf("labels.json: %w", err)
		}
	} else if !errors.Is(err, os.ErrNotExist) {
		return nil, err
	}
	return s, nil
}

func (s *Store) path(name string) string { return filepath.Join(s.dir, name) }

func (s *Store) historyPath(id string) string { return filepath.Join(s.dir, "history", id+".jsonl") }

func (s *Store) loadIndex() error {
	p := s.path("index.json")
	b, err := os.ReadFile(p)
	if errors.Is(err, os.ErrNotExist) {
		s.idx, s.idxStamp = map[string]*Installation{}, stamp{}
		return nil
	}
	if err != nil {
		return err
	}
	var f indexFile
	if err := json.Unmarshal(b, &f); err != nil {
		return fmt.Errorf("index.json: %w", err)
	}
	if f.Schema != indexSchema {
		return fmt.Errorf("index.json: unknown schema %q", f.Schema)
	}
	if f.Installations == nil {
		f.Installations = map[string]*Installation{}
	}
	s.idx, s.idxStamp = f.Installations, statStamp(p)
	return nil
}

// refresh reloads index.json when another process changed it. Caller holds mu.
func (s *Store) refresh() error {
	if st := statStamp(s.path("index.json")); st != s.idxStamp {
		return s.loadIndex()
	}
	return nil
}

func (s *Store) saveIndex() error {
	b, err := json.MarshalIndent(indexFile{Schema: indexSchema, Installations: s.idx}, "", " ")
	if err != nil {
		return err
	}
	p := s.path("index.json")
	if err := fsutil.WriteFileAtomic(p, append(b, '\n'), 0o640); err != nil {
		return err
	}
	s.idxStamp = statStamp(p)
	return nil
}

// Refusal codes of Accept.
var (
	ErrKeyMismatch = errors.New("key_mismatch")
	ErrReplay      = errors.New("replay")
	ErrRateLimited = errors.New("rate_limited")
)

// Accept stores a verified, valid heartbeat: TOFU key check, strictly newer sentAt, minimum interval since the
// previous accepted one. It reports whether the key was enrolled now.
func (s *Store) Accept(pub ed25519.PublicKey, p *heartbeat.Payload, body []byte, now time.Time, minInterval time.Duration) (bool, error) {
	s.mu.Lock()
	defer s.mu.Unlock()
	if err := s.refresh(); err != nil {
		return false, err
	}
	key := base64.StdEncoding.EncodeToString(pub)
	in := s.idx[p.InstallationID]
	enrolled := false
	if in != nil && in.PublicKey != "" && in.PublicKey != key {
		return false, ErrKeyMismatch
	}
	if in != nil && in.LastSentAt != "" && p.SentAt <= in.LastSentAt { // fixed-width UTC format: lexical = temporal
		return false, ErrReplay
	}
	if in != nil && !in.LastSeen.IsZero() && now.Sub(in.LastSeen) < minInterval {
		return false, ErrRateLimited
	}
	if in == nil {
		in = &Installation{ID: p.InstallationID}
	}
	if in.PublicKey == "" {
		in.PublicKey, in.Fingerprint, in.EnrolledAt, enrolled = key, heartbeat.KeyFingerprint(pub), now.UTC(), true
	}
	line, err := json.Marshal(Entry{ReceivedAt: now.UTC().Truncate(time.Second), Payload: string(body)})
	if err != nil {
		return false, err
	}
	if err := s.appendHistory(p.InstallationID, line); err != nil {
		return false, err
	}
	in.LastSentAt, in.LastSeen, in.Latest = p.SentAt, now.UTC().Truncate(time.Second), string(body)
	in.Accepted++
	s.idx[p.InstallationID] = in
	return enrolled, s.saveIndex()
}

func (s *Store) appendHistory(id string, line []byte) error {
	p := s.historyPath(id)
	n, ok := s.counts[id]
	if !ok {
		entries, err := s.readHistory(id)
		if err != nil {
			return err
		}
		n = len(entries)
	}
	f, err := os.OpenFile(p, os.O_WRONLY|os.O_CREATE|os.O_APPEND, 0o640)
	if err != nil {
		return err
	}
	if err := fsutil.AppendDurable(f, append(line, '\n')); err != nil {
		f.Close()
		return err
	}
	if err := f.Close(); err != nil {
		return err
	}
	n++
	if n > HistoryCap+HistoryCap/10 { // compact in batches, not on every append
		entries, err := s.readHistory(id)
		if err != nil {
			return err
		}
		entries = entries[len(entries)-HistoryCap:]
		var buf bytes.Buffer
		for _, e := range entries {
			b, _ := json.Marshal(e)
			buf.Write(b)
			buf.WriteByte('\n')
		}
		if err := fsutil.WriteFileAtomic(p, buf.Bytes(), 0o640); err != nil {
			return err
		}
		n = len(entries)
	}
	s.counts[id] = n
	return nil
}

func (s *Store) readHistory(id string) ([]Entry, error) {
	f, err := os.Open(s.historyPath(id))
	if errors.Is(err, os.ErrNotExist) {
		return nil, nil
	}
	if err != nil {
		return nil, err
	}
	defer f.Close()
	var out []Entry
	sc := bufio.NewScanner(f)
	sc.Buffer(make([]byte, 64<<10), 1<<20)
	for sc.Scan() {
		var e Entry
		if json.Unmarshal(sc.Bytes(), &e) == nil {
			out = append(out, e)
		}
	}
	return out, sc.Err()
}

// History returns the stored heartbeats of an installation, newest first.
func (s *Store) History(id string) ([]Entry, error) {
	if !ValidID(id) {
		return nil, nil
	}
	s.mu.Lock()
	defer s.mu.Unlock()
	e, err := s.readHistory(id)
	sort.SliceStable(e, func(i, j int) bool { return e[i].ReceivedAt.After(e[j].ReceivedAt) })
	return e, err
}

// List returns copies of every installation.
func (s *Store) List() []Installation {
	s.mu.Lock()
	defer s.mu.Unlock()
	_ = s.refresh()
	out := make([]Installation, 0, len(s.idx))
	for _, in := range s.idx {
		out = append(out, *in)
	}
	sort.Slice(out, func(i, j int) bool { return out[i].ID < out[j].ID })
	return out
}

// Get returns one installation.
func (s *Store) Get(id string) (Installation, bool) {
	s.mu.Lock()
	defer s.mu.Unlock()
	_ = s.refresh()
	in, ok := s.idx[id]
	if !ok {
		return Installation{}, false
	}
	return *in, true
}

// Labels returns a copy of the operator labels.
func (s *Store) Labels() map[string]string {
	s.mu.Lock()
	defer s.mu.Unlock()
	out := make(map[string]string, len(s.labels))
	for k, v := range s.labels {
		out[k] = v
	}
	return out
}

// SetLabel sets (or with an empty label removes) the board-local label of a known installation.
func (s *Store) SetLabel(id, label string) error {
	s.mu.Lock()
	defer s.mu.Unlock()
	_ = s.refresh()
	if _, ok := s.idx[id]; !ok {
		return errors.New("unknown installation")
	}
	if label == "" {
		delete(s.labels, id)
	} else {
		s.labels[id] = label
	}
	b, err := json.MarshalIndent(s.labels, "", " ")
	if err != nil {
		return err
	}
	return fsutil.WriteFileAtomic(s.path("labels.json"), append(b, '\n'), 0o640)
}

// Forget removes the enrolled key of an installation (local CLI): its next valid heartbeat enrolls a new key.
// History, last sentAt (replay protection) and the label stay.
func (s *Store) Forget(id string) error {
	s.mu.Lock()
	defer s.mu.Unlock()
	if err := s.refresh(); err != nil {
		return err
	}
	in, ok := s.idx[id]
	if !ok {
		return errors.New("unknown installation")
	}
	in.PublicKey, in.Fingerprint, in.EnrolledAt = "", "", time.Time{}
	return s.saveIndex()
}
