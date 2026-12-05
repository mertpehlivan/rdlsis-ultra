package ops

import (
	"context"
	"encoding/json"
	"errors"
	"fmt"
	"io"
	"os"
	"path/filepath"
	"regexp"
	"strings"
	"time"

	"rdlultra.net/agent/internal/docker"
	"rdlultra.net/agent/internal/fsutil"
	"rdlultra.net/agent/internal/jobs"
	"rdlultra.net/agent/internal/release"
)

// update.run and update.rollback (agent-protocol §5, kurulum-yonetimi §6). Steps of update.run:
//
//	checks          signed manifest of the target (cache or offline bundle), N-1 → N eligibility, window, pre-checks
//	images          pull by digest (online) or load + verify the image ids (offline); new agent rehearsed
//	                (`ultra-agent version`); the new release's templates exported from its agent image
//	backup …        pre-update backup (backup, manifest, archive, record)
//	rehearsal       migrations of the new API run against a throw-away copy of that backup (scheduling off)
//	maintenance     maintenance page on                                               — critical from here on —
//	snapshot        api/web/backup stopped, WAL switched + archived, postgres stopped, pgdata cold-copied into a
//	                labelled volume (never deleted by the agent)
//	swap            new templates + digest-pinned ultra.env (atomic), `docker compose up` of the changed services in
//	                dependency order (short-lived helper container of the new backup image, through the proxy)
//	health          every service healthy, API readiness, synthetic sign-in, web home + a public page
//	maintenance-off maintenance page off (if the update switched it on)
//	agent           the agent itself last: a detached helper recreates ultra-agent and puts the previous one back if
//	                the new one does not acknowledge within ULTRA_HANDOVER_TIMEOUT
//
// A failure from "maintenance" on is rolled back without approval (K30 exception): diagnostic bundle (job artifact),
// previous templates + ultra.env, pgdata from the cold copy, archived WAL written by the new version moved aside,
// previous containers, health gate, maintenance off → ROLLED_BACK. The phase is persisted before every irreversible
// step (agent/state/update/<job>/state.json): an agent restart rolls an unfinished update back the same way.
//
// update.rollback (four-eyes) runs the same transition back to the version before the last successful update (within
// 7 days): images only when the schema did not change, otherwise also the data as it was before the update.

const (
	updateHealthTimeout = 10 * time.Minute
	// LabelKeptBeforeUpdate marks the cold copy of pgdata taken by an update or rollback (value: job id).
	LabelKeptBeforeUpdate = "net.rdlultra.kept-before-update"
	// LabelHelper marks the detached agent hand-over helper (deliberately without the job label: the next agent's
	// recovery must not remove it).
	LabelHelper = "net.rdlultra.helper"
)

// updateWindow is the maintenance window an update must start in (scheduled updates).
type updateWindow struct {
	Start string `json:"start"`
	End   string `json:"end"`
}

type updateParams struct {
	Version   string        `json:"version"`
	Window    *updateWindow `json:"window,omitempty"`
	PatchOnly bool          `json:"patchOnly,omitempty"`
}

func validateUpdate(raw json.RawMessage) (json.RawMessage, error) {
	var p updateParams
	if err := decodeParams(raw, &p); err != nil {
		return nil, err
	}
	if !release.IsSemver(p.Version) {
		return nil, errors.New("version must be X.Y.Z")
	}
	if p.Window != nil {
		s, err1 := time.Parse(time.RFC3339, p.Window.Start)
		e, err2 := time.Parse(time.RFC3339, p.Window.End)
		if err1 != nil || err2 != nil || !e.After(s) || e.Sub(s) > 24*time.Hour {
			return nil, errors.New("window needs start < end (RFC 3339, at most 24 h)")
		}
		p.Window.Start, p.Window.End = s.UTC().Format(time.RFC3339), e.UTC().Format(time.RFC3339)
	}
	return json.Marshal(p)
}

type rollbackParams struct {
	ToVersion string `json:"toVersion,omitempty"`
}

func validateRollback(raw json.RawMessage) (json.RawMessage, error) {
	var p rollbackParams
	if err := decodeParams(raw, &p); err != nil {
		return nil, err
	}
	if p.ToVersion != "" && !release.IsSemver(p.ToVersion) {
		return nil, errors.New("toVersion must be X.Y.Z")
	}
	return json.Marshal(p)
}

// updateState is persisted before every irreversible step of an update or rollback.
type updateState struct {
	Kind             string            `json:"kind"` // update | rollback
	From             string            `json:"from"`
	To               string            `json:"to"`
	FromEnv          map[string]string `json:"fromEnv"`
	ToEnv            map[string]string `json:"toEnv"`
	Bundle           string            `json:"bundle,omitempty"`
	Phase            string            `json:"phase"` // prepared | maintenance | kept | swapping | swapped | healthy | agent-handover | done
	MaintenanceWasOn bool              `json:"maintenanceWasOn"`
	PGVolume         string            `json:"pgVolume,omitempty"`
	KeptPG           string            `json:"keptPg,omitempty"`
	LastWAL          string            `json:"lastWal,omitempty"`
	SchemaBefore     string            `json:"schemaBefore,omitempty"`
	SchemaAfter      string            `json:"schemaAfter,omitempty"`
	RehearsalSchema  string            `json:"rehearsalSchema,omitempty"`
	ConfigBefore     string            `json:"configBefore,omitempty"` // snapshot of the managed config files
	ConfigAfter      string            `json:"configAfter,omitempty"`  // files to install (new templates / old snapshot)
	DataFrom         string            `json:"dataFrom,omitempty"`     // rollback with data: volume copied into pgdata
	DataWAL          string            `json:"dataWal,omitempty"`      // … and the last WAL segment it contains
	HelperImage      string            `json:"helperImage"`
	AgentFrom        string            `json:"agentFrom"`
	AgentTo          string            `json:"agentTo"`
	BackupID         string            `json:"backupId,omitempty"`
	RollbackOf       string            `json:"rollbackOf,omitempty"`
	Warnings         []string          `json:"warnings"`
	HostActions      []string          `json:"hostActionRequired"`
	StartedAt        time.Time         `json:"startedAt"`
}

func (s *Service) updateDir(jobID string) string {
	return filepath.Join(s.Cfg.StateDir(), "update", jobID)
}

