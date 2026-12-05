package fleet

import (
	"crypto/hmac"
	"crypto/pbkdf2"
	"crypto/rand"
	"crypto/sha1"
	"crypto/sha256"
	"crypto/subtle"
	"encoding/base32"
	"encoding/base64"
	"encoding/binary"
	"encoding/hex"
	"encoding/json"
	"errors"
	"fmt"
	"net/url"
	"os"
	"runtime"
	"strconv"
	"strings"
	"sync"
	"time"
)

// Operator login: one static credential from a secret file (PBKDF2-SHA256 password hash + TOTP secret), sessions
// in memory. The board holds no personal data of institutions; the login protects the operational overview.

// PBKDF2Iterations is what `ultra-fleet operator init` writes (OWASP 2023 recommendation for PBKDF2-HMAC-SHA256).
const PBKDF2Iterations = 600_000

// Operator is the operator file (FLEET_OPERATOR_FILE).
type Operator struct {
	Username   string `json:"username"`
	Password   string `json:"password"` // pbkdf2-sha256$<iterations>$<salt b64>$<hash b64>
	TOTPSecret string `json:"totpSecret"`
}

// LoadOperator reads the operator file and refuses one that others can read.
func LoadOperator(path string) (*Operator, error) {
	fi, err := os.Stat(path)
	if err != nil {
		return nil, fmt.Errorf("operator file: %w", err)
	}
	if runtime.GOOS != "windows" && fi.Mode().Perm()&0o077 != 0 {
		return nil, fmt.Errorf("operator file %s is readable by group or others (mode %v); chmod 600", path, fi.Mode().Perm())
	}
	b, err := os.ReadFile(path)
	if err != nil {
		return nil, err
	}
	var op Operator
	if err := json.Unmarshal(b, &op); err != nil {
		return nil, fmt.Errorf("operator file: %w", err)
	}
	if op.Username == "" || op.Password == "" || op.TOTPSecret == "" {
		return nil, errors.New("operator file: username, password and totpSecret are required")
	}
	if _, _, _, err := parseHash(op.Password); err != nil {
		return nil, err
	}
	if _, err := decodeTOTPSecret(op.TOTPSecret); err != nil {
		return nil, err
	}
	return &op, nil
}

// NewOperator creates an operator with a fresh salt and TOTP secret.
func NewOperator(username, password string, iterations int) (*Operator, error) {
	if username == "" || len(username) > 64 || strings.ContainsAny(username, ":\r\n\t ") {
		return nil, errors.New("username: 1–64 characters without spaces or colons")
	}
	if len([]rune(password)) < 12 {
		return nil, errors.New("password: at least 12 characters")
	}
	salt := make([]byte, 16)
	if _, err := rand.Read(salt); err != nil {
		return nil, err
	}
	h, err := pbkdf2.Key(sha256.New, password, salt, iterations, 32)
	if err != nil {
		return nil, err
	}
	sec := make([]byte, 20)
	if _, err := rand.Read(sec); err != nil {
		return nil, err
	}
	enc := base64.RawStdEncoding
	return &Operator{Username: username,
		Password:   fmt.Sprintf("pbkdf2-sha256$%d$%s$%s", iterations, enc.EncodeToString(salt), enc.EncodeToString(h)),
		TOTPSecret: base32.StdEncoding.WithPadding(base32.NoPadding).EncodeToString(sec)}, nil
}

// OTPAuthURI is the provisioning URI for an authenticator app.
func (o *Operator) OTPAuthURI() string {
	issuer := "RDL Ultra Fleet"
	return "otpauth://totp/" + url.PathEscape(issuer+":"+o.Username) + "?" + url.Values{
		"secret": {o.TOTPSecret}, "issuer": {issuer}, "algorithm": {"SHA1"}, "digits": {"6"}, "period": {"30"}}.Encode()
}

func parseHash(s string) (iter int, salt, hash []byte, err error) {
	p := strings.Split(s, "$")
	if len(p) != 4 || p[0] != "pbkdf2-sha256" {
		return 0, nil, nil, errors.New("operator file: password is not pbkdf2-sha256$<iterations>$<salt>$<hash>")
	}
	iter, err = strconv.Atoi(p[1])
	if err != nil || iter < 1 {
		return 0, nil, nil, errors.New("operator file: invalid iteration count")
	}
	if salt, err = base64.RawStdEncoding.DecodeString(p[2]); err != nil || len(salt) < 8 {
		return 0, nil, nil, errors.New("operator file: invalid salt")
	}
	if hash, err = base64.RawStdEncoding.DecodeString(p[3]); err != nil || len(hash) < 16 {
		return 0, nil, nil, errors.New("operator file: invalid hash")
	}
	return iter, salt, hash, nil
}

func (o *Operator) passwordOK(password string) bool {
	iter, salt, want, err := parseHash(o.Password)
	if err != nil {
		return false
	}
	got, err := pbkdf2.Key(sha256.New, password, salt, iter, len(want))
	return err == nil && subtle.ConstantTimeCompare(got, want) == 1
}

