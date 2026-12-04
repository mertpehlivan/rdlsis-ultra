# RDL Ultra — API ⇄ host agent protocol (v1)

> Status: **contract for O1–O2** (2026-11-05). The agent side (`agent/`, Go) implements it; the Spring side
> (module `net.rdlultra.ops` in `apps/api`) implements it since 2026-12-04 — see §9 "API side". Plan and decisions: [kurulum-yonetimi.md](kurulum-yonetimi.md)
> (§2 architecture, §12 K28–K34). Anything not written here is not part of the contract.

## 1. Transport

| Item | Value |
|---|---|
| Base URL (panel path) | `http://ultra-agent:7701/v1` — Docker network `rdlultra_ops` (`internal: true`, members: `api`, `ultra-agent` only). The agent binds only to its own address on that network (resolved at start from its container inspect; `ULTRA_AGENT_BIND_NETWORK`). No host port is published. |
| Base URL (break-glass CLI) | Unix socket `/opt/rdlultra/agent/run/ultra.sock` (0600 root), same API, same signing. Requests arriving here are recorded with `source: "cli"`. |
| Encoding | UTF-8 JSON (`application/json`), timestamps RFC 3339 UTC with seconds (`2026-11-05T14:30:00Z`), durations in seconds (integers). |
| Body limit | 1 MiB (`413 body_too_large`). |
| Versioning | Path prefix `/v1`. Additive changes (new fields, new operation types, new error codes) do not bump the version; clients must ignore unknown fields. |
| Timeouts | Synchronous calls answer within 10 s (`/v1/services?stats=1` within 15 s). Anything longer is a job. |

Unauthenticated endpoint: `GET /v1/health` → `200 {"status":"ok","version":"<agent version>"}` (container healthcheck). Everything else requires a signature.

## 2. Request signing (HMAC-SHA256)

Key: 32 random bytes, stored base64 in `/opt/rdlultra/secrets/agent_hmac.key` (agent) and projected to the API as the
file `/run/secrets/ultra/ULTRA_AGENT_HMAC_KEY` (same content). The key used for HMAC is the **base64-decoded** bytes.

**Key id** = `"k-" + first 16 hex chars of SHA-256(key bytes)`. During a key rotation (`secret.rotate`, O6) the agent
accepts the current key and `agent_hmac.next.key`; the key id tells it which one was used.

Headers (all required):

| Header | Content |
|---|---|
| `X-Ultra-Key-Id` | key id as above |
| `X-Ultra-Timestamp` | Unix time in seconds (decimal, no sign/fraction) |
| `X-Ultra-Nonce` | 22–64 chars `[A-Za-z0-9_-]`, ≥ 128 random bits (e.g. base64url of 16–32 random bytes). Never reused. |
| `X-Ultra-Signature` | `v1=` + lowercase hex HMAC-SHA256(key, string-to-sign) |

String to sign — seven lines joined with `\n` (LF), no trailing newline:

```
ULTRA-HMAC-SHA256
<X-Ultra-Timestamp>
<X-Ultra-Nonce>
<HTTP method, upper case>
<escaped path exactly as sent, e.g. /v1/jobs/j-20261105T143000Z-1a2b3c4d/logs>
<canonical query>
<lowercase hex SHA-256 of the raw request body bytes; empty body → e3b0c44298fc1c149afbf4c8996fb92427ae41e4649b934ca495991b7852b855>
```

**Canonical query:** split the raw query on `&`; each pair on the first `=` (missing `=` → empty value); percent-decode
key and value (`+` is a literal plus, not a space); re-encode both with RFC 3986 (unreserved `A-Z a-z 0-9 - . _ ~` kept,
every other byte as `%XX` upper-case hex); sort pairs by encoded key, then encoded value; join `key=value` with `&`.
No query → empty line.

Agent verification order (first failure wins, response `401` problem with the code in brackets):

1. All four headers present [`auth_missing`]; key id known [`auth_unknown_key`].
2. Timestamp parses and |now − ts| ≤ 60 s [`auth_clock_skew`]. Requests signed before the agent process started are
   rejected too [`auth_clock_skew`] — the nonce cache is in memory, so this closes the replay gap across agent restarts
   (the API simply re-signs and retries).
3. Nonce well-formed [`auth_bad_nonce`].
4. Body read (≤ 1 MiB [`413 body_too_large`]), signature recomputed and compared in **constant time** [`auth_bad_signature`].
5. Nonce not seen before for this key id [`auth_replay`]; it is then stored for 2 × window (120 s). The cache is bounded
   (100 000 entries); when full of unexpired entries the agent answers `503 nonce_cache_full` rather than forgetting nonces.

The nonce is recorded **only after** the signature is valid, so unauthenticated traffic cannot fill the cache.
Responses are not signed in v1 (the ops network has only two members); response signing is reserved as `X-Ultra-Signature` on responses in a later version.

