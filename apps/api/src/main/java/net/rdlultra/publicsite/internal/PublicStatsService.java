package net.rdlultra.publicsite.internal;

import net.rdlultra.platform.InstitutionInfo;
import net.rdlultra.shared.domain.DomainException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.sql.Timestamp;
import java.time.Clock;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.UUID;

/**
 * Statistics tab of a public researcher profile (rdl-sis parity). Counts exactly the works the public publication
 * list shows for the researcher (not deleted, visibility PUBLIC, the person among the contributors) and only for a
 * researcher whose profile is public. Co-author names are the by-line names already printed on those public works;
 * a profile link and photo are given only for co-authors who have a public profile themselves. Rules follow the
 * analytics metrics (oa.share, impact.fwci.*, collab.international.share, cit.receivedInYear) applied to that set.
 */
@Service
class PublicStatsService {

    /** The researcher's public works; the only parameter is the person id. */
    private static final String WORKS = """
            with w as (select w.* from publication w where w.deleted_at is null and w.visibility = 'PUBLIC'
              and exists (select 1 from publication_contributor c where c.publication_id = w.id and c.person_id = ?))
            """;

    private static final String NORMALISED = "lower(btrim(regexp_replace(%s, '\\s+', ' ', 'g')))";

    record Summary(int totalPublications, Integer firstYear, Integer lastYear, int activeYears, BigDecimal avgPerYear,
                   Integer mostProductiveYear, int mostProductiveCount, Integer totalCitations, Integer maxHIndex) {
    }

    record YearCount(int year, int count) {
    }

    record TypeCount(String code, String label, int count) {
    }

    record VenueCount(String name, int count) {
    }

    record CoAuthor(String name, String slug, String photoUrl, int count) {
    }

    record SourceProfile(String source, Number hIndex, Number i10, Number citations, Number documents, String asOf) {
    }

    record CitationYear(int year, Map<String, Integer> bySource) {
    }

    record OpenAccess(int open, int known) {
    }

    record Authorship(int first, int last, int corresponding, int known) {
    }

    record International(int international, int known) {
    }

    record Fwci(BigDecimal mean, BigDecimal median, int aboveWorldAverage, int known) {
    }

    /**
     * One work on the publication power graph (rdl-sis "Yayın Gücü Grafiği"): year × journal quartile × citations,
     * coloured by its strongest index. Quartile: JCR when known, else the best of the other sources; null = none.
     * Index: SCIE (SCI / SCI-Expanded), SSCI, AHCI, ESCI, SCOPUS, TRDIZIN or null. Citations: the highest count
     * among the active sources (the same work counted by several databases is not added up).
     */
    record PowerPoint(String publicId, String title, int year, String quartile, String index, int citations) {
    }

    record ResearcherStats(Summary summary, List<YearCount> publicationsByYear, List<TypeCount> publicationsByType,
                           List<VenueCount> topVenues, List<CoAuthor> topCoAuthors, List<SourceProfile> sources,
                           List<CitationYear> citationsByYear, OpenAccess openAccess, Authorship authorship,
                           International international, Fwci fwci, List<PowerPoint> publicationPower) {
    }

    private final JdbcTemplate jdbc;
    private final InstitutionInfo institution;
    private final Clock clock;

    PublicStatsService(JdbcTemplate jdbc, InstitutionInfo institution, Clock clock) {
        this.jdbc = jdbc;
        this.institution = institution;
        this.clock = clock;
    }

    ResearcherStats researcher(String slug, String locale) {
        // same visibility gate as GET /public/researchers/{slug}
        List<UUID> found = jdbc.queryForList("select p.id from person p where p.slug = ? and " + PublicReadService.PUBLIC_PERSON,
                UUID.class, slug);
        if (found.isEmpty()) {
            throw new DomainException.NotFound("Researcher", slug);
        }
        UUID id = found.getFirst();
        int total = count(WORKS + "select count(*) from w", id);
        List<YearCount> byYear = byYear(id);
        List<SourceProfile> sources = sources(id);
        return new ResearcherStats(summary(total, byYear, sources), byYear, byType(id, locale), venues(id), coAuthors(id),
                sources, citationsByYear(id), openAccess(id), authorship(id), international(id), fwci(id), power(id, locale));
    }

