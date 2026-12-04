package net.rdlultra.ingestion.internal;

import net.rdlultra.audit.AuditEntry;
import net.rdlultra.audit.AuditLog;
import net.rdlultra.ingestion.IngestionEvents;
import net.rdlultra.people.PeopleIntegration;
import net.rdlultra.people.PersonDirectory;
import net.rdlultra.records.RecordForms;
import net.rdlultra.scholarly.PublicationIngest;
import net.rdlultra.shared.domain.DomainException;
import net.rdlultra.shared.domain.Ids;
import net.rdlultra.shared.json.Json;
import net.rdlultra.shared.security.CurrentUser;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.sql.Timestamp;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

/**
 * MAW pipeline (entegrasyon-akislari A3): request → batched poll → profile + incremental publications
 * → assessor → auto-apply or inbox. Every MAW call goes through {@link MawClient}'s budget and breaker.
 */
@Service
class HarvestService {

    private static final Logger log = LoggerFactory.getLogger(HarvestService.class);
    /** Ultra scheme → MAW ExtUpdateIn field (MAW accepts only these four; at least one is required). */
    static final Map<String, String> MAW_IDS = Map.of("orcid", "orcid", "scopus", "scopus_id",
            "wos_researcher_id", "wos_id", "google_scholar", "scholar_id");
    static final Duration WATERMARK_SKEW = Duration.ofMinutes(10);
    static final int PAGE_SIZE = 200;

    private final MawClient maw;
    private final MawProperties props;
    private final PersonDirectory people;
    private final PeopleIntegration peopleIntegration;
    private final PublicationIngest ingest;
    private final RecordForms forms;
    private final JdbcTemplate jdbc;
    private final AuditLog audit;
    private final ApplicationEventPublisher events;
    private final Clock clock;

    HarvestService(MawClient maw, MawProperties props, PersonDirectory people, PeopleIntegration peopleIntegration,
                   PublicationIngest ingest, RecordForms forms, JdbcTemplate jdbc, AuditLog audit,
                   ApplicationEventPublisher events, Clock clock) {
        this.maw = maw;
        this.props = props;
        this.people = people;
        this.peopleIntegration = peopleIntegration;
        this.ingest = ingest;
        this.forms = forms;
        this.jdbc = jdbc;
        this.audit = audit;
        this.events = events;
        this.clock = clock;
    }

    // ---------------------------------------------------------------- request

    Map<String, Object> payloadFor(UUID personId, String priority, boolean registerOnly) {
        PersonDirectory.PersonSummary p = people.find(personId).orElseThrow(() -> new DomainException.NotFound("Person", personId));
        Map<String, Object> body = new LinkedHashMap<>();
        peopleIntegration.identifiers(personId).forEach((scheme, value) -> {
            String field = MAW_IDS.get(scheme);
            if (field != null) {
                body.put(field, value);
            }
        });
        if (body.isEmpty()) {
            throw new DomainException.Invalid("no_supported_identifier",
                    "MAW needs at least one of ORCID, Scopus Author ID, WoS ResearcherID or Google Scholar ID");
        }
        body.put("display_name", p.displayName());
        body.put("external_ref", p.mawExternalRef());
        body.put("create_if_missing", true); // MAW default is false (contract §2)
        body.put("min_interval_hours", props.minIntervalHours());
        body.put("priority", priority);
        body.put("register_only", registerOnly);
        return body;
    }

    @Transactional
    UUID request(UUID personId, String priority) {
        Optional<UUID> live = liveRequest(personId);
        if (live.isPresent()) {
            return live.get();
        }
        Map<String, Object> response = maw.update(payloadFor(personId, priority, false),
                "user".equals(priority) ? MawClient.Lane.USER : MawClient.Lane.BACKGROUND);
        String result = String.valueOf(response.get("result"));
        Map<String, Object> researcher = map(response.get("researcher"));
        Map<String, Object> request = map(response.get("request"));
        Long mawResearcherId = MawPublicationMapper.longValue(researcher.get("id"));
        if (mawResearcherId != null) {
            peopleIntegration.linkMawResearcher(personId, mawResearcherId);
        }
        String status = switch (result) {
            case "queued" -> "QUEUED";
            case "already_running" -> "RUNNING";
            case "fresh" -> "FETCHED"; // no new harvest; pull what changed since the watermark
            default -> throw new DomainException.Invalid("maw_unexpected_result", result);
        };
        UUID id = Ids.newId();
        Instant now = Instant.now(clock);
        jdbc.update("""
                insert into harvest_request (id, person_id, maw_request_id, maw_researcher_id, status, priority,
                  requested_at, maw_finished_at, summary, created_at, created_by, updated_at, next_attempt_at)
                values (?,?,?,?,?,?,?,?,?::jsonb,?,?,?,?)""",
                id, personId, MawPublicationMapper.longValue(request.get("id")), mawResearcherId, status, priority,
                ts(MawPublicationMapper.instant(request.get("requested_at"))),
                ts(MawPublicationMapper.instant(request.get("finished_at"))),
                Json.write(Map.of("result", result, "warnings", response.getOrDefault("warnings", List.of()))),
                ts(now), CurrentUser.id().orElse(null), ts(now), ts(now));
        audit.record(AuditEntry.of("harvest.request", "HarvestRequest", id).withSubject(personId)
                .withChanges(Map.of("result", result)));
        return id;
    }