## 3. Errors — RFC 9457

Every non-2xx response is `application/problem+json`:

```json
{
  "type": "https://rdlultra.net/problems/lock_held",
  "title": "Another destructive operation is running",
  "status": 409,
  "detail": "backup.run (j-20261105T021500Z-9f3e2a10) holds the operations lock",
  "code": "lock_held",
  "lock": { "jobId": "j-20261105T021500Z-9f3e2a10", "type": "backup.run", "acquiredAt": "2026-11-05T02:15:00Z",
            "heartbeatAt": "2026-11-05T02:16:10Z", "requestedBy": "user:5b0f…", "stale": false, "staleAfterSeconds": 7200 },
  "jobId": "j-20261105T021500Z-9f3e2a10", "operation": "backup.run", "acquiredAt": "2026-11-05T02:15:00Z",
  "requestedBy": "user:5b0f…"
}
```

`code` is the stable, machine-readable value (the panel translates it, tr/en/az); `title`/`detail` are English
diagnostics. Extension members depend on the code.

| Status | Codes |
|---|---|
| 400 | `bad_request`, `unknown_operation`, `invalid_params` (+ `errors: [{field, message}]`) |
| 401 | `auth_missing`, `auth_unknown_key`, `auth_clock_skew`, `auth_bad_nonce`, `auth_bad_signature`, `auth_replay` |
| 403 | `service_not_restartable` (+ `allowed`) |
| 404 | `not_found` (job, service, backup, artifact), `lock_not_held` (`POST /v1/lock/break` without a lock) |
| 409 | `lock_held` (+ `lock`, `jobId`, `operation`, `acquiredAt`, `requestedBy` of the holder), `lock_not_stale`, `job_terminal`, `idempotency_conflict` |
| 413 | `body_too_large` |
| 422 | `reason_required`, `approval_required` |
| 501 | `not_implemented` (+ `operation`, `phase`, e.g. `"phase": "O5"`) |
| 502 | `docker_unavailable` (proxy or daemon not reachable / proxy refused) |
| 503 | `nonce_cache_full`, `shutting_down` |
| 500 | `internal` |

## 4. Job model

Every operation that changes something, or takes longer than a few seconds, is a **job**. Jobs are executed and
persisted **by the agent** (`/opt/rdlultra/agent/state/jobs/<id>.json` + `<id>.log.jsonl`, written with fsync +
rename), so they survive API restarts, panel disconnects and — as a recorded failure/recovery — agent restarts.

```json
{
  "id": "j-20261105T143000Z-1a2b3c4d",
  "type": "backup.run",
  "state": "RUNNING",
  "destructive": true,
  "params": {},
  "source": "panel",
  "requestedBy": "user:7d1c…",
  "reason": "Before changing the SMTP settings",
  "approvedBy": null,
  "approvalMode": null,
  "idempotencyKey": "2b0e4c6a-…",
  "createdAt": "2026-11-05T14:30:00Z",
  "startedAt": "2026-11-05T14:30:00Z",
  "finishedAt": null,
  "steps": [
    { "name": "preflight", "status": "SUCCEEDED", "startedAt": "…", "finishedAt": "…", "detail": "" },
    { "name": "backup",    "status": "RUNNING",   "startedAt": "…", "finishedAt": null,  "detail": "" }
  ],
  "lastSeq": 42,
  "cancel": null,
  "result": null,
  "error": null,
  "artifact": null
}
```

* **States:** `QUEUED → RUNNING → SUCCEEDED | FAILED | CANCELLED | ROLLED_BACK`. Terminal states never change.
  `ROLLED_BACK` = the operation failed and its compensation restored the previous state successfully (O3/O5).
* **Step status:** `PENDING | RUNNING | SUCCEEDED | FAILED | SKIPPED | CANCELLED`. Steps appear when they start.
* **Actors:** `requestedBy` (required, ≤ 200 chars, opaque actor reference chosen by the API — use the user id,
  never an e-mail), `reason` (required for destructive ops, 5–1000 chars), `approvedBy` + `approvalMode`
  (`"four-eyes"` or `"single"`, K30). **The API enforces approvals and MFA**; the agent only refuses four-eyes
  operations that arrive with neither field (`422 approval_required`) and records what it was told.
  Four-eyes operations: `backup.restore`, `update.rollback`, `secret.rotate` with `secret: "kek"` (catalogue:
  `fourEyes: false, fourEyesWhen: "secret=kek"`; the agent requires approval fields only for that value).
  Automatic rollback after a failed update (K30 exception) is performed inside the `update.run` job, not a new job.
