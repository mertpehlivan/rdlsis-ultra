# Analytics module — implementation notes (F6)

> Code: `apps/api/src/main/java/net/rdlultra/analytics` · Migrations: `V11__analytics.sql`, `V12__publication_author_count.sql`,
> `V18__analytics_extensions.sql` (exchange rates, new fact columns, MAW reconciliation, report centre, seed steps, indexes)
> Specification: [istatistik.md](istatistik.md), [istatistik-roller-panolar.md](istatistik-roller-panolar.md)

## 1. Shape

```
domain events (scholarly, activities, people, organization, ingestion)
   └─ ProjectionListener (@ApplicationModuleListener: async, after commit, event publication registry)
        └─ Projector  — state-based: re-reads the aggregate from the domain tables, rewrites its fact rows
             └─ fact tables f_*  ──► QueryEngine ──► metric registry (code) ──► API
                                       ▲  enforcement: scope (ltree), data class S0–S3, named level, K21
                                       └─ snapshot tables s_* (frozen periods)
```

Public API of the module (package root): `AnalyticsMaintenance` (`rebuildAll()`, `reconcile(repair)`),
`StatisticsDigest`, `AnalyticsEvents.ReportReady` (consumed by the notification centre). Everything else is in `internal`.

## 2. Tables

| Table | Grain | Notes |
|---|---|---|
| `f_work` | work | year, type, journal-article flag (ref `publication_type.meta.journalArticle`), OA code + `oa_open` (ref meta), retracted (flag or `RETRACTION_OF` relation), removed at source, `eligible`, venue key, best index, `author_count` (source count incl. external authors), FWCI, percentile, SDGs, E2 flag, address known, public |
| `f_work_author` | work × internal confirmed author × membership on the reference date | reference date, `in_period`, unit (today's successor via lineage) + `hist_unit_id` + ltree path, `is_primary`, `fte_share`, `author_share` = 1/n, title and position on the reference date, current unit + path |
| `f_work_citation` | work × source | WOS (Core), WOS_ALL (All DB), SCOPUS, OPENALEX, TRDIZIN, SCHOLAR — active source records only |
| `f_work_citation_year` | work × source × year | WOS and OPENALEX only, no future years |
| `f_work_quartile` | work × source | bucket Q1–Q4 / NONE / UNCLASSIFIED, proxy-year and future-proxy flags |
| `f_work_index` | work × index | tier, WoS Core flag |
| `f_person_period` | person × year | 31 December (today for the current year): primary unit, staff position, academic flag (ref `staff_position.meta.academic`), conferred title, gender, birth year, age |
| `f_record`, `f_record_member` | record; record × confirmed participant | one table for projects, IP, supervision, teaching, awards, activities (`core_kind`); member unit on the record's anchor date |
| `f_data_quality` | person | identifier schemes, unknown-year / unmatched / removed / retracted works, pending inbox, last own edit, current unit |
| `s_*` | snapshot × fact row | copies of every `f_*` table under `snapshot_id` (= `analytics_period.id`) |
| `analytics_metric_meta` | metric | labels, descriptions (tr/en/az), defaults, k (≥ 5), dashboard placement, hidden — never a formula |
| `analytics_setting` | key | citation source, quartile source, k, FWCI coverage minimum, proxy-year rule, stale-profile days |
| `analytics_data_version` | family | `pub`, `cit`, `staff`, `rec`, `dq` — bumped by projections, part of cache keys |
| `analytics_period` | frozen period | status, reasons, who/when; snapshot rows in `s_*` |
| `analytics_target` | unit/institution × metric × year | P20 |
| `analytics_newton_config`, `analytics_newton_score` | config version; score with all inputs | weights must sum to 1 to publish |
| `analytics_reconciliation_run` | nightly run | drift per table, repaired aggregates |
| `exchange_rate` | currency × base currency × year | admin-edited rate (units of base per unit), source label, rate date; soft delete; audited |
| `analytics_maw_reconciliation(_run)` | person (latest) / run | MAW overview total vs Ultra works and the explanation buckets (§6.3) |
| `report_job`, `report_subscription` | run / subscription | generated file (kept 7 days), background flag; scheduled reports (weekly/monthly) |

V18 fact columns (live and snapshot tables): `f_work.keywords` (normalised author keywords), `f_work.countries` (OpenAlex
ISO countries from MAW; NULL = unknown), `f_person_period.degree_level/degree_country` (highest degree obtained by the
reference year), `foreign_languages` (non-native, at least B2 or a test result; language records are undated, so the
current declaration applies to every year), `admin_positions` (appointments active on the reference date),
`f_record.funder_key/funder_name` (ROR, else normalised name, else programme code), `grantor_key/grantor_name/awarding_body`,
`partner_countries/partner_count` (structured partner list of the project form). `FactsUpgrade` rebuilds the facts once
when `factsSchemaVersion` is below 2.

SQL helpers (V11): `analytics_successor(unit)` (MERGE/RENAME/TRANSFER lineage), `analytics_date(text, upper)` (partial
dates), `analytics_ref_date(person, year, date)` and `analytics_units_on(person, date)` (attribution rule of §2.4).

### Attribution rule (§2.4)

Reference date of an author in publication year Y: the exact publication date if it is a full date covered by a
membership, otherwise the last day of Y on which the person had a membership. All memberships active on that day are
rows; the primary one (primary flag → highest FTE → earliest start) carries whole counting; fractional counting splits
1/n by FTE. Units are mapped to today's successor (`unit_lineage`); `hist_unit_id` keeps the historical unit.

## 3. Projector

* `ProjectionSql` holds one INSERT…SELECT per fact table, parameterised by the aggregate id array; the same
  statements fill the live tables and the reconciliation temp tables.
* Events → aggregates: `PublicationChanged/Removed` → work (+ data quality of old and new authors);
  `RecordChanged` → record; `PersonChanged/AffiliationChanged/PersonErased` → person period, data quality and every
  work/record of the person; `UnitChanged` → ltree path refresh; `UnitsMerged` → people of both units;
  `ResearcherWorksSynced` → works + data quality; `InboxChanged` (new) → data quality.
* Idempotent delete+insert per aggregate under a transaction-scoped advisory lock (no interleaving; the later event
  always re-reads the newest committed state).
* `rebuildAll()` recomputes everything. `reconcile(repair)` recomputes into temp tables, diffs with `EXCEPT ALL`
  both ways, stores the run, writes an audit alert on drift and re-projects drifted aggregates. Nightly
  (`app.analytics.reconcile-cron`, ShedLock `analytics-reconcile`); RDL Newton nightly (`app.analytics.newton-cron`).

## 4. Metric registry and engine

* `Metric.Def` declares code, data families, data class, budget flag, value unit, work set, whitelisted dimensions,
  forced dimensions, whitelisted filters, S2 sensitive dimension, coverage, drill support, default labels.
* Formulas: `WorkMetrics`, `CitationMetrics`, `StaffMetrics`, `RecordMetrics`, `QualityMetrics` on top of three SQL
  cores: `WorkQueries` (fa → g: group × work), `RecordMetrics.mg` (m → g: group × record), `StaffMetrics.headcount`.
  Every card and its drill list come from the same CTEs.
* `QuerySpec` parses the request against closed whitelists (unknown filter/option/dimension → 422); values are bound
  parameters; only database-derived ltree paths, UUIDs and enum codes are inlined after pattern validation.
* `QueryEngine.prepare` enforces, from the session only:
  1. `stats.view` somewhere; scope = granted roots (`ltree <@`); a unit filter must lie inside the scope …
  2. … or, for S0 metrics with `stats.compare.outofscope.s0`, an out-of-scope unit is answered at unit level only
     (no drill, no export, no person dimension or filter) — K21;
  3. S1 needs `stats.class.s1` over the whole scope, budget metrics also `stats.class.s1.budget`; S2 needs
     `stats.class.s2` (privileged → MFA) and never allows person filters/dimensions; S3 never goes through the query API;
  4. named level (`stats.level.named` over the whole scope) for person dimensions, person filters and named drills;
     otherwise the drill is reduced to the unit breakdown;
  5. S2 results go through `Privacy.suppress`: table completion, n < k suppression (k = max(setting, metric meta, 5)),
     complementary suppression along every line; no totals.
* Results are cached in memory (LRU) under (metric, canonical filters/options, enforced scope, locale, settings,
  metadata version, data versions of the metric's families or the snapshot id).
* Exports: CSV (BOM, formula-injection guard, header with watermark and definition) and XLSX (dependency-free
  SpreadsheetML: Data, optional Detail, "Definitions & filters"); `stats.export` over the scope, named rows need
  `stats.export.named`; every export is audited.
* Dashboard atoms (roller §7): a metric is answered only if it sits on a dashboard (code placement ∪ admin placement)
  whose `stats.dashboard.pNN.view` the caller holds; named rows additionally need `stats.dashboard.pNN.named` of such a
  dashboard plus `stats.level.named` over the scope. Default role sets come from the §4.2 matrix in `RoleSeeder`;
  existing installations receive the atoms once (`access_seed_step` `dashboard-atoms-v1`, insert-only; custom roles with
  `stats.view` get every view atom and the named atoms where they had the named level). Not enforced below the dashboard
  level: the parenthesised restrictions of §4.2 ("bütçe yok", "tescilli", "sanayi", "uluslararası", "hareketlilik",
  "üyeler") — budget and S1 follow the class atoms; subject restrictions are not filters yet.

## 5. Adding a metric

1. Add a `Defs.m("code")…build()` declaration with tr/en/az label and description in the matching `*Metrics` class.
2. Implement the formula with the existing cores (`WorkQueries.aggregate`, `RecordMetrics.aggregate`,
   `StaffMetrics.headcount`) so scope, sets and filters are applied identically; provide a drill if the value is a
   count or a sum.
3. Declare data class and dimensions honestly — the engine enforces exactly what is declared.
4. Extend `Oracle` (test) with an independent computation and add it to `AnalyticsGoldenTest`; card == drill and
   additivity checks are mandatory for counts.
5. Place it on at least one dashboard in `Dashboards`, otherwise no role can query it (`AnalyticsCompletionTest`
   asserts that every metric is placed). Metadata rows are seeded on startup (never overwritten).

## 6. Endpoints

| Method | Path | Permission |
|---|---|---|
| POST | `/api/v1/analytics/query`, `/drill`, `/export` | engine (scope/class/level) |
| GET | `/api/v1/analytics/metrics?locale=` | catalogue filtered by class rights |
| GET | `/api/v1/analytics/dashboards?locale=` | P01–P20 filtered by permissions |
| GET | `/api/v1/analytics/settings`, `/periods` | `stats.view` |
| GET/POST/PUT/DELETE | `/api/v1/analytics/targets` | read: `stats.view`; write: `stats.targets.manage` on the unit |
| GET | `/api/v1/analytics/newton/distribution?unit=` | `stats.view` in scope; anonymous, k ≥ 10, buckets ≥ 5 |
| GET | `/api/v1/me/stats` | the person (K) |
| GET | `/api/v1/public/stats` | public (P), `Cache-Control: max-age=600, public` |
| GET/PUT | `/api/v1/admin/analytics/metrics/{code}/meta`, `/settings` | `platform.settings.manage` (MFA) |
| POST | `/api/v1/admin/analytics/periods`, `/periods/{code}/unfreeze` | `stats.period.freeze` (MFA) |
| GET/POST | `/api/v1/admin/analytics/newton/configs`, `/{id}/publish`, `/newton/recompute` | `platform.settings.manage` |
| POST | `/api/v1/admin/analytics/rebuild`, `/reconcile?repair=` | `platform.settings.manage` |
| GET | `/api/v1/admin/analytics/metrics?locale=` | `platform.settings.manage`: every metric incl. hidden, with placement |
| GET | `/api/v1/analytics/exchange-rates` | `stats.view` |
| GET/POST/PUT/DELETE | `/api/v1/admin/analytics/exchange-rates[/{id}]` | `platform.settings.manage` (audited, versioned) |
| POST/GET | `/api/v1/admin/analytics/maw-reconcile`, `/maw-reconcile/runs` | `platform.settings.manage` |
| GET | `/api/v1/reports?locale=` | reports the caller may run (`reports.run` + report requirements; the CV for everyone linked to a person) |
| POST | `/api/v1/reports/{code}/run` `{params, format: xlsx/pdf, locale, async}` | 200 with the file (within 25 s) or 202 `{jobId}` |
| GET | `/api/v1/reports/jobs`, `/jobs/{id}/file` | own jobs only, kept 7 days |
| GET/POST/DELETE | `/api/v1/reports/subscriptions[/{id}]` | own subscriptions (weekly/monthly) |

`/api/v1/analytics/periods` is readable with `stats.view` or `stats.period.freeze`; freezing requires a reason (audited).
`institutionReference` of metrics with a forced unit dimension (`pub.byUnit`, `pub.perStaff.byUnit`) is evaluated with the
institution root as the only bucket: one institution-wide value per non-unit group.

## 7. Catalogue completion (2026-11-05)

### New metrics (shared cores; oracle tests in `AnalyticsCompletionTest`, independent oracle `OracleCatalogue`)

| Code | Notes |
|---|---|
| `pub.keywords` | forced `keyword` dimension; author keywords normalised (lower case, single spaces); Keywords Plus is not stored |
| `cit.window3y` | mean citations in [Y, Y+2] over works with a complete window and a yearly series in the source (WoS/OpenAlex); coverage and `incompleteWindow` |
| `cit.citedShare` | cited / works with a known count in the source; self-citations not excluded |
| `cit.perStaff` | citations to the works of the range / academic staff on 31 December of the last year |
| `cit.topResearchers` | named; per-person citations and h from the works in the set, next to the source profile value (latest MAW observation) |
| `cit.selfExcluded` | named; WoS profile `citations_without_self` only where MAW provides it (stored at harvest since V18), otherwise a note |
| `collab.international.share`, `collab.countries` | OpenAlex countries only (`publication.countries`, written at harvest from MAW `countries`); coverage mandatory |
| `staff.educationAbroad` | persons; highest degree (degree-level order) awarded outside the institution's country; UNKNOWN without a country |
| `staff.gender.managers` | S2; people holding an administrative appointment on the reference date; k-suppression and complementary suppression |
| `staff.languages` | persons per foreign language; share of the group's academic staff |
| `staff.table` | S1, named; one row per academic person: works, indexed works, Q1+Q2, citations and h per source, profile values, projects, supervision, activities, identifiers, last own edit; no row cap |
| `prj.byFunder`, `prj.collaboration` | funder identity ROR, else name, else programme; partners from the structured project field (NONE / NATIONAL / INTERNATIONAL / UNKNOWN_COUNTRY) |
| `prj.budget.tryEquivalent`, `scholarship.amount.byCurrency` | S1 budget; per currency, converted with the start/award year's rate; unconverted amounts and missing years are reported |
| `ip.inventors` | distinct internal inventors of rights granted in the range |
| `act.byCountry`, `act.topContributors` | activity country (number of foreign countries in meta); named per-person counts |
| `award.byGrantor` | awarding-body reference code, else normalised grantor name; new record filter `grantor` |
| `teach.table` | S1, named; per person and academic year: autumn/spring/summer hours, annual (mean of autumn and spring), courses, students, dense rank (planning only) |
| `sup.internal`, `sup.topAdvisors` | structured `internal_student` flag; per-person graduated / co-supervised / ongoing (no student names) |
| `sdg.activities` | activities by SDG label |
| `dq.mawReconciliation` | people with an unexplained difference plus bucket sums; named drill |

Not implemented (documented, also in `Dashboards` gap notes): `pub.researchAreas` (no per-work research-area data is
stored), `collab.domesticInstitutions` and `collab.coAuthorNetwork` (MAW provides no structured institution identifiers
per author, maw-metrik-semantigi.md §8 request 13), `ranking.export`, the weighted data-quality score, and the OpenAlex
SDG score threshold (scores are not stored per work).

### Exchange rates and RDL Newton

Base currency = setting `baseCurrency` when set, otherwise TRY (AZN for the AZ region profile). Conversion is per
(currency, year) and never guesses. RDL Newton accepts an optional sixth component `budget`: converted budget of the
projects the person leads (principal investigator) started in the window; weight and threshold come from the
configuration; unconverted currencies are listed in the stored inputs and stay out of the score.

### MAW reconciliation (§6.3)

Nightly (`app.analytics.maw-reconcile-cron`, ShedLock `analytics-maw-reconcile`), without MAW calls. Per person in
`maw_sync_state`: `difference = overview.publications.total − (confirmed active works − manual-only works)`;
`explained = pending inbox + rejected + excluded by rule + overview.merge_candidates_pending`. Works excluded by rule
are recorded at harvest in `maw_excluded_work` (rebuilt on every full pull). An unexplained difference raises the
audited alert `analytics.maw_reconciliation.unexplained` and shows in `dq.mawReconciliation` (P17).

### Report centre (§5)

`ReportCatalog` defines R-ARS-01/02/03, R-BRM-01/02/03, R-ARC-01/02/03 and R-RSM-01/04. Every part is a registry metric
run through `QueryEngine.prepare(..., EXPORT)` with the caller's grants plus `stats.export`; named parts need
`stats.export.named`. A part the caller may not see is listed with the refusal code instead of failing the report.
XLSX: header sheet (scope, period, filters, counting, sources, data date, live/frozen, watermark), one sheet per part
(numeric cells), definitions sheet ("Tanımlar" / "Definitions" / "Təriflər"). PDF: OpenPDF 2.0.3 with embedded
Liberation Sans (Turkish and Azerbaijani glyphs), institution name and primary colour, watermark and page numbers.
A run waits `app.reports.sync-budget` (25 s); a longer run continues in the background and publishes `ReportReady`
(in-app notification `REPORT_READY` with the download link). Subscriptions run daily when due with the subscriber's
non-MFA grants and e-mail a download link (`report.ready`, category statistics); files are never attached.

Official reports R-RSM-01 (ÜİDR, 2023 code book) and R-RSM-04 (KİDR v3.2.1, Annex 4) refuse live data
(`frozen_period_required`), run with `official=true` and the E2 set where the template says so; indicators Ultra cannot
compute are rows with the status "manual entry" or "not available" and the reason. Templates are versioned in code
(`OfficialIndicators`); DB-editable yearly templates and the P16 manual-entry form are pending. R-RSM-02 (YÖK year-end
activity report) and R-RSM-03 (AZ ministry indicators) are pending: no verified official template is available
(mevzuat.md §4 D1/D2; the AZ methodology is to be defined with the pilot institution).

R-ARS-03 academic CV: institution format or YÖK-like headings; works formatted in APA 7 or Chicago author-date by a
documented built-in formatter (`AcademicCv`). A CSL processor (citeproc-java) needs a JavaScript engine and was not added.

### Performance (§6.4)

`mvn test -Pperf` runs `PerfHarnessTest` (tag `perf`, excluded from the default run): it generates 10 000 people,
200 000 works and 20 000 projects, projects them with `rebuildAll()` and measures the p95 of 21 dashboard queries
through the query engine (5-year windows, no result cache, 20 timed runs after 2 warm-ups). Results:

Machine: developer workstation (Windows 11, Docker Desktop/WSL2, PostgreSQL 17 Testcontainer with default settings,
shared with other running workloads) — not production hardware. Run 1 (before tuning):

| Query | p50 ms | p95 ms | max ms |
|---|---|---|---|
| pub.count institution 5y | 621 | 1426 | 1853 |
| pub.count faculty 5y fractional | 632 | 1503 | 1599 |
| pub.byUnit institution | 1280 | 1692 | 1873 |
| pub.trend.byType faculty | 700 | 1440 | 1462 |
| pub.count.indexed institution | 875 | 1280 | 1307 |
| cit.toWorks institution WOS | 839 | 1305 | 1400 |
| cit.hIndex.institution | 1074 | 1531 | 2200 |
| cit.receivedInYear OpenAlex | 1141 | 3090 | 3937 |
| cit.window3y OpenAlex | 1551 | 2169 | 2656 |
| q.distribution institution | 673 | 979 | 1470 |
| q.q1q2.share by unit | 859 | 1164 | 1334 |
| oa.share institution | 995 | 1543 | 1559 |
| collab.international.share | 892 | 1386 | 1754 |
| pub.keywords institution | 1029 | 1653 | 2024 |
| staff.academic.byTitle | 40 | 58 | 61 |
| pub.perStaff institution | 768 | 1173 | 1216 |
| prj.active institution | 77 | 139 | 177 |
| prj.budget.byCurrency | 135 | 241 | 265 |
| pub.byResearcher department | 466 | 771 | 867 |
| cit.topResearchers faculty | 269 | 434 | 493 |
| staff.table faculty | 936 | 1311 | 1551 |

Tuning applied (V18 + code): the work core no longer joins `f_work` a second time (the dimension columns travel with
`fa` through a LATERAL projection), `cit.receivedInYear` only aggregates works that have citations in the citing
years, new indexes `ix_f_work_citation_year_src` (source, year → work, citations), `ix_f_work_year_cover`,
`ix_f_work_author_person_work`, `ix_f_record_member_record`. Run 2 (after tuning):

Data: {persons=10000, works=200000, authorships=400001, records=20000, citations=560000, yearly=610000}; generation 114 s, full projection (rebuildAll) 363 s; 20 timed runs per query (5-year windows, no result cache).

| Query | p50 ms | p95 ms | max ms |
|---|---|---|---|
| pub.count institution 5y | 259 | 387 | 409 |
| pub.count faculty 5y fractional | 282 | 447 | 453 |
| pub.byUnit institution | 544 | 576 | 577 |
| pub.trend.byType faculty | 287 | 359 | 401 |
| pub.count.indexed institution | 395 | 721 | 741 |
| cit.toWorks institution WOS | 557 | 778 | 839 |
| cit.hIndex.institution | 456 | 687 | 704 |
| cit.receivedInYear OpenAlex | 477 | 793 | 1134 |
| cit.window3y OpenAlex | 1256 | 2503 | 2956 |
| q.distribution institution | 603 | 775 | 1221 |
| q.q1q2.share by unit | 730 | 950 | 997 |
| oa.share institution | 652 | 795 | 897 |
| collab.international.share | 599 | 920 | 1145 |
| pub.keywords institution | 783 | 1399 | 1526 |
| staff.academic.byTitle | 41 | 58 | 87 |
| pub.perStaff institution | 496 | 743 | 833 |
| prj.active institution | 61 | 68 | 82 |
| prj.budget.byCurrency | 78 | 114 | 138 |
| pub.byResearcher department | 352 | 585 | 594 |
| cit.topResearchers faculty | 388 | 586 | 655 |
| staff.table faculty | 761 | 1419 | 2515 |

**Result: the §6.4 target (p95 < 300 ms) is NOT met yet** at 10 k people / 200 k works on this machine: record and
staff metrics are well below it (41–114 ms p95), the work metrics improved 2–4× but sit at 360–1 400 ms p95
(`cit.window3y` 2.5 s). Remaining work: (1) carry the columns used by metric-level joins (`w2`, citations, quartiles)
through `fa` as well, avoiding further hash joins over `f_work`; (2) precompute the window-3y sum per work in the
projection (`f_work_citation.window3y`); (3) the incremental summary tables of istatistik.md §3.1 (unit × year × type ×
index) for the card queries of P01–P04; (4) measure again on production-like hardware with tuned `work_mem` and
parallel workers. The full projection of the dataset takes 6–8 minutes (`rebuildAll`; run ANALYZE after bulk loads).


#### Step 2 (2026-12): per-work values carried on the authorship facts (V23)

Design: every metric's work core (`fa`) used to read `f_work_author` and join `f_work`, and the metric level joined
`f_work` (w2), `f_work_citation`, `f_work_quartile` and the yearly citation series a second time. The per-work values
these statements read are now **carried on every authorship row of `f_work_author`** (`w_*` = the `f_work` row,
`c_*` = citations per source, `win3_*` = citations received in [Y, Y+2], `ys_*` = the source has a yearly series,
`q_*`/`qx_*` = quartile and proxy flags per source), so a work metric scans one table:
- written by the same projection statement as the authorship row (`ProjectionSql.WORK_AUTHOR` reads the work, citation,
  yearly and quartile facts projected just before it — projection order changed accordingly), so the incremental
  projector keeps them current per work and the nightly reconciliation (EXCEPT ALL over whole rows) verifies them like
  every other fact column (`CarriedWorkFactsTest` compares the carried columns with the source facts);
- `fa` reads the carried columns through a LATERAL alias `w` (uncarried columns such as the title still join `f_work`);
  the g-level carries values via `any_value`; `cit.window3y`, quartile, h-index and top-researcher statements were
  rewritten on the carried columns; fractional share sums only for fractional counting;
- `QueryEngine` runs a metric in a read-only transaction with `SET LOCAL work_mem` (`app.analytics.query-work-mem`,
  64 MB) and `jit = off`; `rebuildAll` projects in year order (physically clustered facts);
- frozen snapshots (`s_work_author`) get the same columns, back-filled by the migration from their own snapshot rows;
  live facts are rebuilt once at start-up (`FactsUpgrade`, factsSchemaVersion 3).
- Golden / oracle tests unchanged and green (`AnalyticsGoldenTest`, `AnalyticsCompletionTest`, `DashboardMatrixTest`).

Before = pristine code on the same machine and day (run 3 of the previous step), after = step 2 (`mvn test -Pperf`,
10 000 people / 200 000 works; workstation, not production hardware):

| Query | before p50 | before p95 | after p50 | after p95 | p95 factor |
|---|---|---|---|---|---|
| pub.count institution 5y | 336 | 451 | 106 | **132** | 3.4× |
| pub.count faculty 5y fractional | 299 | 444 | 77 | **120** | 3.7× |
| pub.byUnit institution | 809 | 1278 | 174 | **203** | 6.3× |
| pub.trend.byType faculty | 323 | 391 | 81 | **160** | 2.4× |
| pub.count.indexed institution | 388 | 612 | 184 | **258** | 2.4× |
| cit.toWorks institution WOS | 832 | 1204 | 150 | **256** | 4.7× |
| cit.hIndex.institution | 520 | 664 | 149 | **237** | 2.8× |
| cit.receivedInYear OpenAlex | 581 | 744 | 503 | **688** | 1.1× |
| cit.window3y OpenAlex | 1617 | 2370 | 146 | **221** | 10.7× |
| q.distribution institution | 684 | 1194 | 114 | **162** | 7.4× |
| q.q1q2.share by unit | 904 | 1323 | 172 | **308** | 4.3× |
| oa.share institution | 616 | 843 | 107 | **120** | 7.0× |
| collab.international.share | 575 | 751 | 157 | **271** | 2.8× |
| pub.keywords institution | 903 | 1358 | 306 | **318** | 4.3× |
| staff.academic.byTitle | 53 | 82 | 37 | **46** | 1.8× |
| pub.perStaff institution | 675 | 1039 | 163 | **184** | 5.6× |
| prj.active institution | 60 | 110 | 49 | **93** | 1.2× |
| prj.budget.byCurrency | 78 | 103 | 65 | **92** | 1.1× |
| pub.byResearcher department | 499 | 1163 | 61 | **69** | 16.9× |
| cit.topResearchers faculty | 1393 | 1621 | 85 | **138** | 11.7× |
| staff.table faculty | 1247 | 2654 | 757 | **1136** | 2.3× |

Remaining above 300 ms: `cit.receivedInYear` (aggregates the yearly series itself, 560 k rows — next step: a
per-unit-year citation summary), `q.q1q2.share by unit` (308) and `pub.keywords` (318, unnest of keyword arrays), and
`staff.table` (people table, not a work metric; `PeopleTable` was out of scope of this step).
