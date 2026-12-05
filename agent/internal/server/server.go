// Package server exposes agent-protocol v1 over HTTP.
package server

import (
	"context"
	"encoding/json"
	"errors"
	"fmt"
	"io"
	"log/slog"
	"net/http"
	"os"
	"strconv"
	"strings"
	"time"

	"rdlultra.net/agent/internal/auth"
	"rdlultra.net/agent/internal/jobs"
	"rdlultra.net/agent/internal/ops"
	"rdlultra.net/agent/internal/problem"
	"rdlultra.net/agent/internal/version"
)

// Server wires handlers.
type Server struct {
	Ops      *ops.Service
	Engine   *jobs.Engine
	Verifier *auth.Verifier
	// MaxFollow bounds a log follow stream.
	MaxFollow time.Duration
	// Ping interval for SSE.
	PingEvery time.Duration
}

type sourceKey struct{}

// WithSource marks every request of a listener with its source ("panel" or "cli").
func WithSource(source string, h http.Handler) http.Handler {
	return http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		h.ServeHTTP(w, r.WithContext(context.WithValue(r.Context(), sourceKey{}, source)))
	})
}

func sourceOf(r *http.Request) string {
	if s, ok := r.Context().Value(sourceKey{}).(string); ok {
		return s
	}
	return "panel"
}

// Handler returns the routed, authenticated handler.
func (s *Server) Handler() http.Handler {
	if s.MaxFollow == 0 {
		s.MaxFollow = 30 * time.Minute
	}
	if s.PingEvery == 0 {
		s.PingEvery = 15 * time.Second
	}
	authed := http.NewServeMux()
	authed.HandleFunc("GET /v1/ops", s.catalog)
	authed.HandleFunc("GET /v1/status", s.status)
	authed.HandleFunc("GET /v1/services", s.services)
	authed.HandleFunc("GET /v1/services/{name}/logs", s.serviceLogs)
	authed.HandleFunc("GET /v1/backups", s.backups)
	authed.HandleFunc("GET /v1/backups/{id}/archive", s.backupArchive)
	authed.HandleFunc("GET /v1/heartbeat/preview", s.heartbeat)
	authed.HandleFunc("POST /v1/jobs", s.submit)
	authed.HandleFunc("GET /v1/jobs", s.listJobs)
	authed.HandleFunc("GET /v1/jobs/{id}", s.getJob)
	authed.HandleFunc("POST /v1/jobs/{id}/cancel", s.cancelJob)
	authed.HandleFunc("GET /v1/jobs/{id}/logs", s.jobLogs)
	authed.HandleFunc("GET /v1/jobs/{id}/artifact", s.artifact)
	authed.HandleFunc("GET /v1/lock", s.getLock)
	authed.HandleFunc("POST /v1/lock/break", s.breakLock)
	// later phases: closed list, answered with 501 + phase
	authed.HandleFunc("GET /v1/updates", s.updates)
	authed.HandleFunc("GET /v1/config", s.configCurrent)
	authed.HandleFunc("POST /v1/config/render", s.configRender)
	authed.HandleFunc("GET /v1/certs", s.certStatus)
	authed.HandleFunc("POST /v1/certs/upload", s.certUpload)
	authed.HandleFunc("GET /v1/secrets", s.secretStatus)
	authed.HandleFunc("POST /v1/secrets/kek/report", s.kekReport)
	authed.HandleFunc("GET /v1/hardening", s.hardening)
	authed.HandleFunc("GET /v1/migration", s.migration)
	authed.HandleFunc("POST /v1/import/uploads", s.importUploadStart)
	authed.HandleFunc("PUT /v1/import/uploads/{session}", s.importUploadChunk)
	authed.HandleFunc("POST /v1/import/uploads/{session}/complete", s.importUploadComplete)
	authed.HandleFunc("DELETE /v1/import/uploads/{session}", s.importUploadDelete)
	authed.HandleFunc("/", func(w http.ResponseWriter, r *http.Request) {
		problem.Write(w, problem.NotFound("no such endpoint"))
	})

	root := http.NewServeMux()
	root.HandleFunc("GET /v1/health", func(w http.ResponseWriter, r *http.Request) {
		writeJSON(w, http.StatusOK, map[string]string{"status": "ok", "version": version.Version})
	})
	root.Handle("/", s.Verifier.Middleware(authed))
	return recoverer(root)
}

