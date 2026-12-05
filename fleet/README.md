# RDL Ultra fleet board (K28)

The fleet board is the **vendor-side, view-only** overview of RDL Ultra installations (kurulum-yonetimi.md §9,
decision K28). Each installation's host agent sends one signed heartbeat a day (unless the institution switched it
off in Sistem → Filo bildirimi); the board verifies, stores and shows it. The board has **no action, no command and
no channel back** to an installation — not even a "refresh" button. Time-limited support access (K28 option C) is not
built.

Code: `agent/cmd/ultra-fleet` (binary) and `agent/internal/fleet` (server, store, auth, templates), sharing
`agent/internal/heartbeat` with the agent. Image: `infra/docker/fleet.Dockerfile`. Example deployment:
[`compose.example.yaml`](compose.example.yaml).

## What arrives

Exactly the document of the shared schema
[`agent/internal/heartbeat/schema/heartbeat.v1.json`](../agent/internal/heartbeat/schema/heartbeat.v1.json)
(`rdlultra.heartbeat/v1`): release and agent version, update channel and pending flag, the health of seven fixed
components, TLS mode and certificate days left, backup age, drill age, offsite flag, disk used percent, settings
version, hardening pass/warn/fail counts, an import-session flag, the anonymous installation id and the send time.
Every object is closed, every string is an enumeration or one of three fixed formats (installation UUID, UTC
timestamp, release version), every number is a bounded integer. There is no field for a name, an e-mail address, a
domain, an IP address or any other free text.

The board accepts a body only when it

1. is at most 8 KiB (`413 body_too_large`),
2. carries a valid ed25519 signature (`401 unsigned | signature_invalid | timestamp_out_of_range`, ±15 min),
3. validates against the schema **and** decodes into the typed payload without unknown fields **and** re-encodes to
   exactly the received bytes (`400 schema_invalid` with `violations` naming paths only) — duplicate keys, white
   space, escapes or extra fields at any depth are refused, so nothing can be smuggled past the schema,
4. names the same installation in the header and the body (`400 id_mismatch`),
5. comes from the enrolled key of that installation (`409 key_mismatch`),
6. has a `sentAt` strictly newer than the last accepted one (`409 replay`),
7. is at least `FLEET_MIN_INTERVAL` after the previous accepted one (`429 rate_limited`; counted only for validly
   signed requests, so nobody can throttle another installation).

Accepted: `202 {"status":"accepted","enrolled":true|false}`. Rejected requests beyond 120 per minute are answered
with a quiet `429 rate_limited` (no log line) until the minute is over.

## Signature and trust on first use

Headers (agent-protocol §5.11): `X-Ultra-Installation`, `X-Ultra-Timestamp` (unix seconds), `X-Ultra-Public-Key`
(base64 ed25519 public key), `X-Ultra-Signature` = ed25519 over
`"rdlultra.heartbeat.sig/v1\n" + installationId + "\n" + timestamp + "\n" + hex(sha256(body))`.
The installation's key is random, created by the agent (`/opt/rdlultra/secrets/fleet_ed25519.key`, 0600) and
independent of the domain, addresses, the KEK and every other secret.

The board enrolls the public key of an installation id on its **first valid heartbeat** (TOFU) and from then on
accepts that id only with the same key. Limitation: whoever learns a not-yet-enrolled installation id first could
enroll a key for it; the id is a random UUID that is never published (it appears only in the institution's own
panel and diagnostic bundles), and the legitimate installation would then be refused with `key_mismatch`, which the
operator sees as a stale installation. After a reinstall without the old key, or to resolve such a conflict, the
operator drops the enrolled key on the board host:

```sh
docker compose exec fleet ultra-fleet forget <installationId>    # next valid heartbeat enrolls its key
```

There is deliberately no button for this in the web UI.

## Privacy

* The board stores only the exact request body, the time it was received, and per installation the enrolled public
  key, its fingerprint and enrolment time. **No client IP address, no header value besides these, no
  `X-Forwarded-For`** is stored or logged; the HTTP server's own error log (which would name client addresses, e.g.
  TLS handshake errors) is discarded. Log lines carry the installation id and an outcome code only. Keep the TLS
  front's access log off (Caddy's default) so the front does not record addresses either.