func (s *Service) saveUpdateState(jobID string, st *updateState) error {
	if err := fsutil.MkdirPrivate(s.updateDir(jobID), 0o700); err != nil {
		return err
	}
	b, _ := json.MarshalIndent(st, "", "  ")
	return fsutil.WriteFileAtomic(filepath.Join(s.updateDir(jobID), "state.json"), b, 0o600)
}

func (s *Service) loadUpdateState(jobID string) *updateState {
	b, err := os.ReadFile(filepath.Join(s.updateDir(jobID), "state.json"))
	if err != nil {
		return nil
	}
	var st updateState
	if json.Unmarshal(b, &st) != nil {
		return nil
	}
	return &st
}

// ---- history (rollback offer, last update)

// UpdateRecord is one finished update or rollback.
type UpdateRecord struct {
	JobID        string            `json:"jobId"`
	Kind         string            `json:"kind"`
	From         string            `json:"from"`
	To           string            `json:"to"`
	State        string            `json:"state"`
	At           time.Time         `json:"at"`
	KeptPG       string            `json:"keptPg,omitempty"`
	LastWAL      string            `json:"lastWal,omitempty"`
	SchemaBefore string            `json:"schemaBefore,omitempty"`
	SchemaAfter  string            `json:"schemaAfter,omitempty"`
	FromEnv      map[string]string `json:"fromEnv,omitempty"`
	ConfigBefore string            `json:"configBefore,omitempty"`
	AgentUpdated bool              `json:"agentUpdated"`
	Warnings     []string          `json:"warnings,omitempty"`
}

func (s *Service) historyFile() string { return filepath.Join(s.updatesStateDir(), "history.json") }

func (s *Service) history() []UpdateRecord {
	var out []UpdateRecord
	if b, err := os.ReadFile(s.historyFile()); err == nil {
		_ = json.Unmarshal(b, &out)
	}
	return out
}

func (s *Service) addHistory(r UpdateRecord) {
	h := s.history()
	for _, e := range h {
		if e.JobID == r.JobID {
			return
		}
	}
	h = append(h, r)
	if len(h) > 50 {
		h = h[len(h)-50:]
	}
	_ = fsutil.MkdirPrivate(s.updatesStateDir(), 0o700)
	b, _ := json.MarshalIndent(h, "", "  ")
	_ = fsutil.WriteFileAtomic(s.historyFile(), b, 0o600)
}

func (s *Service) lastUpdate() *UpdateRecord {
	h := s.history()
	if len(h) == 0 {
		return nil
	}
	r := h[len(h)-1]
	r.FromEnv = nil
	return &r
}

// rollbackOffer: the last successful transition was an update to the installed version, within 7 days, and its
// configuration snapshot (and, when the schema changed, its cold data copy) still exists.
func (s *Service) rollbackOffer() RollbackOffer {
	h := s.history()
	var last *UpdateRecord
	for i := len(h) - 1; i >= 0; i-- {
		if h[i].State == string(jobs.Succeeded) {
			last = &h[i]
			break
		}
	}
	if last == nil || last.Kind != "update" {
		return RollbackOffer{Reason: "no_update"}
	}
	until := last.At.Add(rollbackWindow)
	o := RollbackOffer{ToVersion: last.From, FromJob: last.JobID, Until: &until}
	switch {
	case s.Now().After(until):
		o.Reason = "expired"
	case last.To != s.Version():
		o.Reason = "version_changed"
	case len(last.FromEnv) == 0 || !dirExists(last.ConfigBefore):
		o.Reason = "snapshot_missing"
	default:
		o.Available = true
	}
	o.Mode = "images"
	if last.SchemaBefore == "" || last.SchemaBefore != last.SchemaAfter {
		o.Mode = "data"
		if last.KeptPG == "" {
			o.Available, o.Reason = false, "snapshot_missing"
		}
	}
	return o
}

func dirExists(p string) bool {
	if p == "" {
		return false
	}
	st, err := os.Stat(p)
	return err == nil && st.IsDir()
}

// ---- update.run

func (s *Service) runUpdate(ctx context.Context, jc *jobs.JobContext) (any, error) {
	var p updateParams
	_ = jc.Params(&p)
	st := &updateState{Kind: "update", From: s.Version(), To: p.Version, StartedAt: s.Now().UTC(), Warnings: []string{}, HostActions: []string{}}
	var m *release.Manifest
	if err := jc.Step("checks", func(ctx context.Context) error {
		var sig *release.SignatureInfo
		var err error
		m, sig, st.Bundle, err = s.manifestFor(p.Version)
		if err != nil {
			return err
		}
		jc.Logf("info", "release %s (%s) signature verified with the release key %s…; source %s", m.Version, m.Channel, sig.KeySHA256[:16], map[bool]string{true: "offline bundle " + st.Bundle, false: "release site"}[st.Bundle != ""])
		if ok, reason := release.Eligibility(st.From, m, s.Arch()); !ok {
			return &jobs.CodedError{Code: "not_eligible", Err: fmt.Errorf("%s → %s is not a supported direct update (%s; minFromVersion %s)", st.From, m.Version, reason, m.MinFromVersion)}
		}
		if p.PatchOnly && !release.IsPatch(st.From, m.Version) {
			return &jobs.CodedError{Code: "not_eligible", Err: fmt.Errorf("automatic updates apply patch versions only (%s → %s)", st.From, m.Version)}
		}
		if err := s.inWindow(p.Window); err != nil {
			return err
		}
		var failed []string
		for _, c := range s.preChecks(ctx, jc.ID()) {
			jc.Logf(map[bool]string{true: "info", false: "error"}[c.OK], "pre-check %s: %v %s", c.Name, c.OK, c.Detail)
			if !c.OK {
				failed = append(failed, c.Name)
			}
		}
		if len(failed) > 0 {
			return &jobs.CodedError{Code: "precheck_failed", Err: fmt.Errorf("pre-checks failed: %s", strings.Join(failed, ", "))}
		}
		cur := s.currentEnv()
		st.FromEnv = imageEnv(cur)
		st.ToEnv = s.targetEnv(m, cur)
		st.AgentFrom, st.AgentTo = st.FromEnv["AGENT_IMAGE"], st.ToEnv["AGENT_IMAGE"]
		st.Phase = "prepared"
		return s.saveUpdateState(jc.ID(), st)
	}); err != nil {
		return nil, err
	}
	if err := jc.Step("images", func(ctx context.Context) error {
		if err := s.ensureImages(ctx, jc, m, st); err != nil {
			return err
		}
		st.HelperImage = st.ToEnv["BACKUP_IMAGE"]
		if st.AgentTo != st.AgentFrom {
			if err := s.rehearseAgent(ctx, jc, st.AgentTo, m.Version); err != nil {
				return err
			}
		}
		dir := filepath.Join(s.updateDir(jc.ID()), "templates")
		if err := s.exportTemplates(ctx, jc, st.AgentTo, dir); err != nil {
			return err
		}
		st.ConfigAfter = dir
		return s.saveUpdateState(jc.ID(), st)
	}); err != nil {
		return nil, err
	}
	id, rep, err := s.takeBackup(ctx, jc)
	if err != nil {
		return nil, err
	}
	st.BackupID = id
	jc.Logf("info", "pre-update backup %s (%d bytes) verified", id, rep.SizeBytes)
	if err := jc.Step("rehearsal", func(ctx context.Context) error {
		schema, err := s.rehearse(ctx, jc, st, id, rep)
		st.RehearsalSchema = schema
		if err != nil {
			return &jobs.CodedError{Code: "rehearsal_failed", Err: err}
		}
		return s.saveUpdateState(jc.ID(), st)
	}); err != nil {
		return nil, err
	}
	if err := s.inWindow(p.Window); err != nil {
		return nil, err
	}
	if jc.CancelRequested() {
		return nil, jobs.ErrCancelled
	}
	return s.finishTransition(ctx, jc, st)
}

