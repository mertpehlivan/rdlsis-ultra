# MAW (Mega Academic Worker) Integration Contract

> Source of truth: `C:\Users\mertp\Desktop\Masa\MegaAcademicWorker` —
> `docs/API-dis-entegrasyon.md`, `backend/app/api/integration.py`,
> `backend/app/services/ext_views.py`, `backend/app/core/errors.py`.
> Extracted 2026-11-05 from rdl-sis audit. **Re-verify against MAW source before implementing;
> MAW source wins over this file.**
>
> ⚠️ Only the real MAW source is a valid reference; no third-party stubs.

## 1. Model & auth
- **Pull only.** RDL Ultra calls MAW; MAW never calls back (no webhook).
- Header: `Authorization: Bearer maw_<32 chars>` or `X-API-Key: maw_…`. Scopes: `update`, `read`. One key per institution.
- Rate limit 120 req/min per key; `X-RateLimit-Limit`, `X-RateLimit-Remaining`; 429 + `Retry-After`.
- Optional IP allowlist (403).
- Errors: FastAPI `{"detail": "..."}`.
  - 401 no/bad/revoked key · 403 scope · 404 not in institution · 409 identifier/external_ref conflict · 422 bad identifier / none / missing display_name · 429 rate.
- Prod: `https://maw.rawdatalibrary.net`.

## 2. Endpoints (prefix `/v1`)
| Method + path | Scope | Purpose |
|---|---|---|
| `POST /ext/updates` | update | Create/reuse harvest. 202 `queued`; 200 `already_running` / `fresh` / `registered` |
| `POST /ext/updates/batch` | update | ≤500 items `{"items":[…]}` → `{"counts":{queued,already_running,fresh,error},"results":[{index,http_status,result|error,external_ref,…}]}` |
| `GET /ext/requests/{id}?lang=tr\|en` | read | Request status |
| `GET /ext/requests?ids=1,2,3` | read | ≤100 statuses |
| `POST /ext/requests/{id}/cancel` | update | 409 if not active |
| `GET /ext/researchers?external_ref=…` (or `orcid`,`scopus_id`,`wos_id`,`scholar_id`) | read | `{researcher, metrics{SRC:{h_index,citations_total,works_count,i10,computed,updated_at}}, last_request}` |
| `GET /ext/researchers/{id}/profile` | read | Metrics + identifiers |
| `GET /ext/researchers/{id}/publications?since=ISO&page=&size≤500&include_inactive=true` | read | Publications |
| `GET /ext/researchers/{id}/results` | read | LEGACY — do not use |
| `GET /ext/health` | read | Agents, queues, sources, scimago, usage alerts |
| `GET /ext/researchers/{id}/identity-candidates` | read | `{items:[{id,type,value,source,confidence,name,affiliation,url}]}` |
| `POST /ext/researchers/{id}/identity-candidates/{iid}` `{"action":"confirm"\|"reject"}` | update | |
| `GET /ext/researchers/{id}/merge-candidates` | read | `{items:[{id,score,rule,a,b}]}`; a/b=`{id,title,year,doi,type,venue,sources["SRC:extid"]}` |
| `POST /ext/merge-candidates/{id}` `{"action":"merge"\|"reject"}` | update | `{ok,status,kept_publication_id}` |
| `DELETE /ext/researchers/{id}` | update | KVKK erase → `{ok,researcher_id,cancelled_jobs,removed_identifiers,removed_raw_payloads}` |
| `GET /ext/reports/sjr-coverage?top=50` | read | |

