package cli

import (
	"bufio"
	"context"
	"crypto/rand"
	"crypto/sha256"
	"encoding/base64"
	"encoding/hex"
	"encoding/json"
	"errors"
	"flag"
	"fmt"
	"io"
	"net/http"
	"os"
	"os/exec"
	"path/filepath"
	"strings"
	"text/tabwriter"
	"time"

	"rdlultra.net/agent/internal/ops"
	"rdlultra.net/agent/internal/release"
	"rdlultra.net/agent/internal/version"
)

// O7: restore / rollback / update / audit / admin reset-mfa / export-migration / migration import, the local
// migration verify|unpack commands and config apply.

func flagString(fs *flag.FlagSet, name string) string {
	if f := fs.Lookup(name); f != nil {
		return f.Value.String()
	}
	return ""
}

func flagBool(fs *flag.FlagSet, name string) bool { return flagString(fs, name) == "true" }

// ttyIn is the terminal used for confirmations and passphrases (replaced in tests).
var ttyIn = func() (*os.File, error) { return os.Open("/dev/tty") }

// confirm asks for a typed word (destructive operations) unless --yes was given.
func confirm(yes bool, what, word string) error {
	if yes {
		return nil
	}
	tty, err := ttyIn()
	if err != nil {
		return errors.New("no terminal to confirm on: add --yes to confirm non-interactively")
	}
	defer tty.Close()
	fmt.Fprintf(os.Stderr, "%s\nType %s to continue: ", what, word)
	line, _ := bufio.NewReader(tty).ReadString('\n')
	if strings.TrimSpace(line) != word {
		return errors.New("not confirmed; nothing was changed")
	}
	return nil
}

func breakGlass() map[string]any {
	a := actor()
	return map[string]any{"approvedBy": a, "approvalMode": "break-glass"}
}

func (c *client) followJob(j map[string]any, typ string) (string, error) {
	id := fmt.Sprint(j["id"])
	fmt.Fprintf(os.Stderr, "job %s (%s) started; Ctrl-C stops watching, not the job\n", id, typ)
	return id, c.follow(id)
}

func (c *client) jobResult(id string) map[string]any {
	var j map[string]any
	if c.getJSON("/v1/jobs/"+id, &j) != nil {
		return nil
	}
	r, _ := j["result"].(map[string]any)
	return r
}

// ---- restore / rollback / update

func (c *client) restore(backup, target, reason string, yes bool) error {
	params := map[string]any{"backup": backup}
	what := "Restore backup " + backup + " (the current database is kept in a labelled volume)"
	if target != "" {
		t, err := time.Parse(time.RFC3339, target)
		if err != nil {
			return errors.New("--time must be an RFC 3339 time, e.g. 2026-12-05T14:30:00Z")
		}
		params["targetTime"] = t.UTC().Format(time.RFC3339)
		what += " to " + t.UTC().Format(time.RFC3339)
	}
	if err := confirm(yes, what+". Everything written after that point is replaced.", "RESTORE"); err != nil {
		return err
	}
	j, err := c.submitWith("backup.restore", params, reason, breakGlass())
	if err != nil {
		return err
	}
	_, err = c.followJob(j, "backup.restore")
	return err
}

func (c *client) rollback(to, reason string, yes bool) error {
	params := map[string]any{}
	if to != "" {
		params["toVersion"] = to
	}
	if err := confirm(yes, "Roll the last update back (offered for 7 days after it).", "ROLLBACK"); err != nil {
		return err
	}
	j, err := c.submitWith("update.rollback", params, reason, breakGlass())
	if err != nil {
		return err
	}
	_, err = c.followJob(j, "update.rollback")
	return err
}

func (c *client) update(v, reason string, yes bool) error {
	if v == "" {
		var u struct {
			Current   string `json:"current"`
			Available []struct {
				Version  string `json:"version"`
				Eligible bool   `json:"eligible"`
			} `json:"available"`
		}
		if err := c.getJSON("/v1/updates", &u); err != nil {
			return err
		}
		for _, a := range u.Available {
			if a.Eligible && (v == "" || release.Compare(a.Version, v) > 0) {
				v = a.Version
			}
		}
		if v == "" {
			fmt.Fprintf(c.out, "%s is the newest eligible release (ultra updates --refresh checks the release site)\n", u.Current)
			return nil
		}
	}
	if !release.IsSemver(v) {
		return errors.New("--version must look like 1.4.0")
	}
	if err := confirm(yes, "Update to "+v+" (pre-update backup, rehearsal, automatic rollback on failure).", "UPDATE"); err != nil {
		return err
	}
	return c.submitAndFollow("update.run", map[string]any{"version": v}, reason)
}

// ---- hardening audit

