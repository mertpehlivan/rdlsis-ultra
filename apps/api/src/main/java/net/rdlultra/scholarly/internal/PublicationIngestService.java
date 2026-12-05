package net.rdlultra.scholarly.internal;

import net.rdlultra.audit.AuditEntry;
import net.rdlultra.audit.AuditLog;
import net.rdlultra.people.PersonDirectory;
import net.rdlultra.scholarly.PublicationIngest;
import net.rdlultra.scholarly.ScholarlyEvents;
import net.rdlultra.shared.json.Json;
import net.rdlultra.shared.text.Slugs;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.core.type.TypeReference;

import java.sql.Timestamp;
import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

@Service
class PublicationIngestService implements PublicationIngest {

    private static final TypeReference<HashMap<String, String>> PROV = new TypeReference<>() {
    };
    private static final Set<String> MANUAL = Set.of("MANUAL", "ADMIN");
    /** Yearly series are only meaningful for these sources (maw-metrik-semantigi §2). */
    private static final Set<String> YEARLY_SOURCES = Set.of("WOS", "OPENALEX");

    private final PublicationRepository publications;
    private final PublicationIdentifierRepository identifiers;
    private final PublicationContributorRepository contributors;
    private final PersonDirectory people;
    private final JdbcTemplate jdbc;
    private final AuditLog audit;
    private final ApplicationEventPublisher events;
    private final Clock clock;
    private final PublicationSourceDataService sourceData;

    PublicationIngestService(PublicationRepository publications, PublicationIdentifierRepository identifiers,
                             PublicationContributorRepository contributors, PersonDirectory people, JdbcTemplate jdbc,
                             AuditLog audit, ApplicationEventPublisher events, Clock clock,
                             PublicationSourceDataService sourceData) {
        this.sourceData = sourceData;
        this.publications = publications;
        this.identifiers = identifiers;
        this.contributors = contributors;
        this.people = people;
        this.jdbc = jdbc;
        this.audit = audit;
        this.events = events;
        this.clock = clock;
    }

    @Override
    @Transactional(readOnly = true)
    public Optional<UUID> findExisting(Long mawId, String doi, String wosUt, String scopusEid, String pmid) {
        if (mawId != null) {
            List<UUID> byMaw = jdbc.queryForList("select id from publication where maw_publication_id = ? and deleted_at is null",
                    UUID.class, mawId);
            if (!byMaw.isEmpty()) {
                return Optional.of(byMaw.getFirst());
            }
        }
        for (String[] kv : new String[][]{{"doi", doi}, {"wos", wosUt}, {"scopus", scopusEid}, {"pmid", pmid}}) {
            if (kv[1] != null) {
                Optional<PublicationIdentifier> i = identifiers.find(kv[0], kv[1]);
                if (i.isPresent()) {
                    return Optional.of(i.get().publicationId);
                }
            }
        }
        return Optional.empty();
    }