// finishTransition runs the critical part shared by update.run and update.rollback and the agent hand-over.
func (s *Service) finishTransition(ctx context.Context, jc *jobs.JobContext, st *updateState) (any, error) {
	if err := s.transition(ctx, jc, st); err != nil {
		return nil, s.transitionFailed(ctx, jc, st, err)
	}
	agentUpdated := false
	if st.AgentTo != st.AgentFrom {
		err := jc.Critical("agent", func(ctx context.Context) error {
			var err error
			agentUpdated, err = s.handover(ctx, jc, jc.ID(), st)
			return err
		})
		if errors.Is(err, jobs.ErrHandover) {
			return nil, err
		}
		if err != nil {
			st.Warnings = append(st.Warnings, "agent hand-over: "+err.Error())
		}
	}
	return s.completed(jc.ID(), st, agentUpdated), nil
}

// completed records a successful transition and returns the job result.
func (s *Service) completed(jobID string, st *updateState, agentUpdated bool) map[string]any {
	st.Phase = "done"
	_ = s.saveUpdateState(jobID, st)
	s.addHistory(UpdateRecord{JobID: jobID, Kind: st.Kind, From: st.From, To: st.To, State: string(jobs.Succeeded), At: s.Now().UTC(),
		KeptPG: st.KeptPG, LastWAL: st.LastWAL, SchemaBefore: st.SchemaBefore, SchemaAfter: st.SchemaAfter, FromEnv: st.FromEnv,
		ConfigBefore: st.ConfigBefore, AgentUpdated: agentUpdated, Warnings: st.Warnings})
	return map[string]any{
		"kind": st.Kind, "from": st.From, "to": st.To, "backup": nilIfEmpty(st.BackupID), "schemaBefore": nilIfEmpty(st.SchemaBefore),
		"schemaAfter": nilIfEmpty(st.SchemaAfter), "rehearsalSchema": nilIfEmpty(st.RehearsalSchema), "keptVolume": nilIfEmpty(st.KeptPG),
		"agentUpdated": agentUpdated, "warnings": st.Warnings, "hostActionRequired": st.HostActions,
		"durationSeconds": int(s.Now().Sub(st.StartedAt).Seconds()),
	}
}

func (s *Service) inWindow(w *updateWindow) error {
	if w == nil {
		return nil
	}
	start, _ := time.Parse(time.RFC3339, w.Start)
	end, _ := time.Parse(time.RFC3339, w.End)
	now := s.Now()
	if now.Before(start.Add(-5*time.Minute)) || now.After(end) {
		return &jobs.CodedError{Code: "window_closed", Err: fmt.Errorf("outside the maintenance window %s – %s", w.Start, w.End)}
	}
	return nil
}

// imageEnv picks the image lines and the version of ultra.env.
func imageEnv(env map[string]string) map[string]string {
	out := map[string]string{"ULTRA_VERSION": env["ULTRA_VERSION"]}
	for _, k := range release.Keys() {
		out[release.EnvKey[k]] = env[release.EnvKey[k]]
	}
	return out
}

// targetEnv: the release's images as ultra.env lines (registry mirror kept for our images, as install.sh does).
func (s *Service) targetEnv(m *release.Manifest, cur map[string]string) map[string]string {
	out := map[string]string{"ULTRA_VERSION": m.Version}
	mirror := inferMirror(cur["API_IMAGE"], m.Images["api"].Ref)
	for _, k := range release.Keys() {
		im, _ := m.Image(k)
		if _, ours := m.Images[k]; ours {
			out[release.EnvKey[k]] = release.ImageRef(im, mirror)
		} else {
			out[release.EnvKey[k]] = release.ImageRef(im, "")
		}
	}
	return out
}

// inferMirror returns the registry prefix the installation pulls our images from when it differs from the manifest's
// (install.sh --registry: <mirror>/<last path segment>).
func inferMirror(current, manifestRef string) string {
	repo, _, ok := strings.Cut(current, "@")
	if !ok || strings.HasPrefix(current, "sha256:") || repo == manifestRef {
		return ""
	}
	i, j := strings.LastIndex(repo, "/"), strings.LastIndex(manifestRef, "/")
	if i < 0 || j < 0 || repo[i+1:] != manifestRef[j+1:] {
		return ""
	}
	return repo[:i]
}

var imageRefRe = regexp.MustCompile(`^([a-z0-9][a-z0-9._:/-]{0,254}@)?sha256:[0-9a-f]{64}$`)

