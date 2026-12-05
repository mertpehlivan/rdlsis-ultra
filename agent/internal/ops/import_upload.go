package ops

// O9 dump upload (import.upload): the API streams an rdl-sis pg_dump to the agent in signed chunks (the agent's
// request body limit is 1 MiB). Progress lives in the session directory: upload.part (the bytes so far) and
// upload.json (expected size and checksum, bytes accepted, and the SHA-256 state after them, so completing a
// 32 GiB upload does not re-read it). A completed upload becomes source.dump (0640), read by import.source.

import (
	"crypto/sha256"
	"encoding"
	"encoding/hex"
	"encoding/json"
	"errors"
	"fmt"
	"io"
	"net/http"
	"os"
	"path/filepath"
	"strings"
	"time"

	"rdlultra.net/agent/internal/fsutil"
	"rdlultra.net/agent/internal/problem"
)

const (
	// UploadChunkMax is the largest chunk one PUT may carry.
	UploadChunkMax = 786432
	// UploadMaxSize is the largest dump accepted.
	UploadMaxSize   = 32 << 30
	uploadPartFile  = "upload.part"
	uploadStateFile = "upload.json"
)

type uploadState struct {
	Size      int64     `json:"size"`
	SHA256    string    `json:"sha256"`
	Received  int64     `json:"received"`
	Hash      []byte    `json:"hash"` // marshalled SHA-256 state after Received bytes
	StartedAt time.Time `json:"startedAt"`
}

func uploadProblem(status int, code, detail string) *problem.Problem {
	return problem.New(status, code, http.StatusText(status), detail)
}

func (s *Service) uploadPrecheck(session string) error {
	if !ValidSession(session) {
		return problem.BadRequest("invalid_params", "session must be a lower-case UUID")
	}
	if other := s.sessionBusy(session, ""); other != "" {
		return problem.Conflict("session_busy", "import job "+other+" of this session is running")
	}
	return nil
}

func (s *Service) loadUpload(dir string) (*uploadState, error) {
	if realDirs(s.Cfg.ImportDir(), dir) != nil {
		return nil, problem.New(http.StatusNotFound, "no_upload", "Not found", "no upload in progress for this session")
	}
	b, err := readRegular(filepath.Join(dir, uploadStateFile), 64<<10)
	if err != nil {
		return nil, problem.New(http.StatusNotFound, "no_upload", "Not found", "no upload in progress for this session")
	}
	var st uploadState
	if err := json.Unmarshal(b, &st); err != nil || st.Size <= 0 || st.Received < 0 || st.Received > st.Size {
		return nil, problem.Internal("upload state unreadable; start the upload again")
	}
	return &st, nil
}

func saveUpload(dir string, st *uploadState) error {
	b, _ := json.Marshal(st)
	return fsutil.WriteFileAtomic(filepath.Join(dir, uploadStateFile), b, 0o600)
}

