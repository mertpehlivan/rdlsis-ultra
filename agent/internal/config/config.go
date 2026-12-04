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
	StaleAfter          time.Duration
	Version             string // installed Ultra release
	Channel             string
	Domain              string
	HeartbeatURL        string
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
		Version:             env("ULTRA_VERSION", "unknown"),
		Channel:             env("ULTRA_CHANNEL", "stable"),
		Domain:              env("ULTRA_DOMAIN", ""),
		HeartbeatURL:        env("ULTRA_HEARTBEAT_URL", "https://fleet.rdlultra.net/v1/heartbeat"),
	}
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
	return c, nil
}

// Paths derived from Home.
func (c *Config) StateDir() string       { return filepath.Join(c.Home, "agent", "state") }
func (c *Config) ArtifactsDir() string   { return filepath.Join(c.Home, "agent", "artifacts") }
func (c *Config) BackupsDir() string     { return filepath.Join(c.Home, "backups") }
func (c *Config) ConfigDir() string      { return filepath.Join(c.Home, "config") }
func (c *Config) SecretsDir() string     { return filepath.Join(c.Home, "secrets") }
func (c *Config) MaintenanceDir() string { return filepath.Join(c.Home, "config", "caddy", "state") }
func (c *Config) CaddyDataDir() string   { return env("ULTRA_CADDY_DATA", "/caddy-data") }
