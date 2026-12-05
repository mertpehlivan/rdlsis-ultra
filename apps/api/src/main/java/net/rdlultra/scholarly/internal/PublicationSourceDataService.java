package net.rdlultra.scholarly.internal;

import net.rdlultra.audit.AuditEntry;
import net.rdlultra.audit.AuditLog;
import net.rdlultra.people.PeopleAuthorization;
import net.rdlultra.scholarly.PublicationIngest;
import net.rdlultra.scholarly.ScholarlyEvents;
import net.rdlultra.shared.domain.DomainException;
import net.rdlultra.shared.json.Json;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.core.type.TypeReference;

import java.math.BigDecimal;
import java.sql.Timestamp;
import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.UUID;
import java.util.regex.Pattern;

/**
 * Source data of a publication that MAW delivers but the record form does not cover: database identifiers, citation
 * counts per database, journal quartiles, index membership, FWCI / citation percentile, total author count and
 * countries. The researcher (or a manager acting for them) may correct each value or enter it when MAW has none.
 *
 * <p>Effective values live in the usual tables, so statistics and the public site use corrections directly. A
 * corrected value is marked in {@code field_provenance} (MANUAL, or ADMIN when entered on behalf) under a key such as
 * {@code citations.WOS}; a MAW re-sync keeps marked values. The last MAW values are kept in
 * {@code publication_maw_snapshot}, so a correction can be reverted to the source value.
 */
@Service
@Transactional(readOnly = true)
class PublicationSourceDataService {

    static final List<String> ID_SCHEMES = List.of("wos", "scopus", "pmid", "openalex");
    static final List<String> CITATION_SOURCES = List.of("WOS", "SCOPUS", "TRDIZIN", "OPENALEX", "SCHOLAR");
    static final List<String> QUARTILE_SOURCES = List.of("JCR", "SJR", "SCOPUS_CITESCORE", "TRDIZIN");
    static final List<String> SCALARS = List.of("indexes", "fwci", "citation_percentile", "author_count", "countries",
            "incentive_citations");
    /**
     * Citing-work categories of the academic incentive regulation (ATIF rows of its activity table): articles in
     * SCI/SCI-Expanded/SSCI/AHCI journals, in field-index journals, in other international peer-reviewed journals, in
     * ULAKBİM-indexed national peer-reviewed journals, and original scholarly books of recognised international or
     * national publishers.
     */
    static final List<String> INCENTIVE_CATEGORIES = List.of("WOS_JOURNAL", "FIELD_INDEX_JOURNAL", "OTHER_INTL_JOURNAL",
            "ULAKBIM_JOURNAL", "INTL_BOOK", "NATIONAL_BOOK");

    private static final TypeReference<HashMap<String, String>> PROV = new TypeReference<>() {
    };
    private static final Set<String> MANUAL = Set.of("MANUAL", "ADMIN");
    private static final Pattern WOS = Pattern.compile("(?:WOS:)?([A-Z0-9]{15})");
    private static final Pattern SCOPUS = Pattern.compile("2-S2\\.0-\\d{6,20}");
    private static final Pattern PMID = Pattern.compile("\\d{1,9}");
    private static final Pattern OPENALEX = Pattern.compile("(?:HTTPS?://OPENALEX\\.ORG/)?(W\\d{1,12})");
    private static final Pattern QUARTILE = Pattern.compile("Q[1-4]");
    private static final Pattern COUNTRY = Pattern.compile("[A-Z]{2}");
    private static final int MAX_CITATIONS = 10_000_000;

    record Citation(Integer citations, Integer citationsAlt) {
    }

    record Quartile(String quartile, Integer metricYear, BigDecimal value) {
    }

    /**
     * One complete set of source values; maps are keyed by identifier scheme / database code. {@code
     * incentiveCitations}: citing year → incentive category → citations (entered by hand; MAW has no such breakdown).
     */
    record SourceData(Map<String, String> identifiers, Map<String, Citation> citations, Map<String, Quartile> quartiles,
                      List<String> indexes, BigDecimal fwci, BigDecimal citationPercentile, Integer authorCount,
                      List<String> countries, Map<Integer, Map<String, Integer>> incentiveCitations) {
    }

