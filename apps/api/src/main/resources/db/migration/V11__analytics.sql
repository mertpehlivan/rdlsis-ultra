-- F6 analytics (docs/spec/istatistik.md §3). Fact tables are a derived read model: they are
-- rewritten by the analytics projector from domain tables and can always be rebuilt from scratch.
-- Formulas live in code (metric registry); this schema only stores facts, editable metadata,
-- frozen snapshots, targets and RDL Newton configuration.

-- ------------------------------------------------------------------ helper functions
-- Today's successor of a unit: follows MERGE / RENAME / TRANSFER lineage (istatistik.md §2.4,
-- default "current structure": past memberships map onto the successor unit).
CREATE OR REPLACE FUNCTION analytics_successor(u uuid) RETURNS uuid
    LANGUAGE plpgsql STABLE AS
$$
DECLARE
    cur uuid := u;
    nxt uuid;
    i   int  := 0;
BEGIN
    IF u IS NULL THEN
        RETURN NULL;
    END IF;
    LOOP
        SELECT l.successor_id INTO nxt
        FROM unit_lineage l
        WHERE l.predecessor_id = cur AND l.kind IN ('MERGE', 'RENAME', 'TRANSFER')
        ORDER BY l.effective_date DESC, l.created_at DESC
        LIMIT 1;
        EXIT WHEN nxt IS NULL OR i >= 20;
        cur := nxt;
        i := i + 1;
    END LOOP;
    RETURN cur;
END
$$;

-- Partial dates ('YYYY', 'YYYY-MM', 'YYYY-MM-DD') to a date: lower or upper bound of the period.
CREATE OR REPLACE FUNCTION analytics_date(v text, upper_bound boolean) RETURNS date
    LANGUAGE sql IMMUTABLE AS
$$
SELECT CASE
           WHEN v ~ '^\d{4}-\d{2}-\d{2}$' THEN v::date
           WHEN v ~ '^\d{4}-\d{2}$' THEN CASE WHEN upper_bound
                                                  THEN ((v || '-01')::date + interval '1 month' - interval '1 day')::date
                                              ELSE (v || '-01')::date END
           WHEN v ~ '^\d{4}$' THEN CASE WHEN upper_bound THEN make_date(v::int, 12, 31) ELSE make_date(v::int, 1, 1) END
           END
$$;

-- Reference date of a person inside publication year y (§2.4 "eser, yayın yılındaki birime atanır"):
-- the exact publication date when known and covered by a membership, otherwise the last day of
-- year y on which the person had any membership. NULL when no membership overlaps the year.
CREATE OR REPLACE FUNCTION analytics_ref_date(p uuid, y int, d date) RETURNS date
    LANGUAGE sql STABLE AS
$$
SELECT CASE
           WHEN y IS NULL THEN NULL
           WHEN d IS NOT NULL AND extract(year FROM d)::int = y AND EXISTS (
               SELECT 1 FROM affiliation a
               WHERE a.person_id = p AND a.deleted_at IS NULL AND a.start_date <= d
                 AND (a.end_date IS NULL OR a.end_date >= d)) THEN d
           ELSE (SELECT max(least(make_date(y, 12, 31), coalesce(a.end_date, make_date(y, 12, 31))))
                 FROM affiliation a
                 WHERE a.person_id = p AND a.deleted_at IS NULL
                   AND a.start_date <= make_date(y, 12, 31)
                   AND (a.end_date IS NULL OR a.end_date >= make_date(y, 1, 1)))
           END
$$;

-- Memberships of a person on day d, mapped to today's structure. fte_share sums to 1 across rows;
-- exactly one row is primary (primary flag, then highest FTE, then earliest start).
CREATE OR REPLACE FUNCTION analytics_units_on(p uuid, d date)
    RETURNS TABLE (unit_id uuid, hist_unit_id uuid, fte_share numeric, is_primary boolean, staff_position varchar)
    LANGUAGE sql STABLE AS
$$
WITH act AS (SELECT a.id, a.unit_id, a.fte_percent, a.is_primary, a.staff_position, a.start_date
             FROM affiliation a
             WHERE a.person_id = p AND a.deleted_at IS NULL AND d IS NOT NULL
               AND a.start_date <= d AND (a.end_date IS NULL OR a.end_date >= d)),
     ranked AS (SELECT act.*,
                       row_number() OVER (ORDER BY act.is_primary DESC, act.fte_percent DESC, act.start_date, act.id) AS rn,
                       sum(act.fte_percent) OVER () AS tot
                FROM act)
SELECT analytics_successor(r.unit_id), r.unit_id, r.fte_percent::numeric / r.tot, r.rn = 1, r.staff_position
FROM ranked r
$$;