// UploadStart begins (or restarts) the dump upload of a session: {"session","size","sha256"?}.
func (s *Service) UploadStart(body []byte) (map[string]any, error) {
	var req struct {
		Session string `json:"session"`
		Size    int64  `json:"size"`
		SHA256  string `json:"sha256"`
	}
	if err := decodeParams(body, &req); err != nil {
		return nil, problem.BadRequest("invalid_params", err.Error())
	}
	req.SHA256 = strings.ToLower(req.SHA256)
	if req.Size <= 0 || req.Size > UploadMaxSize {
		return nil, problem.BadRequest("invalid_params", fmt.Sprintf("size must be 1-%d bytes", int64(UploadMaxSize)))
	}
	// the API streams the browser's upload through and only knows the checksum at the end: then it is sent
	// with complete instead
	if req.SHA256 != "" && !sha256HexRe.MatchString(req.SHA256) {
		return nil, problem.BadRequest("invalid_params", "sha256 must be 64 hex characters")
	}
	if err := s.uploadPrecheck(req.Session); err != nil {
		return nil, err
	}
	s.uploadMu.Lock()
	defer s.uploadMu.Unlock()
	dir, err := s.prepareSession(req.Session, true)
	if err != nil {
		return nil, err
	}
	// the dump, the restored temporary database and the snapshot: about three times the dump
	if du, err := diskUsage(s.Cfg.ImportDir()); err == nil && du.FreeBytes < 3*uint64(req.Size) {
		return nil, uploadProblem(http.StatusInsufficientStorage, "disk_full",
			fmt.Sprintf("only %d MiB free, an import of this dump needs about %d MiB", du.FreeBytes>>20, 3*uint64(req.Size)>>20))
	}
	if err := os.Remove(filepath.Join(dir, uploadPartFile)); err != nil && !errors.Is(err, os.ErrNotExist) {
		return nil, err
	}
	h, _ := sha256.New().(encoding.BinaryMarshaler).MarshalBinary()
	st := &uploadState{Size: req.Size, SHA256: req.SHA256, Hash: h, StartedAt: s.Now().UTC().Truncate(time.Second)}
	if err := saveUpload(dir, st); err != nil {
		return nil, err
	}
	return map[string]any{"session": req.Session, "received": 0, "chunkMax": UploadChunkMax}, nil
}

// UploadChunk appends data at offset (which must equal the bytes received so far) and returns the new total.
func (s *Service) UploadChunk(session string, offset int64, data []byte) (int64, error) {
	if err := s.uploadPrecheck(session); err != nil {
		return 0, err
	}
	if len(data) == 0 || len(data) > UploadChunkMax {
		return 0, problem.BadRequest("invalid_params", fmt.Sprintf("a chunk carries 1-%d bytes", UploadChunkMax))
	}
	s.uploadMu.Lock()
	defer s.uploadMu.Unlock()
	dir := s.importSessionDir(session)
	st, err := s.loadUpload(dir)
	if err != nil {
		return 0, err
	}
	if offset != st.Received {
		return 0, problem.Conflict("offset_mismatch", fmt.Sprintf("expected offset %d", st.Received)).With("received", st.Received)
	}
	if st.Received+int64(len(data)) > st.Size {
		return 0, problem.Unprocessable("size_exceeded", fmt.Sprintf("the chunk goes beyond the announced size of %d bytes", st.Size))
	}
	h := sha256.New()
	if err := h.(encoding.BinaryUnmarshaler).UnmarshalBinary(st.Hash); err != nil {
		return 0, problem.Internal("upload state unreadable; start the upload again")
	}
	p := filepath.Join(dir, uploadPartFile)
	var before os.FileInfo
	if st.Received > 0 {
		if before, err = regularFile(p); err != nil {
			return 0, problem.Internal("partial upload missing; start the upload again")
		}
	} else if fi, err := os.Lstat(p); err == nil && !fi.Mode().IsRegular() {
		return 0, problem.Internal("partial upload is not a regular file; start the upload again")
	}
	f, err := os.OpenFile(p, os.O_WRONLY|os.O_CREATE, 0o640)
	if err != nil {
		return 0, err
	}
	defer f.Close()
	fi, err := f.Stat()
	if err != nil || !fi.Mode().IsRegular() || (before != nil && !os.SameFile(before, fi)) {
		return 0, problem.Internal("partial upload changed while opening; start the upload again")
	}
	// bytes past Received are from a write whose state was never saved: drop them
	if err := f.Truncate(st.Received); err != nil {
		return 0, err
	}
	if _, err := f.WriteAt(data, st.Received); err != nil {
		return 0, err
	}
	if err := f.Sync(); err != nil {
		return 0, err
	}
	h.Write(data)
	if st.Hash, err = h.(encoding.BinaryMarshaler).MarshalBinary(); err != nil {
		return 0, err
	}
	st.Received += int64(len(data))
	if err := saveUpload(dir, st); err != nil {
		return 0, err
	}
	return st.Received, nil
}

