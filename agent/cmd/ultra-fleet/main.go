// Command ultra-fleet is the vendor-side fleet board of K28 (fleet/README.md): it receives signed daily heartbeats
// and shows them to an operator. View only — there is no command channel to installations.
//
//	ultra-fleet serve                                   run the board (environment: FLEET_*)
//	ultra-fleet operator init --user U --out FILE [--stdin]
//	                                                    create the operator file (password from stdin, TOTP secret)
//	ultra-fleet forget <installationId>                 drop the enrolled key (re-enrolled on the next heartbeat)
//	ultra-fleet healthcheck                             container healthcheck (GET /healthz)
//	ultra-fleet version
package main

import (
	"bufio"
	"context"
	"encoding/json"
	"flag"
	"fmt"
	"io"
	"log/slog"
	"net"
	"net/http"
	"os"
	"os/signal"
	"strings"
	"syscall"
	"time"

	"rdlultra.net/agent/internal/fleet"
	"rdlultra.net/agent/internal/fsutil"
	"rdlultra.net/agent/internal/version"
)

func main() {
	if len(os.Args) < 2 {
		usage()
		os.Exit(2)
	}
	switch os.Args[1] {
	case "serve":
		if err := serve(); err != nil {
			slog.Error("fleet board stopped", "err", err)
			os.Exit(1)
		}
	case "operator":
		os.Exit(operatorCmd(os.Args[2:], os.Stdin, os.Stdout))
	case "forget":
		os.Exit(forget(os.Args[2:]))
	case "healthcheck":
		os.Exit(healthcheck())
	case "version":
		fmt.Println(version.Version)
	default:
		usage()
		os.Exit(2)
	}
}

func usage() {
	fmt.Fprintln(os.Stderr, "usage: ultra-fleet serve | operator init --user U --out FILE [--stdin] | forget <installationId> | healthcheck | version")
}

func serve() error {
	cfg, err := fleet.ConfigFromEnv()
	if err != nil {
		return err
	}
	op, err := fleet.LoadOperator(cfg.OperatorFile)
	if err != nil {
		return err
	}
	st, err := fleet.OpenStore(cfg.Data)
	if err != nil {
		return err
	}
	lg := slog.New(slog.NewTextHandler(os.Stdout, nil))
	srv, err := fleet.New(cfg, st, fleet.NewAuth(op, time.Now), time.Now, lg)
	if err != nil {
		return err
	}
	hs := srv.HTTPServer()
	ctx, stop := signal.NotifyContext(context.Background(), syscall.SIGINT, syscall.SIGTERM)
	defer stop()
	errCh := make(chan error, 1)
	go func() { errCh <- hs.ListenAndServe() }()
	lg.Info("fleet board listening", "listen", cfg.Listen, "version", version.Version, "installations", len(st.List()))
	select {
	case err := <-errCh:
		return err
	case <-ctx.Done():
	}
	sctx, cancel := context.WithTimeout(context.Background(), 10*time.Second)
	defer cancel()
	return hs.Shutdown(sctx)
}

func operatorCmd(args []string, in io.Reader, out io.Writer) int {
	if len(args) < 1 || args[0] != "init" {
		usage()
		return 2
	}
	fs := flag.NewFlagSet("operator init", flag.ContinueOnError)
	user := fs.String("user", "", "operator user name")
	file := fs.String("out", "", "operator file to write (0600)")
	once := fs.Bool("stdin", false, "read the password once from stdin (no confirmation line)")
	if err := fs.Parse(args[1:]); err != nil || *user == "" || *file == "" {
		fmt.Fprintln(os.Stderr, "usage: ultra-fleet operator init --user U --out FILE [--stdin]")
		return 2
	}
	if _, err := os.Stat(*file); err == nil {
		fmt.Fprintf(os.Stderr, "%s exists; remove it first to replace the operator\n", *file)
		return 1
	}
	r := bufio.NewReader(in)
	readLine := func() string { s, _ := r.ReadString('\n'); return strings.TrimRight(s, "\r\n") }
	if !*once {
		fmt.Fprintln(os.Stderr, "password (twice, one per line):")
	}
	pw := readLine()
	if !*once && readLine() != pw {
		fmt.Fprintln(os.Stderr, "the passwords differ")
		return 1
	}
	op, err := fleet.NewOperator(*user, pw, fleet.PBKDF2Iterations)
	if err != nil {
		fmt.Fprintln(os.Stderr, err)
		return 1
	}
	b, _ := json.MarshalIndent(op, "", "  ")
	if err := fsutil.WriteSecret(*file, append(b, '\n')); err != nil {
		fmt.Fprintln(os.Stderr, err)
		return 1
	}
	fmt.Fprintf(out, "operator file written: %s (0600)\nadd this to an authenticator app (shown once):\n%s\n", *file, op.OTPAuthURI())
	return 0
}

func forget(args []string) int {
	if len(args) != 1 || !fleet.ValidID(args[0]) {
		fmt.Fprintln(os.Stderr, "usage: ultra-fleet forget <installationId>")
		return 2
	}
	cfg, err := fleet.ConfigFromEnv()
	if err != nil {
		fmt.Fprintln(os.Stderr, err)
		return 1
	}
	st, err := fleet.OpenStore(cfg.Data)
	if err != nil {
		fmt.Fprintln(os.Stderr, err)
		return 1
	}
	if err := st.Forget(args[0]); err != nil {
		fmt.Fprintln(os.Stderr, err)
		return 1
	}
	fmt.Printf("key of %s forgotten: its next valid heartbeat enrolls a new key\n", args[0])
	return 0
}

func healthcheck() int {
	cfg, err := fleet.ConfigFromEnv()
	if err != nil {
		return 1
	}
	host, port, err := net.SplitHostPort(cfg.Listen)
	if err != nil {
		return 1
	}
	if host == "" || host == "0.0.0.0" || host == "::" {
		host = "127.0.0.1"
	}
	c := &http.Client{Timeout: 4 * time.Second}
	resp, err := c.Get("http://" + net.JoinHostPort(host, port) + "/healthz")
	if err != nil {
		return 1
	}
	defer resp.Body.Close()
	if resp.StatusCode != http.StatusOK {
		return 1
	}
	return 0
}