-- ------------------------------------------------------------------ fact tables (§3.1)
CREATE TABLE f_work (
    work_id            uuid PRIMARY KEY,
    public_id          varchar(16) NOT NULL,
    year               smallint,
    pub_type           varchar(128) NOT NULL,
    journal_article    boolean     NOT NULL,
    language           varchar(16),
    oa_status          varchar(128),
    oa_open            boolean,
    retracted          boolean     NOT NULL,
    removed_at_source  boolean     NOT NULL,
    has_internal_author boolean    NOT NULL,
    eligible           boolean     NOT NULL,
    venue_key          varchar(1000),
    venue_name         varchar(1000),
    issn               varchar(300),
    best_index         varchar(64),
    author_count       int         NOT NULL,
    fwci               numeric(10, 4),
    citation_percentile numeric(6, 4),
    sdgs               smallint[]  NOT NULL,
    e2                 boolean     NOT NULL,
    address_known      boolean     NOT NULL,
    is_public          boolean     NOT NULL,
    title              text
);
CREATE INDEX ix_f_work_year ON f_work (year) WHERE eligible;

CREATE TABLE f_work_author (
    work_id        uuid        NOT NULL,
    person_id      uuid        NOT NULL,
    position       int         NOT NULL,
    is_first       boolean     NOT NULL,
    is_last        boolean     NOT NULL,
    is_corresponding boolean   NOT NULL,
    author_share   numeric(12, 10) NOT NULL,
    ref_date       date,
    in_period      boolean     NOT NULL,
    unit_id        uuid,
    hist_unit_id   uuid,
    unit_path      ltree,
    is_primary     boolean     NOT NULL,
    fte_share      numeric(12, 10) NOT NULL,
    title_code     varchar(128),
    staff_position varchar(128),
    cur_unit_id    uuid,
    cur_unit_path  ltree
);
CREATE INDEX ix_f_work_author_work ON f_work_author (work_id);
CREATE INDEX ix_f_work_author_person ON f_work_author (person_id);
CREATE INDEX ix_f_work_author_path ON f_work_author USING gist (unit_path);
CREATE INDEX ix_f_work_author_cur_path ON f_work_author USING gist (cur_unit_path);

CREATE TABLE f_work_citation (
    work_id   uuid        NOT NULL,
    source    varchar(16) NOT NULL,
    citations int         NOT NULL,
    PRIMARY KEY (work_id, source)
);

CREATE TABLE f_work_citation_year (
    work_id   uuid        NOT NULL,
    source    varchar(16) NOT NULL,
    year      smallint    NOT NULL,
    citations int         NOT NULL,
    PRIMARY KEY (work_id, source, year)
);

CREATE TABLE f_work_quartile (
    work_id      uuid        NOT NULL,
    source       varchar(24) NOT NULL,
    quartile     varchar(16) NOT NULL,
    proxy_year   boolean     NOT NULL,
    future_proxy boolean     NOT NULL,
    PRIMARY KEY (work_id, source)
);

CREATE TABLE f_work_index (
    work_id    uuid        NOT NULL,
    index_code varchar(64) NOT NULL,
    tier       int         NOT NULL,
    wos_core   boolean     NOT NULL,
    PRIMARY KEY (work_id, index_code)
);

CREATE TABLE f_person_period (
    person_id      uuid        NOT NULL,
    year           smallint    NOT NULL,
    ref_date       date        NOT NULL,
    unit_id        uuid,
    hist_unit_id   uuid,
    unit_path      ltree,
    staff_position varchar(128),
    academic       boolean     NOT NULL,
    title_code     varchar(128),
    gender         varchar(16),
    birth_year     smallint,
    age            int,
    PRIMARY KEY (person_id, year)
);
CREATE INDEX ix_f_person_period_path ON f_person_period USING gist (unit_path);

-- one table for every non-publication record kind (projects, IP, supervision, teaching, awards, activities)
CREATE TABLE f_record (
    record_id        uuid PRIMARY KEY,
    public_id        varchar(16) NOT NULL,
    core_kind        varchar(32) NOT NULL,
    type_code        varchar(128) NOT NULL,
    group_code       varchar(64),
    sub_type         varchar(128),
    status_code      varchar(128),
    start_date       date,
    end_date         date,
    ongoing          boolean     NOT NULL,
    event_date       date,
    application_date date,
    registration_date date,
    office_code      varchar(128),
    scope_code       varchar(128),
    role_code        varchar(128),
    country_code     varchar(2),
    programme_code   varchar(128),
    funder_class     varchar(64),
    amount           numeric(18, 2),
    currency         char(3),
    academic_year    varchar(9),
    ay_start         smallint,
    semester_code    varchar(128),
    weekly_hours     numeric(8, 2),
    student_count    int,
    advisor_main     boolean,
    internal_student boolean,
    sdgs             smallint[]  NOT NULL,
    is_public        boolean     NOT NULL,
    anchor_date      date,
    cancelled        boolean     NOT NULL,
    eligible         boolean     NOT NULL,
    title            text
);
CREATE INDEX ix_f_record_kind ON f_record (core_kind) WHERE eligible;