    private List<PowerPoint> power(UUID id, String locale) {
        return jdbc.query(WORKS + """
                select w.public_id, %s as title, w.year,
                  (select q.best_quartile from publication_quartile q
                     where q.publication_id = w.id and q.best_quartile in ('Q1', 'Q2', 'Q3', 'Q4')
                     order by case when q.source = 'JCR' then 0 else 1 end, q.best_quartile limit 1) as quartile,
                  (select case when bool_or(i.index_code in ('wos:sci', 'wos:sci_e')) then 'SCIE'
                               when bool_or(i.index_code = 'wos:ssci') then 'SSCI'
                               when bool_or(i.index_code = 'wos:ahci') then 'AHCI'
                               when bool_or(i.index_code = 'wos:esci') then 'ESCI'
                               when bool_or(i.index_code = 'core:scopus') then 'SCOPUS'
                               when bool_or(i.index_code = 'tr:trdizin') then 'TRDIZIN' end
                     from publication_index i where i.publication_id = w.id) as idx,
                  coalesce((select max(m.citations) from publication_source_metric m
                     where m.publication_id = w.id and m.active), 0) as citations
                from w where w.year is not null order by w.year, w.public_id""".formatted(
                        PublicReadService.workTitle("w.title", locale)),
                (rs, i) -> new PowerPoint(rs.getString("public_id"), rs.getString("title"), rs.getInt("year"),
                        rs.getString("quartile"), rs.getString("idx"), rs.getInt("citations")), id);
    }

    // ---------------------------------------------------------------- publications

    private List<YearCount> byYear(UUID id) {
        return jdbc.query(WORKS + "select w.year, count(*) as n from w where w.year is not null group by w.year order by w.year",
                (rs, i) -> new YearCount(rs.getInt("year"), rs.getInt("n")), id);
    }

    private static Summary summary(int total, List<YearCount> byYear, List<SourceProfile> sources) {
        Integer first = byYear.isEmpty() ? null : byYear.getFirst().year();
        Integer last = byYear.isEmpty() ? null : byYear.getLast().year();
        int dated = byYear.stream().mapToInt(YearCount::count).sum();
        // average over the years with at least one dated work (rdl-sis "Ort. Yıllık"); ties of the peak go to the later year
        BigDecimal avg = byYear.isEmpty() ? BigDecimal.ZERO.setScale(1)
                : BigDecimal.valueOf(dated).divide(BigDecimal.valueOf(byYear.size()), 1, RoundingMode.HALF_UP);
        YearCount peak = null;
        for (YearCount y : byYear) {
            if (peak == null || y.count() >= peak.count()) {
                peak = y;
            }
        }
        Integer citations = sources.stream().map(SourceProfile::citations).filter(java.util.Objects::nonNull)
                .map(Number::intValue).max(Integer::compare).orElse(null);
        Integer h = sources.stream().map(SourceProfile::hIndex).filter(java.util.Objects::nonNull)
                .map(Number::intValue).max(Integer::compare).orElse(null);
        return new Summary(total, first, last, byYear.size(), avg, peak == null ? null : peak.year(),
                peak == null ? 0 : peak.count(), citations, h);
    }

    private List<TypeCount> byType(UUID id, String locale) {
        return jdbc.query(WORKS + """
                select w.publication_type as code, coalesce(%s, w.publication_type) as label, count(*) as n
                from w left join ref_item r on r.list_code = 'publication_type' and r.code = w.publication_type
                group by w.publication_type, r.labels order by n desc, code""".formatted(
                        PublicReadService.label("r.labels", locale)),
                (rs, i) -> new TypeCount(rs.getString("code"), rs.getString("label"), rs.getInt("n")), id);
    }

    private List<VenueCount> venues(UUID id) {
        String key = NORMALISED.formatted("w.venue_name");
        return jdbc.query(WORKS + """
                select mode() within group (order by btrim(regexp_replace(w.venue_name, '\\s+', ' ', 'g'))) as name, count(*) as n
                from w where nullif(%s, '') is not null group by %s order by n desc, name limit 10""".formatted(key, key),
                (rs, i) -> new VenueCount(rs.getString("name"), rs.getInt("n")), id);
    }

