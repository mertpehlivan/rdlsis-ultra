-- O9 (kurulum-yonetimi §11, goc.md §9): rdl-sis import wizard in the panel. The migration tool runs in the agent's
-- one-off job containers; this database keeps the session (source description, options, the jobs of each step)
-- and the administrator's code-mapping decisions. The migrated data and the tool's own bookkeeping live in the
-- schema migrate_rdlsis (written by the tool).

-- At most one open session. The step state (snapshot ready, planned, approval pending, migrating, migrated,
-- failed, rolled back) is derived from the ops_job rows it points to; closed_at ends a session.
-- secret_sealed: JSON {sessionKey (32 random bytes, base64: key of the encrypted source snapshot and of the SMTP
-- password the tool hands back), password (rdl-sis database password, until a snapshot has been taken)}, sealed
-- with the KEK (MasterKey, purpose "ops-import-source"); wiped when the session is closed (crypto-shredding the
-- snapshot on the host). Never returned by the API, logged or audited.
CREATE TABLE ops_import_session (
    id                     uuid          PRIMARY KEY,
    created_at             timestamptz   NOT NULL,
    created_by             uuid          REFERENCES user_account (id),
    updated_at             timestamptz   NOT NULL,
    source                 jsonb         NOT NULL,
    options                jsonb         NOT NULL,
    secret_sealed          bytea,
    test_job               uuid          REFERENCES ops_job (id),
    snapshot_job           uuid          REFERENCES ops_job (id),
    plan_job               uuid          REFERENCES ops_job (id),
    plan_code_map_version  int,
    approval_job           uuid          REFERENCES ops_job (id),
    migrate_job            uuid          REFERENCES ops_job (id),
    migrate_attempts       int           NOT NULL DEFAULT 0,
    cleanup_job            uuid          REFERENCES ops_job (id),
    code_map_version       int           NOT NULL DEFAULT 0,
    smtp_applied_at        timestamptz,
    maw_applied_at         timestamptz,
    closed_at              timestamptz,
    closed_by              uuid          REFERENCES user_account (id),
    close_reason           varchar(1000)
);
CREATE UNIQUE INDEX ux_ops_import_session_open ON ops_import_session ((true)) WHERE closed_at IS NULL;

-- Code-mapping decisions: an rdl-sis value without an Ultra reference code (plan "code gaps") mapped to an existing
-- ref_item code of the list (domain = ref list code) or deliberately left unmapped (skip). Sent to the tool with
-- every plan/migrate; the tool records the decisions it applied in migrate_rdlsis.code_map.
CREATE TABLE ops_import_code_map (
    session_id   uuid          NOT NULL REFERENCES ops_import_session (id) ON DELETE CASCADE,
    domain       varchar(64)   NOT NULL,
    value        varchar(500)  NOT NULL,
    code         varchar(128),
    skip         boolean       NOT NULL DEFAULT false,
    decided_by   uuid          REFERENCES user_account (id),
    decided_at   timestamptz   NOT NULL,
    PRIMARY KEY (session_id, domain, value),
    CHECK ((code IS NULL) = skip)
);
