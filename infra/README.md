# RDL Ultra — Operations

Plan: [docs/spec/kurulum-yonetimi.md](../docs/spec/kurulum-yonetimi.md) · agent protocol: [docs/spec/agent-protocol.md](../docs/spec/agent-protocol.md) · agent source: [agent/](../agent/)

| Path | Purpose |
|---|---|
| `install/install.sh` | One-command installer (O2): preflight (✓/⚠/✗), Docker Engine from Docker's apt repo, unattended security updates, `/opt/rdlultra`, bootstrap secrets, signed release manifest + image signature verification (cosign), digest-pinned config, stack start, health wait, setup URL + one-time token. Idempotent; `--dry-run` changes nothing |
| `install/uninstall.sh` | Removes only labelled RDL Ultra containers/networks; keeps volumes, backups, secrets and config unless `--purge-*` (each with its own typed confirmation). Never prunes |
| `install/tests/installer-test.sh` | Installer tests without a Docker daemon (run in an Ubuntu 24.04 container) |
| `compose.prod.yaml` | Stack template: PostgreSQL 17 (WAL archiving), Valkey (password), SeaweedFS S3 (credentials), API, web, Caddy, backup scheduler, **ultra-agent**, **docker-socket-proxy**. Every service: `cap_drop: ALL`, `no-new-privileges`, read-only root fs, memory/CPU limits, secrets as read-only files |
| `prod.env.example` | Reference for the rendered `/opt/rdlultra/config/ultra.env` (no secrets; images by digest) |
| `caddy/Caddyfile.tmpl`, `config/settings.env.tmpl`, `caddy/maintenance/` | **Templates**, not files to copy: the agent renders `config/caddy/Caddyfile` and the settings keys of `ultra.env` from the infrastructure settings (`ultra config bootstrap` at install time, `config.apply` from the panel, the update swap). TLS `acme` / `internal` / `external`, client `Forwarded`/`X-Forwarded-*` stripped, `/api/*` → API, `/oai`, actuator hidden, maintenance 503 page switched by a flag file (no reload) |
| `socket-proxy/haproxy.cfg.template` | Method + path allow-list for the agent's Docker access; `exec`, volumes, networks, system, build … → 403; container create only as `rdlultra-job-*` without privileged options |
| `docker/{api,web,agent,backup}.Dockerfile` | Images (build context = repository root). `agent` = static Go binary on scratch + CA roots (< 20 MB) + the deployment templates; `backup` = postgres tools (same digest as the stack's postgres) + age + openssl + rclone (pinned version, sha256-checked) |
| `backup/` | `backup.sh` (base backup + logical dump + objects, **age-encrypted**, manifest + HMAC), `backup-cron.sh`, `restore.sh` (PITR), `drill.sh`, `lib.sh` — the K33 fallback path; the agent's `backup.run` uses the same `backup.sh` |
| `upgrade/upgrade.sh` | N-1 → N upgrade, break-glass only (K33); the panel updates through the agent (O5) |

## Install (production)

```bash
curl -fsSLo install.sh https://get.<distribution-domain>/install.sh && sha256sum -c install.sh.sha256
sudo bash install.sh --dry-run --domain arastirma.example.edu.tr --email bilgiislem@example.edu.tr   # checks only
sudo bash install.sh --domain arastirma.example.edu.tr --email bilgiislem@example.edu.tr
```

Other options: `--http-proxy URL`, `--channel stable|lts`, `--version X.Y.Z`, `--registry mirror/path`,
`--cosign-key FILE` (until the release key is embedded), `--release-manifest FILE` (local signed manifest),
`--offline-bundle bundle.tar` (air-gapped: `release.json` + `.sigstore.json` + `images.tar` + cosign binary; every
loaded image id is checked against the signed manifest), `--restore paket.ultra` (move an installation here, see
"Moving to a new server" below; `--passphrase-file FILE` / `--passphrase-stdin`).

What ends up on the host:

```
/opt/rdlultra/
  secrets/            root 0700 — kek.b64, db_password, valkey_password, s3_*, agent_hmac.key, setup_token,
                      backup_hmac.key, backup_identity.txt (age), backup_recipients.txt, public_internal_token (web→API visitor-IP hint;
                      installations from before 2026-12-04 get it by re-running install.sh, which is idempotent);
                      O6: kek_history.json (retired KEKs, sealed with the current KEK — keep it with kek.b64),
                      kek.next.b64 / agent_hmac.next.key / db_password.next only while a rotation runs,
                      certs/<sha256>/ (uploaded certificates: chain.pem, key.pem 0600, meta.json; 5 newest + the one in use)
    runtime/<svc>/    0500 dirs / 0400 files owned by each service's uid, mounted read-only at /run/secrets/ultra
                      (files rewritten by a rotation are root-owned 0444; the directory gates access)
  config/             compose.yaml, ultra.env (digest-pinned images + rendered settings keys), caddy/Caddyfile (rendered),
                      settings.json (installed infrastructure settings: version, source, document), socket-proxy/,
                      backup/, upgrade/, installation-id, cosign.pub, install-state
  backups/            postgres uid, 0750 (group 70 = read-only status for the API); base/ and wal/ 0770:
                      WAL archived by postgres (uid 70), backups written by uid 0/gid 70 without capabilities
  agent/              root 0700 — job state, artifacts, run/ultra.sock (host CLI)
docker volume <project>_erasureledger   KVKK erasure ledger of the API (uid 10001, 0700) — deliberately outside the
                      database and outside every backup; keep it when restoring
  bin/cosign          pinned cosign binary (sha256 checked)
/usr/local/bin/ultra  host CLI (same binary as the agent)
```

**Store `secrets/kek.b64`, `secrets/kek_history.json` and `secrets/backup_identity.txt` off the server** (again after
every KEK rotation). Without the KEK sealed audit data is unreadable; a backup from before a KEK rotation needs the
retired key from `kek_history.json`; without the backup identity no backup can be restored.

The API reads its secrets as a Spring config tree (`SPRING_CONFIG_IMPORT=configtree:/run/secrets/ultra/`; file
name = property: `DB_PASSWORD`, `APP_KEK_BASE64`, `APP_SETUP_TOKEN`, `spring.data.redis.password`,
`ULTRA_AGENT_HMAC_KEY`; during rotations also `APP_KEK_NEXT_BASE64`, `ULTRA_AGENT_HMAC_KEY_NEXT`, and `APP_KEK_HISTORY`
once a KEK was rotated) and finds the agent at `ULTRA_AGENT_URL=http://ultra-agent:7701`. The KEK and agent key files
are re-read while the API runs (`APP_KEK_DIR` / `ULTRA_AGENT_KEY_DIR`, default `/run/secrets/ultra`), so rotations need
no API restart; the database password rotation restarts the API itself.

### Certificates and secret rotation (O6, kurulum-yonetimi §5.3–5.4)

- **Own certificate** (`tls.mode: custom`): panel Sistem → Sertifikalar → upload chain + key (+ the private CA root if
  the issuing CA is not publicly trusted) → the agent validates (`key_mismatch`, `cert_expired`, `san_mismatch`, …) and
  stages it under `secrets/certs/` → apply the custom mode in Sistem → Yapılandırma. Caddy reads
  `config/caddy/tls/custom.crt` / `custom.key` (0600); a certificate clients cannot verify fails the health gate and the
  previous configuration comes back automatically. The key never enters the database, logs or exports.
- **Expiry**: checked daily; operators are notified 30/14/7/1 days before (ACME and custom modes) and when ACME renewal
  is overdue.
- **Rotations** (Sistem → Sırlar, MFA + reason): database password (api restarts, automatic revert on failure), agent
  key (two-key overlap, survives an agent restart), KEK (four-eyes + `ANAHTARI YENİLE <short name>`, needs a valid
  backup from the last 26 h; every sealed value is re-sealed, the erasure ledger re-chained, the old KEK retired into
  `kek_history.json`). SMTP password and MAW key are changed by saving the application settings.
- **Re-running `install.sh`** projects the rotation files that exist (`APP_KEK_HISTORY`, and a staged
  `APP_KEK_NEXT_BASE64` / `ULTRA_AGENT_HMAC_KEY_NEXT` mid-rotation); it never generates or replaces a rotated secret.
- **Verified** on a real stack installed with `install.sh` (nested-Docker lab, 2026-12-05):
  - custom certificate upload, apply and automatic rollback;
  - the expiry notification;
  - DB rotation, including the revert after a forced health-gate failure;
  - agent-key rotation with an agent restart mid-way;
  - two consecutive KEK rotations, with an agent restart during the re-seal;
  - restoring a backup taken two KEKs earlier: the erasure-ledger replay and the sweep to the current KEK both
    worked.

  Evidence: `docs/spec/kurulum-yonetimi.md` §11.
- The agent's `config.apply` snapshots (`agent/state/config/<job>/before/`) also hold a copy of
  `caddy/tls/custom.key`. These snapshots are root-only, but they are not pruned yet: treat that directory like
  `secrets/`.

### Where settings live (O3, kurulum-yonetimi §3)

| Class | Home | Changed by |
|---|---|---|
| Bootstrap secrets (KEK, DB/Valkey/S3 passwords, agent key, setup token, backup keys) | `/opt/rdlultra/secrets` | installer (generated once); rotation in O6 |
| Bootstrap values (image digests, version, project, release URL) | `config/ultra.env` (top part) | installer / update |
| Infrastructure settings (domain, extra names, IP access, TLS mode, ACME e-mail/CA, trusted proxies, outbound proxy, nightly backup time + retention, resource limits) | database `ops_setting` (versioned, audited); rendered to `caddy/Caddyfile`, the settings keys of `ultra.env` and `settings.json` | panel Sistem → Yapılandırma (`config.render` preview → `config.apply` with health gate and automatic rollback); first values from `install.sh --domain/--email/--http-proxy` |
| Offsite backup target | database `ops_backup_settings` (credentials KEK-sealed) | panel Sistem → Yedekler / setup wizard |
| Application settings (SMTP incl. password, MAW URL + key, public base URL, session idle timeout, MFA policy) | database `app_setting` (+ history; secrets KEK-sealed) | panel Sistem → Yapılandırma; effective immediately, no restart |
| Fleet heartbeat decision (K28, O8) | `fleet.heartbeat` in the versioned infrastructure settings (`ops_setting` → `settings.json`) | panel Sistem → Filo bildirimi (MFA, reason, audited); every other settings change carries it forward unchanged |
| Fleet heartbeat endpoint / interval | `ULTRA_HEARTBEAT_URL` (default `https://fleet.rdlultra.net/v1/heartbeat`), `ULTRA_HEARTBEAT_INTERVAL` (default `24h`) in `ultra.env` | host only (not a panel setting) |

No setting lives in two places. `SMTP_*`, `MAIL_FROM`, `MAW_BASE_URL`/`MAW_API_KEY`, `PUBLIC_BASE_URL`,
`MFA_POLICY` and `SESSION_TIMEOUT` are read **once**, when the database has no value yet (first start, `.env.local`
in development); afterwards the database wins and later environment values are ignored (logged at start-up).
`install.sh` writes only bootstrap values; re-running it keeps the rendered settings keys and never overrides
`settings.json` (`--domain` on a re-run is ignored with a warning).

### Development build of the images

```bash
docker build -f infra/docker/api.Dockerfile    -t ghcr.io/rdlultra/api:0.2.0 .
docker build -f infra/docker/web.Dockerfile    -t ghcr.io/rdlultra/web:0.2.0 .
docker build -f infra/docker/agent.Dockerfile  --build-arg VERSION=0.2.0 -t ghcr.io/rdlultra/agent:0.2.0 .
docker build -f infra/docker/backup.Dockerfile -t ghcr.io/rdlultra/backup:0.2.0 .
docker build -f infra/docker/migrate.Dockerfile -t ghcr.io/rdlultra/migrate:0.2.0 .   # rdl-sis migration tool (O9)
# vendor side only, never part of an installation: the fleet board (O8, fleet/README.md)
docker build -f infra/docker/fleet.Dockerfile --build-arg VERSION=0.2.0 -t ghcr.io/rdlultra/fleet:0.2.0 .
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
ultra diag -o ultra-diag.zip      # strictly redacted bundle for support (no secrets, e-mail addresses or names)
ultra restore latest --time 2026-11-05T14:30:00Z -r "wrong bulk delete"   # PITR; works while api/web are down
ultra update --version 1.4.0 -r "planned update"; ultra rollback -r "regression"
ultra audit                       # hardening audit incl. host facts (sshd, firewall, NTP, listening ports)
ultra admin reset-mfa yonetici@example.edu.tr -r "lost phone"   # break-glass: prints a one-time enrolment token
ultra export-migration -o paket.ultra -r "moving to new hardware"
ultra config show; ultra config apply settings.json -r "reason"
```

Every command needs root. Destructive commands ask for a typed confirmation (`--yes` for scripts). Operations that
are four-eyes in the panel (restore, rollback, migration export) run from the CLI as **break-glass** — accepted only
on the local socket and recorded as such. `ultra admin reset-mfa` writes the audit event `ops.break_glass.mfa_reset`
and an `ops_break_glass` row in the same transaction; the API then notifies the other operators.

**Hardening audit** (Sistem → Sertleştirme; daily; `ultra audit`): pass/warn/fail per check with a remediation —
file modes, published and listening ports, socket-proxy policy, container hardening, image digests + signature, TLS
and HSTS, backup age / drill / offsite, KEK history and its off-server copy (acknowledged by an administrator), MFA,
setup token, kept volumes, key and password copies in snapshots (pruned by the audit), clock, disk, agent version,
pending host actions, SSH and firewall. New failures are notified to every operator.

### Moving to a new server (O7, kurulum-yonetimi §8)

1. Old server: Sistem → Taşınma (four-eyes, passphrase of at least 12 characters) or `sudo ultra export-migration -o
   paket.ultra -r "reason"`. The package holds a fresh full backup, the settings, every key (KEK + history, backup
   identity, agent key, passwords), the certificates and the erasure ledger; the keys are encrypted with the
   passphrase and the manifest is HMAC-signed. Keep the passphrase apart from the file.
2. New server (fresh): `sudo bash install.sh --restore paket.ultra [--domain new.name.example.edu.tr]`. The installer
   installs the package's release (or `--version` of the same major version, not older), verifies the package with
   the passphrase (wrong passphrase, a modified or damaged file and a cross-major version are refused with exit
   code 5 before anything is written), places the secrets and `settings.json`, renders the configuration, starts the stack and restores the
   database and the erasure ledger (`ultra migration import`), then takes this server's first full backup (the
   import cleared the WAL archive; point-in-time recovery starts there). Re-running continues where it stopped.
