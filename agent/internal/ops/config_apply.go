package ops

import (
	"context"
	"encoding/json"
	"errors"
	"fmt"
	"os"
	"path/filepath"
	"regexp"
	"strings"
	"time"

	"rdlultra.net/agent/internal/fsutil"
	"rdlultra.net/agent/internal/jobs"
)

// config.apply (agent-protocol §5.5): render → validate → write → recreate → health, with the previous files put
// back (rollback) on any failure after write, also when the agent restarts in between (Resume).

type configApplyParams struct {
	SettingsVersion int             `json:"settingsVersion"`
	Settings        json.RawMessage `json:"settings"`
	ExpectSha256    string          `json:"expectSha256"`
}

var sha256HexRe = regexp.MustCompile(`^[0-9a-f]{64}$`)

func validateConfigApply(raw json.RawMessage) (json.RawMessage, error) {
	var p configApplyParams
	if err := decodeParams(raw, &p); err != nil {
		return nil, err
	}
	if p.SettingsVersion < 1 {
		return nil, errors.New("settingsVersion must be an integer ≥ 1")
	}
	if !sha256HexRe.MatchString(p.ExpectSha256) {
		return nil, errors.New("expectSha256 must be the baseSha256 of the preview (64 lower-case hex digits)")
	}
	st, err := parseSettingsParam(p.Settings)
	if err != nil {
		return nil, err
	}
	b, _ := json.Marshal(st)
	p.Settings = b
	return json.Marshal(p)
}

// configState is persisted before every change (state/config/<job>/state.json).
type configState struct {
	Phase           string    `json:"phase"` // written | recreated | done | rollingback | rolledback
	SettingsVersion int       `json:"settingsVersion"`
	RestoredVersion int       `json:"restoredVersion"`
	Snapshot        string    `json:"snapshot"` // directory with the files as they were
	Missing         []string  `json:"missing"`  // outputs that did not exist before
	Services        []string  `json:"services"`
	Files           []string  `json:"files"`
	Cause           string    `json:"cause,omitempty"`
	Detail          string    `json:"detail,omitempty"`
	Result          any       `json:"result,omitempty"`
	StartedAt       time.Time `json:"startedAt"`
}

func (s *Service) configJobDir(jobID string) string {
	return filepath.Join(s.Cfg.StateDir(), "config", jobID)
}

func (s *Service) saveConfigState(jobID string, st *configState) error {
	if err := fsutil.MkdirPrivate(s.configJobDir(jobID), 0o700); err != nil {
		return err
	}
	b, _ := json.MarshalIndent(st, "", "  ")
	return fsutil.WriteFileAtomic(filepath.Join(s.configJobDir(jobID), "state.json"), b, 0o600)
}

func (s *Service) loadConfigState(jobID string) *configState {
	b, err := os.ReadFile(filepath.Join(s.configJobDir(jobID), "state.json"))
	if err != nil {
		return nil
	}
	var st configState
	if json.Unmarshal(b, &st) != nil {
		return nil
	}
	return &st
}

// outputMode: ultra.env stays 0640 as install.sh writes it; the custom private key is 0600 (owned by root, which
// Caddy runs as — without capabilities, but the owner may read); the rest is world-readable.
func outputMode(rel string) os.FileMode {
	switch rel {
	case outEnv:
		return 0o640
	case outCustomKey:
		return 0o600
	}
	return 0o644
}

// snapshotOutputs copies every managed output into dir/before (byte for byte) and lists the missing ones.
func (s *Service) snapshotOutputs(dir string) (missing []string, restoredVersion int, err error) {
	_ = os.RemoveAll(dir)
	missing = []string{}
	for _, rel := range configOutputs {
		b, err := readOutput(s.Cfg.ConfigDir(), rel)
		if err != nil {
			return nil, 0, err
		}
		if b == nil {
			missing = append(missing, rel)
			continue
		}
		// the certificate key by reference to the host certificate store, not as a copy (O7, snapshot.go)
		if err := s.writeSnapshotFile(dir, rel, b); err != nil {
			return nil, 0, err
		}
	}
	if in, err := readInstalled(s.Cfg.ConfigDir()); err == nil {
		restoredVersion = in.Version
	}
	return missing, restoredVersion, nil
}

// restoreOutputs puts the snapshot back: files byte for byte, outputs that were missing removed.
func (s *Service) restoreOutputs(st *configState) error {
	for _, rel := range configOutputs {
		dst := filepath.Join(s.Cfg.ConfigDir(), filepath.FromSlash(rel))
		if contains(st.Missing, rel) {
			if err := os.Remove(dst); err != nil && !errors.Is(err, os.ErrNotExist) {
				return err
			}
			continue
		}
		b, err := s.readSnapshotFile(st.Snapshot, rel)
		if err != nil {
			return fmt.Errorf("snapshot %s: %w", rel, err)
		}
		if old, err := os.ReadFile(dst); err == nil && string(old) == string(b) {
			continue
		}
		if err := fsutil.WriteFileAtomic(dst, b, outputMode(rel)); err != nil {
			return err
		}
	}
	return nil
}

