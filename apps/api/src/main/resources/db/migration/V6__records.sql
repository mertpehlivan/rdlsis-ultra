-- Record types and versioned form definitions (PLAN §7).

CREATE TABLE record_type (
    id             uuid PRIMARY KEY,
    version        bigint       NOT NULL DEFAULT 0,
    created_at     timestamptz  NOT NULL,
    created_by     uuid,
    updated_at     timestamptz  NOT NULL,
    updated_by     uuid,
    deleted_at     timestamptz,
    code           varchar(128) NOT NULL,
    core_kind      varchar(32)  NOT NULL,
    group_code     varchar(64)  NOT NULL,
    name           jsonb        NOT NULL,
    description    jsonb,
    sort_order     int          NOT NULL DEFAULT 0,
    active         boolean      NOT NULL DEFAULT true,
    card_template  jsonb        NOT NULL DEFAULT '{}'::jsonb,
    yoksis_mapping jsonb        NOT NULL DEFAULT '{}'::jsonb,
    region         varchar(8)
);
CREATE UNIQUE INDEX ux_record_type_code ON record_type (code) WHERE deleted_at IS NULL;

CREATE TABLE form_definition (
    id               uuid PRIMARY KEY,
    created_at       timestamptz  NOT NULL,
    created_by       uuid,
    updated_at       timestamptz  NOT NULL,
    updated_by       uuid,
    version          bigint       NOT NULL DEFAULT 0,
    deleted_at       timestamptz,
    record_type_code varchar(128) NOT NULL,
    schema_version   int          NOT NULL,
    status           varchar(12)  NOT NULL CHECK (status IN ('DRAFT', 'PUBLISHED', 'RETIRED')),
    schema           jsonb        NOT NULL,
    transforms       jsonb        NOT NULL DEFAULT '[]'::jsonb,
    change_note      varchar(1000),
    published_at     timestamptz,
    published_by     uuid
);
CREATE UNIQUE INDEX ux_form_definition_version ON form_definition (record_type_code, schema_version) WHERE deleted_at IS NULL;
CREATE UNIQUE INDEX ux_form_definition_one_draft ON form_definition (record_type_code) WHERE status = 'DRAFT' AND deleted_at IS NULL;
CREATE UNIQUE INDEX ux_form_definition_one_published ON form_definition (record_type_code) WHERE status = 'PUBLISHED' AND deleted_at IS NULL;

CREATE TABLE form_snapshot (
    id          uuid PRIMARY KEY,
    created_at  timestamptz NOT NULL,
    created_by  uuid,
    reason      varchar(200) NOT NULL,
    checksum    varchar(64)  NOT NULL,
    content     jsonb        NOT NULL
);