* **Idempotency:** header `Idempotency-Key` (≤ 100 chars). A second submission with the same key within 24 h returns
  the existing job with `200` (first: `202`). Same key with a different type/params → `409 idempotency_conflict`.
  The API must send one, so a retried POST never starts a second backup (BUG-051).
* **Lock:** destructive jobs (`destructive: true`) take the single operations lock at submission; if it is held the
  submission fails with `409 lock_held` (no queue — the panel shows who holds it). The lock records a heartbeat that
  advances whenever the job makes progress (step change, log line, or an explicit beat from long waits). A lock whose
  heartbeat is older than `ULTRA_LOCK_STALE_AFTER` (default 120 min) is **stale** and may be broken with
  `POST /v1/lock/break` and a written reason (recorded in `lock-history.jsonl`; the hung job is cancelled and marked
  `FAILED` with `lock_broken` once it stops). A non-stale lock cannot be broken (`409 lock_not_stale`).
  The lock lives with the agent, not in the database, because a restore replaces the database.
* **Cancellation:** `POST /v1/jobs/{id}/cancel` records `cancel: {requestedBy, reason, requestedAt}` and signals the
  job. The job **stays `RUNNING`** until the running step has really stopped (child containers killed and confirmed
  gone); only then is it `CANCELLED` (BUG-100). If the job finished before it noticed the cancel, it keeps its real
  terminal state. Steps marked critical (e.g. the swap inside a restore) finish before the cancel takes effect.
* **Agent restart:** on start the agent recovers every job left `RUNNING`: it stops and removes that job's labelled
  one-off containers, runs the operation's recovery hook (e.g. `backup.run` marks the partial backup directory
  `FAILED` so it is never listed as valid — BUG-108), marks the interrupted step `FAILED`, sets the job `FAILED`
  (`error.code = "interrupted"`, or `CANCELLED` if a cancel had been requested) and releases the lock. `QUEUED` jobs
  are started normally.
* **Result:** `result` is operation specific (below); `error` is `{code, detail}`; `artifact` is
  `{name, size, sha256}` for jobs producing a file (`diag.bundle`).

### 4.1 Endpoints

| Method + path | Purpose |
|---|---|
| `POST /v1/jobs` | Submit `{type, params, requestedBy, reason, approvedBy?, approvalMode?}` → `202` + job (`Location: /v1/jobs/{id}`) |
| `GET /v1/jobs?type=&state=&limit=50&before=<id>` | Newest first; `limit` ≤ 200 |
| `GET /v1/jobs/{id}` | Job |
| `POST /v1/jobs/{id}/cancel` | `{requestedBy, reason}` → `202` + job (`409 job_terminal` if already finished) |
| `GET /v1/jobs/{id}/logs?after=<seq>&limit=500&wait=<0..30>` | Long-poll (below) |
| `GET /v1/jobs/{id}/logs` with `Accept: text/event-stream` | SSE (below) |
| `GET /v1/jobs/{id}/artifact` | File download (`Content-Disposition`, `X-Ultra-Artifact-Sha256`) |
| `GET /v1/lock` | `{lock: null}` or `{lock: {jobId, type, acquiredAt, heartbeatAt, requestedBy, stale, staleAfterSeconds}}` |
| `POST /v1/lock/break` | `{requestedBy, reason}` — only when stale (`409 lock_not_stale`); no lock → `404 lock_not_held` |
| `GET /v1/ops` | Operation catalogue: `[{type, kind: "job"|"query"|"stream", destructive, fourEyes, fourEyesWhen?, implemented, phase}]` (`fourEyesWhen: "param=value"` = four-eyes only for that parameter value) |

### 4.2 Log lines and streaming

A log line: `{"seq": 17, "ts": "2026-11-05T14:30:05Z", "level": "info"|"warn"|"error", "step": "backup", "msg": "…"}`.
`seq` starts at 1 and increases by one per job without gaps. Messages are **redacted before they are persisted**
(§6), so nothing the panel or CLI can read contains the secret.

* **Long-poll:** `GET …/logs?after=17&wait=25` returns immediately when lines with `seq > 17` exist, otherwise waits up to
  `wait` seconds. Response: `{"lines": [...], "nextAfter": 23, "state": "RUNNING", "terminal": false}`. Repeat with
  `after = nextAfter` until `terminal` is true and `lines` is empty.
* **SSE:** `Accept: text/event-stream`, resume with `Last-Event-ID: <seq>` (or `?after=`). Events:
  `event: log` (`id: <seq>`, `data: <log line>`), `event: state` (`data: <job without steps' details>` whenever the
  state or a step changes), `event: end` (`data: {"state": "SUCCEEDED"}` after the last line of a terminal job; the
  server then closes). A comment line `: ping` is sent every 15 s.

## 5. Operations (closed list)

Anything not listed here does not exist; there is no generic command, shell or file endpoint.
"Phase" is the plan phase in which the operation becomes available; until then the endpoint/type returns
`501 not_implemented` with that phase.