3. Shut the old server down, point DNS to the new one, check Sistem → Sertleştirme, delete the package file.

### Importing an rdl-sis installation (O9, kurulum-yonetimi §5.8, goc.md §9)

Sistem → İçe aktarma runs the migration tool (`MIGRATE_IMAGE` in `ultra.env`, signed and digest-pinned like every
other image of the release; the agent gets it as `ULTRA_MIGRATE_IMAGE`) in one-off job containers. Give it either a
read-only PostgreSQL login to the old rdl-sis database (reachable from this server over the egress network; TLS
`verify-full` with the CA when it crosses an untrusted network) or upload a `pg_dump` (custom, tar or plain SQL,
uncompressed). Nothing is ever written to the rdl-sis database: the connection test proves the session is read-only,
the tool reads it once into an encrypted snapshot under `/opt/rdlultra/import/<session>/`, and the rdl-sis password
is deleted as soon as the snapshot exists. The plan (dry run, rolled back), code-mapping decisions, the four-eyes
approval, the pre-migration backup, maintenance mode, the migration job, the report and the rollback (restore of the
pre-migration backup to the end of that backup — `targetTime`, so the migration's WAL is not replayed — four-eyes)
all happen in the panel. Close the session afterwards: it deletes the snapshot key
and the session directory. A dedicated role is the safest source login:

```sql
CREATE ROLE rdl_ro LOGIN PASSWORD '…' NOSUPERUSER NOCREATEDB NOCREATEROLE;
ALTER ROLE rdl_ro SET default_transaction_read_only = on;
GRANT CONNECT ON DATABASE rdlsis TO rdl_ro;
GRANT USAGE ON SCHEMA public TO rdl_ro;
GRANT SELECT ON ALL TABLES IN SCHEMA public TO rdl_ro;
```

**Verified** on a stack installed with `install.sh` from a signed lab release that includes the `migrate` image
(nested-Docker lab, 2026-12-05): source test (read-only proof, superuser warning, wrong password), snapshot, plan with
code-map gaps resolved to UNEXPLAINED = 0, four-eyes approval, migration with an agent restart during the tool run and
an API restart during the continuation, report counts equal to the source, legacy 308 redirects, MAW baseline,
idempotent re-run (no writes; an Ultra edit kept as CONFLICT), upload of a `pg_dump`, rollback to the pre-migration
point, and no source password in the database, logs or files (kurulum-yonetimi §11).

### Fleet heartbeat (O8, kurulum-yonetimi §9, agent-protocol §5.11)

Once a day the agent sends the vendor's fleet board a small signed status document (K28 option B: on by default,
the board only looks; it has no way to act on the installation). Sistem → Filo bildirimi shows **the exact bytes**
that are sent, the last attempt (time, result, HTTP status) and the switch. What is sent: release version, agent
version, channel and whether an update is pending; the state of the seven services; TLS mode and certificate days
left; age of the last valid backup and of the last restore drill, whether an offsite copy exists; disk usage percent;
settings version; hardening pass/warn/fail counts; whether an rdl-sis import session is open; a random installation
id and the send time. Nothing else — no domain, IP, host or institution name, e-mail address, person or user count,
path or error text; the schema (`agent/internal/heartbeat/schema/heartbeat.v1.json`) allows only enumerations,
bounded integers and three fixed formats, and the agent refuses to send anything that does not match it.