// ensureImages makes every target image present locally: online by digest, offline from the bundle (image ids
// verified against the signed manifest; ultra.env then pins the ids, as install.sh does offline).
func (s *Service) ensureImages(ctx context.Context, jc runner, m *release.Manifest, st *updateState) error {
	for k, v := range st.ToEnv {
		if k != "ULTRA_VERSION" && !imageRefRe.MatchString(v) {
			return fmt.Errorf("refusing image reference %q for %s", v, k)
		}
	}
	if st.Bundle != "" {
		return s.loadBundle(ctx, jc, m, st)
	}
	for _, k := range release.Keys() {
		ref := st.ToEnv[release.EnvKey[k]]
		im, _ := m.Image(k)
		if _, digests, err := s.D.ImageInspect(ctx, ref); err == nil && hasDigest(digests, im.Digest) {
			continue
		}
		jc.Logf("info", "pulling %s", ref)
		if err := s.D.PullImage(ctx, ref, nil); err != nil {
			return &jobs.CodedError{Code: "image_pull_failed", Err: fmt.Errorf("%s: %w", ref, err)}
		}
		if _, digests, err := s.D.ImageInspect(ctx, ref); err != nil || !hasDigest(digests, im.Digest) {
			return &jobs.CodedError{Code: "digest_mismatch", Err: fmt.Errorf("%s: pulled image does not carry the signed digest %s", ref, im.Digest)}
		}
		jc.Beat()
	}
	jc.Logf("info", "all %d images present, pinned by the digests of the signed manifest", len(release.Keys()))
	return nil
}

func hasDigest(repoDigests []string, d string) bool {
	for _, r := range repoDigests {
		if strings.HasSuffix(r, "@"+d) {
			return true
		}
	}
	return false
}

func (s *Service) loadBundle(ctx context.Context, jc runner, m *release.Manifest, st *updateState) error {
	p := filepath.Join(s.Cfg.UpdatesDir, st.Bundle)
	key, err := s.releaseKey()
	if err != nil {
		return err
	}
	// the bundle is read again: its manifest must still be the verified one (no swap between check and run)
	mb, bb, err := readBundleManifest(p)
	if err != nil {
		return err
	}
	m2, _, err := release.VerifyManifest(mb, bb, key)
	if err != nil || m2.Version != m.Version {
		return &jobs.CodedError{Code: "signature_invalid", Err: fmt.Errorf("offline bundle %s no longer verifies: %v", st.Bundle, err)}
	}
	arch := s.Arch()
	check := func() (map[string]string, []string) {
		ids, bad := map[string]string{}, []string{}
		for _, k := range release.Keys() {
			im, _ := m.Image(k)
			id, _, err := s.D.ImageInspect(ctx, im.Tag)
			if err != nil || !release.LocalIDMatches(im, arch, id) {
				bad = append(bad, k)
				continue
			}
			ids[k] = id
		}
		return ids, bad
	}
	ids, bad := check()
	if len(bad) > 0 {
		jc.Logf("info", "loading images.tar from %s", st.Bundle)
		found := false
		err := bundleReader(p, func(name string, r io.Reader) (bool, error) {
			if name != "images.tar" {
				return false, nil
			}
			found = true
			return true, s.D.LoadImages(ctx, r, nil)
		})
		if err != nil {
			return &jobs.CodedError{Code: "image_load_failed", Err: err}
		}
		if !found {
			return &jobs.CodedError{Code: "image_load_failed", Err: errors.New("bundle has no images.tar")}
		}
		if ids, bad = check(); len(bad) > 0 {
			return &jobs.CodedError{Code: "digest_mismatch", Err: fmt.Errorf("loaded image(s) %s do not match the signed manifest; nothing is run from them", strings.Join(bad, ", "))}
		}
	}
	for k, id := range ids {
		st.ToEnv[release.EnvKey[k]] = id
	}
	st.AgentTo = st.ToEnv["AGENT_IMAGE"]
	jc.Logf("info", "all %d images loaded, image ids match the signed manifest", len(ids))
	return nil
}

// rehearseAgent runs the new agent binary once (`ultra-agent version`) before anything is changed.
func (s *Service) rehearseAgent(ctx context.Context, jc runner, image, want string) error {
	var out []string
	spec := docker.CreateSpec{Image: image, Entrypoint: []string{"/usr/local/bin/ultra-agent", "version"}, User: rootUser, NetworkMode: "none", MemoryBytes: 128 << 20}
	if err := s.runTool(ctx, jc, "agentcheck", spec, &out, nil); err != nil {
		return &jobs.CodedError{Code: "agent_rehearsal_failed", Err: err}
	}
	got := strings.TrimSpace(strings.Join(out, ""))
	if got != want {
		return &jobs.CodedError{Code: "agent_rehearsal_failed", Err: fmt.Errorf("new agent reports version %q, the manifest %q", got, want)}
	}
	jc.Logf("info", "new agent binary starts and reports version %s", got)
	return nil
}

// exportTemplates copies the deployment templates out of an agent image (`ultra-agent templates export`).
func (s *Service) exportTemplates(ctx context.Context, jc runner, image, dir string) error {
	_ = os.RemoveAll(dir)
	if err := fsutil.MkdirPrivate(dir, 0o700); err != nil {
		return err
	}
	spec := docker.CreateSpec{Image: image, Entrypoint: []string{"/usr/local/bin/ultra-agent", "templates", "export", "/out"}, User: rootUser,
		NetworkMode: "none", MemoryBytes: 128 << 20, Mounts: []docker.Mount{{Type: "bind", Source: filepath.ToSlash(dir), Target: "/out"}}}
	if err := s.runTool(ctx, jc, "templates", spec, nil, nil); err != nil {
		return fmt.Errorf("templates of %s: %w", image, err)
	}
	if !fileExists(filepath.Join(dir, "compose.prod.yaml")) {
		return errors.New("the agent image carries no compose.prod.yaml template")
	}
	return nil
}

// ---- managed configuration files (what install.sh renders from the templates)

// managedFiles maps a template path to its place under /opt/rdlultra/config.
func managedFiles(templates string) map[string]string {
	out := map[string]string{
		"compose.prod.yaml":                 "compose.yaml",
		"caddy/Caddyfile":                   "caddy/Caddyfile",
		"caddy/maintenance/index.html":      "caddy/maintenance/index.html",
		"socket-proxy/haproxy.cfg.template": "socket-proxy/haproxy.cfg.template",
		"postgres/init-wal-dir.sh":          "postgres/init-wal-dir.sh",
		"upgrade/upgrade.sh":                "upgrade/upgrade.sh",
	}
	if templates != "" {
		// O3 releases render the Caddyfile from caddy/Caddyfile.tmpl with the installed settings (renderInstalled)
		if _, err := os.Stat(filepath.Join(templates, filepath.FromSlash(tmplCaddyfile))); err == nil {
			delete(out, "caddy/Caddyfile")
		}
		ms, _ := filepath.Glob(filepath.Join(templates, "backup", "*.sh"))
		for _, m := range ms {
			out["backup/"+filepath.Base(m)] = "backup/" + filepath.Base(m)
		}
	}
	return out
}

