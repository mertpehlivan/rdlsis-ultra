package ops

import (
	"context"
	"crypto/ed25519"
	"crypto/rand"
	"crypto/x509"
	"encoding/hex"
	"encoding/json"
	"encoding/pem"
	"errors"
	"fmt"
	"log/slog"
	"math"
	"math/big"
	"net/url"
	"os"
	"path/filepath"
	"regexp"
	"strconv"
	"strings"
	"sync"
	"time"

	"rdlultra.net/agent/internal/docker"
	"rdlultra.net/agent/internal/fsutil"
	"rdlultra.net/agent/internal/heartbeat"
	"rdlultra.net/agent/internal/jobs"
	"rdlultra.net/agent/internal/release"
	"rdlultra.net/agent/internal/version"
)

// O8 fleet heartbeat (K28, agent-protocol §5.11): once a day the agent sends the rdlultra.heartbeat/v1 payload to
// the fleet board — built only from the typed structs of package heartbeat, validated against the shared schema
// before it leaves (an invalid payload is refused, never sent), signed with the installation's ed25519 key. The
// agent has no route to the internet itself: a one-off container of the backup image on the egress network posts
// it with curl, through the outbound proxy of the settings. Failures are silent (log line + panel state) with
// backoff; nothing else in the system depends on a send.

// Heartbeat states (the panel explains each).
const (
	HBEnabled          = "enabled"
	HBDisabled         = "disabled"          // fleet.heartbeat false in the installed settings
	HBAwaitingSettings = "awaiting_settings" // settings without a recorded decision (pre-O8 document)
	HBHostDisabled     = "host_disabled"     // config/heartbeat.disabled on the host (root override)
	hbStateFile        = "state.json"
	hbKeyFile          = "fleet_ed25519.key"
	hbOffsiteWindow    = 35 * 24 * time.Hour
	hbMaxResponseBytes = 64 << 10
)

// Send results.
const (
	HBAccepted = "accepted" // board answered 2xx
	HBRejected = "rejected" // board answered 4xx with a code
	HBFailed   = "failed"   // transport failure or unexpected answer
	HBRefused  = "refused"  // the agent refused to send (payload invalid, endpoint invalid, not configured)
)

// HeartbeatSend is one attempt as recorded for the panel.
type HeartbeatSend struct {
	At          time.Time `json:"at"`
	Result      string    `json:"result"`
	HTTPStatus  *int      `json:"httpStatus"`
	ErrorCode   string    `json:"errorCode"`
	PayloadText string    `json:"payloadText"`
	Sha256      string    `json:"sha256"`
}

// heartbeatState is agent/state/heartbeat/state.json.
type heartbeatState struct {
	Last          *HeartbeatSend `json:"last"`
	LastSuccessAt *time.Time     `json:"lastSuccessAt"`
	LastSentAt    string         `json:"lastSentAt"` // sentAt of the last accepted payload (the board wants it strictly increasing)
	Failures      int            `json:"failures"`
	NextAttemptAt *time.Time     `json:"nextAttemptAt"`
}

// hbTransport posts body with headers; status 0 + error = no HTTP answer.
type hbTransport func(ctx context.Context, endpoint string, headers map[string]string, body []byte) (int, []byte, error)

var (
	hbMu     sync.Mutex // the state file
	hbSendMu sync.Mutex // one attempt at a time
)

func (s *Service) heartbeatDir() string { return filepath.Join(s.Cfg.StateDir(), "heartbeat") }

func (s *Service) loadHeartbeatState() heartbeatState {
	var st heartbeatState
	if b, err := os.ReadFile(filepath.Join(s.heartbeatDir(), hbStateFile)); err == nil {
		_ = json.Unmarshal(b, &st)
	}
	return st
}