    /**
     * Editor state: effective values, the last MAW values ({@code source}, null before the first sync), the origin of
     * each corrected value, and the index claims made in the record form (shown, edited there).
     */
    record View(long version, boolean fromMaw, Instant syncedAt, SourceData current, SourceData source,
                Map<String, String> provenance, List<String> formIndexes) {
    }

    private final PublicationService publications;
    private final PublicationRepository repository;
    private final PublicationIdentifierRepository identifiers;
    private final PeopleAuthorization peopleAuth;
    private final JdbcTemplate jdbc;
    private final AuditLog audit;
    private final ApplicationEventPublisher events;
    private final Clock clock;

    PublicationSourceDataService(PublicationService publications, PublicationRepository repository,
                                 PublicationIdentifierRepository identifiers, PeopleAuthorization peopleAuth,
                                 JdbcTemplate jdbc, AuditLog audit, ApplicationEventPublisher events, Clock clock) {
        this.publications = publications;
        this.repository = repository;
        this.identifiers = identifiers;
        this.peopleAuth = peopleAuth;
        this.jdbc = jdbc;
        this.audit = audit;
        this.events = events;
        this.clock = clock;
    }

    // ---------------------------------------------------------------- queries

    View view(UUID personId, UUID id) {
        Publication p = publications.loadFor(personId, id);
        return view(p);
    }

    private View view(Publication p) {
        Map<String, String> prov = new TreeMap<>();
        Json.read(p.fieldProvenance, PROV).forEach((k, v) -> {
            if (isSourceKey(k)) {
                prov.put(k, v);
            }
        });
        List<Instant> synced = jdbc.query("select synced_at from publication_maw_snapshot where publication_id = ?",
                (rs, i) -> rs.getTimestamp(1).toInstant(), p.getId());
        List<String> formIndexes = jdbc.queryForList("""
                select index_code from publication_index where publication_id = ? and source = 'MANUAL'
                order by index_code""", String.class, p.getId());
        return new View(p.getVersion(), p.mawPublicationId != null, synced.isEmpty() ? null : synced.getFirst(),
                current(p.getId()), snapshot(p.getId()), prov, formIndexes);
    }

    // ---------------------------------------------------------------- commands

    /**
     * Applies the values of {@code data} that differ from the effective ones (marking them corrected) and restores
     * the keys in {@code revert} to the last MAW value (or clears them when MAW has none).
     */
    @Transactional
    View update(UUID personId, UUID id, long version, SourceData data, Collection<String> revert) {
        publications.requireActFor(personId);
        Publication p = publications.load(id);
        publications.requireContributor(p, personId);
        if (p.getVersion() != version) {
            throw new DomainException.Conflict("stale_version", "The record was changed by someone else");
        }
        Set<String> reverting = new TreeSet<>(revert == null ? List.of() : revert);
        reverting.stream().filter(k -> !isSourceKey(k)).findFirst().ifPresent(k -> {
            throw new DomainException.Invalid("unknown_field", k);
        });
        SourceData want = normalized(data);
        SourceData current = current(p.getId());
        SourceData source = snapshot(p.getId());
        Map<String, String> prov = new HashMap<>(Json.read(p.fieldProvenance, PROV));
        String origin = peopleAuth.isOnBehalf(personId) ? "ADMIN" : "MANUAL";
        Map<String, Object> changes = new LinkedHashMap<>();
        for (String key : keys()) {
            Object before = valueOf(current, key);
            if (reverting.contains(key)) {
                Object restored = source == null ? null : valueOf(source, key);
                apply(p, key, restored, true);
                if (restored != null) {
                    prov.put(key, "MAW");
                } else {
                    prov.remove(key);
                }
                changes.put(key, Map.of("before", String.valueOf(before), "after", "source:" + restored));
            } else if (want != null) {
                Object after = valueOf(want, key);
                if (!same(before, after)) {
                    apply(p, key, after, false);
                    if (blank(after) && (source == null || blank(valueOf(source, key)))) {
                        prov.remove(key); // cleared, and the source has nothing either: nothing hand-entered remains
                    } else {
                        prov.put(key, origin);
                    }
                    changes.put(key, Map.of("before", String.valueOf(before), "after", String.valueOf(after)));
                }
            }
        }
        if (changes.isEmpty()) {
            return view(p);
        }
        p.fieldProvenance = Json.write(prov);
        repository.saveAndFlush(p);
        audit.record(AuditEntry.of("publication.source_data", "Publication", p.getId()).withSubject(personId)
                .withChanges(changes).withReason(peopleAuth.isOnBehalf(personId) ? "on behalf of person" : null));
        events.publishEvent(new ScholarlyEvents.PublicationChanged(p.getId()));
        return view(p);
    }

