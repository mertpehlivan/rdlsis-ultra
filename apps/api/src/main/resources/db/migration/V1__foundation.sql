-- RDL Ultra F0 foundation schema.
-- Conventions: uuid (v7) primary keys assigned by the application; created/updated audit columns;
-- soft delete via deleted_at; jsonb for LocalizedText {"tr","en","az"}.

CREATE EXTENSION IF NOT EXISTS ltree;
CREATE EXTENSION IF NOT EXISTS pg_trgm;
CREATE EXTENSION IF NOT EXISTS unaccent;

-- ---------------------------------------------------------------- platform
CREATE TABLE institution_settings (
    id                uuid PRIMARY KEY,
    version           bigint      NOT NULL DEFAULT 0,
    created_at        timestamptz NOT NULL,
    created_by        uuid,
    updated_at        timestamptz NOT NULL,
    updated_by        uuid,
    deleted_at        timestamptz,
    name              jsonb       NOT NULL,
    short_name        varchar(40),
    ror_id            varchar(64),
    country_code      char(2)     NOT NULL,
    region_profile    varchar(8)  NOT NULL CHECK (region_profile IN ('TR', 'AZ')),
    default_locale    varchar(5)  NOT NULL,
    required_locales  text[]      NOT NULL,
    fallback_chain    text[]      NOT NULL,
    primary_color     varchar(9),
    logo_object_key   varchar(255),
    public_base_url   varchar(255),
    contact_email     varchar(255),
    name_variants     text[]      NOT NULL DEFAULT '{}',
    setup_completed_at timestamptz
);

CREATE TABLE setup_state (
    id               smallint PRIMARY KEY CHECK (id = 1),
    token_hash       varchar(64),
    token_created_at timestamptz,
    completed_at     timestamptz
);

-- ---------------------------------------------------------------- identity
CREATE TABLE user_account (
    id                  uuid PRIMARY KEY,
    version             bigint       NOT NULL DEFAULT 0,
    created_at          timestamptz  NOT NULL,
    created_by          uuid,
    updated_at          timestamptz  NOT NULL,
    updated_by          uuid,
    deleted_at          timestamptz,
    email               varchar(320) NOT NULL,
    display_name        varchar(200) NOT NULL,
    password_hash       varchar(200),
    status              varchar(16)  NOT NULL CHECK (status IN ('INVITED', 'ACTIVE', 'DISABLED')),
    locale              varchar(5)   NOT NULL DEFAULT 'tr',
    person_id           uuid,
    mfa_secret_sealed   bytea,
    mfa_enabled         boolean      NOT NULL DEFAULT false,
    last_login_at       timestamptz,
    password_changed_at timestamptz
);
CREATE UNIQUE INDEX ux_user_account_email ON user_account (lower(email)) WHERE deleted_at IS NULL;
CREATE INDEX ix_user_account_person ON user_account (person_id);

CREATE TABLE user_token (
    id          uuid PRIMARY KEY,
    user_id     uuid        NOT NULL REFERENCES user_account (id),
    purpose     varchar(20) NOT NULL CHECK (purpose IN ('INVITATION', 'PASSWORD_RESET')),
    token_hash  varchar(64) NOT NULL UNIQUE,
    expires_at  timestamptz NOT NULL,
    used_at     timestamptz,
    created_at  timestamptz NOT NULL
);
CREATE INDEX ix_user_token_user ON user_token (user_id, purpose);

-- ---------------------------------------------------------------- access
CREATE TABLE role (
    id          uuid PRIMARY KEY,
    version     bigint      NOT NULL DEFAULT 0,
    created_at  timestamptz NOT NULL,
    created_by  uuid,
    updated_at  timestamptz NOT NULL,
    updated_by  uuid,
    deleted_at  timestamptz,
    code        varchar(64) NOT NULL,
    name        jsonb       NOT NULL,
    description jsonb,
    system_role boolean     NOT NULL DEFAULT false,
    permissions text[]      NOT NULL DEFAULT '{}'
);
CREATE UNIQUE INDEX ux_role_code ON role (code) WHERE deleted_at IS NULL;