func recoverer(h http.Handler) http.Handler {
	return http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		defer func() {
			if v := recover(); v != nil {
				if v == http.ErrAbortHandler {
					panic(v)
				}
				slog.Error("handler panic", "path", r.URL.Path, "panic", fmt.Sprint(v))
				problem.Write(w, problem.Internal("unexpected error"))
			}
		}()
		h.ServeHTTP(w, r)
	})
}

func writeJSON(w http.ResponseWriter, status int, v any) {
	w.Header().Set("Content-Type", "application/json")
	w.Header().Set("Cache-Control", "no-store")
	w.WriteHeader(status)
	enc := json.NewEncoder(w)
	enc.SetEscapeHTML(false)
	_ = enc.Encode(v)
}

func writeErr(w http.ResponseWriter, err error) {
	var p *problem.Problem
	if errors.As(err, &p) {
		problem.Write(w, p)
		return
	}
	problem.Write(w, problem.Internal(err.Error()))
}

func (s *Server) notImplemented(op string) http.HandlerFunc {
	return func(w http.ResponseWriter, r *http.Request) {
		o, _ := s.Engine.Op(op)
		phase := "later"
		if o != nil {
			phase = o.Phase
		}
		problem.Write(w, problem.NotImplemented(op, phase))
	}
}

// updates answers update.check (O5): ?refresh=1 fetches the channel manifest first (bounded), &channel=stable|lts,
// &version=X.Y.Z also fetches that release's manifest.
func (s *Server) updates(w http.ResponseWriter, r *http.Request) {
	q := r.URL.Query()
	ctx, cancel := context.WithTimeout(r.Context(), 100*time.Second)
	defer cancel()
	res, err := s.Ops.CheckUpdates(ctx, q.Get("refresh") == "1", q.Get("channel"), q.Get("version"))
	if err != nil {
		var ce *jobs.CodedError
		if errors.As(err, &ce) {
			switch ce.Code {
			case "invalid_params":
				problem.Write(w, problem.BadRequest("invalid_params", ce.Err.Error()))
			default:
				problem.Write(w, problem.New(http.StatusServiceUnavailable, ce.Code, "Update check unavailable", ce.Err.Error()))
			}
			return
		}
		writeErr(w, err)
		return
	}
	writeJSON(w, http.StatusOK, res)
}

// configCurrent answers config.current (§5.5): the installed settings document and the hash of the managed files.
func (s *Server) configCurrent(w http.ResponseWriter, r *http.Request) {
	c, err := s.Ops.ConfigCurrent()
	if err != nil {
		writeErr(w, err)
		return
	}
	writeJSON(w, http.StatusOK, c)
}

// configRender answers config.render (§5.5): render + validate a settings document, nothing written (≤ 30 s).
func (s *Server) configRender(w http.ResponseWriter, r *http.Request) {
	body, err := io.ReadAll(http.MaxBytesReader(w, r.Body, 256<<10))
	if err != nil {
		problem.Write(w, problem.BadRequest("invalid_params", "body larger than 256 KiB or unreadable"))
		return
	}
	ctx, cancel := context.WithTimeout(r.Context(), 30*time.Second)
	defer cancel()
	res, err := s.Ops.RenderConfig(ctx, body)
	if err != nil {
		var ce *jobs.CodedError
		if errors.As(err, &ce) && ce.Code == "invalid_params" {
			problem.Write(w, problem.BadRequest("invalid_params", ce.Err.Error()))
			return
		}
		writeErr(w, err)
		return
	}
	writeJSON(w, http.StatusOK, res)
}

// certStatus answers cert.status (O6, §5.6): the certificates the site serves, probed now.
func (s *Server) certStatus(w http.ResponseWriter, r *http.Request) {
	ctx, cancel := context.WithTimeout(r.Context(), 60*time.Second)
	defer cancel()
	res, err := s.Ops.CertStatusNow(ctx)
	if err != nil {
		problem.Write(w, problem.New(http.StatusServiceUnavailable, "cert_status_unavailable", "Certificate status unavailable", err.Error()))
		return
	}
	writeJSON(w, http.StatusOK, res)
}

