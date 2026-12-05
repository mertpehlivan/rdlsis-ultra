package fleet

import (
	"encoding/json"
	"strconv"
	"strings"
	"time"

	"rdlultra.net/agent/internal/heartbeat"
)

// Problem filters of the installation list (thresholds as in kurulum-yonetimi §9 / §5: certificate renewal before
// 14 days, a nightly backup plus slack, the quarterly drill, disk headroom).
const (
	ProblemCert      = "cert"      // certDaysLeft < 14
	ProblemBackup    = "backup"    // no valid backup or older than 26 h
	ProblemDrill     = "drill"     // no passed drill or older than 91 days
	ProblemDisk      = "disk"      // more than 85 % used
	ProblemStale     = "stale"     // no heartbeat for StaleAfter (default 48 h)
	ProblemBehind    = "behind"    // older than the latest release
	ProblemUnhealthy = "unhealthy" // a component that is not healthy/running
)

// Problems lists every filter in display order.
var Problems = []string{ProblemCert, ProblemBackup, ProblemDrill, ProblemDisk, ProblemStale, ProblemBehind, ProblemUnhealthy}

// Thresholds.
const (
	CertMinDays    = 14
	BackupMaxHours = 26
	DrillMaxDays   = 91
	DiskMaxPercent = 85
)

// Row is one installation as the list shows it.
type Row struct {
	Installation
	Label      string
	P          *heartbeat.Payload
	NotHealthy int
	Problems   []string
}

// HasProblem reports whether the row has problem k ("any" = at least one).
func (r Row) HasProblem(k string) bool {
	if k == "any" {
		return len(r.Problems) > 0
	}
	for _, p := range r.Problems {
		if p == k {
			return true
		}
	}
	return false
}

// decodeStored parses a stored (already validated) payload.
func decodeStored(body string) *heartbeat.Payload {
	if body == "" {
		return nil
	}
	var p heartbeat.Payload
	if json.Unmarshal([]byte(body), &p) != nil {
		return nil
	}
	return &p
}

func components(p *heartbeat.Payload) map[string]string {
	c := p.Components
	return map[string]string{"api": c.API, "web": c.Web, "postgres": c.Postgres, "valkey": c.Valkey, "s3": c.S3, "caddy": c.Caddy, "agent": c.Agent}
}

func okComponent(v string) bool { return v == heartbeat.Healthy || v == heartbeat.Running }

// buildRow computes the problems of an installation.
func buildRow(in Installation, label string, now time.Time, staleAfter time.Duration, latest string) Row {
	r := Row{Installation: in, Label: label, P: decodeStored(in.Latest), Problems: []string{}}
	add := func(k string) { r.Problems = append(r.Problems, k) }
	p := r.P
	if p == nil {
		add(ProblemStale)
		return r
	}
	if p.TLS.CertDaysLeft != nil && *p.TLS.CertDaysLeft < CertMinDays {
		add(ProblemCert)
	}
	if p.Backup.LastSuccessAgeHours == nil || *p.Backup.LastSuccessAgeHours > BackupMaxHours {
		add(ProblemBackup)
	}
	if p.Backup.LastDrillAgeDays == nil || *p.Backup.LastDrillAgeDays > DrillMaxDays {
		add(ProblemDrill)
	}
	if p.Disk.UsedPercent != nil && *p.Disk.UsedPercent > DiskMaxPercent {
		add(ProblemDisk)
	}
	if now.Sub(in.LastSeen) > staleAfter {
		add(ProblemStale)
	}
	if latest != "" && semverValid(p.Release.Version) && compareSemver(p.Release.Version, latest) < 0 {
		add(ProblemBehind)
	}
	for _, v := range components(p) {
		if !okComponent(v) {
			r.NotHealthy++
		}
	}
	if r.NotHealthy > 0 {
		add(ProblemUnhealthy)
	}
	return r
}

type semver struct {
	maj, min, pat int
	pre           string // "" = release
	preN          int
}

func parseSemver(v string) (semver, bool) {
	var s semver
	core, pre, hasPre := strings.Cut(v, "-")
	parts := strings.Split(core, ".")
	if len(parts) != 3 {
		return s, false
	}
	nums := [3]int{}
	for i, p := range parts {
		n, err := strconv.Atoi(p)
		if err != nil || n < 0 {
			return s, false
		}
		nums[i] = n
	}
	s.maj, s.min, s.pat = nums[0], nums[1], nums[2]
	if hasPre {
		label, num, ok := strings.Cut(pre, ".")
		n, err := strconv.Atoi(num)
		if !ok || err != nil {
			return s, false
		}
		s.pre, s.preN = label, n
	}
	return s, true
}

func semverValid(v string) bool { _, ok := parseSemver(v); return ok }

var preRank = map[string]int{"alpha": 1, "beta": 2, "rc": 3, "": 4}

// compareSemver orders X.Y.Z(-alpha|beta|rc.N); a pre-release sorts before its release.
func compareSemver(a, b string) int {
	x, _ := parseSemver(a)
	y, _ := parseSemver(b)
	for _, d := range [][2]int{{x.maj, y.maj}, {x.min, y.min}, {x.pat, y.pat}, {preRank[x.pre], preRank[y.pre]}, {x.preN, y.preN}} {
		if d[0] != d[1] {
			if d[0] < d[1] {
				return -1
			}
			return 1
		}
	}
	return 0
}

// latestVersion is the configured latest release, else the highest version reported by any installation.
func latestVersion(configured string, ins []Installation) string {
	if semverValid(configured) {
		return configured
	}
	best := ""
	for _, in := range ins {
		if p := decodeStored(in.Latest); p != nil && semverValid(p.Release.Version) {
			if best == "" || compareSemver(p.Release.Version, best) > 0 {
				best = p.Release.Version
			}
		}
	}
	return best
}
