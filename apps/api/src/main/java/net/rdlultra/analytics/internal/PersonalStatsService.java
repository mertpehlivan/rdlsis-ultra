package net.rdlultra.analytics.internal;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

import java.time.Clock;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * "My statistics" (level K, istatistik.md §4.16, roller §5.20) and the public homepage counters
 * (level P, §4.17). Both run registry metrics in trusted contexts built by the query engine:
 * the person's own E3 works, or only public + approved records.
 */
@Service
class PersonalStatsService {

    private final QueryEngine engine;
    private final NewtonService newton;
    private final BenchmarkService benchmark;
    private final JdbcTemplate jdbc;
    private final Clock clock;

    PersonalStatsService(QueryEngine engine, NewtonService newton, BenchmarkService benchmark, JdbcTemplate jdbc, Clock clock) {
        this.engine = engine;
        this.newton = newton;
        this.benchmark = benchmark;
        this.jdbc = jdbc;
        this.clock = clock;
    }

    Map<String, Object> mine(UUID personId, String locale) {
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("set", "E3");
        out.put("sourceProfiles", sourceProfiles(personId));
        out.put("publicationsByYear", self(personId, locale, "pub.count", List.of("year"), Map.of()));
        out.put("publicationsByType", self(personId, locale, "pub.count.byType", List.of(), Map.of()));
        out.put("venues", self(personId, locale, "pub.byVenue", List.of(), Map.of("limit", 10)));
        out.put("authorship", self(personId, locale, "pub.authorship.position", List.of(), Map.of()));
        out.put("openAccess", self(personId, locale, "oa.share", List.of(), Map.of()));
        out.put("fwci", self(personId, locale, "impact.fwci.median", List.of(), Map.of()));
        out.put("sdg", self(personId, locale, "sdg.works", List.of(), Map.of()));
        out.put("citationsBySource", self(personId, locale, "cit.sourceComparison", List.of(), Map.of()));
        out.put("citationsByPublicationYear", self(personId, locale, "cit.cohortByPubYear", List.of(), Map.of()));
        int y = LocalDate.now(clock).getYear();
        Map<String, Object> received = new LinkedHashMap<>();
        for (String src : QuerySpec.YEARLY_SOURCES.stream().sorted().toList()) {
            QuerySpec spec = engine.spec("cit.receivedInYear", Map.of("year", List.of(y - 9, y)), List.of("year"),
                    Map.of("citationSource", src));
            received.put(src, engine.compute(engine.selfContext(personId, spec, locale), "cit.receivedInYear"));
        }
        out.put("citationsReceivedByYear", received);
        out.put("metricHistory", history(personId));
        out.put("dataQuality", dataQuality(personId));
        out.put("newton", newton.latestOf(personId).orElse(null));
        out.put("position", benchmark.positionOf(personId));
        return out;
    }

    private Map<String, Object> self(UUID personId, String locale, String metric, List<String> groupBy, Map<String, Object> options) {
        QuerySpec spec = engine.spec(metric, Map.of(), groupBy, options);
        return engine.compute(engine.selfContext(personId, spec, locale), metric);
    }

    /** One card per source with the latest value of each metric and its date — never a single "highest" number (§4.16). */
    private List<Map<String, Object>> sourceProfiles(UUID personId) {
        List<Map<String, Object>> rows = jdbc.queryForList("""
                SELECT DISTINCT ON (source, metric) source, metric, value, computed, observed_at, source_date
                FROM metric_observation WHERE person_id = ? ORDER BY source, metric, observed_at DESC""", personId);
        Map<String, Map<String, Object>> bySource = new LinkedHashMap<>();
        for (Map<String, Object> r : rows) {
            Map<String, Object> card = bySource.computeIfAbsent((String) r.get("source"), s -> {
                Map<String, Object> m = new LinkedHashMap<>();
                m.put("source", s);
                m.put("metrics", new LinkedHashMap<String, Object>());
                return m;
            });
            @SuppressWarnings("unchecked")
            Map<String, Object> metrics = (Map<String, Object>) card.get("metrics");
            metrics.put((String) r.get("metric"), r.get("value"));
            card.put("dataDate", r.get("source_date") != null ? r.get("source_date") : r.get("observed_at"));
            card.put("computedByMaw", r.get("computed"));
        }
        return new ArrayList<>(bySource.values());
    }

    private List<Map<String, Object>> history(UUID personId) {
        return jdbc.queryForList("""
                SELECT source, metric, value, observed_at AS "observedAt" FROM metric_observation
                WHERE person_id = ? ORDER BY source, metric, observed_at""", personId);
    }

    private Map<String, Object> dataQuality(UUID personId) {
        List<Map<String, Object>> r = jdbc.queryForList("""
                SELECT array_to_string(identifier_schemes, ',') AS identifiers, unknown_year_works AS "unknownYearWorks",
                  pending_inbox AS "pendingInbox", unmatched_works AS "unmatchedWorks", removed_works AS "removedWorks",
                  retracted_works AS "retractedWorks", last_user_edit_at AS "lastUserEditAt"
                FROM f_data_quality WHERE person_id = ?""", personId);
        return r.isEmpty() ? Map.of() : r.getFirst();
    }

    // ------------------------------------------------------------------ public homepage

    Map<String, Object> publicStats(String locale) {
        return engine.cachedPublic("home|" + locale, () -> {
            Map<String, Object> out = new LinkedHashMap<>();
            int y = LocalDate.now(clock).getYear();
            Map<String, Object> counters = new LinkedHashMap<>();
            counters.put("researchers", value(pub(locale, "staff.academic", Map.of(), List.of(), Map.of())));
            counters.put("publications", value(pub(locale, "pub.count", Map.of(), List.of(), Map.of("set", "E3"))));
            counters.put("projects", jdbc.queryForObject("SELECT count(*) FROM f_record WHERE eligible AND is_public "
                    + "AND core_kind = 'PROJECT' AND NOT cancelled", Long.class));
            counters.put("units", jdbc.queryForObject("SELECT count(*) FROM org_unit WHERE deleted_at IS NULL "
                    + "AND (valid_to IS NULL OR valid_to >= current_date)", Long.class));
            counters.put("sdgWorks", value(pub(locale, "pub.count", Map.of("sdg", java.util.stream.IntStream.rangeClosed(1, 17)
                    .boxed().toList()), List.of(), Map.of("set", "E3"))));
            out.put("counters", counters);
            out.put("publicationTrend", pub(locale, "pub.count", Map.of("year", List.of(y - 9, y)), List.of("year"),
                    Map.of("set", "E3")));
            out.put("quartiles", pub(locale, "q.distribution", Map.of(), List.of(), Map.of("set", "E3")));
            out.put("rules", "public and approved records only");
            out.put("dataAsOf", jdbc.queryForObject("SELECT max(updated_at)::text FROM analytics_data_version", String.class));
            return out;
        });
    }

    private Map<String, Object> pub(String locale, String metric, Map<String, Object> filters, List<String> groupBy,
                                    Map<String, Object> options) {
        QuerySpec spec = engine.spec(metric, filters, groupBy, options);
        Map<String, Object> r = engine.compute(engine.publicContext(spec, locale), metric);
        r.remove("meta");
        return r;
    }

    private static Object value(Map<String, Object> r) {
        @SuppressWarnings("unchecked")
        List<Map<String, Object>> rows = (List<Map<String, Object>>) r.get("rows");
        return rows.isEmpty() ? 0 : rows.getFirst().get("value");
    }
}
