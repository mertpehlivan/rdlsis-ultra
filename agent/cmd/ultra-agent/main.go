// Command ultra-agent is the RDL Ultra host agent (K32). One static binary:
//
//	ultra-agent serve          run the agent (inside its container)
//	ultra-agent healthcheck    container healthcheck
//	ultra-agent version
//	ultra-agent ultra <cmd>    host CLI (also when the binary is installed/called as "ultra")
package main

import (
	"context"
	"errors"
	"fmt"
	"log/slog"
	"net"
	"net/http"
	"os"
	"os/signal"
	"path/filepath"
	"strings"
	"syscall"
	"time"

	"rdlultra.net/agent/internal/auth"
	"rdlultra.net/agent/internal/cli"
	"rdlultra.net/agent/internal/config"
	"rdlultra.net/agent/internal/docker"
	"rdlultra.net/agent/internal/fsutil"
	"rdlultra.net/agent/internal/jobs"
	"rdlultra.net/agent/internal/ops"
	"rdlultra.net/agent/internal/server"
	"rdlultra.net/agent/internal/version"
)

func main() {
	if strings.TrimSuffix(filepath.Base(os.Args[0]), ".exe") == "ultra" {
		os.Exit(cli.Main(os.Args[1:]))
	}
	if len(os.Args) < 2 {
		fmt.Fprintln(os.Stderr, "usage: ultra-agent serve | healthcheck | version | ultra <command>")
		os.Exit(2)
	}
	switch os.Args[1] {
	case "serve":
		if err := serve(); err != nil {
			slog.Error("agent stopped", "err", err)
			os.Exit(1)
		}
	case "healthcheck":
		os.Exit(healthcheck())
	case "version":
		fmt.Println(version.Version)
	case "ultra":
		os.Exit(cli.Main(os.Args[2:]))
	default:
		fmt.Fprintf(os.Stderr, "unknown command %q\n", os.Args[1])
		os.Exit(2)
	}
}

func healthcheck() int {
	addr := os.Getenv("ULTRA_AGENT_HEALTH_ADDR")
	if addr == "" {
		cfg, err := config.Load()
		if err != nil {
			return 1
		}
		// the health endpoint is also served on the unix socket, which works whatever address TCP is bound to
		c := &http.Client{Timeout: 3 * time.Second, Transport: &http.Transport{DialContext: func(ctx context.Context, _, _ string) (net.Conn, error) {
			return (&net.Dialer{}).DialContext(ctx, "unix", cfg.Socket)
		}}}
		resp, err := c.Get("http://agent/v1/health")
		if err != nil {
			fmt.Fprintln(os.Stderr, err)
			return 1
		}
		resp.Body.Close()
		if resp.StatusCode != http.StatusOK {
			return 1
		}
		return 0
	}
	resp, err := (&http.Client{Timeout: 3 * time.Second}).Get("http://" + addr + "/v1/health")
	if err != nil || resp.StatusCode != http.StatusOK {
		return 1
	}
	return 0
}

