package ops

import (
	"context"
	"crypto/x509"
	"encoding/pem"
	"math"
	"os"
	"path/filepath"
	"sort"
	"sync"
	"time"

	"rdlultra.net/agent/internal/jobs"
	"rdlultra.net/agent/internal/version"
)

// ServiceInfo is one row of services.list.
type ServiceInfo struct {
	Name         string     `json:"name"`
	Container    string     `json:"container"`
	Image        string     `json:"image"`
	State        string     `json:"state"`
	Health       string     `json:"health"`
	RestartCount int        `json:"restartCount"`
	StartedAt    *time.Time `json:"startedAt"`
	Restartable  bool       `json:"restartable"`
	Stats        any        `json:"stats,omitempty"`
}

// Services lists the project's containers.
func (s *Service) Services(ctx context.Context, withStats bool) ([]ServiceInfo, error) {
	cs, err := s.D.ListContainers(ctx, true, LabelProject+"="+s.Cfg.Project)
	if err != nil {
		return nil, err
	}
	out := make([]ServiceInfo, len(cs))
	var wg sync.WaitGroup
	for i, c := range cs {
		wg.Add(1)
		go func(i int, id string, labels map[string]string) {
			defer wg.Done()
			name := labels[LabelService]
			si := ServiceInfo{Name: name, Container: short(id), Restartable: Restartable[name], State: cs[i].State, Image: cs[i].Image, Health: "none"}
			if in, err := s.D.Inspect(ctx, id); err == nil {
				si.State, si.Health, si.RestartCount, si.Image = in.State.Status, in.Health(), in.RestartCount, in.Config.Image
				if t, err := time.Parse(time.RFC3339Nano, in.State.StartedAt); err == nil && t.Year() > 1 {
					t = t.UTC().Truncate(time.Second)
					si.StartedAt = &t
				}
			}
			if withStats && si.State == "running" {
				if st, err := s.D.Stats(ctx, id); err == nil {
					st.CPUPercent = math.Round(st.CPUPercent*10) / 10
					si.Stats = st
				}
			}
			out[i] = si
		}(i, c.ID, c.Labels)
	}
	wg.Wait()
	sort.Slice(out, func(a, b int) bool { return out[a].Name < out[b].Name })
	return out, nil
}

func short(id string) string {
	if len(id) > 12 {
		return id[:12]
	}
	return id
}

// Problem is a partial failure inside a composite answer.
type Problem struct {
	Section string `json:"section"`
	Code    string `json:"code"`
	Detail  string `json:"detail"`
}

// MaintenanceState describes maintenance mode.
type MaintenanceState struct {
	Enabled bool       `json:"enabled"`
	Since   *time.Time `json:"since"`
	Message string     `json:"message"`
	By      string     `json:"by,omitempty"`
}

// CertState is the main certificate's expiry.
type CertState struct {
	Domain   string    `json:"domain"`
	NotAfter time.Time `json:"notAfter"`
	DaysLeft int       `json:"daysLeft"`
}

// Status is the overview payload.
type Status struct {
	Agent struct {
		Version       string    `json:"version"`
		StartedAt     time.Time `json:"startedAt"`
		UptimeSeconds int64     `json:"uptimeSeconds"`
	} `json:"agent"`
	Host        any               `json:"host"`
	Disk        *DiskUsage        `json:"disk"`
	Services    []ServiceInfo     `json:"services"`
	Maintenance MaintenanceState  `json:"maintenance"`
	Backup      *BackupSummary    `json:"backup"`
	Cert        *CertState        `json:"cert"`
	Lock        *jobs.LockView    `json:"lock"`
	Jobs        map[string]any    `json:"jobs"`
	Problems    []Problem         `json:"problems"`
	Release     map[string]string `json:"release"`
}

