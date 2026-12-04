// Package cli is the host "ultra" command (break-glass path when the panel is unavailable). It talks to the
// agent over its root-only unix socket and signs requests with the same key as the API; the agent records
// them with source "cli".
package cli

import (
	"bufio"
	"bytes"
	"context"
	"encoding/json"
	"errors"
	"flag"
	"fmt"
	"io"
	"net"
	"net/http"
	"net/url"
	"os"
	"os/user"
	"path/filepath"
	"strings"
	"text/tabwriter"
	"time"

	"rdlultra.net/agent/internal/auth"
	"rdlultra.net/agent/internal/config"
	"rdlultra.net/agent/internal/version"
)

const usage = `ultra — RDL Ultra host CLI (break-glass; every action is recorded as source "cli")

  ultra status                          overview
  ultra services                        containers, health, restarts
  ultra logs <service> [-n N] [-f]      redacted logs
  ultra restart <service> -r REASON     restart api|web|valkey|caddy
  ultra maintenance on|off -r REASON    visitor 503 page on/off
  ultra backup -r REASON                full backup now (verified)
  ultra backups                         list backups
  ultra verify [<backup-id>|latest]     verify a backup
  ultra diag [-o FILE]                  redacted diagnostic bundle (zip)
  ultra jobs | job <id> [-f]            job list / detail (follow logs)
  ultra cancel <id> -r REASON           cancel a running job
  ultra lock | lock break -r REASON     operations lock (break only when stale)
  ultra heartbeat                       fleet heartbeat payload preview (K28)
  ultra ops                             operation catalogue
  ultra version

Not yet available: restore (O4), update/rollback (O5), admin reset-mfa / export-migration (O7).
Global: --socket PATH  --key-file PATH  --json
`

type client struct {
	http *http.Client
	key  []byte
	json bool
	out  io.Writer
}

// Main runs the CLI and returns the exit code.
func Main(args []string) int {
	cfg, err := config.Load()
	if err != nil {
		fmt.Fprintln(os.Stderr, err)
		return 2
	}
	gf := flag.NewFlagSet("ultra", flag.ContinueOnError)
	gf.SetOutput(io.Discard)
	socket := gf.String("socket", cfg.Socket, "")
	keyFile := gf.String("key-file", cfg.KeyFiles[0], "")
	asJSON := gf.Bool("json", false, "")
	if err := gf.Parse(args); err != nil || gf.NArg() == 0 || gf.Arg(0) == "help" || gf.Arg(0) == "-h" {
		fmt.Print(usage)
		if gf.NArg() == 0 {
			return 2
		}
		return 0
	}
	rest := gf.Args()
	if rest[0] == "version" {
		fmt.Println(version.Version)
		return 0
	}
	switch rest[0] {
	case "restore":
		return notYet("restore", "O4")
	case "update", "rollback":
		return notYet(rest[0], "O5")
	case "admin", "export-migration":
		return notYet(rest[0], "O7")
	}
	kb, err := os.ReadFile(*keyFile)
	if err != nil {
		fmt.Fprintf(os.Stderr, "cannot read the agent key (%v). Run as root on the Ultra host.\n", err)
		return 2
	}
	key, err := auth.DecodeKey(kb)
	if err != nil {
		fmt.Fprintln(os.Stderr, err)
		return 2
	}
	c := &client{key: key, json: *asJSON, out: os.Stdout, http: &http.Client{Transport: &http.Transport{
		DialContext: func(ctx context.Context, _, _ string) (net.Conn, error) {
			return (&net.Dialer{Timeout: 5 * time.Second}).DialContext(ctx, "unix", *socket)
		},
	}}}
	if err := c.run(rest); err != nil {
		var ee exitErr
		if errors.As(err, &ee) {
			return int(ee)
		}
		fmt.Fprintln(os.Stderr, "ultra:", err)
		return 1
	}
	return 0
}

type exitErr int

func (e exitErr) Error() string { return fmt.Sprintf("exit %d", int(e)) }