// writePlan writes the changed outputs (same directory + rename), settings.json last.
func (s *Service) writePlan(p *configPlan, jobID string, now time.Time) error {
	if err := s.writeOutputs(p); err != nil {
		return err
	}
	in := &InstalledSettings{Schema: SettingsSchema, Version: p.SettingsVersion, Source: "applied", AppliedAt: now.UTC().Truncate(time.Second),
		JobID: jobID, Settings: p.Settings}
	return writeInstalled(s.Cfg.ConfigDir(), in)
}

// writeOutputs writes the changed rendered files (settings.json aside).
func (s *Service) writeOutputs(p *configPlan) error {
	for _, rel := range renderedOutputs {
		if !contains(p.Changed, rel) {
			continue
		}
		dst := filepath.Join(s.Cfg.ConfigDir(), filepath.FromSlash(rel))
		if p.New[rel] == nil {
			if err := os.Remove(dst); err != nil && !errors.Is(err, os.ErrNotExist) {
				return err
			}
			continue
		}
		if err := os.MkdirAll(filepath.Dir(dst), 0o755); err != nil {
			return err
		}
		if err := fsutil.WriteFileAtomic(dst, p.New[rel], outputMode(rel)); err != nil {
			return fmt.Errorf("%s: %w", rel, err)
		}
	}
	return nil
}

// recreateServices: docker compose up -d --no-deps --force-recreate --pull never <services> (compose helper through
// the proxy network, as in O5), then each waited healthy.
func (s *Service) recreateServices(ctx context.Context, jc runner, step string, services []string) error {
	if len(services) == 0 {
		return nil
	}
	files, envFile, err := s.composeFiles(ctx)
	if err != nil {
		return err
	}
	jc.Logf("info", "docker compose up --force-recreate %s", strings.Join(services, " "))
	spec := s.composeSpec(s.BackupImage(), files, envFile, composeScript, append([]string{"--force-recreate"}, services...), false)
	if err := s.runTool(ctx, jc, step, spec, nil, nil); err != nil {
		return fmt.Errorf("compose up %s: %w", strings.Join(services, " "), err)
	}
	for _, name := range services {
		c, err := s.ServiceContainer(ctx, name)
		if IsNoService(err) {
			continue
		}
		if err != nil {
			return err
		}
		if _, err := s.waitHealthyFor(ctx, jc, c.ID, updateHealthTimeout); err != nil {
			return fmt.Errorf("%s: %w", name, err)
		}
	}
	return nil
}

// configApplyResult is the result of a successful apply.
type configApplyResult struct {
	SettingsVersion int      `json:"settingsVersion"`
	Files           []string `json:"files"`
	Services        []string `json:"services"`
	Probes          []Probe  `json:"probes"`
	DurationSeconds int      `json:"durationSeconds"`
	RolledBack      bool     `json:"rolledBack"`
}

type configRolledBackResult struct {
	RolledBack      bool   `json:"rolledBack"`
	Cause           string `json:"cause"`
	SettingsVersion int    `json:"settingsVersion"`
	RestoredVersion int    `json:"restoredVersion"`
}

// rollbackProbeTimeout bounds the probe of the previous site after a rollback.
const rollbackProbeTimeout = 120 * time.Second