// snapshotConfig copies ultra.env and every managed file (as installed) into dir.
func (s *Service) snapshotConfig(dir string) error {
	_ = os.RemoveAll(dir)
	// settings.json and the ACME CA root (O3) travel with the snapshot: a rollback restores the previous rendering
	// and so do the custom certificate outputs (O6; the key keeps 0600 in the snapshot and when put back)
	files := map[string]bool{"ultra.env": true, outSettings: true, outCaRoot: true, outCustomCaRoot: true, outCustomCert: true, outCustomKey: true}
	for _, dst := range managedFiles("") {
		files[dst] = true
	}
	ms, _ := filepath.Glob(filepath.Join(s.Cfg.ConfigDir(), "backup", "*.sh"))
	for _, m := range ms {
		files["backup/"+filepath.Base(m)] = true
	}
	for rel := range files {
		b, err := os.ReadFile(filepath.Join(s.Cfg.ConfigDir(), rel))
		if errors.Is(err, os.ErrNotExist) {
			continue
		}
		if err != nil {
			return err
		}
		if err := s.writeSnapshotFile(dir, rel, b); err != nil { // the key by reference (O7, snapshot.go)
			return err
		}
	}
	return nil
}

// installTemplates writes the new release's templates over the managed files; returns the changed config paths.
func (s *Service) installTemplates(dir string) ([]string, error) {
	var changed []string
	for src, dst := range managedFiles(dir) {
		b, err := os.ReadFile(filepath.Join(dir, src))
		if errors.Is(err, os.ErrNotExist) {
			continue
		}
		if err != nil {
			return changed, err
		}
		if old, err := os.ReadFile(filepath.Join(s.Cfg.ConfigDir(), dst)); err == nil && string(old) == string(b) {
			continue
		}
		if err := os.MkdirAll(filepath.Dir(filepath.Join(s.Cfg.ConfigDir(), dst)), 0o755); err != nil {
			return changed, err
		}
		if err := fsutil.WriteFileAtomic(filepath.Join(s.Cfg.ConfigDir(), dst), b, 0o644); err != nil {
			return changed, err
		}
		changed = append(changed, dst)
	}
	if _, err := os.Stat(filepath.Join(dir, filepath.FromSlash(tmplCaddyfile))); err == nil {
		ch, err := s.renderInstalled(dir)
		if err != nil {
			return changed, err
		}
		changed = append(changed, ch...)
	}
	return changed, nil
}

// renderInstalled renders the release's Caddyfile.tmpl and settings.env.tmpl with the installed settings
// (settings.json, else derived from ultra.env), so the settings survive the update; returns the changed paths.
func (s *Service) renderInstalled(templates string) ([]string, error) {
	in, err := installedSettings(s.Cfg.ConfigDir())
	if err != nil {
		return nil, fmt.Errorf("installed settings: %w", err)
	}
	serverIP := serverIPOf(readEnv(s.EnvFile()))
	if ps := in.Settings.Validate(serverIP); len(ps) > 0 {
		return nil, fmt.Errorf("installed settings (version %d, %s) are not valid for this release: %s %s", in.Version, orDash(in.Source), ps[0].Field, ps[0].Code)
	}
	p, err := planConfig(templates, s.Cfg.ConfigDir(), in.Settings, in.Version, serverIP)
	if err != nil {
		return nil, err
	}
	if err := s.writeOutputs(p); err != nil {
		return nil, err
	}
	return p.Changed, nil
}

// restoreSnapshot puts a configuration snapshot back (ultra.env included); returns the changed paths.
func (s *Service) restoreSnapshot(dir string) ([]string, error) {
	var changed []string
	err := filepath.WalkDir(dir, func(p string, d os.DirEntry, err error) error {
		if err != nil || d.IsDir() {
			return err
		}
		rel, _ := filepath.Rel(dir, p)
		var b []byte
		if strings.HasSuffix(rel, keyRefSuffix) { // certificate key stored by reference (O7)
			rel = strings.TrimSuffix(rel, keyRefSuffix)
			b, err = s.resolveKeyRef(p)
		} else {
			b, err = os.ReadFile(p)
		}
		if err != nil {
			return err
		}
		dst := filepath.Join(s.Cfg.ConfigDir(), rel)
		if old, err := os.ReadFile(dst); err == nil && string(old) == string(b) {
			return nil
		}
		mode := outputMode(filepath.ToSlash(rel))
		if err := os.MkdirAll(filepath.Dir(dst), 0o755); err != nil {
			return err
		}
		changed = append(changed, filepath.ToSlash(rel))
		return fsutil.WriteFileAtomic(dst, b, mode)
	})
	return changed, err
}

// ---- the transition (critical)

var composePhases = [][]string{{"postgres", "valkey", "s3"}, {"api"}, {"web", "caddy", "backup"}}

