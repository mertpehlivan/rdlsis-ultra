//go:build integration

// Integration test against a real docker-socket-proxy running infra/socket-proxy/haproxy.cfg.template.
// Run by agent/scripts/integration.sh (starts the proxy, then this test in a container on the same network):
//
//	ULTRA_IT_DOCKER_HOST=tcp://ultra-it-proxy:2375 ULTRA_IT_IMAGE=alpine:3.22 go test -tags integration ./internal/docker/
package docker

import (
	"context"
	"fmt"
	"io"
	"net/http"
	"os"
	"strings"
	"testing"
	"time"
)

func itClient(t *testing.T) (*Client, string) {
	host := os.Getenv("ULTRA_IT_DOCKER_HOST")
	if host == "" {
		t.Skip("ULTRA_IT_DOCKER_HOST not set")
	}
	c, err := New(host)
	if err != nil {
		t.Fatal(err)
	}
	return c, strings.Replace(host, "tcp://", "http://", 1)
}

func raw(t *testing.T, base, method, path, body string) int {
	t.Helper()
	req, _ := http.NewRequest(method, base+path, strings.NewReader(body))
	if body != "" {
		req.Header.Set("Content-Type", "application/json")
	}
	resp, err := http.DefaultClient.Do(req)
	if err != nil {
		t.Fatal(err)
	}
	io.Copy(io.Discard, resp.Body)
	resp.Body.Close()
	return resp.StatusCode
}

func TestProxyAllowList(t *testing.T) {
	c, base := itClient(t)
	ctx := context.Background()
	if err := c.Ping(ctx); err != nil {
		t.Fatalf("ping: %v", err)
	}
	v, err := c.apiVersion(ctx)
	if err != nil {
		t.Fatal(err)
	}
	t.Logf("negotiated API version %s", v)
	p := "/v" + v
	allowed := map[string]string{"GET " + p + "/containers/json": "", "GET " + p + "/info": "", "GET /_ping": "", "GET /version": ""}
	for k := range allowed {
		m, path, _ := strings.Cut(k, " ")
		if code := raw(t, base, m, path, ""); code != 200 {
			t.Errorf("%s → %d, want 200", k, code)
		}
	}
	forbidden := []string{
		"GET " + p + "/volumes", "POST " + p + "/volumes/prune", "DELETE " + p + "/volumes/x",
		"GET " + p + "/networks", "POST " + p + "/networks/create",
		"GET " + p + "/system/df", "POST " + p + "/system/prune", "POST " + p + "/containers/prune", "POST " + p + "/images/prune",
		"POST " + p + "/containers/abc/exec", "POST " + p + "/exec/abc/start",
		"POST " + p + "/build", "GET " + p + "/images/json", "DELETE " + p + "/images/alpine",
		"GET " + p + "/secrets", "GET " + p + "/swarm", "GET " + p + "/plugins", "POST " + p + "/containers/abc/update",
		"POST " + p + "/containers/abc/archive", "GET " + p + "/containers/abc/archive", "GET " + p + "/containers/abc/export",
		"POST " + p + "/containers/abc/attach", "POST " + p + "/commit", "GET " + p + "/events",
	}
	for _, k := range forbidden {
		m, path, _ := strings.Cut(k, " ")
		if code := raw(t, base, m, path, ""); code != 403 {
			t.Errorf("%s → %d, want 403", k, code)
		}
	}
	img := os.Getenv("ULTRA_IT_IMAGE")
	bad := map[string]string{
		"wrong name":        "name=evil",
		"privileged":        `{"Image":"` + img + `","HostConfig":{"Privileged":true}}`,
		"privileged (case)": `{"Image":"` + img + `","hostconfig":{"privileged" : true}}`,
		"capadd":            `{"Image":"` + img + `","HostConfig":{"CapAdd":["SYS_ADMIN"]}}`,
		"binds":             `{"Image":"` + img + `","HostConfig":{"Binds":["/:/host"]}}`,
		"bind outside":      `{"Image":"` + img + `","HostConfig":{"Mounts":[{"Type":"bind","Source":"/var/run/docker.sock","Target":"/s"}]}}`,
		"bind traversal":    `{"Image":"` + img + `","HostConfig":{"Mounts":[{"Type":"bind","Source":"/opt/rdlultra/../../etc","Target":"/s"}]}}`,
		"pid host":          `{"Image":"` + img + `","HostConfig":{"PidMode":"host"}}`,
		"net host":          `{"Image":"` + img + `","HostConfig":{"NetworkMode":"host"}}`,
		"devices":           `{"Image":"` + img + `","HostConfig":{"Devices":[{"PathOnHost":"/dev/sda"}]}}`,
		"unicode escape":    `{"Image":"` + img + `","HostConfig":{"Privileged":true}}`,
		"seccomp off":       `{"Image":"` + img + `","HostConfig":{"SecurityOpt":["seccomp=unconfined"]}}`,
		"too big":           `{"Image":"` + img + `","Env":["X=` + strings.Repeat("a", 17000) + `"]}`,
	}
	for name, body := range bad {
		q := "?name=rdlultra-job-it-bad"
		if name == "wrong name" {
			q, body = "?name=evil", `{"Image":"`+img+`"}`
		}
		if code := raw(t, base, "POST", p+"/containers/create"+q, body); code != 403 {
			t.Errorf("create %s → %d, want 403", name, code)
			raw(t, base, "DELETE", p+"/containers/rdlultra-job-it-bad?force=1", "")
		}
	}
}

