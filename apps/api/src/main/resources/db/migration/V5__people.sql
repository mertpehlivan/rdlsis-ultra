-- People (PLAN §6): academic title, staff position and degree are separate dimensions.

CREATE TABLE person (
    id               uuid PRIMARY KEY,
    version          bigint       NOT NULL DEFAULT 0,
    created_at       timestamptz  NOT NULL,
    created_by       uuid,
    updated_at       timestamptz  NOT NULL,
    updated_by       uuid,
    deleted_at       timestamptz,
    public_id        varchar(16)  NOT NULL UNIQUE,
    slug             varchar(160) NOT NULL,
    given_name       varchar(200) NOT NULL,
    family_name      varchar(200) NOT NULL,
    patronymic       varchar(200),
    name_variants    text[]       NOT NULL DEFAULT '{}',
    email            varchar(320),
    gender           varchar(16),
    birth_year       smallint,
    biography        jsonb,
    research_interests jsonb,
    photo_object_key varchar(255),
    status           varchar(16)  NOT NULL CHECK (status IN ('ACTIVE', 'LEFT', 'ERASED')),
    public_profile   boolean      NOT NULL DEFAULT true,
    maw_external_ref varchar(80),
    maw_researcher_id bigint,
    last_user_edit_at timestamptz,
    search_text      text
);
CREATE UNIQUE INDEX ux_person_slug ON person (slug) WHERE deleted_at IS NULL;
CREATE UNIQUE INDEX ux_person_maw_ref ON person (maw_external_ref) WHERE maw_external_ref IS NOT NULL;
CREATE INDEX ix_person_email ON person (lower(email));
CREATE INDEX ix_person_search ON person USING gin (search_text gin_trgm_ops);

CREATE TABLE affiliation (
    id             uuid PRIMARY KEY,
    version        bigint       NOT NULL DEFAULT 0,
    created_at     timestamptz  NOT NULL,
    created_by     uuid,
    updated_at     timestamptz  NOT NULL,
    updated_by     uuid,
    deleted_at     timestamptz,
    person_id      uuid         NOT NULL REFERENCES person (id),
    unit_id        uuid         NOT NULL REFERENCES org_unit (id),
    staff_position varchar(128) NOT NULL,
    is_primary     boolean      NOT NULL DEFAULT true,
    fte_percent    smallint     NOT NULL DEFAULT 100 CHECK (fte_percent BETWEEN 1 AND 100),
    start_date     date         NOT NULL,
    end_date       date,
    CHECK (end_date IS NULL OR end_date >= start_date)
);
CREATE INDEX ix_affiliation_person ON affiliation (person_id) WHERE deleted_at IS NULL;
CREATE INDEX ix_affiliation_unit ON affiliation (unit_id) WHERE deleted_at IS NULL;

CREATE TABLE academic_title_award (
    id             uuid PRIMARY KEY,
    version        bigint       NOT NULL DEFAULT 0,
    created_at     timestamptz  NOT NULL,
    created_by     uuid,
    updated_at     timestamptz  NOT NULL,
    updated_by     uuid,
    deleted_at     timestamptz,
    person_id      uuid         NOT NULL REFERENCES person (id),
    title_code     varchar(128) NOT NULL,
    conferred_on   date         NOT NULL,
    field          varchar(300)
);
CREATE INDEX ix_title_person ON academic_title_award (person_id) WHERE deleted_at IS NULL;

CREATE TABLE degree (
    id               uuid PRIMARY KEY,
    version          bigint       NOT NULL DEFAULT 0,
    created_at       timestamptz  NOT NULL,
    created_by       uuid,
    updated_at       timestamptz  NOT NULL,
    updated_by       uuid,
    deleted_at       timestamptz,
    person_id        uuid         NOT NULL REFERENCES person (id),
    level_code       varchar(128) NOT NULL,
    field            varchar(300),
    institution_name varchar(300) NOT NULL,
    institution_ror  varchar(64),
    country_code     char(2),
    year             smallint,
    thesis_title     varchar(1000)
);
CREATE INDEX ix_degree_person ON degree (person_id) WHERE deleted_at IS NULL;

CREATE TABLE admin_appointment (
    id              uuid PRIMARY KEY,
    version         bigint       NOT NULL DEFAULT 0,
    created_at      timestamptz  NOT NULL,
    created_by      uuid,
    updated_at      timestamptz  NOT NULL,
    updated_by      uuid,
    deleted_at      timestamptz,
    person_id       uuid         NOT NULL REFERENCES person (id),
    position_code   varchar(128) NOT NULL,
    unit_id         uuid         NOT NULL REFERENCES org_unit (id),
    start_date      date         NOT NULL,
    end_date        date,
    acting          boolean      NOT NULL DEFAULT false,
    CHECK (end_date IS NULL OR end_date >= start_date)
);
CREATE INDEX ix_appointment_person ON admin_appointment (person_id) WHERE deleted_at IS NULL;
CREATE INDEX ix_appointment_unit ON admin_appointment (unit_id) WHERE deleted_at IS NULL;

CREATE TABLE person_identifier (
    id             uuid PRIMARY KEY,
    version        bigint       NOT NULL DEFAULT 0,
    created_at     timestamptz  NOT NULL,
    created_by     uuid,
    updated_at     timestamptz  NOT NULL,
    updated_by     uuid,
    deleted_at     timestamptz,
    person_id      uuid         NOT NULL REFERENCES person (id),
    scheme         varchar(64)  NOT NULL,
    value          varchar(200) NOT NULL,
    verification   varchar(16)  NOT NULL CHECK (verification IN ('SELF', 'ADMIN', 'SOURCE', 'ORCID_OAUTH')),
    source         varchar(64)
);
CREATE UNIQUE INDEX ux_person_identifier ON person_identifier (scheme, lower(value)) WHERE deleted_at IS NULL;
CREATE INDEX ix_person_identifier_person ON person_identifier (person_id) WHERE deleted_at IS NULL;