func decodeTOTPSecret(s string) ([]byte, error) {
	b, err := base32.StdEncoding.WithPadding(base32.NoPadding).DecodeString(strings.ToUpper(strings.TrimRight(strings.ReplaceAll(s, " ", ""), "=")))
	if err != nil || len(b) < 10 {
		return nil, errors.New("operator file: totpSecret is not base32 (≥ 80 bits)")
	}
	return b, nil
}

// TOTPCode is the RFC 6238 code (SHA-1, 6 digits) of a 30-second step.
func TOTPCode(secret []byte, step int64) string {
	var msg [8]byte
	binary.BigEndian.PutUint64(msg[:], uint64(step))
	m := hmac.New(sha1.New, secret)
	m.Write(msg[:])
	sum := m.Sum(nil)
	off := sum[len(sum)-1] & 0x0f
	v := (binary.BigEndian.Uint32(sum[off:off+4]) & 0x7fffffff) % 1_000_000
	return fmt.Sprintf("%06d", v)
}

// Auth checks logins and keeps sessions.
type Auth struct {
	op  *Operator
	now func() time.Time

	mu          sync.Mutex
	failures    []time.Time // failed logins (single operator: counted globally, never per address)
	lockedUntil time.Time
	lastStep    int64 // last accepted TOTP step: a code is never accepted twice
	sessions    map[string]*session
}

type session struct {
	csrf              string
	created, lastUsed time.Time
}

// Session limits and lockout.
const (
	SessionAbsolute = 8 * time.Hour
	SessionIdle     = 30 * time.Minute
	LockoutFailures = 5
	LockoutWindow   = 15 * time.Minute
)

// NewAuth creates the authenticator.
func NewAuth(op *Operator, now func() time.Time) *Auth {
	return &Auth{op: op, now: now, sessions: map[string]*session{}}
}

// Login errors.
var (
	ErrLocked      = errors.New("locked")
	ErrBadLogin    = errors.New("bad_login")
	errNoSession   = errors.New("no session")
	sessionByteLen = 32
)

// Login checks username, password and TOTP code and returns a new session token.
func (a *Auth) Login(username, password, code string) (string, error) {
	now := a.now()
	a.mu.Lock()
	if now.Before(a.lockedUntil) {
		a.mu.Unlock()
		return "", ErrLocked
	}
	a.mu.Unlock()
	// the expensive hash runs outside the lock; the result is evaluated under it
	userOK := subtle.ConstantTimeCompare([]byte(username), []byte(a.op.Username)) == 1
	passOK := a.op.passwordOK(password)
	a.mu.Lock()
	defer a.mu.Unlock()
	step, totpOK := a.checkTOTP(code, now)
	if !userOK || !passOK || !totpOK {
		cut := now.Add(-LockoutWindow)
		kept := a.failures[:0]
		for _, f := range a.failures {
			if f.After(cut) {
				kept = append(kept, f)
			}
		}
		a.failures = append(kept, now)
		if len(a.failures) >= LockoutFailures {
			a.lockedUntil, a.failures = now.Add(LockoutWindow), nil
		}
		return "", ErrBadLogin
	}
	a.failures, a.lastStep = nil, step
	tok, csrf := randToken(), randToken()
	a.sessions[tok] = &session{csrf: csrf, created: now, lastUsed: now}
	return tok, nil
}

func (a *Auth) checkTOTP(code string, now time.Time) (int64, bool) {
	sec, err := decodeTOTPSecret(a.op.TOTPSecret)
	if err != nil || len(code) != 6 {
		return 0, false
	}
	cur := now.Unix() / 30
	for _, step := range []int64{cur - 1, cur, cur + 1} {
		if subtle.ConstantTimeCompare([]byte(TOTPCode(sec, step)), []byte(code)) == 1 && step > a.lastStep {
			return step, true
		}
	}
	return 0, false
}

// Session returns the CSRF token of a valid session and extends its idle time.
func (a *Auth) Session(tok string) (string, error) {
	if tok == "" {
		return "", errNoSession
	}
	now := a.now()
	a.mu.Lock()
	defer a.mu.Unlock()
	for k, s := range a.sessions { // expire lazily; the map holds a handful of entries
		if now.Sub(s.created) > SessionAbsolute || now.Sub(s.lastUsed) > SessionIdle {
			delete(a.sessions, k)
		}
	}
	s, ok := a.sessions[tok]
	if !ok {
		return "", errNoSession
	}
	s.lastUsed = now
	return s.csrf, nil
}

// Logout ends a session.
func (a *Auth) Logout(tok string) {
	a.mu.Lock()
	defer a.mu.Unlock()
	delete(a.sessions, tok)
}

func randToken() string {
	b := make([]byte, sessionByteLen)
	if _, err := rand.Read(b); err != nil {
		panic(err)
	}
	return hex.EncodeToString(b)
}
