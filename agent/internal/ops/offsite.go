package ops

import (
	"context"
	"crypto/aes"
	"crypto/cipher"
	"crypto/rand"
	"encoding/base64"
	"encoding/hex"
	"encoding/json"
	"errors"
	"fmt"
	"net/url"
	"path/filepath"
	"regexp"
	"sort"
	"strconv"
	"strings"
	"time"

	"rdlultra.net/agent/internal/jobs"
)

// backup.offsite (agent-protocol §5, O4): copies one verified, encrypted base backup to an S3-compatible bucket or
// an SFTP server with rclone (pinned in the backup image), checks the copy, applies retention on the remote, or
// runs a write-read test of the target. The target's non-secret settings are job params; credentials arrive only in
// the submission's "secrets" (memory only, redacted from every log line and error) and reach the container as an
// rclone config on stdin, written to its tmpfs — never as environment, argument or file on disk.

type offsiteTarget struct {
	Kind      string `json:"kind"` // s3 | sftp
	Endpoint  string `json:"endpoint,omitempty"`
	Region    string `json:"region,omitempty"`
	Bucket    string `json:"bucket,omitempty"`
	Prefix    string `json:"prefix,omitempty"`
	PathStyle bool   `json:"pathStyle,omitempty"`
	Host      string `json:"host,omitempty"`
	Port      int    `json:"port,omitempty"`
	Username  string `json:"username,omitempty"`
	Path      string `json:"path,omitempty"`
	HostKey   string `json:"hostKey,omitempty"`
}

type offsiteParams struct {
	Mode          string        `json:"mode"` // copy | test
	Backup        string        `json:"backup,omitempty"`
	Target        offsiteTarget `json:"target"`
	RetentionDays int           `json:"retentionDays,omitempty"`
}

type offsiteSecrets struct {
	AccessKeyID     string `json:"accessKeyId,omitempty"`
	SecretAccessKey string `json:"secretAccessKey,omitempty"`
	Password        string `json:"password,omitempty"`
	PrivateKey      string `json:"privateKey,omitempty"`
}

var (
	bucketRe    = regexp.MustCompile(`^[a-z0-9][a-z0-9.-]{1,61}[a-z0-9]$`)
	relPathRe   = regexp.MustCompile(`^[A-Za-z0-9._-]+(/[A-Za-z0-9._-]+)*$`)
	regionRe    = regexp.MustCompile(`^[a-z0-9-]{0,32}$`)
	hostRe      = regexp.MustCompile(`^[A-Za-z0-9]([A-Za-z0-9.-]{0,251}[A-Za-z0-9])?$`)
	userRe      = regexp.MustCompile(`^[A-Za-z0-9._-]{1,64}$`)
	hostKeyRe   = regexp.MustCompile(`^(ssh-ed25519|ssh-rsa|ecdsa-sha2-nistp256|ecdsa-sha2-nistp384|ecdsa-sha2-nistp521) [A-Za-z0-9+/]{16,}={0,2}$`)
	printableRe = regexp.MustCompile(`^[\x21-\x7e]{1,256}$`)
)

func validPath(p string, abs bool) bool {
	if p == "" {
		return !abs
	}
	if abs {
		var ok bool
		if p, ok = strings.CutPrefix(p, "/"); !ok {
			return false
		}
	}
	if len(p) > 200 || !relPathRe.MatchString(p) {
		return false
	}
	for _, seg := range strings.Split(p, "/") {
		if seg == "." || seg == ".." {
			return false
		}
	}
	return true
}

