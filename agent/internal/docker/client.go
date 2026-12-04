// Package docker is a minimal Docker Engine API client that talks HTTP to docker-socket-proxy. Only the
// endpoints the proxy allows are implemented (agent-protocol §7). There is deliberately no exec, volume,
// network or system call here.
package docker

import (
	"bufio"
	"bytes"
	"context"
	"encoding/binary"
	"encoding/json"
	"errors"
	"fmt"
	"io"
	"net"
	"net/http"
	"net/url"
	"strconv"
	"strings"
	"sync"
	"time"
)

// MinAPIVersion and MaxAPIVersion bound the negotiated Engine API version.
const (
	MinAPIVersion = "1.41"
	MaxAPIVersion = "1.47"
)

// Client talks to the proxy.
type Client struct {
	base string
	http *http.Client

	mu      sync.Mutex
	version string
}

// APIError is a non-2xx answer from the proxy or daemon.
type APIError struct {
	Status  int
	Message string
	Path    string
}

func (e *APIError) Error() string {
	return fmt.Sprintf("docker %s: %d %s", e.Path, e.Status, e.Message)
}

// IsNotFound reports a 404 from Docker.
func IsNotFound(err error) bool {
	var ae *APIError
	return errors.As(err, &ae) && ae.Status == http.StatusNotFound
}

// IsForbidden reports a 403 (the proxy refused the endpoint).
func IsForbidden(err error) bool {
	var ae *APIError
	return errors.As(err, &ae) && ae.Status == http.StatusForbidden
}

// New creates a client for host ("tcp://docker-socket-proxy:2375" or "http://…"). Unix sockets are refused on
// purpose: the agent never touches the Docker socket directly.
func New(host string) (*Client, error) {
	switch {
	case strings.HasPrefix(host, "tcp://"):
		host = "http://" + strings.TrimPrefix(host, "tcp://")
	case strings.HasPrefix(host, "http://"):
	default:
		return nil, fmt.Errorf("DOCKER_HOST must be tcp:// or http:// (docker-socket-proxy), got %q", host)
	}
	tr := &http.Transport{
		DialContext:           (&net.Dialer{Timeout: 5 * time.Second}).DialContext,
		ResponseHeaderTimeout: 0, // logs/wait streams
		MaxIdleConns:          8,
		IdleConnTimeout:       30 * time.Second,
	}
	return &Client{base: strings.TrimRight(host, "/"), http: &http.Client{Transport: tr}}, nil
}

func versionLess(a, b string) bool {
	pa, pb := strings.SplitN(a, ".", 2), strings.SplitN(b, ".", 2)
	ma, _ := strconv.Atoi(pa[0])
	mb, _ := strconv.Atoi(pb[0])
	if ma != mb {
		return ma < mb
	}
	na, nb := 0, 0
	if len(pa) > 1 {
		na, _ = strconv.Atoi(pa[1])
	}
	if len(pb) > 1 {
		nb, _ = strconv.Atoi(pb[1])
	}
	return na < nb
}

// apiVersion negotiates once: min(daemon ApiVersion, MaxAPIVersion), refusing daemons older than MinAPIVersion.
func (c *Client) apiVersion(ctx context.Context) (string, error) {
	c.mu.Lock()
	v := c.version
	c.mu.Unlock()
	if v != "" {
		return v, nil
	}
	var info struct {
		APIVersion    string `json:"ApiVersion"`
		MinAPIVersion string `json:"MinAPIVersion"`
	}
	if err := c.do(ctx, http.MethodGet, "/version", nil, nil, &info, false); err != nil {
		return "", err
	}
	v = info.APIVersion
	if v == "" || versionLess(v, MinAPIVersion) {
		return "", fmt.Errorf("docker API %q is older than %s", v, MinAPIVersion)
	}
	if versionLess(MaxAPIVersion, v) {
		v = MaxAPIVersion
		if info.MinAPIVersion != "" && versionLess(MaxAPIVersion, info.MinAPIVersion) {
			v = info.MinAPIVersion // daemon dropped our max version; its minimum still speaks these endpoints
		}
	}
	c.mu.Lock()
	c.version = v
	c.mu.Unlock()
	return v, nil
}