func notYet(cmd, phase string) int {
	fmt.Fprintf(os.Stderr, "ultra %s is not available yet (planned for phase %s). Emergency procedure: see infra/README.md.\n", cmd, phase)
	return 3
}

func actor() string {
	name := os.Getenv("SUDO_USER")
	if name == "" {
		if u, err := user.Current(); err == nil {
			name = u.Username
		}
	}
	host, _ := os.Hostname()
	return "cli:" + name + "@" + host
}

// apiError is a decoded problem document.
type apiError struct {
	Status int
	Code   string `json:"code"`
	Detail string `json:"detail"`
	Title  string `json:"title"`
	Raw    map[string]any
}

func (e *apiError) Error() string {
	if e.Detail != "" {
		return fmt.Sprintf("%s: %s", e.Code, e.Detail)
	}
	return fmt.Sprintf("%s (%d)", e.Code, e.Status)
}

func (c *client) do(method, path string, body any, headers map[string]string) (*http.Response, error) {
	var b []byte
	if body != nil {
		var err error
		if b, err = json.Marshal(body); err != nil {
			return nil, err
		}
	}
	req, err := http.NewRequest(method, "http://agent"+path, bytes.NewReader(b))
	if err != nil {
		return nil, err
	}
	if body != nil {
		req.Header.Set("Content-Type", "application/json")
	}
	for k, v := range headers {
		req.Header.Set(k, v)
	}
	if err := auth.SignRequest(req, c.key, b, time.Now()); err != nil {
		return nil, err
	}
	resp, err := c.http.Do(req)
	if err != nil {
		return nil, fmt.Errorf("agent not reachable (%w). Is the ultra-agent container running? (docker ps)", err)
	}
	if resp.StatusCode >= 300 {
		defer resp.Body.Close()
		ae := &apiError{Status: resp.StatusCode}
		raw, _ := io.ReadAll(io.LimitReader(resp.Body, 1<<20))
		_ = json.Unmarshal(raw, ae)
		_ = json.Unmarshal(raw, &ae.Raw)
		return nil, ae
	}
	return resp, nil
}

func (c *client) getJSON(path string, out any) error {
	resp, err := c.do(http.MethodGet, path, nil, nil)
	if err != nil {
		return err
	}
	defer resp.Body.Close()
	return json.NewDecoder(resp.Body).Decode(out)
}

func (c *client) print(v any) {
	enc := json.NewEncoder(c.out)
	enc.SetIndent("", "  ")
	enc.SetEscapeHTML(false)
	_ = enc.Encode(v)
}

func flags(name string, args []string) (*flag.FlagSet, *string, *bool, *int, *string) {
	fs := flag.NewFlagSet(name, flag.ContinueOnError)
	reason := fs.String("r", "", "reason")
	fs.StringVar(reason, "reason", "", "reason")
	follow := fs.Bool("f", false, "follow")
	n := fs.Int("n", 200, "lines")
	out := fs.String("o", "", "output file")
	// allow flags after positional arguments
	var pos, fl []string
	for i := 0; i < len(args); i++ {
		a := args[i]
		if strings.HasPrefix(a, "-") {
			fl = append(fl, a)
			if (a == "-r" || a == "--reason" || a == "-n" || a == "-o") && i+1 < len(args) {
				fl = append(fl, args[i+1])
				i++
			}
		} else {
			pos = append(pos, a)
		}
	}
	_ = fs.Parse(append(fl, pos...))
	return fs, reason, follow, n, out
}