func (s *Service) saveHeartbeatState(st heartbeatState) {
	if err := fsutil.MkdirPrivate(s.heartbeatDir(), 0o700); err != nil {
		slog.Warn("heartbeat: state directory", "err", err)
		return
	}
	b, _ := json.MarshalIndent(st, "", "  ")
	if err := fsutil.WriteFileAtomic(filepath.Join(s.heartbeatDir(), hbStateFile), b, 0o600); err != nil {
		slog.Warn("heartbeat: state file", "err", err)
	}
}

// HeartbeatEnabled answers whether a heartbeat may be sent now and the state behind it.
func (s *Service) HeartbeatEnabled() (bool, string) {
	if _, err := os.Stat(filepath.Join(s.Cfg.ConfigDir(), "heartbeat.disabled")); err == nil {
		return false, HBHostDisabled
	}
	in, err := readInstalled(s.Cfg.ConfigDir())
	if err != nil || in.Settings.Fleet == nil {
		return false, HBAwaitingSettings
	}
	if !in.Settings.Fleet.Heartbeat {
		return false, HBDisabled
	}
	return true, HBEnabled
}

// heartbeatEndpoint returns the endpoint, or an error when it is not an acceptable URL.
func (s *Service) heartbeatEndpoint() (string, error) {
	e := strings.TrimSpace(s.Cfg.HeartbeatURL)
	u, err := url.Parse(e)
	if err != nil || u.Host == "" || u.User != nil || u.RawQuery != "" || u.Fragment != "" || len(e) > 500 ||
		strings.ContainsAny(e, " \t\r\n\"'`\\") {
		return e, errors.New("endpoint is not a valid URL")
	}
	if u.Scheme != "https" && !(u.Scheme == "http" && s.Cfg.HeartbeatAllowHTTP) {
		return e, errors.New("endpoint must be https:// (http only with ULTRA_HEARTBEAT_ALLOW_HTTP=true)")
	}
	return e, nil
}

// InstallationID reads config/installation-id (a random UUID v4 written by install.sh); a missing or malformed id
// is replaced by a new random one (never derived from the domain, an address or a key).
func (s *Service) InstallationID() string {
	p := filepath.Join(s.Cfg.ConfigDir(), "installation-id")
	if b, err := os.ReadFile(p); err == nil {
		if id := strings.ToLower(strings.TrimSpace(string(b))); hbInstallationRe(id) {
			return id
		}
	}
	id := newUUIDv4()
	if err := fsutil.WriteFileAtomic(p, []byte(id+"\n"), 0o644); err != nil {
		slog.Warn("heartbeat: could not store a new installation id", "err", err)
	}
	return id
}

var installationIDRe = regexp.MustCompile(`^[0-9a-f]{8}-[0-9a-f]{4}-4[0-9a-f]{3}-[89ab][0-9a-f]{3}-[0-9a-f]{12}$`)

func hbInstallationRe(id string) bool { return installationIDRe.MatchString(id) }

func newUUIDv4() string {
	b := make([]byte, 16)
	_, _ = rand.Read(b)
	b[6] = b[6]&0x0f | 0x40
	b[8] = b[8]&0x3f | 0x80
	h := hex.EncodeToString(b)
	return h[0:8] + "-" + h[8:12] + "-" + h[12:16] + "-" + h[16:20] + "-" + h[20:32]
}

func clampInt(v, lo, hi int) int {
	return int(math.Max(float64(lo), math.Min(float64(hi), float64(v))))
}

func intp(v int) *int { return &v }

// componentHealth maps a service row to the closed enum.
func componentHealth(sv *ServiceInfo) string {
	if sv == nil {
		return heartbeat.Absent
	}
	switch sv.State {
	case "running":
		switch sv.Health {
		case "healthy":
			return heartbeat.Healthy
		case "unhealthy":
			return heartbeat.Unhealthy
		case "starting":
			return heartbeat.Starting
		}
		return heartbeat.Running
	case "restarting":
		return heartbeat.Restarting
	}
	return heartbeat.Stopped
}