| Operation | Kind | Endpoint / job type | Destructive · lock | 4-eyes | Phase | Status |
|---|---|---|---|---|---|---|
| `status` | query | `GET /v1/status` | – | – | O1 | **implemented** |
| `services.list` | query | `GET /v1/services[?stats=1]` | – | – | O1 | **implemented** |
| `service.restart` | job | `service.restart` `{service}` | yes | – | O1 | **implemented** |
| `logs.stream` | stream | `GET /v1/services/{name}/logs?tail=200&since=<unix>&follow=1` | – | – | O1 | **implemented** |
| `maintenance.on` / `maintenance.off` | job | `maintenance.on` `{message?}`, `maintenance.off` `{}` | yes | – | O1 | **implemented** |
| `backup.run` | job | `backup.run` `{}` | yes | – | O1 (O4 panel) | **implemented** |
| `backup.list` | query | `GET /v1/backups` | – | – | O1 | **implemented** |
| `backup.verify` | job | `backup.verify` `{backup: "<ts>"|"latest"}` | no | – | O1 | **implemented** (manifest + HMAC + sizes + `pg_restore --list`); `drill: true` → O4 |
| `backup.restore` | job | `backup.restore` `{backup, targetTime?}` | yes | yes | O4 | 501 |
| `update.check` | query | `GET /v1/updates` | – | – | O5 | 501 |
| `update.run` | job | `update.run` `{version, window?}` | yes | – | O5 | 501 |
| `update.rollback` | job | `update.rollback` `{}` | yes | yes | O5 | 501 |
| `config.render` | query | `POST /v1/config/render` `{settingsVersion, settings}` → `{files: [{path, diff, sha256}], valid, problems}` | – | – | O3 | 501 |
| `config.apply` | job | `config.apply` `{settingsVersion, settings, expectSha256}` → render, validate, diff, apply, health gate, auto-revert (`ROLLED_BACK`) | yes | – | O3 | 501 |
| `cert.status` | query | `GET /v1/certs` | – | – | O6 | 501 (expiry of the main certificate is already in `status.cert`) |
| `cert.upload` | job | `cert.upload` `{certPem, keyPem, chainPem}` | yes | – | O6 | 501 |
| `secret.rotate` | job | `secret.rotate` `{secret: "db"|"agent"|"kek"}` (two-phase: add new → switch → remove old) | yes | kek only | O6 | 501 |
| `diag.bundle` | job | `diag.bundle` `{logLines?: 500}` → artifact | no | – | O1 (O7 hardening audit) | **implemented** |
| `heartbeat.preview` | query | `GET /v1/heartbeat/preview` | – | – | O1 (O8 sending) | **implemented** |

### 5.1 Query payloads (implemented)

`GET /v1/status`
```json
{
  "agent": {"version": "0.2.0", "startedAt": "…", "uptimeSeconds": 3600},
  "host": {"os": "Ubuntu 24.04.1 LTS", "kernel": "6.8.0-45-generic", "dockerVersion": "29.2.1", "cpus": 8, "memTotalBytes": 16777216000},
  "disk": {"path": "/opt/rdlultra", "totalBytes": 0, "freeBytes": 0, "usedPercent": 41.2},
  "services": [ /* as /v1/services */ ],
  "maintenance": {"enabled": false, "since": null, "message": ""},
  "backup": {"latest": "20261105T023000Z", "latestAgeSeconds": 43200, "latestStatus": "valid", "lastFailed": false, "walAgeSeconds": 120, "rpoOk": true},
  "cert": {"domain": "arastirma.example.edu.tr", "notAfter": "…", "daysLeft": 61},
  "lock": null,
  "jobs": {"running": ["j-…"], "failedLast24h": 0},
  "release": {"version": "0.2.0", "channel": "stable"},
  "problems": []
}
```
Sections that cannot be determined are `null` (e.g. `cert` before the first certificate); `host`/`services` failures
give `docker_unavailable` details in `problems: [{section, code, detail}]` rather than failing the whole call.

`GET /v1/services` → `{"services": [{"name": "api", "container": "3f2a…", "image": "ghcr.io/…@sha256:…", "state": "running",
"health": "healthy"|"unhealthy"|"starting"|"none", "restartCount": 0, "startedAt": "…", "restartable": true,
"stats": {"cpuPercent": 1.2, "memBytes": 512000000, "memLimitBytes": 2147483648}}]}` (`stats` only with `?stats=1`).
Services are the containers labelled `com.docker.compose.project=<project>`; restartable = `api, web, valkey, caddy`.

