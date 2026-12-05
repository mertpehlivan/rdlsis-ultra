// Package ops implements the closed operation list of agent-protocol §5 on top of the job engine and the
// Docker Engine API (through docker-socket-proxy).
package ops

import (
	"context"
	"encoding/json"
	"errors"
	"fmt"
	"io"
	"path/filepath"
	"regexp"
	"strings"
	"sync"
	"time"

	"rdlultra.net/agent/internal/auth"
	"rdlultra.net/agent/internal/config"
	"rdlultra.net/agent/internal/docker"
	"rdlultra.net/agent/internal/jobs"
)

// Docker is the subset of the Engine API the operations use (implemented by *docker.Client and test fakes).
type Docker interface {
	Ping(ctx context.Context) error
	ListContainers(ctx context.Context, all bool, labels ...string) ([]docker.Container, error)
	Inspect(ctx context.Context, id string) (*docker.ContainerJSON, error)
	Restart(ctx context.Context, id string, timeout time.Duration) error
	Start(ctx context.Context, id string) error
	Stop(ctx context.Context, id string, timeout time.Duration) error
	Kill(ctx context.Context, id string) error
	Remove(ctx context.Context, id string) error
	Wait(ctx context.Context, id string) (int, error)
	Create(ctx context.Context, name string, s docker.CreateSpec) (string, error)
	Logs(ctx context.Context, id string, o docker.LogOptions, fn func(docker.LogLine) error) error
	Stats(ctx context.Context, id string) (*docker.Stats, error)
	Info(ctx context.Context) (*docker.Info, error)
	AttachStdin(ctx context.Context, name string) (io.WriteCloser, error)
	// O5 updates
	PullImage(ctx context.Context, ref string, progress func(string)) error
	ImageInspect(ctx context.Context, ref string) (id string, repoDigests []string, err error)
	LoadImages(ctx context.Context, r io.Reader, progress func(string)) error
	NetworkExists(ctx context.Context, name string) (bool, error)
	// O7 hardening audit (read only)
	ListVolumes(ctx context.Context, label string) ([]docker.Volume, error)
}

// runner is what a one-off container run reports to: a running job (*jobs.JobContext) or the recovery of an
// interrupted job after an agent restart.
type runner interface {
	ID() string
	Logf(level, format string, args ...any)
	Beat()
}

// recoveryRunner adapts the engine's recovery log function.
type recoveryRunner struct {
	id   string
	logf func(level, msg string)
}

func (r recoveryRunner) ID() string { return r.id }
func (r recoveryRunner) Logf(level, format string, args ...any) {
	r.logf(level, fmt.Sprintf(format, args...))
}
func (r recoveryRunner) Beat() {}

// Labels put on everything the agent creates.
const (
	LabelManaged = "net.rdlultra.managed"
	LabelJob     = "net.rdlultra.job"
	LabelProject = "com.docker.compose.project"
	LabelService = "com.docker.compose.service"
)

// Restartable services (agent-protocol §5; postgres only in maintenance mode, later phase).
var Restartable = map[string]bool{"api": true, "web": true, "valkey": true, "caddy": true}

// Service bundles configuration and dependencies of the operations.
type Service struct {
	Cfg       *config.Config
	D         Docker
	Engine    *jobs.Engine
	Now       func() time.Time
	StartedAt time.Time
	// HealthTimeout bounds waiting for a restarted container (tests shorten it).
	HealthTimeout time.Duration
	PollEvery     time.Duration
	// UpdateDiskBase is the free space an update needs besides the new backup (images, cold copy headroom).
	UpdateDiskBase uint64
	// O6 secret rotation: which key ids authenticate requests (agent key switch) and the keys the agent accepts.
	KeyUsage *auth.KeyUsage
	KeyIDs   func() map[string][]byte
	// SecretWait bounds the waits of a rotation for the API (switch, reseal, confirmation); tests shorten them.
	SecretSwitchTimeout, KekResealTimeout, KekConfirmTimeout time.Duration
	// O8 heartbeat: loop tick (default 30 s) and the transport (default: one-off curl container); tests replace them
	HeartbeatTick      time.Duration
	HeartbeatTransport hbTransport
	// uploadMu serialises the O9 dump upload endpoints and import.cleanup
	uploadMu sync.Mutex
}