// BuildHeartbeat assembles the payload from typed facts only. Every value is an enumeration, a bounded number, a
// boolean or one of the fixed formats; nothing institution- or person-specific is read into it.
func (s *Service) BuildHeartbeat(ctx context.Context) *heartbeat.Payload {
	now := s.Now()
	p := &heartbeat.Payload{Schema: heartbeat.SchemaID, InstallationID: s.InstallationID(), SentAt: heartbeat.FormatTime(now)}
	ch := s.Channel()
	if ch != "lts" {
		ch = "stable"
	}
	p.Release = heartbeat.Release{Version: heartbeat.SafeVersion(s.Version()), AgentVersion: heartbeat.SafeVersion(version.Version),
		Channel: ch, UpdatePending: s.updatePending()}
	byName := map[string]*ServiceInfo{}
	if svcs, err := s.Services(ctx, false); err == nil {
		for i := range svcs {
			byName[svcs[i].Name] = &svcs[i]
		}
	}
	p.Components = heartbeat.Components{API: componentHealth(byName["api"]), Web: componentHealth(byName["web"]),
		Postgres: componentHealth(byName["postgres"]), Valkey: componentHealth(byName["valkey"]), S3: componentHealth(byName["s3"]),
		Caddy: componentHealth(byName["caddy"]), Agent: heartbeat.Healthy}
	p.TLS.Mode = "unknown"
	settingsVersion := 0
	if in, err := installedSettings(s.Cfg.ConfigDir()); err == nil {
		settingsVersion = in.Version
		switch m := in.Settings.TLS.Mode; m {
		case TLSModeACME, TLSModeInternal, TLSModeExternal, TLSModeCustom:
			p.TLS.Mode = m
		}
	}
	if d := s.heartbeatCertDays(p.TLS.Mode, now); d != nil {
		p.TLS.CertDaysLeft = intp(clampInt(*d, -3650, 3650))
	}
	if bs := s.backupSummary(); bs != nil && bs.LatestAgeSeconds != nil && bs.LatestStatus == "valid" {
		p.Backup.LastSuccessAgeHours = intp(clampInt(int(*bs.LatestAgeSeconds/3600), 0, 87600))
	}
	if d := s.LastDrill(); d != nil {
		p.Backup.LastDrillAgeDays = intp(clampInt(int(now.Sub(d.At).Hours()/24), 0, 3650))
	}
	p.Backup.OffsiteConfigured = s.offsiteRecent(now)
	if du, err := diskUsage(s.Cfg.Home); err == nil {
		p.Disk.UsedPercent = intp(clampInt(int(math.Round(du.UsedPercent)), 0, 100))
	}
	p.Settings.Version = clampInt(settingsVersion, 0, 1000000)
	if h := s.LatestHardening(); h != nil {
		p.Hardening = &heartbeat.Hardening{Pass: clampInt(h.Counts[HPass], 0, 1000), Warn: clampInt(h.Counts[HWarn], 0, 1000),
			Fail: clampInt(h.Counts[HFail], 0, 1000)}
	}
	p.Import.SessionOpen = s.importSessionOpen()
	return p
}

// heartbeatCertDays: days left on the served certificate in the modes where that is measured here (ACME: Caddy's
// stored certificate; custom: the installed chain); nil otherwise (internal = short-lived local CA, external =
// terminates elsewhere).
func (s *Service) heartbeatCertDays(mode string, now time.Time) *int {
	switch mode {
	case TLSModeACME:
		if c := s.certState(); c != nil {
			return intp(daysLeft(c.NotAfter, now))
		}
	case TLSModeCustom:
		if c, err := readCertFile(filepath.Join(s.Cfg.ConfigDir(), filepath.FromSlash(outCustomCert))); err == nil {
			return intp(daysLeft(c.NotAfter, now))
		}
	}
	return nil
}