    /**
     * Co-authors on the researcher's public works, counted once per work. Internal people are grouped by person, others
     * by normalised by-line name. The name shown is the by-line name (already public on those works), or the profile name
     * when the co-author has a public profile.
     */
    private List<CoAuthor> coAuthors(UUID id) {
        String norm = NORMALISED.formatted("c.name");
        return jdbc.query(WORKS + """
                , co as (select distinct on (c.publication_id, k.k) c.publication_id, c.person_id, k.k,
                    btrim(regexp_replace(c.name, '\\s+', ' ', 'g')) as name
                  from publication_contributor c join w on w.id = c.publication_id
                  cross join lateral (select coalesce('p:' || c.person_id::text, 'n:' || %s) as k) k
                  where c.person_id is distinct from ? and nullif(btrim(c.name), '') is not null
                  order by c.publication_id, k.k, c.position),
                top as (select co.k, co.person_id, mode() within group (order by co.name) as name, count(*) as n
                  from co group by co.k, co.person_id)
                select coalesce(case when pub.id is not null then pub.given_name || ' ' || pub.family_name end, top.name) as name,
                  pub.slug, pub.photo_object_key as photo, top.n
                from top left join lateral (select p.id, p.slug, p.given_name, p.family_name, p.photo_object_key from person p
                  where p.id = top.person_id and %s) pub on true
                order by top.n desc, name limit 10""".formatted(norm, PublicReadService.PUBLIC_PERSON),
                (rs, i) -> {
                    String slug = rs.getString("slug");
                    return new CoAuthor(rs.getString("name"), slug, slug == null ? null : PublicReadService.photoUrl(slug,
                            rs.getString("photo")), rs.getInt("n"));
                }, id, id);
    }

    // ---------------------------------------------------------------- citations and source profiles

    /** Latest value per (source, metric) — the same observations the public profile exposes as {@code metrics}. */
    private List<SourceProfile> sources(UUID id) {
        Map<String, Map<String, Object>> bySource = new TreeMap<>();
        jdbc.query("""
                select distinct on (source, metric) source, metric, value, coalesce(source_date, observed_at) as as_of
                from metric_observation where person_id = ? order by source, metric, observed_at desc""", rs -> {
            Map<String, Object> m = bySource.computeIfAbsent(rs.getString("source"), s -> new LinkedHashMap<>());
            m.put(rs.getString("metric"), number(rs.getBigDecimal("value")));
            Timestamp at = rs.getTimestamp("as_of");
            if (at != null && (m.get("asOf") == null || at.toInstant().isAfter((java.time.Instant) m.get("asOf")))) {
                m.put("asOf", at.toInstant());
            }
        }, id);
        List<SourceProfile> out = new ArrayList<>();
        bySource.forEach((source, m) -> {
            SourceProfile p = new SourceProfile(source, (Number) m.get("h_index"), (Number) m.get("i10"),
                    (Number) m.get("citations_total"), (Number) m.get("works_count"),
                    m.get("asOf") == null ? null : m.get("asOf").toString());
            if (p.hIndex() != null || p.i10() != null || p.citations() != null || p.documents() != null) {
                out.add(p);
            }
        });
        return out;
    }

    /**
     * Citations received per year by the public works: yearly series of the active source records, last 10 years. Only WoS
     * and OpenAlex carry a yearly series (same rule as the analytics projection behind cit.receivedInYear).
     */
    private List<CitationYear> citationsByYear(UUID id) {
        int to = LocalDate.now(clock).getYear();
        int from = to - 9;
        Map<Integer, Map<String, Integer>> byYear = new TreeMap<>();
        TreeSet<String> seen = new TreeSet<>();
        jdbc.query(WORKS + """
                select y.year, y.source, sum(y.citations) as n from publication_citation_year y
                join w on w.id = y.publication_id
                join publication_source_metric m on m.publication_id = y.publication_id and m.source = y.source and m.active
                where y.source in ('OPENALEX', 'WOS') and y.year between ? and ? group by y.year, y.source""", rs -> {
            seen.add(rs.getString("source"));
            byYear.computeIfAbsent(rs.getInt("year"), y -> new TreeMap<>()).put(rs.getString("source"), rs.getInt("n"));
        }, id, from, to);
        if (seen.isEmpty()) {
            return List.of();
        }
        List<CitationYear> out = new ArrayList<>();
        for (int y = from; y <= to; y++) {
            Map<String, Integer> m = new LinkedHashMap<>();
            Map<String, Integer> got = byYear.getOrDefault(y, Map.of());
            seen.forEach(s -> m.put(s, got.getOrDefault(s, 0)));
            out.add(new CitationYear(y, m));
        }
        return out;
    }