func (s *Service) runConfigApply(ctx context.Context, jc *jobs.JobContext) (any, error) {
	var p configApplyParams
	_ = jc.Params(&p)
	start := s.Now()
	var plan *configPlan
	if err := jc.Step("render", func(ctx context.Context) error {
		base, err := configHash(s.Cfg.ConfigDir())
		if err != nil {
			return err
		}
		if base != p.ExpectSha256 {
			return &jobs.CodedError{Code: "config_conflict", Err: fmt.Errorf("the configuration changed since the preview (baseSha256 %s…, expected %s…): preview again", base[:12], p.ExpectSha256[:12])}
		}
		st, err := ParseSettings(p.Settings)
		if err != nil {
			return &jobs.CodedError{Code: "config_invalid", Err: err}
		}
		var problems []SettingsProblem
		plan, problems, err = s.planFor(st, p.SettingsVersion)
		if err != nil {
			return err
		}
		if len(problems) > 0 {
			var f []string
			for _, pr := range problems {
				f = append(f, pr.Field+" "+pr.Code)
			}
			return &jobs.CodedError{Code: "config_invalid", Err: fmt.Errorf("settings rejected: %s", strings.Join(f, ", "))}
		}
		jc.Logf("info", "settings version %d: files changed %s; services to recreate %s", p.SettingsVersion,
			orDash(strings.Join(plan.Changed, ", ")), orDash(strings.Join(plan.Services, ", ")))
		return nil
	}); err != nil {
		return nil, err
	}
	if err := jc.Step("validate", func(ctx context.Context) error {
		var failed []string
		for _, c := range s.validatePlan(ctx, jc, plan) {
			jc.Logf(map[bool]string{true: "info", false: "error"}[c.OK], "check %s: %v %s", c.Name, c.OK, c.Detail)
			if !c.OK {
				failed = append(failed, c.Name+": "+c.Detail)
			}
		}
		if len(failed) > 0 {
			return &jobs.CodedError{Code: "config_invalid", Err: errors.New(strings.Join(failed, "; "))}
		}
		return nil
	}); err != nil {
		return nil, err
	}
	st := &configState{SettingsVersion: p.SettingsVersion, Snapshot: filepath.Join(s.configJobDir(jc.ID()), "before"),
		Services: plan.Services, Files: plan.Changed, StartedAt: start.UTC()}
	if err := jc.Critical("write", func(ctx context.Context) error {
		var err error
		if st.Missing, st.RestoredVersion, err = s.snapshotOutputs(st.Snapshot); err != nil {
			return fmt.Errorf("configuration snapshot: %w", err)
		}
		st.Phase = "written" // persisted before the first byte changes: a restart from here on restores
		if err := s.saveConfigState(jc.ID(), st); err != nil {
			return err
		}
		if err := s.writePlan(plan, jc.ID(), s.Now()); err != nil {
			return s.markConfigFailed(jc.ID(), st, "write_failed", err)
		}
		jc.Logf("info", "configuration written (settings version %d; snapshot %s)", p.SettingsVersion, st.Snapshot)
		return nil
	}); err != nil {
		if st.Phase == "" {
			return nil, err // the snapshot failed: nothing was changed
		}
		return s.configRollback(ctx, jc, st, plan, err)
	}
	if len(plan.Services) == 0 {
		jc.Skip("recreate", "no service affected")
	} else if err := jc.Critical("recreate", func(ctx context.Context) error {
		if err := s.recreateServices(ctx, jc, "recreate", plan.Services); err != nil {
			return s.markConfigFailed(jc.ID(), st, "recreate_failed", err)
		}
		st.Phase = "recreated"
		return s.saveConfigState(jc.ID(), st)
	}); err != nil {
		return s.configRollback(ctx, jc, st, plan, err)
	}
	var probes []Probe
	if err := jc.Critical("health", func(ctx context.Context) error {
		if err := s.healthGate(ctx, jc, s.BackupImage()); err != nil {
			return s.markConfigFailed(jc.ID(), st, "health_gate_failed", err)
		}
		var err error
		probes, err = s.siteProbe(ctx, jc, "siteprobe", plan.Settings, plan.ServerIP, s.Cfg.ConfigSiteTimeout)
		if err != nil {
			return s.markConfigFailed(jc.ID(), st, "health_gate_failed", fmt.Errorf("site probe: %w", err))
		}
		for _, pr := range probes {
			jc.Logf(map[bool]string{true: "info", false: "error"}[pr.OK], "site probe %s: %s", pr.URL, pr.Detail)
		}
		if f := probesFailed(probes); len(f) > 0 {
			return s.markConfigFailed(jc.ID(), st, "health_gate_failed", fmt.Errorf("site not reachable: %s", strings.Join(f, "; ")))
		}
		return nil
	}); err != nil {
		return s.configRollback(ctx, jc, st, plan, err)
	}
	res := &configApplyResult{SettingsVersion: p.SettingsVersion, Files: plan.Changed, Services: plan.Services, Probes: probes,
		DurationSeconds: int(s.Now().Sub(start).Seconds())}
	st.Phase, st.Result = "done", res
	_ = s.saveConfigState(jc.ID(), st)
	return res, nil
}

// failedStep carries the cause code of a failure after write.
type failedStep struct {
	code string
	err  error
}

func (e *failedStep) Error() string { return e.err.Error() }
func (e *failedStep) Unwrap() error { return e.err }

func (s *Service) markConfigFailed(jobID string, st *configState, code string, err error) error {
	st.Cause, st.Detail = code, err.Error()
	_ = s.saveConfigState(jobID, st)
	return &failedStep{code: code, err: err}
}

