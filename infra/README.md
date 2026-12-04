# RDL Ultra — Operations

Plan: [docs/spec/kurulum-yonetimi.md](../docs/spec/kurulum-yonetimi.md) · agent protocol: [docs/spec/agent-protocol.md](../docs/spec/agent-protocol.md) · agent source: [agent/](../agent/)

| Path | Purpose |
|---|---|
| `install/install.sh` | One-command installer (O2): preflight (✓/⚠/✗), Docker Engine from Docker's apt repo, unattended security updates, `/opt/rdlultra`, bootstrap secrets, signed release manifest + image signature verification (cosign), digest-pinned config, stack start, health wait, setup URL + one-time token. Idempotent; `--dry-run` changes nothing |
| `install/uninstall.sh` | Removes only labelled RDL Ultra containers/networks; keeps volumes, backups, secrets and config unless `--purge-*` (each with its own typed confirmation). Never prunes |
| `install/tests/installer-test.sh` | Installer tests without a Docker daemon (run in an Ubuntu 24.04 container) |
| `compose.prod.yaml` | Stack template: PostgreSQL 17 (WAL archiving), Valkey (password), SeaweedFS S3 (credentials), API, web, Caddy, backup scheduler, **ultra-agent**, **docker-socket-proxy**. Every service: `cap_drop: ALL`, `no-new-privileges`, read-only root fs, memory/CPU limits, secrets as read-only files |
| `prod.env.example` | Reference for the rendered `/opt/rdlultra/config/ultra.env` (no secrets; images by digest) |
| `caddy/Caddyfile`, `caddy/maintenance/` | TLS (ACME or `internal`), client `Forwarded`/`X-Forwarded-*` stripped, `/api/*` → API, `/oai`, actuator hidden, maintenance 503 page switched by a flag file (no reload) |
| `socket-proxy/haproxy.cfg.template` | Method + path allow-list for the agent's Docker access; `exec`, volumes, networks, system, build … → 403; container create only as `rdlultra-job-*` without privileged options |
| `docker/{api,web,agent,backup}.Dockerfile` | Images (build context = repository root). `agent` = static Go binary on scratch + CA roots (< 20 MB) + the deployment templates; `backup` = postgres tools + age + openssl |
| `backup/` | `backup.sh` (base backup + logical dump + objects, **age-encrypted**, manifest + HMAC), `backup-cron.sh`, `restore.sh` (PITR), `drill.sh`, `lib.sh` — the K33 fallback path; the agent's `backup.run` uses the same `backup.sh` |
| `upgrade/upgrade.sh` | N-1 → N upgrade fallback (O5 moves it into the agent) |

## Install (production)

```bash
curl -fsSLo install.sh https://get.<distribution-domain>/install.sh && sha256sum -c install.sh.sha256
sudo bash install.sh --dry-run --domain arastirma.example.edu.tr --email bilgiislem@example.edu.tr   # checks only
sudo bash install.sh --domain arastirma.example.edu.tr --email bilgiislem@example.edu.tr
```

Other options: `--http-proxy URL`, `--channel stable|lts`, `--version X.Y.Z`, `--registry mirror/path`,
`--cosign-key FILE` (until the release key is embedded), `--release-manifest FILE` (local signed manifest),
`--offline-bundle bundle.tar` (air-gapped: `release.json` + `.sigstore.json` + `images.tar` + cosign binary; every
loaded image id is checked against the signed manifest), `--restore package` (validated; restore itself lands in O7).

What ends up on the host:

```
/opt/rdlultra/
  secrets/            root 0700 — kek.b64, db_password, valkey_password, s3_*, agent_hmac.key, setup_token,
                      backup_hmac.key, backup_identity.txt (age), backup_recipients.txt, public_internal_token (web→API visitor-IP hint;
                      installations from before 2026-12-04 get it by re-running install.sh, which is idempotent)
    runtime/<svc>/    0500 dirs / 0400 files owned by each service's uid, mounted read-only at /run/secrets/ultra
  config/             compose.yaml, ultra.env (digest-pinned images), caddy/, socket-proxy/, backup/, upgrade/,
                      installation-id, cosign.pub, install-state
  backups/            postgres uid, 0750 (group 70 = read-only status for the API); base/ and wal/ 0770:
                      WAL archived by postgres (uid 70), backups written by uid 0/gid 70 without capabilities
  agent/              root 0700 — job state, artifacts, run/ultra.sock (host CLI)
  bin/cosign          pinned cosign binary (sha256 checked)
/usr/local/bin/ultra  host CLI (same binary as the agent)
```

**Store `secrets/kek.b64` and `secrets/backup_identity.txt` off the server.** Without the KEK sealed audit data is
unreadable; without the backup identity no backup can be restored.

The API reads its secrets as a Spring config tree (`SPRING_CONFIG_IMPORT=configtree:/run/secrets/ultra/`; file
name = property: `DB_PASSWORD`, `APP_KEK_BASE64`, `APP_SETUP_TOKEN`, `spring.data.redis.password`,
`ULTRA_AGENT_HMAC_KEY`) and finds the agent at `ULTRA_AGENT_URL=http://ultra-agent:7701`.

### Development build of the images

```bash
docker build -f infra/docker/api.Dockerfile    -t ghcr.io/rdlultra/api:0.2.0 .
docker build -f infra/docker/web.Dockerfile    -t ghcr.io/rdlultra/web:0.2.0 .
docker build -f infra/docker/agent.Dockerfile  --build-arg VERSION=0.2.0 -t ghcr.io/rdlultra/agent:0.2.0 .
docker build -f infra/docker/backup.Dockerfile -t ghcr.io/rdlultra/backup:0.2.0 .
```

