-- Panel-based operations (docs/spec/kurulum-yonetimi.md §2, §5, K30; docs/spec/agent-protocol.md "API side").
-- The host agent is the source of truth for job execution and state; the API records who was allowed to do what:
-- requester, written reason, approvals (four-eyes, K30), the agent job id and a mirror of its state.
-- params never contain secrets (closed operation list, typed parameters only).

CREATE TABLE ops_job (
    id                  uuid PRIMARY KEY,
    op_type             varchar(40)   NOT NULL,
    params              jsonb         NOT NULL DEFAULT '{}'::jsonb,
    reason              varchar(1000),
    requested_by        uuid          NOT NULL REFERENCES user_account (id),
    requested_at        timestamptz   NOT NULL,
    -- API-side states (PENDING_APPROVAL, REJECTED, EXPIRED, WITHDRAWN, SUBMITTING, SUBMIT_FAILED) and the agent's job states
    state               varchar(20)   NOT NULL CHECK (state IN ('PENDING_APPROVAL', 'REJECTED', 'EXPIRED', 'WITHDRAWN',
                                                              'SUBMITTING', 'SUBMIT_FAILED', 'QUEUED', 'RUNNING',
                                                              'SUCCEEDED', 'FAILED', 'CANCELLED', 'ROLLED_BACK')),
    four_eyes           boolean       NOT NULL DEFAULT false,  -- the operation is a four-eyes operation (K30)
    approval_mode       varchar(10)   CHECK (approval_mode IN ('four-eyes', 'single')),
    approved_by         uuid          REFERENCES user_account (id),
    decided_by          uuid          REFERENCES user_account (id),
    decided_at          timestamptz,
    decision_note       varchar(1000),
    expires_at          timestamptz,                           -- PENDING_APPROVAL only: requested_at + 24 h
    agent_job_id        varchar(64)   UNIQUE,
    error_code          varchar(64),
    error_detail        varchar(2000),                         -- redacted English diagnostics from the agent
    result              jsonb,
    artifact            jsonb,
    cancel_requested_by uuid          REFERENCES user_account (id),
    cancel_requested_at timestamptz,
    submitted_at        timestamptz,
    started_at          timestamptz,
    finished_at         timestamptz,
    notified_at         timestamptz,                           -- finished/failed notification published (once)
    updated_at          timestamptz   NOT NULL,
    CONSTRAINT ops_job_pending_expires CHECK (state <> 'PENDING_APPROVAL' OR expires_at IS NOT NULL),
    CONSTRAINT ops_job_four_eyes_other CHECK (approval_mode IS DISTINCT FROM 'four-eyes' OR approved_by <> requested_by)
);
CREATE INDEX ix_ops_job_requested ON ops_job (requested_at DESC);
CREATE INDEX ix_ops_job_open ON ops_job (state) WHERE state IN ('PENDING_APPROVAL', 'SUBMITTING', 'QUEUED', 'RUNNING');

-- Institution-level operations policy (single row). four_eyes = K30 (default on; turning it off is audited and every
-- later approval is recorded as approval_mode 'single'); heartbeat_enabled = K28 (default on).
CREATE TABLE ops_policy (
    id                smallint    PRIMARY KEY CHECK (id = 1),
    four_eyes         boolean     NOT NULL DEFAULT true,
    heartbeat_enabled boolean     NOT NULL DEFAULT true,
    updated_at        timestamptz NOT NULL,
    updated_by        uuid
);
INSERT INTO ops_policy (id, four_eyes, heartbeat_enabled, updated_at) VALUES (1, true, true, now());