// offsiteRecent: an offsite copy or write-read test succeeded within 35 days (the agent never stores the target).
func (s *Service) offsiteRecent(now time.Time) bool {
	if s.Engine == nil {
		return false
	}
	for _, j := range s.Engine.Store.List(jobs.Filter{Type: "backup.offsite", State: jobs.Succeeded, Limit: 50}) {
		if j.FinishedAt != nil && now.Sub(*j.FinishedAt) < hbOffsiteWindow {
			return true
		}
	}
	return false
}

// importSessionOpen: an rdl-sis import session directory exists (O9); never its content.
func (s *Service) importSessionOpen() bool {
	ents, err := os.ReadDir(s.Cfg.ImportDir())
	if err != nil {
		return false
	}
	for _, e := range ents {
		if e.IsDir() && ValidSession(e.Name()) {
			return true
		}
	}
	return false
}

// updatePending: a verified cached release of the installed channel is newer than the installed version.
func (s *Service) updatePending() bool {
	cur := s.Version()
	if !release.IsSemver(cur) {
		return false
	}
	key, err := s.releaseKey()
	if err != nil {
		return false
	}
	for _, c := range s.cachedManifests(key) {
		if c.m.Channel == s.Channel() && release.Compare(c.m.Version, cur) > 0 {
			return true
		}
	}
	return false
}

// readCertFile parses the first certificate of a PEM file (the leaf of the installed custom chain).
func readCertFile(p string) (*x509.Certificate, error) {
	b, err := os.ReadFile(p)
	if err != nil {
		return nil, err
	}
	blk, _ := pem.Decode(b)
	if blk == nil {
		return nil, errors.New("not PEM")
	}
	return x509.ParseCertificate(blk.Bytes)
}

// HeartbeatPreview answers heartbeat.preview: the exact bytes that would be sent now, their validation, whether
// sending is on, the endpoint and the last attempt.
func (s *Service) HeartbeatPreview(ctx context.Context) map[string]any {
	enabled, state := s.HeartbeatEnabled()
	endpoint, _ := s.heartbeatEndpoint()
	p := s.BuildHeartbeat(ctx)
	raw, _ := heartbeat.Encode(p)
	_, violations := heartbeat.Validate(raw)
	if violations == nil {
		violations = []string{}
	}
	hbMu.Lock()
	st := s.loadHeartbeatState()
	hbMu.Unlock()
	return map[string]any{
		"schema": heartbeat.SchemaID, "enabled": enabled, "state": state, "endpoint": endpoint,
		"intervalSeconds": int64(s.heartbeatInterval().Seconds()), "nextAttemptAt": st.NextAttemptAt,
		"payload": p, "payloadText": string(raw), "sha256": sha256Hex(raw),
		"schemaValid": len(violations) == 0, "violations": violations,
		"last": st.Last, "lastSuccessAt": st.LastSuccessAt,
	}
}

func (s *Service) heartbeatInterval() time.Duration {
	if s.Cfg.HeartbeatInterval >= time.Minute {
		return s.Cfg.HeartbeatInterval
	}
	return 24 * time.Hour
}

// randDuration returns a uniformly random duration in [0, max).
func randDuration(max time.Duration) time.Duration {
	if max <= 0 {
		return 0
	}
	n, err := rand.Int(rand.Reader, big.NewInt(int64(max)))
	if err != nil {
		return max / 2
	}
	return time.Duration(n.Int64())
}

// nextAfterSuccess: one interval plus up to 1/24 of it as jitter (≤ 1 h for the daily send), so installations
// spread over the day and never synchronise.
func (s *Service) nextAfterSuccess(now time.Time) time.Time {
	i := s.heartbeatInterval()
	return now.Add(i + randDuration(i/24))
}

// nextAfterFailure: 15 min, 30 min, 1 h, … capped at one interval.
func (s *Service) nextAfterFailure(now time.Time, failures int) time.Time {
	i := s.heartbeatInterval()
	d := 15 * time.Minute
	for n := 1; n < failures && d < i; n++ {
		d *= 2
	}
	if d > i {
		d = i
	}
	return now.Add(d + randDuration(d/10))
}

