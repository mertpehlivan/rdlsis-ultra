-- Analytics completion (docs/spec/istatistik.md §2.9, §4, §5, §6.3; istatistik-roller-panolar.md §7):
-- exchange rates, new fact columns for the remaining catalogue metrics, MAW reconciliation, the report
-- centre (background jobs and subscriptions) and the one-time role upgrade marker.

-- ------------------------------------------------------------------ exchange rates (§2.9)
-- rate = units of base_currency for one unit of currency in that year (e.g. TCMB yearly average buying rate).
CREATE TABLE exchange_rate (
    id            uuid PRIMARY KEY,
    version       bigint        NOT NULL DEFAULT 0,
    created_at    timestamptz   NOT NULL,
    created_by    uuid,
    updated_at    timestamptz   NOT NULL,
    updated_by    uuid,
    deleted_at    timestamptz,
    currency      char(3)       NOT NULL CHECK (currency ~ '^[A-Z]{3}$'),
    base_currency char(3)       NOT NULL CHECK (base_currency ~ '^[A-Z]{3}$'),
    year          smallint      NOT NULL CHECK (year BETWEEN 1950 AND 2200),
    rate          numeric(20, 8) NOT NULL CHECK (rate > 0),
    source_label  varchar(300)  NOT NULL,
    rate_date     date,
    note          varchar(1000),
    CHECK (currency <> base_currency)
);
CREATE UNIQUE INDEX ux_exchange_rate ON exchange_rate (currency, base_currency, year) WHERE deleted_at IS NULL;

-- ------------------------------------------------------------------ structured countries of a work (OpenAlex via MAW)
-- NULL = unknown (MAW provides countries only for OpenAlex records); never parsed from free-text addresses.
ALTER TABLE publication ADD COLUMN countries text[];

-- ------------------------------------------------------------------ new fact columns (live and snapshot tables, same order)
ALTER TABLE f_work ADD COLUMN keywords text[] NOT NULL DEFAULT '{}', ADD COLUMN countries text[];
ALTER TABLE s_work ADD COLUMN keywords text[] NOT NULL DEFAULT '{}', ADD COLUMN countries text[];

ALTER TABLE f_person_period ADD COLUMN degree_level varchar(128), ADD COLUMN degree_country varchar(2),
    ADD COLUMN foreign_languages text[] NOT NULL DEFAULT '{}', ADD COLUMN admin_positions text[] NOT NULL DEFAULT '{}';
ALTER TABLE s_person_period ADD COLUMN degree_level varchar(128), ADD COLUMN degree_country varchar(2),
    ADD COLUMN foreign_languages text[] NOT NULL DEFAULT '{}', ADD COLUMN admin_positions text[] NOT NULL DEFAULT '{}';

ALTER TABLE f_record ADD COLUMN funder_key varchar(600), ADD COLUMN funder_name varchar(500),
    ADD COLUMN grantor_key varchar(600), ADD COLUMN grantor_name varchar(500), ADD COLUMN awarding_body varchar(128),
    ADD COLUMN partner_countries text[] NOT NULL DEFAULT '{}', ADD COLUMN partner_count int NOT NULL DEFAULT 0;
ALTER TABLE s_record ADD COLUMN funder_key varchar(600), ADD COLUMN funder_name varchar(500),
    ADD COLUMN grantor_key varchar(600), ADD COLUMN grantor_name varchar(500), ADD COLUMN awarding_body varchar(128),
    ADD COLUMN partner_countries text[] NOT NULL DEFAULT '{}', ADD COLUMN partner_count int NOT NULL DEFAULT 0;

-- facts written before this migration lack the new columns: FactsUpgrade rebuilds them once at start-up
INSERT INTO analytics_setting (key, value) VALUES ('factsSchemaVersion', '1') ON CONFLICT (key) DO NOTHING;
-- data-version families of the new inputs (cache keys): exchange rates, MAW reconciliation results
INSERT INTO analytics_data_version (family) VALUES ('fx'), ('maw') ON CONFLICT (family) DO NOTHING;

-- ------------------------------------------------------------------ MAW reconciliation (§6.3)
-- works MAW returned for a person but Ultra excluded by rule (no title, Scholar-only, ORCID-only without DOI)
CREATE TABLE maw_excluded_work (
    person_id          uuid        NOT NULL REFERENCES person (id),
    maw_publication_id bigint      NOT NULL,
    reason             varchar(32) NOT NULL,
    last_seen_at       timestamptz NOT NULL,
    PRIMARY KEY (person_id, maw_publication_id)
);

CREATE TABLE analytics_maw_reconciliation_run (
    id           uuid PRIMARY KEY,
    started_at   timestamptz NOT NULL,
    finished_at  timestamptz,
    persons      int         NOT NULL DEFAULT 0,
    unexplained  int         NOT NULL DEFAULT 0,
    status       varchar(16) NOT NULL
);

-- latest result per person (difference = MAW overview total − (Ultra confirmed active works − manual-only works))
CREATE TABLE analytics_maw_reconciliation (
    person_id        uuid PRIMARY KEY REFERENCES person (id),
    run_id           uuid        NOT NULL,
    computed_at      timestamptz NOT NULL,
    overview_at      timestamptz,
    maw_total        int,
    ultra_total      int         NOT NULL,
    manual_only      int         NOT NULL,
    pending_inbox    int         NOT NULL,
    rejected         int         NOT NULL,
    excluded_by_rule int         NOT NULL,
    merge_pending    int         NOT NULL,
    difference       int,
    explained        int,
    unexplained      int,
    status           varchar(16) NOT NULL CHECK (status IN ('MATCH', 'EXPLAINED', 'UNEXPLAINED', 'NO_OVERVIEW'))
);

