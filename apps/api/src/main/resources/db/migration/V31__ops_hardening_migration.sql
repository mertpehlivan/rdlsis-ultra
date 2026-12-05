-- O7 (kurulum-yonetimi §5.5, §8, §11): hardening audit, break-glass MFA reset, migration package.

-- A secret that belongs to one four-eyes request until it is submitted: the passphrase of a migration package
-- (migration.export), sealed with the KEK (MasterKey, purpose "ops-job-secret"). Cleared when the job is submitted,
-- rejected, withdrawn or expires; never returned by the API, logged or audited.
ALTER TABLE ops_job ADD COLUMN secret_sealed bytea;

-- Break-glass actions of the root CLI on the host (`ultra admin reset-mfa`), written by the agent in the same
-- transaction as the reset itself, so they are recorded even while the API is down. The API notifies every other
-- operator once (notified_at) and the entry stays as evidence next to the audit event ops.break_glass.mfa_reset.
CREATE TABLE ops_break_glass (
    id              uuid          PRIMARY KEY,
    occurred_at     timestamptz   NOT NULL,
    kind            varchar(24)   NOT NULL CHECK (kind IN ('MFA_RESET')),
    target_user_id  uuid          NOT NULL,
    actor           varchar(200)  NOT NULL,
    job_id          varchar(64),
    reason          varchar(1000),
    notified_at     timestamptz
);
CREATE INDEX ix_ops_break_glass_pending ON ops_break_glass (occurred_at) WHERE notified_at IS NULL;

-- Hardening audit runs (agent job hardening.audit + the API's own checks): counts and the full check list with
-- remediation keys; new_failures are the check ids that failed now but not in the previous run (notified).
CREATE TABLE ops_hardening_run (
    id            uuid         PRIMARY KEY,
    ran_at        timestamptz  NOT NULL,
    origin        varchar(16)  NOT NULL CHECK (origin IN ('user', 'schedule', 'cli')),
    job_id        uuid,
    agent_job_id  varchar(64),
    counts        jsonb        NOT NULL,
    checks        jsonb        NOT NULL,
    new_failures  jsonb        NOT NULL DEFAULT '[]'::jsonb,
    requested_by  uuid         REFERENCES user_account (id)
);
CREATE INDEX ix_ops_hardening_run_at ON ops_hardening_run (ran_at DESC);
CREATE UNIQUE INDEX ux_ops_hardening_run_agent_job ON ops_hardening_run (agent_job_id) WHERE agent_job_id IS NOT NULL;

-- Administrator acknowledgements of checks the system cannot verify itself (the KEK and its history are backed up
-- off the server). subject pins what was acknowledged (current kid and a digest of the KEK history), so a rotation
-- asks again.
CREATE TABLE ops_hardening_ack (
    check_id         varchar(64)   NOT NULL,
    subject          varchar(200)  NOT NULL,
    acknowledged_by  uuid          NOT NULL REFERENCES user_account (id),
    acknowledged_at  timestamptz   NOT NULL,
    note             varchar(1000),
    PRIMARY KEY (check_id, subject)
);