// certUpload answers cert.upload (O6, §5.6): validates a certificate chain + private key and stores it on the host.
// The response never contains the key; invalid input is a 200 with ok=false and the problem list.
func (s *Server) certUpload(w http.ResponseWriter, r *http.Request) {
	body, err := io.ReadAll(http.MaxBytesReader(w, r.Body, 256<<10))
	if err != nil {
		problem.Write(w, problem.BadRequest("invalid_params", "body larger than 256 KiB or unreadable"))
		return
	}
	res, err := s.Ops.UploadCert(body)
	if err != nil {
		var ce *jobs.CodedError
		if errors.As(err, &ce) && ce.Code == "invalid_params" {
			problem.Write(w, problem.BadRequest("invalid_params", ce.Err.Error()))
			return
		}
		writeErr(w, err)
		return
	}
	writeJSON(w, http.StatusOK, res)
}

// secretStatus answers secret.status (O6, §5.7): key ids, KEK history and running rotations — never a value.
// hardening answers hardening.latest (O7): the last audit result, {"result": null} before the first audit.
func (s *Server) hardening(w http.ResponseWriter, r *http.Request) {
	writeJSON(w, http.StatusOK, map[string]any{"result": s.Ops.LatestHardening(), "leftovers": s.Ops.Leftovers()})
}

// migration answers migration.status (O7): packages on the host and the import record of a restored installation.
func (s *Server) migration(w http.ResponseWriter, r *http.Request) {
	writeJSON(w, http.StatusOK, s.Ops.MigrationStatus())
}

func (s *Server) secretStatus(w http.ResponseWriter, r *http.Request) {
	writeJSON(w, http.StatusOK, s.Ops.SecretStatus())
}

// kekReport takes the API's progress report for a running KEK rotation (§5.7).
func (s *Server) kekReport(w http.ResponseWriter, r *http.Request) {
	body, err := io.ReadAll(http.MaxBytesReader(w, r.Body, 64<<10))
	if err != nil {
		problem.Write(w, problem.BadRequest("invalid_params", "body larger than 64 KiB or unreadable"))
		return
	}
	if err := s.Ops.KekReport(body); err != nil {
		var ce *jobs.CodedError
		if errors.As(err, &ce) {
			switch ce.Code {
			case "invalid_params":
				problem.Write(w, problem.BadRequest("invalid_params", ce.Err.Error()))
			case "not_found":
				problem.Write(w, problem.New(http.StatusNotFound, "not_found", "No running KEK rotation", ce.Err.Error()))
			default:
				problem.Write(w, problem.New(http.StatusConflict, ce.Code, "Report does not match the rotation", ce.Err.Error()))
			}
			return
		}
		writeErr(w, err)
		return
	}
	writeJSON(w, http.StatusOK, map[string]any{"accepted": true})
}

// importUploadStart begins the chunked upload of an rdl-sis dump (import.upload, O9).
func (s *Server) importUploadStart(w http.ResponseWriter, r *http.Request) {
	body, err := io.ReadAll(http.MaxBytesReader(w, r.Body, 64<<10))
	if err != nil {
		problem.Write(w, problem.BadRequest("invalid_params", "body larger than 64 KiB or unreadable"))
		return
	}
	res, err := s.Ops.UploadStart(body)
	if err != nil {
		writeErr(w, err)
		return
	}
	writeJSON(w, http.StatusCreated, res)
}

