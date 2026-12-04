package ops

import (
	"context"
	"fmt"
	"strings"
	"sync"
	"time"

	"rdlultra.net/agent/internal/docker"
)

// fakeDocker is an in-memory Engine API. One-off containers run the behaviour registered for their step name.
type fakeDocker struct {
	mu         sync.Mutex
	containers map[string]*fakeContainer
	seq        int
	restarts   []string
	created    []docker.CreateSpec
	// run is called when a one-off container starts: (step, spec) → stdout lines, exit code; it may block on ctx.
	run  func(ctx context.Context, step string, spec docker.CreateSpec) ([]string, int)
	down bool
}

type fakeContainer struct {
	id, name   string
	labels     map[string]string
	state      string
	health     string
	restarts   int
	image      string
	logs       []string
	spec       docker.CreateSpec
	done       chan struct{}
	exit       int
	cancel     context.CancelFunc
	healthPlan []string // successive health values returned by Inspect after a restart
}

func newFake() *fakeDocker { return &fakeDocker{containers: map[string]*fakeContainer{}} }

func (f *fakeDocker) addService(project, name, health string, logs ...string) *fakeContainer {
	f.mu.Lock()
	defer f.mu.Unlock()
	f.seq++
	c := &fakeContainer{id: fmt.Sprintf("%064x", f.seq), name: project + "-" + name + "-1", state: "running", health: health,
		image: "img/" + name, logs: logs, labels: map[string]string{LabelProject: project, LabelService: name}}
	f.containers[c.id] = c
	return c
}

func (f *fakeDocker) find(id string) (*fakeContainer, error) {
	f.mu.Lock()
	defer f.mu.Unlock()
	if f.down {
		return nil, fmt.Errorf("dial tcp: connection refused")
	}
	if c, ok := f.containers[id]; ok {
		return c, nil
	}
	for _, c := range f.containers {
		if c.name == id {
			return c, nil
		}
	}
	return nil, &docker.APIError{Status: 404, Message: "No such container", Path: id}
}

func (f *fakeDocker) Ping(context.Context) error { return nil }

func (f *fakeDocker) ListContainers(_ context.Context, all bool, labels ...string) ([]docker.Container, error) {
	f.mu.Lock()
	defer f.mu.Unlock()
	if f.down {
		return nil, fmt.Errorf("dial tcp: connection refused")
	}
	var out []docker.Container
outer:
	for _, c := range f.containers {
		for _, l := range labels {
			k, v, _ := strings.Cut(l, "=")
			if c.labels[k] != v {
				continue outer
			}
		}
		if !all && c.state != "running" {
			continue
		}
		out = append(out, docker.Container{ID: c.id, Names: []string{"/" + c.name}, Image: c.image, State: c.state, Labels: c.labels})
	}
	return out, nil
}

func (f *fakeDocker) Inspect(_ context.Context, id string) (*docker.ContainerJSON, error) {
	c, err := f.find(id)
	if err != nil {
		return nil, err
	}
	f.mu.Lock()
	defer f.mu.Unlock()
	if len(c.healthPlan) > 0 {
		c.health, c.healthPlan = c.healthPlan[0], c.healthPlan[1:]
	}
	j := &docker.ContainerJSON{ID: c.id, Name: "/" + c.name, RestartCount: c.restarts}
	j.State.Status = c.state
	j.State.Running = c.state == "running"
	j.State.StartedAt = "2026-11-05T10:00:00.123Z"
	if c.health != "" {
		j.State.Health = &struct {
			Status string `json:"Status"`
		}{c.health}
	}
	j.Config.Image = c.image
	j.Config.Labels = c.labels
	return j, nil
}

func (f *fakeDocker) Restart(_ context.Context, id string, _ time.Duration) error {
	c, err := f.find(id)
	if err != nil {
		return err
	}
	f.mu.Lock()
	defer f.mu.Unlock()
	c.restarts++
	f.restarts = append(f.restarts, c.labels[LabelService])
	return nil
}

func (f *fakeDocker) Start(_ context.Context, id string) error {
	c, err := f.find(id)
	if err != nil {
		return err
	}
	f.mu.Lock()
	c.state = "running"
	if c.done == nil { // a service container
		f.mu.Unlock()
		return nil
	}
	ctx, cancel := context.WithCancel(context.Background())
	c.cancel = cancel
	step := c.name[strings.LastIndex(c.name, "-")+1:]
	f.mu.Unlock()
	go func() {
		out, code := f.run(ctx, step, c.spec)
		f.mu.Lock()
		c.logs = append(c.logs, out...)
		c.exit, c.state = code, "exited"
		f.mu.Unlock()
		close(c.done)
	}()
	return nil
}

func (f *fakeDocker) Stop(_ context.Context, id string, _ time.Duration) error {
	c, err := f.find(id)
	if err != nil {
		return err
	}
	f.mu.Lock()
	c.state = "exited"
	f.mu.Unlock()
	return nil
}

func (f *fakeDocker) Kill(_ context.Context, id string) error {
	c, err := f.find(id)
	if err != nil {
		return nil
	}
	if c.cancel != nil {
		c.cancel()
	}
	return nil
}

func (f *fakeDocker) Remove(_ context.Context, id string) error {
	c, err := f.find(id)
	if err != nil {
		if docker.IsNotFound(err) {
			return nil
		}
		return err
	}
	if c.cancel != nil {
		c.cancel()
		<-c.done
	}
	f.mu.Lock()
	delete(f.containers, c.id)
	f.mu.Unlock()
	return nil
}

func (f *fakeDocker) Wait(_ context.Context, id string) (int, error) {
	c, err := f.find(id)
	if err != nil {
		return -1, err
	}
	<-c.done
	return c.exit, nil
}

func (f *fakeDocker) Create(_ context.Context, name string, s docker.CreateSpec) (string, error) {
	f.mu.Lock()
	defer f.mu.Unlock()
	if !strings.HasPrefix(name, "rdlultra-job-") {
		return "", &docker.APIError{Status: 403, Message: "refused by docker-socket-proxy"}
	}
	f.seq++
	c := &fakeContainer{id: fmt.Sprintf("%064x", f.seq), name: name, labels: s.Labels, state: "created", spec: s, done: make(chan struct{})}
	f.containers[c.id] = c
	f.created = append(f.created, s)
	return c.id, nil
}

func (f *fakeDocker) Logs(ctx context.Context, id string, o docker.LogOptions, fn func(docker.LogLine) error) error {
	c, err := f.find(id)
	if err != nil {
		return err
	}
	if c.done != nil && o.Follow {
		select {
		case <-c.done:
		case <-ctx.Done():
		}
	}
	f.mu.Lock()
	lines := append([]string(nil), c.logs...)
	f.mu.Unlock()
	if o.Tail > 0 && len(lines) > o.Tail {
		lines = lines[len(lines)-o.Tail:]
	}
	for _, l := range lines {
		if o.Timestamps {
			l = "2026-11-05T10:00:00.000000000Z " + l
		}
		if err := fn(docker.LogLine{Stream: "stdout", Line: l}); err != nil {
			return err
		}
	}
	return nil
}

func (f *fakeDocker) Stats(context.Context, string) (*docker.Stats, error) {
	return &docker.Stats{CPUPercent: 1.23, MemBytes: 100, MemLimitBytes: 1000}, nil
}

func (f *fakeDocker) Info(context.Context) (*docker.Info, error) {
	return &docker.Info{OperatingSystem: "Ubuntu 24.04", KernelVersion: "6.8", ServerVersion: "29.2.1", NCPU: 8, MemTotal: 16 << 30}, nil
}
