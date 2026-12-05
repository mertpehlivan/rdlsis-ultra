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
accepts the current key and `agent_hmac.next.key`; the key id tells it which one was used. Both files are re-read every
5 s (no restart). The API signs with `ULTRA_AGENT_HMAC_KEY_NEXT` while that file exists and falls back to the current key
once on `401 auth_unknown_key` (§5.7).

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
  Four-eyes operations: `backup.restore`, `update.rollback`, `migration.export`, `secret.rotate` with `secret: "kek"`
  (catalogue: `fourEyes: false, fourEyesWhen: "secret=kek"`; the agent requires approval fields only for that value).
  O7: `approvalMode: "break-glass"` (root on the host) is accepted **only from the local socket** (`source: "cli"`);
  from the network it is `400 invalid_params`. Operations marked `cliOnly` in the catalogue (`admin.reset_mfa`,
  `migration.import`) are refused from the network with `403 cli_only`.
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
  are started normally. Operations with a **resume hook** (`update.run`, `update.rollback`, O5; `config.apply`, O3) are not failed
  blindly: the hook reads the job's persisted phase and finishes it — rolls back what was switched, or completes a
  transition that had already passed its health gate — and the job ends in the state the hook decides
  (`ROLLED_BACK`, `SUCCEEDED`, `FAILED / rollback_failed`). The agent hand-over of an update (§5.4) uses the same
  hook: the old agent stops with the job still `RUNNING` and the lock held, and the new agent resumes it.
* **Result:** `result` is operation specific (below); `error` is `{code, detail}`; `artifact` is
  `{name, size, sha256}` for jobs producing a file (`diag.bundle`).

### 4.1 Endpoints

| Method + path | Purpose |
|---|---|
| `POST /v1/jobs` | Submit `{type, params, requestedBy, reason, approvedBy?, approvalMode?, secrets?}` → `202` + job (`Location: /v1/jobs/{id}`). `secrets` (string map) only for operations that accept them (`backup.offsite`, `migration.export`); anything else with `secrets` → `400 invalid_params`. Secrets are held in agent memory for the running job only — never persisted, never echoed, and every value is redacted as a literal from the job's log lines, step details and `error.detail` |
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
| `backup.verify` | job | `backup.verify` `{backup: "<ts>"|"latest", drill?: bool}` | no | – | O1 (drill O4) | **implemented** (manifest + HMAC + sizes + `pg_restore --list`; `drill: true` = throw-away restore, §5.3) |
| `backup.restore` | job | `backup.restore` `{backup, targetTime?}` | yes | yes | O4 | **implemented** (§5.3) |
| `backup.offsite` | job | `backup.offsite` `{mode: "copy"|"test", backup?, target, retentionDays?}` + `secrets` | no | – | O4 | **implemented** (§5.3) |
| `backup.download` | stream | `GET /v1/backups/{id}/archive` | – | – | O4 | **implemented** (§5.3) |
| `update.check` | query | `GET /v1/updates[?refresh=1&channel=stable|lts&version=X.Y.Z]` | – | – | O5 | **implemented** (§5.4) |
| `update.run` | job | `update.run` `{version, window?: {start, end}, patchOnly?}` | yes | – | O5 | **implemented** (§5.4) |
| `update.rollback` | job | `update.rollback` `{toVersion?}` | yes | yes | O5 | **implemented** (§5.4) |
| `config.current` | query | `GET /v1/config` → installed settings, version, `baseSha256`, host facts | – | – | O3 | **implemented** (§5.5) |
| `config.render` | query | `POST /v1/config/render` `{settingsVersion, settings}` → `{files: [{path, action, diff, sha256}], valid, problems, baseSha256, services, checks}` | – | – | O3 | **implemented** (§5.5) |
| `config.apply` | job | `config.apply` `{settingsVersion, settings, expectSha256}` → render, validate, write, recreate, health gate, auto-revert (`ROLLED_BACK`) | yes | – | O3 | **implemented** (§5.5) |
| `cert.status` | query | `GET /v1/certs` → served certificates per site name (probe through Caddy), installed custom certificate, ACME state | – | – | O6 | **implemented** (§5.6) |
| `cert.upload` | query | `POST /v1/certs/upload` `{certPem, keyPem, caRootPem?, domains?}` → validation + staging in the host store (nothing live changes) | – | – | O6 | **implemented** (§5.6) |
| `secret.status` | query | `GET /v1/secrets` → key ids, KEK ring, open rotations (never values) | – | – | O6 | **implemented** (§5.7) |
| `secret.rotate` | job | `secret.rotate` `{secret: "db"|"agent"|"kek"}` (write-ahead, two-phase: add new → switch → remove old; resumable) + `POST /v1/secrets/kek/report` (API → agent, KEK only) | yes | kek only | O6 | **implemented** (§5.7) |
| `diag.bundle` | job | `diag.bundle` `{logLines?: 500}` → artifact | no | – | O1 (O7 hardening audit) | **implemented** |
| `heartbeat.preview` | query | `GET /v1/heartbeat/preview` → exact payload bytes, state, last attempt (the sender itself is a background loop, not an operation) | – | – | O1 / O8 | **implemented** (§5.11) |
| `hardening.audit` | job | `hardening.audit` `{hostFacts?}` → `state/hardening/latest.json` | no | – | O7 | **implemented** (§5.8) |
| `hardening.latest` | query | `GET /v1/hardening` → `{result, leftovers}` | – | – | O7 | **implemented** (§5.8) |
| `admin.reset_mfa` | job | `admin.reset_mfa` `{email, tokenSha256}` — **cliOnly** | yes | – | O7 | **implemented** (§5.8) |
| `migration.export` | job | `migration.export` `{}` + `secrets: {passphrase}` → artifact `*.ultra` | yes | yes | O7 | **implemented** (§5.9) |
| `migration.import` | job | `migration.import` `{phase: "prepare"|"finish"}` — **cliOnly** | yes | – | O7 | **implemented** (§5.9) |
| `migration.status` | query | `GET /v1/migration` → `{imported, pending, artifactTtlHours}` | – | – | O7 | **implemented** (§5.9) |
| `import.upload` | query | `POST /v1/import/uploads`, `PUT /v1/import/uploads/{session}?offset=N`, `POST …/complete`, `DELETE …` (chunked rdl-sis dump) | – | – | O9 | **implemented** (§5.10) |
| `import.source` | job | `import.source` `{session, mode: "test"|"snapshot", source, smtp}` + `secrets: {sessionKey, password?}` | no | – | O9 | **implemented** (§5.10) |
| `import.plan` | job | `import.plan` `{session, options, codeMap}` + `secrets: {sessionKey}` | no | – | O9 | **implemented** (§5.10) |
| `import.migrate` | job | `import.migrate` `{session, options, codeMap, maintenance, resumeOf?}` + `secrets: {sessionKey}` | yes | yes | O9 | **implemented** (§5.10) |
| `import.cleanup` | job | `import.cleanup` `{session}` | no | – | O9 | **implemented** (§5.10) |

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
    "status": "valid"|"unverified"|"invalid"|"failed"|"incomplete", "verifiedAt": "…", "completedAt": "…", "problems": []
  }]
}
```
`valid` only after a successful `backup.verify` (`backup.run` verifies automatically). `failed` = a `FAILED` marker
(agent or cron), `incomplete` = no manifest. `completedAt` = end of the base backup (manifest time + 1 s): the earliest
point-in-time a restore from this backup can reach; `wal.newest` bounds the latest.

`GET /v1/heartbeat/preview` — the exact bytes the next heartbeat would carry (K28), the sender state and the last
attempt; see §5.11.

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
`not_configured`, `not_found`, `disk_full`, `backup_invalid`, `invalid_backup`, `unknown_operation`, `lock_held`,
and since O4 `target_out_of_range`, `restore_failed`, `rollback_failed`, `drill_failed`, `offsite_failed`,
`secrets_missing`; since O5 `release_unknown`, `signature_invalid`, `not_eligible`, `window_closed`, `precheck_failed`,
`image_pull_failed`, `image_load_failed`, `image_missing`, `digest_mismatch`, `agent_rehearsal_failed`,
`rehearsal_failed`, `health_gate_failed`, `rollback_unavailable`.
`error.detail` is redacted English text for the "details" view; the panel shows a translated message per code.

### 5.3 Backup operations (O4)

**`backup.restore`** `{"backup": "<ts>"|"latest", "targetTime"?: "RFC 3339"}` — four-eyes, destructive. Port of
`infra/backup/restore.sh` (which stays as the break-glass path, K33; `ultra-agent ultra restore` only prints where to
find it). Steps:

| Step | Critical | What |
|---|---|---|
| `preflight` | – | backup verifies (manifest + HMAC), `targetTime` ≥ backup `completedAt` and ≤ newest archived WAL (after a WAL switch), postgres data is a named volume (K31: external DB → `not_configured`), free space ≥ current data + 3 × backup + 512 MiB (`disk_full`) |
| `maintenance` | yes | maintenance page on (remembers whether it was already on) |
| `stop` | yes | postgres, s3, api, web, backup containers stopped (agent, proxy, caddy, valkey keep running — caddy serves the maintenance page) |
| `keep` | yes | current pgdata (and s3data when the backup carries objects) **copied** into new volumes `<project>_pgdata_before_restore_<ts>` labelled `net.rdlultra.kept-before-restore=<backup>` — never deleted by the agent |
| `restore` | yes | data volume emptied, base backup stream-decrypted (age) into it, `recovery.signal` + `restore_command` (+ `recovery_target_time`, `recovery_target_action=promote`), objects restored |
| `recover` | yes | postgres started, waits until out of recovery (deadline `ULTRA_RESTORE_TIMEOUT`, default 60 min; FATAL/`recovery ended before target` → `restore_failed`) |
| `finalize` | yes | recovery settings removed, postgres restarted |
| `start` | yes | every stopped service started, health gate |
| `maintenance-off` | yes | only if maintenance was off before |

Each phase is persisted (`state/restore/<job>.json`) before the irreversible part. On failure the step `rollback`
puts the kept volumes back and starts the stack → `ROLLED_BACK` (`error.code: rolled_back`, cause in detail); if that
fails too → `FAILED / rollback_failed`, maintenance stays on, detail names the kept volumes. An agent restart during
a restore runs the same rollback from the persisted phase. Cancellation is honoured only before `stop`.
One-off containers have no capabilities and run as the data owner (postgres 70:70; object store 0:70 — root for the
root-owned files, group 70 to read the backup directory); the backup identity reaches the database extraction via the
read-only restore-secrets projection and the object-store extraction over stdin, never via the environment.
Result: `{backup, targetTime, keptVolumes: [...], objectsRestored, durationSeconds, rolledBack: false,
lastReplayedTransaction?}`.

**`backup.verify` with `drill: true`** — after the normal verification a step `drill` runs a throw-away restore of
the logical dump into an anonymous volume (network none, 2 GiB memory, removed afterwards; production data is never
touched). Result gains `drill`:
`{passed, rtoSeconds, rtoOk (≤ 2 h), rpoSeconds?, rpoOk? (≤ 15 min, from the WAL archive), schemaVersion,
expectedSchemaVersion (manifest), schemaOk, counts: {institution_settings, person, publication, cv_record,
audit_event} (-1 = table missing), lastWrite, at, problems: []}`. A failed drill ends `FAILED / drill_failed` with the
report still in `result.drill`; the report is also stored in the backup's verification record.

**`backup.offsite`** — `params` contain only the non-secret target; credentials travel in the submission's
`secrets` member (`accessKeyId`, `secretAccessKey` for s3; `password` and/or `privateKey` for sftp; missing →
`secrets_missing`).

```json
{"mode": "copy", "backup": "20261105T023000Z", "retentionDays": 90,
 "target": {"kind": "s3", "endpoint": "https://s3.example.org", "region": "eu-central-1", "bucket": "uni-backups",
            "prefix": "rdl/prod", "pathStyle": true}}
{"mode": "test",
 "target": {"kind": "sftp", "host": "backup.example.org", "port": 22, "username": "rdl", "path": "/srv/rdl",
            "hostKey": "ssh-ed25519 AAAA…"}}
