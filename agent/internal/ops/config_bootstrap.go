package ops

import (
	"errors"
	"fmt"
	"net"
	"os"
	"path/filepath"
	"strings"
	"time"

	"rdlultra.net/agent/internal/fsutil"
)

// BootstrapOptions: `ultra config bootstrap` (install.sh renders the first configuration with the agent's code).
type BootstrapOptions struct {
	Templates string // the release's templates (caddy/Caddyfile.tmpl, config/settings.env.tmpl)
	ConfigDir string // /opt/rdlultra/config
	Domain    string
	Email     string
	ServerIP  string // host fact (SERVER_IP), required
	HTTPProxy string
	Now       time.Time
}

// BootstrapResult lists what the bootstrap did.
type BootstrapResult struct {
	SettingsVersion int
	Source          string // bootstrap (new settings.json) | applied | bootstrap-kept (stored settings won)
	Written         []string
	Unchanged       []string
	Warnings        []string
}

// Bootstrap renders caddy/Caddyfile, caddy/acme-ca-root.pem and the settings keys of ultra.env, and writes
// settings.json (version 0, source bootstrap). When settings.json exists the stored settings win and the setting
// flags are ignored with a warning; re-running it is idempotent.
func Bootstrap(o BootstrapOptions) (*BootstrapResult, error) {
	if o.Now.IsZero() {
		o.Now = time.Now()
	}
	if ip := net.ParseIP(o.ServerIP); ip == nil {
		return nil, fmt.Errorf("--server-ip %q is not an IP address", o.ServerIP)
	}
	if o.Templates == "" || o.ConfigDir == "" {
		return nil, errors.New("--templates and --config-dir are required")
	}
	res := &BootstrapResult{}
	envPath := filepath.Join(o.ConfigDir, outEnv)
	in, err := readInstalled(o.ConfigDir)
	var st Settings
	switch {
	case err == nil:
		st = in.Settings
		res.SettingsVersion, res.Source = in.Version, in.Source
		var ignored []string
		for flag, v := range map[string]string{"--domain": o.Domain, "--email": o.Email, "--http-proxy": o.HTTPProxy} {
			if v != "" {
				ignored = append(ignored, flag)
			}
		}
		if len(ignored) > 0 {
			sortStrings(ignored)
			res.Warnings = append(res.Warnings, fmt.Sprintf("%s exists (settings version %d): the stored settings win, %s ignored — change them in the panel (Operations → Settings)",
				settingsFile, in.Version, strings.Join(ignored, ", ")))
		}
	case errors.Is(err, os.ErrNotExist):
		st = deriveSettings(readEnv(envPath))
		if o.Domain != "" {
			st.Site.Domain = o.Domain
			st.TLS.Mode, st.TLS.ACMECa = TLSModeACME, ACMELetsEncrypt
		}
		if o.Email != "" {
			st.TLS.ACMEEmail = o.Email
		}
		if o.HTTPProxy != "" {
			st.Proxy.HTTPProxy = o.HTTPProxy
		}
		// K28: a new installation sends the fleet heartbeat unless the institution switches it off in the panel
		st.Fleet = &FleetSettings{Heartbeat: true}
		st.normalize()
		res.Source = "bootstrap"
	default:
		return nil, err
	}
	if ps := st.Validate(o.ServerIP); len(ps) > 0 {
		var msgs []string
		for _, p := range ps {
			msgs = append(msgs, fmt.Sprintf("%s: %s (%s)", p.Field, p.Code, p.Detail))
		}
		return nil, fmt.Errorf("settings rejected: %s", strings.Join(msgs, "; "))
	}
	r, err := renderTemplates(o.Templates, st, res.SettingsVersion, o.ServerIP)
	if err != nil {
		return nil, err
	}
	curEnv, err := readOutput(o.ConfigDir, outEnv)
	if err != nil {
		return nil, err
	}
	outputs := map[string][]byte{outCaddyfile: r.Caddyfile, outCaRoot: r.CaRoot, outEnv: mergeEnv(curEnv, r.EnvValues)}
	if in == nil {
		outputs[outSettings] = installedJSON(&InstalledSettings{Schema: SettingsSchema, Version: 0, Source: "bootstrap",
			AppliedAt: o.Now.UTC().Truncate(time.Second), Settings: st})
	}
	for _, rel := range []string{outCaddyfile, outCaRoot, outEnv, outSettings} {
		b, ok := outputs[rel]
		if !ok {
			continue
		}
		dst := filepath.Join(o.ConfigDir, filepath.FromSlash(rel))
		old, err := readOutput(o.ConfigDir, rel)
		if err != nil {
			return nil, err
		}
		switch {
		case b == nil && old == nil:
			continue
		case b == nil:
			if err := os.Remove(dst); err != nil {
				return nil, err
			}
			res.Written = append(res.Written, rel+" (removed)")
			continue
		case old != nil && string(old) == string(b):
			res.Unchanged = append(res.Unchanged, rel)
			continue
		}
		if err := os.MkdirAll(filepath.Dir(dst), 0o755); err != nil {
			return nil, err
		}
		if err := fsutil.WriteFileAtomic(dst, b, outputMode(rel)); err != nil {
			return nil, err
		}
		res.Written = append(res.Written, rel)
	}
	return res, nil
}