func (t *offsiteTarget) validate() error {
	switch t.Kind {
	case "s3":
		u, err := url.Parse(t.Endpoint)
		if err != nil || (u.Scheme != "https" && u.Scheme != "http") || u.Host == "" || u.User != nil ||
			u.RawQuery != "" || u.Fragment != "" || (u.Path != "" && u.Path != "/") || len(t.Endpoint) > 255 ||
			!hostRe.MatchString(u.Hostname()) {
			return errors.New("target.endpoint must be an http(s) URL with a host name and no path, user or query")
		}
		if !regionRe.MatchString(t.Region) {
			return errors.New("target.region is malformed")
		}
		if !bucketRe.MatchString(t.Bucket) {
			return errors.New("target.bucket is not a valid bucket name")
		}
		if !validPath(t.Prefix, false) {
			return errors.New("target.prefix must be a relative path of letters, digits, '.', '_', '-' and '/'")
		}
		if t.Host != "" || t.Username != "" || t.Path != "" || t.HostKey != "" || t.Port != 0 {
			return errors.New("sftp fields are not allowed for an s3 target")
		}
	case "sftp":
		if !hostRe.MatchString(t.Host) {
			return errors.New("target.host must be a host name or IPv4 address")
		}
		if t.Port == 0 {
			t.Port = 22
		}
		if t.Port < 1 || t.Port > 65535 {
			return errors.New("target.port must be 1–65535")
		}
		if !userRe.MatchString(t.Username) {
			return errors.New("target.username is malformed")
		}
		if t.Path == "" || !(validPath(t.Path, false) || validPath(t.Path, true)) {
			return errors.New("target.path must be a path of letters, digits, '.', '_', '-' and '/'")
		}
		if len(t.HostKey) > 1100 || !hostKeyRe.MatchString(t.HostKey) {
			return errors.New("target.hostKey must be the server's public host key (\"ssh-ed25519 AAAA…\"): it is pinned")
		}
		if t.Endpoint != "" || t.Bucket != "" || t.Region != "" || t.Prefix != "" || t.PathStyle {
			return errors.New("s3 fields are not allowed for an sftp target")
		}
	default:
		return errors.New("target.kind must be s3 or sftp")
	}
	return nil
}

func validateOffsite(raw json.RawMessage) (json.RawMessage, error) {
	var p offsiteParams
	if err := decodeParams(raw, &p); err != nil {
		return nil, err
	}
	switch p.Mode {
	case "copy":
		if p.Backup == "" {
			p.Backup = "latest"
		}
		if p.Backup != "latest" && !ValidBackupID(p.Backup) {
			return nil, errors.New("backup must be \"latest\" or a timestamp id like 20261105T023000Z")
		}
		if p.RetentionDays != 0 && (p.RetentionDays < 1 || p.RetentionDays > 3650) {
			return nil, errors.New("retentionDays must be 1–3650 (0 = keep everything)")
		}
	case "test":
		if p.Backup != "" || p.RetentionDays != 0 {
			return nil, errors.New("a test takes no backup and no retentionDays")
		}
	default:
		return nil, errors.New("mode must be copy or test")
	}
	if err := p.Target.validate(); err != nil {
		return nil, err
	}
	return json.Marshal(p)
}

func validateOffsiteSecrets(raw json.RawMessage) error {
	var s offsiteSecrets
	dec := json.NewDecoder(strings.NewReader(string(raw)))
	dec.DisallowUnknownFields()
	if err := dec.Decode(&s); err != nil {
		return fmt.Errorf("secrets: %v", err)
	}
	for name, v := range map[string]string{"accessKeyId": s.AccessKeyID, "secretAccessKey": s.SecretAccessKey, "password": s.Password} {
		if v != "" && !printableRe.MatchString(v) {
			return fmt.Errorf("secrets.%s must be 1–256 printable characters without spaces", name)
		}
	}
	if s.PrivateKey != "" {
		if len(s.PrivateKey) > 16384 || !strings.HasPrefix(strings.TrimSpace(s.PrivateKey), "-----BEGIN ") ||
			strings.ContainsAny(s.PrivateKey, "\x00\\") {
			return errors.New("secrets.privateKey must be a PEM private key")
		}
	}
	return nil
}

// rcloneObscureKey is rclone's fixed key for "obscured" config values (fs/config/obscure): obscuring is only a
// format requirement of the sftp "pass" option, not protection — the config itself only ever lives in the tmpfs
// of the job container.
var rcloneObscureKey = []byte{
	0x9c, 0x93, 0x5b, 0x48, 0x73, 0x0a, 0x55, 0x4d,
	0x6b, 0xfd, 0x7c, 0x63, 0xc8, 0x86, 0xa9, 0x2b,
	0xd3, 0x90, 0x19, 0x8e, 0xb8, 0x12, 0x8a, 0xfb,
	0xf4, 0xde, 0x16, 0x2b, 0x8b, 0x95, 0xf6, 0x38,
}