    Optional<UUID> liveRequest(UUID personId) {
        return jdbc.queryForList("select id from harvest_request where person_id = ? and status in ('QUEUED','RUNNING','FETCHED')",
                UUID.class, personId).stream().findFirst();
    }

    /** register_only for many people (F1 minimal client): links external_ref, no harvest. */
    @Transactional
    Map<String, Object> registerBatch(List<UUID> personIds) {
        List<Map<String, Object>> items = new ArrayList<>();
        List<UUID> order = new ArrayList<>();
        Map<String, Integer> skipped = new LinkedHashMap<>();
        for (UUID pid : personIds) {
            try {
                items.add(payloadFor(pid, "scheduled", true));
                order.add(pid);
            } catch (DomainException e) {
                skipped.merge(e.getCode(), 1, Integer::sum);
            }
        }
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("skipped", skipped);
        for (int from = 0; from < items.size(); from += 500) {
            List<Map<String, Object>> chunk = items.subList(from, Math.min(items.size(), from + 500));
            Map<String, Object> res = maw.updateBatch(chunk);
            for (Object r : (List<?>) res.getOrDefault("results", List.of())) {
                Map<String, Object> rr = map(r);
                Integer index = MawPublicationMapper.integer(rr.get("index"));
                Long rid = MawPublicationMapper.longValue(map(rr.get("researcher")).get("id"));
                if (index != null && rid != null) {
                    peopleIntegration.linkMawResearcher(order.get(from + index), rid);
                }
            }
            out.merge("counts", res.get("counts"), (a, b) -> b);
        }
        audit.record(AuditEntry.of("maw.register_batch", "Maw", "batch").withChanges(Map.of("people", personIds.size())));
        return out;
    }

    // ---------------------------------------------------------------- poll

    /** One batched status call per 100 live requests (never one call per user: hız bütçesi). */
    @Transactional
    void poll() {
        List<Map<String, Object>> live = jdbc.queryForList(
                "select id, maw_request_id from harvest_request where status in ('QUEUED','RUNNING') and maw_request_id is not null");
        for (int from = 0; from < live.size(); from += 100) {
            List<Map<String, Object>> chunk = live.subList(from, Math.min(live.size(), from + 100));
            Map<String, Object> res = maw.requests(chunk.stream().map(r -> ((Number) r.get("maw_request_id")).longValue()).toList());
            for (Object o : (List<?>) res.getOrDefault("items", List.of())) {
                Map<String, Object> req = map(map(o).get("request"));
                Long mawId = MawPublicationMapper.longValue(req.get("id"));
                String mawStatus = String.valueOf(req.get("status"));
                String status = switch (mawStatus) {
                    case "done", "partial" -> "FETCHED";
                    case "failed" -> "FAILED";
                    case "cancelled" -> "CANCELLED";
                    default -> "RUNNING";
                };
                int changedRows = jdbc.update("""
                        update harvest_request set status = ?, progress = ?::jsonb, requested_at = coalesce(?, requested_at),
                          maw_finished_at = ?, updated_at = ? where maw_request_id = ? and status in ('QUEUED','RUNNING')""",
                        status, Json.write(Map.of("status", mawStatus, "jobs", req.getOrDefault("jobs", List.of()),
                                "summary", req.getOrDefault("summary", Map.of()))),
                        ts(MawPublicationMapper.instant(req.get("requested_at"))),
                        ts(MawPublicationMapper.instant(req.get("finished_at"))), ts(Instant.now(clock)), mawId);
                if (changedRows > 0 && "FAILED".equals(status)) {
                    jdbc.queryForList("select id, person_id from harvest_request where maw_request_id = ? and status = 'FAILED'", mawId)
                            .forEach(r -> events.publishEvent(new IngestionEvents.HarvestCompleted((UUID) r.get("person_id"),
                                    (UUID) r.get("id"), false, 0, 0)));
                }
            }
        }
    }