    @Override
    @Transactional
    public UpsertResult upsert(UUID ownerPersonId, String recordTypeCode, SourcePublication s) {
        Optional<UUID> existing = findExisting(s.mawPublicationId(), s.doi(), s.wosUt(), s.scopusEid(), s.pmid());
        boolean created = existing.isEmpty();
        Publication p = existing.flatMap(publications::findById).orElseGet(() -> new Publication(recordTypeCode));
        Map<String, String> prov = created ? new HashMap<>() : new HashMap<>(Json.read(p.fieldProvenance, PROV));
        List<String> kept = new ArrayList<>();

        set(prov, kept, "title", Json.read(p.title == null ? "null" : p.title, Map.class), s.title(), v -> p.title = Json.write(v));
        set(prov, kept, "publication_type", p.publicationType, s.publicationType(), v -> p.publicationType = v);
        set(prov, kept, "year", p.year == null ? null : p.year.intValue(), s.year(), v -> p.year = v == null ? null : v.shortValue());
        set(prov, kept, "publication_date", p.publicationDate, s.publicationDate(), v -> p.publicationDate = v);
        set(prov, kept, "venue", p.venueName, s.venue(), v -> p.venueName = v);
        set(prov, kept, "volume", p.volume, s.volume(), v -> p.volume = v);
        set(prov, kept, "issue", p.issue, s.issue(), v -> p.issue = v);
        set(prov, kept, "pages", p.pages, s.pages(), v -> p.pages = v);
        set(prov, kept, "language", p.language, s.language(), v -> p.language = v);
        set(prov, kept, "open_access", p.openAccess, s.openAccess(), v -> p.openAccess = v);
        // L6: only http(s) URLs from MAW are stored (a javascript:/data: URL would end up in href attributes)
        set(prov, kept, "url", p.url, httpUrl(s.url()), v -> p.url = v);
        set(prov, kept, "abstract", p.abstractText == null ? null : Json.read(p.abstractText, Map.class), s.abstractText(),
                v -> p.abstractText = v == null ? null : Json.write(v));
        if (s.keywords() != null && !s.keywords().isEmpty()) {
            set(prov, kept, "keywords", List.of(p.keywords), s.keywords(), v -> p.keywords = v.toArray(String[]::new));
        }
        if (s.sdgs() != null) { // the SDG field is editable in the form: a correction wins like any core field
            set(prov, kept, "sdgs", p.sdgs == null ? List.of() : java.util.Arrays.stream(p.sdgs).map(Short::intValue).toList(),
                    s.sdgs(), v -> p.sdgs = v.stream().map(Integer::shortValue).toArray(Short[]::new));
        }
        // retracted = MAW report OR the researcher's manual flag (form field "retracted" in extra)
        p.retracted = s.retracted() || Boolean.TRUE.equals(Json.read(p.extra == null ? "{}" : p.extra, Map.class).get("retracted"));
        p.mawPublicationId = s.mawPublicationId();
        p.fieldProvenance = Json.write(prov);
        if (created) {
            p.schemaVersion = 0; // no form payload yet; extra stays empty until a researcher edits it
            p.source = "MAW";
        }
        if (p.publicationType == null) {
            p.publicationType = "core:other";
        }
        if (p.title == null) {
            p.title = Json.write(Map.of("lang", "und", "und", "—"));
        }
        publications.saveAndFlush(p);
        // source values corrected in the source-data editor are kept (PublicationSourceDataService)
        if (!PublicationSourceDataService.isManual(prov, "fwci")) {
            jdbc.update("update publication set fwci = ? where id = ?", s.fwci(), p.getId());
        }
        if (!PublicationSourceDataService.isManual(prov, "citation_percentile")) {
            jdbc.update("update publication set citation_percentile = ? where id = ?", s.citationPercentile(), p.getId());
        }
        if (!PublicationSourceDataService.isManual(prov, "author_count")) {
            jdbc.update("update publication set author_count = coalesce(?, author_count) where id = ?", s.authorCount(), p.getId());
        }
        if (!PublicationSourceDataService.isManual(prov, "countries")) {
            jdbc.update("update publication set countries = coalesce(?::text[], countries) where id = ?",
                    s.countries() == null ? null : "{" + String.join(",", s.countries()) + "}", p.getId());
        }

        identifier(p, "doi", s.doi());
        for (String[] kv : new String[][]{{"wos", s.wosUt()}, {"scopus", s.scopusEid()}, {"pmid", s.pmid()},
                {"openalex", s.openalexId()}}) {
            if (!PublicationSourceDataService.isManual(prov, "id." + kv[0])) {
                identifier(p, kv[0], kv[1]);
            }
        }
        sourceData.saveSnapshot(p.getId(), PublicationSourceDataService.fromMaw(s));

        boolean ownerLinked = contributors(p, s.authors(), ownerPersonId, isManual(prov.get("contributors")));
        metrics(p.getId(), s, prov);
        refreshSearch(p);
        audit.record(AuditEntry.of(created ? "publication.import" : "publication.sync", "Publication", p.getId())
                .withSubject(ownerPersonId)
                .withChanges(Map.of("source", "MAW", "mawPublicationId", String.valueOf(s.mawPublicationId()),
                        "keptManual", kept)));
        events.publishEvent(new ScholarlyEvents.PublicationChanged(p.getId()));
        return new UpsertResult(p.getId(), created, kept, ownerLinked);
    }

    @Override
    @Transactional
    public void markRemovedAtSource(UUID publicationId, UUID personId) {
        jdbc.update("update publication_source_metric set active = false where publication_id = ?", publicationId);
        audit.record(AuditEntry.of("publication.removed_at_source", "Publication", publicationId).withSubject(personId));
        events.publishEvent(new ScholarlyEvents.PublicationChanged(publicationId));
    }

    @Override
    @Transactional
    public void linkPerson(UUID publicationId, UUID personId, int position) {
        List<PublicationContributor> rows = contributors.findByPublication(publicationId);
        if (rows.stream().anyMatch(c -> personId.equals(c.personId))) {
            return;
        }
        PublicationContributor c = rows.stream().filter(x -> x.position == position).findFirst()
                .orElseThrow(() -> new net.rdlultra.shared.domain.DomainException.Invalid("invalid_position", String.valueOf(position)));
        if (c.personId != null) {
            throw new net.rdlultra.shared.domain.DomainException.Conflict("position_taken", String.valueOf(position));
        }
        c.personId = personId;
        c.confirmed = true;
        audit.record(AuditEntry.of("publication.claim", "Publication", publicationId).withSubject(personId));
        events.publishEvent(new ScholarlyEvents.PublicationChanged(publicationId));
    }