func rcloneObscure(plain string) (string, error) {
	block, err := aes.NewCipher(rcloneObscureKey)
	if err != nil {
		return "", err
	}
	out := make([]byte, aes.BlockSize+len(plain))
	if _, err := rand.Read(out[:aes.BlockSize]); err != nil {
		return "", err
	}
	cipher.NewCTR(block, out[:aes.BlockSize]).XORKeyStream(out[aes.BlockSize:], []byte(plain))
	return base64.RawURLEncoding.EncodeToString(out), nil
}

// rcloneConfig renders the remote "offsite" and the remote root path; the returned literals are every
// secret-bearing string to redact.
func rcloneConfig(t offsiteTarget, sec offsiteSecrets) (conf []byte, root string, literals []string, err error) {
	var b strings.Builder
	b.WriteString("[offsite]\n")
	switch t.Kind {
	case "s3":
		if sec.AccessKeyID == "" || sec.SecretAccessKey == "" {
			return nil, "", nil, &jobs.CodedError{Code: "secrets_missing", Err: errors.New("an s3 target needs accessKeyId and secretAccessKey")}
		}
		endpoint := strings.TrimSuffix(t.Endpoint, "/")
		fmt.Fprintf(&b, "type = s3\nprovider = Other\nenv_auth = false\naccess_key_id = %s\nsecret_access_key = %s\nendpoint = %s\n",
			sec.AccessKeyID, sec.SecretAccessKey, endpoint)
		if t.Region != "" {
			fmt.Fprintf(&b, "region = %s\n", t.Region)
		}
		fmt.Fprintf(&b, "force_path_style = %v\nno_check_bucket = true\n", t.PathStyle)
		root = "offsite:" + t.Bucket
		if t.Prefix != "" {
			root += "/" + t.Prefix
		}
		literals = []string{sec.AccessKeyID, sec.SecretAccessKey}
	case "sftp":
		if sec.Password == "" && sec.PrivateKey == "" {
			return nil, "", nil, &jobs.CodedError{Code: "secrets_missing", Err: errors.New("an sftp target needs a password or a private key")}
		}
		// host_key_algorithms: only the pinned key's type is negotiated; otherwise the server may present another of
		// its keys first and the known_hosts check fails with "key mismatch" although the pinned key is right
		fmt.Fprintf(&b, "type = sftp\nhost = %s\nport = %d\nuser = %s\nknown_hosts_file = /tmp/known_hosts\nhost_key_algorithms = %s\nshell_type = none\nmd5sum_command = none\nsha1sum_command = none\n",
			t.Host, t.Port, t.Username, hostKeyAlgorithms(t.HostKey))
		if sec.Password != "" {
			ob, err := rcloneObscure(sec.Password)
			if err != nil {
				return nil, "", nil, err
			}
			fmt.Fprintf(&b, "pass = %s\n", ob)
			literals = append(literals, sec.Password, ob)
		}
		if sec.PrivateKey != "" {
			pem := strings.ReplaceAll(strings.ReplaceAll(strings.TrimSpace(sec.PrivateKey), "\r\n", "\n"), "\n", `\n`)
			fmt.Fprintf(&b, "key_pem = %s\n", pem)
			literals = append(literals, sec.PrivateKey, pem)
		}
		root = "offsite:" + t.Path
	}
	return []byte(b.String()), root, literals, nil
}

// hostKeyAlgorithms are the SSH host key algorithms that can verify the pinned key (RSA keys sign with SHA-2).
func hostKeyAlgorithms(hostKey string) string {
	typ, _, _ := strings.Cut(hostKey, " ")
	if typ == "ssh-rsa" {
		return "rsa-sha2-512 rsa-sha2-256 ssh-rsa"
	}
	return typ
}