CREATE TABLE f_record_member (
    record_id     uuid        NOT NULL,
    person_id     uuid        NOT NULL,
    role          varchar(128),
    unit_id       uuid,
    hist_unit_id  uuid,
    unit_path     ltree,
    title_code    varchar(128),
    cur_unit_id   uuid,
    cur_unit_path ltree,
    PRIMARY KEY (record_id, person_id)
);
CREATE INDEX ix_f_record_member_person ON f_record_member (person_id);
CREATE INDEX ix_f_record_member_path ON f_record_member USING gist (unit_path);

CREATE TABLE f_data_quality (
    person_id          uuid PRIMARY KEY,
    identifier_schemes text[]      NOT NULL,
    unknown_year_works int         NOT NULL,
    pending_inbox      int         NOT NULL,
    unmatched_works    int         NOT NULL,
    removed_works      int         NOT NULL,
    retracted_works    int         NOT NULL,
    last_user_edit_at  timestamptz,
    academic           boolean     NOT NULL,
    active             boolean     NOT NULL,
    cur_unit_id        uuid,
    cur_unit_path      ltree
);
CREATE INDEX ix_f_data_quality_path ON f_data_quality USING gist (cur_unit_path);

-- ------------------------------------------------------------------ frozen snapshots (§3.4)
CREATE TABLE s_work (snapshot_id uuid NOT NULL, LIKE f_work);
CREATE TABLE s_work_author (snapshot_id uuid NOT NULL, LIKE f_work_author);
CREATE TABLE s_work_citation (snapshot_id uuid NOT NULL, LIKE f_work_citation);
CREATE TABLE s_work_citation_year (snapshot_id uuid NOT NULL, LIKE f_work_citation_year);
CREATE TABLE s_work_quartile (snapshot_id uuid NOT NULL, LIKE f_work_quartile);
CREATE TABLE s_work_index (snapshot_id uuid NOT NULL, LIKE f_work_index);
CREATE TABLE s_person_period (snapshot_id uuid NOT NULL, LIKE f_person_period);
CREATE TABLE s_record (snapshot_id uuid NOT NULL, LIKE f_record);
CREATE TABLE s_record_member (snapshot_id uuid NOT NULL, LIKE f_record_member);
CREATE TABLE s_data_quality (snapshot_id uuid NOT NULL, LIKE f_data_quality);
CREATE INDEX ix_s_work ON s_work (snapshot_id);
CREATE INDEX ix_s_work_author ON s_work_author (snapshot_id);
CREATE INDEX ix_s_work_citation ON s_work_citation (snapshot_id);
CREATE INDEX ix_s_work_citation_year ON s_work_citation_year (snapshot_id);
CREATE INDEX ix_s_work_quartile ON s_work_quartile (snapshot_id);
CREATE INDEX ix_s_work_index ON s_work_index (snapshot_id);
CREATE INDEX ix_s_person_period ON s_person_period (snapshot_id);
CREATE INDEX ix_s_record ON s_record (snapshot_id);
CREATE INDEX ix_s_record_member ON s_record_member (snapshot_id);
CREATE INDEX ix_s_data_quality ON s_data_quality (snapshot_id);

CREATE TABLE analytics_period (
    id               uuid PRIMARY KEY,
    code             varchar(64)  NOT NULL UNIQUE,
    name             jsonb        NOT NULL,
    year_from        smallint,
    year_to          smallint,
    status           varchar(12)  NOT NULL CHECK (status IN ('FROZEN', 'UNFROZEN')),
    data_versions    jsonb        NOT NULL DEFAULT '{}'::jsonb,
    freeze_reason    varchar(1000),
    frozen_at        timestamptz  NOT NULL,
    frozen_by        uuid,
    unfreeze_reason  varchar(1000),
    unfrozen_at      timestamptz,
    unfrozen_by      uuid
);