// New creates the service.
func New(cfg *config.Config, d Docker, now func() time.Time) *Service {
	return &Service{Cfg: cfg, D: d, Now: now, StartedAt: now(), HealthTimeout: 3 * time.Minute, PollEvery: 2 * time.Second, UpdateDiskBase: 5 << 30,
		SecretSwitchTimeout: 5 * time.Minute, KekResealTimeout: cfg.KekResealTimeout, KekConfirmTimeout: 10 * time.Minute}
}

// Ops returns the full closed operation list with implementations bound to s.
func (s *Service) Ops() []*jobs.Op {
	q := func(t, phase string, impl bool) *jobs.Op {
		return &jobs.Op{Type: t, Kind: "query", Implemented: impl, Phase: phase}
	}
	return []*jobs.Op{
		q("status", "O1", true),
		q("services.list", "O1", true),
		{Type: "logs.stream", Kind: "stream", Implemented: true, Phase: "O1"},
		q("backup.list", "O1", true),
		q("heartbeat.preview", "O1", true),
		q("update.check", "O5", true),
		q("config.current", "O3", true),
		q("config.render", "O3", true),
		q("cert.status", "O6", true),
		q("cert.upload", "O6", true),
		q("secret.status", "O6", true),
		q("hardening.latest", "O7", true),
		q("migration.status", "O7", true),
		q("import.upload", "O9", true),
		{Type: "service.restart", Kind: "job", Destructive: true, Implemented: true, Phase: "O1", Validate: validateRestart, Run: s.runRestart},
		{Type: "maintenance.on", Kind: "job", Destructive: true, Implemented: true, Phase: "O1", Validate: validateMaintenanceOn, Run: s.runMaintenanceOn},
		{Type: "maintenance.off", Kind: "job", Destructive: true, Implemented: true, Phase: "O1", Run: s.runMaintenanceOff},
		{Type: "backup.run", Kind: "job", Destructive: true, Implemented: true, Phase: "O1", Run: s.runBackup, Recover: s.recoverBackup},
		{Type: "backup.verify", Kind: "job", Implemented: true, Phase: "O1", Validate: validateVerify, Run: s.runVerify},
		{Type: "diag.bundle", Kind: "job", Implemented: true, Phase: "O1", Validate: validateDiag, Run: s.runDiag},
		{Type: "backup.restore", Kind: "job", Destructive: true, FourEyes: true, Implemented: true, Phase: "O4", Validate: validateRestore, Run: s.runRestore, Recover: s.recoverRestore},
		{Type: "backup.offsite", Kind: "job", Implemented: true, Phase: "O4", Validate: validateOffsite, Run: s.runOffsite, AcceptsSecrets: true, ValidateSecrets: validateOffsiteSecrets},
		{Type: "backup.download", Kind: "stream", Implemented: true, Phase: "O4"},
		{Type: "update.run", Kind: "job", Destructive: true, Implemented: true, Phase: "O5", Validate: validateUpdate, Run: s.runUpdate, Resume: s.resumeUpdate},
		{Type: "update.rollback", Kind: "job", Destructive: true, FourEyes: true, Implemented: true, Phase: "O5", Validate: validateRollback, Run: s.runRollback, Resume: s.resumeUpdate},
		{Type: "config.apply", Kind: "job", Destructive: true, Implemented: true, Phase: "O3", Validate: validateConfigApply, Run: s.runConfigApply, Resume: s.resumeConfigApply},
		{Type: "secret.rotate", Kind: "job", Destructive: true, FourEyesWhen: "secret=kek", Implemented: true, Phase: "O6", // K30: KEK only
			Validate: validateSecretRotate, Run: s.runSecretRotate, Resume: s.resumeSecretRotate},
		{Type: "hardening.audit", Kind: "job", Implemented: true, Phase: "O7", Validate: validateHardening, Run: s.runHardening},
		{Type: "admin.reset_mfa", Kind: "job", Destructive: true, CLIOnly: true, Implemented: true, Phase: "O7",
			Validate: validateResetMFA, Run: s.runResetMFA},
		{Type: "migration.export", Kind: "job", Destructive: true, FourEyes: true, Implemented: true, Phase: "O7",
			Validate: validateMigrationExport, Run: s.runMigrationExport, AcceptsSecrets: true, ValidateSecrets: validateMigrationSecrets},
		{Type: "migration.import", Kind: "job", Destructive: true, CLIOnly: true, Implemented: true, Phase: "O7",
			Validate: validateMigrationImport, Run: s.runMigrationImport},
		{Type: "import.source", Kind: "job", Implemented: true, Phase: "O9", Validate: validateImportSource, Run: s.runImportSource,
			AcceptsSecrets: true, ValidateSecrets: validateImportSourceSecrets},
		{Type: "import.plan", Kind: "job", Implemented: true, Phase: "O9", Validate: validateImportPlan, Run: s.runImportPlan,
			AcceptsSecrets: true, ValidateSecrets: validateImportRunSecrets},
		{Type: "import.migrate", Kind: "job", Destructive: true, FourEyes: true, Implemented: true, Phase: "O9",
			Validate: validateImportMigrate, Run: s.runImportMigrate, AcceptsSecrets: true, ValidateSecrets: validateImportRunSecrets},
		{Type: "import.cleanup", Kind: "job", Implemented: true, Phase: "O9", Validate: validateImportCleanup, Run: s.runImportCleanup},
	}
}