    // ---------------------------------------------------------------- process

    record ProcessResult(int seen, int autoApplied, int pending, int updated, int skipped, List<UUID> changed) {
    }

    /** Pull profile + publications for a FETCHED request and decide per work. Idempotent. */
    @Transactional
    ProcessResult process(UUID requestId) {
        Map<String, Object> req = jdbc.queryForMap("select * from harvest_request where id = ?", requestId);
        UUID personId = (UUID) req.get("person_id");
        Long rid = req.get("maw_researcher_id") == null ? null : ((Number) req.get("maw_researcher_id")).longValue();
        if (rid == null) {
            throw new DomainException.Invalid("maw_researcher_unknown", personId.toString());
        }
        Map<String, Object> state = syncState(personId);
        Instant watermark = state.get("watermark") == null ? null : ((Timestamp) state.get("watermark")).toInstant();
        boolean baseline = Boolean.TRUE.equals(state.get("baseline_seeded"));

        Map<String, Object> profile = maw.profile(rid);
        recordMetrics(personId, profile);

        Assessor assessor = new Assessor(props, jdbc, clock);
        UUID batch = Ids.newId();
        int seen = 0;
        int auto = 0;
        int pending = 0;
        int updated = 0;
        int skipped = 0;
        List<UUID> changed = new ArrayList<>();
        List<MawPublicationMapper.Mapped> fresh = new ArrayList<>();
        if (watermark == null) {
            // full pull: the excluded-by-rule set is rebuilt from scratch (input of the MAW reconciliation, §6.3)
            jdbc.update("delete from maw_excluded_work where person_id = ?", personId);
        }
        for (int page = 1; ; page++) {
            Map<String, Object> body = maw.publications(rid, watermark, page, PAGE_SIZE);
            List<?> items = (List<?>) body.getOrDefault("items", List.of());
            for (Object o : items) {
                seen++;
                MawPublicationMapper.Mapped m = MawPublicationMapper.map(map(o));
                var sp = m.publication();
                if (m.exclusion() != null) {
                    rememberExclusion(personId, sp.mawPublicationId(), m.exclusion(), m.active());
                    skipped++;
                    continue;
                }
                if (rejected(personId, sp)) {
                    skipped++;
                    continue;
                }
                Optional<UUID> existing = ingest.findExisting(sp.mawPublicationId(), sp.doi(), sp.wosUt(), sp.scopusEid(), sp.pmid());
                boolean linked = existing.isPresent() && personLinked(existing.get(), personId);
                if (!m.active()) {
                    if (linked) {
                        ingest.markRemovedAtSource(existing.get(), personId);
                        changed.add(existing.get());
                    }
                    continue;
                }
                if (linked) {
                    // already approved for this person → keep in sync (manual corrections preserved)
                    changed.add(ingest.upsert(personId, recordTypeFor(sp), sp).publicationId());
                    updated++;
                } else {
                    fresh.add(m);
                }
            }
            int total = MawPublicationMapper.integer(body.get("total")) == null ? 0 : MawPublicationMapper.integer(body.get("total"));
            if (items.isEmpty() || (long) page * PAGE_SIZE >= total) {
                break;
            }
        }
        // decisions for works new to this person (assessor-1)
        boolean firstSync = !baseline && !hasAnyLinkedWork(personId);
        boolean tooMany = fresh.size() > props.newWorksReviewThreshold();
        boolean capReached = !assessor.withinDailyCap(personId);
        for (MawPublicationMapper.Mapped m : fresh) {
            List<String> reasons = new ArrayList<>();
            if (firstSync) {
                reasons.add("first_sync");
            }
            if (tooMany) {
                reasons.add("many_new_works");
            }
            if (!m.ownerFlagged()) {
                reasons.add("owner_not_identified");
            }
            if (!"on".equals(props.assessorMode())) {
                reasons.add("assessor_" + props.assessorMode());
            }
            if (capReached) {
                reasons.add("daily_cap");
            }
            if (reasons.isEmpty()) {
                var res = ingest.upsert(personId, recordTypeFor(m.publication()), m.publication());
                saveCandidate(personId, m, "AUTO_APPLIED", res.publicationId(), List.of(), batch);
                changed.add(res.publicationId());
                auto++;
            } else {
                saveCandidate(personId, m, "PENDING", null, reasons, null);
                pending++;
            }
        }
        if (auto > 0) {
            assessor.countAutoApply(personId);
        }
        Instant requestedAt = req.get("requested_at") == null ? Instant.now(clock) : ((Timestamp) req.get("requested_at")).toInstant();
        jdbc.update("""
                update maw_sync_state set watermark = ?, baseline_seeded = true, last_overview = ?::jsonb,
                  last_full_pull_at = case when ? then ? else last_full_pull_at end, updated_at = ? where person_id = ?""",
                ts(requestedAt.minus(WATERMARK_SKEW)), Json.write(profile.getOrDefault("overview", Map.of())),
                watermark == null, ts(Instant.now(clock)), ts(Instant.now(clock)), personId);
        jdbc.update("update harvest_request set status = 'PROCESSED', batch_id = ?, summary = summary || ?::jsonb, updated_at = ? where id = ?",
                auto > 0 ? batch : null, Json.write(Map.of("seen", seen, "autoApplied", auto, "pending", pending,
                        "updated", updated, "skipped", skipped)), ts(Instant.now(clock)), requestId);
        if (!changed.isEmpty()) {
            events.publishEvent(new IngestionEvents.ResearcherWorksSynced(personId, List.copyOf(changed)));
        } else if (pending > 0) {
            events.publishEvent(new IngestionEvents.InboxChanged(personId));
        }
        events.publishEvent(new IngestionEvents.HarvestCompleted(personId, requestId, true, auto, pending));
        return new ProcessResult(seen, auto, pending, updated, skipped, changed);
    }