func (s *Service) transition(ctx context.Context, jc *jobs.JobContext, st *updateState) error {
	logf := func(f string, a ...any) { jc.Logf("info", f, a...) }
	if err := jc.Critical("maintenance", func(ctx context.Context) error {
		st.ConfigBefore = filepath.Join(s.updateDir(jc.ID()), "config-before")
		if err := s.snapshotConfig(st.ConfigBefore); err != nil {
			return fmt.Errorf("configuration snapshot: %w", err)
		}
		st.MaintenanceWasOn = s.Maintenance().Enabled
		st.Phase = "maintenance"
		if err := s.saveUpdateState(jc.ID(), st); err != nil {
			return err
		}
		return s.setMaintenance(jc.ID(), st.Kind+" "+st.From+" → "+st.To)
	}); err != nil {
		return err
	}
	if err := jc.Critical("snapshot", func(ctx context.Context) error {
		if err := s.StopServices(ctx, logf, "api", "web", "backup"); err != nil {
			return err
		}
		schema, err := s.liveSchema(ctx, jc)
		if err != nil {
			return err
		}
		st.SchemaBefore = schema
		seg, err := s.switchWALSegment(ctx, jc)
		if err != nil {
			return err
		}
		st.LastWAL = seg
		if err := s.StopServices(ctx, logf, "postgres"); err != nil {
			return err
		}
		vol, _, err := s.volumeOf(ctx, "postgres", pgDataPath)
		if err != nil || vol == "" {
			return fmt.Errorf("database volume not found (%v)", err)
		}
		st.PGVolume = vol
		st.KeptPG = s.Cfg.Project + "_pgdata_before_" + st.Kind + "_" + s.Now().UTC().Format("20060102T150405Z")
		if err := s.saveUpdateState(jc.ID(), st); err != nil {
			return err
		}
		if err := s.copyVolumeLabels(ctx, jc, "keeppg", vol, st.KeptPG, pgDataPath, pgUser, map[string]string{LabelKeptBeforeUpdate: jc.ID()}); err != nil {
			return err
		}
		st.Phase = "kept"
		jc.Logf("info", "database cold copy %s taken (schema %s, last archived WAL %s)", st.KeptPG, orDash(st.SchemaBefore), st.LastWAL)
		return s.saveUpdateState(jc.ID(), st)
	}); err != nil {
		return err
	}
	if err := jc.Critical("swap", func(ctx context.Context) error {
		st.Phase = "swapping"
		if err := s.saveUpdateState(jc.ID(), st); err != nil {
			return err
		}
		var changed []string
		var err error
		if st.Kind == "update" {
			changed, err = s.installTemplates(st.ConfigAfter)
		} else {
			changed, err = s.restoreSnapshot(st.ConfigAfter)
		}
		if err != nil {
			return fmt.Errorf("configuration: %w", err)
		}
		if err := s.writeEnvValues(st.ToEnv); err != nil {
			return fmt.Errorf("ultra.env: %w", err)
		}
		jc.Logf("info", "ultra.env pinned to %s; configuration files changed: %s", st.To, orDash(strings.Join(changed, ", ")))
		if st.DataFrom != "" {
			jc.Logf("warn", "putting the data from before the update back (%s); writes made since then are discarded", st.DataFrom)
			if err := s.copyVolume(ctx, jc, "datapg", st.DataFrom, st.PGVolume, pgDataPath, pgUser, "", false); err != nil {
				return err
			}
			if err := s.moveAsideWAL(ctx, jc, st.DataWAL, jc.ID()); err != nil {
				return err
			}
		}
		if err := s.composePhases(ctx, jc, st.HelperImage); err != nil {
			return err
		}
		if contains(changed, "caddy/Caddyfile") || contains(changed, outCaRoot) {
			if c, err := s.ServiceContainer(ctx, "caddy"); err == nil {
				jc.Logf("info", "Caddyfile changed: restarting caddy")
				if err := s.D.Restart(ctx, c.ID, 30*time.Second); err != nil {
					return fmt.Errorf("restart caddy: %w", err)
				}
			}
		}
		if contains(changed, "socket-proxy/haproxy.cfg.template") {
			st.HostActions = append(st.HostActions, "socket-proxy-policy")
		}
		if st.FromEnv["SOCKET_PROXY_IMAGE"] != st.ToEnv["SOCKET_PROXY_IMAGE"] {
			st.HostActions = append(st.HostActions, "socket-proxy-image")
		}
		st.Phase = "swapped"
		return s.saveUpdateState(jc.ID(), st)
	}); err != nil {
		return err
	}
	if err := jc.Critical("health", func(ctx context.Context) error {
		if err := s.healthGate(ctx, jc, st.HelperImage); err != nil {
			return &jobs.CodedError{Code: "health_gate_failed", Err: err}
		}
		schema, err := s.liveSchema(ctx, jc)
		if err != nil {
			return err
		}
		st.SchemaAfter = schema
		st.Phase = "healthy"
		jc.Logf("info", "health gate passed on %s (schema %s → %s)", st.To, orDash(st.SchemaBefore), orDash(st.SchemaAfter))
		return s.saveUpdateState(jc.ID(), st)
	}); err != nil {
		return err
	}
	return jc.Critical("maintenance-off", func(ctx context.Context) error {
		if !st.MaintenanceWasOn {
			return s.clearMaintenance()
		}
		jc.Logf("info", "maintenance mode was on before the %s and stays on", st.Kind)
		return nil
	})
}

func contains(a []string, v string) bool {
	for _, x := range a {
		if x == v {
			return true
		}
	}
	return false
}

// transitionFailed: diagnostic bundle, then the automatic rollback (K30 exception: no approval).
func (s *Service) transitionFailed(ctx context.Context, jc *jobs.JobContext, st *updateState, cause error) error {
	jc.Logf("error", "%s %s → %s failed: %v", st.Kind, st.From, st.To, cause)
	bg := context.WithoutCancel(ctx)
	s.attachDiag(bg, jc)
	var rbErr error
	_ = jc.Critical("rollback", func(ctx context.Context) error {
		rbErr = s.revert(bg, jc, jc.ID(), st)
		return rbErr
	})
	if rbErr != nil {
		return &jobs.CodedError{Code: "rollback_failed", Err: fmt.Errorf("%s failed (%v) and the automatic rollback failed too (%v); the data before the %s is kept in volume %s, the configuration in %s; maintenance mode stays on",
			st.Kind, cause, rbErr, st.Kind, orDash(st.KeptPG), orDash(st.ConfigBefore))}
	}
	s.addHistory(UpdateRecord{JobID: jc.ID(), Kind: st.Kind, From: st.From, To: st.To, State: string(jobs.RolledBack), At: s.Now().UTC(), Warnings: st.Warnings})
	var ce *jobs.CodedError
	if errors.As(cause, &ce) {
		return &jobs.RolledBackError{Err: fmt.Errorf("%s: %w; %s restored", ce.Code, cause, st.From)}
	}
	return &jobs.RolledBackError{Err: fmt.Errorf("%w; %s restored", cause, st.From)}
}