func (c *Client) request(ctx context.Context, method, path string, q url.Values, body any, versioned bool) (*http.Response, error) {
	p := path
	if versioned {
		v, err := c.apiVersion(ctx)
		if err != nil {
			return nil, err
		}
		p = "/v" + v + path
	}
	u := c.base + p
	if len(q) > 0 {
		u += "?" + q.Encode()
	}
	var rd io.Reader
	if body != nil {
		var buf bytes.Buffer
		enc := json.NewEncoder(&buf)
		enc.SetEscapeHTML(false) // the proxy rejects create bodies containing \u escapes
		if err := enc.Encode(body); err != nil {
			return nil, err
		}
		rd = &buf
	}
	req, err := http.NewRequestWithContext(ctx, method, u, rd)
	if err != nil {
		return nil, err
	}
	if body != nil {
		req.Header.Set("Content-Type", "application/json")
	}
	resp, err := c.http.Do(req)
	if err != nil {
		return nil, err
	}
	if resp.StatusCode >= 300 {
		defer resp.Body.Close()
		b, _ := io.ReadAll(io.LimitReader(resp.Body, 4096))
		var m struct {
			Message string `json:"message"`
		}
		msg := strings.TrimSpace(string(b))
		if json.Unmarshal(b, &m) == nil && m.Message != "" {
			msg = m.Message
		}
		if resp.StatusCode == http.StatusForbidden && msg == "" || strings.Contains(msg, "<html>") {
			msg = "refused by docker-socket-proxy"
		}
		return nil, &APIError{Status: resp.StatusCode, Message: msg, Path: path}
	}
	return resp, nil
}

func (c *Client) do(ctx context.Context, method, path string, q url.Values, body, out any, versioned bool) error {
	resp, err := c.request(ctx, method, path, q, body, versioned)
	if err != nil {
		return err
	}
	defer resp.Body.Close()
	if out == nil {
		_, _ = io.Copy(io.Discard, resp.Body)
		return nil
	}
	return json.NewDecoder(resp.Body).Decode(out)
}

// Ping checks the proxy.
func (c *Client) Ping(ctx context.Context) error {
	return c.do(ctx, http.MethodGet, "/_ping", nil, nil, nil, false)
}

// Container is an entry of /containers/json.
type Container struct {
	ID     string            `json:"Id"`
	Names  []string          `json:"Names"`
	Image  string            `json:"Image"`
	State  string            `json:"State"`
	Status string            `json:"Status"`
	Labels map[string]string `json:"Labels"`
}

// ListContainers lists containers matching all labels ("k=v" or "k").
func (c *Client) ListContainers(ctx context.Context, all bool, labels ...string) ([]Container, error) {
	q := url.Values{}
	if all {
		q.Set("all", "1")
	}
	if len(labels) > 0 {
		f, _ := json.Marshal(map[string][]string{"label": labels})
		q.Set("filters", string(f))
	}
	var out []Container
	return out, c.do(ctx, http.MethodGet, "/containers/json", q, nil, &out, true)
}

// ContainerJSON is the subset of inspect the agent uses.
type ContainerJSON struct {
	ID           string `json:"Id"`
	Name         string `json:"Name"`
	Image        string `json:"Image"`
	RestartCount int    `json:"RestartCount"`
	State        struct {
		Status     string `json:"Status"`
		Running    bool   `json:"Running"`
		ExitCode   int    `json:"ExitCode"`
		StartedAt  string `json:"StartedAt"`
		FinishedAt string `json:"FinishedAt"`
		Health     *struct {
			Status string `json:"Status"`
		} `json:"Health"`
	} `json:"State"`
	Config struct {
		Image  string            `json:"Image"`
		Labels map[string]string `json:"Labels"`
	} `json:"Config"`
	NetworkSettings struct {
		Networks map[string]struct {
			IPAddress string `json:"IPAddress"`
		} `json:"Networks"`
	} `json:"NetworkSettings"`
	Mounts []struct {
		Type        string `json:"Type"`
		Name        string `json:"Name"`
		Source      string `json:"Source"`
		Destination string `json:"Destination"`
	} `json:"Mounts"`
}

