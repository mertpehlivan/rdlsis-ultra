// Package heartbeat is the K28 fleet heartbeat shared by the host agent (sender) and the fleet board (receiver):
// the versioned JSON Schema (schema/heartbeat.v1.json, also read by the API and web tests), the typed payload, its
// canonical encoding, strict validation and the per-installation ed25519 request signature.
//
// The payload is built only from the typed structs below; there is no map and no free-text field. Encode produces
// the canonical bytes (encoding/json of the struct: fixed field order, no insignificant white space). A document is
// valid only when it passes the schema AND decodes into Payload without unknown fields AND re-encodes to exactly
// the same bytes — so duplicate keys, escapes, padding or comments can never smuggle anything past the schema.
package heartbeat

import (
	"bytes"
	_ "embed"
	"encoding/json"
	"errors"
	"regexp"
	"sync"
	"time"
)

// SchemaID is the document type of v1.
const SchemaID = "rdlultra.heartbeat/v1"

// MaxBodyBytes bounds a heartbeat request body (a real payload is about 600 bytes).
const MaxBodyBytes = 8 << 10

//go:embed schema/heartbeat.v1.json
var schemaJSON []byte

// SchemaJSON returns the schema document (shared file, embedded).
func SchemaJSON() []byte { return append([]byte(nil), schemaJSON...) }

var (
	schemaOnce sync.Once
	schemaNode *Node
	schemaErr  error
)

// Schema returns the compiled v1 schema.
func Schema() (*Node, error) {
	schemaOnce.Do(func() { schemaNode, schemaErr = ParseSchema(schemaJSON) })
	return schemaNode, schemaErr
}

// Component health values (closed enum).
const (
	Healthy    = "healthy"
	Unhealthy  = "unhealthy"
	Starting   = "starting"
	Running    = "running"
	Restarting = "restarting"
	Stopped    = "stopped"
	Absent     = "absent"
)

// Payload is rdlultra.heartbeat/v1. Field order is the canonical order.
type Payload struct {
	Schema         string     `json:"schema"`
	InstallationID string     `json:"installationId"`
	SentAt         string     `json:"sentAt"`
	Release        Release    `json:"release"`
	Components     Components `json:"components"`
	TLS            TLS        `json:"tls"`
	Backup         Backup     `json:"backup"`
	Disk           Disk       `json:"disk"`
	Settings       Settings   `json:"settings"`
	Hardening      *Hardening `json:"hardening"`
	Import         Import     `json:"import"`
}

// Release: installed release, agent binary, channel and whether a newer verified release is known.
type Release struct {
	Version       string `json:"version"`
	AgentVersion  string `json:"agentVersion"`
	Channel       string `json:"channel"`
	UpdatePending bool   `json:"updatePending"`
}

// Components: health of the fixed component set.
type Components struct {
	API      string `json:"api"`
	Web      string `json:"web"`
	Postgres string `json:"postgres"`
	Valkey   string `json:"valkey"`
	S3       string `json:"s3"`
	Caddy    string `json:"caddy"`
	Agent    string `json:"agent"`
}

// TLS: mode of the settings and days left on the served certificate.
type TLS struct {
	Mode         string `json:"mode"`
	CertDaysLeft *int   `json:"certDaysLeft"`
}

// Backup: freshness of backups, drills and offsite copies.
type Backup struct {
	LastSuccessAgeHours *int `json:"lastSuccessAgeHours"`
	LastDrillAgeDays    *int `json:"lastDrillAgeDays"`
	OffsiteConfigured   bool `json:"offsiteConfigured"`
}

// Disk: used share of the installation file system.
type Disk struct {
	UsedPercent *int `json:"usedPercent"`
}

// Settings: installed infrastructure settings version (never the content).
type Settings struct {
	Version int `json:"version"`
}

// Hardening: counts of the last audit.
type Hardening struct {
	Pass int `json:"pass"`
	Warn int `json:"warn"`
	Fail int `json:"fail"`
}

// Import: whether an rdl-sis import session is open.
type Import struct {
	SessionOpen bool `json:"sessionOpen"`
}

// Encode returns the canonical bytes of p.
func Encode(p *Payload) ([]byte, error) {
	return json.Marshal(p)
}

// FormatTime is the sentAt format (UTC, seconds).
func FormatTime(t time.Time) string { return t.UTC().Format("2006-01-02T15:04:05Z") }

var versionRe = regexp.MustCompile(`^(unknown|dev|(0|[1-9][0-9]{0,3})\.(0|[1-9][0-9]{0,3})\.(0|[1-9][0-9]{0,3})(-(alpha|beta|rc)\.(0|[1-9][0-9]{0,2}))?)$`)

// SafeVersion maps anything that is not a plain release version to "unknown" (a custom build label never leaves).
func SafeVersion(v string) string {
	if versionRe.MatchString(v) {
		return v
	}
	return "unknown"
}

// Validate checks a document: schema, typed decoding without unknown fields and canonical encoding. Violations
// never contain values.
func Validate(body []byte) (*Payload, []string) {
	if len(body) > MaxBodyBytes {
		return nil, []string{"$: larger than 8 KiB"}
	}
	s, err := Schema()
	if err != nil {
		return nil, []string{"schema unavailable: " + err.Error()}
	}
	if v := s.Validate(body); len(v) > 0 {
		return nil, v
	}
	var p Payload
	d := json.NewDecoder(bytes.NewReader(body))
	d.DisallowUnknownFields()
	if err := d.Decode(&p); err != nil {
		return nil, []string{"$: does not decode into the v1 payload"}
	}
	canon, err := Encode(&p)
	if err != nil || !bytes.Equal(canon, body) {
		return nil, []string{"$: not in canonical form (re-encoding differs: duplicate keys, white space or escapes)"}
	}
	if _, err := time.Parse(time.RFC3339, p.SentAt); err != nil {
		return nil, []string{"$.sentAt: not a valid time"}
	}
	return &p, nil
}

// ErrInvalid is returned by Build when the built payload does not validate (the agent then refuses to send).
var ErrInvalid = errors.New("heartbeat payload does not validate against " + SchemaID)

// Build encodes p and validates the bytes; a payload that fails validation is never returned.
func Build(p *Payload) ([]byte, []string, error) {
	b, err := Encode(p)
	if err != nil {
		return nil, nil, err
	}
	if _, v := Validate(b); len(v) > 0 {
		return nil, v, ErrInvalid
	}
	return b, nil, nil
}