### POST /ext/updates — request
```json
{"orcid":"0000-0001-6421-6087","scopus_id":"57203751801","wos_id":"AAQ-2658-2020","scholar_id":null,
 "display_name":"…","title":"Doç. Dr.","department":"…","create_if_missing":true,
 "sources":["WOS","SCOPUS","OPENALEX","ORCID","TRDIZIN","SCHOLAR"],
 "min_interval_hours":24,"external_ref":"rdl:<user UUID>","priority":"user|scheduled","register_only":false}
```
### response
```json
{"result":"queued","created":true,"external_ref":"rdl:…",
 "warnings":[{"code":"IDENTIFIER_CONFLICT|NAME_MISMATCH|SOURCE_NOT_ENABLED","message":"…","identifier":{"type":"","value":""},"sources":[]}],
 "researcher":{"id":1,"display_name":"…","title":"","department":"","external_ref":"","last_harvest_at":"",
   "identifiers":[{"type":"orcid","value":"…"}]},
 "request":{"id":7,"status":"queued","requested_at":"","finished_at":null,"sources":[],"summary":{},
   "jobs":[{"source":"WOS","status":"skipped","error":"NO_IDENTITY","message":"…","works":null}]}}
```
Resolution order: `external_ref` → ORCID → other ids. Conflicting ids dropped with warning. `title`/`department` written only if empty. `wos_id` split into `wos_rid`/`wos_spid`.
Guards: active request → `already_running`; last success within `min_interval_hours` → `fresh` (0 = always); `register_only` → `registered`. Priority `user`=10, `scheduled`=0.
**Identifier input rules (verified in `integration.py:170-172`):**
- Accepted inputs are ONLY `orcid`, `scopus_id`, `wos_id`, `scholar_id`. There is no `openalex` or `trdizin_author` input.
- At least one of these four is REQUIRED, even when `external_ref` is known (else 422). One is enough; rdl-sis wrongly required all four.
- Identifiers are add-only. Ultra cannot remove a wrong identifier in MAW. A correction request is open (maw-metrik §8).
- `create_if_missing` defaults to `false` in MAW. Ultra MUST send `true` explicitly when registering.
- `title`/`department` are written only when empty in MAW, so later Ultra changes do not propagate.
- `external_ref`: stored in Ultra as an explicit column `maw_external_ref`. Migrated people keep rdl-sis value `rdl:<rdl-sis User UUID>`; new people get `rdl:<person uuid>`. Never derive it from the current id.

### GET /ext/requests/{id}
```json
{"researcher":{},"request":{"id":0,"status":"","requested_at":"","finished_at":"","sources":[],"priority":"","external_ref":"",
 "summary":{"by_source":{"SRC":{"new":0,"removed":0,"citations_change":0,"h_index":0}},
            "totals":{"new_publications":0,"removed":0,"citations_change":{},"h_index":{}},
            "highlights":[{"tr":"3 yeni yayın","en":"3 new publications"}]},
 "jobs":[{"source":"","status":"","attempt":0,"max_attempts":0,"run_after":"","started_at":"","finished_at":"",
          "progress":{"pct":0,"text":""},
          "error":{"code":"","message":"","detail":"","action":"","action_text":"","retryable":true},
          "works":0,"queue_position":0,"eta_seconds":0,
          "agent":{"present":true,"online":true,"session_ok":true,"cooldown_until":null,"attention":null,"last_seen_at":"",
                   "ext_version":"","name":"","shared":false,"agents_total":0,"agents_online":0,"agents_ready":0,"agents_shared":0}}],
 "results_available_for":["OPENALEX"],"eta_seconds":0}}
```
- Request status: `queued → running → done | partial | failed | cancelled`.
- Job status: `queued, claimed, running, waiting_agent, deferred, done, failed, skipped, cancelled`.
- `attention`: `NO_AGENT | OFFLINE | NO_SESSION | COOLDOWN`.
- Job error codes: `NO_IDENTITY, NO_API_KEY, NO_SESSION, CAPTCHA, NOT_FOUND, UNAUTHORIZED, HTTP_5XX, DEFERRED, RETRY_EXHAUSTED, TIMEOUT, STALLED, TAB_CLOSED, UPLOAD, PARSE, BAD_JSON, PROXY, SCHOLAR_ERROR, HANDOFF, NO_CONNECTOR, CANCELLED, CANCELLED_BY_AGENT, LIMIT_LOOP, WOS_TIMEOUT, SCHOLAR_TIMEOUT, ERROR`.
- `action`: `profile_identifiers | institution_settings | agent_signin | retry | support`.
- `highlights` only tr/en → RDL Ultra must supply az from its own catalog keyed by numbers.