* Requests are signed with a per-installation ed25519 key (`secrets/fleet_ed25519.key`, 0600; carried by the
  migration package, so a moved installation keeps its identity). The board pins the key on first contact.
* The request leaves through a one-off container on the egress network and uses the outbound proxy of the settings
  (`proxy.httpProxy`). Failures are silent and retried with backoff; nothing in the panel turns red.
* Switching it off is a settings version (`config.apply`, MFA, written reason, audit `ops.heartbeat.disabled`); the
  agent stops at once. Root on the host can also create `config/heartbeat.disabled` (state `host_disabled`).
* Endpoint: `ULTRA_HEARTBEAT_URL` in `ultra.env` (https only; `ULTRA_HEARTBEAT_ALLOW_HTTP=true` for test boards).
  It is shown read-only in the panel: an admin session must not be able to redirect the payload.

**Verified** on a stack installed with `install.sh` from a signed lab release, with the board in a container and an
outbound proxy (nested-Docker lab, 2026-12-05): first send fails silently while the board is only reachable through
the proxy, succeeds 40 s after the proxy is set in the settings; the panel's last payload is byte-equal to what the
board stored; no domain, IP, e-mail, institution or person name in the board's data or logs; switching off is audited
and stops all sends, switching on resumes them; unsigned, foreign-key, tampered, stale, extra-field and
non-canonical heartbeats are rejected by the board (kurulum-yonetimi §11).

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
- **Offsite copy** (panel → Sistem → Yedekler → Uzak kopya): S3-compatible or SFTP target, nightly after the backup
  (API scheduler, every 15 min checks for a valid backup without a copy) and on demand, with a write-read test and
  retention on the remote (default 90 days). Credentials are sealed with the KEK in the database, never shown again
  and reach the agent only inside the signed job submission; rclone gets its configuration over stdin. SFTP needs the
  server's host key (pinned). Only the encrypted base backups are copied — the WAL archive is not (it is not encrypted
  yet, see "Not yet verified"). The copy job's network is `ULTRA_EGRESS_NETWORK` (default `bridge`).
