// Package config reads the agent configuration from the environment (set by the rendered compose file).
package config

import (
	"fmt"
	"os"
	"path/filepath"
	"strings"
	"time"
)

// Config of the agent and the CLI.
type Config struct {
	Home         string // /opt/rdlultra (mounted at the same path inside the agent container)
	Listen       string // ":7701"
	BindNetwork  string // docker network whose address the agent binds to (e.g. rdlultra_ops)
	Socket       string // unix socket for the host CLI
	KeyFiles     []string
	DockerHost   string
	Project      string // compose project name
	StackNetwork string // network the one-off backup containers join (postgres reachable)
	BackupImage  string // image with pg tools + age + openssl
	S3Volume     string // named volume of the object store (mounted read-only into backups)
	BackupsMount string // how one-off containers mount the backups dir: absolute host path or "volume:<name>"
	// Mount specs (host path or "volume:<name>") for the other one-off container inputs.
	BackupSecretsMount  string // PGPASSWORD, age recipients, manifest HMAC key (no decryption key)
	RestoreSecretsMount string // age identity, manifest HMAC key, legacy passphrase
	BackupScriptsMount  string // infra/backup scripts
	RetentionDays       string
	// EgressNetwork is the Docker network of offsite-copy containers: the only job containers with outbound access
	// (default "bridge": internet egress, none of the stack services; the stack networks are internal).
	EgressNetwork string
	// RestoreTimeout bounds WAL replay of a restore (ULTRA_RESTORE_TIMEOUT, default 60m).
	RestoreTimeout time.Duration
	StaleAfter     time.Duration
	Version        string // installed Ultra release
	Channel        string
	Domain         string
	// O8 fleet heartbeat (K28): endpoint (vendor default; ULTRA_HEARTBEAT_URL in ultra.env), plain http only in
	// test labs, and the send interval (daily; shorter only in labs)
	HeartbeatURL       string
	HeartbeatAllowHTTP bool
	HeartbeatInterval  time.Duration
	// O5 updates
	ReleasesURL       string // release site (channels/<channel>.json, releases/<version>.json + .sigstore.json)
	ReleasesAllowHTTP bool   // plain http for the release site (test labs only)
	UpdatesDir        string // offline bundles dropped by the operator (/opt/rdlultra/updates)
	ReleaseKey        string // release public key (trust root, K29; written by install.sh)
	RehearsalNetwork  string // internal network of the throw-away migration rehearsal
	FrontendNetwork   string // network of api/web (health-gate probes)
	ProxyNetwork      string // network of docker-socket-proxy (compose helper of the update)
	HandoverTimeout   time.Duration
	// O3 configuration
	TemplatesDir      string        // templates of the agent's own release (ULTRA_TEMPLATES_DIR)
	ConfigSiteTimeout time.Duration // site probe of config.apply, certificate issuance included (ULTRA_CONFIG_SITE_TIMEOUT)
	// O6: how long a KEK rotation waits for the API to re-seal every value (ULTRA_KEK_RESEAL_TIMEOUT, default 2h)
	KekResealTimeout time.Duration
	// O9: image of the rdl-sis migration tool (ULTRA_MIGRATE_IMAGE; empty = the import operations answer
	// not_configured)
	MigrateImage string
}

func env(k, def string) string {
	if v := strings.TrimSpace(os.Getenv(k)); v != "" {
		return v
	}
	return def
}