    // ---------------------------------------------------------------- sync support

    /** MAW values in the editor's shape (several records of one database: the highest count, as in the sync). */
    static SourceData fromMaw(PublicationIngest.SourcePublication s) {
        Map<String, String> ids = new TreeMap<>();
        putIfPresent(ids, "wos", s.wosUt());
        putIfPresent(ids, "scopus", s.scopusEid());
        putIfPresent(ids, "pmid", s.pmid());
        putIfPresent(ids, "openalex", s.openalexId());
        Map<String, Citation> citations = new TreeMap<>();
        if (s.metrics() != null) {
            for (PublicationIngest.SourceMetric m : s.metrics()) {
                if (!CITATION_SOURCES.contains(m.source()) || (m.citations() == null && m.citationsAlt() == null)) {
                    continue;
                }
                Citation c = new Citation(m.citations(), "WOS".equals(m.source()) ? m.citationsAlt() : null);
                citations.merge(m.source(), c, (a, b) -> nz(b.citations()) > nz(a.citations()) ? b : a);
            }
        }
        Map<String, Quartile> quartiles = new TreeMap<>();
        if (s.quartiles() != null) {
            for (PublicationIngest.SourceQuartile q : s.quartiles()) {
                if (QUARTILE_SOURCES.contains(q.source()) && (q.bestQuartile() != null || q.value() != null)) {
                    quartiles.put(q.source(), new Quartile(q.bestQuartile(), q.metricYear(), strip(q.value())));
                }
            }
        }
        List<String> indexes = s.indexCodes() == null ? List.of() : new TreeSet<>(s.indexCodes()).stream().toList();
        List<String> countries = s.countries() == null ? null
                : new TreeSet<>(s.countries().stream().map(c -> c.strip().toUpperCase(Locale.ROOT)).toList()).stream().toList();
        return new SourceData(ids, citations, quartiles, indexes, strip(s.fwci()), strip(s.citationPercentile()),
                s.authorCount(), countries == null || countries.isEmpty() ? null : countries, Map.of());
    }

    /** Remembers the MAW values of the latest sync (for "revert to source"). Runs inside the sync transaction. */
    void saveSnapshot(UUID publicationId, SourceData maw) {
        jdbc.update("""
                insert into publication_maw_snapshot (publication_id, payload, synced_at) values (?, ?::jsonb, ?)
                on conflict (publication_id) do update set payload = excluded.payload, synced_at = excluded.synced_at""",
                publicationId, Json.write(maw), Timestamp.from(Instant.now(clock)));
    }

    /** Is the value under {@code key} corrected by hand (a MAW sync must keep it)? */
    static boolean isManual(Map<String, String> prov, String key) {
        String origin = prov.get(key);
        return origin != null && MANUAL.contains(origin);
    }

    // ---------------------------------------------------------------- reading