A real installation needs these pushed, signed (`cosign sign --key …`) and listed by digest in a signed release
manifest (`cosign sign-blob --bundle release.json.sigstore.json release.json`); see `install/tests/installer-test.sh`
for the manifest format.

## Host agent and CLI

`ultra-agent` performs the privileged operations for the admin panel (closed operation list, HMAC-signed requests,
jobs that survive API restarts, one destructive job at a time). It reaches Docker only through
`docker-socket-proxy`. On the host, `ultra` talks to the same agent over a root-only socket (break-glass, recorded
as source `cli`):

```bash
ultra status
ultra logs api -n 200 -f          # redacted
ultra restart api -r "reason"
ultra maintenance on -r "planned DB work"
ultra backup -r "before upgrade"  # verified (manifest + HMAC + pg_restore --list)
ultra backups
ultra diag -o ultra-diag.zip      # redacted bundle for support
```

## Backups and recovery objectives

- **RPO ≤ 15 min:** WAL segments are archived to `backups/wal` at least every 5 minutes (`archive_timeout=300`).
- **Full backup** nightly at `BACKUP_AT` (UTC) by the `backup` service and on demand via the agent: physical base
  backup (PITR anchor), logical dump, object store, `MANIFEST.sha256` + `MANIFEST.sha256.hmac`.
- **Encryption is mandatory:** every artefact is encrypted with [age](https://age-encryption.org) (X25519 +
  ChaCha20-Poly1305, authenticated) to `backup_recipients.txt`; the backup container holds only the public
  recipient, never the identity. The manifest is authenticated with HMAC-SHA256. `backup.sh` refuses to run
  without both (development override: `BACKUP_ALLOW_PLAINTEXT=1`). Old AES-256-CBC (`*.enc`) backups remain
  readable by `restore.sh`/`drill.sh` with `BACKUP_PASSPHRASE`.
- A run that does not complete leaves `base/<TS>/FAILED`; the agent lists a backup as `valid` only after its
  verification (`backup.verify`).
- Copy `backups/` off-site (rsync/rclone). It is encrypted except the WAL archive (see "Not yet verified").
- **KVKK:** an erased person's data remains in backups at most `BACKUP_RETENTION_DAYS` days; state this period in the
  institution's privacy notice.

Restore to a point in time (destructive; the current volume is kept under a new name; decryption is streamed
straight into the volume, no plaintext file is written):

```bash
sudo /opt/rdlultra/config/backup/restore.sh latest "2026-11-05 14:30:00+00"
```

Quarterly drill (does not touch production; prints counts, schema version and RTO):

```bash
sudo /opt/rdlultra/config/backup/drill.sh
```

## Monitoring

- Admin UI backup status reads `backups/` mounted read-only at `/backups` in the API container.
- Prometheus: scrape `http://api:8080/actuator/prometheus` inside the Docker network with `Authorization: Bearer $METRICS_TOKEN`. Caddy never exposes `/actuator`.
- Logs are JSON on stdout with e-mail and 11-digit number masking; the agent additionally redacts every log line it serves.

## Upgrades

Phase O5 moves upgrades into the agent (signed manifest, rehearsal, health gate, automatic rollback). Fallback:

```bash
NEW_API_IMAGE=ghcr.io/rdlultra/api@sha256:… NEW_WEB_IMAGE=ghcr.io/rdlultra/web@sha256:… \
  sudo /opt/rdlultra/config/upgrade/upgrade.sh 0.3.0 --dry-run
```

## Uninstall

```bash
sudo bash install/uninstall.sh            # containers + networks only; data, backups, secrets kept
sudo bash install/uninstall.sh --purge-data --purge-secrets --purge-backups   # each asks for its own phrase
```

## Verified end to end (2026-12-04)

On Docker Desktop (Windows) with a privileged Ubuntu 24.04 container running Docker Engine 29 as the "server":
locally built images pushed to a throw-away `registry:2`, signed with a throw-away cosign key (no transparency log),
signed `release.json`, amd64 offline bundle with the pinned cosign binary, then `install.sh --offline-bundle` (dry run,
install, idempotent re-runs, re-install after `uninstall.sh`). Checked on that stack: all services healthy with a
read-only root filesystem and `cap_drop: ALL`; setup + catalogue (82 types) + MFA enrolment over HTTPS (internal CA);
public pages, `/oai`, sitemap, robots; SSE log streams through Caddy (events arrive as they happen, not compressed);
ops panel API against the real agent (status, services, restart allow-list, maintenance on/off, diagnostic bundle,
heartbeat preview, `lock_held` with the holder's name, `lock_not_held`); `backup.run` + `backup.verify`; `drill.sh`;
`restore.sh` to a point in time between two writes; `upgrade.sh --dry-run`; `uninstall.sh` (keeps volumes, backups,
secrets, config; refuses purges without the typed phrase). Offline installs run images by image id; compose handles that.

## Not yet verified

- A full install on a real Ubuntu 24.04 VM with systemd (Docker installed by install.sh from Docker's apt repository,
  unattended-upgrades, NTP check), with a real domain and Let's Encrypt, and on arm64.
- A signed release from CI (`release.yml`) with the transparency log, pulled from GHCR (online install path).
- `upgrade.sh` without `--dry-run` (health gate and automatic rollback), and a real N-1 → N migration.
- The archived WAL segments (`backups/wal`) are not encrypted at rest yet (PostgreSQL's `archive_command` runs in
  the stock postgres image). O4: archive through `age` in the backup image.