// Health returns healthy|unhealthy|starting|none.
func (c *ContainerJSON) Health() string {
	if c.State.Health == nil || c.State.Health.Status == "" {
		return "none"
	}
	return c.State.Health.Status
}

// Inspect a container.
func (c *Client) Inspect(ctx context.Context, id string) (*ContainerJSON, error) {
	var out ContainerJSON
	return &out, c.do(ctx, http.MethodGet, "/containers/"+url.PathEscape(id)+"/json", nil, nil, &out, true)
}

func (c *Client) action(ctx context.Context, id, action string, q url.Values) error {
	err := c.do(ctx, http.MethodPost, "/containers/"+url.PathEscape(id)+"/"+action, q, nil, nil, true)
	var ae *APIError
	if errors.As(err, &ae) && ae.Status == http.StatusNotModified {
		return nil
	}
	return err
}

// Restart a container with a stop timeout.
func (c *Client) Restart(ctx context.Context, id string, timeout time.Duration) error {
	return c.action(ctx, id, "restart", url.Values{"t": {strconv.Itoa(int(timeout.Seconds()))}})
}

// Start a container.
func (c *Client) Start(ctx context.Context, id string) error { return c.action(ctx, id, "start", nil) }

// Stop a container.
func (c *Client) Stop(ctx context.Context, id string, timeout time.Duration) error {
	return c.action(ctx, id, "stop", url.Values{"t": {strconv.Itoa(int(timeout.Seconds()))}})
}

// Kill a container.
func (c *Client) Kill(ctx context.Context, id string) error {
	err := c.action(ctx, id, "kill", nil)
	var ae *APIError
	if errors.As(err, &ae) && ae.Status == http.StatusConflict { // not running
		return nil
	}
	return err
}

// Remove a container (force).
func (c *Client) Remove(ctx context.Context, id string) error {
	// v=1: also remove the container's anonymous volumes (the backup image is postgres-based and declares
	// VOLUME /var/lib/postgresql/data — without it every backup/verify job leaves a volume behind)
	err := c.do(ctx, http.MethodDelete, "/containers/"+url.PathEscape(id), url.Values{"force": {"1"}, "v": {"1"}}, nil, nil, true)
	if IsNotFound(err) {
		return nil
	}
	return err
}

// Wait blocks until the container stops and returns its exit code.
func (c *Client) Wait(ctx context.Context, id string) (int, error) {
	var out struct {
		StatusCode int `json:"StatusCode"`
		Error      *struct {
			Message string `json:"Message"`
		} `json:"Error"`
	}
	if err := c.do(ctx, http.MethodPost, "/containers/"+url.PathEscape(id)+"/wait", nil, nil, &out, true); err != nil {
		return -1, err
	}
	if out.Error != nil && out.Error.Message != "" {
		return out.StatusCode, errors.New(out.Error.Message)
	}
	return out.StatusCode, nil
}

// Mount for container create (no Binds: the proxy rejects them).
type Mount struct {
	Type     string `json:"Type"` // bind | volume
	Source   string `json:"Source"`
	Target   string `json:"Target"`
	ReadOnly bool   `json:"ReadOnly"`
}

// CreateSpec is a one-off job container.
type CreateSpec struct {
	Image       string
	Cmd         []string
	Entrypoint  []string
	Env         []string
	User        string
	Labels      map[string]string
	Mounts      []Mount
	NetworkMode string
	MemoryBytes int64
}

// Create creates a one-off container; name must start with "rdlultra-job-" (the proxy enforces it).
func (c *Client) Create(ctx context.Context, name string, s CreateSpec) (string, error) {
	body := map[string]any{
		"Image":      s.Image,
		"Cmd":        s.Cmd,
		"Entrypoint": s.Entrypoint,
		"Env":        s.Env,
		"User":       s.User,
		"Labels":     s.Labels,
		"Tty":        false,
		"HostConfig": map[string]any{
			"Mounts":         s.Mounts,
			"NetworkMode":    s.NetworkMode,
			"CapDrop":        []string{"ALL"},
			"SecurityOpt":    []string{"no-new-privileges:true"},
			"ReadonlyRootfs": true,
			"Tmpfs":          map[string]string{"/tmp": "rw,noexec,nosuid,size=512m"},
			"Memory":         s.MemoryBytes,
			"AutoRemove":     false,
			"LogConfig":      map[string]any{"Type": "json-file", "Config": map[string]string{"max-size": "10m", "max-file": "2"}},
		},
	}
	var out struct {
		ID string `json:"Id"`
	}
	err := c.do(ctx, http.MethodPost, "/containers/create", url.Values{"name": {name}}, body, &out, true)
	return out.ID, err
}