// BackupSummary for the overview.
type BackupSummary struct {
	Latest           string `json:"latest"`
	LatestAgeSeconds *int64 `json:"latestAgeSeconds"`
	LatestStatus     string `json:"latestStatus"`
	LastFailed       bool   `json:"lastFailed"`
	WALAgeSeconds    *int64 `json:"walAgeSeconds"`
	RPOOk            bool   `json:"rpoOk"`
}

// Status collects the overview; partial failures are reported in Problems.
func (s *Service) Status(ctx context.Context) *Status {
	st := &Status{Problems: []Problem{}}
	now := s.Now()
	st.Agent.Version = version.Version
	st.Agent.StartedAt = s.StartedAt.UTC().Truncate(time.Second)
	st.Agent.UptimeSeconds = int64(now.Sub(s.StartedAt).Seconds())
	st.Release = map[string]string{"version": s.Version(), "channel": s.Channel()}
	if info, err := s.D.Info(ctx); err == nil {
		st.Host = map[string]any{"os": info.OperatingSystem, "kernel": info.KernelVersion, "dockerVersion": info.ServerVersion, "cpus": info.NCPU, "memTotalBytes": info.MemTotal}
	} else {
		st.Problems = append(st.Problems, Problem{"host", "docker_unavailable", err.Error()})
	}
	if du, err := diskUsage(s.Cfg.Home); err == nil {
		st.Disk = du
	} else {
		st.Problems = append(st.Problems, Problem{"disk", "unavailable", err.Error()})
	}
	if svcs, err := s.Services(ctx, false); err == nil {
		st.Services = svcs
	} else {
		st.Services = []ServiceInfo{}
		st.Problems = append(st.Problems, Problem{"services", "docker_unavailable", err.Error()})
	}
	st.Maintenance = s.Maintenance()
	st.Backup = s.backupSummary()
	st.Cert = s.certState()
	if s.Engine != nil {
		st.Lock = s.Engine.Lock.Current()
		failed := 0
		for _, j := range s.Engine.Store.List(jobs.Filter{State: jobs.Failed, Limit: 200}) {
			if j.FinishedAt != nil && now.Sub(*j.FinishedAt) < 24*time.Hour {
				failed++
			}
		}
		st.Jobs = map[string]any{"running": s.Engine.RunningIDs(), "failedLast24h": failed}
	}
	return st
}

// Domain is the installed site domain (ultra.env, kept current by config.apply; else ULTRA_DOMAIN).
func (s *Service) Domain() string {
	if v, ok := readEnv(s.EnvFile())["DOMAIN"]; ok {
		return v // empty = no domain (https://<server-ip>)
	}
	return s.Cfg.Domain
}

// RetentionDays is the local backup retention (ultra.env BACKUP_RETENTION_DAYS; else ULTRA_BACKUP_RETENTION_DAYS).
func (s *Service) RetentionDays() string {
	return s.envValue("BACKUP_RETENTION_DAYS", s.Cfg.RetentionDays)
}

// certState reads the newest certificate Caddy stored for the configured domain (caddy data volume, read-only).
func (s *Service) certState() *CertState {
	domain := s.Domain()
	if domain == "" {
		return nil
	}
	var best *CertState
	root := filepath.Join(s.Cfg.CaddyDataDir(), "caddy", "certificates")
	issuers, _ := os.ReadDir(root)
	for _, iss := range issuers {
		p := filepath.Join(root, iss.Name(), domain, domain+".crt")
		b, err := os.ReadFile(p)
		if err != nil {
			continue
		}
		blk, _ := pem.Decode(b)
		if blk == nil {
			continue
		}
		c, err := x509.ParseCertificate(blk.Bytes)
		if err != nil {
			continue
		}
		if best == nil || c.NotAfter.After(best.NotAfter) {
			best = &CertState{Domain: domain, NotAfter: c.NotAfter.UTC(), DaysLeft: int(time.Until(c.NotAfter).Hours() / 24)}
		}
	}
	return best
}