// firstDelay: after a start (or after the heartbeat was switched on) the first attempt waits a random part of a
// quarter interval, at most 10 minutes.
func (s *Service) firstDelay() time.Duration {
	d := s.heartbeatInterval() / 4
	if d > 10*time.Minute {
		d = 10 * time.Minute
	}
	return d/10 + randDuration(d-d/10)
}

// maxScheduleAhead bounds every schedule the current interval can produce (success: interval + 1/24 jitter;
// failure: at most interval + 1/10; first attempt: ≤ 10 min) plus a minute of slack.
func (s *Service) maxScheduleAhead() time.Duration {
	i := s.heartbeatInterval()
	d := i + i/10
	if d < 10*time.Minute {
		d = 10 * time.Minute
	}
	return d + time.Minute
}

// RunHeartbeat is the sending loop (agent serve). It never returns an error and never affects anything else.
func (s *Service) RunHeartbeat(ctx context.Context) {
	tick := s.HeartbeatTick
	if tick <= 0 {
		tick = 30 * time.Second
		if i := s.heartbeatInterval(); i/4 < tick {
			tick = i / 4
		}
	}
	t := time.NewTicker(tick)
	defer t.Stop()
	for {
		s.heartbeatTick(ctx)
		select {
		case <-ctx.Done():
			return
		case <-t.C:
		}
	}
}

func (s *Service) heartbeatTick(ctx context.Context) {
	defer func() {
		if r := recover(); r != nil {
			slog.Error("heartbeat: recovered from a panic (no heartbeat sent)", "panic", fmt.Sprint(r))
		}
	}()
	enabled, _ := s.HeartbeatEnabled()
	now := s.Now()
	hbMu.Lock()
	st := s.loadHeartbeatState()
	if !enabled {
		if st.NextAttemptAt != nil {
			st.NextAttemptAt = nil // switched off: nothing is scheduled, nothing is sent
			s.saveHeartbeatState(st)
		}
		hbMu.Unlock()
		return
	}
	if st.NextAttemptAt == nil || st.NextAttemptAt.After(now.Add(s.maxScheduleAhead())) {
		// first tick while enabled (start, switched on), or a schedule further ahead than any this interval can
		// produce (interval shortened, clock moved back): keep the rhythm of the last success, else start soon
		next := now.Add(s.firstDelay())
		if st.LastSuccessAt != nil && st.LastSuccessAt.Add(s.heartbeatInterval()).After(next) {
			next = s.nextAfterSuccess(*st.LastSuccessAt)
		}
		st.NextAttemptAt = &next
		s.saveHeartbeatState(st)
	}
	due := !now.Before(*st.NextAttemptAt)
	hbMu.Unlock()
	if due {
		s.SendHeartbeat(ctx)
	}
}