- **Download** (panel): a one-time link valid for 15 minutes, bound to the administrator who asked for it (MFA +
  reason, audited); it streams the still-encrypted backup as a tar. Decrypting needs `backup_identity.txt`.
- **KVKK:** an erased person's data remains in backups at most `BACKUP_RETENTION_DAYS` days; state this period in the
  institution's privacy notice.

**Restore to a point in time — panel (normal path, O4):** Sistem → Yedekler → Geri yükle. Choose the backup and
optionally a time between the end of that backup and the newest archived WAL, type the confirmation phrase
(`GERİ YÜKLE <kısa ad>` / `RESTORE <short name>` / `BƏRPA ET <qısa ad>`); a second administrator approves with MFA
(K30; single-administrator institutions: single approval, audited). The agent job: maintenance page → stop →
**copy** the current data into `<project>_pgdata_before_restore_<ts>` (and s3data) → stream-decrypt into the
volume → WAL replay to the target → start → health gate → maintenance off. On failure it puts the kept volumes back
(`ROLLED_BACK`). The kept volumes are never deleted automatically: remove them once the result has been checked
(`docker volume ls --filter label=net.rdlultra.kept-before-restore`). The restore needs free space for the copy
(current data + 3 × backup). After the restore the API replays the KVKK erasure ledger, so people erased after the
backup are erased again.

