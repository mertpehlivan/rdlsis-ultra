-- F4: MAW ingestion (spec/maw-contract.md, spec/maw-metrik-semantigi.md).

-- record type ← publication type mapping used when a MAW work is imported
ALTER TABLE record_type ADD COLUMN source_mapping jsonb NOT NULL DEFAULT '{}'::jsonb;

-- additional canonical publication metrics from MAW
ALTER TABLE publication ADD COLUMN fwci numeric(10, 4);
ALTER TABLE publication ADD COLUMN citation_percentile numeric(6, 4);
ALTER TABLE publication ADD COLUMN institution_address_match varchar(16) NOT NULL DEFAULT 'UNKNOWN';

-- per-source citation counts of a publication (never summed across sources: M5)
CREATE TABLE publication_source_metric (
    publication_id uuid        NOT NULL REFERENCES publication (id),
    source         varchar(16) NOT NULL,
    external_id    varchar(200),
    citations      int,
    citations_alt  int,
    active         boolean     NOT NULL DEFAULT true,
    last_seen_at   timestamptz,
    updated_at     timestamptz NOT NULL,
    PRIMARY KEY (publication_id, source)
);

CREATE TABLE publication_citation_year (
    publication_id uuid        NOT NULL REFERENCES publication (id),
    source         varchar(16) NOT NULL,
    year           smallint    NOT NULL,
    citations      int         NOT NULL,
    PRIMARY KEY (publication_id, source, year)
);

CREATE TABLE publication_quartile (
    publication_id uuid        NOT NULL REFERENCES publication (id),
    source         varchar(24) NOT NULL CHECK (source IN ('SJR', 'JCR', 'SCOPUS_CITESCORE', 'TRDIZIN')),
    best_quartile  varchar(2),
    metric_year    smallint,
    pub_year       smallint,
    proxy_year     boolean     NOT NULL DEFAULT false,
    value          numeric(12, 4),
    PRIMARY KEY (publication_id, source)
);

CREATE TABLE publication_index (
    publication_id uuid         NOT NULL REFERENCES publication (id),
    index_code     varchar(64)  NOT NULL,
    PRIMARY KEY (publication_id, index_code)
);

-- person-level metric time series (M4): one row per observation
CREATE TABLE metric_observation (
    id           uuid PRIMARY KEY,
    person_id    uuid        NOT NULL REFERENCES person (id),
    source       varchar(16) NOT NULL,
    metric       varchar(32) NOT NULL,
    value        numeric(14, 4),
    computed     boolean     NOT NULL DEFAULT false,
    observed_at  timestamptz NOT NULL,
    source_date  timestamptz
);
CREATE INDEX ix_metric_observation ON metric_observation (person_id, source, metric, observed_at DESC);

-- harvest requests mirrored from MAW
CREATE TABLE harvest_request (
    id                   uuid PRIMARY KEY,
    person_id            uuid         NOT NULL REFERENCES person (id),
    maw_request_id       bigint,
    maw_researcher_id    bigint,
    status               varchar(20)  NOT NULL CHECK (status IN ('QUEUED', 'RUNNING', 'FETCHED', 'PROCESSED', 'FRESH', 'FAILED', 'CANCELLED')),
    priority             varchar(12)  NOT NULL DEFAULT 'user',
    requested_at         timestamptz,
    maw_finished_at      timestamptz,
    progress             jsonb        NOT NULL DEFAULT '{}'::jsonb,
    summary              jsonb        NOT NULL DEFAULT '{}'::jsonb,
    error                varchar(1000),
    process_attempts     int          NOT NULL DEFAULT 0,
    next_attempt_at      timestamptz,
    created_at           timestamptz  NOT NULL,
    created_by           uuid,
    updated_at           timestamptz  NOT NULL,
    batch_id             uuid
);
CREATE INDEX ix_harvest_request_active ON harvest_request (status) WHERE status IN ('QUEUED', 'RUNNING', 'FETCHED');
CREATE UNIQUE INDEX ux_harvest_request_live ON harvest_request (person_id) WHERE status IN ('QUEUED', 'RUNNING', 'FETCHED');

CREATE TABLE maw_sync_state (
    person_id          uuid PRIMARY KEY REFERENCES person (id),
    watermark          timestamptz,
    last_full_pull_at  timestamptz,
    baseline_seeded    boolean     NOT NULL DEFAULT false,
    last_overview      jsonb,
    updated_at         timestamptz NOT NULL
);

-- inbox: works MAW proposes for a person
CREATE TABLE ingestion_candidate (
    id                   uuid PRIMARY KEY,
    person_id            uuid         NOT NULL REFERENCES person (id),
    maw_publication_id   bigint       NOT NULL,
    status               varchar(16)  NOT NULL CHECK (status IN ('PENDING', 'APPLIED', 'AUTO_APPLIED', 'REJECTED', 'SUPERSEDED')),
    matched_publication  uuid,
    payload              jsonb        NOT NULL,
    reasons              jsonb        NOT NULL DEFAULT '[]'::jsonb,
    batch_id             uuid,
    created_at           timestamptz  NOT NULL,
    decided_at           timestamptz,
    decided_by           uuid
);
CREATE UNIQUE INDEX ux_candidate_open ON ingestion_candidate (person_id, maw_publication_id) WHERE status = 'PENDING';
CREATE INDEX ix_candidate_person ON ingestion_candidate (person_id, status);

-- rejection memory: rejected works never come back (A3)
CREATE TABLE rejected_match (
    id                 uuid PRIMARY KEY,
    person_id          uuid        NOT NULL REFERENCES person (id),
    maw_publication_id bigint,
    doi                varchar(300),
    wos_ut             varchar(64),
    scopus_eid         varchar(64),
    reason             varchar(16) NOT NULL CHECK (reason IN ('NOT_MINE', 'DUPLICATE', 'WRONG_DATA', 'OTHER')),
    note               varchar(1000),
    created_at         timestamptz NOT NULL,
    created_by         uuid
);
CREATE INDEX ix_rejected_person ON rejected_match (person_id);