// importUploadChunk appends one chunk (raw bytes, ≤ ops.UploadChunkMax) at ?offset=N.
func (s *Server) importUploadChunk(w http.ResponseWriter, r *http.Request) {
	offset, err := strconv.ParseInt(r.URL.Query().Get("offset"), 10, 64)
	if err != nil || offset < 0 {
		problem.Write(w, problem.BadRequest("invalid_params", "offset must be a non-negative integer"))
		return
	}
	body, err := io.ReadAll(http.MaxBytesReader(w, r.Body, ops.UploadChunkMax))
	if err != nil {
		problem.Write(w, problem.New(http.StatusRequestEntityTooLarge, "chunk_too_large", "Chunk too large",
			fmt.Sprintf("a chunk carries at most %d bytes", ops.UploadChunkMax)))
		return
	}
	received, err := s.Ops.UploadChunk(r.PathValue("session"), offset, body)
	if err != nil {
		writeErr(w, err)
		return
	}
	writeJSON(w, http.StatusOK, map[string]any{"received": received})
}

// importUploadComplete verifies size and checksum and stores the dump for import.source.
func (s *Server) importUploadComplete(w http.ResponseWriter, r *http.Request) {
	body, err := io.ReadAll(http.MaxBytesReader(w, r.Body, 4<<10))
	if err != nil {
		problem.Write(w, problem.BadRequest("invalid_params", "body larger than 4 KiB or unreadable"))
		return
	}
	res, err := s.Ops.UploadComplete(r.PathValue("session"), body)
	if err != nil {
		writeErr(w, err)
		return
	}
	writeJSON(w, http.StatusOK, res)
}

// importUploadDelete drops a partial or completed upload.
func (s *Server) importUploadDelete(w http.ResponseWriter, r *http.Request) {
	if err := s.Ops.UploadDelete(r.PathValue("session")); err != nil {
		writeErr(w, err)
		return
	}
	writeJSON(w, http.StatusOK, map[string]any{"deleted": true})
}

func (s *Server) catalog(w http.ResponseWriter, r *http.Request) {
	writeJSON(w, http.StatusOK, map[string]any{"operations": s.Engine.Catalog()})
}

func (s *Server) status(w http.ResponseWriter, r *http.Request) {
	ctx, cancel := context.WithTimeout(r.Context(), 10*time.Second)
	defer cancel()
	writeJSON(w, http.StatusOK, s.Ops.Status(ctx))
}

func (s *Server) services(w http.ResponseWriter, r *http.Request) {
	ctx, cancel := context.WithTimeout(r.Context(), 15*time.Second)
	defer cancel()
	svcs, err := s.Ops.Services(ctx, r.URL.Query().Get("stats") == "1")
	if err != nil {
		problem.Write(w, problem.DockerUnavailable(err.Error()))
		return
	}
	writeJSON(w, http.StatusOK, map[string]any{"services": svcs})
}

func (s *Server) backups(w http.ResponseWriter, r *http.Request) {
	bl, err := s.Ops.Backups()
	if err != nil {
		writeErr(w, err)
		return
	}
	writeJSON(w, http.StatusOK, bl)
}

// backupArchive streams one verified, encrypted backup (backup.download): no other file of the backup disk.
func (s *Server) backupArchive(w http.ResponseWriter, r *http.Request) {
	a, err := s.Ops.PrepareBackupArchive(r.PathValue("id"))
	if err != nil {
		writeErr(w, err)
		return
	}
	w.Header().Set("Content-Type", "application/x-tar")
	w.Header().Set("Content-Length", strconv.FormatInt(a.Size, 10))
	w.Header().Set("Content-Disposition", `attachment; filename="`+a.ArchiveName()+`"`)
	w.Header().Set("X-Ultra-Backup-Id", a.ID)
	w.Header().Set("Cache-Control", "no-store")
	w.WriteHeader(http.StatusOK)
	if r.Method == http.MethodHead {
		return
	}
	if _, err := a.WriteTo(w); err != nil {
		slog.Warn("backup archive stream aborted", "backup", a.ID, "err", err)
	}
}

func (s *Server) heartbeat(w http.ResponseWriter, r *http.Request) {
	ctx, cancel := context.WithTimeout(r.Context(), 10*time.Second)
	defer cancel()
	writeJSON(w, http.StatusOK, s.Ops.HeartbeatPreview(ctx))
}

func intParam(r *http.Request, name string, def, lo, hi int) (int, error) {
	v := r.URL.Query().Get(name)
	if v == "" {
		return def, nil
	}
	n, err := strconv.Atoi(v)
	if err != nil || n < lo || n > hi {
		return 0, problem.BadRequest("bad_request", fmt.Sprintf("%s must be an integer in [%d, %d]", name, lo, hi))
	}
	return n, nil
}

