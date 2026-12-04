-- F3 typed academic records (PLAN §6). Core fields are typed columns; institution fields in extra (validated).

-- ------------------------------------------------------------------ publications
CREATE TABLE publication (
    id                uuid PRIMARY KEY,
    version           bigint       NOT NULL DEFAULT 0,
    created_at        timestamptz  NOT NULL,
    created_by        uuid,
    updated_at        timestamptz  NOT NULL,
    updated_by        uuid,
    deleted_at        timestamptz,
    public_id         varchar(16)  NOT NULL UNIQUE,
    record_type_code  varchar(128) NOT NULL,
    schema_version    int          NOT NULL,
    publication_type  varchar(128) NOT NULL,
    title             jsonb        NOT NULL,
    abstract          jsonb,
    year              smallint,
    publication_date  varchar(10),
    venue_name        varchar(1000),
    volume            varchar(50),
    issue             varchar(50),
    pages             varchar(50),
    language          varchar(16),
    scope             varchar(128),
    peer_reviewed     boolean,
    open_access       varchar(128),
    url               varchar(2000),
    keywords          text[]       NOT NULL DEFAULT '{}',
    sdgs              smallint[]   NOT NULL DEFAULT '{}',
    is_retracted      boolean      NOT NULL DEFAULT false,
    extra             jsonb        NOT NULL DEFAULT '{}'::jsonb,
    visibility        varchar(16)  NOT NULL DEFAULT 'PUBLIC' CHECK (visibility IN ('PUBLIC', 'INSTITUTION', 'PRIVATE')),
    source            varchar(16)  NOT NULL DEFAULT 'MANUAL',
    maw_publication_id bigint,
    field_provenance  jsonb        NOT NULL DEFAULT '{}'::jsonb,
    search_text       text
);
CREATE INDEX ix_publication_year ON publication (year) WHERE deleted_at IS NULL;
CREATE INDEX ix_publication_type ON publication (publication_type) WHERE deleted_at IS NULL;
CREATE UNIQUE INDEX ux_publication_maw ON publication (maw_publication_id) WHERE maw_publication_id IS NOT NULL AND deleted_at IS NULL;
CREATE INDEX ix_publication_search ON publication USING gin (search_text gin_trgm_ops);

CREATE TABLE publication_identifier (
    id             uuid PRIMARY KEY,
    publication_id uuid         NOT NULL REFERENCES publication (id),
    scheme         varchar(16)  NOT NULL CHECK (scheme IN ('doi', 'wos', 'scopus', 'pmid', 'openalex', 'isbn', 'issn', 'arxiv', 'handle')),
    value          varchar(300) NOT NULL,
    deleted_at     timestamptz
);
-- one canonical publication per external identifier (rdl-sis duplicated works by DOI variants)
CREATE UNIQUE INDEX ux_publication_identifier ON publication_identifier (scheme, value)
    WHERE deleted_at IS NULL AND scheme IN ('doi', 'wos', 'scopus', 'pmid', 'openalex', 'arxiv', 'handle');
CREATE INDEX ix_publication_identifier_pub ON publication_identifier (publication_id);

CREATE TABLE publication_contributor (
    id               uuid PRIMARY KEY,
    publication_id   uuid         NOT NULL REFERENCES publication (id),
    position         int          NOT NULL,
    name             varchar(500) NOT NULL,
    person_id        uuid REFERENCES person (id),
    orcid            varchar(19),
    role             varchar(64),
    is_corresponding boolean      NOT NULL DEFAULT false,
    affiliation_text varchar(2000),
    institution_match varchar(16) NOT NULL DEFAULT 'UNKNOWN' CHECK (institution_match IN ('UNKNOWN', 'MATCHED', 'NOT_MATCHED', 'CONFIRMED', 'REJECTED')),
    confirmed        boolean      NOT NULL DEFAULT false,
    UNIQUE (publication_id, position)
);
CREATE INDEX ix_publication_contributor_person ON publication_contributor (person_id) WHERE person_id IS NOT NULL;

