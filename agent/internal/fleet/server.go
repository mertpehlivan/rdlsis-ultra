package fleet

import (
	"crypto/sha256"
	"crypto/subtle"
	"embed"
	"encoding/hex"
	"encoding/json"
	"errors"
	"fmt"
	"html/template"
	"io"
	"log"
	"log/slog"
	"net/http"
	"os"
	"sort"
	"strings"
	"sync"
	"time"
	"unicode"
	"unicode/utf8"

	"rdlultra.net/agent/internal/heartbeat"
)

//go:embed templates/*.html static/style.css
var assets embed.FS

// Config of the board (environment, see README).
type Config struct {
	Listen         string        // FLEET_LISTEN (:8090)
	Data           string        // FLEET_DATA (/var/lib/ultra-fleet)
	OperatorFile   string        // FLEET_OPERATOR_FILE (/run/secrets/fleet_operator.json)
	MinInterval    time.Duration // FLEET_MIN_INTERVAL (10m): minimum time between two accepted heartbeats of one installation
	StaleAfter     time.Duration // FLEET_STALE_AFTER (48h)
	LatestVersion  string        // FLEET_LATEST_VERSION (empty = highest version seen)
	InsecureCookie bool          // FLEET_INSECURE_COOKIE=true: session cookie without Secure (plain-http lab only)
}

func envOr(k, def string) string {
	if v := strings.TrimSpace(os.Getenv(k)); v != "" {
		return v
	}
	return def
}

// ConfigFromEnv reads the configuration.
func ConfigFromEnv() (*Config, error) {
	c := &Config{Listen: envOr("FLEET_LISTEN", ":8090"), Data: envOr("FLEET_DATA", "/var/lib/ultra-fleet"),
		OperatorFile:  envOr("FLEET_OPERATOR_FILE", "/run/secrets/fleet_operator.json"),
		LatestVersion: envOr("FLEET_LATEST_VERSION", ""), InsecureCookie: envOr("FLEET_INSECURE_COOKIE", "") == "true"}
	var err error
	if c.MinInterval, err = time.ParseDuration(envOr("FLEET_MIN_INTERVAL", "10m")); err != nil || c.MinInterval < 0 {
		return nil, errors.New("FLEET_MIN_INTERVAL: invalid duration")
	}
	if c.StaleAfter, err = time.ParseDuration(envOr("FLEET_STALE_AFTER", "48h")); err != nil || c.StaleAfter < time.Minute {
		return nil, errors.New("FLEET_STALE_AFTER: invalid duration (≥ 1m)")
	}
	if c.LatestVersion != "" && !semverValid(c.LatestVersion) {
		return nil, errors.New("FLEET_LATEST_VERSION: not a release version (X.Y.Z)")
	}
	return c, nil
}

// Server is the board.
type Server struct {
	Cfg   *Config
	Store *Store
	Auth  *Auth
	Now   func() time.Time
	// Log receives one line per heartbeat: installation id and outcome code, never an address or header.
	Log  *slog.Logger
	tmpl *template.Template

	rejMu     sync.Mutex
	rejWindow time.Time
	rejCount  int
}

// RejectBudget is the number of rejected heartbeat requests per minute that are answered (and logged) with their
// specific code; beyond it every rejection is a quiet 429 until the minute is over.
const RejectBudget = 120

// New creates the server.
func New(cfg *Config, st *Store, auth *Auth, now func() time.Time, lg *slog.Logger) (*Server, error) {
	t, err := template.New("").Funcs(template.FuncMap{
		"time":  func(t time.Time) string { return fmtTime(t) },
		"short": func(id string) string { return id[:min(8, len(id))] },
		"int": func(p *int) string {
			if p == nil {
				return "–"
			}
			return fmt.Sprint(*p)
		},
		"sha256": func(s string) string { h := sha256.Sum256([]byte(s)); return hex.EncodeToString(h[:]) },
		"yesno": func(b bool) string {
			if b {
				return "yes"
			}
			return "no"
		},
		"decode": decodeStored,
	}).ParseFS(assets, "templates/*.html")
	if err != nil {
		return nil, err
	}
	return &Server{Cfg: cfg, Store: st, Auth: auth, Now: now, Log: lg, tmpl: t}, nil
}

func fmtTime(t time.Time) string {
	if t.IsZero() {
		return "–"
	}
	return t.UTC().Format("2006-01-02 15:04 UTC")
}