`GET /v1/services/{name}/logs` — SSE (`Accept: text/event-stream`, `event: log`, `data: {"ts": "…", "stream": "stdout", "line": "…"}`)
with `follow=1`, otherwise JSON `{"lines": [...]}`. `tail` ≤ 5000, a follow stream ends after 30 min. Every line is redacted.
Every event stream (agent and API relay) is sent with `Cache-Control: no-cache, no-transform` and
`X-Accel-Buffering: no`, so no proxy compresses or buffers it (Caddy: `encode` skips `text/event-stream`,
`reverse_proxy` flushes immediately).

`GET /v1/backups`
```json
{
  "latest": "20261105T023000Z",
  "wal": {"newest": "…", "ageSeconds": 120, "segments": 812},
  "backups": [{
    "id": "20261105T023000Z", "createdAt": "…", "sizeBytes": 123456789, "encryption": "age"|"legacy-aes-cbc"|"none",
    "manifest": "present"|"missing", "manifestAuthenticated": true, "schemaVersion": "42",
    "status": "valid"|"unverified"|"invalid"|"failed"|"incomplete", "verifiedAt": "…", "problems": []
  }]
}
```
`valid` only after a successful `backup.verify` (`backup.run` verifies automatically). `failed` = a `FAILED` marker
(agent or cron), `incomplete` = no manifest.

`GET /v1/heartbeat/preview` — exactly the payload O8 will send (K28), plus whether sending is enabled:
```json
{
  "enabled": true,
  "endpoint": "https://fleet.rdlultra.net/v1/heartbeat",
  "payload": {
    "schema": "rdlultra.heartbeat/v1",
    "installationId": "5b0f7c1e-…",
    "version": "0.2.0", "channel": "stable",
    "sentAt": "2026-11-05T03:00:00Z",
    "components": {"api": "healthy", "web": "healthy", "postgres": "healthy", "valkey": "healthy", "s3": "running", "caddy": "running", "agent": "healthy"},
    "certificate": {"daysLeft": 61},
    "backup": {"lastSuccessAgeHours": 12},
    "disk": {"usedPercent": 41}
  }
}
```
The payload contains no personal data, no domain name, no IP and no free text; a schema test enforces the key set.

### 5.2 Job results (implemented)

| Type | `params` | `result` |
|---|---|---|
| `service.restart` | `{"service": "api"}` | `{"service", "health", "durationSeconds"}` |
| `maintenance.on` | `{"message"?: "≤ 500 chars"}` | `{"enabled": true, "since"}` |
| `maintenance.off` | `{}` | `{"enabled": false}` |
| `backup.run` | `{}` | `{"backup": "<ts>", "sizeBytes", "status": "valid", "durationSeconds"}` |
| `backup.verify` | `{"backup": "<ts>"|"latest"}` | `{"backup", "status", "files", "tocEntries", "problems": []}` |
| `diag.bundle` | `{"logLines"?: 500}` | `{"entries": n}` + `artifact` |

Steps: `service.restart` → `restart`, `health`; `maintenance.*` → `switch`; `backup.run` → `preflight`, `backup`,
`manifest`, `archive`, `record`; `backup.verify` → `manifest`, `archive`, `record`; `diag.bundle` → `collect`, `package`.

Job `error.code` values: `failed` (generic), `internal`, `interrupted` (agent restart), `lock_broken`, `rolled_back`,
`not_configured`, `not_found`, `disk_full`, `backup_invalid`, `invalid_backup`, `unknown_operation`, `lock_held`.
`error.detail` is redacted English text for the "details" view; the panel shows a translated message per code.

## 6. Redaction

Applied by the agent to every service log line, every job log line and every text file in a diagnostic bundle,
before anything leaves the agent or is persisted: URL credentials, `Authorization`/`Proxy-Authorization` values,
bearer tokens, JWTs, key/value secrets (`password=`, `"password":"…"`, `*_PASSWORD`, `secret`, `token`, `api_key`,
`access_key`, `cookie`, `kek`, …), age secret keys, PEM private-key markers, e-mail addresses, exactly-11-digit
numbers (TC kimlik), long base64-like strings that are not plain hex digests. Replacement markers: `[REDACTED]`,
`[EMAIL]`, `[ID]`, `[JWT]`.

## 7. Docker access

The agent talks to the Docker Engine API (no compose binary) through `docker-socket-proxy` on the internal network
`rdlultra_dockerproxy` (members: proxy + agent). The proxy configuration (`infra/socket-proxy/haproxy.cfg.template`)
allows only: `GET _ping, version, info`, `GET containers/json`, `GET containers/{id}/json|logs|stats`,
`POST containers/{id}/start|stop|restart|kill|wait`, `DELETE containers/{id}`, `POST containers/create?name=rdlultra-job-*`
(body rejected if it asks for privileged mode, added capabilities, host namespaces, devices, `Binds`, bind mounts
outside `/opt/rdlultra/`, or contains `\u` escapes), `POST images/create`, `GET images/{name}/json`. Everything else —
`exec`, `volumes`, `system`, `networks`, `build`, `swarm`, `plugins` … — returns `403`.