CREATE TABLE publication_relation (
    id         uuid PRIMARY KEY,
    from_id    uuid        NOT NULL REFERENCES publication (id),
    to_id      uuid        NOT NULL REFERENCES publication (id),
    kind       varchar(32) NOT NULL CHECK (kind IN ('VERSION_OF', 'CORRECTION_OF', 'RETRACTION_OF', 'PART_OF', 'DATA_FOR', 'TRANSLATION_OF')),
    created_at timestamptz NOT NULL,
    created_by uuid,
    UNIQUE (from_id, to_id, kind),
    CHECK (from_id <> to_id)
);

-- ------------------------------------------------------------------ other CV records
CREATE TABLE cv_record (
    id                     uuid PRIMARY KEY,
    version                bigint       NOT NULL DEFAULT 0,
    created_at             timestamptz  NOT NULL,
    created_by             uuid,
    updated_at             timestamptz  NOT NULL,
    updated_by             uuid,
    deleted_at             timestamptz,
    public_id              varchar(16)  NOT NULL UNIQUE,
    record_type_code       varchar(128) NOT NULL,
    core_kind              varchar(32)  NOT NULL,
    schema_version         int          NOT NULL,
    title                  jsonb,
    sub_type               varchar(128),
    period_start           varchar(10),
    period_end             varchar(10),
    period_ongoing         boolean      NOT NULL DEFAULT false,
    event_date             varchar(10),
    institution            varchar(1000),
    country_code           varchar(2),
    role_code              varchar(128),
    scope_code             varchar(128),
    status_code            varchar(128),
    funder                 varchar(500),
    funder_ror             varchar(64),
    programme_code         varchar(128),
    grant_number           varchar(128),
    amount                 numeric(18, 2),
    currency               char(3),
    office_code            varchar(128),
    application_number     varchar(128),
    application_date       varchar(10),
    registration_number    varchar(128),
    registration_date      varchar(10),
    student_name           varchar(300),
    advisor_role           varchar(128),
    internal_student       boolean,
    course_code            varchar(64),
    academic_year          varchar(9),
    semester_code          varchar(128),
    weekly_theory_hours    numeric(6, 2),
    weekly_practice_hours  numeric(6, 2),
    student_count          int,
    grantor                varchar(500),
    sdgs                   smallint[]   NOT NULL DEFAULT '{}',
    extra                  jsonb        NOT NULL DEFAULT '{}'::jsonb,
    visibility             varchar(16)  NOT NULL DEFAULT 'PUBLIC' CHECK (visibility IN ('PUBLIC', 'INSTITUTION', 'PRIVATE')),
    source                 varchar(16)  NOT NULL DEFAULT 'MANUAL'
);
CREATE INDEX ix_cv_record_kind ON cv_record (core_kind, record_type_code) WHERE deleted_at IS NULL;
-- shared-record de-duplication helpers (grant / registration numbers)
CREATE INDEX ix_cv_record_grant ON cv_record (lower(grant_number)) WHERE grant_number IS NOT NULL AND deleted_at IS NULL;
CREATE INDEX ix_cv_record_registration ON cv_record (lower(registration_number)) WHERE registration_number IS NOT NULL AND deleted_at IS NULL;

CREATE TABLE record_participant (
    id         uuid PRIMARY KEY,
    record_id  uuid         NOT NULL REFERENCES cv_record (id),
    position   int          NOT NULL,
    name       varchar(500) NOT NULL,
    person_id  uuid REFERENCES person (id),
    orcid      varchar(19),
    role       varchar(128),
    confirmed  boolean      NOT NULL DEFAULT false,
    UNIQUE (record_id, position)
);
CREATE INDEX ix_record_participant_person ON record_participant (person_id) WHERE person_id IS NOT NULL;
