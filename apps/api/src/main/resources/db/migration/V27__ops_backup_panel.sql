-- Backup panel (kurulum-yonetimi.md §7, §11 O4; agent-protocol.md §5 backup.restore / backup.verify drill /
-- backup.offsite / backup.download).

-- System jobs: the quarterly restore drill and the nightly offsite copy are started by the API's scheduler, and a
-- restore that replaced this very database is re-recorded ("adopted") from the agent afterwards. Such rows have no
-- requesting user.
ALTER TABLE ops_job ALTER COLUMN requested_by DROP NOT NULL;
ALTER TABLE ops_job ADD COLUMN origin varchar(16) NOT NULL DEFAULT 'user'
    CHECK (origin IN ('user', 'schedule', 'adopted'));
ALTER TABLE ops_job ADD CONSTRAINT ops_job_user_requester CHECK (origin <> 'user' OR requested_by IS NOT NULL);
CREATE INDEX ix_ops_job_type_requested ON ops_job (op_type, requested_at DESC);

-- Backup settings (single row): restore drill schedule and the offsite target. offsite_config holds only the
-- non-secret target description (the job parameter "target" verbatim); the credentials are sealed with the KEK
-- (MasterKey, purpose "ops-offsite") and are never returned by the API, logged or stored anywhere else.
CREATE TABLE ops_backup_settings (
    id                     smallint    PRIMARY KEY CHECK (id = 1),
    drill_enabled          boolean     NOT NULL DEFAULT true,
    drill_interval_days    integer     NOT NULL DEFAULT 91 CHECK (drill_interval_days BETWEEN 30 AND 366),
    offsite_enabled        boolean     NOT NULL DEFAULT false,
    offsite_kind           varchar(8)  CHECK (offsite_kind IN ('s3', 'sftp')),
    offsite_config         jsonb,
    offsite_secret         bytea,
    offsite_retention_days integer     NOT NULL DEFAULT 90 CHECK (offsite_retention_days BETWEEN 0 AND 3650),
    updated_at             timestamptz NOT NULL,
    updated_by             uuid        REFERENCES user_account (id),
    CONSTRAINT ops_backup_offsite_complete CHECK (NOT offsite_enabled OR (offsite_kind IS NOT NULL
        AND offsite_config IS NOT NULL AND offsite_secret IS NOT NULL))
);
INSERT INTO ops_backup_settings (id, updated_at) VALUES (1, now());