func (c *client) run(args []string) error {
	cmd := args[0]
	fs, reason, follow, n, out := flags(cmd, args[1:])
	pos := fs.Args()
	switch cmd {
	case "status":
		var st map[string]any
		if err := c.getJSON("/v1/status", &st); err != nil {
			return err
		}
		if c.json {
			c.print(st)
			return nil
		}
		return printStatus(c.out, st)
	case "services":
		var v struct {
			Services []map[string]any `json:"services"`
		}
		if err := c.getJSON("/v1/services?stats=1", &v); err != nil {
			return err
		}
		if c.json {
			c.print(v)
			return nil
		}
		tw := tabwriter.NewWriter(c.out, 0, 2, 2, ' ', 0)
		fmt.Fprintln(tw, "SERVICE\tSTATE\tHEALTH\tRESTARTS\tSTARTED\tIMAGE")
		for _, s := range v.Services {
			fmt.Fprintf(tw, "%v\t%v\t%v\t%v\t%v\t%v\n", s["name"], s["state"], s["health"], s["restartCount"], s["startedAt"], s["image"])
		}
		return tw.Flush()
	case "logs":
		if len(pos) != 1 {
			return errors.New("usage: ultra logs <service> [-n N] [-f]")
		}
		return c.logs(pos[0], *n, *follow)
	case "restart":
		if len(pos) != 1 {
			return errors.New("usage: ultra restart <service> -r REASON")
		}
		return c.submitAndFollow("service.restart", map[string]any{"service": pos[0]}, *reason)
	case "maintenance":
		if len(pos) != 1 || (pos[0] != "on" && pos[0] != "off") {
			return errors.New("usage: ultra maintenance on|off -r REASON")
		}
		return c.submitAndFollow("maintenance."+pos[0], map[string]any{}, *reason)
	case "backup":
		return c.submitAndFollow("backup.run", map[string]any{}, *reason)
	case "backups":
		var v map[string]any
		if err := c.getJSON("/v1/backups", &v); err != nil {
			return err
		}
		if c.json {
			c.print(v)
			return nil
		}
		tw := tabwriter.NewWriter(c.out, 0, 2, 2, ' ', 0)
		fmt.Fprintf(tw, "latest: %v\n", v["latest"])
		fmt.Fprintln(tw, "ID\tSTATUS\tSIZE\tENCRYPTION\tSCHEMA")
		bs, _ := v["backups"].([]any)
		for _, b := range bs {
			m, _ := b.(map[string]any)
			size, _ := m["sizeBytes"].(float64)
			fmt.Fprintf(tw, "%v\t%v\t%.1f MiB\t%v\t%v\n", m["id"], m["status"], size/(1<<20), m["encryption"], m["schemaVersion"])
		}
		return tw.Flush()
	case "verify":
		b := "latest"
		if len(pos) == 1 {
			b = pos[0]
		}
		return c.submitAndFollow("backup.verify", map[string]any{"backup": b}, *reason)
	case "diag":
		return c.diag(*out)
	case "jobs":
		var v struct {
			Jobs []map[string]any `json:"jobs"`
		}
		if err := c.getJSON("/v1/jobs?limit=30", &v); err != nil {
			return err
		}
		if c.json {
			c.print(v)
			return nil
		}
		tw := tabwriter.NewWriter(c.out, 0, 2, 2, ' ', 0)
		fmt.Fprintln(tw, "ID\tTYPE\tSTATE\tSOURCE\tBY\tCREATED")
		for _, j := range v.Jobs {
			fmt.Fprintf(tw, "%v\t%v\t%v\t%v\t%v\t%v\n", j["id"], j["type"], j["state"], j["source"], j["requestedBy"], j["createdAt"])
		}
		return tw.Flush()
	case "job":
		if len(pos) != 1 {
			return errors.New("usage: ultra job <id> [-f]")
		}
		if *follow {
			return c.follow(pos[0])
		}
		var j map[string]any
		if err := c.getJSON("/v1/jobs/"+url.PathEscape(pos[0]), &j); err != nil {
			return err
		}
		c.print(j)
		return nil
	case "cancel":
		if len(pos) != 1 {
			return errors.New("usage: ultra cancel <id> -r REASON")
		}
		resp, err := c.do(http.MethodPost, "/v1/jobs/"+url.PathEscape(pos[0])+"/cancel", map[string]any{"requestedBy": actor(), "reason": *reason}, nil)
		if err != nil {
			return err
		}
		resp.Body.Close()
		fmt.Fprintln(c.out, "cancel requested; the job is reported CANCELLED once its work has really stopped")
		return c.follow(pos[0])
	case "lock":
		if len(pos) == 1 && pos[0] == "break" {
			resp, err := c.do(http.MethodPost, "/v1/lock/break", map[string]any{"requestedBy": actor(), "reason": *reason}, nil)
			if err != nil {
				return err
			}
			defer resp.Body.Close()
			var v any
			_ = json.NewDecoder(resp.Body).Decode(&v)
			c.print(v)
			return nil
		}
		var v any
		if err := c.getJSON("/v1/lock", &v); err != nil {
			return err
		}
		c.print(v)
		return nil
	case "heartbeat":
		var v any
		if err := c.getJSON("/v1/heartbeat/preview", &v); err != nil {
			return err
		}
		c.print(v)
		return nil
	case "ops":
		var v any
		if err := c.getJSON("/v1/ops", &v); err != nil {
			return err
		}
		c.print(v)
		return nil
	}
	fmt.Fprint(os.Stderr, usage)
	return exitErr(2)
}