// HTTPServer wraps the handler in a server whose error log is discarded: net/http writes client addresses into it
// (for example "TLS handshake error from <ip>"), and the board never records an address.
func (s *Server) HTTPServer() *http.Server {
	return &http.Server{Addr: s.Cfg.Listen, Handler: s.Handler(), ReadHeaderTimeout: 10 * time.Second,
		ReadTimeout: 30 * time.Second, WriteTimeout: 30 * time.Second, IdleTimeout: 60 * time.Second,
		MaxHeaderBytes: 16 << 10, ErrorLog: log.New(io.Discard, "", 0)}
}

// Handler routes every endpoint.
func (s *Server) Handler() http.Handler {
	m := http.NewServeMux()
	m.HandleFunc("POST /v1/heartbeat", s.ingest)
	m.HandleFunc("GET /healthz", func(w http.ResponseWriter, _ *http.Request) {
		w.Header().Set("Content-Type", "text/plain; charset=utf-8")
		io.WriteString(w, "ok")
	})
	m.HandleFunc("GET /static/style.css", func(w http.ResponseWriter, _ *http.Request) {
		b, _ := assets.ReadFile("static/style.css")
		w.Header().Set("Content-Type", "text/css; charset=utf-8")
		w.Write(b)
	})
	m.HandleFunc("GET /login", s.loginPage)
	m.HandleFunc("POST /login", s.login)
	m.HandleFunc("POST /logout", s.authed(s.logout))
	m.HandleFunc("GET /{$}", s.authed(s.list))
	m.HandleFunc("GET /i/{id}", s.authed(s.detail))
	m.HandleFunc("POST /i/{id}/label", s.authed(s.setLabel))
	return headers(m)
}

func headers(h http.Handler) http.Handler {
	return http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		hd := w.Header()
		hd.Set("Content-Security-Policy", "default-src 'self'; frame-ancestors 'none'; form-action 'self'; base-uri 'none'")
		hd.Set("X-Content-Type-Options", "nosniff")
		hd.Set("Referrer-Policy", "no-referrer")
		hd.Set("X-Frame-Options", "DENY")
		hd.Set("Cache-Control", "no-store")
		h.ServeHTTP(w, r)
	})
}

// ---- ingest

func writeJSON(w http.ResponseWriter, status int, v any) {
	w.Header().Set("Content-Type", "application/json")
	w.WriteHeader(status)
	_ = json.NewEncoder(w).Encode(v)
}

func (s *Server) ingest(w http.ResponseWriter, r *http.Request) {
	now := s.Now()
	body, err := io.ReadAll(http.MaxBytesReader(w, r.Body, heartbeat.MaxBodyBytes))
	if err != nil {
		var mbe *http.MaxBytesError
		if errors.As(err, &mbe) {
			s.reject(w, http.StatusRequestEntityTooLarge, "body_too_large", "", nil)
			return
		}
		s.reject(w, http.StatusBadRequest, "body_unreadable", "", nil)
		return
	}
	pub, id, err := heartbeat.VerifyRequest(r.Header.Get, body, now)
	if err != nil {
		s.reject(w, http.StatusUnauthorized, err.Error(), r.Header.Get(heartbeat.HeaderInstallation), nil)
		return
	}
	p, violations := heartbeat.Validate(body)
	if len(violations) > 0 {
		s.reject(w, http.StatusBadRequest, "schema_invalid", id, violations)
		return
	}
	if p.InstallationID != id {
		s.reject(w, http.StatusBadRequest, "id_mismatch", id, nil)
		return
	}
	enrolled, err := s.Store.Accept(pub, p, body, now, s.Cfg.MinInterval)
	switch {
	case errors.Is(err, ErrKeyMismatch), errors.Is(err, ErrReplay):
		s.reject(w, http.StatusConflict, err.Error(), id, nil)
		return
	case errors.Is(err, ErrRateLimited):
		s.reject(w, http.StatusTooManyRequests, err.Error(), id, nil)
		return
	case err != nil:
		s.Log.Error("heartbeat", "installation", id, "code", "store_failed", "err", err.Error())
		writeJSON(w, http.StatusInternalServerError, map[string]any{"code": "store_failed"})
		return
	}
	s.Log.Info("heartbeat", "installation", id, "code", "accepted", "enrolled", enrolled)
	writeJSON(w, http.StatusAccepted, map[string]any{"status": "accepted", "enrolled": enrolled})
}