func TestOneOffLifecycleThroughProxy(t *testing.T) {
	c, _ := itClient(t)
	ctx, cancel := context.WithTimeout(context.Background(), 2*time.Minute)
	defer cancel()
	img := os.Getenv("ULTRA_IT_IMAGE")
	if err := c.PullImage(ctx, img, nil); err != nil {
		t.Fatalf("pull: %v", err)
	}
	if id, _, err := c.ImageInspect(ctx, img); err != nil || id == "" {
		t.Fatalf("image inspect: %v", err)
	}
	vol := os.Getenv("ULTRA_IT_VOLUME") // named volume shared with the test container
	name := fmt.Sprintf("rdlultra-job-it-%d", time.Now().UnixNano())
	spec := CreateSpec{
		Image:       img,
		Entrypoint:  []string{"/bin/sh", "-c", `echo "out password=hunter2"; echo err >&2; ls /data >/dev/null; exit 3`},
		User:        "65534:65534",
		Labels:      map[string]string{"net.rdlultra.job": "it"},
		NetworkMode: "none",
	}
	if vol != "" {
		spec.Mounts = []Mount{{Type: "volume", Source: vol, Target: "/data", ReadOnly: true}}
	}
	id, err := c.Create(ctx, name, spec)
	if err != nil {
		t.Fatalf("create through proxy: %v", err)
	}
	defer c.Remove(context.Background(), id)
	if err := c.Start(ctx, id); err != nil {
		t.Fatal(err)
	}
	code, err := c.Wait(ctx, id)
	if err != nil || code != 3 {
		t.Fatalf("wait: %d %v", code, err)
	}
	var lines []LogLine
	if err := c.Logs(ctx, id, LogOptions{}, func(l LogLine) error { lines = append(lines, l); return nil }); err != nil {
		t.Fatal(err)
	}
	if len(lines) != 2 || lines[0].Stream == lines[1].Stream {
		t.Fatalf("demux: %+v", lines)
	}
	in, err := c.Inspect(ctx, id)
	if err != nil || in.State.ExitCode != 3 || in.Config.Labels["net.rdlultra.job"] != "it" {
		t.Fatalf("inspect: %+v %v", in, err)
	}
	// restart + stop + kill on a long-running container
	if err := c.Remove(ctx, id); err != nil {
		t.Fatal(err)
	}
	spec.Entrypoint = []string{"/bin/sh", "-c", "sleep 300"}
	id2, err := c.Create(ctx, name+"-b", spec)
	if err != nil {
		t.Fatal(err)
	}
	defer c.Remove(context.Background(), id2)
	if err := c.Start(ctx, id2); err != nil {
		t.Fatal(err)
	}
	if err := c.Restart(ctx, id2, time.Second); err != nil {
		t.Fatalf("restart: %v", err)
	}
	if in, _ := c.Inspect(ctx, id2); !in.State.Running {
		t.Fatal("not running after restart")
	}
	if _, err := c.Stats(ctx, id2); err != nil {
		t.Fatalf("stats: %v", err)
	}
	if err := c.Kill(ctx, id2); err != nil {
		t.Fatal(err)
	}
	if err := c.Remove(ctx, id2); err != nil {
		t.Fatal(err)
	}
	if _, err := c.Inspect(ctx, id2); !IsNotFound(err) {
		t.Fatalf("still present: %v", err)
	}
	cs, err := c.ListContainers(ctx, true, "net.rdlultra.job=it")
	if err != nil {
		t.Fatal(err)
	}
	for _, x := range cs {
		c.Remove(ctx, x.ID)
	}
}

