-- Analytics performance step 2 (istatistik.md §6.4, analytics-impl.md §7 "Performance").
--
-- The work core of every publication/citation metric ("fa") used to join f_work_author to f_work, and the metric
-- level then joined f_work (w2), f_work_citation (cc), f_work_quartile and the yearly citation series a second
-- time. The per-work values those statements read are now carried on every authorship row of f_work_author
-- (w_* = the f_work row, c_* = citations per source, win3_* = citations received in [Y, Y+2], ys_* = the source has a
-- yearly series, q_* / qx_* = quartile and proxy flags per quartile source), so a work metric reads a single table.
-- The columns are written by the same projection statement as the authorship row (ProjectionSql.WORK_AUTHOR reads
-- the work, citation, yearly-series and quartile facts projected just before it), hence the nightly reconciliation
-- (EXCEPT ALL over whole rows) verifies them like every other fact column.
--
-- Live facts are rebuilt once at start-up (FactsUpgrade, factsSchemaVersion 3); frozen snapshots (s_*) are
-- back-filled below from their own snapshot rows, with the same formulas.

ALTER TABLE f_work_author
    ADD COLUMN w_year                smallint,
    ADD COLUMN w_pub_type            varchar(128),
    ADD COLUMN w_journal_article     boolean,
    ADD COLUMN w_language            varchar(16),
    ADD COLUMN w_oa_status           varchar(128),
    ADD COLUMN w_oa_open             boolean,
    ADD COLUMN w_eligible            boolean,
    ADD COLUMN w_retracted           boolean,
    ADD COLUMN w_removed_at_source   boolean,
    ADD COLUMN w_has_internal_author boolean,
    ADD COLUMN w_venue_key           varchar(1000),
    ADD COLUMN w_best_index          varchar(64),
    ADD COLUMN w_author_count        int,
    ADD COLUMN w_fwci                numeric(10, 4),
    ADD COLUMN w_citation_percentile numeric(6, 4),
    ADD COLUMN w_sdgs                smallint[],
    ADD COLUMN w_e2                  boolean,
    ADD COLUMN w_address_known       boolean,
    ADD COLUMN w_is_public           boolean,
    ADD COLUMN w_keywords            text[],
    ADD COLUMN w_countries           text[],
    ADD COLUMN c_wos                 int,
    ADD COLUMN c_wos_all             int,
    ADD COLUMN c_scopus              int,
    ADD COLUMN c_openalex            int,
    ADD COLUMN c_trdizin             int,
    ADD COLUMN c_scholar             int,
    ADD COLUMN win3_wos              int,
    ADD COLUMN win3_openalex         int,
    ADD COLUMN ys_wos                boolean,
    ADD COLUMN ys_openalex           boolean,
    ADD COLUMN q_sjr                 varchar(16),
    ADD COLUMN q_jcr                 varchar(16),
    ADD COLUMN q_scopus_citescore    varchar(16),
    ADD COLUMN qx_sjr                smallint,
    ADD COLUMN qx_jcr                smallint,
    ADD COLUMN qx_scopus_citescore   smallint;

-- same columns, same order (the period freeze copies f.* into s_* positionally)
ALTER TABLE s_work_author
    ADD COLUMN w_year                smallint,
    ADD COLUMN w_pub_type            varchar(128),
    ADD COLUMN w_journal_article     boolean,
    ADD COLUMN w_language            varchar(16),
    ADD COLUMN w_oa_status           varchar(128),
    ADD COLUMN w_oa_open             boolean,
    ADD COLUMN w_eligible            boolean,
    ADD COLUMN w_retracted           boolean,
    ADD COLUMN w_removed_at_source   boolean,
    ADD COLUMN w_has_internal_author boolean,
    ADD COLUMN w_venue_key           varchar(1000),
    ADD COLUMN w_best_index          varchar(64),
    ADD COLUMN w_author_count        int,
    ADD COLUMN w_fwci                numeric(10, 4),
    ADD COLUMN w_citation_percentile numeric(6, 4),
    ADD COLUMN w_sdgs                smallint[],
    ADD COLUMN w_e2                  boolean,
    ADD COLUMN w_address_known       boolean,
    ADD COLUMN w_is_public           boolean,
    ADD COLUMN w_keywords            text[],
    ADD COLUMN w_countries           text[],
    ADD COLUMN c_wos                 int,
    ADD COLUMN c_wos_all             int,
    ADD COLUMN c_scopus              int,
    ADD COLUMN c_openalex            int,
    ADD COLUMN c_trdizin             int,
    ADD COLUMN c_scholar             int,
    ADD COLUMN win3_wos              int,
    ADD COLUMN win3_openalex         int,
    ADD COLUMN ys_wos                boolean,
    ADD COLUMN ys_openalex           boolean,
    ADD COLUMN q_sjr                 varchar(16),
    ADD COLUMN q_jcr                 varchar(16),
    ADD COLUMN q_scopus_citescore    varchar(16),
    ADD COLUMN qx_sjr                smallint,
    ADD COLUMN qx_jcr                smallint,
    ADD COLUMN qx_scopus_citescore   smallint;