// Cleanup stops and removes every container labelled with the job id and returns nil only once none is left.
func (s *Service) Cleanup(ctx context.Context, jobID string) error {
	cs, err := s.D.ListContainers(ctx, true, LabelJob+"="+jobID)
	if err != nil {
		return err
	}
	for _, c := range cs {
		_ = s.D.Kill(ctx, c.ID)
		if err := s.D.Remove(ctx, c.ID); err != nil {
			return err
		}
	}
	left, err := s.D.ListContainers(ctx, true, LabelJob+"="+jobID)
	if err != nil {
		return err
	}
	if len(left) > 0 {
		return fmt.Errorf("%d container(s) of job %s still present", len(left), jobID)
	}
	return nil
}

// ---- service lookup

// ServiceContainer finds the container of a compose service of the project.
func (s *Service) ServiceContainer(ctx context.Context, name string) (*docker.Container, error) {
	cs, err := s.D.ListContainers(ctx, true, LabelProject+"="+s.Cfg.Project, LabelService+"="+name)
	if err != nil {
		return nil, err
	}
	if len(cs) == 0 {
		return nil, errNoService
	}
	// prefer a running one (after a recreate the old one may linger briefly)
	for i := range cs {
		if cs[i].State == "running" {
			return &cs[i], nil
		}
	}
	return &cs[0], nil
}

var errNoService = errors.New("service not found")

// IsNoService reports an unknown service.
func IsNoService(err error) bool { return errors.Is(err, errNoService) }

var serviceNameRe = regexp.MustCompile(`^[a-z0-9][a-z0-9_-]{0,62}$`)

// ---- one-off job containers

func mountOf(spec, target string, ro bool) docker.Mount {
	if v, ok := strings.CutPrefix(spec, "volume:"); ok {
		return docker.Mount{Type: "volume", Source: v, Target: target, ReadOnly: ro}
	}
	return docker.Mount{Type: "bind", Source: filepath.ToSlash(spec), Target: target, ReadOnly: ro}
}

// runOneOff runs a labelled one-off container to completion, streaming its (redacted) output into the job log.
// On cancellation it kills the container and returns only after the container is confirmed removed.
// capture, if non-nil, receives stdout lines (bounded).
func (s *Service) runOneOff(ctx context.Context, jc runner, step string, spec docker.CreateSpec, capture *[]string) (int, error) {
	return s.runOneOffStdin(ctx, jc, step, spec, capture, nil)
}

// runOneOffStdin is runOneOff with bytes delivered on the container's stdin (attached before start, then closed):
// the only way the agent hands secrets to a job container — never as environment, argument or file on disk.
func (s *Service) runOneOffStdin(ctx context.Context, jc runner, step string, spec docker.CreateSpec, capture *[]string, stdin []byte) (int, error) {
	return s.runContainer(ctx, jc, step, spec, capture, stdin, nil)
}