    SourceData current(UUID pubId) {
        Map<String, String> ids = new TreeMap<>();
        identifiers.findByPublication(pubId).stream().filter(i -> ID_SCHEMES.contains(i.scheme))
                .forEach(i -> ids.put(i.scheme, i.value));
        Map<String, Citation> citations = new TreeMap<>();
        jdbc.query("select source, citations, citations_alt from publication_source_metric where publication_id = ?", rs -> {
            String src = rs.getString(1);
            Integer c = (Integer) rs.getObject(2);
            Integer alt = (Integer) rs.getObject(3);
            if (CITATION_SOURCES.contains(src) && (c != null || alt != null)) {
                citations.put(src, new Citation(c, "WOS".equals(src) ? alt : null));
            }
        }, pubId);
        Map<String, Quartile> quartiles = new TreeMap<>();
        jdbc.query("select source, best_quartile, metric_year, value from publication_quartile where publication_id = ?", rs -> {
            String src = rs.getString(1);
            Object year = rs.getObject(3);
            if (QUARTILE_SOURCES.contains(src)) {
                quartiles.put(src, new Quartile(rs.getString(2), year == null ? null : ((Number) year).intValue(),
                        strip(rs.getBigDecimal(4))));
            }
        }, pubId);
        List<String> indexes = jdbc.queryForList("""
                select distinct index_code from publication_index where publication_id = ? and source in ('MAW', 'EDITED')
                order by index_code""", String.class, pubId);
        Object[] scalars = jdbc.queryForObject(
                "select fwci, citation_percentile, author_count, countries from publication where id = ?",
                (rs, i) -> new Object[]{rs.getBigDecimal(1), rs.getBigDecimal(2), rs.getObject(3),
                        rs.getArray(4) == null ? null : (String[]) rs.getArray(4).getArray()}, pubId);
        List<String> countries = scalars[3] == null ? null
                : new TreeSet<>(List.of((String[]) scalars[3])).stream().toList();
        Map<Integer, Map<String, Integer>> incentive = new TreeMap<>();
        jdbc.query("select year, category, citations from publication_incentive_citation where publication_id = ?",
                rs -> {
                    incentive.computeIfAbsent(rs.getInt(1), y -> new TreeMap<>()).put(rs.getString(2), rs.getInt(3));
                }, pubId);
        return new SourceData(ids, citations, quartiles, indexes, strip((BigDecimal) scalars[0]),
                strip((BigDecimal) scalars[1]), scalars[2] == null ? null : ((Number) scalars[2]).intValue(),
                countries == null || countries.isEmpty() ? null : countries, incentive);
    }

    SourceData snapshot(UUID pubId) {
        List<String> rows = jdbc.queryForList("select payload::text from publication_maw_snapshot where publication_id = ?",
                String.class, pubId);
        return rows.isEmpty() ? null : Json.read(rows.getFirst(), SourceData.class);
    }

    // ---------------------------------------------------------------- writing