-- ------------------------------------------------------------------ registry metadata (§3.2)
-- Admin-editable presentation only: labels, descriptions, defaults, k threshold, dashboard placement.
-- Formulas are code; there is deliberately no column that could hold one.
CREATE TABLE analytics_metric_meta (
    code         varchar(64) PRIMARY KEY,
    version      bigint      NOT NULL DEFAULT 0,
    labels       jsonb       NOT NULL,
    descriptions jsonb       NOT NULL,
    defaults     jsonb       NOT NULL DEFAULT '{}'::jsonb,
    k_threshold  int CHECK (k_threshold IS NULL OR k_threshold >= 5),
    dashboards   text[]      NOT NULL DEFAULT '{}',
    hidden       boolean     NOT NULL DEFAULT false,
    updated_at   timestamptz NOT NULL,
    updated_by   uuid
);

CREATE TABLE analytics_setting (
    key        varchar(64) PRIMARY KEY,
    value      jsonb       NOT NULL,
    updated_at timestamptz NOT NULL DEFAULT now(),
    updated_by uuid
);
INSERT INTO analytics_setting (key, value) VALUES
('citationSource', '"WOS"'),
('quartileSource', '"SJR"'),
('kThreshold', '10'),
('fwciMinCoverage', '0.5'),
('officialProxyYear', 'true'),
('staleProfileDays', '365');

-- data version per metric family: cache keys include it; a citation refresh never invalidates projects
CREATE TABLE analytics_data_version (
    family     varchar(16) PRIMARY KEY,
    version    bigint      NOT NULL DEFAULT 0,
    updated_at timestamptz NOT NULL DEFAULT now()
);
INSERT INTO analytics_data_version (family) VALUES ('pub'), ('cit'), ('staff'), ('rec'), ('dq');

CREATE TABLE analytics_reconciliation_run (
    id          uuid PRIMARY KEY,
    started_at  timestamptz NOT NULL,
    finished_at timestamptz,
    drift       jsonb       NOT NULL DEFAULT '{}'::jsonb,
    repaired    int         NOT NULL DEFAULT 0,
    status      varchar(16) NOT NULL
);

-- ------------------------------------------------------------------ targets (P20)
CREATE TABLE analytics_target (
    id           uuid PRIMARY KEY,
    version      bigint       NOT NULL DEFAULT 0,
    unit_id      uuid,
    metric_code  varchar(64)  NOT NULL,
    year         smallint     NOT NULL,
    target_value numeric(18, 4) NOT NULL,
    options      jsonb        NOT NULL DEFAULT '{}'::jsonb,
    note         varchar(1000),
    created_at   timestamptz  NOT NULL,
    created_by   uuid,
    updated_at   timestamptz  NOT NULL,
    updated_by   uuid,
    deleted_at   timestamptz
);
CREATE UNIQUE INDEX ux_analytics_target ON analytics_target (coalesce(unit_id, '00000000-0000-0000-0000-000000000000'::uuid), metric_code, year)
    WHERE deleted_at IS NULL;

-- ------------------------------------------------------------------ RDL Newton (§7.1)
CREATE TABLE analytics_newton_config (
    id            uuid PRIMARY KEY,
    version_no    int          NOT NULL,
    status        varchar(12)  NOT NULL CHECK (status IN ('DRAFT', 'PUBLISHED', 'RETIRED')),
    weights       jsonb        NOT NULL,
    thresholds    jsonb        NOT NULL,
    normalization varchar(8)   NOT NULL CHECK (normalization IN ('LINEAR', 'LOG')),
    window_years  int          NOT NULL CHECK (window_years BETWEEN 1 AND 50),
    created_at    timestamptz  NOT NULL,
    created_by    uuid,
    published_at  timestamptz,
    published_by  uuid
);
CREATE UNIQUE INDEX ux_newton_published ON analytics_newton_config (status) WHERE status = 'PUBLISHED';

CREATE TABLE analytics_newton_score (
    id          uuid PRIMARY KEY,
    person_id   uuid          NOT NULL,
    config_id   uuid          NOT NULL REFERENCES analytics_newton_config (id),
    computed_at timestamptz   NOT NULL,
    score       numeric(8, 4) NOT NULL,
    components  jsonb         NOT NULL
);
CREATE INDEX ix_newton_score_person ON analytics_newton_score (person_id, computed_at DESC);

INSERT INTO analytics_newton_config (id, version_no, status, weights, thresholds, normalization, window_years, created_at, published_at)
VALUES (gen_random_uuid(), 1, 'PUBLISHED',
        '{"education":0.25,"publication":0.35,"project":0.20,"invention":0.10,"reputation":0.10}',
        '{"education":10,"publication":25,"project":10,"invention":3,"reputation":20}',
        'LINEAR', 5, now(), now());

-- journal articles = quartile denominator (istatistik.md §2.7: article, review); admin-editable flag
UPDATE ref_item SET meta = meta || '{"journalArticle":true}'::jsonb
WHERE list_code = 'publication_type' AND code IN ('core:article', 'core:review');