// reject answers a refused heartbeat. Within RejectBudget per minute the answer carries the specific code and is
// logged (installation id only when it has the id format); beyond it the answer is a quiet 429.
func (s *Server) reject(w http.ResponseWriter, status int, code, id string, violations []string) {
	now := s.Now()
	s.rejMu.Lock()
	if now.Sub(s.rejWindow) >= time.Minute {
		s.rejWindow, s.rejCount = now, 0
	}
	s.rejCount++
	over := s.rejCount > RejectBudget
	s.rejMu.Unlock()
	if over {
		writeJSON(w, http.StatusTooManyRequests, map[string]any{"code": "rate_limited"})
		return
	}
	if !ValidID(id) {
		id = "-"
	}
	s.Log.Warn("heartbeat", "installation", id, "code", code)
	out := map[string]any{"code": code}
	if violations != nil {
		out["violations"] = violations
	}
	writeJSON(w, status, out)
}

// ---- operator UI

const cookieName = "fleet_session"

func (s *Server) authed(h func(http.ResponseWriter, *http.Request, string)) http.HandlerFunc {
	return func(w http.ResponseWriter, r *http.Request) {
		c, err := r.Cookie(cookieName)
		var csrf string
		if err == nil {
			csrf, err = s.Auth.Session(c.Value)
		}
		if err != nil {
			http.Redirect(w, r, "/login", http.StatusSeeOther)
			return
		}
		if r.Method == http.MethodPost {
			r.Body = http.MaxBytesReader(w, r.Body, 8<<10)
			if r.ParseForm() != nil || subtle.ConstantTimeCompare([]byte(r.PostForm.Get("csrf")), []byte(csrf)) != 1 {
				http.Error(w, "invalid or missing CSRF token", http.StatusForbidden)
				return
			}
		}
		h(w, r, csrf)
	}
}

func (s *Server) render(w http.ResponseWriter, status int, name string, data any) {
	w.Header().Set("Content-Type", "text/html; charset=utf-8")
	w.WriteHeader(status)
	if err := s.tmpl.ExecuteTemplate(w, name, data); err != nil {
		s.Log.Error("render", "template", name, "err", err.Error())
	}
}

func (s *Server) loginPage(w http.ResponseWriter, r *http.Request) {
	s.render(w, http.StatusOK, "login.html", map[string]any{"Title": "Sign in", "Error": ""})
}

func (s *Server) login(w http.ResponseWriter, r *http.Request) {
	r.Body = http.MaxBytesReader(w, r.Body, 4<<10)
	if err := r.ParseForm(); err != nil {
		http.Error(w, "bad request", http.StatusBadRequest)
		return
	}
	tok, err := s.Auth.Login(r.PostForm.Get("username"), r.PostForm.Get("password"), strings.TrimSpace(r.PostForm.Get("code")))
	if err != nil {
		msg := "Sign-in failed: check the user name, the password and the authenticator code."
		if errors.Is(err, ErrLocked) {
			msg = "Too many failed attempts: sign-in is locked for 15 minutes."
		}
		s.Log.Warn("login", "code", err.Error())
		s.render(w, http.StatusUnauthorized, "login.html", map[string]any{"Title": "Sign in", "Error": msg})
		return
	}
	s.Log.Info("login", "code", "ok")
	http.SetCookie(w, &http.Cookie{Name: cookieName, Value: tok, Path: "/", HttpOnly: true, Secure: !s.Cfg.InsecureCookie,
		SameSite: http.SameSiteStrictMode, MaxAge: int(SessionAbsolute.Seconds())})
	http.Redirect(w, r, "/", http.StatusSeeOther)
}

func (s *Server) logout(w http.ResponseWriter, r *http.Request, _ string) {
	if c, err := r.Cookie(cookieName); err == nil {
		s.Auth.Logout(c.Value)
	}
	http.SetCookie(w, &http.Cookie{Name: cookieName, Value: "", Path: "/", HttpOnly: true, Secure: !s.Cfg.InsecureCookie,
		SameSite: http.SameSiteStrictMode, MaxAge: -1})
	http.Redirect(w, r, "/login", http.StatusSeeOther)
}