func (c *client) audit(withHost bool) error {
	params := map[string]any{}
	if withHost {
		params["hostFacts"] = ops.CollectHostFacts(contextBackground())
	}
	j, err := c.submit("hardening.audit", params, "hardening audit from the host CLI")
	if err != nil {
		return err
	}
	id := fmt.Sprint(j["id"])
	if err := c.follow(id); err != nil {
		return err
	}
	var v struct {
		Result *ops.HardeningResult `json:"result"`
	}
	if err := c.getJSON("/v1/hardening", &v); err != nil {
		return err
	}
	if c.json || v.Result == nil {
		c.print(v)
		return nil
	}
	return printHardening(c.out, v.Result)
}

func printHardening(w io.Writer, r *ops.HardeningResult) error {
	fmt.Fprintf(w, "\nHardening audit %s: %d pass, %d warn, %d fail, %d skip\n\n", r.At.Local().Format("2006-01-02 15:04"),
		r.Counts[ops.HPass], r.Counts[ops.HWarn], r.Counts[ops.HFail], r.Counts[ops.HSkip])
	tw := tabwriter.NewWriter(w, 0, 2, 2, ' ', 0)
	fmt.Fprintln(tw, "STATUS\tCHECK\tSUMMARY")
	for _, ch := range r.Checks {
		fmt.Fprintf(tw, "%s\t%s\t%s\n", strings.ToUpper(ch.Status), ch.ID, ch.Summary)
	}
	if err := tw.Flush(); err != nil {
		return err
	}
	for _, ch := range r.Checks {
		if ch.Remediation != "" && (ch.Status == ops.HFail || ch.Status == ops.HWarn) {
			fmt.Fprintf(w, "\n%s %s\n  → %s\n", strings.ToUpper(ch.Status), ch.ID, ch.Remediation)
			if ch.Facts != nil {
				for _, k := range []string{"paths", "ports", "sockets", "problems", "volumes", "keyCopies", "secretSnapshots", "actions"} {
					if v, ok := ch.Facts[k]; ok {
						fmt.Fprintf(w, "  %s: %v\n", k, v)
					}
				}
			}
		}
	}
	fmt.Fprintln(w, "\nAPI checks (MFA, setup token, offsite, KEK off-server acknowledgement) run in the panel: Sistem → Sertleştirme")
	return nil
}

// ---- admin reset-mfa

func (c *client) resetMFA(email, reason string, yes bool) error {
	if strings.TrimSpace(reason) == "" {
		return errors.New("a written reason is required: -r \"…\"")
	}
	if err := confirm(yes, "Reset the second factor of "+email+": its sessions end, a one-time enrolment token is issued,\n"+
		"the reset is audited as break-glass and every other operator is notified.", "RESET"); err != nil {
		return err
	}
	raw := make([]byte, 32)
	if _, err := rand.Read(raw); err != nil {
		return err
	}
	token := base64.RawURLEncoding.EncodeToString(raw)
	sum := sha256.Sum256([]byte(token))
	j, err := c.submit("admin.reset_mfa", map[string]any{"email": email, "tokenSha256": hex.EncodeToString(sum[:])}, reason)
	if err != nil {
		return err
	}
	if _, err := c.followJob(j, "admin.reset_mfa"); err != nil {
		return err
	}
	fmt.Fprintf(c.out, "\nOne-time MFA enrolment token (valid 24 hours, shown once — hand it over out of band):\n\n  %s\n\n", token)
	fmt.Fprintln(c.out, "The administrator signs in with the password, then enters this token to enrol a new authenticator.")
	return nil
}

// ---- migration

type passphraseSource struct {
	file  string
	stdin bool
}

// readPassphrase: --passphrase-file (first line), --passphrase-stdin (first line), else the terminal without echo
// (twice when confirming a new passphrase).
func readPassphrase(src passphraseSource, confirmNew bool) (string, error) {
	firstLine := func(r io.Reader) (string, error) {
		line, err := bufio.NewReader(io.LimitReader(r, 4096)).ReadString('\n')
		if err != nil && err != io.EOF {
			return "", err
		}
		return strings.TrimRight(line, "\r\n"), nil
	}
	switch {
	case src.file != "":
		f, err := os.Open(src.file)
		if err != nil {
			return "", err
		}
		defer f.Close()
		return firstLine(f)
	case src.stdin:
		return firstLine(os.Stdin)
	}
	tty, err := ttyIn()
	if err != nil {
		return "", errors.New("no terminal for the passphrase: use --passphrase-file FILE or --passphrase-stdin")
	}
	defer tty.Close()
	ask := func(prompt string) (string, error) {
		fmt.Fprint(os.Stderr, prompt)
		echo := exec.Command("stty", "-echo")
		echo.Stdin = tty
		_ = echo.Run()
		defer func() {
			on := exec.Command("stty", "echo")
			on.Stdin = tty
			_ = on.Run()
			fmt.Fprintln(os.Stderr)
		}()
		return firstLine(tty)
	}
	p, err := ask("Package passphrase: ")
	if err != nil {
		return "", err
	}
	if confirmNew {
		q, err := ask("Repeat the passphrase: ")
		if err != nil {
			return "", err
		}
		if p != q {
			return "", errors.New("the passphrases differ")
		}
	}
	return p, nil
}