Why the Engine API and not `docker compose` inside the agent: compose would need `volumes`/`networks` (including
delete) opened on the proxy, adds ~60 MB to an image that must stay < 20 MB (K32), and needs the rendered compose
files plus secret paths at run time. The stack is created by the host-side installer with the real compose; the agent
only lists/inspects/restarts/stops/starts existing containers (`stack down/up` = ordered stop/start of the project's
containers, excluding agent and proxy) and runs labelled one-off job containers (`rdlultra-job-<jobid>-<step>`). How
`config.apply` (O3) and `update.run` (O5) recreate containers is decided in O3 (container clone from inspect with a
new image/config vs a short-lived compose helper against a second proxy profile).

## 8. Implementation notes for the Spring client (`net.rdlultra.ops`, §9)

* Read the key from `/run/secrets/ultra/ULTRA_AGENT_HMAC_KEY` (base64), base URL from `ULTRA_AGENT_URL`.
* Sign every request (including GET and SSE); generate the nonce with `SecureRandom`; never retry with the same nonce
  — retry with a fresh signature and the same `Idempotency-Key`.
* Map `401 auth_clock_skew` right after an agent restart to "retry once".
* Mirror job state into the API's own job/audit tables by polling or SSE; the agent is the source of truth for job
  state, the API for who was allowed to do what.
* Reference test vector (key = 32 bytes `0x00..0x1f`, key id `k-630dcd2966c43366`):
  `POST /v1/jobs?b=2&a=1&a=0`, timestamp `1793961000`, nonce `AAAAAAAAAAAAAAAAAAAAAA`, body `{"type":"backup.run"}` →
  canonical query `a=0&a=1&b=2`, body hash `5d983247992f722dc5a3bd9d2609bbefdcd1767899f06cb9292c5a4cb7ad991f`,
  `X-Ultra-Signature: v1=e8a994ca0baeeca84bd4cd28c6f6becc39b6e0a99c8e561124b48b5af2840f37`
  (pinned in `agent/internal/auth/auth_test.go` `TestReferenceVector`, cross-checked with `openssl dgst -sha256 -mac HMAC`).

## 9. API side (`apps/api`, module `net.rdlultra.ops`) — implemented 2026-12-04

The Spring side of this contract. The agent executes and owns job state; the API decides **who may do what**
(permission, MFA, four-eyes), records every request, mirrors the agent's state and audits everything.

### 9.1 Configuration and client

| Property | Source | Notes |
|---|---|---|
| `app.ops.agent.base-url` | `ULTRA_AGENT_URL` (`http://ultra-agent:7701`; a trailing `/v1` is tolerated) | empty = not configured |
| `app.ops.agent.hmac-key` | config-tree file `ULTRA_AGENT_HMAC_KEY` (prod profile), base64, ≥ 32 bytes | never logged; only the key id is |
| `app.ops.agent.connect-timeout` / `request-timeout` | `PT3S` / `PT20S` | long-poll: `wait + 10 s`; SSE: no read timeout |
| `app.ops.mirror-interval` | `PT15S` | job-state mirror + approval expiry (ShedLock `ops-mirror`) |
| `app.ops.actions-per-minute` | `30` | per-user throttle of state-changing calls (Valkey) |

`AgentClient` signs every request (GET, POST, long-poll, SSE, download) with a fresh nonce (18 random bytes,
base64url) and the current timestamp; the Java signer is pinned to the §8 reference vector (`AgentSignerTest`) and
verified against the real agent image (`RealAgentContractTest`, runs when `rdlultra/agent:api-contract-test` exists
locally). Retries: idempotent GETs on transport errors (2, fresh signature each); any request once on
`401 auth_clock_skew`; POSTs never otherwise. Every `POST /v1/jobs` carries `Idempotency-Key` = the API's job id.
`requestedBy` / `approvedBy` are `user:<uuid>` (never an e-mail).

**Not configured** (dev, CI): read endpoints answer `200` with `agentConfigured: false` (+ `agentConfigProblem`:
`base_url_missing` | `key_missing` | `key_invalid`); actions answer `503 agent_not_configured`.

**Problem mapping** (RFC 9457, `code` translated by the panel): agent codes pass through with their status and the
extensions `lock`, `allowed`, `errors`, `operation`, `phase`; agent `401 auth_*` → `502 agent_auth_failed` (installation
problem, details only in the server log); agent `500` → `502 agent_internal`; transport → `503 agent_unreachable` /
`504 agent_timeout`. Every ops problem also carries `agentConfigured`.

### 9.2 Endpoints — `/api/v1/admin/ops/**`, all `platform.ops.manage` (privileged → MFA-verified session)