// SendHeartbeat makes one attempt now (when enabled) and records it.
func (s *Service) SendHeartbeat(ctx context.Context) *HeartbeatSend {
	if enabled, state := s.HeartbeatEnabled(); !enabled {
		slog.Info("heartbeat: not sent", "state", state)
		return nil
	}
	// one attempt at a time; the state lock is held only to read and write the state file, never while sending
	// (heartbeat.preview must answer at once)
	if !hbSendMu.TryLock() {
		return nil
	}
	defer hbSendMu.Unlock()
	hbMu.Lock()
	lastSentAt := s.loadHeartbeatState().LastSentAt
	hbMu.Unlock()
	st := heartbeatState{LastSentAt: lastSentAt}
	now := s.Now().UTC().Truncate(time.Second)
	rec := &HeartbeatSend{At: now}
	p := s.BuildHeartbeat(ctx)
	if st.LastSentAt != "" && p.SentAt <= st.LastSentAt {
		// clock went backwards: the board would reject a non-increasing sentAt as a replay
		if t, err := time.Parse(time.RFC3339, st.LastSentAt); err == nil {
			p.SentAt = heartbeat.FormatTime(t.Add(time.Second))
		}
	}
	body, violations, err := heartbeat.Build(p)
	switch {
	case err != nil:
		rec.Result, rec.ErrorCode = HBRefused, "payload_invalid"
		slog.Error("heartbeat: payload refused, nothing sent", "violations", strings.Join(violations, "; "))
	default:
		rec.PayloadText, rec.Sha256 = string(body), sha256Hex(body)
		endpoint, eerr := s.heartbeatEndpoint()
		key, created, kerr := heartbeat.LoadOrCreateKey(filepath.Join(s.Cfg.SecretsDir(), hbKeyFile))
		if created {
			slog.Info("heartbeat: created the installation's signing key (enrolled by the fleet board on first use)",
				"fingerprint", heartbeat.KeyFingerprint(key.Public().(ed25519.PublicKey)))
		}
		switch {
		case eerr != nil:
			rec.Result, rec.ErrorCode = HBRefused, "endpoint_invalid"
		case kerr != nil:
			rec.Result, rec.ErrorCode = HBRefused, "not_configured"
			slog.Warn("heartbeat: signing key unavailable", "err", kerr)
		default:
			send := s.HeartbeatTransport
			if send == nil {
				send = s.containerTransport
			}
			headers := heartbeat.Headers(key, p.InstallationID, s.Now(), body)
			status, resp, terr := send(ctx, endpoint, headers, body)
			rec.Result, rec.ErrorCode = classifyHeartbeat(status, resp, terr)
			if status > 0 {
				rec.HTTPStatus = intp(status)
			}
			if terr != nil {
				if errors.Is(terr, errNotConfigured) {
					rec.Result, rec.ErrorCode = HBRefused, "not_configured"
				}
				slog.Warn("heartbeat: send failed", "code", rec.ErrorCode, "err", terr)
			}
		}
	}
	hbMu.Lock()
	defer hbMu.Unlock()
	st = s.loadHeartbeatState()
	st.Last = rec
	if rec.Result == HBAccepted {
		t := rec.At
		st.LastSuccessAt, st.LastSentAt, st.Failures = &t, p.SentAt, 0
		next := s.nextAfterSuccess(rec.At)
		st.NextAttemptAt = &next
	} else {
		st.Failures++
		next := s.nextAfterFailure(rec.At, st.Failures)
		st.NextAttemptAt = &next
	}
	s.saveHeartbeatState(st)
	slog.Info("heartbeat attempt", "result", rec.Result, "code", rec.ErrorCode, "next", st.NextAttemptAt.Format(time.RFC3339))
	return rec
}

var errNotConfigured = errors.New("BACKUP_IMAGE is not set")

var hbCodeRe = func(c string) bool {
	if len(c) == 0 || len(c) > 40 {
		return false
	}
	for _, r := range c {
		if !(r >= 'a' && r <= 'z' || r == '_') {
			return false
		}
	}
	return true
}

// classifyHeartbeat turns the board's answer into result + code (the board answers {"code": "..."} on errors).
func classifyHeartbeat(status int, resp []byte, err error) (string, string) {
	if err != nil || status == 0 {
		return HBFailed, "unreachable"
	}
	if status >= 200 && status < 300 {
		return HBAccepted, ""
	}
	var body struct {
		Code string `json:"code"`
	}
	_ = json.Unmarshal(resp, &body)
	if status >= 400 && status < 500 && hbCodeRe(body.Code) {
		return HBRejected, body.Code
	}
	return HBFailed, "http_error"
}

