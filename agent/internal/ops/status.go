package ops

import (
	"context"
	"crypto/x509"
	"encoding/pem"
	"math"
	"os"
	"path/filepath"
	"sort"
	"strings"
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
	st.Release = map[string]string{"version": s.Cfg.Version, "channel": s.Cfg.Channel}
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

// certState reads the newest certificate Caddy stored for the configured domain (caddy data volume, read-only).
func (s *Service) certState() *CertState {
	if s.Cfg.Domain == "" {
		return nil
	}
	var best *CertState
	root := filepath.Join(s.Cfg.CaddyDataDir(), "caddy", "certificates")
	issuers, _ := os.ReadDir(root)
	for _, iss := range issuers {
		p := filepath.Join(root, iss.Name(), s.Cfg.Domain, s.Cfg.Domain+".crt")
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
			best = &CertState{Domain: s.Cfg.Domain, NotAfter: c.NotAfter.UTC(), DaysLeft: int(time.Until(c.NotAfter).Hours() / 24)}
		}
	}
	return best
}

// HeartbeatPayload is exactly what O8 will send (K28). Changing it requires updating the schema test.
type HeartbeatPayload struct {
	Schema         string            `json:"schema"`
	InstallationID string            `json:"installationId"`
	Version        string            `json:"version"`
	Channel        string            `json:"channel"`
	SentAt         time.Time         `json:"sentAt"`
	Components     map[string]string `json:"components"`
	Certificate    struct {
		DaysLeft *int `json:"daysLeft"`
	} `json:"certificate"`
	Backup struct {
		LastSuccessAgeHours *int `json:"lastSuccessAgeHours"`
	} `json:"backup"`
	Disk struct {
		UsedPercent *int `json:"usedPercent"`
	} `json:"disk"`
}

// HeartbeatPreview builds the payload without sending it.
func (s *Service) HeartbeatPreview(ctx context.Context) map[string]any {
	p := HeartbeatPayload{Schema: "rdlultra.heartbeat/v1", Version: s.Cfg.Version, Channel: s.Cfg.Channel,
		SentAt: s.Now().UTC().Truncate(time.Second), Components: map[string]string{}}
	if b, err := os.ReadFile(filepath.Join(s.Cfg.ConfigDir(), "installation-id")); err == nil {
		p.InstallationID = strings.TrimSpace(string(b))
	}
	if svcs, err := s.Services(ctx, false); err == nil {
		for _, sv := range svcs {
			if !allowedComponent[sv.Name] {
				continue // only the fixed component set; nothing institution-specific
			}
			v := sv.State
			if sv.State == "running" && sv.Health != "none" {
				v = sv.Health
			}
			p.Components[sv.Name] = v
		}
	}
	p.Components["agent"] = "healthy"
	if c := s.certState(); c != nil {
		d := c.DaysLeft
		p.Certificate.DaysLeft = &d
	}
	if bs := s.backupSummary(); bs != nil && bs.LatestAgeSeconds != nil && bs.LatestStatus == "valid" {
		h := int(*bs.LatestAgeSeconds / 3600)
		p.Backup.LastSuccessAgeHours = &h
	}
	if du, err := diskUsage(s.Cfg.Home); err == nil {
		u := int(math.Round(du.UsedPercent))
		p.Disk.UsedPercent = &u
	}
	_, disabledErr := os.Stat(filepath.Join(s.Cfg.ConfigDir(), "heartbeat.disabled"))
	return map[string]any{"enabled": disabledErr != nil, "endpoint": s.Cfg.HeartbeatURL, "payload": p}
}

var allowedComponent = map[string]bool{"api": true, "web": true, "postgres": true, "valkey": true, "s3": true, "caddy": true}