    @Override
    @Transactional
    public void unlinkPerson(UUID publicationId, UUID personId) {
        contributors.findByPublication(publicationId).stream().filter(c -> personId.equals(c.personId)).forEach(c -> {
            c.personId = null;
            c.confirmed = false;
        });
        audit.record(AuditEntry.of("publication.unlink", "Publication", publicationId).withSubject(personId)
                .withReason("auto-apply batch undo"));
        events.publishEvent(new ScholarlyEvents.PublicationChanged(publicationId));
    }

    // ---------------------------------------------------------------- helpers

    private interface Setter<T> {
        void set(T value);
    }

    /** Overwrite unless the field was corrected manually; then keep it and report the drift. */
    private <T> void set(Map<String, String> prov, List<String> kept, String field, Object current, T incoming,
                         Setter<T> setter) {
        if (incoming == null) {
            return;
        }
        if (isManual(prov.get(field))) {
            if (!Objects.equals(Json.write(current), Json.write(incoming))) {
                kept.add(field);
            }
            return;
        }
        setter.set(incoming);
        prov.put(field, "MAW");
    }

    private void identifier(Publication p, String scheme, String value) {
        if (value == null) {
            return;
        }
        Optional<PublicationIdentifier> mine = identifiers.findByPublication(p.getId()).stream()
                .filter(i -> i.scheme.equals(scheme)).findFirst();
        if (mine.isPresent()) {
            return; // never rewrite an identifier already set (manual or earlier sync)
        }
        if (identifiers.find(scheme, value).isEmpty()) {
            identifiers.save(new PublicationIdentifier(p.getId(), scheme, value));
        }
    }

    /**
     * Authors from the source. Existing person links/confirmations are kept by position; the owner
     * (MAW is_owner) is linked to the person. Manually curated contributor lists are not replaced.
     */
    private boolean contributors(Publication p, List<SourceAuthor> authors, UUID owner, boolean manual) {
        List<PublicationContributor> current = contributors.findByPublication(p.getId());
        if (manual || authors == null || authors.isEmpty()) {
            return linkOwner(current, owner, null);
        }
        Map<Integer, PublicationContributor> byPos = new HashMap<>();
        current.forEach(c -> byPos.put(c.position, c));
        List<PublicationContributor> rows = new ArrayList<>();
        int i = 0;
        for (SourceAuthor a : authors) {
            int pos = a.position() == null ? ++i : a.position();
            i = Math.max(i, pos);
            PublicationContributor c = new PublicationContributor(p.getId(), pos, a.name());
            c.orcid = a.orcid();
            c.corresponding = a.corresponding();
            c.affiliationText = a.affiliation();
            PublicationContributor old = byPos.get(pos);
            if (old != null && old.personId != null) {
                c.personId = old.personId;
                c.confirmed = old.confirmed;
                c.institutionMatch = old.institutionMatch;
            }
            if (a.owner()) {
                c.personId = owner;
                c.confirmed = true;
            }
            rows.add(c);
        }
        contributors.deleteByPublication(p.getId());
        contributors.flush();
        contributors.saveAll(rows);
        return rows.stream().anyMatch(c -> owner.equals(c.personId)) || linkOwner(rows, owner, null);
    }

    /** Fallback when MAW did not flag the owner: unique name-variant match, otherwise unresolved. */
    private boolean linkOwner(List<PublicationContributor> rows, UUID owner, String ignored) {
        if (rows.stream().anyMatch(c -> owner.equals(c.personId))) {
            return true;
        }
        List<String> variants = people.find(owner).map(PersonDirectory.PersonSummary::nameVariants).orElse(List.of())
                .stream().map(Slugs::fold).toList();
        String full = people.find(owner).map(ps -> Slugs.fold(ps.displayName())).orElse("");
        List<PublicationContributor> hits = rows.stream().filter(c -> c.personId == null)
                .filter(c -> variants.contains(Slugs.fold(c.name)) || full.equals(Slugs.fold(c.name))).toList();
        if (hits.size() == 1) {
            hits.getFirst().personId = owner;
            hits.getFirst().confirmed = true;
            contributors.saveAll(hits);
            return true;
        }
        return false;
    }

