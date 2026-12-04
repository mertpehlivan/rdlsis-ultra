package auth

import (
	"log/slog"
	"os"
	"sync"
	"time"
)

// FileKeys reads the current key and the optional "next" key (two-phase rotation) from files and re-reads them
// when their modification time changes (checked at most every RecheckEvery).
type FileKeys struct {
	Paths        []string
	RecheckEvery time.Duration

	mu      sync.Mutex
	checked time.Time
	mtimes  map[string]time.Time
	keys    map[string][]byte
}

// Keys implements KeySource.
func (f *FileKeys) Keys() map[string][]byte {
	f.mu.Lock()
	defer f.mu.Unlock()
	every := f.RecheckEvery
	if every == 0 {
		every = 5 * time.Second
	}
	if f.keys != nil && time.Since(f.checked) < every {
		return f.keys
	}
	f.checked = time.Now()
	changed := f.keys == nil
	mt := map[string]time.Time{}
	for _, p := range f.Paths {
		if st, err := os.Stat(p); err == nil {
			mt[p] = st.ModTime()
			if f.mtimes[p] != st.ModTime() {
				changed = true
			}
		} else if _, had := f.mtimes[p]; had {
			changed = true
		}
	}
	if !changed {
		return f.keys
	}
	keys := map[string][]byte{}
	for _, p := range f.Paths {
		b, err := os.ReadFile(p)
		if err != nil {
			continue
		}
		k, err := DecodeKey(b)
		if err != nil {
			slog.Error("ignoring unreadable agent key file", "path", p, "err", err)
			continue
		}
		keys[KeyID(k)] = k
	}
	f.keys, f.mtimes = keys, mt
	return keys
}

// Current returns the first readable key (used by the CLI to sign).
func (f *FileKeys) Current() ([]byte, error) {
	var lastErr error
	for _, p := range f.Paths {
		b, err := os.ReadFile(p)
		if err != nil {
			lastErr = err
			continue
		}
		return DecodeKey(b)
	}
	return nil, lastErr
}