| Method + path | Body / query | Answer |
|---|---|---|
| `GET status` | – | `{agentConfigured, agentReachable, agentError, agent: <GET /v1/status verbatim>, backupFiles: {configured, latest, latestAgeSeconds, walAgeSeconds, warnings}, pendingApprovals, activeJobs, policy}` |
| `GET capabilities` | – | `{agentConfigured, source: "agent"|"static", operations: [{type, kind, destructive, fourEyes, implemented, phase}]}` (static = the §5 table when the agent cannot be asked) |
| `GET services` | `?stats=true` | `{agentConfigured, agentError, restartable: [api, web, valkey, caddy], services: [...§5.1]}` |
| `POST services/{name}/restart` | `{reason}` (5–1000) | `202` job record; `422 service_not_restartable` (+ `allowed`) for anything else; `422 reason_required` |
| `GET logs/{service}` | `?tail=200&since=<unix>` | `{service, lines: [{ts, stream, line}]}` (redacted by the agent); audited `ops.logs.view` |
| `GET logs/{service}` + `Accept: text/event-stream` | same | SSE relay (`event: log`, `: ping`, `event: end`), follow up to 30 min; audited `ops.logs.stream` |
| `POST maintenance` | `{on: bool, reason, message?: ≤ 500}` | `202` job record (`maintenance.on` / `maintenance.off`) |
| `GET backups` | – | backup-directory view (unchanged F8 fields: `configured, readable, latest, latestAt, latestAgeSeconds, lastRunFailed, lastFailedAt, baseBackups, wal, rpoTargetSeconds, warnings`) **plus** `agentConfigured, agentError, agent: <GET /v1/backups verbatim>` |
| `POST backups` | `{reason}` | `202` job record (`backup.run`) |
| `POST backups/{id}/verify` | `{reason?}`; id = `latest` or `20261105T023000Z` | `202` job record (`backup.verify`) |
| `POST diag-bundle` | `{reason?, logLines?: 1–5000}` | `202` job record (`diag.bundle`); download via `GET jobs/{id}/artifact` |
| `GET heartbeat/preview` | – | `{agentConfigured, enabled (institution setting), agentEnabled, endpoint, payload (verbatim), schemaValid, violations}` — the payload is checked against the K28 schema (closed key set, no free text) |
| `GET policy` / `PUT policy` | `{fourEyes?, heartbeatEnabled?, reason}` | `{fourEyes, heartbeatEnabled, updatedAt, operators}`; changes need a reason, audited (`ops.policy.update`, `ops.policy.four_eyes_disabled`) |
| `POST lock/break` | `{reason}` | agent `POST /v1/lock/break` (only a stale lock; else `409 lock_not_stale`; no lock: `404 lock_not_held`); audited. A `409 lock_held` from any action carries the holder (`lock`, `jobId`, `operation`, `acquiredAt`, `requestedBy`) plus `requestedByName` for `user:<uuid>` holders |
| `GET jobs` | `?state=&type=&page=0&size=20` | `{agentConfigured, items: [job record], page, size, total}` (newest first) |
| `GET jobs/{id}` | – | job record + `agentJob` (live agent job: steps, lastSeq, cancel …) + `agentError`; refreshes the mirror |
| `GET jobs/{id}/logs` | `?after=0&wait=0..30&limit=500` | agent long-poll page verbatim `{lines, nextAfter, state, terminal}` |
| `GET jobs/{id}/logs` + `Accept: text/event-stream` | `?after=` or `Last-Event-ID` | SSE relay (`log` with `id: <seq>`, `state`, `end`) |
| `POST jobs/{id}/cancel` | `{reason}` | running job → agent cancel (`cancel` recorded; state stays `RUNNING` until really stopped); pending approval → `WITHDRAWN`; `409 job_terminal` |
| `GET jobs/{id}/artifact` | – | `application/zip` (`rdlultra-<agentJobId>.zip`, `X-Artifact-Sha256`); audited `ops.artifact.download` |
| `GET agent-jobs` | `?type=&state=&limit=50&before=` | agent `GET /v1/jobs` (includes break-glass CLI jobs without an API record), each job with `requestedByName` / `approvedByName` for `user:<uuid>` actors |
| `GET approvals` | `?state=&page=&size=` | four-eyes records `{items, page, size, total, policy}` |
| `POST approvals` | `{type: backup.restore|update.rollback|secret.rotate, params, reason}` | `201` record (see 9.3) |
| `POST approvals/{id}/decision` | `{decision: APPROVE|REJECT, note?}` | record after the decision |

`heartbeatEnabled` is the institution's decision (K28), stored by the API. The agent still reads its own flag file
(`heartbeat.disabled`) and nothing is sent before O8; the setting reaches the agent with O8 (sending) / O3
(`config.apply`). Until then `enabled` and `agentEnabled` may differ and the panel shows both.

