package ops

import (
	"context"
	"encoding/json"
	"errors"
	"fmt"
	"os"
	"path/filepath"
	"sort"
	"strings"
	"time"

	"rdlultra.net/agent/internal/docker"
	"rdlultra.net/agent/internal/fsutil"
	"rdlultra.net/agent/internal/jobs"
	"rdlultra.net/agent/internal/redact"
)

// ---- service.restart

type restartParams struct {
	Service string `json:"service"`
}

func validateRestart(raw json.RawMessage) (json.RawMessage, error) {
	var p restartParams
	if err := decodeParams(raw, &p); err != nil {
		return nil, err
	}
	if !Restartable[p.Service] {
		return nil, fmt.Errorf("service %q cannot be restarted from the panel (allowed: api, web, valkey, caddy)", p.Service)
	}
	return json.Marshal(p)
}

func (s *Service) runRestart(ctx context.Context, jc *jobs.JobContext) (any, error) {
	var p restartParams
	_ = jc.Params(&p)
	start := s.Now()
	var id string
	if err := jc.Step("restart", func(ctx context.Context) error {
		c, err := s.ServiceContainer(ctx, p.Service)
		if err != nil {
			return err
		}
		id = c.ID
		jc.Logf("info", "restarting %s (%s)", p.Service, short(id))
		// a restart is short and must not be left half-done: run it without cancellation
		return s.D.Restart(context.WithoutCancel(ctx), id, 30*time.Second)
	}); err != nil {
		return nil, err
	}
	var health string
	if err := jc.Step("health", func(ctx context.Context) error {
		h, err := s.waitHealthy(ctx, jc, id)
		health = h
		return err
	}); err != nil {
		return nil, err
	}
	return map[string]any{"service": p.Service, "health": health, "durationSeconds": int(s.Now().Sub(start).Seconds())}, nil
}

// waitHealthy waits until the container is healthy (or simply running when it has no healthcheck).
func (s *Service) waitHealthy(ctx context.Context, jc runner, id string) (string, error) {
	return s.waitHealthyFor(ctx, jc, id, s.HealthTimeout)
}

// waitHealthyFor is waitHealthy with an explicit deadline (a restored API runs migrations before it is healthy).
func (s *Service) waitHealthyFor(ctx context.Context, jc runner, id string, timeout time.Duration) (string, error) {
	deadline := time.Now().Add(timeout)
	last := ""
	for {
		in, err := s.D.Inspect(ctx, id)
		if err != nil {
			return "", err
		}
		h := in.Health()
		if h != last {
			jc.Logf("info", "state=%s health=%s", in.State.Status, h)
			last = h
		}
		switch {
		case in.State.Status == "running" && (h == "healthy" || h == "none"):
			return h, nil
		case h == "unhealthy":
			return h, errors.New("container reported unhealthy")
		case in.State.Status == "exited" || in.State.Status == "dead":
			return h, fmt.Errorf("container %s (exit code %d)", in.State.Status, in.State.ExitCode)
		}
		if time.Now().After(deadline) {
			return h, fmt.Errorf("not healthy after %s", timeout)
		}
		jc.Beat()
		select {
		case <-ctx.Done():
			return h, jobs.ErrCancelled // nothing of ours is running; waiting can stop at once
		case <-time.After(s.PollEvery):
		}
	}
}

// ---- maintenance.on / maintenance.off
// Caddy checks for the flag file on every request (file matcher), so switching needs no reload.

const maintenanceFlag = "maintenance.on"

type maintenanceParams struct {
	Message string `json:"message,omitempty"`
}

func validateMaintenanceOn(raw json.RawMessage) (json.RawMessage, error) {
	var p maintenanceParams
	if err := decodeParams(raw, &p); err != nil {
		return nil, err
	}
	if len([]rune(p.Message)) > 500 {
		return nil, errors.New("message longer than 500 characters")
	}
	return json.Marshal(p)
}

// Maintenance reads the current state.
func (s *Service) Maintenance() MaintenanceState {
	b, err := os.ReadFile(filepath.Join(s.Cfg.MaintenanceDir(), maintenanceFlag))
	if err != nil {
		return MaintenanceState{}
	}
	var m MaintenanceState
	_ = json.Unmarshal(b, &m)
	m.Enabled = true
	return m
}

func (s *Service) runMaintenanceOn(ctx context.Context, jc *jobs.JobContext) (any, error) {
	var p maintenanceParams
	_ = jc.Params(&p)
	job, _ := s.Engine.Store.Get(jc.ID())
	now := s.Now().UTC().Truncate(time.Second)
	m := MaintenanceState{Enabled: true, Since: &now, Message: p.Message, By: job.RequestedBy}
	err := jc.Critical("switch", func(context.Context) error {
		if cur := s.Maintenance(); cur.Enabled {
			jc.Logf("info", "maintenance mode already on since %v", cur.Since)
			m = cur
			return nil
		}
		if err := fsutil.MkdirPrivate(s.Cfg.MaintenanceDir(), 0o755); err != nil {
			return err
		}
		b, _ := json.Marshal(m)
		// world-readable: Caddy (non-root) only needs to see that the file exists
		return fsutil.WriteFileAtomic(filepath.Join(s.Cfg.MaintenanceDir(), maintenanceFlag), b, 0o644)
	})
	if err != nil {
		return nil, err
	}
	return map[string]any{"enabled": true, "since": m.Since}, nil
}