CREATE TABLE role_assignment (
    id             uuid PRIMARY KEY,
    version        bigint      NOT NULL DEFAULT 0,
    created_at     timestamptz NOT NULL,
    created_by     uuid,
    updated_at     timestamptz NOT NULL,
    updated_by     uuid,
    deleted_at     timestamptz,
    user_id        uuid        NOT NULL REFERENCES user_account (id),
    role_code      varchar(64) NOT NULL,
    scope_unit_id  uuid,
    valid_from     date        NOT NULL,
    valid_to       date,
    source         varchar(16) NOT NULL CHECK (source IN ('MANUAL', 'APPOINTMENT', 'SETUP')),
    source_ref     uuid,
    reason         varchar(500)
);
CREATE INDEX ix_role_assignment_user ON role_assignment (user_id) WHERE deleted_at IS NULL;

-- ---------------------------------------------------------------- audit (crypto-shredding)
CREATE TABLE person_data_key (
    person_id    uuid PRIMARY KEY,
    wrapped_key  bytea,
    created_at   timestamptz NOT NULL,
    destroyed_at timestamptz
);

CREATE TABLE audit_event (
    id                 uuid PRIMARY KEY,
    occurred_at        timestamptz  NOT NULL,
    actor_user_id      uuid,
    on_behalf_of_user  uuid,
    action             varchar(64)  NOT NULL,
    entity_type        varchar(64)  NOT NULL,
    entity_id          varchar(64),
    subject_person_id  uuid,
    changes            jsonb,
    changes_sealed     bytea,
    reason             varchar(1000),
    client_ip          varchar(64)
);
CREATE INDEX ix_audit_event_entity ON audit_event (entity_type, entity_id, occurred_at DESC);
CREATE INDEX ix_audit_event_actor ON audit_event (actor_user_id, occurred_at DESC);
CREATE INDEX ix_audit_event_time ON audit_event (occurred_at DESC);

-- ---------------------------------------------------------------- communication
CREATE TABLE email_template (
    id         uuid PRIMARY KEY,
    version    bigint       NOT NULL DEFAULT 0,
    created_at timestamptz  NOT NULL,
    created_by uuid,
    updated_at timestamptz  NOT NULL,
    updated_by uuid,
    deleted_at timestamptz,
    code       varchar(64)  NOT NULL,
    locale     varchar(5)   NOT NULL,
    subject    varchar(300) NOT NULL,
    body_html  text         NOT NULL,
    body_text  text         NOT NULL
);
CREATE UNIQUE INDEX ux_email_template ON email_template (code, locale) WHERE deleted_at IS NULL;

CREATE TABLE email_message (
    id              uuid PRIMARY KEY,
    created_at      timestamptz  NOT NULL,
    to_address      varchar(320) NOT NULL,
    subject         varchar(300) NOT NULL,
    body_html       text         NOT NULL,
    body_text       text         NOT NULL,
    template_code   varchar(64),
    status          varchar(12)  NOT NULL CHECK (status IN ('PENDING', 'SENT', 'FAILED')),
    attempts        int          NOT NULL DEFAULT 0,
    next_attempt_at timestamptz  NOT NULL,
    sent_at         timestamptz,
    last_error      varchar(1000)
);
CREATE INDEX ix_email_message_pending ON email_message (next_attempt_at) WHERE status = 'PENDING';

-- ---------------------------------------------------------------- infrastructure
CREATE TABLE shedlock (
    name       varchar(64)  PRIMARY KEY,
    lock_until timestamptz  NOT NULL,
    locked_at  timestamptz  NOT NULL,
    locked_by  varchar(255) NOT NULL
);

CREATE TABLE event_publication (
    id                     uuid PRIMARY KEY,
    listener_id            text        NOT NULL,
    event_type             text        NOT NULL,
    serialized_event       text        NOT NULL,
    publication_date       timestamptz NOT NULL,
    completion_date        timestamptz,
    status                 text,
    completion_attempts    int,
    last_resubmission_date timestamptz
);
CREATE INDEX ix_event_publication_completion ON event_publication (completion_date);
CREATE INDEX ix_event_publication_hash ON event_publication USING hash (serialized_event);

CREATE TABLE event_publication_archive (
    id                     uuid PRIMARY KEY,
    listener_id            text        NOT NULL,
    event_type             text        NOT NULL,
    serialized_event       text        NOT NULL,
    publication_date       timestamptz NOT NULL,
    completion_date        timestamptz,
    status                 text,
    completion_attempts    int,
    last_resubmission_date timestamptz
);
CREATE INDEX ix_event_publication_archive_completion ON event_publication_archive (completion_date);