    /** Failed processing: exponential back-off (45 s × 2^n, max 30 min), FAILED after 6 attempts. */
    @Transactional
    void processFailed(UUID requestId, String error) {
        Integer attempts = jdbc.queryForObject("select process_attempts from harvest_request where id = ?", Integer.class, requestId);
        int n = attempts == null ? 1 : attempts + 1;
        long delay = Math.min(1800, props.pollInterval().toSeconds() * (1L << Math.min(n, 10)));
        jdbc.update("""
                update harvest_request set process_attempts = ?, error = ?, next_attempt_at = ?,
                  status = case when ? >= 6 then 'FAILED' else status end, updated_at = ? where id = ?""",
                n, error == null ? null : error.substring(0, Math.min(error.length(), 1000)),
                ts(Instant.now(clock).plusSeconds(delay)), n, ts(Instant.now(clock)), requestId);
        if (n == 6) {
            UUID personId = jdbc.queryForObject("select person_id from harvest_request where id = ?", UUID.class, requestId);
            events.publishEvent(new IngestionEvents.HarvestCompleted(personId, requestId, false, 0, 0));
        }
    }

    // ---------------------------------------------------------------- helpers

    /** Works MAW counts for the researcher but Ultra excludes by rule (reconciliation bucket "excluded by rule"). */
    private void rememberExclusion(UUID personId, Long mawPublicationId, String reason, boolean active) {
        if (mawPublicationId == null) {
            return;
        }
        if (!active) {
            jdbc.update("delete from maw_excluded_work where person_id = ? and maw_publication_id = ?", personId, mawPublicationId);
            return;
        }
        jdbc.update("""
                insert into maw_excluded_work (person_id, maw_publication_id, reason, last_seen_at) values (?, ?, ?, ?)
                on conflict (person_id, maw_publication_id) do update set reason = excluded.reason, last_seen_at = excluded.last_seen_at""",
                personId, mawPublicationId, reason, ts(Instant.now(clock)));
    }

    private String recordTypeFor(net.rdlultra.scholarly.PublicationIngest.SourcePublication sp) {
        return forms.recordTypeForPublicationType(sp.publicationType())
                .orElseThrow(() -> new DomainException.Invalid("no_publication_record_type",
                        "Install or publish a publication record type first"));
    }

    private Map<String, Object> syncState(UUID personId) {
        jdbc.update("insert into maw_sync_state (person_id, updated_at) values (?, ?) on conflict do nothing",
                personId, ts(Instant.now(clock)));
        return jdbc.queryForMap("select * from maw_sync_state where person_id = ?", personId);
    }