// runOneOffLines is runOneOffStdin with every output line handed to onLine (stream "stdout" or "stderr", line
// unredacted) instead of the job log: the caller logs (O9: the migration tool's "@@phase" markers become steps).
func (s *Service) runOneOffLines(ctx context.Context, jc runner, step string, spec docker.CreateSpec, stdin []byte, onLine func(stream, line string)) (int, error) {
	return s.runContainer(ctx, jc, step, spec, nil, stdin, onLine)
}

func (s *Service) runContainer(ctx context.Context, jc runner, step string, spec docker.CreateSpec, capture *[]string, stdin []byte, onLine func(stream, line string)) (int, error) {
	spec.OpenStdin = stdin != nil
	if spec.Labels == nil {
		spec.Labels = map[string]string{}
	}
	spec.Labels[LabelManaged] = "true"
	spec.Labels[LabelJob] = jc.ID()
	name := "rdlultra-job-" + jc.ID() + "-" + step
	bg := context.WithoutCancel(ctx)
	_ = s.D.Remove(bg, name) // leftover of an earlier attempt with the same name
	id, err := s.D.Create(bg, name, spec)
	if err != nil {
		return -1, fmt.Errorf("create %s: %w", name, err)
	}
	defer func() { _ = s.D.Remove(bg, id) }()
	var in io.WriteCloser
	if stdin != nil {
		if in, err = s.D.AttachStdin(bg, name); err != nil {
			return -1, fmt.Errorf("attach %s: %w", name, err)
		}
	}
	if err := s.D.Start(bg, id); err != nil {
		if in != nil {
			_ = in.Close()
		}
		return -1, fmt.Errorf("start %s: %w", name, err)
	}
	if in != nil {
		_, werr := in.Write(stdin)
		_ = in.Close()
		if werr != nil {
			jc.Logf("warn", "writing to the stdin of %s failed: %v", name, werr)
		}
	}
	logsDone := make(chan struct{})
	go func() {
		defer close(logsDone)
		_ = s.D.Logs(bg, id, docker.LogOptions{Follow: true}, func(l docker.LogLine) error {
			if onLine != nil {
				onLine(l.Stream, l.Line)
				return nil
			}
			if capture != nil && l.Stream == "stdout" {
				if len(*capture) < 200000 {
					*capture = append(*capture, l.Line)
				}
				return nil
			}
			jc.Logf(map[bool]string{true: "warn", false: "info"}[l.Stream == "stderr"], "%s", l.Line)
			return nil
		})
	}()
	type res struct {
		code int
		err  error
	}
	waitCh := make(chan res, 1)
	go func() {
		c, err := s.D.Wait(bg, id)
		waitCh <- res{c, err}
	}()
	beat := time.NewTicker(30 * time.Second)
	defer beat.Stop()
	for {
		select {
		case r := <-waitCh:
			<-logsDone
			return r.code, r.err
		case <-beat.C:
			jc.Beat() // the container is alive: progress for the lock heartbeat
		case <-ctx.Done():
			jc.Logf("warn", "cancelling: stopping container %s", name)
			_ = s.D.Kill(bg, id)
			<-waitCh
			<-logsDone
			// CANCELLED is reported only once the container is confirmed gone; until then we keep trying
			// (and stop beating, so a truly stuck job ends up with a stale, breakable lock).
			for attempt := 0; ; attempt++ {
				_ = s.D.Kill(bg, id)
				if err := s.D.Remove(bg, id); err == nil {
					if _, err := s.D.Inspect(bg, id); docker.IsNotFound(err) {
						return -1, jobs.ErrCancelled
					}
				}
				if attempt == 0 || attempt%60 == 0 {
					jc.Logf("error", "container %s not confirmed stopped yet; retrying", name)
				}
				time.Sleep(s.PollEvery)
			}
		}
	}
}

func decodeParams(raw json.RawMessage, v any) error {
	dec := json.NewDecoder(strings.NewReader(string(raw)))
	dec.DisallowUnknownFields()
	return dec.Decode(v)
}
