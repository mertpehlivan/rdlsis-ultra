package net.rdlultra.analytics.internal;

import io.micrometer.core.instrument.Gauge;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.binder.MeterBinder;
import net.rdlultra.access.Permission;
import net.rdlultra.analytics.StatisticsDigest;
import net.rdlultra.shared.domain.DomainException;
import net.rdlultra.shared.security.UltraPrincipal;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;
import org.springframework.stereotype.Service;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

/** Periodic bulletin indicators through the query engine (scope and data class enforced for the recipient). */
@Service
class StatisticsDigestService implements StatisticsDigest {

    private static final Logger log = LoggerFactory.getLogger(StatisticsDigestService.class);
    /** Bulletin indicators: S0 counts every statistics role may see within its scope. */
    static final List<String> KPIS = List.of("pub.count", "staff.academic", "prj.active", "prj.started");
    private static final DateTimeFormatter DM = DateTimeFormatter.ofPattern("dd.MM");

    private final QueryEngine engine;
    private final StatsAccess access;
    private final JdbcTemplate jdbc;

    StatisticsDigestService(QueryEngine engine, StatsAccess access, JdbcTemplate jdbc) {
        this.engine = engine;
        this.access = access;
        this.jdbc = jdbc;
    }

    @Override
    public Optional<Digest> digestFor(UltraPrincipal recipient, LocalDate asOf) {
        StatsAccess.Caller caller = access.resolve(recipient);
        if (!caller.has(Permission.STATS_VIEW)) {
            return Optional.empty();
        }
        int year = asOf.getYear();
        List<Kpi> kpis = new ArrayList<>();
        for (String code : KPIS) {
            Map<String, Object> current = query(recipient, code, year);
            if (current == null) {
                continue;
            }
            Map<String, Object> previous = query(recipient, code, year - 1);
            kpis.add(new Kpi(code, label(current), value(current), previous == null ? null : value(previous)));
        }
        if (kpis.isEmpty()) {
            return Optional.empty();
        }
        String loc = recipient.locale() == null ? "tr" : recipient.locale();
        String period = year + " (01.01–" + DM.format(asOf) + ") / " + (year - 1);
        return Optional.of(new Digest(scopeLabel(caller, loc), period, kpis));
    }

    private Map<String, Object> query(UltraPrincipal p, String metric, int year) {
        try {
            return engine.query(p, new QueryEngine.Request(metric, Map.of("year", List.of(year, year)), List.of(), Map.of(),
                    null, null));
        } catch (DomainException e) {
            log.debug("Digest metric {} skipped for {}: {}", metric, p.userId(), e.getCode());
            return null;
        }
    }

    @SuppressWarnings("unchecked")
    private static String label(Map<String, Object> result) {
        Map<String, Object> meta = (Map<String, Object>) result.get("meta");
        Map<String, Object> def = meta == null ? null : (Map<String, Object>) meta.get("definition");
        Object l = def == null ? null : def.get("label");
        return l == null ? "" : l.toString();
    }

    @SuppressWarnings("unchecked")
    private static BigDecimal value(Map<String, Object> result) {
        List<Map<String, Object>> rows = (List<Map<String, Object>>) result.get("rows");
        if (rows == null || rows.isEmpty() || rows.getFirst().get("value") == null) {
            return BigDecimal.ZERO;
        }
        return new BigDecimal(String.valueOf(rows.getFirst().get("value"))).stripTrailingZeros();
    }

    private String scopeLabel(StatsAccess.Caller caller, String locale) {
        String loc = locale.matches("tr|en|az") ? locale : "tr";
        String name = "coalesce(name ->> '" + loc + "', name ->> 'tr', name ->> 'en', name ->> 'az')";
        if (caller.institutionWide(Permission.STATS_VIEW)) {
            List<String> root = jdbc.queryForList("SELECT " + name + " FROM org_unit WHERE parent_id IS NULL AND deleted_at IS NULL "
                    + "ORDER BY created_at LIMIT 1", String.class);
            return root.isEmpty() ? "" : root.getFirst();
        }
        Set<String> names = new LinkedHashSet<>();
        for (String path : caller.viewRoots()) {
            names.addAll(jdbc.queryForList("SELECT " + name + " FROM org_unit WHERE path = ?::ltree AND deleted_at IS NULL",
                    String.class, path));
        }
        return String.join(", ", names);
    }
}

/** Projector lag for alerting: undelivered analytics events and the age of the oldest one. */
@Component
class AnalyticsMetrics implements MeterBinder {

    private static final String PENDING = "FROM event_publication WHERE completion_date IS NULL "
            + "AND listener_id LIKE 'net.rdlultra.analytics.%'";

    private final JdbcTemplate jdbc;

    AnalyticsMetrics(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    @Override
    public void bindTo(MeterRegistry registry) {
        Gauge.builder("rdlultra.analytics.projection.backlog", this, m -> m.value("SELECT count(*) " + PENDING))
                .description("Domain events not yet applied to the analytics fact tables").register(registry);
        Gauge.builder("rdlultra.analytics.projection.lag", this,
                        m -> m.value("SELECT coalesce(extract(epoch FROM now() - min(publication_date)), 0) " + PENDING))
                .description("Age of the oldest event not yet projected").baseUnit("seconds").register(registry);
        Gauge.builder("rdlultra.analytics.data.age", this,
                        m -> m.value("SELECT coalesce(extract(epoch FROM now() - max(updated_at)), 0) FROM analytics_data_version"))
                .description("Time since the fact tables last changed").baseUnit("seconds").register(registry);
    }

    private double value(String sql) {
        try {
            Number n = jdbc.queryForObject(sql, Number.class);
            return n == null ? 0 : n.doubleValue();
        } catch (RuntimeException e) {
            return Double.NaN;
        }
    }
}