func (c *client) exportMigration(out, reason string, yes bool, src passphraseSource) error {
	if strings.TrimSpace(reason) == "" {
		return errors.New("a written reason is required: -r \"…\"")
	}
	if err := confirm(yes, "Export a migration package: a full backup plus every key of this installation, encrypted with a passphrase.\n"+
		"Anyone with the package and the passphrase can read all data. The package is removed from this server after 24 hours.", "EXPORT"); err != nil {
		return err
	}
	pass, err := readPassphrase(src, true)
	if err != nil {
		return err
	}
	if err := ops.ValidatePassphrase(pass); err != nil {
		return err
	}
	extra := breakGlass()
	extra["secrets"] = map[string]any{"passphrase": pass}
	j, err := c.submitWith("migration.export", map[string]any{}, reason, extra)
	if err != nil {
		return err
	}
	id, err := c.followJob(j, "migration.export")
	if err != nil {
		return err
	}
	res := c.jobResult(id)
	name := "rdlultra-migration.ultra"
	if a, ok := res["artifact"].(map[string]any); ok {
		name = fmt.Sprint(a["name"])
	}
	if out == "" {
		out = filepath.Base(name)
	}
	if err := c.download(id, out); err != nil {
		return err
	}
	fmt.Fprintln(c.out, "\nNext: copy the package and transfer the passphrase separately; on the new server run")
	fmt.Fprintln(c.out, "  sudo bash install.sh --restore "+filepath.Base(out)+" [--domain NEW-DOMAIN]")
	fmt.Fprintln(c.out, "Once the new server works: shut this server down (or stop its stack) and point DNS to the new server.")
	return nil
}

func (c *client) download(id, out string) error {
	resp, err := c.do(http.MethodGet, "/v1/jobs/"+id+"/artifact", nil, nil)
	if err != nil {
		return err
	}
	defer resp.Body.Close()
	out = filepath.Clean(out)
	f, err := os.OpenFile(out, os.O_WRONLY|os.O_CREATE|os.O_EXCL, 0o600)
	if err != nil {
		return err
	}
	h := sha256.New()
	_, err = io.Copy(io.MultiWriter(f, h), resp.Body)
	if cerr := f.Close(); err == nil {
		err = cerr
	}
	if err != nil {
		_ = os.Remove(out)
		return err
	}
	got := hex.EncodeToString(h.Sum(nil))
	if want := resp.Header.Get("X-Ultra-Artifact-Sha256"); want != "" && want != got {
		_ = os.Remove(out)
		return fmt.Errorf("download of %s is damaged (sha256 %s, expected %s)", out, got, want)
	}
	fmt.Fprintf(c.out, "saved %s (sha256 %s)\n", out, got)
	return nil
}

func (c *client) migrationImport(reason string, yes bool) error {
	if strings.TrimSpace(reason) == "" {
		reason = "migration import (install.sh --restore)"
	}
	var st struct {
		Pending *struct {
			BackupID      string `json:"backupId"`
			SourceVersion string `json:"sourceVersion"`
			Domain        string `json:"domain"`
		} `json:"pending"`
	}
	if err := c.getJSON("/v1/migration", &st); err != nil {
		return err
	}
	if st.Pending == nil {
		return errors.New("no unpacked migration package on this server (ultra migration unpack FILE --home /opt/rdlultra)")
	}
	if err := confirm(yes, fmt.Sprintf("Import backup %s from %s into this server: its current database is replaced (and kept in a labelled volume).",
		st.Pending.BackupID, st.Pending.SourceVersion), "IMPORT"); err != nil {
		return err
	}
	j, err := c.submit("migration.import", map[string]any{"phase": "prepare"}, reason)
	if err != nil {
		return err
	}
	if _, err := c.followJob(j, "migration.import"); err != nil {
		return err
	}
	j, err = c.submitWith("backup.restore", map[string]any{"backup": st.Pending.BackupID}, reason, breakGlass())
	if err != nil {
		return err
	}
	if _, err := c.followJob(j, "backup.restore"); err != nil {
		return err
	}
	j, err = c.submit("migration.import", map[string]any{"phase": "finish"}, reason)
	if err != nil {
		return err
	}
	_, err = c.followJob(j, "migration.import")
	return err
}

