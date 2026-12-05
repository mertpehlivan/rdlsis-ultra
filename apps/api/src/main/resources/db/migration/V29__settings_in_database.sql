-- Settings in the database (kurulum-yonetimi.md §3, §4.2, §5.2, §11 O3; agent-protocol.md §5.5, §9.7, §9.8).
-- Three classes: bootstrap secrets stay files on the host; infrastructure settings are versioned here and rendered
-- into the managed configuration files by the host agent (config.apply); application settings live here and apply
-- at once. No setting lives both in the environment and in the database: environment values are first-boot seeds.

-- Infrastructure settings (rdlultra.settings/v1): one row per version, never updated in content. The active version
-- is the newest APPLIED or INSTALLED one; at most one version is APPLYING (its config.apply job runs).
CREATE TABLE ops_setting (
    version     integer      PRIMARY KEY CHECK (version >= 1),
    settings    jsonb        NOT NULL,
    state       varchar(16)  NOT NULL
        CHECK (state IN ('INSTALLED', 'APPLYING', 'APPLIED', 'SUPERSEDED', 'ROLLED_BACK', 'FAILED')),
    source      varchar(16)  NOT NULL CHECK (source IN ('install', 'panel', 'setup', 'revert', 'import', 'adopted')),
    reason      text,
    revert_of   integer      REFERENCES ops_setting (version),
    job_id      uuid         REFERENCES ops_job (id),
    error_code  varchar(64),
    created_at  timestamptz  NOT NULL,
    created_by  uuid         REFERENCES user_account (id),
    applied_at  timestamptz
);
CREATE UNIQUE INDEX ux_ops_setting_applying ON ops_setting ((true)) WHERE state = 'APPLYING';
CREATE INDEX ix_ops_setting_job ON ops_setting (job_id);

-- Jobs started by the setup wizard (domain/TLS apply, offsite write-read test, first backup) before any account
-- exists: no requesting user, sent to the agent as system:setup.
ALTER TABLE ops_job DROP CONSTRAINT IF EXISTS ops_job_origin_check;
ALTER TABLE ops_job ADD CONSTRAINT ops_job_origin_check CHECK (origin IN ('user', 'schedule', 'adopted', 'setup'));

-- Application settings (module platform): one row per section, the non-secret values as JSON, the secret values
-- (SMTP password, MAW API key) as one KEK-sealed JSON object (MasterKey, purpose app-setting-<section>) that is never
-- returned, logged, audited or exported. version counts the saves of a section.
CREATE TABLE app_setting (
    section     varchar(16)  PRIMARY KEY CHECK (section IN ('mail', 'maw', 'general')),
    value       jsonb        NOT NULL,
    secret      bytea,
    version     integer      NOT NULL CHECK (version >= 1),
    source      varchar(16)  NOT NULL CHECK (source IN ('seed', 'panel', 'setup', 'import')),
    updated_at  timestamptz  NOT NULL,
    updated_by  uuid         REFERENCES user_account (id)
);

-- Every saved version of a section without its secrets (secret_changed tells that a secret was set or removed).
CREATE TABLE app_setting_history (
    id              bigserial    PRIMARY KEY,
    section         varchar(16)  NOT NULL,
    version         integer      NOT NULL,
    value           jsonb        NOT NULL,
    secret_changed  boolean      NOT NULL,
    source          varchar(16)  NOT NULL,
    reason          text,
    updated_at      timestamptz  NOT NULL,
    updated_by      uuid         REFERENCES user_account (id),
    UNIQUE (section, version)
);

-- Setup wizard drafts (single row, deleted when setup completes): step reached, the non-secret values per section,
-- the secret values (SMTP password, MAW key, offsite credentials) KEK-sealed (purpose setup-draft), skipped optional
-- sections and the results of the wizard's tests (DNS, TLS, SMTP, MAW, offsite).
CREATE TABLE setup_draft (
    id          smallint     PRIMARY KEY CHECK (id = 1),
    step        smallint     NOT NULL DEFAULT 0 CHECK (step BETWEEN 0 AND 8),
    data        jsonb        NOT NULL DEFAULT '{}',
    secrets     bytea,
    skipped     jsonb        NOT NULL DEFAULT '[]',
    checks      jsonb        NOT NULL DEFAULT '{}',
    updated_at  timestamptz  NOT NULL
);

-- After completion the wizard keeps a narrow, short-lived capability (finish ticket: summary, job status and one
-- first backup); only its SHA-256 is stored. summary = the checks recorded by the wizard.
ALTER TABLE setup_state ADD COLUMN finish_ticket_hash varchar(64);
ALTER TABLE setup_state ADD COLUMN finish_ticket_expires_at timestamptz;
ALTER TABLE setup_state ADD COLUMN summary jsonb;
ALTER TABLE setup_state ADD COLUMN first_backup_job uuid;
ALTER TABLE setup_state ADD COLUMN config_job uuid;