// UploadComplete checks size and checksum and turns the upload into source.dump; body must be an empty object.
func (s *Service) UploadComplete(session string, body []byte) (map[string]any, error) {
	var req struct {
		SHA256 string `json:"sha256"`
	}
	if len(strings.TrimSpace(string(body))) > 0 {
		if err := decodeParams(body, &req); err != nil {
			return nil, problem.BadRequest("invalid_params", err.Error())
		}
	}
	req.SHA256 = strings.ToLower(req.SHA256)
	if req.SHA256 != "" && !sha256HexRe.MatchString(req.SHA256) {
		return nil, problem.BadRequest("invalid_params", "sha256 must be 64 hex characters")
	}
	if err := s.uploadPrecheck(session); err != nil {
		return nil, err
	}
	s.uploadMu.Lock()
	defer s.uploadMu.Unlock()
	dir := s.importSessionDir(session)
	st, err := s.loadUpload(dir)
	if err != nil {
		return nil, err
	}
	if st.Received != st.Size {
		return nil, problem.Conflict("upload_incomplete", fmt.Sprintf("%d of %d bytes received", st.Received, st.Size)).With("received", st.Received)
	}
	part := filepath.Join(dir, uploadPartFile)
	fi, err := regularFile(part)
	if err != nil || fi.Size() != st.Size {
		return nil, problem.Internal("partial upload missing or of the wrong size; start the upload again")
	}
	h := sha256.New()
	if err := h.(encoding.BinaryUnmarshaler).UnmarshalBinary(st.Hash); err != nil {
		return nil, problem.Internal("upload state unreadable; start the upload again")
	}
	if st.SHA256 == "" {
		st.SHA256 = req.SHA256
	}
	if st.SHA256 == "" {
		return nil, problem.BadRequest("invalid_params", "sha256 missing: announce it when starting or completing the upload")
	}
	if sum := hex.EncodeToString(h.Sum(nil)); sum != st.SHA256 || (req.SHA256 != "" && req.SHA256 != st.SHA256) {
		_ = os.Remove(part)
		_ = os.Remove(filepath.Join(dir, uploadStateFile))
		return nil, problem.Unprocessable("checksum_mismatch", "the received bytes do not match the announced sha256; start the upload again")
	}
	if err := os.Chmod(part, 0o640); err != nil {
		return nil, err
	}
	dump := filepath.Join(dir, importDump)
	if fi, err := os.Lstat(dump); err == nil && fi.IsDir() {
		return nil, problem.Internal("source.dump is a directory")
	}
	if err := os.Rename(part, dump); err != nil {
		return nil, err
	}
	_ = os.Remove(filepath.Join(dir, uploadStateFile))
	if err := fsutil.SyncDir(dir); err != nil {
		return nil, err
	}
	format := "plain"
	if b, err := readHead(dump, 5); err == nil && string(b) == "PGDMP" {
		format = "custom"
	}
	return map[string]any{"format": format, "size": st.Size, "sha256": st.SHA256}, nil
}

func readHead(p string, n int) ([]byte, error) {
	if _, err := regularFile(p); err != nil {
		return nil, err
	}
	f, err := os.Open(p)
	if err != nil {
		return nil, err
	}
	defer f.Close()
	b := make([]byte, n)
	k, err := io.ReadFull(f, b)
	return b[:k], err
}

// UploadDelete drops a partial or completed upload of a session (idempotent).
func (s *Service) UploadDelete(session string) error {
	if err := s.uploadPrecheck(session); err != nil {
		return err
	}
	s.uploadMu.Lock()
	defer s.uploadMu.Unlock()
	dir := s.importSessionDir(session)
	if _, err := os.Lstat(dir); errors.Is(err, os.ErrNotExist) {
		return nil
	}
	if err := realDirs(s.Cfg.ImportDir(), dir); err != nil {
		return err
	}
	for _, f := range []string{uploadPartFile, uploadStateFile, importDump} {
		if err := os.Remove(filepath.Join(dir, f)); err != nil && !errors.Is(err, os.ErrNotExist) {
			return err
		}
	}
	return nil
}