-- ------------------------------------------------------------------ report centre (§5)
CREATE TABLE report_job (
    id              uuid PRIMARY KEY,
    user_id         uuid         NOT NULL REFERENCES user_account (id),
    report_code     varchar(32)  NOT NULL,
    params          jsonb        NOT NULL DEFAULT '{}'::jsonb,
    format          varchar(8)   NOT NULL CHECK (format IN ('xlsx', 'pdf')),
    locale          varchar(5)   NOT NULL,
    status          varchar(12)  NOT NULL CHECK (status IN ('RUNNING', 'DONE', 'FAILED')),
    background      boolean      NOT NULL DEFAULT false,
    subscription_id uuid,
    filename        varchar(300),
    content_type    varchar(120),
    content         bytea,
    error           varchar(1000),
    created_at      timestamptz  NOT NULL,
    finished_at     timestamptz,
    expires_at      timestamptz  NOT NULL
);
CREATE INDEX ix_report_job_user ON report_job (user_id, created_at DESC);
CREATE INDEX ix_report_job_expiry ON report_job (expires_at);

CREATE TABLE report_subscription (
    id          uuid PRIMARY KEY,
    version     bigint       NOT NULL DEFAULT 0,
    user_id     uuid         NOT NULL REFERENCES user_account (id),
    report_code varchar(32)  NOT NULL,
    params      jsonb        NOT NULL DEFAULT '{}'::jsonb,
    format      varchar(8)   NOT NULL CHECK (format IN ('xlsx', 'pdf')),
    locale      varchar(5)   NOT NULL,
    frequency   varchar(8)   NOT NULL CHECK (frequency IN ('WEEKLY', 'MONTHLY')),
    next_run_at timestamptz  NOT NULL,
    last_run_at timestamptz,
    active      boolean      NOT NULL DEFAULT true,
    created_at  timestamptz  NOT NULL,
    updated_at  timestamptz  NOT NULL
);
CREATE INDEX ix_report_subscription_due ON report_subscription (next_run_at) WHERE active;

INSERT INTO email_template (id, created_at, updated_at, code, locale, subject, body_html, body_text) VALUES
(gen_random_uuid(), now(), now(), 'report.ready', 'tr',
 '{{institution}}: {{report}} raporunuz hazır',
 '<p>Sayın {{name}},</p><p>{{report}} raporunuz ({{period}}) hazırlandı. Rapor yetki kapsamınızdaki verilerle üretilmiştir ve {{expires}} tarihine kadar indirilebilir.</p><p><a href="{{link}}">Raporu indir</a></p><p>Saygılarımızla,<br>{{institution}}</p>',
 'Sayın {{name}},

{{report}} raporunuz ({{period}}) hazırlandı. Rapor yetki kapsamınızdaki verilerle üretilmiştir ve {{expires}} tarihine kadar indirilebilir.

{{link}}

Saygılarımızla,
{{institution}}'),
(gen_random_uuid(), now(), now(), 'report.ready', 'en',
 '{{institution}}: your report {{report}} is ready',
 '<p>Dear {{name}},</p><p>Your report {{report}} ({{period}}) has been generated from the data within your access scope. It can be downloaded until {{expires}}.</p><p><a href="{{link}}">Download the report</a></p><p>Kind regards,<br>{{institution}}</p>',
 'Dear {{name}},

Your report {{report}} ({{period}}) has been generated from the data within your access scope. It can be downloaded until {{expires}}.

{{link}}

Kind regards,
{{institution}}'),
(gen_random_uuid(), now(), now(), 'report.ready', 'az',
 '{{institution}}: {{report}} hesabatınız hazırdır',
 '<p>Hörmətli {{name}},</p><p>{{report}} hesabatınız ({{period}}) səlahiyyət əhatənizdəki məlumatlar əsasında hazırlanmışdır və {{expires}} tarixinədək yüklənə bilər.</p><p><a href="{{link}}">Hesabatı yüklə</a></p><p>Hörmətlə,<br>{{institution}}</p>',
 'Hörmətli {{name}},

{{report}} hesabatınız ({{period}}) səlahiyyət əhatənizdəki məlumatlar əsasında hazırlanmışdır və {{expires}} tarixinədək yüklənə bilər.

{{link}}

Hörmətlə,
{{institution}}');

-- ------------------------------------------------------------------ one-time seed steps of the access module
-- RoleSeeder records applied upgrade steps here so that atoms added to existing roles are added once
-- (insert-only) and later removals by administrators are respected.
CREATE TABLE access_seed_step (
    code       varchar(64) PRIMARY KEY,
    applied_at timestamptz NOT NULL
);

-- ------------------------------------------------------------------ performance (§6.4)
CREATE INDEX ix_f_work_author_person_work ON f_work_author (person_id, work_id);
CREATE INDEX ix_f_record_member_record ON f_record_member (record_id);
-- citations received in a year range (cit.receivedInYear, cit.window3y)
CREATE INDEX ix_f_work_citation_year_src ON f_work_citation_year (source, year) INCLUDE (work_id, citations);
-- work set by publication year with the columns of the work core (index-only candidates)
CREATE INDEX ix_f_work_year_cover ON f_work (year) INCLUDE (work_id, pub_type, journal_article, e2, is_public) WHERE eligible;