**Break-glass (panel/API down, K33)** — destructive; the current volume is kept under a new name; decryption is
streamed straight into the volume, no plaintext file is written:

```bash
sudo /opt/rdlultra/config/backup/restore.sh latest "2026-11-05 14:30:00+00"
```

**Restore drill** — quarterly by default (panel: schedule on/off and interval 30–366 days; failures notify every
operator) and on demand ("Tatbikat"): a throw-away restore of the logical dump that never touches production and
records RTO, RPO, schema version and row counts. Break-glass equivalent:

```bash
sudo /opt/rdlultra/config/backup/drill.sh
```

## Monitoring

- Admin UI backup status reads `backups/` mounted read-only at `/backups` in the API container.
- Prometheus: scrape `http://api:8080/actuator/prometheus` inside the Docker network with `Authorization: Bearer $METRICS_TOKEN`. Caddy never exposes `/actuator`.
- Logs are JSON on stdout with e-mail and 11-digit number masking; the agent additionally redacts every log line it serves.

## Upgrades

Updates run from the panel, **Sistem → Güncellemeler** (O5; agent-protocol.md §5.4):

- The API checks the release channel (`stable` / `lts`) daily through the agent; the agent fetches and verifies the
  signed manifest (`ULTRA_RELEASES_URL`, default `https://get.rdlultra.net`) and shows change notes in the panel
  language, migration notes, N-1 eligibility and pre-checks (last backup, disk, no running job, Docker).