func wantsSSE(r *http.Request) bool {
	return strings.Contains(r.Header.Get("Accept"), "text/event-stream")
}

// sse is a minimal event-stream writer.
type sse struct {
	w http.ResponseWriter
	f http.Flusher
}

func startSSE(w http.ResponseWriter) (*sse, bool) {
	f, ok := w.(http.Flusher)
	if !ok {
		return nil, false
	}
	h := w.Header()
	h.Set("Content-Type", "text/event-stream")
	// no-transform: proxies must neither compress nor buffer the stream; X-Accel-Buffering for nginx-style proxies
	h.Set("Cache-Control", "no-cache, no-transform")
	h.Set("X-Accel-Buffering", "no")
	w.WriteHeader(http.StatusOK)
	f.Flush()
	return &sse{w, f}, true
}

func (e *sse) event(name, id string, v any) error {
	b, err := json.Marshal(v)
	if err != nil {
		return err
	}
	if id != "" {
		if _, err := fmt.Fprintf(e.w, "id: %s\n", id); err != nil {
			return err
		}
	}
	if _, err := fmt.Fprintf(e.w, "event: %s\ndata: %s\n\n", name, b); err != nil {
		return err
	}
	e.f.Flush()
	return nil
}

func (e *sse) ping() error {
	if _, err := fmt.Fprint(e.w, ": ping\n\n"); err != nil {
		return err
	}
	e.f.Flush()
	return nil
}

func (s *Server) serviceLogs(w http.ResponseWriter, r *http.Request) {
	name := r.PathValue("name")
	tail, err := intParam(r, "tail", 200, 1, 5000)
	if err != nil {
		writeErr(w, err)
		return
	}
	since, _ := strconv.ParseInt(r.URL.Query().Get("since"), 10, 64)
	follow := r.URL.Query().Get("follow") == "1"
	if follow || wantsSSE(r) {
		ctx, cancel := context.WithTimeout(r.Context(), s.MaxFollow)
		defer cancel()
		if _, err := s.Ops.ServiceContainer(ctx, name); err != nil {
			s.logsErr(w, err)
			return
		}
		ev, ok := startSSE(w)
		if !ok {
			problem.Write(w, problem.Internal("streaming unsupported"))
			return
		}
		lines := make(chan ops.StreamLine, 256)
		done := make(chan error, 1)
		go func() {
			done <- s.Ops.ServiceLogs(ctx, name, ops.LogStreamOptions{Tail: tail, Since: since, Follow: follow}, func(l ops.StreamLine) error {
				select {
				case lines <- l:
					return nil
				case <-ctx.Done():
					return ctx.Err()
				}
			})
			close(lines)
		}()
		ping := time.NewTicker(s.PingEvery)
		defer ping.Stop()
		for {
			select {
			case l, ok := <-lines:
				if !ok {
					_ = ev.event("end", "", map[string]string{"reason": "stream closed"})
					return
				}
				if ev.event("log", "", l) != nil {
					cancel()
					return
				}
			case <-ping.C:
				if ev.ping() != nil {
					cancel()
					return
				}
			}
		}
	}
	ctx, cancel := context.WithTimeout(r.Context(), 15*time.Second)
	defer cancel()
	var out []ops.StreamLine
	err = s.Ops.ServiceLogs(ctx, name, ops.LogStreamOptions{Tail: tail, Since: since}, func(l ops.StreamLine) error {
		out = append(out, l)
		return nil
	})
	if err != nil {
		s.logsErr(w, err)
		return
	}
	if out == nil {
		out = []ops.StreamLine{}
	}
	writeJSON(w, http.StatusOK, map[string]any{"service": name, "lines": out})
}

func (s *Server) logsErr(w http.ResponseWriter, err error) {
	if ops.IsNoService(err) {
		problem.Write(w, problem.NotFound("unknown service"))
		return
	}
	problem.Write(w, problem.DockerUnavailable(err.Error()))
}