    private void apply(Publication p, String key, Object value, boolean fromSource) {
        UUID id = p.getId();
        if (key.startsWith("id.")) {
            String scheme = key.substring(3);
            identifiers.retire(id, scheme);
            String v = (String) value;
            if (v != null) {
                identifiers.find(scheme, v).filter(i -> !i.publicationId.equals(id)).ifPresent(i -> {
                    if (fromSource) {
                        return; // the source value now belongs to another work: leave the identifier empty
                    }
                    Publication other = repository.findById(i.publicationId).orElse(null);
                    boolean readable = other != null && publications.canRead(other);
                    throw new PublicationService.DuplicatePublication(readable ? i.publicationId : null,
                            readable ? other.publicId : null, scheme, v);
                });
                if (identifiers.find(scheme, v).isEmpty()) {
                    identifiers.saveAndFlush(new PublicationIdentifier(id, scheme, v));
                }
            }
        } else if (key.startsWith("citations.")) {
            String src = key.substring(10);
            Citation c = (Citation) value;
            if (c == null) {
                jdbc.update("delete from publication_source_metric where publication_id = ? and source = ?", id, src);
            } else {
                jdbc.update("""
                        insert into publication_source_metric (publication_id, source, citations, citations_alt, active, updated_at)
                        values (?, ?, ?, ?, true, ?)
                        on conflict (publication_id, source) do update set citations = excluded.citations,
                          citations_alt = excluded.citations_alt, updated_at = excluded.updated_at""",
                        id, src, c.citations(), c.citationsAlt(), Timestamp.from(Instant.now(clock)));
            }
        } else if (key.startsWith("quartile.")) {
            String src = key.substring(9);
            Quartile q = (Quartile) value;
            if (q == null) {
                jdbc.update("delete from publication_quartile where publication_id = ? and source = ?", id, src);
            } else {
                jdbc.update("""
                        insert into publication_quartile (publication_id, source, best_quartile, metric_year, pub_year,
                          proxy_year, value) values (?, ?, ?, ?, ?, false, ?)
                        on conflict (publication_id, source) do update set best_quartile = excluded.best_quartile,
                          metric_year = excluded.metric_year, pub_year = excluded.pub_year, proxy_year = false,
                          value = excluded.value""",
                        id, src, q.quartile(), q.metricYear() == null ? null : q.metricYear().shortValue(),
                        p.year, q.value());
            }
        } else {
            switch (key) {
                case "indexes" -> {
                    jdbc.update("delete from publication_index where publication_id = ? and source in ('MAW', 'EDITED')", id);
                    @SuppressWarnings("unchecked")
                    List<String> codes = value == null ? List.of() : (List<String>) value;
                    String rowSource = fromSource ? "MAW" : "EDITED";
                    codes.forEach(code -> jdbc.update(
                            "insert into publication_index (publication_id, index_code, source) values (?, ?, ?) on conflict do nothing",
                            id, code, rowSource));
                }
                case "fwci" -> jdbc.update("update publication set fwci = ? where id = ?", value, id);
                case "citation_percentile" -> jdbc.update("update publication set citation_percentile = ? where id = ?", value, id);
                case "author_count" -> jdbc.update("update publication set author_count = ? where id = ?", value, id);
                case "countries" -> {
                    @SuppressWarnings("unchecked")
                    List<String> list = (List<String>) value;
                    jdbc.update("update publication set countries = ?::text[] where id = ?",
                            list == null ? null : "{" + String.join(",", list) + "}", id);
                }
                case "incentive_citations" -> {
                    jdbc.update("delete from publication_incentive_citation where publication_id = ?", id);
                    @SuppressWarnings("unchecked")
                    Map<Integer, Map<String, Integer>> byYear = value == null ? Map.of() : (Map<Integer, Map<String, Integer>>) value;
                    byYear.forEach((year, counts) -> counts.forEach((category, n) -> jdbc.update("""
                            insert into publication_incentive_citation (publication_id, year, category, citations)
                            values (?, ?, ?, ?)""", id, year.shortValue(), category, n)));
                }
                default -> throw new IllegalArgumentException(key);
            }
        }
    }

    // ---------------------------------------------------------------- validation