    /**
     * Citation counts, yearly series, quartiles and index rows from MAW. Values corrected by hand (provenance keys
     * {@code citations.X}, {@code quartile.X}, {@code indexes}) are kept; the yearly series always follow MAW.
     */
    private void metrics(UUID pubId, SourcePublication s, Map<String, String> prov) {
        Timestamp now = Timestamp.from(Instant.now(clock));
        Set<String> keptCitations = new java.util.HashSet<>();
        PublicationSourceDataService.CITATION_SOURCES.stream()
                .filter(src -> PublicationSourceDataService.isManual(prov, "citations." + src)).forEach(keptCitations::add);
        Set<String> keptQuartiles = new java.util.HashSet<>();
        PublicationSourceDataService.QUARTILE_SOURCES.stream()
                .filter(src -> PublicationSourceDataService.isManual(prov, "quartile." + src)).forEach(keptQuartiles::add);
        boolean keptIndexes = PublicationSourceDataService.isManual(prov, "indexes");
        jdbc.update("delete from publication_source_metric where publication_id = ? and source <> all (cast(? as varchar[]))",
                pubId, "{" + String.join(",", keptCitations) + "}");
        jdbc.update("delete from publication_citation_year where publication_id = ?", pubId);
        jdbc.update("delete from publication_quartile where publication_id = ? and source <> all (cast(? as varchar[]))",
                pubId, "{" + String.join(",", keptQuartiles) + "}");
        if (!keptIndexes) {
            jdbc.update("delete from publication_index where publication_id = ? and source in ('MAW', 'EDITED')", pubId); // form claims survive
        }
        if (s.metrics() != null) {
            Map<String, SourceMetric> best = new LinkedHashMap<>();
            for (SourceMetric m : s.metrics()) {
                // several records of one source on a global canonical work: take the maximum (§2)
                best.merge(m.source(), m, (a, b) -> nz(b.citations()) > nz(a.citations()) ? b : a);
            }
            for (SourceMetric m : best.values()) {
                if (YEARLY_SOURCES.contains(m.source()) && m.citationsByYear() != null) {
                    m.citationsByYear().forEach((year, n) -> jdbc.update(
                            "insert into publication_citation_year (publication_id, source, year, citations) values (?,?,?,?)",
                            pubId, m.source(), year.shortValue(), n));
                }
                if (keptCitations.contains(m.source())) {
                    continue;
                }
                jdbc.update("""
                        insert into publication_source_metric (publication_id, source, external_id, citations, citations_alt,
                          active, last_seen_at, updated_at) values (?,?,?,?,?,?,?,?)""",
                        pubId, m.source(), m.externalId(), m.citations(), m.citationsAlt(), m.active(),
                        m.lastSeenAt() == null ? null : Timestamp.from(m.lastSeenAt()), now);
            }
        }
        if (s.quartiles() != null) {
            for (SourceQuartile q : s.quartiles()) {
                if (keptQuartiles.contains(q.source())) {
                    continue;
                }
                jdbc.update("""
                        insert into publication_quartile (publication_id, source, best_quartile, metric_year, pub_year,
                          proxy_year, value) values (?,?,?,?,?,?,?)""",
                        pubId, q.source(), q.bestQuartile(), q.metricYear() == null ? null : q.metricYear().shortValue(),
                        q.pubYear() == null ? null : q.pubYear().shortValue(), q.proxyYear(), q.value());
            }
        }
        if (s.indexCodes() != null && !keptIndexes) {
            s.indexCodes().stream().distinct().forEach(code -> jdbc.update(
                    "insert into publication_index (publication_id, index_code, source) values (?,?,'MAW') on conflict do nothing",
                    pubId, code));
        }
    }

    private void refreshSearch(Publication p) {
        StringBuilder b = new StringBuilder();
        Json.read(p.title, Map.class).forEach((k, v) -> {
            if (!"lang".equals(k)) {
                b.append(v).append(' ');
            }
        });
        contributors.findByPublication(p.getId()).forEach(c -> b.append(c.name).append(' '));
        if (p.venueName != null) {
            b.append(p.venueName);
        }
        p.searchText = Slugs.fold(b.toString());
    }

    private static boolean isManual(String origin) {
        return origin != null && MANUAL.contains(origin);
    }

    private static int nz(Integer i) {
        return i == null ? -1 : i;
    }

    /** L6: absolute http(s) URL or null. */
    static String httpUrl(String raw) {
        if (raw == null || raw.isBlank()) {
            return null;
        }
        String v = raw.strip();
        try {
            java.net.URI u = new java.net.URI(v);
            String scheme = u.getScheme();
            return scheme != null && (scheme.equalsIgnoreCase("http") || scheme.equalsIgnoreCase("https"))
                    && u.getHost() != null ? v : null;
        } catch (java.net.URISyntaxException e) {
            return null;
        }
    }
}