// knownHostsLine pins the sftp server's host key.
func knownHostsLine(t offsiteTarget) string {
	if t.Kind != "sftp" {
		return ""
	}
	h := t.Host
	if t.Port != 22 {
		h = "[" + t.Host + "]:" + strconv.Itoa(t.Port)
	}
	return h + " " + t.HostKey
}

// describeRemote is the remote without credentials, for results and logs.
func describeRemote(t offsiteTarget) string {
	if t.Kind == "s3" {
		return strings.TrimRight("s3 "+t.Endpoint+" "+t.Bucket+"/"+t.Prefix, "/")
	}
	return fmt.Sprintf("sftp %s@%s:%d%s", t.Username, t.Host, t.Port, map[bool]string{true: "", false: "/"}[strings.HasPrefix(t.Path, "/")]+t.Path)
}

// rclonePrelude writes the config from stdin into the container's tmpfs; nothing else ever sees it.
const rclonePrelude = `set -eu; umask 077
cat > /tmp/rclone.conf
if [ -n "${KNOWN_HOSTS:-}" ]; then printf '%s\n' "$KNOWN_HOSTS" > /tmp/known_hosts; fi
export RCLONE_CONFIG=/tmp/rclone.conf HOME=/tmp
rc() { rclone --config /tmp/rclone.conf --contimeout 30s --timeout 5m --retries 3 --low-level-retries 5 --stats 0 "$@"; }
`

// rclone runs one rclone script in a job container on the egress network (uid 70, read-only backups).
func (s *Service) rclone(ctx context.Context, jc *jobs.JobContext, step, script string, conf []byte, env ...string) ([]string, error) {
	var out []string
	sp := s.toolSpec(pgUser, s.Cfg.EgressNetwork, rclonePrelude+script, mountOf(s.Cfg.BackupsMount, "/backup", true))
	sp.Env = append(env, s.proxyEnv()...)
	err := s.runTool(ctx, jc, step, sp, &out, conf)
	return out, err
}