func (c *client) submit(typ string, params map[string]any, reason string) (map[string]any, error) {
	if reason == "" && typ == "backup.run" {
		reason = "manual backup from the host CLI"
	}
	body := map[string]any{"type": typ, "params": params, "requestedBy": actor(), "reason": reason}
	resp, err := c.do(http.MethodPost, "/v1/jobs", body, map[string]string{"Idempotency-Key": auth.NewNonce()})
	if err != nil {
		var ae *apiError
		if errors.As(err, &ae) && ae.Code == "reason_required" {
			return nil, errors.New("this operation needs a written reason: add -r \"…\"")
		}
		return nil, err
	}
	defer resp.Body.Close()
	var j map[string]any
	return j, json.NewDecoder(resp.Body).Decode(&j)
}

func (c *client) submitAndFollow(typ string, params map[string]any, reason string) error {
	j, err := c.submit(typ, params, reason)
	if err != nil {
		return err
	}
	fmt.Fprintf(os.Stderr, "job %v (%s) started; Ctrl-C stops watching, not the job\n", j["id"], typ)
	return c.follow(fmt.Sprint(j["id"]))
}

// follow long-polls the job log until the job is terminal; exit code 0 only on SUCCEEDED.
func (c *client) follow(id string) error {
	after := int64(0)
	for {
		var v struct {
			Lines []struct {
				Seq   int64     `json:"seq"`
				TS    time.Time `json:"ts"`
				Level string    `json:"level"`
				Step  string    `json:"step"`
				Msg   string    `json:"msg"`
			} `json:"lines"`
			NextAfter int64  `json:"nextAfter"`
			State     string `json:"state"`
			Terminal  bool   `json:"terminal"`
		}
		if err := c.getJSON(fmt.Sprintf("/v1/jobs/%s/logs?after=%d&wait=25", url.PathEscape(id), after), &v); err != nil {
			return err
		}
		for _, l := range v.Lines {
			step := ""
			if l.Step != "" {
				step = "[" + l.Step + "] "
			}
			fmt.Fprintf(c.out, "%s %-5s %s%s\n", l.TS.Local().Format("15:04:05"), l.Level, step, l.Msg)
		}
		after = v.NextAfter
		if v.Terminal && len(v.Lines) == 0 {
			fmt.Fprintf(c.out, "job %s: %s\n", id, v.State)
			if v.State == "SUCCEEDED" {
				return nil
			}
			return exitErr(1)
		}
	}
}