* **Labels** (e.g. the institution's name for an installation id) are typed by the operator on the board and stored
  only in the board's `labels.json`. They are never part of a heartbeat and never sent anywhere; the mapping between
  an anonymous id and an institution exists only on the vendor's board.

## Operator login

One static operator credential in a secret file (`FLEET_OPERATOR_FILE`, must not be readable by group or others):
user name, PBKDF2-SHA256 password hash (600 000 iterations, 16-byte salt) and a TOTP secret (RFC 6238, SHA-1,
6 digits, 30 s, ±1 step; a code is never accepted twice). Five failed sign-ins (counted for the board, never per
address) lock sign-in for 15 minutes. Sessions live in memory (32 random bytes, `HttpOnly`, `SameSite=Strict`,
`Secure`; 8 h absolute, 30 min idle; a restart signs everyone out); every POST form carries a per-session CSRF
token. Pages are sent with a strict CSP (`default-src 'self'`, no script at all), `X-Frame-Options: DENY`,
`Referrer-Policy: no-referrer`, `Cache-Control: no-store`.

Create the file (the password is read from stdin, twice; `--stdin` reads it once):

```sh
docker run --rm -i -v "$PWD/secrets:/out" --user 65532:65532 --entrypoint /usr/local/bin/ultra-fleet \
  ghcr.io/<owner>/rdlultra-fleet@sha256:<digest> operator init --user operator --out /out/fleet_operator.json
```

It prints the `otpauth://` URI once; add it to an authenticator app. To replace the operator, delete the file and
run `operator init` again, then restart the board.

## Views and problem filters

* **Installations** (`/`): label, short id, version, agent version, components not healthy, TLS mode, certificate
  days, backup age (h), drill age (d), offsite, disk %, hardening p/w/f, settings version, pending update, open
  import, last seen, problem badges. Filters (`?problem=`):

  | Filter | Condition |
  |---|---|
  | `cert` | `tls.certDaysLeft < 14` |
  | `backup` | no valid backup, or `backup.lastSuccessAgeHours > 26` |
  | `drill` | no passed restore drill, or `backup.lastDrillAgeDays > 91` |
  | `disk` | `disk.usedPercent > 85` |
  | `stale` | no heartbeat for `FLEET_STALE_AFTER` (48 h) |
  | `behind` | `release.version` older than `FLEET_LATEST_VERSION`, else than the highest version any installation reports |
  | `unhealthy` | a component that is neither `healthy` nor `running` |
  | `any` | at least one of the above |

* **Installation** (`/i/<id>`): enrolled key fingerprint, problems, the board-local label form, and the history:
  every stored heartbeat with its key fields and, folded, the exact stored bytes with their SHA-256 (byte-equal to
  what the institution's panel showed as sent).

## Storage

A data directory (`FLEET_DATA`, a volume), no database server and no CGO driver: the board is part of the agent's Go
module, which has no third-party dependency, and the data is tiny (≈ 600 bytes per installation per day). SQLite or
PostgreSQL would add a driver dependency (or CGO) and an operational component for no gain at this size.

| File | Content | Written |
|---|---|---|
| `index.json` | per installation: id, enrolled public key + fingerprint + time, last accepted `sentAt`, last seen, latest body, count | atomically (temp + fsync + rename + dir fsync) |
| `labels.json` | operator labels | atomically |
| `history/<id>.jsonl` | `{"receivedAt": "…", "payload": "<exact body>"}` per accepted heartbeat, newest 1000 kept | appended with fsync, compacted in batches |

Back up the data directory (any file copy while the board runs is consistent per file; stop the board for a
consistent set). `ultra-fleet forget` may run while the board runs: the board reloads `index.json` when it changed.

## Configuration

| Variable | Default | Meaning |
|---|---|---|
| `FLEET_LISTEN` | `:8090` | listen address (plain HTTP behind the TLS front) |
| `FLEET_DATA` | `/var/lib/ultra-fleet` | data directory |
| `FLEET_OPERATOR_FILE` | `/run/secrets/fleet_operator.json` | operator credential (0600); the board refuses to start without it |
| `FLEET_MIN_INTERVAL` | `10m` | minimum time between two accepted heartbeats of one installation |
| `FLEET_STALE_AFTER` | `48h` | an installation without a heartbeat for this long is `stale` |
| `FLEET_LATEST_VERSION` | – | latest release for the `behind` filter (default: highest reported) |
| `FLEET_INSECURE_COOKIE` | – | `true` = session cookie without `Secure` (plain-http lab only) |

CLI: `ultra-fleet serve | operator init --user U --out FILE [--stdin] | forget <installationId> | healthcheck |
version`. Unauthenticated endpoints: `POST /v1/heartbeat`, `GET /healthz`, `GET /login`, `POST /login`,
`GET /static/style.css`.

## Deployment and release image

The release workflow (`.github/workflows/release.yml`) builds the board for amd64 and arm64 with SBOM and
provenance, joins the multi-arch index, signs it by digest with the release key (`infra/release/sign-image.sh`) and
publishes the reference as the release asset `fleet-image.txt` (`<prefix>fleet@sha256:…`, default prefix
`ghcr.io/<owner>/rdlultra-`). The board is **not** in the institution's release manifest or offline bundle:
installations never run it. Verify and deploy by digest:

```sh
cosign verify --key cosign.pub "$(cat fleet-image.txt)"
```

Then use [`compose.example.yaml`](compose.example.yaml) (board on an internal network, Caddy as TLS front,
read-only root file system, all capabilities dropped, `no-new-privileges`, uid 65532). Installations point at
`https://<board>/v1/heartbeat`: `ULTRA_HEARTBEAT_URL` in the installation's `ultra.env` (compose passes it to the
agent; default `https://fleet.rdlultra.net/v1/heartbeat`). It is deliberately not a panel setting: the endpoint is part
of the vendor relationship, not an institutional decision, and an admin account must not be able to redirect the
payload. `https` is required unless `ULTRA_HEARTBEAT_ALLOW_HTTP=true` (test boards only); `ULTRA_HEARTBEAT_INTERVAL`
(default `24h`, minimum `1m`) only exists for labs.

Local build: `docker build -f infra/docker/fleet.Dockerfile --build-arg VERSION=0.2.0 -t rdlultra/fleet:verify .`