func (s *Service) runMaintenanceOff(ctx context.Context, jc *jobs.JobContext) (any, error) {
	err := jc.Critical("switch", func(context.Context) error {
		err := os.Remove(filepath.Join(s.Cfg.MaintenanceDir(), maintenanceFlag))
		if errors.Is(err, os.ErrNotExist) {
			jc.Logf("info", "maintenance mode was already off")
			return nil
		}
		if err != nil {
			return err
		}
		return fsutil.SyncDir(s.Cfg.MaintenanceDir())
	})
	if err != nil {
		return nil, err
	}
	return map[string]any{"enabled": false}, nil
}

// ---- logs.stream

// LogStreamOptions for ServiceLogs.
type LogStreamOptions struct {
	Tail   int
	Since  int64
	Follow bool
}

// StreamLine is one redacted log line.
type StreamLine struct {
	TS     string `json:"ts,omitempty"`
	Stream string `json:"stream"`
	Line   string `json:"line"`
}

// ServiceLogs streams a project service's logs, redacted, to fn. Only services of the project are reachable.
func (s *Service) ServiceLogs(ctx context.Context, name string, o LogStreamOptions, fn func(StreamLine) error) error {
	if !serviceNameRe.MatchString(name) {
		return errNoService
	}
	c, err := s.ServiceContainer(ctx, name)
	if err != nil {
		return err
	}
	return s.D.Logs(ctx, c.ID, docker.LogOptions{Follow: o.Follow, Tail: o.Tail, Since: o.Since, Timestamps: true}, func(l docker.LogLine) error {
		ts, line, ok := strings.Cut(l.Line, " ")
		if !ok || len(ts) < 20 || ts[4] != '-' {
			ts, line = "", l.Line
		}
		return fn(StreamLine{TS: ts, Stream: l.Stream, Line: redact.Line(line)})
	})
}

// ---- stack down/up (compose-equivalent ordered stop/start; used by restore/update in O4/O5)

// StackOrder is the dependency order of the project services; agent and proxy are never stopped by the agent.
var StackOrder = []string{"postgres", "valkey", "s3", "api", "web", "caddy", "backup"}

// StackDown stops the project's services in reverse dependency order (containers and volumes are kept).
func (s *Service) StackDown(ctx context.Context, logf func(string, ...any)) error {
	return s.StopServices(ctx, logf, StackOrder...)
}

// StopServices stops the named services (given in dependency order) in reverse order; unknown services are skipped.
func (s *Service) StopServices(ctx context.Context, logf func(string, ...any), names ...string) error {
	for i := len(names) - 1; i >= 0; i-- {
		c, err := s.ServiceContainer(ctx, names[i])
		if IsNoService(err) {
			continue
		}
		if err != nil {
			return err
		}
		logf("stopping %s", names[i])
		if err := s.D.Stop(ctx, c.ID, 60*time.Second); err != nil {
			return fmt.Errorf("stop %s: %w", names[i], err)
		}
	}
	return nil
}

// StackUp starts the project's services in dependency order and waits for each to be healthy.
func (s *Service) StackUp(ctx context.Context, jc runner) error {
	return s.stackUpFor(ctx, jc, s.HealthTimeout)
}

func (s *Service) stackUpFor(ctx context.Context, jc runner, timeout time.Duration) error {
	for _, name := range StackOrder {
		c, err := s.ServiceContainer(ctx, name)
		if IsNoService(err) {
			continue
		}
		if err != nil {
			return err
		}
		jc.Logf("info", "starting %s", name)
		if err := s.D.Start(ctx, c.ID); err != nil {
			return fmt.Errorf("start %s: %w", name, err)
		}
		if _, err := s.waitHealthyFor(ctx, jc, c.ID, timeout); err != nil {
			return fmt.Errorf("%s: %w", name, err)
		}
	}
	return nil
}

// ServiceNames lists known services (sorted), for diagnostics.
func (s *Service) ServiceNames(ctx context.Context) ([]string, error) {
	cs, err := s.D.ListContainers(ctx, true, LabelProject+"="+s.Cfg.Project)
	if err != nil {
		return nil, err
	}
	seen := map[string]bool{}
	var out []string
	for _, c := range cs {
		if n := c.Labels[LabelService]; n != "" && !seen[n] {
			seen[n] = true
			out = append(out, n)
		}
	}
	sort.Strings(out)
	return out, nil
}