### GET /ext/researchers/{id}/publications
Envelope `{page,size,total,since,items[],schema_version:1}`. `since` = changed `Publication.updated_at` OR `PublicationSource.last_seen_at` OR `Authorship.last_seen_at`.
```json
{"publication_id":12,"title":"","year":0,"pub_date":"","early_access_year":null,
 "type":"article|review|conference_paper|book|book_chapter|editorial|letter|erratum|data_paper|preprint|thesis|patent|other",
 "doi":"","pmid":"","venue":{"name":"","issns":[],"issn_l":"","scopus_source_id":"","openalex_source_id":"","publisher":"","type":""},
 "volume":"","issue":"","pages":"","language":"","abstract":"","keywords":[],"keywords_plus":[],"oa_status":"","oa_url":"",
 "is_retracted":false,"fwci":0,"citation_percentile":0,
 "authors":[{"name":"Bicer, Kamil","position":1,"orcid":"","external_id":"","is_corresponding":false,"affiliation":"","is_owner":false}],
 "owner_position":0,"author_count":0,"is_first":false,"is_last":false,"is_corresponding":false,
 "sources":[{"source":"WOS","external_id":"WOS:000443665000054","citations":0,"citations_alt":0,"match_rule":"","match_confidence":0,
   "first_seen_at":"","last_seen_at":"","doctype":"","citation_indexes":["SCI-EXPANDED"],"collection":"","research_areas":[],
   "wos_categories":[],"funding":[],"countries":[],"usage_180d":0,"url":"",
   "conference":{"title":"","city":"","country":"","start":"","end":""},"book_editors":[],"isbn":""}],
 "active_sources":["WOS","OPENALEX"],"citations_by_year":{"WOS":{"2019":4}},
 "quartiles":{"SJR":{"best_quartile":"","metric_year":0,"pub_year":0,"is_proxy_year":false,"value":0,"categories":[]},
              "JCR":{},"SCOPUS_CITESCORE":{},"TRDIZIN":{}},
 "sdgs":[{"no":0,"name":"","score":0,"source":""}],"updated_at":"","active":true}
```

### GET /ext/researchers/{id}/profile
`{researcher{id,display_name,given_name,family_name,title,department,external_ref,last_harvest_at,identifiers[{type,value,source,verified,confidence}]}, source_profiles{WOS|SCOPUS|SCHOLAR|OPENALEX|TRDIZIN|ORCID:{h_index,citations_total,works_count,i10,computed,citations_by_year{},extra{},snapshot_at}}, overview{publications,quartiles,quartiles_by_year,positions,open_access,fwci,international,sdg,sdg_openalex_profile,peer_reviews,merge_candidates_pending}, peer_reviews[{source,kind,venue_name,issn,count,year}], coauthors[{source,name,external_id,shared_count,affiliation}], last_request, schema_version:1}`
Note: `source_profiles` is an OBJECT keyed by source.

## 3. Identifiers
- MAW researcher id types: `wos_rid, wos_spid, publons, scholar, scopus, orcid, openalex, trdizin_author`.
- Join key: `external_ref = "rdl:" + <RDL user UUID>`. MAW researcher id = integer (store as `maw_researcher_id`).
- Publication identity: DOI (normalized), WoS UT `WOS:…`, Scopus EID `2-s2.0-…`, OpenAlex `W…`, PMID. MAW merges DOI → PMID → title+year±1 → fuzzy ≥92 (human via merge-candidates).
- WoS edition codes: `SCI-EXPANDED→SCI-E`, `A&HCI→AHCI`; tier `SCI-E > SSCI > AHCI > ESCI > CPCI-S > CPCI-SSH > BKCI-S > BKCI-SSH`.