    @SuppressWarnings("unchecked")
    private void recordMetrics(UUID personId, Map<String, Object> profile) {
        Map<String, Object> sources = map(profile.get("source_profiles"));
        Instant now = Instant.now(clock);
        for (Map.Entry<String, Object> e : sources.entrySet()) {
            Map<String, Object> sp = map(e.getValue());
            Map<String, Object> extra = map(sp.get("extra"));
            Integer works = MawPublicationMapper.integer(sp.get("works_count"));
            if ("TRDIZIN".equals(e.getKey()) && Boolean.TRUE.equals(extra.get("needs_review")) && (works == null || works == 0)) {
                continue; // M3: unverified TR Dizin snapshot must not replace the last valid value
            }
            Instant sourceDate = "WOS".equals(e.getKey()) && extra.get("exported_at") != null
                    ? MawPublicationMapper.instant(extra.get("exported_at")) : MawPublicationMapper.instant(sp.get("snapshot_at"));
            boolean computed = Boolean.TRUE.equals(sp.get("computed"));
            for (String metric : List.of("h_index", "citations_total", "works_count", "i10", "citations_without_self")) {
                // WoS reports citations without self-citations at profile level only (istatistik.md §2.6 rule 8)
                Object v = "citations_without_self".equals(metric) ? extra.get(metric) : sp.get(metric);
                if (v != null) {
                    jdbc.update("""
                            insert into metric_observation (id, person_id, source, metric, value, computed, observed_at, source_date)
                            values (?,?,?,?,?,?,?,?)""", Ids.newId(), personId, e.getKey(), metric,
                            MawPublicationMapper.decimal(v), computed, ts(now), ts(sourceDate));
                }
            }
        }
    }

    /**
     * Rejection memory: same MAW id, DOI, UT or EID; or (Ş6) the same title key when either side has no DOI
     * (a rejection without year matches any year).
     */
    boolean rejected(UUID personId, net.rdlultra.scholarly.PublicationIngest.SourcePublication sp) {
        String key = titleKey(sp);
        String keyNoYear = key == null ? null : key.substring(0, key.indexOf('|') + 1);
        Integer n = jdbc.queryForObject("""
                select count(*) from rejected_match where person_id = ? and (maw_publication_id = ?
                  or (doi is not null and doi = ?) or (wos_ut is not null and wos_ut = ?) or (scopus_eid is not null and scopus_eid = ?)
                  or (title_key is not null and (title_key = ? or title_key = ?) and (doi is null or cast(? as varchar) is null)))""",
                Integer.class, personId, sp.mawPublicationId(), sp.doi(), sp.wosUt(), sp.scopusEid(), key, keyNoYear, sp.doi());
        return n != null && n > 0;
    }

    /** Ş6 title key of a source publication (original-language title + year). */
    static String titleKey(net.rdlultra.scholarly.PublicationIngest.SourcePublication sp) {
        Map<String, Object> t = sp.title();
        if (t == null) {
            return null;
        }
        Object lang = t.get("lang");
        Object v = lang == null ? null : t.get(lang.toString());
        if (v == null) {
            v = t.entrySet().stream().filter(e -> !"lang".equals(e.getKey()) && e.getValue() != null)
                    .map(Map.Entry::getValue).findFirst().orElse(null);
        }
        return v == null ? null : net.rdlultra.shared.text.Slugs.titleKey(v.toString(), sp.year());
    }

    private boolean personLinked(UUID publicationId, UUID personId) {
        Integer n = jdbc.queryForObject("select count(*) from publication_contributor where publication_id = ? and person_id = ?",
                Integer.class, publicationId, personId);
        return n != null && n > 0;
    }

    private boolean hasAnyLinkedWork(UUID personId) {
        Integer n = jdbc.queryForObject("""
                select count(*) from publication_contributor c join publication p on p.id = c.publication_id
                where c.person_id = ? and p.deleted_at is null""", Integer.class, personId);
        return n != null && n > 0;
    }

    private void saveCandidate(UUID personId, MawPublicationMapper.Mapped m, String status, UUID matched,
                               List<String> reasons, UUID batch) {
        jdbc.update("""
                insert into ingestion_candidate (id, person_id, maw_publication_id, status, matched_publication, payload,
                  reasons, batch_id, created_at, decided_at)
                values (?,?,?,?,?,?::jsonb,?::jsonb,?,?,?)
                on conflict (person_id, maw_publication_id) where status = 'PENDING'
                do update set payload = excluded.payload, reasons = excluded.reasons""",
                Ids.newId(), personId, m.publication().mawPublicationId(), status, matched,
                Json.write(Map.of("publication", m.publication(), "ownerFlagged", m.ownerFlagged())),
                Json.write(reasons), batch, ts(Instant.now(clock)), "PENDING".equals(status) ? null : ts(Instant.now(clock)));
    }

    @SuppressWarnings("unchecked")
    static Map<String, Object> map(Object o) {
        return o instanceof Map<?, ?> m ? (Map<String, Object>) m : Map.of();
    }

    static Timestamp ts(Instant i) {
        return i == null ? null : Timestamp.from(i);
    }
}