    // ---------------------------------------------------------------- open science, authorship, collaboration, impact

    private OpenAccess openAccess(UUID id) {
        return jdbc.queryForObject(WORKS + """
                select count(*) filter (where (oa.meta ->> 'open')::boolean) as open,
                  count((oa.meta ->> 'open')::boolean) as known
                from w left join ref_item oa on oa.list_code = 'open_access_status' and oa.code = w.open_access
                  and oa.deleted_at is null""", (rs, i) -> new OpenAccess(rs.getInt("open"), rs.getInt("known")), id);
    }

    /** The researcher's own by-line position on each public work (first row when listed twice). */
    private Authorship authorship(UUID id) {
        return jdbc.queryForObject(WORKS + """
                select count(*) filter (where me.position = 1) as first, count(*) filter (where me.position = n.n) as last,
                  count(*) filter (where me.is_corresponding) as corresponding, count(*) as known
                from w cross join lateral (select c.position, c.is_corresponding from publication_contributor c
                    where c.publication_id = w.id and c.person_id = ? order by c.position limit 1) me
                cross join lateral (select greatest(1, coalesce(w.author_count, 0),
                    (select count(*) from publication_contributor x where x.publication_id = w.id)::int) as n) n""",
                (rs, i) -> new Authorship(rs.getInt("first"), rs.getInt("last"), rs.getInt("corresponding"), rs.getInt("known")),
                id, id);
    }

    /** Works with a known country list (OpenAlex) that have an address outside the institution's country. */
    private International international(UUID id) {
        String own = institution.current().map(InstitutionInfo.Institution::countryCode)
                .filter(c -> c != null && c.matches("^[A-Za-z]{2}$")).map(c -> c.toUpperCase(java.util.Locale.ROOT)).orElse("TR");
        return jdbc.queryForObject(WORKS + """
                select count(*) filter (where exists (select 1 from unnest(w.countries) as x(v)
                    where btrim(x.v) ~ '^[A-Za-z]{2}$' and upper(btrim(x.v)) <> ?)) as intl,
                  count(*) filter (where exists (select 1 from unnest(w.countries) as x(v)
                    where btrim(x.v) ~ '^[A-Za-z]{2}$')) as known
                from w""", (rs, i) -> new International(rs.getInt("intl"), rs.getInt("known")), id, own);
    }

    private Fwci fwci(UUID id) {
        return jdbc.queryForObject(WORKS + """
                select avg(w.fwci) as mean, percentile_cont(0.5) within group (order by w.fwci) as median,
                  count(*) filter (where w.fwci > 1) as above, count(w.fwci) as known
                from w""", (rs, i) -> new Fwci(round(rs.getBigDecimal("mean")), round(rs.getBigDecimal("median")),
                rs.getInt("above"), rs.getInt("known")), id);
    }

    // ---------------------------------------------------------------- helpers

    private int count(String sql, Object... args) {
        Integer n = jdbc.queryForObject(sql, Integer.class, args);
        return n == null ? 0 : n;
    }

    private static BigDecimal round(BigDecimal v) {
        return v == null ? null : v.setScale(2, RoundingMode.HALF_UP);
    }

    /** Whole numbers as integers (12, not 12.0000); fractional values as decimals. */
    private static Number number(BigDecimal v) {
        if (v == null) {
            return null;
        }
        BigDecimal s = v.stripTrailingZeros();
        return s.scale() <= 0 ? (Number) s.longValueExact() : (Number) s.doubleValue();
    }
}