## 4. Type mapping (MAW type → RDL Ultra publication type)
article, review → article (subtype review) · conference_paper → conference_paper · book → book · book_chapter → book_chapter · editorial → editorial_material · letter → letter · erratum → corrigendum · data_paper → dataset · preprint → preprint · thesis → thesis (only if owner sole author) · is_retracted → retraction flag (NOT a separate type in Ultra) · other → other.
Exclude: no title, `active=false`, Scholar-only, ORCID-only without DOI (configurable).
**Not publications:** `patent` is never imported as a publication (it would otherwise fall back to `core:other_publication`): it is recorded as excluded by rule with reason `patent_ip_domain` (`maw_excluded_work`, explained in the MAW reconciliation); patents live in the intellectual-property module (`core:patent`) and are entered there. A MAW type not listed above (added by MAW later) is excluded with reason `unmapped_maw_type` and reported, never guessed into `other` (katalog.md §6 item 8).

## 5. rdl-sis behaviors to keep (and fix)
- Poll every ~45 s from ONE shared poller (ShedLock) using **batch** `GET /ext/requests?ids=` (≤100 per call). Never per-user polling. Live progress fans out via Redis pub/sub + SSE.
- **Rate budget:** MAW limit is 120/min per key and per MAW process; all Ultra replicas share one key. Ultra uses a Redis token bucket at ~100/min with priority lanes: user > poll > incremental > weekly full pull > reconciliation.
- **Fix:** use `since` = watermark = previous request's MAW `requested_at` minus 10 min (MAW filters on its own clock). rdl-sis did full pulls.
- `since` misses deactivations, quartile recomputes, and merges/erasures (no tombstones). So also run a weekly full pull spread across the week. A vanished `maw_publication_id` whose DOI/UT/EID matches a kept publication is a **merge**, not a removal.
- **Harvest cadence ≠ pull cadence.** Harvest (MAW going to sources) is bounded by agent capacity. Institution setting; default weekday batch 50 researchers.
- **Fail closed:** reject any payload with `schema_version != 1` and raise an alert.
- Normalize `language` to ISO 639: WoS sends comma-joined English names, OpenAlex/TR Dizin send codes.
- **Fix:** circuit breaker on `requestUpdate` (rdl-sis bound it to batch method).
- Assessor rules (rdl-sis `SyncAssessor`, rule `assessor-1`): failed source masks its fields; h-index drop >1, citation drop >10%, document drop >20%, >30 new pubs, or first sync → NEEDS_HUMAN; else AUTO_APPLY / PARTIAL. Daily auto-apply cap 200.
- Retry transient (5xx/429/408/conn) backoff poll×2^n, cap 30 min, 6 attempts.
- Scheduled refresh cron default `0 17 1-5 * * *` Europe/Istanbul, batch 50.
- Config names (keep env names for ops familiarity): `MAW_BASE_URL, MAW_API_KEY, MAW_POLL_SECONDS, MAW_PROCESS_MAX_ATTEMPTS, MAW_MIN_INTERVAL_HOURS, MAW_ASSESSOR_MODE(off|shadow|on), MAW_AUTO_APPLY_DAILY_CAP, MAW_NOTIFY_EMAIL, MAW_REFRESH_DAYS, MAW_REFRESH_BATCH, MAW_REFRESH_CRON, MAW_HEALTH_ALERTS, MAW_ATTENTION_MINUTES, MAW_ALERT_EMAILS`.
- KVKK: deleting a researcher in Ultra must call `DELETE /ext/researchers/{id}`.

## 6. Contract tests
Ultra keeps recorded MAW responses as fixtures (from real MAW, not stub) + a contract test suite run in CI; a nightly job can run against MAW staging.