func (s *Service) runOffsite(ctx context.Context, jc *jobs.JobContext) (any, error) {
	var p offsiteParams
	_ = jc.Params(&p)
	var sec offsiteSecrets
	if err := jc.Secrets(&sec); err != nil {
		return nil, &jobs.CodedError{Code: "secrets_missing", Err: errors.New("the target credentials are not available (the agent never stores them; submit the job again)")}
	}
	if s.BackupImage() == "" {
		return nil, &jobs.CodedError{Code: "not_configured", Err: errors.New("ULTRA_BACKUP_IMAGE is not set")}
	}
	conf, root, literals, err := rcloneConfig(p.Target, sec)
	if err != nil {
		return nil, err
	}
	jc.Redact(literals...)
	start := s.Now()
	remote := describeRemote(p.Target)
	env := []string{"KNOWN_HOSTS=" + knownHostsLine(p.Target), "ROOT=" + root}
	if p.Mode == "test" {
		token := make([]byte, 16)
		_, _ = rand.Read(token)
		want := hex.EncodeToString(token)
		name := ".rdlultra-write-test-" + want[:12]
		err := jc.Step("test", func(ctx context.Context) error {
			out, err := s.rclone(ctx, jc, "test", `printf '%s' "$TOKEN" | rc rcat "$ROOT/$NAME"
echo "read=$(rc cat "$ROOT/$NAME")"
rc deletefile "$ROOT/$NAME"
echo "deleted=1"`, conf, append(env, "TOKEN="+want, "NAME="+name)...)
			if err != nil {
				return &jobs.CodedError{Code: "offsite_failed", Err: fmt.Errorf("write-read test against %s failed: %v", remote, err)}
			}
			kv := keyValues(out)
			if kv["read"] != want {
				return &jobs.CodedError{Code: "offsite_failed", Err: fmt.Errorf("write-read test against %s read back different content", remote)}
			}
			if kv["deleted"] != "1" {
				return &jobs.CodedError{Code: "offsite_failed", Err: errors.New("the test object could not be deleted")}
			}
			jc.Logf("info", "write-read test against %s passed", remote)
			return nil
		})
		return map[string]any{"mode": "test", "remote": remote, "passed": err == nil, "durationSeconds": int(s.Now().Sub(start).Seconds())}, err
	}

	id, err := s.resolveBackupID(p.Backup)
	if err != nil {
		return nil, err
	}
	var rep *VerifyReport
	if err := jc.Step("verify", func(ctx context.Context) error {
		rep = VerifyManifest(filepath.Join(s.Cfg.BackupsDir(), "base", id), s.readHMACKey())
		if rep.Status != "valid" {
			return &jobs.CodedError{Code: "backup_invalid", Err: fmt.Errorf("backup %s does not verify: %s", id, strings.Join(rep.Problems, "; "))}
		}
		if rep.Encryption == "none" {
			return &jobs.CodedError{Code: "backup_invalid", Err: fmt.Errorf("backup %s is not encrypted; only encrypted backups leave the server", id)}
		}
		jc.Logf("info", "backup %s verified: %d files, %d bytes, %s", id, rep.Files, rep.SizeBytes, rep.Encryption)
		return nil
	}); err != nil {
		return nil, err
	}
	env = append(env, "BACKUP_ID="+id)
	if err := jc.Step("copy", func(ctx context.Context) error {
		_, err := s.rclone(ctx, jc, "copy", `rc copy --no-traverse "/backup/base/$BACKUP_ID" "$ROOT/base/$BACKUP_ID"
rc check --one-way "/backup/base/$BACKUP_ID" "$ROOT/base/$BACKUP_ID"
echo "checked=1"`, conf, env...)
		if err != nil {
			return &jobs.CodedError{Code: "offsite_failed", Err: fmt.Errorf("copy of %s to %s failed: %v", id, remote, err)}
		}
		jc.Logf("info", "backup %s copied to %s and checked", id, remote)
		return nil
	}); err != nil {
		return nil, err
	}
	deleted := []string{}
	if p.RetentionDays > 0 {
		if err := jc.Step("retention", func(ctx context.Context) error {
			out, err := s.rclone(ctx, jc, "list", `rc lsf --dirs-only "$ROOT/base/" | sed 's,/$,,;s,^,dir=,'`, conf, env...)
			if err != nil {
				return &jobs.CodedError{Code: "offsite_failed", Err: fmt.Errorf("listing %s failed: %v", remote, err)}
			}
			old := offsiteExpired(out, id, s.Now(), p.RetentionDays)
			if len(old) == 0 {
				jc.Logf("info", "remote retention (%d days): nothing to delete", p.RetentionDays)
				return nil
			}
			if _, err := s.rclone(ctx, jc, "purge", `for d in $EXPIRED; do rc purge "$ROOT/base/$d"; echo "purged=$d"; done`, conf,
				append(env, "EXPIRED="+strings.Join(old, " "))...); err != nil {
				return &jobs.CodedError{Code: "offsite_failed", Err: fmt.Errorf("remote retention on %s failed: %v", remote, err)}
			}
			deleted = old
			jc.Logf("info", "remote retention (%d days): deleted %s", p.RetentionDays, strings.Join(old, ", "))
			return nil
		}); err != nil {
			return nil, err
		}
	}
	return map[string]any{
		"mode": "copy", "backup": id, "remote": remote, "files": rep.Files, "bytes": rep.SizeBytes,
		"retentionDeleted": deleted, "durationSeconds": int(s.Now().Sub(start).Seconds()),
	}, nil
}

// offsiteExpired returns the remote backup ids (lines "dir=<id>") older than retentionDays, never the one just
// copied and never the newest remaining one.
func offsiteExpired(lines []string, keep string, now time.Time, retentionDays int) []string {
	var ids []string
	for _, l := range lines {
		if d, ok := strings.CutPrefix(strings.TrimSpace(l), "dir="); ok && ValidBackupID(d) {
			ids = append(ids, d)
		}
	}
	sort.Strings(ids)
	cutoff := now.UTC().Add(-time.Duration(retentionDays) * 24 * time.Hour)
	var old []string
	for i, d := range ids {
		t, _ := time.Parse("20060102T150405Z", d)
		if d == keep || i == len(ids)-1 || !t.Before(cutoff) {
			continue
		}
		old = append(old, d)
	}
	return old
}