**Job record** (`ops_job`, V24): `{id, type, params, reason, state, fourEyes, approvalMode, requestedBy,
requestedByName, requestedAt, approvedBy, approvedByName, decidedBy, decidedByName, decidedAt, decisionNote, expiresAt,
agentJobId, errorCode, errorDetail, phase, result, artifact, cancelRequestedBy, cancelRequestedAt, submittedAt, startedAt,
finishedAt, updatedAt}`. States: API-side `PENDING_APPROVAL`, `REJECTED`, `EXPIRED`, `WITHDRAWN`, `SUBMITTING`,
`SUBMIT_FAILED` (agent refused or unreachable; `errorCode` = the problem code, e.g. `lock_held`, `not_implemented`;
`phase` (V26) = plan phase of a `not_implemented` operation, from the agent's problem or the API catalogue), and
the agent's `QUEUED`, `RUNNING`, `SUCCEEDED`, `FAILED`, `CANCELLED`, `ROLLED_BACK`. `params` never contain secrets
(typed, closed parameters only). A submission the agent never confirmed is looked up by `Idempotency-Key` after 2 min
and otherwise ends as `SUBMIT_FAILED / submit_interrupted`.

Not exposed yet (agent answers 501): restore, update, config, certificates, secret rotation — except the
request-recording path of the four-eyes operations below, so the approval flow works end to end today (an approved
request ends as `SUBMIT_FAILED` with `errorCode: not_implemented`, `phase` in `GET capabilities`).

### 9.3 Approval rules (K30)

* Four-eyes operations: `backup.restore` `{backup, targetTime?}`, `update.rollback` `{}`, `secret.rotate`
  `{secret: "kek"}`. Anything else at `POST approvals` → `422 not_four_eyes_operation`. Reason required (5–1000).
* Policy `fourEyes = true` (default): the request becomes `PENDING_APPROVAL` for **24 h** (`expiresAt`); every other
  holder of `platform.ops.manage` is notified. A **different** administrator with an MFA-verified session decides;
  the requester gets `403 four_eyes_same_user` (enforced in code and by a DB check). Approve → submitted with
  `approvedBy` and `approvalMode: "four-eyes"`; reject → `REJECTED`. After 24 h a decision gets
  `409 approval_expired` and the record becomes `EXPIRED` (also swept every `mirror-interval`). Concurrent decisions:
  the first wins, the second gets `409 approval_not_pending`. The requester (or another operator) may withdraw a
  pending request with `POST jobs/{id}/cancel` → `WITHDRAWN`.
* Policy `fourEyes = false` (single-administrator institution): the request is submitted at once with
  `approvalMode: "single"`, `approvedBy` = requester, audited as `ops.approval.single` ("single approval"). Turning the
  policy off needs a reason and is audited as `ops.policy.four_eyes_disabled`. `GET policy.operators` tells the panel
  how many people hold the atom.
* The K30 exception (automatic rollback after a failed update) happens inside the agent's `update.run` job.

### 9.4 Audit actions

`ops.service.restart`, `ops.maintenance.on|off`, `ops.backup.run`, `ops.backup.verify`, `ops.diag.bundle`,
`ops.job.cancel`, `ops.job.finished` (system), `ops.job.submit_failed`, `ops.lock.break`, `ops.logs.view`,
`ops.logs.stream`, `ops.artifact.download`, `ops.approval.requested|approved|rejected|withdrawn|expired|single`,
`ops.policy.update`, `ops.policy.four_eyes_disabled`. Entity `OpsJob` (id = job record id), reasons in `reason`.

### 9.5 Notifications (notification module, audience `platform.ops.manage`)

| Type | To | Default | Link |
|---|---|---|---|
| `OPS_APPROVAL_REQUESTED` | every operator except the requester | in-app + e-mail | `/panel/admin/system/approvals` |
| `OPS_JOB_DONE` | requester (+ approver) | in-app | `/panel/admin/system/jobs/{id}` |
| `OPS_JOB_FAILED` | requester (+ approver); FAILED, CANCELLED, ROLLED_BACK, or SUBMIT_FAILED after an approval | in-app + e-mail | `/panel/admin/system/jobs/{id}` |

Payload: `{title: <operation>, operation, jobId|requestId, state?, errorCode?}`. Links are stored without the locale
prefix (as every notification link); the web and e-mails prefix `/{locale}`. These types are shown in a user's
notification preferences only when the user holds `platform.ops.manage`.

### 9.6 Permission

`platform.ops.manage` (privileged). New installations: part of `SISTEM_YONETICISI`. Existing installations: added
once to `SISTEM_YONETICISI` by the recorded seed step `ops-manage-v1` (insert-only; a later removal by an
administrator is respected).