func serve() error {
	slog.SetDefault(slog.New(slog.NewJSONHandler(os.Stdout, &slog.HandlerOptions{Level: slog.LevelInfo})))
	syscall.Umask(0o077) // every file the agent creates is private unless it sets a mode explicitly
	cfg, err := config.Load()
	if err != nil {
		return err
	}
	for _, d := range []string{cfg.StateDir(), cfg.ArtifactsDir(), filepath.Dir(cfg.Socket)} {
		if err := fsutil.MkdirPrivate(d, 0o700); err != nil {
			return fmt.Errorf("prepare %s: %w", d, err)
		}
	}
	now := time.Now
	keys := &auth.FileKeys{Paths: cfg.KeyFiles}
	if len(keys.Keys()) == 0 {
		return fmt.Errorf("no readable agent key in %v", cfg.KeyFiles)
	}
	dc, err := docker.New(cfg.DockerHost)
	if err != nil {
		return err
	}
	store, err := jobs.OpenStore(cfg.StateDir())
	if err != nil {
		return err
	}
	lock, err := jobs.NewLockManager(cfg.StateDir(), cfg.StaleAfter, now)
	if err != nil {
		return err
	}
	svc := ops.New(cfg, dc, now)
	engine := jobs.NewEngine(store, lock, svc.Ops(), now)
	engine.ArtifactsDir = cfg.ArtifactsDir()
	engine.Cleanup = svc.Cleanup
	svc.Engine = engine
	if n := store.Prune(now().Add(-180*24*time.Hour), cfg.ArtifactsDir()); n > 0 {
		slog.Info("pruned old jobs", "count", n)
	}
	go pruneArtifacts(cfg.ArtifactsDir())

	ctx, stop := signal.NotifyContext(context.Background(), syscall.SIGTERM, syscall.SIGINT)
	defer stop()
	engine.Recover(ctx)

	srv := &server.Server{Ops: svc, Engine: engine, Verifier: &auth.Verifier{
		Keys: keys, Window: auth.DefaultWindow, Nonces: auth.NewNonceCache(2*auth.DefaultWindow, 100000), Now: now, NotBefore: now(),
	}}
	h := srv.Handler()

	listenAddr, err := resolveListen(ctx, cfg, dc)
	if err != nil {
		return err
	}
	tcpLn, err := net.Listen("tcp", listenAddr)
	if err != nil {
		return err
	}
	_ = os.Remove(cfg.Socket)
	unixLn, err := net.Listen("unix", cfg.Socket)
	if err != nil {
		return err
	}
	if err := os.Chmod(cfg.Socket, 0o600); err != nil {
		return err
	}
	servers := []*http.Server{
		{Handler: server.WithSource("panel", h), ReadHeaderTimeout: 10 * time.Second},
		{Handler: server.WithSource("cli", h), ReadHeaderTimeout: 10 * time.Second},
	}
	errCh := make(chan error, 2)
	go func() { errCh <- servers[0].Serve(tcpLn) }()
	go func() { errCh <- servers[1].Serve(unixLn) }()
	slog.Info("ultra-agent listening", "version", version.Version, "tcp", tcpLn.Addr().String(), "socket", cfg.Socket, "docker", cfg.DockerHost)

	select {
	case <-ctx.Done():
	case err := <-errCh:
		if !errors.Is(err, http.ErrServerClosed) {
			slog.Error("listener failed", "err", err)
		}
	}
	shutdownCtx, cancel := context.WithTimeout(context.Background(), 45*time.Second)
	defer cancel()
	for _, s := range servers {
		_ = s.Shutdown(shutdownCtx)
	}
	engine.Shutdown(shutdownCtx) // unfinished jobs are recovered on the next start
	_ = os.Remove(cfg.Socket)
	return nil
}

// resolveListen binds to the agent's own address on the ops network when ULTRA_AGENT_BIND_NETWORK is set, so the
// agent is not reachable from the docker-socket-proxy network. Fails closed if the address cannot be found.
func resolveListen(ctx context.Context, cfg *config.Config, dc *docker.Client) (string, error) {
	if cfg.BindNetwork == "" {
		return cfg.Listen, nil
	}
	_, port, err := net.SplitHostPort(cfg.Listen)
	if err != nil {
		return "", err
	}
	host, _ := os.Hostname()
	deadline := time.Now().Add(60 * time.Second)
	for {
		in, err := dc.Inspect(ctx, host)
		if err == nil {
			if n, ok := in.NetworkSettings.Networks[cfg.BindNetwork]; ok && n.IPAddress != "" {
				return net.JoinHostPort(n.IPAddress, port), nil
			}
			err = fmt.Errorf("container is not attached to network %s", cfg.BindNetwork)
		}
		if time.Now().After(deadline) {
			return "", fmt.Errorf("cannot resolve bind address on %s: %w", cfg.BindNetwork, err)
		}
		slog.Warn("waiting for bind address", "network", cfg.BindNetwork, "err", err)
		select {
		case <-ctx.Done():
			return "", ctx.Err()
		case <-time.After(3 * time.Second):
		}
	}
}

func pruneArtifacts(dir string) {
	for {
		entries, _ := os.ReadDir(dir)
		for _, e := range entries {
			if info, err := e.Info(); err == nil && time.Since(info.ModTime()) > 7*24*time.Hour {
				_ = os.RemoveAll(filepath.Join(dir, e.Name()))
			}
		}
		time.Sleep(6 * time.Hour)
	}
}