func (s *Server) submit(w http.ResponseWriter, r *http.Request) {
	var req jobs.SubmitRequest
	dec := json.NewDecoder(r.Body)
	dec.DisallowUnknownFields()
	if err := dec.Decode(&req); err != nil {
		problem.Write(w, problem.BadRequest("bad_request", "invalid JSON: "+err.Error()))
		return
	}
	req.Source = sourceOf(r)
	req.IdempotencyKey = r.Header.Get("Idempotency-Key")
	j, created, err := s.Engine.Submit(req)
	if err != nil {
		writeErr(w, err)
		return
	}
	w.Header().Set("Location", "/v1/jobs/"+j.ID)
	status := http.StatusAccepted
	if !created {
		status = http.StatusOK
	}
	writeJSON(w, status, j)
}

func (s *Server) listJobs(w http.ResponseWriter, r *http.Request) {
	limit, err := intParam(r, "limit", 50, 1, 200)
	if err != nil {
		writeErr(w, err)
		return
	}
	q := r.URL.Query()
	list := s.Engine.Store.List(jobs.Filter{Type: q.Get("type"), State: jobs.State(q.Get("state")), Before: q.Get("before"), Limit: limit})
	if list == nil {
		list = []*jobs.Job{}
	}
	writeJSON(w, http.StatusOK, map[string]any{"jobs": list})
}

func (s *Server) job(w http.ResponseWriter, r *http.Request) (*jobs.Job, bool) {
	id := r.PathValue("id")
	if !jobs.ValidID(id) {
		problem.Write(w, problem.NotFound("job "+id))
		return nil, false
	}
	j, ok := s.Engine.Store.Get(id)
	if !ok {
		problem.Write(w, problem.NotFound("job "+id))
		return nil, false
	}
	return j, true
}

func (s *Server) getJob(w http.ResponseWriter, r *http.Request) {
	if j, ok := s.job(w, r); ok {
		writeJSON(w, http.StatusOK, j)
	}
}

type actorBody struct {
	RequestedBy string `json:"requestedBy"`
	Reason      string `json:"reason"`
}

func decodeActor(r *http.Request) (actorBody, error) {
	var b actorBody
	dec := json.NewDecoder(r.Body)
	dec.DisallowUnknownFields()
	if err := dec.Decode(&b); err != nil {
		return b, problem.BadRequest("bad_request", "invalid JSON: "+err.Error())
	}
	if strings.TrimSpace(b.RequestedBy) == "" {
		return b, problem.BadRequest("invalid_params", "requestedBy is required")
	}
	return b, nil
}

func (s *Server) cancelJob(w http.ResponseWriter, r *http.Request) {
	j, ok := s.job(w, r)
	if !ok {
		return
	}
	b, err := decodeActor(r)
	if err != nil {
		writeErr(w, err)
		return
	}
	j, err = s.Engine.Cancel(j.ID, b.RequestedBy, b.Reason)
	if err != nil {
		writeErr(w, err)
		return
	}
	writeJSON(w, http.StatusAccepted, j)
}

func (s *Server) jobLogs(w http.ResponseWriter, r *http.Request) {
	j, ok := s.job(w, r)
	if !ok {
		return
	}
	after := int64(0)
	if v := r.URL.Query().Get("after"); v != "" {
		n, err := strconv.ParseInt(v, 10, 64)
		if err != nil || n < 0 {
			writeErr(w, problem.BadRequest("bad_request", "after must be a non-negative integer"))
			return
		}
		after = n
	}
	if wantsSSE(r) {
		if v := r.Header.Get("Last-Event-ID"); v != "" {
			if n, err := strconv.ParseInt(v, 10, 64); err == nil && n >= 0 {
				after = n
			}
		}
		s.jobLogsSSE(w, r, j.ID, after)
		return
	}
	limit, err := intParam(r, "limit", 500, 1, 5000)
	if err != nil {
		writeErr(w, err)
		return
	}
	wait, err := intParam(r, "wait", 0, 0, 30)
	if err != nil {
		writeErr(w, err)
		return
	}
	deadline := time.Now().Add(time.Duration(wait) * time.Second)
	for {
		changed := s.Engine.Store.Watch(j.ID)
		cur, _ := s.Engine.Store.Get(j.ID)
		lines, err := s.Engine.Store.ReadLogs(j.ID, after, limit)
		if err != nil {
			writeErr(w, err)
			return
		}
		if len(lines) > 0 || cur.State.Terminal() || time.Now().After(deadline) {
			next := after
			if len(lines) > 0 {
				next = lines[len(lines)-1].Seq
			}
			if lines == nil {
				lines = []jobs.LogLine{}
			}
			writeJSON(w, http.StatusOK, map[string]any{"lines": lines, "nextAfter": next, "state": cur.State, "terminal": cur.State.Terminal()})
			return
		}
		select {
		case <-changed:
		case <-time.After(time.Until(deadline)):
		case <-r.Context().Done():
			return
		}
	}
}

