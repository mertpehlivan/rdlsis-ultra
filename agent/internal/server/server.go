// Package server exposes agent-protocol v1 over HTTP.
package server

import (
	"context"
	"encoding/json"
	"errors"
	"fmt"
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
	authed.HandleFunc("GET /v1/updates", s.notImplemented("update.check"))
	authed.HandleFunc("POST /v1/config/render", s.notImplemented("config.render"))
	authed.HandleFunc("GET /v1/certs", s.notImplemented("cert.status"))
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
	w.Header().Set("Content-Type", "application/zip")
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