// LogOptions for Logs.
type LogOptions struct {
	Follow     bool
	Tail       int
	Since      int64
	Timestamps bool
}

// LogLine is a demultiplexed log line.
type LogLine struct {
	Stream string
	Line   string
}

// Logs streams a container's logs line by line to fn until EOF, ctx end or fn returning an error.
func (c *Client) Logs(ctx context.Context, id string, o LogOptions, fn func(LogLine) error) error {
	q := url.Values{"stdout": {"1"}, "stderr": {"1"}}
	if o.Follow {
		q.Set("follow", "1")
	}
	if o.Tail > 0 {
		q.Set("tail", strconv.Itoa(o.Tail))
	} else {
		q.Set("tail", "all")
	}
	if o.Since > 0 {
		q.Set("since", strconv.FormatInt(o.Since, 10))
	}
	if o.Timestamps {
		q.Set("timestamps", "1")
	}
	resp, err := c.request(ctx, http.MethodGet, "/containers/"+url.PathEscape(id)+"/logs", q, nil, true)
	if err != nil {
		return err
	}
	defer resp.Body.Close()
	stop := context.AfterFunc(ctx, func() { resp.Body.Close() })
	defer stop()
	ct := resp.Header.Get("Content-Type")
	if strings.Contains(ct, "multiplexed") || !strings.Contains(ct, "raw-stream") {
		return demux(resp.Body, fn)
	}
	return splitLines(resp.Body, "stdout", fn)
}

// demux reads Docker's multiplexed stream (8-byte frame headers) and emits complete lines per stream.
func demux(r io.Reader, fn func(LogLine) error) error {
	br := bufio.NewReaderSize(r, 64<<10)
	partial := map[byte]*bytes.Buffer{1: {}, 2: {}}
	var hdr [8]byte
	emit := func(stream byte, final bool) error {
		buf := partial[stream]
		for {
			i := bytes.IndexByte(buf.Bytes(), '\n')
			if i < 0 {
				break
			}
			line := strings.TrimRight(string(buf.Next(i+1)), "\r\n")
			if err := fn(LogLine{Stream: streamName(stream), Line: line}); err != nil {
				return err
			}
		}
		if final && buf.Len() > 0 {
			line := buf.String()
			buf.Reset()
			return fn(LogLine{Stream: streamName(stream), Line: line})
		}
		if buf.Len() > 1<<20 { // runaway line without newline
			line := buf.String()
			buf.Reset()
			return fn(LogLine{Stream: streamName(stream), Line: line})
		}
		return nil
	}
	for {
		if _, err := io.ReadFull(br, hdr[:]); err != nil {
			if errors.Is(err, io.EOF) || errors.Is(err, io.ErrUnexpectedEOF) || errors.Is(err, net.ErrClosed) {
				_ = emit(1, true)
				return emit(2, true)
			}
			return err
		}
		stream := hdr[0]
		if stream != 1 && stream != 2 {
			stream = 1
		}
		n := binary.BigEndian.Uint32(hdr[4:])
		if _, err := io.CopyN(partial[stream], br, int64(n)); err != nil {
			_ = emit(stream, true)
			return nil
		}
		if err := emit(stream, false); err != nil {
			return err
		}
	}
}

func streamName(b byte) string {
	if b == 2 {
		return "stderr"
	}
	return "stdout"
}

func splitLines(r io.Reader, stream string, fn func(LogLine) error) error {
	sc := bufio.NewScanner(r)
	sc.Buffer(make([]byte, 64<<10), 1<<20)
	for sc.Scan() {
		if err := fn(LogLine{Stream: stream, Line: sc.Text()}); err != nil {
			return err
		}
	}
	return nil
}