// configRollback puts the snapshot back after a failure past write, recreates the same services and checks
// them (services, internal probes, the previous site with a shorter probe; a failing site probe is a warning).
func (s *Service) configRollback(ctx context.Context, jc *jobs.JobContext, st *configState, plan *configPlan, cause error) (any, error) {
	code := "failed"
	var fs *failedStep
	if errors.As(cause, &fs) {
		code = fs.code
	}
	st.Cause, st.Detail, st.Phase = code, cause.Error(), "rollingback"
	_ = s.saveConfigState(jc.ID(), st)
	var warn []string
	err := jc.Critical("rollback", func(ctx context.Context) error {
		var err error
		warn, err = s.rollbackConfig(ctx, jc, st, "rollbackrecreate", "rollbackprobe")
		return err
	})
	if err != nil {
		return nil, &jobs.CodedError{Code: "rollback_failed", Err: fmt.Errorf("%s: %v; the rollback failed too: %v (snapshot of the previous files: agent/state/config/%s/before)", code, cause, err, jc.ID())}
	}
	for _, w := range warn {
		jc.Logf("warn", "%s", w)
	}
	res := &configRolledBackResult{RolledBack: true, Cause: code, SettingsVersion: st.SettingsVersion, RestoredVersion: st.RestoredVersion}
	return res, &jobs.RolledBackError{Err: fmt.Errorf("%s: %v", code, cause)}
}

// rollbackConfig restores the files, recreates the services and runs the health gate; warnings for the
// previous site's probe.
func (s *Service) rollbackConfig(ctx context.Context, jc runner, st *configState, recreateStep, probeStep string) ([]string, error) {
	if err := s.restoreOutputs(st); err != nil {
		return nil, fmt.Errorf("restore files: %w", err)
	}
	jc.Logf("info", "previous configuration files restored from %s", st.Snapshot)
	if err := s.recreateServices(ctx, jc, recreateStep, st.Services); err != nil {
		return nil, err
	}
	if err := s.healthGate(ctx, jc, s.BackupImage()); err != nil {
		return nil, fmt.Errorf("health gate after the rollback: %w", err)
	}
	st.Phase = "rolledback"
	_ = s.saveConfigState(jc.ID(), st)
	prev, err := installedSettings(s.Cfg.ConfigDir())
	if err != nil {
		return []string{"previous settings unreadable: " + err.Error()}, nil
	}
	timeout := rollbackProbeTimeout
	if s.Cfg.ConfigSiteTimeout < timeout {
		timeout = s.Cfg.ConfigSiteTimeout
	}
	probes, err := s.siteProbe(ctx, jc, probeStep, prev.Settings, serverIPOf(readEnv(s.EnvFile())), timeout)
	if err != nil {
		return []string{"probe of the previous site could not run: " + err.Error()}, nil
	}
	var warn []string
	for _, f := range probesFailed(probes) {
		warn = append(warn, "previous site after the rollback: "+f)
	}
	return warn, nil
}

// resumeConfigApply decides an apply interrupted by an agent restart: nothing written → FAILED/interrupted (the
// default); files written → put back, ROLLED_BACK (interrupted); finished but not closed → its outcome.
func (s *Service) resumeConfigApply(ctx context.Context, j *jobs.Job, logf func(level, msg string)) (*jobs.Outcome, error) {
	st := s.loadConfigState(j.ID)
	if st == nil || st.Phase == "" {
		logf("info", "nothing had been changed yet")
		return nil, nil
	}
	r := recoveryRunner{id: j.ID, logf: logf}
	switch st.Phase {
	case "done":
		return &jobs.Outcome{State: jobs.Succeeded, Result: st.Result}, nil
	case "rolledback":
		cause := orDash(st.Cause)
		return &jobs.Outcome{State: jobs.RolledBack, Error: &jobs.Error{Code: "rolled_back", Detail: cause + ": " + st.Detail},
			Result: &configRolledBackResult{RolledBack: true, Cause: cause, SettingsVersion: st.SettingsVersion, RestoredVersion: st.RestoredVersion}}, nil
	}
	cause := "interrupted"
	if st.Phase == "rollingback" && st.Cause != "" {
		cause = st.Cause
	}
	logf("warn", fmt.Sprintf("the agent restarted during the apply (phase %s): restoring the previous configuration", st.Phase))
	warn, err := s.rollbackConfig(ctx, r, st, "resumerecreate", "resumeprobe")
	if err != nil {
		return &jobs.Outcome{State: jobs.Failed, Error: &jobs.Error{Code: "rollback_failed",
			Detail: fmt.Sprintf("%s: the rollback failed: %v (snapshot of the previous files: agent/state/config/%s/before)", cause, err, j.ID)}}, nil
	}
	for _, w := range warn {
		logf("warn", w)
	}
	detail := "the agent restarted during the apply"
	if cause != "interrupted" {
		detail = st.Detail
	}
	return &jobs.Outcome{State: jobs.RolledBack, Error: &jobs.Error{Code: "rolled_back", Detail: cause + ": " + detail},
		Result: &configRolledBackResult{RolledBack: true, Cause: cause, SettingsVersion: st.SettingsVersion, RestoredVersion: st.RestoredVersion}}, nil
}