// O4: secrets reach job containers on stdin (attach allowed for rdlultra-job-* and stdin only), and a labelled
// named volume can be created through a container mount (the proxy has no volumes API).
func TestStdinAttachAndLabelledVolumeThroughProxy(t *testing.T) {
	c, base := itClient(t)
	ctx, cancel := context.WithTimeout(context.Background(), 2*time.Minute)
	defer cancel()
	v, err := c.apiVersion(ctx)
	if err != nil {
		t.Fatal(err)
	}
	img := os.Getenv("ULTRA_IT_IMAGE")
	name := fmt.Sprintf("rdlultra-job-it-stdin-%d", time.Now().UnixNano())
	vol := fmt.Sprintf("ultra-it-labelled-%d", time.Now().UnixNano())
	spec := CreateSpec{
		Image:      img,
		Entrypoint: []string{"/bin/sh", "-c", `read -r line; echo "got=$line"; ls -d /kept`},
		User:       "65534:65534", Labels: map[string]string{"net.rdlultra.job": "it"}, NetworkMode: "none", OpenStdin: true,
		Mounts: []Mount{{Type: "volume", Source: vol, Target: "/kept", VolumeOptions: &VolumeOptions{Labels: map[string]string{"net.rdlultra.job": "it", "net.rdlultra.kept-before-restore": "it"}}}},
	}
	id, err := c.Create(ctx, name, spec)
	if err != nil {
		t.Fatalf("create: %v", err)
	}
	defer c.Remove(context.Background(), id)
	// reading output through attach is refused
	if code := raw(t, base, "POST", "/v"+v+"/containers/"+name+"/attach?stream=1&stdout=1", ""); code != 403 {
		t.Errorf("attach stdout → %d, want 403", code)
	}
	in, err := c.AttachStdin(ctx, name)
	if err != nil {
		t.Fatalf("attach: %v", err)
	}
	if err := c.Start(ctx, id); err != nil {
		t.Fatal(err)
	}
	if _, err := in.Write([]byte("s3cr3t-over-stdin\n")); err != nil {
		t.Fatal(err)
	}
	in.Close()
	code, err := c.Wait(ctx, id)
	if err != nil || code != 0 {
		t.Fatalf("wait: %d %v", code, err)
	}
	var out []string
	_ = c.Logs(ctx, id, LogOptions{}, func(l LogLine) error { out = append(out, l.Line); return nil })
	if len(out) == 0 || out[0] != "got=s3cr3t-over-stdin" {
		t.Fatalf("stdin not delivered: %q", out)
	}
	ins, _ := c.Inspect(ctx, id)
	if len(ins.Mounts) != 1 || ins.Mounts[0].Name != vol {
		t.Fatalf("mounts %+v", ins.Mounts)
	}
	t.Logf("LABELLED_VOLUME=%s", vol)
}