// Stats is a one-shot resource sample.
type Stats struct {
	CPUPercent    float64 `json:"cpuPercent"`
	MemBytes      uint64  `json:"memBytes"`
	MemLimitBytes uint64  `json:"memLimitBytes"`
}

// Stats takes one sample (stream=false).
func (c *Client) Stats(ctx context.Context, id string) (*Stats, error) {
	var s struct {
		CPU struct {
			Usage struct {
				Total uint64 `json:"total_usage"`
			} `json:"cpu_usage"`
			System uint64 `json:"system_cpu_usage"`
			Online int    `json:"online_cpus"`
		} `json:"cpu_stats"`
		Pre struct {
			Usage struct {
				Total uint64 `json:"total_usage"`
			} `json:"cpu_usage"`
			System uint64 `json:"system_cpu_usage"`
		} `json:"precpu_stats"`
		Mem struct {
			Usage uint64            `json:"usage"`
			Limit uint64            `json:"limit"`
			Stats map[string]uint64 `json:"stats"`
		} `json:"memory_stats"`
	}
	if err := c.do(ctx, http.MethodGet, "/containers/"+url.PathEscape(id)+"/stats", url.Values{"stream": {"0"}}, nil, &s, true); err != nil {
		return nil, err
	}
	out := &Stats{MemBytes: s.Mem.Usage - s.Mem.Stats["inactive_file"], MemLimitBytes: s.Mem.Limit}
	if s.Mem.Stats["inactive_file"] > s.Mem.Usage {
		out.MemBytes = s.Mem.Usage
	}
	cpuDelta := float64(s.CPU.Usage.Total) - float64(s.Pre.Usage.Total)
	sysDelta := float64(s.CPU.System) - float64(s.Pre.System)
	if sysDelta > 0 && cpuDelta > 0 {
		online := s.CPU.Online
		if online == 0 {
			online = 1
		}
		out.CPUPercent = cpuDelta / sysDelta * float64(online) * 100
	}
	return out, nil
}

// Info is the subset of /info used for the host summary.
type Info struct {
	OperatingSystem string `json:"OperatingSystem"`
	KernelVersion   string `json:"KernelVersion"`
	ServerVersion   string `json:"ServerVersion"`
	NCPU            int    `json:"NCPU"`
	MemTotal        int64  `json:"MemTotal"`
}

// Info returns host information.
func (c *Client) Info(ctx context.Context) (*Info, error) {
	var out Info
	return &out, c.do(ctx, http.MethodGet, "/info", nil, nil, &out, true)
}

// PullImage pulls ref ("name@sha256:…" preferred) and reports progress lines.
func (c *Client) PullImage(ctx context.Context, ref string, progress func(string)) error {
	name, tagOrDigest := ref, ""
	if i := strings.Index(ref, "@"); i >= 0 {
		name, tagOrDigest = ref[:i], ref[i+1:]
	} else if i := strings.LastIndex(ref, ":"); i > strings.LastIndex(ref, "/") {
		name, tagOrDigest = ref[:i], ref[i+1:]
	}
	q := url.Values{"fromImage": {name}}
	if tagOrDigest != "" {
		q.Set("tag", tagOrDigest)
	}
	resp, err := c.request(ctx, http.MethodPost, "/images/create", q, nil, true)
	if err != nil {
		return err
	}
	defer resp.Body.Close()
	dec := json.NewDecoder(resp.Body)
	for {
		var m struct {
			Status string `json:"status"`
			Error  string `json:"error"`
		}
		if err := dec.Decode(&m); err != nil {
			if errors.Is(err, io.EOF) {
				return nil
			}
			return err
		}
		if m.Error != "" {
			return errors.New(m.Error)
		}
		if progress != nil && m.Status != "" {
			progress(m.Status)
		}
	}
}

// ImageInspect returns the image id and repo digests.
func (c *Client) ImageInspect(ctx context.Context, ref string) (id string, repoDigests []string, err error) {
	var out struct {
		ID          string   `json:"Id"`
		RepoDigests []string `json:"RepoDigests"`
	}
	err = c.do(ctx, http.MethodGet, "/images/"+ref+"/json", nil, nil, &out, true)
	return out.ID, out.RepoDigests, err
}