// migrationLocal runs `ultra migration verify|unpack` without the agent. Exit codes: 0 ok, 4 wrong passphrase,
// 5 tampered or damaged, 6 version not allowed, 1 other errors, 2 usage.
func migrationLocal(cmd string, args []string) int {
	fs := flag.NewFlagSet("migration "+cmd, flag.ContinueOnError)
	pf := fs.String("passphrase-file", "", "")
	ps := fs.Bool("passphrase-stdin", false, "")
	target := fs.String("target-version", "", "")
	home := fs.String("home", "", "")
	domain := fs.String("domain", "", "")
	force := fs.Bool("force", false, "")
	asJSON := fs.Bool("json", false, "")
	var pos, fl []string
	for i := 0; i < len(args); i++ {
		if strings.HasPrefix(args[i], "-") {
			fl = append(fl, args[i])
			if !strings.Contains(args[i], "=") && args[i] != "--passphrase-stdin" && args[i] != "--force" && args[i] != "--json" && i+1 < len(args) {
				fl = append(fl, args[i+1])
				i++
			}
		} else {
			pos = append(pos, args[i])
		}
	}
	if err := fs.Parse(fl); err != nil || len(pos) != 1 || (cmd == "unpack" && *home == "") {
		fmt.Fprintln(os.Stderr, "usage: ultra migration verify FILE [--passphrase-file F | --passphrase-stdin] [--target-version V]\n"+
			"       ultra migration unpack FILE --home DIR [--domain D] [--target-version V] [--force] [passphrase flags]")
		return 2
	}
	pass, err := readPassphrase(passphraseSource{file: *pf, stdin: *ps}, false)
	if err != nil {
		fmt.Fprintln(os.Stderr, "ultra migration:", err)
		return 2
	}
	tv := *target
	if tv == "" && cmd == "unpack" && release.IsSemver(version.Version) {
		tv = version.Version
	}
	var out any
	if cmd == "verify" {
		f, err := os.Open(pos[0])
		if err != nil {
			fmt.Fprintln(os.Stderr, "ultra migration:", err)
			return 1
		}
		defer f.Close()
		mc, err := ops.OpenMigrationPackage(f, pass, tv, "")
		if err != nil {
			return migrationExit(err)
		}
		m := mc.Manifest
		out = map[string]any{"ok": true, "version": m.Source.Version, "createdAt": m.CreatedAt, "domain": m.Source.Domain,
			"backup": m.Backup.ID, "kekKid": m.Keys.KekKid, "kekHistoryKids": m.Keys.KekHistoryKids, "contents": len(mc.Secrets)}
	} else {
		res, err := ops.UnpackMigration(ops.UnpackOptions{Home: *home, Package: pos[0], Passphrase: pass, TargetVersion: tv, Domain: *domain, Force: *force})
		if err != nil {
			return migrationExit(err)
		}
		out = res
	}
	if *asJSON {
		b, _ := json.MarshalIndent(out, "", "  ")
		fmt.Println(string(b))
		return 0
	}
	b, _ := json.MarshalIndent(out, "", "  ")
	fmt.Printf("migration package %s: OK\n%s\n", cmd, b)
	return 0
}

func migrationExit(err error) int {
	fmt.Fprintln(os.Stderr, "ultra migration:", err)
	var me *ops.MigrationError
	if errors.As(err, &me) {
		switch me.Code {
		case "wrong_passphrase":
			return 4
		case "tampered", "invalid_package":
			return 5
		case "version_incompatible":
			return 6
		case "conflict":
			return 7
		}
	}
	return 1
}

// ---- config apply

func (c *client) configApply(file, reason string, yes bool) error {
	b, err := os.ReadFile(file)
	if err != nil {
		return err
	}
	var doc map[string]json.RawMessage
	if err := json.Unmarshal(b, &doc); err != nil {
		return fmt.Errorf("%s: %w", file, err)
	}
	settings := json.RawMessage(b)
	if s, ok := doc["settings"]; ok && doc["schema"] != nil {
		settings = s
	}
	var cur struct {
		SettingsVersion int    `json:"settingsVersion"`
		BaseSha256      string `json:"baseSha256"`
	}
	if err := c.getJSON("/v1/config", &cur); err != nil {
		return err
	}
	if err := confirm(yes, fmt.Sprintf("Apply settings version %d (the services whose configuration changes are recreated; automatic rollback on failure).\n"+
		"The panel shows this as a change made outside the panel.", cur.SettingsVersion+1), "APPLY"); err != nil {
		return err
	}
	return c.submitAndFollow("config.apply", map[string]any{"settingsVersion": cur.SettingsVersion + 1, "settings": settings,
		"expectSha256": cur.BaseSha256}, reason)
}

func contextBackground() context.Context { return context.Background() }
