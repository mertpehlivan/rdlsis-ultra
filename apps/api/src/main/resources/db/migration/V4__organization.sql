-- Organisation tree (PLAN §6). path = ltree of unit ids (hex, no dashes) from the root.

CREATE TABLE org_unit (
    id            uuid PRIMARY KEY,
    version       bigint       NOT NULL DEFAULT 0,
    created_at    timestamptz  NOT NULL,
    created_by    uuid,
    updated_at    timestamptz  NOT NULL,
    updated_by    uuid,
    deleted_at    timestamptz,
    public_id     varchar(16)  NOT NULL UNIQUE,
    slug          varchar(160) NOT NULL,
    code          varchar(64),
    name          jsonb        NOT NULL,
    short_name    jsonb,
    unit_type     varchar(128) NOT NULL,
    parent_id     uuid REFERENCES org_unit (id),
    path          ltree        NOT NULL,
    sort_order    int          NOT NULL DEFAULT 0,
    valid_from    date,
    valid_to      date,
    yoksis_id     varchar(32),
    website       varchar(255),
    email         varchar(320)
);
CREATE UNIQUE INDEX ux_org_unit_slug ON org_unit (slug) WHERE deleted_at IS NULL;
CREATE UNIQUE INDEX ux_org_unit_yoksis ON org_unit (yoksis_id) WHERE yoksis_id IS NOT NULL AND deleted_at IS NULL;
CREATE INDEX ix_org_unit_path ON org_unit USING gist (path);
CREATE INDEX ix_org_unit_parent ON org_unit (parent_id);

CREATE TABLE unit_lineage (
    id              uuid PRIMARY KEY,
    predecessor_id  uuid        NOT NULL REFERENCES org_unit (id),
    successor_id    uuid        NOT NULL REFERENCES org_unit (id),
    kind            varchar(16) NOT NULL CHECK (kind IN ('MERGE', 'SPLIT', 'RENAME', 'TRANSFER')),
    effective_date  date        NOT NULL,
    note            varchar(500),
    created_at      timestamptz NOT NULL,
    created_by      uuid
);
CREATE INDEX ix_unit_lineage_pred ON unit_lineage (predecessor_id);