func (c *client) logs(svc string, n int, follow bool) error {
	q := fmt.Sprintf("/v1/services/%s/logs?tail=%d", url.PathEscape(svc), n)
	if !follow {
		var v struct {
			Lines []map[string]string `json:"lines"`
		}
		if err := c.getJSON(q, &v); err != nil {
			return err
		}
		for _, l := range v.Lines {
			fmt.Fprintf(c.out, "%s %s\n", l["ts"], l["line"])
		}
		return nil
	}
	resp, err := c.do(http.MethodGet, q+"&follow=1", nil, map[string]string{"Accept": "text/event-stream"})
	if err != nil {
		return err
	}
	defer resp.Body.Close()
	sc := bufio.NewScanner(resp.Body)
	sc.Buffer(make([]byte, 64<<10), 1<<20)
	for sc.Scan() {
		if data, ok := strings.CutPrefix(sc.Text(), "data: "); ok {
			var l map[string]string
			if json.Unmarshal([]byte(data), &l) == nil && l["line"] != "" {
				fmt.Fprintf(c.out, "%s %s\n", l["ts"], l["line"])
			}
		}
	}
	return sc.Err()
}

func (c *client) diag(out string) error {
	j, err := c.submit("diag.bundle", map[string]any{}, "diagnostic bundle from the host CLI")
	if err != nil {
		return err
	}
	id := fmt.Sprint(j["id"])
	if err := c.follow(id); err != nil {
		return err
	}
	resp, err := c.do(http.MethodGet, "/v1/jobs/"+id+"/artifact", nil, nil)
	if err != nil {
		return err
	}
	defer resp.Body.Close()
	if out == "" {
		out = "ultra-diag-" + time.Now().UTC().Format("20060102T150405Z") + ".zip"
	}
	out = filepath.Clean(out)
	f, err := os.OpenFile(out, os.O_WRONLY|os.O_CREATE|os.O_EXCL, 0o600)
	if err != nil {
		return err
	}
	defer f.Close()
	if _, err := io.Copy(f, resp.Body); err != nil {
		return err
	}
	fmt.Fprintf(c.out, "saved %s (sha256 %s)\n", out, resp.Header.Get("X-Ultra-Artifact-Sha256"))
	return nil
}

func printStatus(w io.Writer, st map[string]any) error {
	get := func(m any, k string) any {
		if mm, ok := m.(map[string]any); ok {
			return mm[k]
		}
		return nil
	}
	fmt.Fprintf(w, "RDL Ultra %v (%v)   agent %v\n", get(st["release"], "version"), get(st["release"], "channel"), get(st["agent"], "version"))
	if h := st["host"]; h != nil {
		fmt.Fprintf(w, "host       %v, kernel %v, docker %v, %v CPU\n", get(h, "os"), get(h, "kernel"), get(h, "dockerVersion"), get(h, "cpus"))
	}
	if d := st["disk"]; d != nil {
		fmt.Fprintf(w, "disk       %v%% used on %v\n", get(d, "usedPercent"), get(d, "path"))
	}
	fmt.Fprintf(w, "maintenance %v\n", get(st["maintenance"], "enabled"))
	if b := st["backup"]; b != nil {
		fmt.Fprintf(w, "backup     latest %v (%v), WAL age %vs, RPO ok %v\n", get(b, "latest"), get(b, "latestStatus"), get(b, "walAgeSeconds"), get(b, "rpoOk"))
	}
	if c := st["cert"]; c != nil {
		fmt.Fprintf(w, "cert       %v expires in %v days\n", get(c, "domain"), get(c, "daysLeft"))
	}
	if l := st["lock"]; l != nil {
		fmt.Fprintf(w, "lock       held by %v (%v), stale %v\n", get(l, "type"), get(l, "jobId"), get(l, "stale"))
	}
	tw := tabwriter.NewWriter(w, 0, 2, 2, ' ', 0)
	fmt.Fprintln(tw, "\nSERVICE\tSTATE\tHEALTH\tRESTARTS")
	svcs, _ := st["services"].([]any)
	for _, s := range svcs {
		fmt.Fprintf(tw, "%v\t%v\t%v\t%v\n", get(s, "name"), get(s, "state"), get(s, "health"), get(s, "restartCount"))
	}
	if ps, _ := st["problems"].([]any); len(ps) > 0 {
		fmt.Fprintln(tw, "\nPROBLEMS")
		for _, p := range ps {
			fmt.Fprintf(tw, "%v\t%v\t%v\n", get(p, "section"), get(p, "code"), get(p, "detail"))
		}
	}
	return tw.Flush()
}