// containerTransport posts through a one-off container of the backup image (curl) on the egress network with the
// outbound proxy of the settings (HTTPS_PROXY / NO_PROXY of ultra.env). Body and answer pass through a private
// directory; the headers carry nothing secret (installation id, timestamp, public key, signature).
func (s *Service) containerTransport(ctx context.Context, endpoint string, headers map[string]string, body []byte) (int, []byte, error) {
	img := s.BackupImage()
	if img == "" {
		return 0, nil, errNotConfigured
	}
	dir := filepath.Join(s.heartbeatDir(), "send-"+randHex(6))
	if err := fsutil.MkdirPrivate(dir, 0o700); err != nil {
		return 0, nil, err
	}
	defer os.RemoveAll(dir)
	if err := os.WriteFile(filepath.Join(dir, "body.json"), body, 0o600); err != nil {
		return 0, nil, err
	}
	proto := "=https"
	if s.Cfg.HeartbeatAllowHTTP {
		proto = "=http,https"
	}
	script := `set -u
code=$(curl -sS -o /hb/resp --max-filesize 65536 --max-time 30 --proto "$PROTO" -w '%{http_code}' -X POST \
  -H 'Content-Type: application/json' -H "X-Ultra-Installation: $HB_ID" -H "X-Ultra-Timestamp: $HB_TS" \
  -H "X-Ultra-Public-Key: $HB_KEY" -H "X-Ultra-Signature: $HB_SIG" --data-binary @/hb/body.json "$HB_URL") \
  || { echo "curl_exit=$?"; exit 0; }
echo "http_code=$code"`
	env := []string{"HB_URL=" + endpoint, "PROTO=" + proto, "HB_ID=" + headers[heartbeat.HeaderInstallation],
		"HB_TS=" + headers[heartbeat.HeaderTimestamp], "HB_KEY=" + headers[heartbeat.HeaderPublicKey], "HB_SIG=" + headers[heartbeat.HeaderSignature]}
	env = append(env, s.proxyEnv()...)
	spec := docker.CreateSpec{
		Image: img, Entrypoint: []string{"/bin/sh", "-c", script, "heartbeat"}, User: rootUser, Env: env,
		Mounts:      []docker.Mount{{Type: "bind", Source: filepath.ToSlash(dir), Target: "/hb"}},
		NetworkMode: s.Cfg.EgressNetwork, MemoryBytes: 128 << 20,
	}
	cctx, cancel := context.WithTimeout(ctx, 90*time.Second)
	defer cancel()
	var out []string
	code, err := s.runOneOffStdin(cctx, hbRunner{id: "heartbeat-" + randHex(4)}, "heartbeat", spec, &out, nil)
	if err != nil {
		return 0, nil, err
	}
	if code != 0 {
		return 0, nil, fmt.Errorf("heartbeat container exited with code %d", code)
	}
	kv := keyValues(out)
	if ce := kv["curl_exit"]; ce != "" {
		return 0, nil, fmt.Errorf("curl exit code %s", ce)
	}
	status, _ := strconv.Atoi(kv["http_code"])
	resp, _ := readLimited(filepath.Join(dir, "resp"), hbMaxResponseBytes)
	return status, resp, nil
}

func readLimited(p string, max int64) ([]byte, error) {
	f, err := os.Open(p)
	if err != nil {
		return nil, err
	}
	defer f.Close()
	b := make([]byte, 0, 512)
	buf := make([]byte, 4096)
	for int64(len(b)) < max {
		n, err := f.Read(buf)
		b = append(b, buf[:n]...)
		if err != nil {
			break
		}
	}
	if int64(len(b)) > max {
		b = b[:max]
	}
	return b, nil
}

// hbRunner: one-off container logs of a heartbeat attempt go to the agent log at debug level.
type hbRunner struct{ id string }

func (r hbRunner) ID() string { return r.id }
func (r hbRunner) Logf(level, format string, args ...any) {
	slog.Debug("heartbeat", "level", level, "msg", fmt.Sprintf(format, args...))
}
func (r hbRunner) Beat() {}