// attachDiag writes a diagnostic bundle as the job artifact (best effort).
func (s *Service) attachDiag(ctx context.Context, jc *jobs.JobContext) {
	dir, err := jc.ArtifactDir()
	if err != nil {
		return
	}
	name := "ultra-diag-" + s.Now().UTC().Format("20060102T150405Z") + ".zip"
	p := filepath.Join(dir, name)
	if _, err := s.BuildDiagBundle(ctx, jc, p, 500, func(f string, a ...any) { jc.Logf("warn", f, a...) }); err != nil {
		jc.Logf("warn", "diagnostic bundle: %v", err)
		return
	}
	sum, err1 := sha256File(p)
	fi, err2 := os.Stat(p)
	if err1 == nil && err2 == nil {
		_ = jc.SetArtifact(jobs.Artifact{Name: name, Size: fi.Size(), SHA256: sum})
		jc.Logf("info", "diagnostic bundle %s attached to the job", name)
	}
}

// revert puts the state from before the transition back: configuration, ultra.env, data (cold copy) and containers.
func (s *Service) revert(ctx context.Context, jc runner, jobID string, st *updateState) error {
	logf := func(f string, a ...any) { jc.Logf("info", f, a...) }
	switch st.Phase {
	case "", "prepared":
		jc.Logf("info", "nothing was changed yet")
		return nil
	case "maintenance", "kept":
		jc.Logf("info", "the release was not switched yet; starting the services again")
		if err := s.stackUpFor(ctx, jc, updateHealthTimeout); err != nil {
			return err
		}
	default:
		jc.Logf("warn", "rolling back to %s", st.From)
		if err := s.StopServices(ctx, logf, "postgres", "api", "web", "backup"); err != nil {
			return err
		}
		if st.ConfigBefore == "" || !dirExists(st.ConfigBefore) {
			return errors.New("configuration snapshot missing")
		}
		changed, err := s.restoreSnapshot(st.ConfigBefore)
		if err != nil {
			return fmt.Errorf("configuration: %w", err)
		}
		jc.Logf("info", "configuration and ultra.env of %s restored (%s)", st.From, orDash(strings.Join(changed, ", ")))
		if st.KeptPG == "" || st.PGVolume == "" {
			return errors.New("no database cold copy recorded")
		}
		after := st.LastWAL
		if st.DataFrom != "" {
			after = st.DataWAL
		}
		if err := s.moveAsideWAL(ctx, jc, after, jobID+"-reverted"); err != nil {
			return err
		}
		if st.DataFrom != "" {
			if err := s.moveBackWAL(ctx, jc, jobID); err != nil {
				return err
			}
		}
		if err := s.copyVolume(ctx, jc, "backpg", st.KeptPG, st.PGVolume, pgDataPath, pgUser, "", false); err != nil {
			return err
		}
		helper := st.HelperImage
		if helper == "" {
			helper = s.BackupImage()
		}
		if err := s.composePhases(ctx, jc, helper); err != nil {
			return err
		}
		if contains(changed, "caddy/Caddyfile") || contains(changed, outCaRoot) {
			if c, err := s.ServiceContainer(ctx, "caddy"); err == nil {
				_ = s.D.Restart(ctx, c.ID, 30*time.Second)
			}
		}
		if err := s.healthGate(ctx, jc, helper); err != nil {
			return err
		}
	}
	if !st.MaintenanceWasOn {
		if err := s.clearMaintenance(); err != nil {
			return err
		}
	}
	jc.Logf("info", "%s restored and healthy", st.From)
	return nil
}

// liveSchema reads the newest successful Flyway version of the production database.
func (s *Service) liveSchema(ctx context.Context, jc runner) (string, error) {
	script := psqlPrelude + `echo "schema=$(q "select version from flyway_schema_history where success order by installed_rank desc limit 1" 2>/dev/null || true)"`
	spec := s.toolSpec(rootUser, s.Cfg.StackNetwork, script, mountOf(s.Cfg.BackupSecretsMount, "/run/secrets/ultra", true))
	var out []string
	if err := s.runTool(ctx, jc, "schema", spec, &out, nil); err != nil {
		return "", err
	}
	return keyValues(out)["schema"], nil
}

var walNameRe = regexp.MustCompile(`^[0-9A-F]{24}$`)

// switchWALSegment closes the current WAL segment, waits until it is archived and returns its name.
func (s *Service) switchWALSegment(ctx context.Context, jc runner) (string, error) {
	script := psqlPrelude + `seg=$(q "select pg_walfile_name(pg_switch_wal())"); i=0
until [ "$(q "select coalesce(last_archived_wal, '') >= '$seg' from pg_stat_archiver")" = t ]; do
  i=$((i + 1)); [ $i -le 60 ] || { echo "WAL segment $seg not archived after 120 s" >&2; exit 4; }; sleep 2
done
echo "archived=$(q "select last_archived_wal from pg_stat_archiver")"`
	spec := s.toolSpec(rootUser, s.Cfg.StackNetwork, script, mountOf(s.Cfg.BackupSecretsMount, "/run/secrets/ultra", true))
	var out []string
	if err := s.runTool(ctx, jc, "switchwal", spec, &out, nil); err != nil {
		return "", err
	}
	seg := keyValues(out)["archived"]
	if !walNameRe.MatchString(seg) {
		return "", fmt.Errorf("unexpected archived WAL segment %q", seg)
	}
	return seg, nil
}

// moveAsideWAL moves archived WAL files of the same timeline written after segment `after` into
// wal/.abandoned-<tag>/: postgres continues from the cold copy and will write segments with those names again (the
// archive command never overwrites). The files are kept, never deleted.
func (s *Service) moveAsideWAL(ctx context.Context, jc runner, after, tag string) error {
	if !walNameRe.MatchString(after) {
		return fmt.Errorf("no valid WAL position recorded (%q)", after)
	}
	script := `set -eu; W=/backup/wal; A="$1"; D="$W/.abandoned-$2"; tl=$(printf %s "$A" | cut -c1-8); n=0
mkdir -p "$D"
for f in "$W"/*; do
  [ -f "$f" ] || continue
  b=${f##*/}; seg=$(printf %s "$b" | cut -c1-24)
  printf %s "$seg" | grep -Eq '^[0-9A-F]{24}$' || continue
  [ "$(printf %s "$seg" | cut -c1-8)" = "$tl" ] || continue
  [ "$seg" != "$A" ] || continue
  [ "$(printf '%s\n%s\n' "$seg" "$A" | sort | tail -n 1)" = "$seg" ] || continue
  mv "$f" "$D/"; n=$((n + 1))
done
echo "moved=$n"`
	spec := s.toolSpec(pgUser, "", script, mountOf(s.Cfg.BackupsMount, "/backup", false))
	spec.Cmd = []string{after, tag}
	var out []string
	if err := s.runTool(ctx, jc, "walaside", spec, &out, nil); err != nil {
		return fmt.Errorf("moving WAL aside: %w", err)
	}
	jc.Logf("info", "%s archived WAL file(s) after %s moved to wal/.abandoned-%s", orDash(keyValues(out)["moved"]), after, tag)
	return nil
}