-- frozen snapshots: back-fill from the snapshot's own work, citation, series and quartile rows
UPDATE s_work_author a SET
    w_year = w.year, w_pub_type = w.pub_type, w_journal_article = w.journal_article, w_language = w.language,
    w_oa_status = w.oa_status, w_oa_open = w.oa_open, w_eligible = w.eligible, w_retracted = w.retracted,
    w_removed_at_source = w.removed_at_source, w_has_internal_author = w.has_internal_author, w_venue_key = w.venue_key,
    w_best_index = w.best_index, w_author_count = w.author_count, w_fwci = w.fwci,
    w_citation_percentile = w.citation_percentile, w_sdgs = w.sdgs, w_e2 = w.e2, w_address_known = w.address_known,
    w_is_public = w.is_public, w_keywords = w.keywords, w_countries = w.countries,
    c_wos = (SELECT x.citations FROM s_work_citation x WHERE x.snapshot_id = a.snapshot_id AND x.work_id = a.work_id AND x.source = 'WOS'),
    c_wos_all = (SELECT x.citations FROM s_work_citation x WHERE x.snapshot_id = a.snapshot_id AND x.work_id = a.work_id AND x.source = 'WOS_ALL'),
    c_scopus = (SELECT x.citations FROM s_work_citation x WHERE x.snapshot_id = a.snapshot_id AND x.work_id = a.work_id AND x.source = 'SCOPUS'),
    c_openalex = (SELECT x.citations FROM s_work_citation x WHERE x.snapshot_id = a.snapshot_id AND x.work_id = a.work_id AND x.source = 'OPENALEX'),
    c_trdizin = (SELECT x.citations FROM s_work_citation x WHERE x.snapshot_id = a.snapshot_id AND x.work_id = a.work_id AND x.source = 'TRDIZIN'),
    c_scholar = (SELECT x.citations FROM s_work_citation x WHERE x.snapshot_id = a.snapshot_id AND x.work_id = a.work_id AND x.source = 'SCHOLAR'),
    win3_wos = (SELECT sum(y.citations) FROM s_work_citation_year y WHERE y.snapshot_id = a.snapshot_id AND y.work_id = a.work_id
                AND y.source = 'WOS' AND y.year BETWEEN w.year AND w.year + 2),
    win3_openalex = (SELECT sum(y.citations) FROM s_work_citation_year y WHERE y.snapshot_id = a.snapshot_id AND y.work_id = a.work_id
                AND y.source = 'OPENALEX' AND y.year BETWEEN w.year AND w.year + 2),
    ys_wos = EXISTS (SELECT 1 FROM s_work_citation_year y WHERE y.snapshot_id = a.snapshot_id AND y.work_id = a.work_id AND y.source = 'WOS'),
    ys_openalex = EXISTS (SELECT 1 FROM s_work_citation_year y WHERE y.snapshot_id = a.snapshot_id AND y.work_id = a.work_id AND y.source = 'OPENALEX'),
    q_sjr = (SELECT q.quartile FROM s_work_quartile q WHERE q.snapshot_id = a.snapshot_id AND q.work_id = a.work_id AND q.source = 'SJR'),
    q_jcr = (SELECT q.quartile FROM s_work_quartile q WHERE q.snapshot_id = a.snapshot_id AND q.work_id = a.work_id AND q.source = 'JCR'),
    q_scopus_citescore = (SELECT q.quartile FROM s_work_quartile q WHERE q.snapshot_id = a.snapshot_id AND q.work_id = a.work_id AND q.source = 'SCOPUS_CITESCORE'),
    qx_sjr = (SELECT (CASE WHEN q.proxy_year THEN 1 ELSE 0 END + CASE WHEN q.future_proxy THEN 2 ELSE 0 END)::smallint
              FROM s_work_quartile q WHERE q.snapshot_id = a.snapshot_id AND q.work_id = a.work_id AND q.source = 'SJR'),
    qx_jcr = (SELECT (CASE WHEN q.proxy_year THEN 1 ELSE 0 END + CASE WHEN q.future_proxy THEN 2 ELSE 0 END)::smallint
              FROM s_work_quartile q WHERE q.snapshot_id = a.snapshot_id AND q.work_id = a.work_id AND q.source = 'JCR'),
    qx_scopus_citescore = (SELECT (CASE WHEN q.proxy_year THEN 1 ELSE 0 END + CASE WHEN q.future_proxy THEN 2 ELSE 0 END)::smallint
              FROM s_work_quartile q WHERE q.snapshot_id = a.snapshot_id AND q.work_id = a.work_id AND q.source = 'SCOPUS_CITESCORE')
FROM s_work w
WHERE w.snapshot_id = a.snapshot_id AND w.work_id = a.work_id;

-- the work core filters on the carried columns (eligible works of a publication-year range)
CREATE INDEX ix_f_work_author_year ON f_work_author (w_year) WHERE w_eligible;
CREATE INDEX ix_s_work_author_work ON s_work_author (snapshot_id, work_id);

-- live facts: FactsUpgrade.FACTS_SCHEMA_VERSION is 3 now, the stored factsSchemaVersion is at most 2, so the live
-- facts are rebuilt once at the next start-up (the new columns are NULL until then).