// Rows returns the installation list with its problems, filtered by problem ("" = all, "any" = any problem).
func (s *Server) Rows(problem string) ([]Row, map[string]int, string) {
	ins := s.Store.List()
	labels := s.Store.Labels()
	latest := latestVersion(s.Cfg.LatestVersion, ins)
	now := s.Now()
	counts := map[string]int{}
	var rows []Row
	for _, in := range ins {
		r := buildRow(in, labels[in.ID], now, s.Cfg.StaleAfter, latest)
		for _, p := range r.Problems {
			counts[p]++
		}
		if len(r.Problems) > 0 {
			counts["any"]++
		}
		if problem == "" || r.HasProblem(problem) {
			rows = append(rows, r)
		}
	}
	sort.SliceStable(rows, func(i, j int) bool {
		if (rows[i].Label == "") != (rows[j].Label == "") {
			return rows[i].Label != ""
		}
		return strings.ToLower(rows[i].Label) < strings.ToLower(rows[j].Label)
	})
	return rows, counts, latest
}

type filterLink struct {
	Key, Label string
	Count      int
	Active     bool
}

var problemLabels = map[string]string{ProblemCert: "certificate < 14 d", ProblemBackup: "backup > 26 h", ProblemDrill: "drill > 91 d",
	ProblemDisk: "disk > 85 %", ProblemStale: "stale", ProblemBehind: "behind latest", ProblemUnhealthy: "unhealthy component"}

func (s *Server) list(w http.ResponseWriter, r *http.Request, csrf string) {
	problem := r.URL.Query().Get("problem")
	valid := problem == "" || problem == "any"
	for _, p := range Problems {
		valid = valid || p == problem
	}
	if !valid {
		problem = ""
	}
	rows, counts, latest := s.Rows(problem)
	links := []filterLink{{"", "all", len(s.Store.List()), problem == ""}, {"any", "any problem", counts["any"], problem == "any"}}
	for _, p := range Problems {
		links = append(links, filterLink{p, problemLabels[p], counts[p], problem == p})
	}
	s.render(w, http.StatusOK, "list.html", map[string]any{"Title": "Installations", "CSRF": csrf, "Rows": rows,
		"Filters": links, "Latest": latest, "StaleAfter": s.Cfg.StaleAfter.String(), "ProblemLabels": problemLabels})
}

type historyView struct {
	Entry
	P *heartbeat.Payload
}

func (s *Server) detail(w http.ResponseWriter, r *http.Request, csrf string) {
	id := r.PathValue("id")
	in, ok := s.Store.Get(id)
	if !ok || !ValidID(id) {
		http.NotFound(w, r)
		return
	}
	entries, err := s.Store.History(id)
	if err != nil {
		http.Error(w, "history unreadable", http.StatusInternalServerError)
		return
	}
	hv := make([]historyView, len(entries))
	for i, e := range entries {
		hv[i] = historyView{e, decodeStored(e.Payload)}
	}
	ins := s.Store.List()
	row := buildRow(in, s.Store.Labels()[id], s.Now(), s.Cfg.StaleAfter, latestVersion(s.Cfg.LatestVersion, ins))
	s.render(w, http.StatusOK, "detail.html", map[string]any{"Title": "Installation " + id[:8], "CSRF": csrf, "Row": row,
		"History": hv, "Saved": r.URL.Query().Get("saved") == "1", "ProblemLabels": problemLabels, "MaxLabel": MaxLabelLen})
}

// CleanLabel trims a label and refuses control characters and overlong text.
func CleanLabel(s string) (string, bool) {
	s = strings.TrimSpace(s)
	if !utf8.ValidString(s) || utf8.RuneCountInString(s) > MaxLabelLen {
		return "", false
	}
	for _, c := range s {
		if unicode.IsControl(c) {
			return "", false
		}
	}
	return s, true
}

func (s *Server) setLabel(w http.ResponseWriter, r *http.Request, _ string) {
	id := r.PathValue("id")
	label, ok := CleanLabel(r.PostForm.Get("label"))
	if !ok || !ValidID(id) {
		http.Error(w, fmt.Sprintf("label: plain text, at most %d characters", MaxLabelLen), http.StatusBadRequest)
		return
	}
	if err := s.Store.SetLabel(id, label); err != nil {
		http.NotFound(w, r)
		return
	}
	http.Redirect(w, r, "/i/"+id+"?saved=1", http.StatusSeeOther)
}