func (s *Server) jobLogsSSE(w http.ResponseWriter, r *http.Request, id string, after int64) {
	ev, ok := startSSE(w)
	if !ok {
		problem.Write(w, problem.Internal("streaming unsupported"))
		return
	}
	ping := time.NewTicker(s.PingEvery)
	defer ping.Stop()
	var lastState string
	lastSteps := -1
	for {
		changed := s.Engine.Store.Watch(id)
		cur, _ := s.Engine.Store.Get(id)
		lines, err := s.Engine.Store.ReadLogs(id, after, 1000)
		if err != nil {
			return
		}
		for _, l := range lines {
			if ev.event("log", strconv.FormatInt(l.Seq, 10), l) != nil {
				return
			}
			after = l.Seq
		}
		stepSig := len(cur.Steps)*10 + countFinished(cur)
		if string(cur.State) != lastState || stepSig != lastSteps {
			lastState, lastSteps = string(cur.State), stepSig
			if ev.event("state", "", cur) != nil {
				return
			}
		}
		if cur.State.Terminal() && len(lines) == 0 {
			_ = ev.event("end", "", map[string]any{"state": cur.State})
			return
		}
		if len(lines) == 1000 {
			continue
		}
		select {
		case <-changed:
		case <-ping.C:
			if ev.ping() != nil {
				return
			}
		case <-r.Context().Done():
			return
		}
	}
}

func countFinished(j *jobs.Job) int {
	n := 0
	for _, st := range j.Steps {
		if st.FinishedAt != nil {
			n++
		}
	}
	return n
}

func (s *Server) artifact(w http.ResponseWriter, r *http.Request) {
	j, ok := s.job(w, r)
	if !ok {
		return
	}
	p, err := s.Engine.ArtifactPath(j)
	if err != nil {
		problem.Write(w, problem.NotFound("job has no artifact"))
		return
	}
	f, err := os.Open(p)
	if err != nil {
		problem.Write(w, problem.NotFound("artifact no longer available"))
		return
	}
	defer f.Close()
	st, err := f.Stat()
	if err != nil {
		writeErr(w, err)
		return
	}
	ct := "application/zip"
	if strings.HasSuffix(j.Artifact.Name, ".ultra") {
		ct = "application/octet-stream" // migration package (O7): a tar, see agent-protocol §5.9
	}
	w.Header().Set("Content-Type", ct)
	w.Header().Set("Content-Disposition", `attachment; filename="`+j.Artifact.Name+`"`)
	w.Header().Set("X-Ultra-Artifact-Sha256", j.Artifact.SHA256)
	w.Header().Set("Cache-Control", "no-store")
	http.ServeContent(w, r, j.Artifact.Name, st.ModTime(), f)
}

func (s *Server) getLock(w http.ResponseWriter, r *http.Request) {
	writeJSON(w, http.StatusOK, map[string]any{"lock": s.Engine.Lock.Current()})
}

func (s *Server) breakLock(w http.ResponseWriter, r *http.Request) {
	b, err := decodeActor(r)
	if err != nil {
		writeErr(w, err)
		return
	}
	v, err := s.Engine.BreakLock(b.RequestedBy, b.Reason)
	if err != nil {
		writeErr(w, err)
		return
	}
	writeJSON(w, http.StatusOK, map[string]any{"broken": v})
}