    /** Validated, canonical copy of the client's values (null maps → empty, blank strings → absent). */
    private SourceData normalized(SourceData in) {
        if (in == null) {
            return null;
        }
        Map<String, String> ids = new TreeMap<>();
        if (in.identifiers() != null) {
            in.identifiers().forEach((scheme, raw) -> {
                if (!ID_SCHEMES.contains(scheme)) {
                    throw new DomainException.Invalid("unknown_identifier_scheme", scheme);
                }
                String v = identifier(scheme, raw);
                if (v != null) {
                    ids.put(scheme, v);
                }
            });
        }
        Map<String, Citation> citations = new TreeMap<>();
        if (in.citations() != null) {
            in.citations().forEach((src, c) -> {
                if (!CITATION_SOURCES.contains(src)) {
                    throw new DomainException.Invalid("unknown_citation_source", src);
                }
                if (c == null) {
                    return;
                }
                Integer n = count(c.citations());
                Integer alt = "WOS".equals(src) ? count(c.citationsAlt()) : null;
                if (n != null || alt != null) {
                    citations.put(src, new Citation(n, alt));
                }
            });
        }
        Map<String, Quartile> quartiles = new TreeMap<>();
        if (in.quartiles() != null) {
            in.quartiles().forEach((src, q) -> {
                if (!QUARTILE_SOURCES.contains(src)) {
                    throw new DomainException.Invalid("unknown_quartile_source", src);
                }
                if (q == null) {
                    return;
                }
                String best = q.quartile() == null || q.quartile().isBlank() ? null : q.quartile().strip().toUpperCase(Locale.ROOT);
                if (best != null && !QUARTILE.matcher(best).matches()) {
                    throw new DomainException.Invalid("invalid_quartile", best);
                }
                if (q.metricYear() != null && (q.metricYear() < 1900 || q.metricYear() > 2100)) {
                    throw new DomainException.Invalid("invalid_metric_year", String.valueOf(q.metricYear()));
                }
                BigDecimal value = range(q.value(), new BigDecimal("99999999"), "invalid_journal_metric");
                if (best != null || value != null) {
                    quartiles.put(src, new Quartile(best, q.metricYear(), value));
                }
            });
        }
        List<String> indexes = new TreeSet<>(in.indexes() == null ? List.<String>of()
                : in.indexes().stream().filter(Objects::nonNull).map(String::strip).filter(s -> !s.isEmpty()).toList())
                .stream().toList();
        if (!indexes.isEmpty()) {
            List<String> known = jdbc.queryForList("""
                    select code from ref_item where list_code = 'index' and deleted_at is null and code = any (cast(? as varchar[]))""",
                    String.class, "{" + String.join(",", indexes.stream().map(PublicationSourceDataService::quote).toList()) + "}");
            indexes.stream().filter(c -> !known.contains(c)).findFirst().ifPresent(c -> {
                throw new DomainException.Invalid("unknown_index", c);
            });
        }
        BigDecimal fwci = range(in.fwci(), new BigDecimal("999999"), "invalid_fwci");
        BigDecimal percentile = range(in.citationPercentile(), BigDecimal.ONE, "invalid_citation_percentile");
        Integer authors = in.authorCount();
        if (authors != null && (authors < 1 || authors > 100_000)) {
            throw new DomainException.Invalid("invalid_author_count", String.valueOf(authors));
        }
        List<String> countries = null;
        if (in.countries() != null) {
            TreeSet<String> set = new TreeSet<>();
            for (String c : in.countries()) {
                if (c == null || c.isBlank()) {
                    continue;
                }
                String up = c.strip().toUpperCase(Locale.ROOT);
                if (!COUNTRY.matcher(up).matches()) {
                    throw new DomainException.Invalid("invalid_country", up);
                }
                set.add(up);
            }
            countries = set.isEmpty() ? null : List.copyOf(set);
        }
        return new SourceData(ids, citations, quartiles, indexes, fwci, percentile, authors, countries,
                incentive(in.incentiveCitations()));
    }

    /** Incentive citation counts: known categories, citing years up to next year, empty and zero counts dropped. */
    private Map<Integer, Map<String, Integer>> incentive(Map<Integer, Map<String, Integer>> in) {
        Map<Integer, Map<String, Integer>> out = new TreeMap<>();
        if (in == null) {
            return out;
        }
        int maxYear = java.time.LocalDate.now(clock).getYear() + 1;
        in.forEach((year, counts) -> {
            if (year == null || year < 1900 || year > maxYear) {
                throw new DomainException.Invalid("invalid_citation_year", String.valueOf(year));
            }
            if (counts == null) {
                return;
            }
            Map<String, Integer> kept = new TreeMap<>();
            counts.forEach((category, n) -> {
                if (!INCENTIVE_CATEGORIES.contains(category)) {
                    throw new DomainException.Invalid("unknown_citation_category", String.valueOf(category));
                }
                Integer c = count(n);
                if (c != null && c > 0) {
                    kept.put(category, c);
                }
            });
            if (!kept.isEmpty()) {
                out.put(year, kept);
            }
        });
        return out;
    }