// moveBackWAL undoes moveAsideWAL of tag.
func (s *Service) moveBackWAL(ctx context.Context, jc runner, tag string) error {
	script := `set -eu; W=/backup/wal; D="$W/.abandoned-$1"; n=0
[ -d "$D" ] || { echo "moved=0"; exit 0; }
for f in "$D"/*; do [ -f "$f" ] || continue; mv "$f" "$W/"; n=$((n + 1)); done
rmdir "$D" 2>/dev/null || true
echo "moved=$n"`
	spec := s.toolSpec(pgUser, "", script, mountOf(s.Cfg.BackupsMount, "/backup", false))
	spec.Cmd = []string{tag}
	var out []string
	if err := s.runTool(ctx, jc, "walback", spec, &out, nil); err != nil {
		return fmt.Errorf("moving WAL back: %w", err)
	}
	jc.Logf("info", "%s WAL file(s) moved back from wal/.abandoned-%s", orDash(keyValues(out)["moved"]), tag)
	return nil
}

// ---- compose helper

var composeLabelFiles = "com.docker.compose.project.config_files"
var composeLabelEnv = "com.docker.compose.project.environment_file"

// composeFiles returns the compose files and env file the stack was started with (labels of a service container),
// each required to live in the configuration directory.
func (s *Service) composeFiles(ctx context.Context) ([]string, string, error) {
	files := []string{filepath.Join(s.Cfg.ConfigDir(), "compose.yaml")}
	envFile := s.EnvFile()
	for _, svc := range []string{"api", "postgres", "caddy"} {
		c, err := s.ServiceContainer(ctx, svc)
		if err != nil {
			continue
		}
		if f := c.Labels[composeLabelFiles]; f != "" {
			files = strings.Split(f, ",")
		}
		if e := c.Labels[composeLabelEnv]; e != "" {
			envFile = strings.Split(e, ",")[0]
		}
		break
	}
	under := func(p string) bool {
		rel, err := filepath.Rel(s.Cfg.ConfigDir(), p)
		return err == nil && filepath.IsAbs(p) && !strings.HasPrefix(rel, "..") && !strings.ContainsAny(p, " \t\n'\"$`\\")
	}
	for _, f := range files {
		if !under(f) {
			return nil, "", fmt.Errorf("compose file %q is outside %s", f, s.Cfg.ConfigDir())
		}
	}
	if !under(envFile) {
		return nil, "", fmt.Errorf("env file %q is outside %s", envFile, s.Cfg.ConfigDir())
	}
	return files, envFile, nil
}

const composeScript = `set -eu
args=""
for f in $COMPOSE_FILES; do args="$args -f $f"; done
# shellcheck disable=SC2086
docker compose -p "$PROJECT" $args --env-file "$ENV_FILE" up -d --no-deps --pull never "$@"`

func (s *Service) composeSpec(image string, files []string, envFile string, script string, services []string, rwConfig bool) docker.CreateSpec {
	return docker.CreateSpec{
		Image:      image,
		Entrypoint: []string{"/bin/sh", "-c", script, "compose"},
		Cmd:        services,
		User:       rootUser,
		Env: []string{"DOCKER_HOST=" + s.Cfg.DockerHost, "HOME=/tmp", "DOCKER_CONFIG=/tmp/.docker", "PROJECT=" + s.Cfg.Project,
			"COMPOSE_FILES=" + strings.Join(files, " "), "ENV_FILE=" + envFile},
		Mounts:      []docker.Mount{{Type: "bind", Source: filepath.ToSlash(s.Cfg.ConfigDir()), Target: s.Cfg.ConfigDir(), ReadOnly: !rwConfig}},
		NetworkMode: s.Cfg.ProxyNetwork,
		MemoryBytes: 256 << 20,
	}
}

// composePhases recreates/starts the stack services in dependency order and waits for each to be healthy.
func (s *Service) composePhases(ctx context.Context, jc runner, image string) error {
	files, envFile, err := s.composeFiles(ctx)
	if err != nil {
		return err
	}
	for i, phase := range composePhases {
		jc.Logf("info", "docker compose up %s", strings.Join(phase, " "))
		spec := s.composeSpec(image, files, envFile, composeScript, phase, false)
		if err := s.runTool(ctx, jc, fmt.Sprintf("compose%d", i+1), spec, nil, nil); err != nil {
			return fmt.Errorf("compose up %s: %w", strings.Join(phase, " "), err)
		}
		for _, name := range phase {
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
	}
	return nil
}

// healthGate: every service healthy, then API readiness, synthetic sign-in, web home and a public page, probed from
// a one-off container on the frontend network (the maintenance page hides them behind Caddy).
func (s *Service) healthGate(ctx context.Context, jc runner, image string) error {
	for _, name := range StackOrder {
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
	script := `set -eu
chk() { i=0; until wget -q -O /dev/null -T 10 "$1"; do i=$((i + 1)); [ $i -lt 30 ] || { echo "health gate: $1 failed" >&2; exit 1; }; sleep 4; done; echo "ok $1"; }
chk http://api:8080/actuator/health/readiness
chk http://api:8080/actuator/health/signin
chk http://web:3000/tr
chk http://web:3000/tr/publications`
	spec := s.toolSpec(rootUser, s.Cfg.FrontendNetwork, script)
	spec.Image = image
	var out []string
	if err := s.runTool(ctx, jc, "probe", spec, &out, nil); err != nil {
		return err
	}
	for _, l := range out {
		jc.Logf("info", "health gate %s", l)
	}
	return nil
}

// copyVolumeLabels is copyVolume into a new volume with the given labels.
func (s *Service) copyVolumeLabels(ctx context.Context, jc runner, step, from, to, path, user string, labels map[string]string) error {
	l := map[string]string{LabelManaged: "true", LabelJob: jc.ID(), "net.rdlultra.project": s.Cfg.Project}
	for k, v := range labels {
		l[k] = v
	}
	return s.copyVolumeWith(ctx, jc, step, from, to, path, user, &docker.VolumeOptions{Labels: l})
}