```

Validation: endpoint `https://` host without path/user/query (`http://` only for a lab target), bucket name rules,
relative paths of `[A-Za-z0-9._-]` segments without `..`, sftp host key **required and pinned** (`known_hosts`; only
that key's algorithm is negotiated, so a server cannot present a different key).
Runs `rclone` (pinned version + sha256 in the backup image) in a one-off container (70:70, no capabilities, network
`ULTRA_EGRESS_NETWORK`, backups mounted read-only). The rclone configuration is written by the agent and delivered
over the container's **stdin** into `/tmp` (tmpfs); the sftp password is obscured as rclone expects. Steps:
`test` (mode test: write a random object, read it back, compare, delete) — or `verify` (backup valid **and
encrypted**, else `backup_invalid`), `copy` (`rclone copy` + `rclone check --one-way`), `retention` (when
`retentionDays` > 0: remote backup directories older than that are purged; the newest is always kept).
Only encrypted base backups leave the server; the WAL archive is not copied offsite.
Result (copy): `{mode, backup, remote, files, bytes, retentionDeleted: [...], durationSeconds}`;
(test): `{mode, remote, passed, durationSeconds}`. Errors: `offsite_failed`, `backup_invalid`, `secrets_missing`.

**`backup.download`** — `GET /v1/backups/{id}/archive` streams an uncompressed tar
`rdlultra-backup-<id>/{files of the manifest, MANIFEST, MANIFEST.hmac}` with an exact `Content-Length`,
`Content-Type: application/x-tar`, `Content-Disposition: attachment; filename="rdlultra-backup-<id>.tar"`,
`X-Ultra-Backup-Id`, `Cache-Control: no-store`. Only valid, **encrypted** backups (`409 backup_invalid` /
`409 backup_unencrypted`), malformed id → `400 invalid_backup`, unknown → `404`. Nothing else on the backup
volume can be read; there is no generic file endpoint.

### 5.4 Update operations (O5)

Releases are described by the signed manifest `rdlultra.release/v1` that release CI produces
(`infra/release/make-manifest.sh`, signed with `cosign sign-blob --bundle`; `infra/release/README.md`): version,
channel, `minFromVersion` (N-1 rule), per-image `ref` + `digest` (+ per-platform manifest/config digests), third-party
digests, change notes and migration notes in tr/en/az, signing metadata (`publicKeySha256`, `transparencyLog`).
**Nothing is trusted before the signature is verified** with the release public key installed by `install.sh`
(`/opt/rdlultra/config/cosign.pub`, the key embedded in the installer — K29): ECDSA P-256 over the manifest bytes,
Sigstore bundle v0.3 (`messageSignature`) or the legacy cosign bundle; when the manifest says
`transparencyLog: true` the bundle must also carry a `hashedrekord` entry of the same signature and key. Every
image is then pulled **by digest** (or loaded from a verified offline bundle and its image ids compared with the
signed digests), so no unverified image ever runs. Release CI runs the agent image it just built
(`ultra-agent release verify release.json release.json.sigstore.json cosign.pub`) on the signed manifest, so the
agent accepts exactly what CI signs.

**`update.check`** — `GET /v1/updates`. `refresh=1` fetches `channels/<channel>.json` (and
`releases/<version>.json` when `version` is given) plus `.sigstore.json` from `ULTRA_RELEASES_URL` (default
`https://get.rdlultra.net`; `http://` only with `ULTRA_RELEASES_ALLOW_HTTP=true` for a lab site) through a one-off
backup-image container on the egress network (curl, 1 MiB cap, the installation's `HTTPS_PROXY`), verifies it and
caches it in `state/updates/releases/`. Without `refresh` only the cache (re-verified on every read; a tampered
entry is dropped) and the offline bundles in `/opt/rdlultra/updates/` (`infra/release/make-offline-bundle.sh`; tar
entries checked: plain files only, no paths, bounded sizes; manifest verified) are evaluated. Answer:

```json
{"current": "1.3.2", "channel": "stable", "arch": "amd64", "checkedAt": "…", "checkError": null,
 "available": [{"version": "1.4.0", "channel": "stable", "releasedAt": "…", "minFromVersion": "1.3.0",
   "eligible": true, "ineligibleReason": "", "patch": false, "changelog": {"tr": "…", "en": "…", "az": "…"},
   "migrationNotes": {"tr": "", "en": "", "az": ""}, "images": {"api": "ghcr.io/…@sha256:…", …},
   "changed": ["api", "web", "agent"], "signature": {"verified": true, "keySha256": "…", "tlogEntry": true, …},
   "source": "online", "bundle": ""}],
 "latest": {…}, "offline": [{"file", "size", "version", "valid", "error"}],
 "checks": [{"name": "last_backup", "ok": true, "detail": "20261204T023000Z valid"},
            {"name": "disk", "ok": true, "detail": "… MiB free, … MiB needed"},
            {"name": "no_running_jobs", "ok": true}, {"name": "docker", "ok": true}],
 "lastUpdate": {"jobId", "kind": "update|rollback", "from", "to", "state", "at", "agentUpdated", …},
 "rollback": {"available": true, "toVersion": "1.3.2", "fromJob": "j-…", "until": "…", "mode": "images|data"},
 "releasesUrl": "https://get.rdlultra.net", "running": null}
```

`ineligibleReason`: `not_newer`, `version_window` (other major version, or more than one minor version ahead),
`min_from` (current < `minFromVersion`), `platform`, `current_unknown`. Pre-checks: last backup `valid` (or `unverified` nightly backup), free space on the installation
disk ≥ 5 GiB + 1.3 × the last backup, no other job running and the lock free, Docker reachable. A failed fetch keeps
the cache and reports `checkError` (`unreachable`, `signature_invalid`, `not_configured` without a release key).

**`update.run`** `{version, window?: {start, end} (RFC 3339, ≤ 24 h), patchOnly?: bool}` — destructive. Steps:

| Step | Critical | What |
|---|---|---|
| `checks` | – | manifest of `version` (cache or offline bundle) verified again; N-1 eligibility, `patchOnly` → patch versions only, inside `window`, pre-checks; target image references computed (`ref@digest`, a registry mirror in use is kept) |
| `images` | – | pull by digest (`digest_mismatch` if the pulled image does not carry the signed digest) or `docker load` of the bundle's `images.tar` + image-id check; a new agent image is rehearsed (`ultra-agent version` must equal the manifest version) and the release's deployment templates are exported from it (`ultra-agent templates export`) |
| `backup` (+ verify steps) | – | pre-update backup, verified |
| `rehearsal` | – | migration rehearsal: throw-away database (backup image, initdb, `pg_restore` of the pre-update dump) and valkey on the internal network `<project>_rehearsal`; the **new API image** runs against it with the live environment, `APP_SCHEDULING_ENABLED=false`, until ready; the Flyway version reached is recorded. Nothing of production is touched; a failure ends the job `FAILED / rehearsal_failed` with the stack unchanged |
| `maintenance` | yes | configuration snapshot (`ultra.env` and the managed files), maintenance page on |
| `snapshot` | yes | api, web, backup stopped; schema version read; WAL segment switched and its name recorded; postgres stopped; **cold copy** of the data volume into `<project>_pgdata_before_update_<ts>` (label `net.rdlultra.kept-before-update=<job>`, never deleted by the agent) |
| `swap` | yes | release templates installed (compose, Caddyfile, backup scripts, …), `ultra.env` image pins and `ULTRA_VERSION` rewritten atomically, services recreated with `docker compose up -d --no-deps --pull never` in phases (postgres valkey s3 → api → web caddy backup), each phase waited healthy |
| `health` | yes | health gate: every service healthy, then from the frontend network API readiness, `/actuator/health/signin` (synthetic sign-in: account lookup, password hash, Valkey failure counter, no writes), web `/tr` and a public page `/tr/publications`; schema version after |
| `maintenance-off` | yes | only if maintenance was off before |
| `agent` | yes | agent hand-over when the release changes the agent image (below) |

Every phase is persisted (`state/update/<job>/state.json`) before the irreversible part. **On failure after
`maintenance`** the agent rolls back on its own (K30 exception, no approval): previous configuration and image pins,
the pre-update data put back (cold copy; archived WAL written by the failed release is moved to
`wal/.abandoned-<job>/`), services recreated, health checked, maintenance off → `ROLLED_BACK`
(`error.code: rolled_back`, cause in detail). A diagnostic bundle (as `diag.bundle`) is attached to the job as its
artifact. If the rollback fails too → `FAILED / rollback_failed`, maintenance stays on, detail names the kept
volume and configuration snapshot. An agent restart during an update resumes from the persisted phase: before the
switch → nothing changed (`FAILED`), switched but not yet healthy → the same rollback, healthy → the update is
completed. Result: `{kind, from, to, backup, schemaBefore, schemaAfter, keptVolume, agentUpdated, warnings,
hostActionRequired}` — `hostActionRequired` lists `socket-proxy-policy` / `socket-proxy-image` when the release
changes the docker-socket-proxy policy or image: the agent never recreates the proxy (it holds the Docker socket);
the administrator re-runs `install.sh` (or `upgrade.sh`) on the host.

**Agent self-update (hand-over).** The agent cannot replace its own container from inside a step it is running.
After the stack is healthy on the new release and `ultra.env` pins the new `AGENT_IMAGE`, the agent starts a
detached, labelled helper container (backup image, docker compose through the proxy) that runs
`docker compose up -d --no-deps ultra-agent` and then waits up to `ULTRA_HANDOVER_TIMEOUT` (180 s) for the new agent
to acknowledge. The old agent stops with the job `RUNNING` and the lock held. The new agent recovers the job with
the resume hook, compares its own container image with the release's agent image and writes the acknowledgement;
the job ends `SUCCEEDED` with `agentUpdated: true`. Without an acknowledgement the helper puts the previous
`AGENT_IMAGE` back and recreates the previous agent, which completes the job with the warning `agent_not_updated`
(the stack itself stays on the new release). The **backup image** is an ordinary pinned image: it is replaced in the
`swap` step (the nightly `backup` service is recreated with it) and every later job container uses the new one; the
update's own helper containers use the target backup image. The docker-socket-proxy is never replaced by the agent
(see `hostActionRequired`).

**`update.rollback`** `{toVersion?}` — four-eyes (K30), destructive. Offered for 7 days after the last successful
update (`GET /v1/updates` → `rollback`; otherwise `rollback_unavailable`). Mode `images` when the update did not
change the schema (previous configuration and images only, data kept); mode `data` when it did (Flyway only goes
forward): the cold copy taken before the update is put back and the WAL archived since is moved back from
`.abandoned` — **writes made after the update are discarded**, which the panel states before the request. Same
`maintenance` … `maintenance-off` steps (a fresh cold copy of the current data is kept first), same automatic
recovery on failure, same agent hand-over when the agent image changes.

`ultra update <version> -r REASON` and `ultra updates [--refresh]` are the host CLI equivalents; a CLI rollback is
not offered (four-eyes) — `infra/upgrade/upgrade.sh` stays the break-glass path (K33).

### 5.5 Configuration operations (O3)

Infrastructure settings (kurulum-yonetimi §3) are owned by the API (`ops_setting`, versioned and audited) and sent
to the agent as one typed document. The agent never reads the database: it renders the managed configuration files
from the **templates of its own release** (`/usr/share/rdlultra/templates`, shipped in the agent image; the host CLI
takes `--templates`), validates them, writes them atomically, recreates only the affected services, runs a health
gate and puts the previous files back on failure. There is no endpoint that writes an arbitrary file or text: the
only inputs are the typed fields below, and the only outputs are the files in the table.

**Settings document** (`rdlultra.settings/v1`; unknown fields → `400 invalid_params`):

```json
{
  "site":  {"domain": "arastirma.example.edu.tr", "additionalDomains": ["www.arastirma.example.edu.tr"], "ipAccess": false},
  "tls":   {"mode": "acme", "acmeEmail": "bilgiislem@example.edu.tr", "acmeCa": "letsencrypt",
            "acmeDirectory": "", "acmeCaRoot": "", "trustedProxies": []},
  "proxy": {"httpProxy": "", "noProxy": ""},
  "backup": {"time": "02:30", "retentionDays": 35},
  "resources": {"postgres": {"memory": "4g", "cpus": 2}, "api": {"memory": "2g", "cpus": 2}, "web": {"memory": "1g", "cpus": 1},
                "valkey": {"memory": "768m", "cpus": 1}, "s3": {"memory": "1g", "cpus": 1},
                "caddy": {"memory": "512m", "cpus": 1}, "backup": {"memory": "1g", "cpus": 1}},
  "fleet": {"heartbeat": true}
}
```

| Field | Rule |
|---|---|
| `site.domain` | lower-case DNS name (≤ 253, labels `[a-z0-9-]`, ≥ 2 labels, no IP); empty = no domain: the site is `https://<serverIp>` with a temporary self-signed certificate and `tls.mode` must be `internal` |
| `site.additionalDomains` | ≤ 10 further names (same rule, distinct from `domain`); each answers with a permanent redirect to `https://<domain>` |
| `site.ipAccess` | also serve `https://<serverIp>` (self-signed, same routes) — used by the setup wizard so the panel stays reachable while the domain is switched; recommended off afterwards |
| `tls.mode` | `acme` (certificate from an ACME CA, Let's Encrypt by default) · `internal` (Caddy's local CA, self-signed) · `external` (TLS is terminated by a reverse proxy / WAF in front; Caddy serves plain HTTP on port 80 and trusts `X-Forwarded-For` only from `trustedProxies`). `custom` (O6: a certificate staged with `cert.upload`, referenced by `tls.customCertSha256` = SHA-256 of the leaf (64 hex); `tls.customCaRoot` = optional PEM of the private CA root the site probe trusts, certificates only, ≤ 64 KiB; §5.6). The enum is closed, an unknown mode is `invalid` |
| `tls.acmeEmail` | required for `acme` (ACME account address) |
| `tls.acmeCa` | `letsencrypt` · `letsencrypt-staging` (test certificates, not trusted by browsers — pre-check only) · `custom` (`acmeDirectory` = `https://` URL of an institutional ACME CA, `acmeCaRoot` = optional PEM bundle of its root(s), ≤ 64 KiB, certificates only) |
| `tls.trustedProxies` | `external` only, required there: 1–20 CIDRs or addresses of the TLS-terminating proxy |
| `proxy.httpProxy` / `noProxy` | outbound proxy (`http://` or `https://` URL without credentials in the path) used by the agent's own downloads (release check, offsite copy), comma list of exclusions |
| `backup.time` | `HH:MM` (UTC) of the nightly fallback backup (`backup` service, K33) |
| `backup.retentionDays` | 1–3650; local backups older than this are removed (offsite retention stays in the offsite target settings, `ops_backup_settings`) |
| `resources.<service>` | `memory` = `^[1-9][0-9]{0,5}[mg]$` (≥ 64m), `cpus` 0.25–64; services `postgres, api, web, valkey, s3, caddy, backup` |
| `fleet.heartbeat` | (O8, K28) the institution's heartbeat decision, exactly `{heartbeat: bool}`. Absent = a document from before O8: the agent sends nothing (`awaiting_settings`) until the API records the decision (§9.12). A fresh bootstrap writes `true`. Renders no file; the sender reads the installed `settings.json` |

Problems are `{field, code, detail}` with `code` ∈ `required`, `invalid`, `too_many`, `out_of_range`, `not_allowed`,
`duplicate`, and the validation codes `caddy_invalid`, `compose_invalid` (field empty, redacted tool output in
`detail`).

**Managed outputs** (paths relative to `/opt/rdlultra/config`):

| Path | From | Applied by |
|---|---|---|
| `caddy/Caddyfile` | `templates/caddy/Caddyfile.tmpl` (Go `text/template`) | caddy recreated |
| `caddy/acme-ca-root.pem` | `tls.acmeCaRoot` (only for `acmeCa: custom` with a root; removed otherwise) | caddy recreated |
| `ultra.env` — the settings keys only | `templates/config/settings.env.tmpl`: `DOMAIN ACME_EMAIL SERVER_IP SITE_ADDRESS TLS_ARG DEFAULT_SNI PUBLIC_BASE_URL BACKUP_AT BACKUP_RETENTION_DAYS HTTP_PROXY HTTPS_PROXY NO_PROXY` and `<SVC>_MEM_LIMIT` / `<SVC>_CPUS`; every other line (image pins, version, project) is kept byte for byte | per key: `BACKUP_*` → backup; `<SVC>_*` → that service; `DOMAIN ACME_EMAIL SITE_ADDRESS TLS_ARG DEFAULT_SNI` → caddy (`SITE_ADDRESS`/`TLS_ARG`/`DEFAULT_SNI` only keep a pre-O3 Caddyfile working); `PUBLIC_BASE_URL`, proxy keys, `SERVER_IP` → no restart (seed of the API/web resp. read by the agent at use) |
| `caddy/tls/custom.crt`, `caddy/tls/custom.key` (0600) | `tls.mode: custom`: the staged certificate `tls.customCertSha256` from the store (§5.6), re-validated for the site names; removed in other modes | caddy recreated |
| `caddy/tls/custom-ca-root.pem` | `tls.customCaRoot` (trusted by the site probe only) | – |
| `settings.json` | `{schema, version, source, appliedAt, jobId, settings}` — the installed document (`source`: `applied` or `bootstrap`; hashed into `baseSha256`, not listed in `files`) | – |

`serverIp` is a host fact written by `install.sh` (`SERVER_IP` in `ultra.env`); it is not a setting.

**`config.current`** — `GET /v1/config`:

```json
{"settingsVersion": 7, "source": "applied", "appliedAt": "…", "jobId": "j-…",
 "settings": { /* document above */ }, "baseSha256": "<hex>",
 "host": {"serverIp": "203.0.113.10"}, "templates": "0.3.0"}
```

`source` = `applied` (from `settings.json`), `derived` (an installation that never applied settings: derived from
`ultra.env` — `DOMAIN`, `ACME_EMAIL`, `TLS_ARG=internal`, `BACKUP_*`, `HTTP_PROXY`, limits; `settingsVersion: 0`) or
`bootstrap` (written by `ultra-agent config bootstrap` during installation; `settingsVersion: 0`).
`baseSha256` = SHA-256 over `path NUL sha256(content) LF` of every managed output in path order (`ultra.env`
contributes only its settings keys, so an update's new image pins do not change it); a missing file contributes
`path NUL "-" LF`.

**`config.render`** — `POST /v1/config/render` `{settingsVersion: int ≥ 0, settings}` (synchronous, ≤ 30 s: the
throw-away validation containers run inside the call):

```json
{"valid": true, "settingsVersion": 8, "baseSha256": "<current>",
 "files": [{"path": "caddy/Caddyfile", "action": "update", "sha256": "<new content>", "diff": "--- a/caddy/Caddyfile\n+++ b/caddy/Caddyfile\n@@ …"},
           {"path": "ultra.env", "action": "unchanged", "sha256": "…", "diff": ""}],
 "services": ["caddy"],
 "checks": [{"name": "schema", "ok": true}, {"name": "caddy", "ok": true, "detail": ""}, {"name": "compose", "ok": true, "detail": ""}],
 "problems": []}
```

`action` ∈ `create`, `update`, `delete`, `unchanged`; `diff` is a unified diff (3 lines of context; `ultra.env` shows
only lines that are settings keys). `services` = what `config.apply` would recreate. Checks: `schema` (rules above),
`caddy` (`caddy validate --adapter caddyfile` of the rendered file in a throw-away container of the installation's
`CADDY_IMAGE`, network none, tmpfs `/data` + `/config` because `tls internal` provisions the local CA while validating; the detail keeps only error lines), `compose` (`docker compose config -q` of the installed compose files with the rendered
`ultra.env`, in a backup-image helper, network none). When Docker cannot be reached the two checks are
`{ok: false, detail: "docker_unavailable"}` and `valid` is false. Nothing is written.

**`config.apply`** `{settingsVersion: int ≥ 1, settings, expectSha256}` — destructive (lock), not four-eyes. Steps:

| Step | Critical | What |
|---|---|---|
| `render` | – | `expectSha256` must equal the current `baseSha256` (else `FAILED / config_conflict`: someone applied or an update changed the files since the preview); render + schema |
| `validate` | – | `caddy` and `compose` checks as in `config.render` (`FAILED / config_invalid`); nothing changed yet |
| `write` | yes | snapshot of every managed output into `state/config/<job>/before/`, state persisted (`state/config/<job>/state.json`), then each changed file written atomically (same directory + rename), `settings.json` last |
| `recreate` | yes | the affected services recreated with `docker compose up -d --no-deps --force-recreate --pull never <services>` (backup-image helper, as in §7 O5) and waited healthy; no service affected → step skipped |
| `health` | yes | every service healthy, API readiness and web from the frontend network, then the **site probe** from a throw-away container on the frontend network that resolves the site to Caddy (`curl --connect-to <host>:443:caddy:443`): `GET https://<domain>/api/v1/setup/status` must answer 200 with a certificate valid for the name — chain verified against the system roots (`letsencrypt`), the configured `acmeCaRoot` (`custom`), or only its issuer checked to be the staging CA (`letsencrypt-staging`); `internal` without verification; `external` over `http://<domain>` (port 80); each additional domain must answer (2xx/3xx) the same way; with `ipAccess` also `https://<serverIp>`. The probe retries until `ULTRA_CONFIG_SITE_TIMEOUT` (default 180 s; certificate issuance happens here) |
| `rollback` | yes | only on failure after `write`: the snapshot is put back byte for byte (outputs that did not exist are removed), the same services recreated, health gate (services + internal probes); then the previous site is probed for at most 120 s — a failing previous-site probe is logged as a warning and does not turn the rollback into `rollback_failed` (the previous files are back; e.g. a certificate may still be renewing) |

Result: `{settingsVersion, files: [changed paths], services, probes: [{url, ok, detail}], durationSeconds,
rolledBack: false}`. A failure after `write` ends **`ROLLED_BACK`** (`error.code: rolled_back`, `error.detail` =
`<cause code>: <detail>`, cause code e.g. `health_gate_failed`, `recreate_failed`); `result` then carries
`{rolledBack: true, cause, settingsVersion, restoredVersion}`. If the rollback fails too → `FAILED /
rollback_failed` (detail names the snapshot directory). An agent restart during `write`…`health` resumes the job
(resume hook): the snapshot is put back and the job ends `ROLLED_BACK` (`interrupted`). Job error codes added:
`config_conflict`, `config_invalid`, `health_gate_failed`, `recreate_failed`.

Implementation notes (agent 0.3): `files[].sha256` of `ultra.env` is the hash of its settings-key lines (as in
`baseSha256`), `""` for `delete`; a settings key missing from `ultra.env` counts as the `compose.prod.yaml` default
when deciding `services`. With schema problems `files` and `services` are empty and the `caddy` / `compose` checks are
`{ok: false, detail: "not run (schema problems)"}`; `caddy_invalid` / `compose_invalid` problems are added only when
the tool itself rejected the files (not for `docker_unavailable`). A skipped `recreate` step is recorded `SKIPPED`
(detail `no service affected`). Job containers: `caddycheck`, `composecheck`, `recreate`, `probe`, `siteprobe`,
`rollbackrecreate`, `rollbackprobe` (`resumerecreate`, `resumeprobe` after a restart). A failure while taking the
snapshot (nothing written yet) ends `FAILED`, not `ROLLED_BACK`. The site probe of the rollback uses
`min(120 s, ULTRA_CONFIG_SITE_TIMEOUT)`.

**Updates keep the settings.** `settings.json` and `caddy/acme-ca-root.pem` are part of the configuration snapshot of
`update.run` / `update.rollback` (`managedFiles`). An update does not copy `Caddyfile.tmpl` into the configuration: in
the `swap` step it **renders** the new release's `caddy/Caddyfile.tmpl` and `config/settings.env.tmpl` with the
installed settings (`settings.json`, or derived from `ultra.env`), so a domain, TLS mode or resource limit set in
the panel survives every update, and a rollback restores the previous rendering with the snapshot.

**Installation.** `install.sh` renders the first configuration with the same code: `ultra config bootstrap
--templates DIR --config-dir /opt/rdlultra/config [--domain D --email E] --server-ip IP [--http-proxy URL]`
(host CLI, i.e. the agent binary copied from the verified image; `ultra-agent config bootstrap …` inside the agent image
is the same command). When `settings.json` exists the stored settings win and the setting flags are ignored with a
warning (the panel owns them; idempotent re-run; `--server-ip` is a host fact and always written). Without it the
document is derived from an existing `ultra.env` and the flags are applied on top (`--domain` → `tls.mode: acme`,
Let's Encrypt; `--email` is then required); `settings.json` is written with `version: 0, source: bootstrap`.

### 5.6 Certificates (O6)

**`cert.upload`** — `POST /v1/certs/upload` (signed query, body ≤ 256 KiB, `{certPem, keyPem, caRootPem?, domains?}`).
The chain (leaf first) and the private key are validated; `domains` defaults to the installed site names
(`site.domain` + `additionalDomains`). Answer `200 {ok, problems: [{code, detail}], warnings: [{code, detail}],
cert: CertInfo|null, domains}`; `400 invalid_params` for a malformed request. Codes:

| Problem (refused) | Meaning |
|---|---|
| `cert_missing`, `cert_invalid`, `too_large` | no / unreadable `CERTIFICATE` block (a key pasted into the certificate field is refused, never stored as "certificate") |
| `key_missing`, `key_invalid`, `key_encrypted`, `key_unsupported`, `key_weak` | the key is absent, unreadable, password-protected, not RSA/ECDSA/Ed25519, or RSA < 2048 / ECDSA < 256 |
| `key_mismatch` | the key does not belong to the leaf |
| `chain_order` | a certificate is not signed by the next one |
| `not_server_cert` | the first certificate is a CA, or its extended key usage excludes TLS server auth |
| `cert_expired`, `cert_not_yet_valid` | any certificate of the chain outside its validity |
| `san_mismatch` | the leaf does not cover every site name (wildcards one label deep) |
| `ca_root_invalid` | `caRootPem` is not a PEM bundle of CA certificates |

Warnings (accepted): `self_signed`, `chain_untrusted` (does not verify against the system roots or `caRootPem`; the
site probe of `config.apply` will then fail unless `tls.customCaRoot` is set), `expires_soon` (< 30 days).

When there are no problems the bundle is **staged** on the host: `secrets/certs/<sha256>/` with `key.pem` (0600, written
first), `chain.pem`, `meta.json` (CertInfo, written last = complete); the secrets directory is root-only 0700. The store
keeps the 5 newest uploads plus the certificate the installed settings use. Nothing live changes: the settings then
refer to the certificate by fingerprint (`tls.mode: custom`, `tls.customCertSha256`), and `config.apply` renders the
managed outputs `caddy/tls/custom.crt` (chain) and `caddy/tls/custom.key` (**0600**) with the usual snapshot, health
gate and automatic rollback (§5.5; the rollback restores the previous files byte for byte). The site probe of the
health gate verifies the served chain with the system roots + `tls.customCaRoot` and pins the leaf fingerprint, so a
certificate that passes validation but cannot be verified by clients ends `ROLLED_BACK`. The private key is never
returned, logged, part of the settings document, the API database, the audit, the settings history or an export; it
transits the API once (request body, not persisted).

`CertInfo` = `{sha256, subject, issuer, serial, notBefore, notAfter, daysLeft, sans, keyType, keyBits, chainLength,
selfSigned, uploadedAt?}`.

**`cert.status`** — `GET /v1/certs` (signed query; probe from a throw-away container on the frontend network through
Caddy, ≤ 25 s per name; `503 cert_status_unavailable` when the probe cannot run). Answer
`{checkedAt, mode, targets: [{name, kind: domain|ip, ok, error, leaf: CertInfo|null, chain: [{subject, issuer,
notAfter}], chainOk, chainDetail, nameOk}], installed: CertInfo|null (custom mode), acme: {stuck, detail}}`.
`acme.stuck` (ACME mode only): a served certificate with < 20 days left (Caddy renews at a third of the lifetime), no
certificate, or one that does not cover the name.

### 5.7 Secret rotation (O6)

`secret.rotate` `{secret: "db"|"agent"|"kek"}` (job, destructive, global lock; `kek` is four-eyes). Every rotation is
**write-ahead** (the new value is persisted before it is used), two-phase (add new → users switch → remove old),
persisted per phase in `agent/state/secret/<job>/state.json` and **resumed** after an agent restart (`Resume`). Values
never appear in job logs, results, errors or the API (redaction + no echo); SQL never contains a password.

Files (root-only `secrets/`, 0600) and their projections in `secrets/runtime/<service>/` (the directory gates access;
files written by the agent are root-owned 0444, `install.sh` writes them service-owned 0400):

| Master | Projection |
|---|---|
| `db_password` | `api/DB_PASSWORD`, `postgres/POSTGRES_PASSWORD`, `backup/PGPASSWORD` |
| `agent_hmac.key` (+ `agent_hmac.next.key`) | `api/ULTRA_AGENT_HMAC_KEY` (+ `api/ULTRA_AGENT_HMAC_KEY_NEXT`) |
| `kek.b64` (+ `kek.next.b64`) | `api/APP_KEK_BASE64` (+ `api/APP_KEK_NEXT_BASE64`) |
| `kek_history.json` | `api/APP_KEK_HISTORY` |

The API reads its directory as a Spring config tree mounted at `/run/secrets/ultra`; `MasterKey` and `AgentClient`
re-read the key files (`app.security.kek-dir`, `app.ops.agent.key-dir`, prod default `/run/secrets/ultra`), so key
changes need no restart.

**`db`** — steps `preflight` (database reachable with the current password) → `prepare` (snapshot of the master and
projections into `state/secret/<job>/before`, new 32-character password into `db_password.next`) → `alter`
(`ALTER ROLE rdlultra WITH PASSWORD '<SCRAM-SHA-256 verifier>'` through `psql` in a backup-image container on the stack
network; the authenticating password is line 1 of stdin, the statement carries only the verifier) → `write`
(projections api, postgres, backup, each recorded before it is written; then the master) → `restart` (api recreated,
health gate). Any failure → `rollback`: the master and exactly the projections written so far are restored; if the
database no longer accepts the old password the role is altered back; the api is restarted if it was; health gate →
`ROLLED_BACK` (else `FAILED rollback_failed`). Result `{secret, restarted, durationSeconds}`.

**`agent`** — `stage` (new key → `agent_hmac.next.key` + `api/ULTRA_AGENT_HMAC_KEY_NEXT`; the agent accepts both) →
`switch` (waits until a request signed with the new key id arrived after staging; 5 min;
timeout → the next files are withdrawn, `ROLLED_BACK`, cause `api_not_switched`) → `promote` (new key
becomes `agent_hmac.key` / `ULTRA_AGENT_HMAC_KEY`, next files removed) → `verify` (soft). Result
`{secret, oldKeyId, newKeyId, warnings}`. Resuming after a restart keeps the overlap (both keys accepted).

**`kek`** (four-eyes) —
1. `preflight`: a `valid` backup not older than 26 h (`precheck_failed`), the API's secret directory present.
2. `generate`: a new 32-byte KEK → `kek.next.b64` + `api/APP_KEK_NEXT_BASE64` (an existing next key is reused: a
   resubmission continues the same rotation). From now on the API **seals** new values with the next key.
3. `reseal`: waits for the API's report `POST /v1/secrets/kek/report {jobId, phase: "resealed", kid, counts, ledger,
   error?}` (body ≤ 64 KiB; `404 not_found` unknown job, `409 kek_phase_mismatch` wrong phase; `200 {accepted}`), stored
   as `report-resealed.json` so a restart does not lose it. Timeout `ULTRA_KEK_RESEAL_TIMEOUT` (default 2 h) →
   `FAILED reseal_timeout`; a reported error → `FAILED reseal_failed`. Both keys stay; resubmitting continues.
4. `promote` (idempotent): the old KEK is appended to `kek_history.json` (every entry sealed with the **new** KEK,
   AES-256-GCM, AAD `rdlultra-kek-history:<kid>`), then the new KEK becomes `kek.b64` / `APP_KEK_BASE64`, then the next
   files are removed.
5. `confirm`: waits for the report `phase: "retired"` (API re-loaded the ring, re-sealed late writes); timeout → only
   the warning `api_not_confirmed`.

Result `{secret: "kek", oldKid, newKid, counts: {<purpose>: {resealed, current, shredded, unreadable}}, ledger,
historyEntries}`. There is no automatic revert after `generate` (forward-only; the old key stays readable in the
history).

**KEK ids and sealed values.** `kid` = hex of the first 4 bytes of SHA-256(`"rdlultra-kek-id:"` ‖ key). Sealed values
are `0x52 0x4B 0x01` ‖ kid (4 bytes) ‖ nonce (12) ‖ ciphertext + tag (AES-256-GCM, AAD = purpose); values sealed before
O6 have no header and are opened by trying the keys. Retired keys are **open-only**: a restored pre-rotation backup
stays readable, and the API's hourly sweep re-seals such values under the current KEK. MAC tokens (unsubscribe links,
contact-form tokens) verify with retired keys for `app.security.kek-mac-grace` (P90D). The KVKK erasure ledger (outside
the database and the backups) accepts entries signed with any ring key and is **re-chained** under the new KEK during
the re-seal (the previous file is kept as `erasure-ledger.jsonl.pre-<kids>-<epoch>`).

**`GET /v1/secrets`** (`secret.status`) → `{kek: {currentKid, nextKid, history: [{kid, retiredAt}], historySealedWith,
macGraceDays, rotation: {jobId, phase, oldId, newId, stagedAt}|null}, agentKey: {currentId, nextId, rotation}, db:
{rotation}}` — ids only.

### 5.8 Hardening, diagnostics and break-glass (O7)

**`hardening.audit`** (non-destructive, no lock). Steps `prune` → `checks` → `store`. `prune` applies the state
retention (`PruneState`, also at agent start and every 6 h): settled `config.apply` snapshots never keep a copy of the
certificate key (they hold `caddy/tls/custom.key.storeref = {store, sha256}`, a reference into `secrets/certs/`, and
are removed after 30 days); key copies in update snapshots are removed after the 7-day rollback window + 1 day; the
database password snapshots of `secret.rotate` (`state/secret/<job>/`) are removed as soon as the rotation is settled
(after a FAILED rotation after 7 days). Optional `hostFacts` (collected by `ultra audit` as root on the host: `sshd -T`,
ufw/firewalld/nftables/iptables, `timedatectl`, `/proc/net/tcp{,6}` listeners) are stored in
`state/hardening/host-facts.json` and used for 8 days. Result (`rdlultra.hardening/v1`, stored in
`state/hardening/latest.json`):

```json
{"schema": "rdlultra.hardening/v1", "at": "…", "jobId": "j-…", "version": "1.0.0", "agentVersion": "1.0.0",
 "counts": {"pass": 15, "warn": 2, "fail": 1, "skip": 1},
 "checks": [{"id": "published_ports", "category": "network", "status": "fail", "summary": "1 ports are published besides 80/443",
             "facts": {"ports": ["postgres 0.0.0.0:15432→5432/tcp"]}, "remediation": "remove the extra `ports:` entries …"}],
 "prune": {"keyCopies": [], "configSnapshots": [], "secretSnapshots": [], "errors": []}, "hostFactsAt": "…"}
```

Check ids (stable; panel texts by id): `secrets_permissions`, `published_ports`, `host_ports`, `socket_proxy_policy`,
`container_hardening`, `image_pins`, `tls`, `hsts`, `backup_fresh`, `restore_drill`, `kek_history`, `kept_volumes`,
`snapshot_leftovers`, `clock`, `disk`, `agent_version`, `host_actions`, `ssh`, `firewall`. Results hold paths below
`/opt/rdlultra`, counts, key ids, image references and durations — never secret values or personal data.
`GET /v1/hardening` → `{"result": <latest or null>, "leftovers": {"keyCopies": [], "secretSnapshots": []}}` (what the
retention would remove now).

**`diag.bundle`** (O7 additions). Entries: `versions.json` (release, agent, schema version), `containers.json` (state,
health, restarts, image — no environment), `hardening.json`, `audit-summary.json` (action counts of 30 days),
`jobs.json` + `jobs/<id>.log` (log tails of the 20 newest jobs), `logs/<service>.log`, the allow-listed config files,
`status.json`, `backups.json`, `manifest.json`. Every entry goes through the strict redactor: every value of every file
under `secrets/` (literal match), the pattern rules of §6, and the words of person and user names read from the
database for this bundle only (kept in memory). Tested with seeded secrets, e-mail addresses and names
(`TestDiagBundleStrictRedactionLeaksNothing`).

**`admin.reset_mfa`** `{email, tokenSha256}` (cliOnly, destructive). The CLI generates the one-time enrolment token,
prints it once and sends only its SHA-256. Steps `database` (starts postgres if it is stopped — works while api/web
are down), `lookup` (account must exist and not be DISABLED → `409 conflict`), `reset` (critical): one transaction
clears the second factor, ends sessions (`sessions_valid_from = now()`), invalidates earlier enrolment tokens, inserts
the new `MFA_ENROLMENT` token (24 h), writes audit event `ops.break_glass.mfa_reset` (`changes: {source: "cli",
actor, jobId}`) and a row in `ops_break_glass` (the API notifies the other operators).

### 5.9 Migration package (O7)

**`migration.export`** (four-eyes; destructive because it takes the lock and a full backup). `secrets:
{"passphrase": "…"}` (12–1024 bytes; redacted from every log). Steps `preflight` (no staged next KEK / agent key, the
required secrets exist, disk space), `backup` (a new full backup), `collect`, `package`. Artifact
`rdlultra-migration-<installation8>-<ts>.ultra`, kept 24 h (`Content-Type: application/octet-stream`).

Package = tar, in this order:

```
manifest.json   rdlultra.migration/v1: createdAt, jobId, source {installationId, version, channel, agentVersion, domain,
                tlsMode, settingsVersion, schemaVersion}, keys {kekKid, kekHistoryKids, agentKeyId}, backup {id},
                crypto {kdf: pbkdf2-hmac-sha256, iterations: 600000, salt, cipher: aes-256-gcm-stream64k, keyCheck},
                contents (names inside secrets.enc, no values), files [{path, size, sha256}]
manifest.hmac   hex HMAC-SHA256(macKey, manifest.json)
secrets.enc     "RDLUMIG1" || STREAM chunks (64 KiB, AES-256-GCM, nonce = uint88 counter || final flag, AAD = magic)
backup/<id>/... the backup files as written by backup.sh, top level and pgdata/ (age-encrypted, own manifest + HMAC)
```

Key material = PBKDF2-HMAC-SHA256(passphrase, salt, iterations, 64 bytes): `encKey` = first 32, `macKey` = last 32;
`keyCheck` = HMAC(macKey, "rdlultra-migration/v1 keycheck")[:16]. Inside `secrets.enc` (tar): `secrets/<name>` (KEK,
KEK history, DB/Valkey/S3 passwords, agent HMAC key, backup HMAC key and age identity/recipients, public internal
token — not the setup token), `secrets/certs/<sha>/*`, `config/caddy/tls/*` (incl. `custom-ca-root.pem`),
`config/settings.json`, `config/installation-id`, `db-config.json` (active `ops_setting` version and `app_setting`
sections + versions, for the import check), `ledger/erasure-ledger.{jsonl,head}`. Standard library only (K32).

Verification (`ultra migration verify|unpack`, no agent needed): key check → `wrong_passphrase`; manifest HMAC →
`tampered`; version policy (same major version, target ≥ source) → `version_incompatible`; every file's path, size and
SHA-256 → `tampered`; GCM → `tampered`. CLI exit codes: 4 wrong passphrase, 5 tampered/invalid, 6 version, 7 conflict.

`ultra migration unpack FILE --home /opt/rdlultra [--domain D] [--target-version V]` (root): refuses existing secrets
(conflict) unless `--force`; writes secrets (0600), certificates, `settings.json` (with `--domain`: version + 1,
`source: "migration"`, additional names dropped, a custom certificate that does not cover the new name switches the
TLS mode to `acme` when an ACME e-mail exists, else `internal`), stages the backup in `backups/base/<id>` and
`agent/state/migration/{pending.json, import/}`. **`migration.import`** (cliOnly): phase `prepare` stops
postgres/api/web/backup, clears this server's WAL archive and loads the ledger into the API's ledger volume; then
`backup.restore` (break-glass from the CLI) restores the package's backup; phase `finish` checks the restored
`ops_setting` version and `app_setting` sections against `db-config.json` and writes `imported.json`. `install.sh
--restore` runs unpack → `config bootstrap` → stack up → import → a first full backup (infra/README.md).

### 5.10 rdl-sis import (O9)

The migration tool (`tools/migrate-rdlsis`, image `MIGRATE_IMAGE` from the signed release manifest; agent env
`ULTRA_MIGRATE_IMAGE` as fallback) runs in one-off job containers (user `70:0`, memory 2 GiB source / 3 GiB target,
read-only root, no capabilities). Each session has a host directory `/opt/rdlultra/import/<session>/` (0770), mounted at
`/work` and nothing else. Containers are **never dual-homed**: the source container sits on the egress network (no
network at all for an uploaded dump) and cannot reach Ultra's database; the plan/migrate containers sit on the stack
network and only read the snapshot. Secrets reach the tool on stdin only (`--secrets-stdin`: `sourcePassword`,
`snapshotKey`, `targetPassword` read by the agent from `secrets/db_password`, `sourceCaPem`). The tool prints
`@@phase <name>` lines (recorded as job steps) and writes `/work/runs/<jobId>/result.json` (≤ 8 MiB), which becomes
the job result; exit code 0 = ok, 2 = blocking finding (job `FAILED` with the tool's error code), 1 = tool failure.
Plan and migrate jobs also attach the run's reports as a zip artifact (`rdlultra-import-<cmd>-<job>.zip`, ≤ 512 MiB:
`report.md`, `metrics.csv`, `coverage.csv`, `issues.csv` — **personal data**). All parameter objects are decoded with
unknown fields rejected; one job per session at a time (`409 session_busy`).

* **`import.source`** `{session, mode, source: {kind: "connection", host, port, database, username, tls, caPem?} |
  {kind: "upload"}, smtp}`. `test` runs `check-source` (read-only session, a DDL probe that must fail with SQLSTATE
  25006 and is always rolled back, role privileges, rdl-sis Flyway V1–V20 → `supported|older|newer|unknown|not_rdlsis`,
  counts, optional SMTP settings with the password sealed under the session key: AES-256-GCM, AAD
  `rdlultra-import-smtp`, field `passwordSealed`). `snapshot` reads the source once (REPEATABLE READ) into
  `snapshot.bin`: `RDLSNAP1` + file id, 1 MiB AES-256-GCM chunks (AAD = file id + index + final flag) of gzip'd typed
  JSON. With `kind: "upload"` the tool restores `source.dump` into a throw-away PostgreSQL inside its own container
  (custom/tar/plain; compressed or zip dumps → `dump_compressed` / `dump_unsupported`) and snapshots that; `test` is
  not offered for uploads. Missing secrets → `secrets_missing`; uploads without a dump → `no_upload`.
* **`import.plan`** `{session, options: {locale, passwords: "keep"|"invite", migrationDate?}, codeMap: [{domain, value,
  code|null, skip}] (≤ 5000)}`: the whole migration from the snapshot in one transaction, rolled back. No snapshot →
  `no_snapshot`; wrong key → `snapshot_key_mismatch`; tampered file → `snapshot_corrupt`.
* **`import.migrate`** (four-eyes) adds `maintenance` and `resumeOf`. Steps: `backup` (the O4 base backup; a
  continuation reuses the recorded pre-migration backup while it still verifies) → `maintenance-on` (only when not
  already on; restored on resume) → tool phases (`preflight`, `units`, `people`, `publications`, `records`,
  `rejections`, `baseline`, `redirects`, `report`) → `maintenance-off` (only if this import switched it on). Progress
  between continuations lives in `migrate-state.json` (`backupId`, `backupJob`, `maintenanceJob`). The result carries
  `backupId` (the rollback target). Errors: `backup_failed`, `maintenance_off_failed`, `import_failed`, tool codes.
  An agent restart leaves the job `FAILED interrupted`; the API resubmits with `resumeOf` (§9.11).
* **`import.cleanup`** `{session}` removes the session directory (snapshot, dump, runs).
* **Upload** (`import.upload`, signed like every request; body limit 1 MiB): `POST /v1/import/uploads` `{session, size
  (≤ 32 GiB), sha256?}` → 201; `PUT /v1/import/uploads/{session}?offset=N` raw chunk ≤ 786432 bytes (`409
  offset_mismatch` with the expected offset); `POST …/complete` `{sha256?}` — the checksum may be given at start or at
  completion (the API streams the browser's body and only knows the hash at the end); size mismatch → 422, checksum
  mismatch → `422 checksum_mismatch`, neither given → `400 invalid_params`. The SHA-256 state is persisted after every
  chunk, so completing a large upload does not re-read it; the finished file becomes `source.dump` (0640).
  `DELETE` discards an unfinished upload.

### 5.11 Fleet heartbeat (O8, K28)

Once a day the agent sends a small signed status document to the vendor's fleet board (`fleet/README.md`). Option B of
K28: on by default, the institution can switch it off, the board is view-only — there is no channel back and no remote
action.

**Schema** `rdlultra.heartbeat/v1` — one shared file, `agent/internal/heartbeat/schema/heartbeat.v1.json`, embedded in
the agent and the board and packed into the API jar (`heartbeat/heartbeat.v1.json`). Every object is closed
(`additionalProperties: false`) and every property required; every string is an enumeration or one of three fixed
formats (UUIDv4, UTC second timestamp, release version without free pre-release labels); every number is a bounded
integer; there are no arrays. Agent, board and API validate with the same deliberately small JSON Schema subset
(`type, enum, pattern, minimum, maximum, properties, required, additionalProperties: false`; any other keyword makes
the schema itself invalid), and violation messages name paths only, never values.

```json
{"schema":"rdlultra.heartbeat/v1","installationId":"5b0f7c1e-1111-4222-8333-944455556666","sentAt":"2026-12-05T03:00:00Z",
 "release":{"version":"0.2.0","agentVersion":"0.2.0","channel":"stable","updatePending":false},
 "components":{"api":"healthy","web":"healthy","postgres":"healthy","valkey":"healthy","s3":"running","caddy":"running","agent":"healthy"},
 "tls":{"mode":"acme","certDaysLeft":61},"backup":{"lastSuccessAgeHours":12,"lastDrillAgeDays":30,"offsiteConfigured":true},
 "disk":{"usedPercent":41},"settings":{"version":3},"hardening":{"pass":23,"warn":2,"fail":1},"import":{"sessionOpen":false}}
```

| Field | Source | Why the board needs it |
|---|---|---|
| `installationId` | `config/installation-id`, a random UUIDv4 (regenerated when missing or malformed; carried by the O7 migration package) | tells installations apart without naming them; labels are kept on the board only |
| `sentAt` | agent clock, monotonic per installation | staleness ("no heartbeat for 48 h") |
| `release.version` / `agentVersion` / `channel` | installed release, agent build (anything outside the version format becomes `unknown`) | which installations lag behind a fix |
| `release.updatePending` | a cached signed manifest on the same channel newer than the installed release | update backlog |
| `components.*` | container state/health of the seven fixed services (`healthy · unhealthy · starting · running · restarting · stopped · absent`) | what is broken |
| `tls.mode` / `certDaysLeft` | settings mode; served ACME certificate or the installed custom certificate (null = unknown) | expiring certificates |
| `backup.lastSuccessAgeHours` | newest *valid* backup | backups that stopped |
| `backup.lastDrillAgeDays` | last restore drill (O4) | drills that are overdue |
| `backup.offsiteConfigured` | a succeeded `backup.offsite` within 35 days | no copy off the server |
| `disk.usedPercent` | data volume usage | full disks |
| `settings.version` | installed settings version | config drift across support cases |
| `hardening.pass/warn/fail` | counts of the latest O7 audit (null = never run) | hardening regressions, without the findings |
| `import.sessionOpen` | an rdl-sis import session directory exists (O9) | an unfinished migration |

Deliberately absent: domain, IP, host name, institution name, e-mail addresses, user or person counts, file paths,
error texts, finding ids, log lines.

**Construction.** The payload is built only from typed Go structs (`heartbeat.Payload`), encoded with
`json.Marshal`, then validated before anything leaves the host: schema check, strict decode (unknown fields rejected)
and a **canonical bytes** check (the body must equal the re-encoding of its decoded struct — no duplicate keys,
whitespace, escapes or trailing data, so the bytes carry no side channel). An invalid payload is never sent
(`refused`, `payload_invalid`). Size limit 8 KiB.

**Signature.** Per-installation ed25519 key `secrets/fleet_ed25519.key` (base64 of the 32-byte seed, 0600, created on
first send with `O_EXCL`; part of the O7 migration package so a moved installation keeps its identity; skipped in the
import conflict check). Headers `X-Ultra-Installation`, `X-Ultra-Timestamp` (unix seconds), `X-Ultra-Public-Key`
(base64), `X-Ultra-Signature` (base64) over
`"rdlultra.heartbeat.sig/v1\n" + installationId + "\n" + timestamp + "\n" + hex(sha256(body))`. The board accepts
±15 min clock skew and pins the key on first contact (TOFU); a different key for a known id is `409 key_mismatch`
until the operator runs `ultra-fleet forget <id>`.

**Sender.** A background loop in the agent (30 s tick, or interval/4 in labs) with state in
`state/heartbeat/state.json` (`last`, `lastSuccessAt`, `lastSentAt`, `failures`, `nextAttemptAt`). States: `enabled`
(`fleet.heartbeat: true`), `disabled` (`false`), `awaiting_settings` (no decision in the installed document),
`host_disabled` (root override: `config/heartbeat.disabled` exists). Only `enabled` sends; switching off clears the
schedule at once. First send after enabling: within 10 min (random); then every `ULTRA_HEARTBEAT_INTERVAL` (default
`24h`, min `1m`) plus up to 1/24 jitter. Failures are silent (log line only, no notification): retry after 15 min,
doubling, capped at the interval. Endpoint: `ULTRA_HEARTBEAT_URL` (default `https://fleet.rdlultra.net/v1/heartbeat`;
`https` only unless `ULTRA_HEARTBEAT_ALLOW_HTTP=true`; no credentials, query or fragment) — an installation parameter,
not a setting. The agent itself has no route out: the request is made by a one-off container (backup image, `curl`)
on the egress network with the O3 outbound proxy (`HTTP_PROXY`/`HTTPS_PROXY`/`NO_PROXY` from `ultra.env`), the body
in a bind-mounted file, 90 s timeout. Results: `accepted` (2xx), `rejected` (4xx with the board's code), `failed`
(transport / 5xx), `refused` (agent-side: `payload_invalid`, `endpoint_invalid`, `not_configured`). Each attempt
records time, result, HTTP status, error code and the exact payload text and SHA-256.

**`GET /v1/heartbeat/preview`**:
```json
{"schema":"rdlultra.heartbeat/v1","enabled":true,"state":"enabled","endpoint":"https://fleet.rdlultra.net/v1/heartbeat",
 "intervalSeconds":86400,"nextAttemptAt":"2026-12-06T03:12:40Z","payload":{…},"payloadText":"{…exact bytes…}",
 "sha256":"…","schemaValid":true,"violations":[],
 "last":{"at":"2026-12-05T03:10:02Z","result":"accepted","httpStatus":202,"errorCode":"","payloadText":"{…}","sha256":"…"},
 "lastSuccessAt":"2026-12-05T03:10:02Z"}
```

**Board ingest** (`POST /v1/heartbeat`, `ultra-fleet`): `202 {status: accepted, enrolled}`; `413 body_too_large`,
`401 unsigned | signature_invalid | timestamp_out_of_range`, `400 schema_invalid | id_mismatch`, `409 key_mismatch |
replay`, `429 rate_limited` (one accepted heartbeat per installation per `FLEET_MIN_INTERVAL`, default 10 min). No IP
address is stored or logged.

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
`POST containers/{id}/start|stop|restart|kill|wait`, `DELETE containers/{id}`, `POST containers/create?name=rdlultra-job-*`,
`POST containers/rdlultra-job-*/attach` with **stdin only** (any `stdout`/`stderr`/`logs` query → `403`; used to
hand a job container its configuration without the environment or a file — O4 offsite)
(body rejected if it asks for privileged mode, added capabilities, host namespaces, devices, `Binds`, bind mounts
outside `/opt/rdlultra/`, or contains `\u` escapes), `POST images/create`, `GET images/{name}/json`. Named volumes
are never created or removed through the volumes API (closed): a restore creates its labelled "kept" and target
volumes implicitly through a job container's `Mounts[].VolumeOptions.Labels`. Everything else —
`exec`, `volumes`, `system`, `networks`, `build`, `swarm`, `plugins` … — returns `403`.

Why the Engine API and not `docker compose` inside the agent: compose would need `volumes`/`networks` (including
delete) opened on the proxy, adds ~60 MB to an image that must stay < 20 MB (K32), and needs the rendered compose
files plus secret paths at run time. The stack is created by the host-side installer with the real compose; the agent
only lists/inspects/restarts/stops/starts existing containers (`stack down/up` = ordered stop/start of the project's
containers, excluding agent and proxy) and runs labelled one-off job containers (`rdlultra-job-<jobid>-<step>`).

**O5: recreating services.** `update.run` / `update.rollback` recreate the project's services with the real
`docker compose` in a short-lived helper container (backup image, which carries the docker CLI + compose plugin; on
`<project>_dockerproxy` with `DOCKER_HOST=tcp://docker-socket-proxy:2375`, `/opt/rdlultra/config` mounted, the compose
files taken from the running containers' compose labels and required to lie under the config directory). For this
the proxy additionally allows: `POST containers/create?name=` the project's service names (also the
`<12 hex>_<name>` form compose uses while recreating), `POST containers/{name}/rename` for the same names,
`GET networks[/{name}]` and `GET volumes[/{name}]` (read only — networks and volumes are still never created,
connected or removed through the API), `GET images/json` and `POST images/load` (offline bundles). The create body
rules are unchanged (no privileged mode, host namespaces, devices or binds outside `/opt/rdlultra`), with two
exact exceptions: caddy may add `NET_BIND_SERVICE` and the agent `DAC_OVERRIDE`, as in `compose.prod.yaml`; the
body may contain the three HTML escapes (`\u003c`, `\u003e`, `\u0026`) compose's JSON encoder emits. The
`docker-socket-proxy` container itself is never a valid name. A change of the proxy policy or image is reported as
`hostActionRequired` and applied by the installer on the host.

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
| `GET status` | – | `{agentConfigured, agentReachable, agentError, agent: <GET /v1/status verbatim>, backupFiles: {configured, latest, latestAgeSeconds, walAgeSeconds, warnings}, pendingApprovals, activeJobs, policy, update: {channel, autoUpdate, lastCheckAt, lastCheckError, latestVersion, latestEligible, scheduled, updateOpen} (O5)}` |
| `GET capabilities` | – | `{agentConfigured, source: "agent"|"static", operations: [{type, kind, destructive, fourEyes, implemented, phase}]}` (static = the §5 table when the agent cannot be asked) |
| `GET services` | `?stats=true` | `{agentConfigured, agentError, restartable: [api, web, valkey, caddy], services: [...§5.1]}` |
| `POST services/{name}/restart` | `{reason}` (5–1000) | `202` job record; `422 service_not_restartable` (+ `allowed`) for anything else; `422 reason_required` |
| `GET logs/{service}` | `?tail=200&since=<unix>` | `{service, lines: [{ts, stream, line}]}` (redacted by the agent); audited `ops.logs.view` |
| `GET logs/{service}` + `Accept: text/event-stream` | same | SSE relay (`event: log`, `: ping`, `event: end`), follow up to 30 min; audited `ops.logs.stream` |
| `POST maintenance` | `{on: bool, reason, message?: ≤ 500}` | `202` job record (`maintenance.on` / `maintenance.off`) |
| `GET backups` | – | backup-directory view (unchanged F8 fields: `configured, readable, latest, latestAt, latestAgeSeconds, lastRunFailed, lastFailedAt, baseBackups, wal, rpoTargetSeconds, warnings`) **plus** `agentConfigured, agentError, agent: <GET /v1/backups verbatim>` **plus** (O4) `offsite: {configured, enabled, kind, lastTest, copies: {<backup>: {state, jobId, finishedAt, errorCode}}}`, `drills: <schedule as in GET backups/drills>`, `erasureLedger: {available, entries, erasures, verified, lastEntryAt, problem, reapplied, lastReplayAt}`, `retentionDays` |
| `POST backups` | `{reason}` | `202` job record (`backup.run`) |
| `POST backups/{id}/verify` | `{reason?, drill?: bool}`; id = `latest` or `20261105T023000Z` | `202` job record (`backup.verify`; `drill: true` = restore drill, audited `ops.backup.drill`) |
| `GET backups/drills` | – | `{schedule: {enabled, intervalDays, updatedAt, lastAt, lastPassed, nextDueAt}, items: [{id, backup, state, trigger: user|schedule, requestedAt, finishedAt, requestedByName, errorCode, drill}]}` (last 50) |
| `PUT backups/drills/schedule` | `{enabled, intervalDays: 30–366, reason}` | schedule; audited `ops.backup.drill_schedule` (`…_disabled` when switched off) |
| `GET backups/offsite` | – | `{configured, enabled, kind, s3?, sftp?, retentionDays, secretsSet: {accessKeyId, secretAccessKey, password, privateKey: bool}, updatedAt, updatedByName, lastTest}` — **never a credential value** |
| `PUT backups/offsite` | `{enabled, kind: s3|sftp, s3?: {endpoint, region?, bucket, prefix?, pathStyle?}, sftp?: {host, port?, username, path, hostKey}, retentionDays: 0–3650, secrets?: {accessKeyId, secretAccessKey, password, privateKey}, reason}` | as GET; MFA; credentials sealed with the KEK (purpose `ops-offsite`); omitted `secrets` keep the stored ones if the kind is unchanged; audited `ops.backup.offsite_settings` (no values) |
| `POST backups/offsite/test` | `{reason?}` | `202` job record (`backup.offsite` mode `test`); audited `ops.backup.offsite_test` |
| `POST backups/{id}/offsite` | `{reason?}` | `202` job record (`backup.offsite` mode `copy`); `422 offsite_disabled` when not configured; audited `ops.backup.offsite_copy` |
| `POST backups/{id}/download-link` | `{reason}` | `201 {url: "/api/v1/ops-download/<token>", expiresAt, backup}`; MFA; only valid encrypted backups (`409 backup_not_downloadable`); audited `ops.backup.download_link` |
| `GET /api/v1/ops-download/{token}` | – | streams the agent archive (§5.3) once: the token (32 random bytes) is kept only as its SHA-256 in Valkey for 15 min, consumed atomically (`GETDEL`), bound to the issuing user (another user → `403 download_link_not_yours`, the token is not consumed); unknown/used/expired → `404`. Requires a session with `platform.ops.manage`. Audited `ops.backup.download` / `ops.backup.download_refused` |
| `POST diag-bundle` | `{reason?, logLines?: 1–5000}` | `202` job record (`diag.bundle`); download via `GET jobs/{id}/artifact` |
| `GET heartbeat` (alias `heartbeat/preview`) · `PUT heartbeat` | – · `{enabled, reason}` | O8, §9.12 |
| `GET policy` / `PUT policy` | `{fourEyes?, heartbeatEnabled?, reason}` | `{fourEyes, heartbeatEnabled, updatedAt, operators}`; changes need a reason, audited (`ops.policy.update`, `ops.policy.four_eyes_disabled`). Since O8 `heartbeatEnabled` is a read-only mirror: a different value → `422 heartbeat_setting_moved` (use `PUT heartbeat`) |
| `POST lock/break` | `{reason}` | agent `POST /v1/lock/break` (only a stale lock; else `409 lock_not_stale`; no lock: `404 lock_not_held`); audited. A `409 lock_held` from any action carries the holder (`lock`, `jobId`, `operation`, `acquiredAt`, `requestedBy`) plus `requestedByName` for `user:<uuid>` holders |
| `GET jobs` | `?state=&type=&page=0&size=20` | `{agentConfigured, items: [job record], page, size, total}` (newest first) |
| `GET jobs/{id}` | – | job record + `agentJob` (live agent job: steps, lastSeq, cancel …) + `agentError`; refreshes the mirror |
| `GET jobs/{id}/logs` | `?after=0&wait=0..30&limit=500` | agent long-poll page verbatim `{lines, nextAfter, state, terminal}` |
| `GET jobs/{id}/logs` + `Accept: text/event-stream` | `?after=` or `Last-Event-ID` | SSE relay (`log` with `id: <seq>`, `state`, `end`) |
| `POST jobs/{id}/cancel` | `{reason}` | running job → agent cancel (`cancel` recorded; state stays `RUNNING` until really stopped); pending approval → `WITHDRAWN`; `409 job_terminal` |
| `GET jobs/{id}/artifact` | – | `application/zip` (`rdlultra-<agentJobId>.zip`, `X-Artifact-Sha256`); audited `ops.artifact.download` |
| `GET agent-jobs` | `?type=&state=&limit=50&before=` | agent `GET /v1/jobs` (includes break-glass CLI jobs without an API record), each job with `requestedByName` / `approvedByName` for `user:<uuid>` actors |
| `GET approvals` | `?state=&page=&size=` | four-eyes records `{items, page, size, total, policy}` |
| `POST approvals` | `{type: backup.restore|update.rollback|secret.rotate, params, reason, confirmation?}` | `201` record (see 9.3) |
| `POST approvals/{id}/decision` | `{decision: APPROVE|REJECT, note?}` | record after the decision |
| `GET updates` | – | (O5) `{agentConfigured, agentError, agent: <GET /v1/updates?channel=<setting> verbatim, cached manifests + live pre-checks>, settings: {channel, autoUpdate, windowDay (ISO 1–7), windowStart "HH:MM", windowMinutes, timeZone, nextWindow: {start, end}, inWindow, lastCheckAt, lastCheckError, latestVersion, latestEligible, updatedAt, updatedByName}, scheduled: <schedule>|null, schedules: [last 10], history: [update.run/update.rollback records: {id, type, params, state, origin, reason, requestedAt, startedAt, finishedAt, errorCode, result, hasArtifact, requestedByName, approvedByName, approvalMode}], updateOpen}` |
| `POST updates/check` | – | agent `GET /v1/updates?refresh=1` (fetch + verify now, ≤ 110 s), then as `GET updates`; audited `ops.update.check` |
| `POST updates/run` | `{version, reason}` | `202` job record (`update.run {version}`); MFA; `422 update_not_available` (not a verified release the agent offers), `422 update_not_eligible`, `409 prechecks_failed`, `409 update_in_progress`, `409 update_scheduled`; audited `ops.update.run` |
| `POST updates/schedule` | `{version, reason}` | `201` schedule `{id, version, windowStart, windowEnd, state: SCHEDULED|STARTED|CANCELLED|MISSED, reason, requestedBy(Name), requestedAt, cancelledByName, cancelledAt, cancelReason, jobId}` in the next maintenance window (the following one when the current window closes within 20 min); MFA; one at a time (`409 update_scheduled`); audited `ops.update.scheduled` |
| `POST updates/schedule/{id}/cancel` | `{reason}` | schedule `CANCELLED`; only before it started (`409 schedule_not_pending`); audited `ops.update.schedule_cancelled` |
| `PUT updates/settings` | `{channel?, autoUpdate?, windowDay?, windowStart?, windowMinutes? (30–360), timeZone? (IANA region id), reason}` | settings; MFA; audited `ops.update.settings` (`ops.update.auto_enabled` when auto-update is switched on) |
| `GET certs` | – | (O6) `{agentConfigured, agentError, activeVersion, settings: {domain, additionalDomains, ipAccess, tlsMode, acmeCa, customCertSha256, customCaRootSet}, status: <agent cert.status, §5.6>, lastCheck: {at, error}, thresholds: [30, 14, 7, 1], daysLeft (soonest served domain certificate), renewalStuck}`; probes through the agent when no check is stored (`ops_cert_state`, V30) |
| `POST certs/check` | – | probe now (agent `GET /v1/certs`, ≤ 90 s), store, evaluate the expiry notifications; audited `ops.cert.check` |
| `POST certs/upload` | `{certPem, keyPem, caRootPem?, reason?}` (each ≤ 96 KiB) | MFA; agent `POST /v1/certs/upload` verbatim (`{ok, problems, warnings, cert, domains}`). The key is forwarded once and never stored, logged or audited; audit `ops.cert.upload` carries fingerprint, subject, issuer, validity, SANs, problem/warning codes |
| `GET secrets` | – | (O6) `{agentConfigured, agentError, policy, items: [{kind: smtp|maw|db|agent|kek, configured, method: settings|job, fourEyes, lastRotatedAt, lastRotatedByName, lastJob?, openJob?, keyId?, pendingApproval?}], kek: {currentKid, sealingKid, nextKid, retired: [{kid, retiredAt}], macGraceDays, values: [{purpose, total, current, other, shredded}], loadProblem}, confirmation: {kek: [words]}, institutionShortName}` — ids and dates only, never values |
| `POST secrets/{db|agent}/rotate` | `{reason}` | MFA; `202` job record (`secret.rotate {secret}`); `409 secret_rotation_running` while one is open; `422 invalid_secret` for another kind (SMTP/MAW are rotated by saving the application setting, §9.7; the KEK through `POST approvals`) |

`heartbeatEnabled` in `ops_policy` was the institution's K28 decision before O8; since O8 the decision is the
`fleet.heartbeat` member of the versioned settings (§5.5, §9.12) and the policy column is a mirror kept for rollback
compatibility.

**Job record** (`ops_job`, V24): `{id, type, params, reason, state, fourEyes, approvalMode, requestedBy,
requestedByName, requestedAt, approvedBy, approvedByName, decidedBy, decidedByName, decidedAt, decisionNote, expiresAt,
agentJobId, errorCode, errorDetail, phase, result, artifact, cancelRequestedBy, cancelRequestedAt, submittedAt, startedAt,
finishedAt, updatedAt}`. States: API-side `PENDING_APPROVAL`, `REJECTED`, `EXPIRED`, `WITHDRAWN`, `SUBMITTING`,
`SUBMIT_FAILED` (agent refused or unreachable; `errorCode` = the problem code, e.g. `lock_held`, `not_implemented`;
`phase` (V26) = plan phase of a `not_implemented` operation, from the agent's problem or the API catalogue), and
the agent's `QUEUED`, `RUNNING`, `SUCCEEDED`, `FAILED`, `CANCELLED`, `ROLLED_BACK`. `params` never contain secrets
(typed, closed parameters only). A submission the agent never confirmed is looked up by `Idempotency-Key` after 2 min
and otherwise ends as `SUBMIT_FAILED / submit_interrupted`.

Every operation of the catalogue is implemented since O6 (configuration O3, certificates and secret rotation O6,
§9.9). Restore (O4), the update rollback (O5) and the KEK rotation (O6) are live through `POST approvals`.

**Updates (O5, V28).** Table `ops_update_settings` (single row: release channel `stable|lts`, auto-update default
off, weekly maintenance window — ISO day, local start, length — in the institution's time zone, default Sunday 03:00
Europe/Istanbul for 2 h, plus the last check's outcome) and `ops_update_schedule` (at most one `SCHEDULED` row).
`UpdateScheduler` (every `app.ops.update-schedule-interval`, PT5M, ShedLock `ops-update-schedule`): (a) daily check
— agent `GET /v1/updates?refresh=1` once 24 h have passed (1 h after a failed check), announcing an eligible release
once per version (`OPS_UPDATE_AVAILABLE`; when an `update.*` job finishes, the recorded latest release is re-evaluated
against the new installed version from the agent's cache, without a download); (b) a scheduled update whose window has opened is submitted as a system
job (`origin: schedule`, `requested_by` = the administrator who scheduled it, params `{version, window}` so the agent
refuses to start the critical part after the window); a window that passed without a start (or closes within
20 min) → `MISSED`; (c) when auto-update is on, inside the window, without an open update: the newest eligible
**patch** release, with all pre-checks green, as a system job (`requestedBy: system:schedule`,
`{version, window, patchOnly: true}`); an automatic attempt that failed is never retried automatically.

**System jobs (V27).** `ops_job.origin` = `user` | `schedule` | `adopted`; system jobs have no `requested_by` and are
sent to the agent as `requestedBy: "system:schedule"`. `BackupScheduler` (every `app.ops.backup-schedule-interval`,
PT15M, ShedLock `ops-backup-schedule`) submits (a) a restore drill of the latest backup when the drill schedule is
enabled and `intervalDays` (default 91 = quarterly) have passed since the last drill (a failed drill is retried after
one day), and (b) an offsite copy of the newest valid backup that has no `SUCCEEDED` copy on the current target
(retry after 6 h). Settings: table `ops_backup_settings` (single row).

**Restore and the API's own database.** The restore replaces the database the API runs on. Jobs the agent knows but
the restored database does not (the restore itself, and anything after the backup) are inserted by the mirror as
`origin: adopted` records with the agent's state (audited `ops.backup.restore.adopted`), so the panel shows the
finished restore after it. The same applies to updates (O5): an update rollback in `data` mode, and an automatic
rollback after a failed update, put the pre-update database back, which never recorded the rollback request, its
approval or the update's outcome. `update.rollback` and `update.run` jobs are therefore adopted the same way
(`ops.update.rollback.adopted`, `ops.update.run.adopted`; requester and approver are kept in the audit entry), and
an update job the restored database still shows as running is mirrored to its final state. Download tokens live in
Valkey and do not survive a restore.

**Erasure ledger (KVKK).** Personal-data erasures are also written to an append-only, HMAC-chained file outside the
database (`APP_ERASURE_LEDGER_DIR`, volume `erasureledger`, never part of a backup); after a restore the API replays
it (at start and every `app.erasure-ledger.replay-interval`, PT10M) so a person erased after the backup is erased
again. Status in `GET backups.erasureLedger`.

### 9.3 Approval rules (K30)

* Four-eyes operations: `backup.restore` `{backup, targetTime?}`, `update.rollback` `{toVersion?}`, `secret.rotate`
  `{secret: "kek"}`. Anything else at `POST approvals` → `422 not_four_eyes_operation`. Reason required (5–1000).
* `backup.restore` additionally needs an MFA-verified session (`403 mfa_required`), `confirmation` = the restore
  word in any panel language (`GERİ YÜKLE` / `RESTORE` / `BƏRPA ET`) followed by the institution's short name
  (`422 confirmation_mismatch`), a valid backup known to the agent (`422 backup_not_restorable`) and a `targetTime`
  inside [backup `completedAt`, newest archived WAL] (`422 target_out_of_range`) — checked at request time; the agent
  checks again when it runs.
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
* `update.rollback` (O5) needs an MFA-verified session, `confirmation` = `GERİ AL` / `ROLL BACK` / `GERİ QAYTAR`
  followed by the institution's short name, and a rollback the agent currently offers (`422 rollback_not_available`;
  another update or rollback waiting or running → `409 update_in_progress`). The API records the offered version as
  `params.toVersion`, so the approver sees exactly what is rolled back to; the agent checks the offer again when it
  runs.
* `secret.rotate {secret: "kek"}` (O6) needs an MFA-verified session, `confirmation` = `ANAHTARI YENİLE` / `ROTATE KEY` /
  `AÇARI YENİLƏ` followed by the institution's short name (`422 confirmation_mismatch`), and no other KEK rotation
  waiting or running (`409 secret_rotation_running`). After the approval the API drives the rotation (§9.9).
* `import.migrate` (O9) needs an MFA-verified session, `confirmation` = `İÇE AKTAR` / `IMPORT` / `İDXAL ET` followed by
  the institution's short name, and a session without blockers (`422 import_not_ready` with the list, §9.11). The
  request records only `{session}`; the agent parameters are expanded from the session when the approved job is sent.
* The K30 exception (automatic rollback after a failed update) happens inside the agent's `update.run` job.

### 9.4 Audit actions

`ops.service.restart`, `ops.maintenance.on|off`, `ops.backup.run`, `ops.backup.verify`, `ops.diag.bundle`,
`ops.job.cancel`, `ops.job.finished` (system), `ops.job.submit_failed`, `ops.lock.break`, `ops.logs.view`,
`ops.logs.stream`, `ops.artifact.download`, `ops.approval.requested|approved|rejected|withdrawn|expired|single`,
`ops.policy.update`, `ops.policy.four_eyes_disabled`; O4: `ops.backup.drill`, `ops.backup.drill_schedule`,
`ops.backup.drill_schedule_disabled`, `ops.backup.offsite_settings`, `ops.backup.offsite_test`,
`ops.backup.offsite_copy`, `ops.backup.download_link`, `ops.backup.download`, `ops.backup.download_refused`,
`ops.backup.restore.adopted`; O5: `ops.update.check`, `ops.update.run`, `ops.update.auto`, `ops.update.scheduled`,
`ops.update.schedule_cancelled`, `ops.update.schedule_missed`, `ops.update.settings`, `ops.update.auto_enabled`,
`ops.update.rollback.adopted`, `ops.update.run.adopted` (entities `OpsUpdateSettings`, `OpsUpdateSchedule`); O6:
`ops.cert.check`, `ops.cert.upload` (entity `OpsCert`, id = leaf fingerprint; never the key), `ops.secret.rotate`; O9
(entity `ImportSession`): `ops.import.session.created`, `ops.import.source.updated`, `ops.import.upload`,
`ops.import.test`, `ops.import.snapshot`, `ops.import.source_password_wiped`, `ops.import.settings`,
`ops.import.plan`, `ops.import.code_map`, `ops.import.migrate.requested`, `ops.import.resume`,
`ops.import.auto_resume`, `ops.import.closed`, `ops.import.cleanup`; O8 (entity `OpsSetting`, id = settings version):
`ops.heartbeat.enabled`, `ops.heartbeat.disabled` (changes `{heartbeat: [before, after], settingsVersion}`; the
carry-over adds `source: system`). Entity `OpsJob` (id = job record id), reasons in `reason`. No audit entry contains a
credential or a download token.

### 9.5 Notifications (notification module, audience `platform.ops.manage`)

| Type | To | Default | Link |
|---|---|---|---|
| `OPS_APPROVAL_REQUESTED` | every operator except the requester | in-app + e-mail | `/panel/admin/system/approvals` |
| `OPS_JOB_DONE` | requester (+ approver) | in-app | `/panel/admin/system/jobs/{id}` |
| `OPS_JOB_FAILED` | requester (+ approver); FAILED, CANCELLED, ROLLED_BACK, or SUBMIT_FAILED after an approval | in-app + e-mail | `/panel/admin/system/jobs/{id}` |

| `OPS_UPDATE_AVAILABLE` (O5) | every operator, once per version | in-app + e-mail | `/panel/admin/system/updates` |
| `OPS_CERT_EXPIRING` (O6) | every operator, once per certificate fingerprint and threshold (30/14/7/1 days; the most urgent crossed) | in-app + e-mail | `/panel/admin/system/certificates` |
| `OPS_CERT_RENEWAL_STUCK` (O6) | every operator, once per domain and served certificate | in-app + e-mail | `/panel/admin/system/certificates` |

System jobs (scheduled drill / offsite copy) have no requester: only failures are notified (`OPS_JOB_FAILED`, to
every holder of `platform.ops.manage`). Updates and rollbacks (O5) change the whole installation: their outcome
(`OPS_JOB_DONE` / `OPS_JOB_FAILED`) goes to every operator; a failed update's job page carries the automatic
diagnostic bundle.

Payload: `{title: <operation>, operation, jobId|requestId, state?, errorCode?}`. Links are stored without the locale
prefix (as every notification link); the web and e-mails prefix `/{locale}`. These types are shown in a user's
notification preferences only when the user holds `platform.ops.manage`.

### 9.6 Permission

`platform.ops.manage` (privileged). New installations: part of `SISTEM_YONETICISI`. Existing installations: added
once to `SISTEM_YONETICISI` by the recorded seed step `ops-manage-v1` (insert-only; a later removal by an
administrator is respected).

### 9.7 Configuration (O3) — `/api/v1/admin/ops/config*`, `/api/v1/admin/ops/settings/app*`

Two classes of settings (kurulum-yonetimi §3). **Infrastructure settings** are the §5.5 document, versioned in
`ops_setting` (V29) and applied only through `config.apply`. **Application settings** live in `app_setting` (V29,
module `platform`, read through `net.rdlultra.platform.AppSettings`) and take effect at once: saving publishes
`AppSettingsChanged`; the mail transport and the MAW client are rebuilt, the public base URL and the session
lifetime are read at use. Secrets (SMTP password, MAW API key) are sealed with the KEK (purposes `app-setting-mail`,
`app-setting-maw`) and never returned, logged, audited or exported — the API answers `passwordSet` / `apiKeySet`.
No setting lives in both places: environment values (`SMTP_*`, `MAIL_FROM`, `MAW_BASE_URL`, `MAW_API_KEY`,
`SESSION_TIMEOUT`, `PUBLIC_BASE_URL`, `BACKUP_RETENTION_DAYS`) are **first-boot seeds** only — read once when the row
does not exist yet (`source: seed`), ignored afterwards.

| Method + path | Body / query | Answer |
|---|---|---|
| `GET config` | – | `{agentConfigured, agentError, active: <version>|null, agent: <GET /v1/config verbatim>|null, drift, pending: <version>|null, defaults: <document>, host: {serverIp}}` — `active` is the newest `APPLIED`/`INSTALLED` version (with `settings`); the first read seeds version 1 from the agent's `config.current` (`state: INSTALLED`, `source: install`); `drift` = the agent's `settingsVersion` differs from `active.version` |
| `POST config/preview` | `{settings}` | `{version: <number the next apply gets>, render: <POST /v1/config/render verbatim>}` (no write) |
| `POST config/apply` | `{settings, expectSha256, reason, revertOf?}` | `202 {version, job}`: new version `APPLYING` + `config.apply` job; MFA; `409 config_apply_running` (another version is applying), `422 reason_required`, `422 invalid_settings` (`errors: [{field, message}]` for API-side shape errors); audited `ops.config.apply` (`ops.config.revert` with `revertOf`) |
| `GET config/history` | `?page=0&size=20` | `{items: [<version>], page, size, total}` |
| `GET config/history/{version}` | – | `<version>` with `settings` |
| `GET config/export` | – | settings package (`application/json`, `Content-Disposition: attachment; filename="rdlultra-settings-<short>-<date>.rdlpack"`): `{payload: {format: 1, kind: "rdlultra.settings", minAppVersion, exportedAt, sourceInstitution, infrastructure: <document>, application: {mail: {host, port, security, username, from}, maw: {baseUrl}, general: {publicBaseUrl, sessionIdleMinutes, mfaPolicy}}, secretsExcluded: ["mail.password", "maw.apiKey", "offsite.credentials"]}, checksum}` (as form packages, §7.4 PLAN); audited `ops.config.export` |
| `POST config/import` | the package | `{checksumValid, formatSupported, infrastructure, application, warnings}` — **nothing is saved**: the panel loads the values into its forms (infrastructure → preview → apply; application → save per section, stored secrets untouched); `422 pack_checksum_invalid` / `pack_format_unsupported` / `pack_kind_invalid`; audited `ops.config.import_analyzed` |
| `GET settings/app` | – | `{mail: {host, port, security, username, from, passwordSet, version, updatedAt, updatedByName, source}, maw: {baseUrl, apiKeySet, version, …}, general: {publicBaseUrl, sessionIdleMinutes, mfaPolicy, version, …}, siteUrl}` |
| `PUT settings/app/mail` | `{host, port, security: starttls|tls|none, username?, password?, from, reason?}` — `password` absent/null = keep, `""` = remove | as `GET … .mail`; audited `settings.mail.update` (changed keys, `passwordChanged`, never a value) |
| `POST settings/app/mail/test` | `{to, mail?}` — `mail` = candidate values (password absent = the stored one) | `{ok, code, detail, durationMs}`; synchronous send (≤ 20 s); `code` ∈ `ok`, `smtp_connect_failed`, `smtp_auth_failed`, `smtp_tls_failed`, `smtp_rejected`, `smtp_timeout`, `invalid_settings`; audited `settings.mail.test` |
| `PUT settings/app/maw` | `{baseUrl, apiKey?, reason?}` (`apiKey` as `password` above) | as `GET … .maw`; audited `settings.maw.update` |
| `POST settings/app/maw/test` | `{maw?: {baseUrl, apiKey?}}` | `{ok, code, status, schemaVersion, detail, durationMs}` — MAW `GET /v1/ext/health` with the key; `code` ∈ `ok`, `maw_unreachable`, `maw_unauthorized`, `maw_error`, `maw_schema_unsupported`, `invalid_settings` |
| `PUT settings/app/general` | `{publicBaseUrl, sessionIdleMinutes: 15–1440, mfaPolicy: privileged|all, reason?}` | as `GET … .general`; the public base URL stays in `institution_settings.public_base_url` (its only home); audited `settings.general.update` |
| `GET settings/app/history` | `?section=mail|maw|general` | `{items: [{section, version, value (no secrets), secretChanged, updatedAt, updatedByName, source, reason}]}` |

**Version** (`ops_setting`): `{version, state, source, reason, createdAt, createdByName, appliedAt, jobId, jobState,
errorCode, revertOf, summary: {domain, tlsMode, ipAccess}}` (+ `settings` where stated). States: `INSTALLED`
(version 1, from the installation), `APPLYING`, `APPLIED` (its job `SUCCEEDED`; the version before becomes
`SUPERSEDED`), `ROLLED_BACK` (the agent put the previous files back; the active version is unchanged), `FAILED`
(job `FAILED`, `CANCELLED` or `SUBMIT_FAILED`). Sources: `install`, `panel`, `setup`, `revert`, `import`, `adopted`.
"Revert to this version" in the panel = the old document loaded into the form, previewed and applied as a new
version with `revertOf`. After an `APPLIED` version changes the site address, `institution_settings.public_base_url`
follows when it pointed at the previous site (audited `settings.general.follow_site`).

**MFA policy.** `privileged` (default): MFA is enforced for privileged permissions (unchanged; cannot be switched
off from the panel). `all`: in addition every account without MFA is asked to set it up (`/me.mfaSetupRequired`;
`/me.mfaTokenRequired` keeps saying whether an enrolment token is needed).

### 9.8 Setup wizard (O2/O3) — `/api/v1/setup/**`

Unauthenticated, but every call needs the one-time setup **token** (until completion) or the **finish ticket**
(returned once by `complete`: 32 random bytes, only its SHA-256 is stored, valid 2 h, allows only `summary`, `job` and
one `first-backup`). All calls are throttled per client address (`app.security.setup-attempts-per-ip` / 15 min).
Drafts live in `setup_draft` (V29, one row; secrets sealed with the KEK, purpose `setup-draft`), so the wizard
resumes after a reload, on another browser, or on the new domain (token entered again — it never travels in a URL).
Jobs started by the wizard are ops jobs with `origin: setup` (`requestedBy: system:setup`).

| Method + path | Body | Answer |
|---|---|---|
| `GET status` | – | `{completed}` |
| `POST verify-token` | `{token}` | `{valid}` |
| `POST draft` | `{token}` | `{step, skipped: [section], data: {institution?, site?: {site, tls}, mail?: {host, port, security, username, from, passwordSet}, maw?: {baseUrl, apiKeySet}, backup?: {time, retentionDays, offsite?: {kind, s3?, sftp?, retentionDays, secretsSet}}}, checks: {<name>: {ok, skipped, at, detail?, jobId?}}, host: {serverIp, siteUrl, agentConfigured}, infra: {version, settings}|null}` |
| `PUT draft` | `{token, step: 0–8, section?, data?, skip?}` | as `POST draft`; secrets inside `data` (`mail.password`, `maw.apiKey`, `backup.offsite.secrets`) are sealed and never returned; `skip: true` marks an optional section (mail, maw, offsite) skipped |
| `POST ror` | `{token, query}` | `{items: [{id, name, names: {tr?, en?, az?}, acronym, country}]}` (ROR v2, ≤ 10); `502 ror_unreachable` |
| `POST dns` | `{token, domain}` | `{domain, addresses, expected, matches}` — A/AAAA records against the server address (agent `host.serverIp`) and the address the browser used; check `dns` |
| `POST site/preview` | `{token, site, tls}` | `{version, render}` (the active document with `site`/`tls` replaced) |
| `POST site/apply` | `{token, site, tls, expectSha256}` | `202 {jobId, version}`; check `tls` when the job ends |
| `POST mail/test` | `{token, to, mail?}` | as the panel test; check `smtp` |
| `POST maw/test` | `{token, maw?}` | as the panel test; check `maw` |
| `POST offsite/test` | `{token}` | stores the draft offsite target in `ops_backup_settings`, `202 {jobId}` (`backup.offsite` test); check `offsite` |
| `POST job` | `{token|ticket, jobId}` | `{id, type, state, steps: [{name, status}], errorCode, errorDetail, result}` — only jobs of origin `setup` |
| `POST complete` | `{token, institution, admin}` | `{completed, catalogue, adminMfaEnrolmentToken, finishTicket, checks, siteUrl, configJobId}` — also moves the drafts into the settings: mail/maw → application settings (`source: setup`), backup time/retention → new infrastructure version + `config.apply` when they differ; the draft is deleted |
| `POST summary` | `{ticket}` | `{checks, siteUrl, firstBackup: {jobId, state}|null, configJob: {jobId, state}|null}` |
| `POST first-backup` | `{ticket}` | `202 {jobId}` (`backup.run`, once; `409 first_backup_started`) |

Audit: `setup.draft` (section, never values of secrets), `setup.test` (kind, result), `setup.site_apply`,
`setup.first_backup`, plus the existing `setup.complete` / `setup.catalogue_install`.

### 9.9 Certificates and secrets (O6)

* **Daily check** (ShedLock `ops-cert-check`, hourly tick; a check older than 23 h runs, after an error again after
  1 h): agent `GET /v1/certs` → `ops_cert_state` → notifications. Only `acme` and `custom` modes notify (Caddy's
  internal certificates are short-lived and renew themselves); `ip` targets never. `OPS_CERT_RENEWAL_STUCK` when the
  agent reports `acme.stuck`.
* **KEK.** `MasterKey` reads `APP_KEK_BASE64`, `APP_KEK_NEXT_BASE64` and `APP_KEK_HISTORY` from `app.security.kek-dir`
  (reloaded at most every 2 s; a broken file keeps the previous ring and is shown as `kek.loadProblem`). It seals with
  the next key while one exists, opens with every key of the ring, and verifies MACs with retired keys for
  `app.security.kek-mac-grace` (P90D). Sealed columns are registered as `SealedColumn` beans (`app_setting.secret`,
  `setup_draft.secrets`, `ops_backup_settings.offsite_secret`, `user_account.mfa_secret_sealed`,
  `person_data_key.wrapped_key` (NULL = shredded), `support_ticket.tracking_token_sealed`); `KekParticipant`s
  (the erasure ledger) re-key their own files.
* **Driver** (ShedLock `ops-kek-driver`, every 10 s while a KEK job is open or a next key exists): agent phase
  `generated` with the next key loaded → re-seal every value not under the sealing key (batches of 200, compare-and-set
  update, idempotent and resumable; counts `resealed`, `current`, `shredded`, `unreadable` per purpose), re-chain the
  ledger, report `resealed`; phase `promoted` → re-seal late writes, report `retired`.
* **Sweep** (ShedLock `ops-kek-sweep`, hourly; none while a rotation is staged): values under a retired key (a restored
  pre-rotation backup) or without key id are re-sealed under the current KEK; the ledger is re-chained if needed.
* **Agent key.** `AgentClient` reads `ULTRA_AGENT_HMAC_KEY` / `ULTRA_AGENT_HMAC_KEY_NEXT` from `app.ops.agent.key-dir`,
  signs with the next key while it exists and retries once with the current key on `401 auth_unknown_key`.

### 9.10 Hardening, break-glass and migration (O7)

| Endpoint | Body | Notes |
|---|---|---|
| `GET hardening` | – | latest stored run (agent checks + API checks evaluated now), history (30), leftovers, `running`, acknowledgements, break-glass entries |
| `POST hardening/run` | `{reason?}` | submits `hardening.audit` (202 job view) |
| `POST hardening/acknowledge` | `{check: "kek_offsite", note?}` | MFA; pinned to `currentKid:historySha256` of the agent's `kek_history` facts (`409 hardening_not_run` before the first run) |
| `GET migration` | – | agent `GET /v1/migration`, recent `migration.export` requests, confirmation words, `passphraseMin` |
| `POST approvals` | `{type: "migration.export", reason, confirmation, passphrase}` | MFA; `TAŞIMA PAKETİ <short name>` (or `MIGRATION PACKAGE`, `KÖÇÜRMƏ PAKETİ`); passphrase ≥ 12 characters; one open request (`409 migration_export_open`) |
| `GET jobs/{id}/artifact` | – | passes the agent's file name through (`.zip` → `application/zip`, `.ultra` → `application/octet-stream`) |

* **Hardening runs** (`ops_hardening_run`, V31): daily system job (ShedLock `ops-hardening-daily`, cron
  `app.ops.hardening-cron`, default 04:40); results are picked up every 5 min (`ops-hardening-poll`) and on
  `GET hardening`, once per agent job id — also those of `ultra audit` (origin `cli`). API checks: `admins_without_mfa`,
  `mfa_policy`, `setup_token`, `four_eyes`, `offsite_backup`, `kek_offsite`, `erasure_ledger`, `ledger_copies`.
  Checks failing now but not in the previous run → `OpsEvents.HardeningFailed` → `OPS_HARDENING_FAILED` to every
  operator (once per run). Runs older than 400 days are deleted.
* **Break-glass** (`ops_break_glass`, written by the agent): polled every minute (`ops-break-glass`) →
  `OpsEvents.BreakGlass` → `OPS_BREAK_GLASS` to every operator except the target, once (`notified_at`).
* **Migration passphrase**: sealed into `ops_job.secret_sealed` (purpose `ops-job-secret`, a `SealedColumn`, so a KEK
  rotation re-seals it) in the request's transaction; unsealed only for the signed submission after the approval and
  erased before the call; erased as well when the request is rejected, withdrawn or expires. Never audited, logged or
  returned.
* **Adopted settings**: when the agent reports settings with `source: "migration"` and a version newer than the
  active one (`install.sh --restore --domain`), the API records that version as `INSTALLED` with source `import`
  (audit `ops.config.adopted`) and moves URLs that followed the old site address.
* **Erasure ledger copies**: `ErasureLedger.preCopies()` / `prunePreCopies(Duration)`; daily job
  (`people-erasure-ledger-prune`, `app.erasure-ledger.pre-copy-retention` P30D, the newest copy stays), audited as
  `people.erasure_ledger.copies_pruned`.

### 9.11 rdl-sis import (O9) — `/api/v1/admin/ops/import/**`

Same guard as the rest (`platform.ops.manage`, MFA-verified session for the privileged steps). Tables (V32):
`ops_import_session` (source description without password, options, `secret_sealed`, the ops_job ids of the test,
snapshot, plan, approval, migration and cleanup, code-map versions, `migrate_attempts`, `closed_at`; a unique index
allows one open session) and `ops_import_code_map` (session, domain, value → code or skip, who/when). The session
state is derived from its jobs: `DRAFT → SNAPSHOT_READY → PLANNED → APPROVAL_PENDING → MIGRATING → MIGRATED |
MIGRATE_FAILED → ROLLED_BACK → CLOSED`.

| Endpoint | Body | Notes |
|---|---|---|
| `GET import` | – | `{agentConfigured, session, preflight, history, confirmation, shortName, maxUploadBytes}`; preflight = Flyway version, catalogue installed, Ultra row counts, `targetEmpty`, earlier tool runs (`resumable`) and warnings |
| `POST import/sessions` | `{source, options, reason?}` | 201; `409 import_session_open`; `422 invalid_source` / `invalid_options` |
| `GET import/sessions/{id}` | – | view: state, source (no password; `passwordStored`), options, jobs (`smtp.passwordSealed` stripped), approval, `planStale`, code map merged with the plan's gaps, `unresolvedGaps`, `blockers`, `canPlan`, `canApprove`, `backupId`, `rollback` |
| `PUT import/sessions/{id}/source` | flat source fields + `reason` | an omitted password keeps the stored one |
| `POST import/sessions/{id}/upload` | raw `application/octet-stream`, `Content-Length`, `X-File-Name` (URL-encoded) | streamed to the agent in 786432-byte signed chunks while hashing; SHA-256 sent at completion; limit `app.ops.import.max-upload-bytes` (8 GiB) |
| `POST import/sessions/{id}/test` · `/snapshot` · `/plan` | `{reason?}` | 202 job view |
| `PUT import/sessions/{id}/code-map` | `{decisions: [{domain, value, code?|skip}], reason?}` | codes must be active `ref_item`s (`422 unknown_ref_code`); bumps the code-map version (plan becomes stale); `409` while an approval is open |
| `GET import/ref-options?list=` | – | active codes and labels of a reference list |
| `POST import/sessions/{id}/settings` | `{smtp: bool, smtpFrom?, maw?: {baseUrl, apiKey}, reason}` | applies rdl-sis SMTP (password unsealed with the session key) and/or a typed MAW connection through the application settings (source `import`); rdl-sis stores no sender address, so the sender is `smtpFrom`, else the rdl-sis user name when it is an e-mail address, else the current sender (422 `smtp_from_required` when none) |
| `POST approvals` | `{type: "import.migrate", params: {session}, reason, confirmation}` | §9.3 |
| `POST import/sessions/{id}/resume` | `{reason}` | MFA; continuation of a failed migration with the same approval; 409 `import_restored_since` when the agent lists a restore / update job submitted after that migration started |
| `GET import/sessions/{id}/issues` | `?severity&code&page&size` | from `migrate_rdlsis.issue`, each with a link to the Ultra record (person, unit, publication, record + owner `personId`) |
| `GET import/sessions/{id}/report` | – | counts, issues, diff, redirects (`LEGACY_RDLSIS`), MAW baseline, accounts (invited / active / disabled / passwords kept), `backupId`, rollback `{available, backup, targetTime, approval}` (`targetTime` = the backup's `completedAt`; not offered when the agent does not list the backup as valid) |
| `POST import/sessions/{id}/close` | `{reason}` | not while an approval or migration is open; wipes the sealed secrets and submits `import.cleanup` |

* **Secrets:** `secret_sealed` = `{sessionKey, password?}` sealed with KEK purpose `ops-import-source` (a
  `SealedColumn`, re-sealed by a KEK rotation, O6). Import ops_jobs record only `{session, mode?, resumeOf?}`; the full
  agent parameters and the secrets are taken from the session at submission (`ImportJobs`), so an approval approves
  exactly the session's snapshot, options and code map. The password is wiped by the scheduler once a snapshot has
  succeeded; everything is wiped when the session closes (the snapshot becomes unreadable).
* **Scheduler** (`ops-import`, `app.ops.import-interval` PT20S): wipes the password after the snapshot, adopts an
  approved request as the session's migration job, and resubmits a migration that ended `interrupted` (agent restart)
  with `resumeOf`, the same `approvedBy`/`approvalMode`, at most 3 times (`ops.import.auto_resume`) — never when the
  agent's job list shows a `backup.restore` / `update.rollback` / `update.run` created after the interrupted run: the
  rows of a restored database show the run as interrupted, and continuing it would re-apply the import over the
  rollback (O9 lab finding; the agent's list survives the restore, this database's rows may not be adopted yet).
* **Blockers** (approval refused while any is present): `no_snapshot`, `snapshot_failed`, `plan_missing`,
  `plan_failed`, `plan_stale`, `preflight_failed`, `unexplained_differences`, `unresolved_code_gaps`, `approval_open`,
  `migrate_running`, `session_closed`.
* **Rollback:** `POST approvals {type: "backup.restore", params: {backup: <backupId>, targetTime: <report.rollback.targetTime>}}`
  (four-eyes, §9.3). The target time is mandatory in practice: without it the restore replays every archived WAL
  segment and re-applies the migration (found in the O9 lab). After the restore the migration job row is back in its
  pre-migration state; the mirror re-reads it from the agent and the adopted restore job marks the session
  `ROLLED_BACK` (matched by the backup id, or — when the restored rows end with an interrupted run that has no result
  and so no backup id — by being requested after the migration approval).
* Tests: `OpsImportTest` (fake agent: sealed credentials, password wipe, SMTP adoption, code gaps → decisions →
  re-plan, four-eyes with frozen parameters, auto-resume, report, upload streaming, close; no secret in audit, ops_job
  or responses).

### 9.12 Fleet heartbeat (O8) — `/api/v1/admin/ops/heartbeat`

Panel: Sistem → Filo bildirimi. The decision is `fleet.heartbeat` in the versioned settings (`ops_setting`, §9.7):
switching is a new settings version applied by `config.apply`, so it is versioned, audited, health-gated and
travels with the installed `settings.json` to the agent (consistent with O3; no separate flag store).

| Endpoint | Body | Answer |
|---|---|---|
| `GET heartbeat` | – | `{agentConfigured, agentError, schema, enabled, settingsVersion, pending: {version, enabled, job} \| null, agent: {state, enabled, endpoint, intervalSeconds, nextAttemptAt} \| null, payloadText, sha256, payload, schemaValid, violations, last: {at, result, httpStatus, errorCode, payloadText, sha256} \| null, lastSuccessAt}` |
| `PUT heartbeat` | `{enabled, reason}` | MFA, written reason (≥ 5 chars), throttled; unchanged → `{unchanged: true}` (no version, no audit); otherwise `{unchanged: false, version, job}` and audit `ops.heartbeat.enabled|disabled`; `409 config_apply_running` while another version is applying; `422 reason_required`, `invalid_settings` (`enabled` missing) |

* `enabled` = the active version's decision; `null` = the active document predates O8. Without an agent the policy
  mirror is shown (default `true`).
* `payloadText` is the agent's exact byte string; the API re-validates it against the shared schema (same subset,
  duplicate keys refused) and returns `schemaValid` / `violations` (paths only), so an agent change that would leak
  data is visible next to the bytes. `payload` is the parsed form for display; `sha256` is computed by the API.
* The endpoint is read-only (an installation parameter, `ULTRA_HEARTBEAT_URL`): an admin session cannot redirect the
  payload; changing the vendor relationship is a host-level decision.
* **Carry-forward:** every other settings apply (panel form, wizard, revert, settings package import) takes the active
  version's `fleet` section, whatever the request contains, so a stale form or a revert to an older version can never
  switch the heartbeat on or off. Preview renders with the active section too.
* **Carry-over** (scheduler `ops-heartbeat-carry-over`, `app.ops.heartbeat-schedule-interval` PT10M, ShedLock): when
  the active document has no decision (installations from before O8), the earlier panel value
  (`ops_policy.heartbeat_enabled`, default on) becomes a new settings version with source `system` (V33 adds the
  source), at most once a day; until it is applied the agent sends nothing (`awaiting_settings`).
* Tests: `HeartbeatSchemaTest` (classpath schema = agent file, no free text, leaky variants and duplicate keys
  refused, messages without values), `FleetHeartbeatPanelTest` (carry-over, switch with reason/MFA/audit, unchanged,
  one version at a time, carry-forward over apply and revert, last attempt), `OpsAgentFlowTest` (verbatim bytes, leaky
  agent shown as a violation, policy refuses the moved setting), `RealAgentContractTest` (the real agent's bytes
  validate against the shared schema).