    private static String identifier(String scheme, String raw) {
        if (raw == null || raw.isBlank()) {
            return null;
        }
        String v = raw.strip().toUpperCase(Locale.ROOT);
        return switch (scheme) {
            case "wos" -> {
                var m = WOS.matcher(v);
                if (!m.matches()) {
                    throw new DomainException.Invalid("invalid_wos_ut", raw);
                }
                yield "WOS:" + m.group(1);
            }
            case "scopus" -> {
                if (!SCOPUS.matcher(v).matches()) {
                    throw new DomainException.Invalid("invalid_scopus_eid", raw);
                }
                yield v.toLowerCase(Locale.ROOT);
            }
            case "pmid" -> {
                if (!PMID.matcher(v).matches()) {
                    throw new DomainException.Invalid("invalid_pmid", raw);
                }
                yield v.replaceFirst("^0+(?=\\d)", "");
            }
            case "openalex" -> {
                var m = OPENALEX.matcher(v);
                if (!m.matches()) {
                    throw new DomainException.Invalid("invalid_openalex_id", raw);
                }
                yield m.group(1);
            }
            default -> throw new DomainException.Invalid("unknown_identifier_scheme", scheme);
        };
    }

    private static Integer count(Integer n) {
        if (n != null && (n < 0 || n > MAX_CITATIONS)) {
            throw new DomainException.Invalid("invalid_citations", String.valueOf(n));
        }
        return n;
    }

    private static BigDecimal range(BigDecimal v, BigDecimal max, String code) {
        if (v == null) {
            return null;
        }
        if (v.signum() < 0 || v.compareTo(max) > 0) {
            throw new DomainException.Invalid(code, v.toPlainString());
        }
        return strip(v.setScale(Math.min(v.scale(), 4), java.math.RoundingMode.HALF_UP));
    }

    // ---------------------------------------------------------------- keys and values

    static List<String> keys() {
        List<String> out = new ArrayList<>();
        ID_SCHEMES.forEach(s -> out.add("id." + s));
        CITATION_SOURCES.forEach(s -> out.add("citations." + s));
        QUARTILE_SOURCES.forEach(s -> out.add("quartile." + s));
        out.addAll(SCALARS);
        return out;
    }

    static boolean isSourceKey(String key) {
        return keys().contains(key);
    }

    static Object valueOf(SourceData d, String key) {
        if (key.startsWith("id.")) {
            return d.identifiers() == null ? null : d.identifiers().get(key.substring(3));
        }
        if (key.startsWith("citations.")) {
            return d.citations() == null ? null : d.citations().get(key.substring(10));
        }
        if (key.startsWith("quartile.")) {
            return d.quartiles() == null ? null : d.quartiles().get(key.substring(9));
        }
        return switch (key) {
            case "indexes" -> d.indexes() == null || d.indexes().isEmpty() ? null : d.indexes();
            case "fwci" -> d.fwci();
            case "citation_percentile" -> d.citationPercentile();
            case "author_count" -> d.authorCount();
            case "countries" -> d.countries();
            case "incentive_citations" -> d.incentiveCitations() == null || d.incentiveCitations().isEmpty() ? null
                    : d.incentiveCitations();
            default -> null;
        };
    }

    private static boolean blank(Object v) {
        return v == null || v instanceof Collection<?> c && c.isEmpty();
    }

    private static boolean same(Object a, Object b) {
        return Objects.equals(a == null ? null : Json.write(a), b == null ? null : Json.write(b));
    }

    private static BigDecimal strip(BigDecimal v) {
        if (v == null) {
            return null;
        }
        BigDecimal s = v.stripTrailingZeros();
        return s.scale() < 0 ? s.setScale(0) : s;
    }

    private static void putIfPresent(Map<String, String> m, String k, String v) {
        if (v != null && !v.isBlank()) {
            m.put(k, v);
        }
    }

    private static int nz(Integer i) {
        return i == null ? -1 : i;
    }

    private static String quote(String s) {
        return "\"" + s.replace("\\", "\\\\").replace("\"", "\\\"") + "\"";
    }
}