// Load reads the environment.
func Load() (*Config, error) {
	home := env("ULTRA_HOME", "/opt/rdlultra")
	c := &Config{
		Home:         home,
		Listen:       env("ULTRA_AGENT_LISTEN", ":7701"),
		BindNetwork:  env("ULTRA_AGENT_BIND_NETWORK", ""),
		Socket:       env("ULTRA_AGENT_SOCKET", filepath.Join(home, "agent", "run", "ultra.sock")),
		DockerHost:   env("DOCKER_HOST", "tcp://docker-socket-proxy:2375"),
		Project:      env("ULTRA_COMPOSE_PROJECT", "rdlultra"),
		StackNetwork: env("ULTRA_STACK_NETWORK", "rdlultra_backend"),
		BackupImage:  env("ULTRA_BACKUP_IMAGE", ""),
		S3Volume:     env("ULTRA_S3_VOLUME", "rdlultra_s3data"),
		BackupsMount: env("ULTRA_BACKUPS_MOUNT", filepath.Join(home, "backups")),

		BackupSecretsMount:  env("ULTRA_BACKUP_SECRETS_MOUNT", filepath.Join(home, "secrets", "runtime", "backup")),
		RestoreSecretsMount: env("ULTRA_RESTORE_SECRETS_MOUNT", filepath.Join(home, "secrets", "runtime", "restore")),
		BackupScriptsMount:  env("ULTRA_BACKUP_SCRIPTS_MOUNT", filepath.Join(home, "config", "backup")),
		RetentionDays:       env("ULTRA_BACKUP_RETENTION_DAYS", "35"),
		EgressNetwork:       env("ULTRA_EGRESS_NETWORK", "bridge"),
		Version:             env("ULTRA_VERSION", "unknown"),
		Channel:             env("ULTRA_CHANNEL", "stable"),
		Domain:              env("ULTRA_DOMAIN", ""),
		HeartbeatURL:        env("ULTRA_HEARTBEAT_URL", "https://fleet.rdlultra.net/v1/heartbeat"),
		ReleasesURL:         strings.TrimRight(env("ULTRA_RELEASES_URL", "https://get.rdlultra.net"), "/"),
		ReleasesAllowHTTP:   env("ULTRA_RELEASES_ALLOW_HTTP", "") == "true",
		UpdatesDir:          env("ULTRA_UPDATES_DIR", filepath.Join(home, "updates")),
		ReleaseKey:          env("ULTRA_RELEASE_KEY", filepath.Join(home, "config", "cosign.pub")),
		MigrateImage:        env("ULTRA_MIGRATE_IMAGE", ""),
	}
	project := c.Project
	c.RehearsalNetwork = env("ULTRA_REHEARSAL_NETWORK", project+"_rehearsal")
	c.FrontendNetwork = env("ULTRA_FRONTEND_NETWORK", project+"_frontend")
	c.ProxyNetwork = env("ULTRA_PROXY_NETWORK", project+"_dockerproxy")
	if !strings.HasPrefix(c.ReleasesURL, "https://") && !(c.ReleasesAllowHTTP && strings.HasPrefix(c.ReleasesURL, "http://")) {
		return nil, fmt.Errorf("ULTRA_RELEASES_URL must be https:// (http only with ULTRA_RELEASES_ALLOW_HTTP=true)")
	}
	hd, err := time.ParseDuration(env("ULTRA_HANDOVER_TIMEOUT", "180s"))
	if err != nil || hd < 30*time.Second {
		return nil, fmt.Errorf("ULTRA_HANDOVER_TIMEOUT: invalid duration (≥ 30s)")
	}
	c.HandoverTimeout = hd
	c.TemplatesDir = env("ULTRA_TEMPLATES_DIR", "/usr/share/rdlultra/templates")
	st, err := time.ParseDuration(env("ULTRA_CONFIG_SITE_TIMEOUT", "180s"))
	if err != nil || st < 10*time.Second {
		return nil, fmt.Errorf("ULTRA_CONFIG_SITE_TIMEOUT: invalid duration (≥ 10s)")
	}
	c.ConfigSiteTimeout = st
	kr, err := time.ParseDuration(env("ULTRA_KEK_RESEAL_TIMEOUT", "2h"))
	if err != nil || kr < time.Minute {
		return nil, fmt.Errorf("ULTRA_KEK_RESEAL_TIMEOUT: invalid duration (≥ 1m)")
	}
	c.KekResealTimeout = kr
	keys := env("ULTRA_AGENT_KEY_FILES", filepath.Join(home, "secrets", "agent_hmac.key")+","+filepath.Join(home, "secrets", "agent_hmac.next.key"))
	for _, k := range strings.Split(keys, ",") {
		if k = strings.TrimSpace(k); k != "" {
			c.KeyFiles = append(c.KeyFiles, k)
		}
	}
	d, err := time.ParseDuration(env("ULTRA_LOCK_STALE_AFTER", "120m"))
	if err != nil || d < time.Minute {
		return nil, fmt.Errorf("ULTRA_LOCK_STALE_AFTER: invalid duration (≥ 1m)")
	}
	c.StaleAfter = d
	rt, err := time.ParseDuration(env("ULTRA_RESTORE_TIMEOUT", "60m"))
	if err != nil || rt < time.Minute {
		return nil, fmt.Errorf("ULTRA_RESTORE_TIMEOUT: invalid duration (≥ 1m)")
	}
	c.RestoreTimeout = rt
	c.HeartbeatAllowHTTP = env("ULTRA_HEARTBEAT_ALLOW_HTTP", "") == "true"
	hi, err := time.ParseDuration(env("ULTRA_HEARTBEAT_INTERVAL", "24h"))
	if err != nil || hi < time.Minute {
		return nil, fmt.Errorf("ULTRA_HEARTBEAT_INTERVAL: invalid duration (≥ 1m)")
	}
	c.HeartbeatInterval = hi
	return c, nil
}

// Paths derived from Home.
func (c *Config) StateDir() string       { return filepath.Join(c.Home, "agent", "state") }
func (c *Config) ArtifactsDir() string   { return filepath.Join(c.Home, "agent", "artifacts") }
func (c *Config) BackupsDir() string     { return filepath.Join(c.Home, "backups") }
func (c *Config) ConfigDir() string      { return filepath.Join(c.Home, "config") }
func (c *Config) SecretsDir() string     { return filepath.Join(c.Home, "secrets") }
func (c *Config) ImportDir() string      { return filepath.Join(c.Home, "import") }
func (c *Config) MaintenanceDir() string { return filepath.Join(c.Home, "config", "caddy", "state") }
func (c *Config) CaddyDataDir() string   { return env("ULTRA_CADDY_DATA", "/caddy-data") }