- "Şimdi güncelle" or "Bakım penceresinde güncelle" (weekly window in the institution's time zone, default Sunday
  03:00 for 2 h; cancellable until it starts). Optional automatic update: patch releases only, only in the window,
  default off.
- Flow: images by signed digest → pre-update backup → migration rehearsal on a throw-away copy (scheduling off) →
  maintenance on → cold copy of the database volume (`rdlultra_pgdata_before_update_<ts>`, kept) → configuration and
  image pins switched, services recreated → health gate (API readiness, synthetic sign-in, web, a public page) →
  maintenance off → agent hand-over when the agent itself changes.
- On failure the agent rolls back on its own (previous images and configuration, pre-update data) and attaches a
  diagnostic bundle; every operator is notified. Manual rollback to the previous version for 7 days: typed
  confirmation `GERİ AL <kısa ad>`, reason, MFA and a second administrator (K30).
- Air-gapped: copy the offline bundle (`rdlultra-<version>-offline-linux-<arch>.tar.gz`, built on a containerd image
  store) to `/opt/rdlultra/updates/`; it appears in the panel after verification.
- When a release changes the docker-socket-proxy policy or image the job result says so (`hostActionRequired`):
  re-run `install.sh` on the host (the agent never replaces the proxy, which holds the Docker socket).
- Host CLI: `ultra updates [--refresh]`, `ultra update <version> -r "reason"`.

Break-glass (K33), when neither the panel nor the agent can be used:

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

### Backup panel (O4, 2026-12-04)

Same kind of lab (nested Ubuntu 24.04, Docker Engine 29.1, the stack from `compose.prod.yaml` with locally built
images, prepared like `install.sh`): backup through the panel API; rows written after it; point-in-time restore of
that backup with four-eyes approval (second MFA administrator) — rows before the target back, rows after it gone,
600 000-row table intact; restore 60 s in the agent, API serving again after 63 s; a failing restore step
(unreadable object archive) rolled back automatically to the kept volumes with a healthy stack; drill RTO 6 s,
RPO 78 s; scheduled drill and nightly offsite copy as system jobs; offsite copy + write-read test to MinIO (S3) and
SFTP (pinned host key; wrong secret and a different host key are refused; no credential in job logs or errors);
download link works once, is refused for another administrator, expires after 15 min, and the file decrypts with
`backup_identity.txt`; a person erased after the backup is erased again after the restore (erasure ledger).

## Not yet verified

- A full install on a real Ubuntu 24.04 VM with systemd (Docker installed by install.sh from Docker's apt repository,
  unattended-upgrades, NTP check), with a real domain and Let's Encrypt, and on arm64.
- A signed release from CI (`release.yml`) with the transparency log, pulled from GHCR (online install path).
- `upgrade.sh` without `--dry-run` (health gate and automatic rollback), and a real N-1 → N migration.
- The archived WAL segments (`backups/wal`) are not encrypted at rest yet (PostgreSQL's `archive_command` runs in
  the stock postgres image) and are therefore not copied offsite; an offsite copy restores to the end of a base
  backup only. Archiving through `age` is still open.
- Offsite copy against a real cloud S3 endpoint over HTTPS (the lab used `http://` MinIO with
  `ULTRA_OFFSITE_ALLOW_HTTP=true`), and restore/drill timings on databases larger than a few hundred MB.
