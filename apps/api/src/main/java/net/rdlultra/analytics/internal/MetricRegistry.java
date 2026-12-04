package net.rdlultra.analytics.internal;

import net.rdlultra.shared.domain.DomainException;
import net.rdlultra.shared.domain.LocalizedText;
import net.rdlultra.shared.json.Json;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.core.annotation.Order;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;
import tools.jackson.core.type.TypeReference;

import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * The metric registry: formulas are code (this class wires the metric classes), presentation is
 * data ({@code analytics_metric_meta}, seeded from code and editable by administrators).
 */
@Component
@Order(40)
class MetricRegistry implements ApplicationRunner {

    /** Editable presentation of a metric (never a formula). */
    record Meta(LocalizedText labels, LocalizedText descriptions, Map<String, Object> defaults, Integer kThreshold,
                List<String> dashboards, boolean hidden, long version) {
    }

    private static final TypeReference<LinkedHashMap<String, Object>> MAP = new TypeReference<>() {
    };

    private final Map<String, Metric> metrics = new LinkedHashMap<>();
    private final JdbcTemplate jdbc;

    MetricRegistry(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
        List<Metric> all = new ArrayList<>();
        WorkMetrics.register(all);
        CitationMetrics.register(all);
        StaffMetrics.register(all);
        RecordMetrics.register(all);
        QualityMetrics.register(all);
        CatalogueMetrics.register(all);
        for (Metric m : all) {
            if (metrics.put(m.def().code(), m) != null) {
                throw new IllegalStateException("duplicate metric " + m.def().code());
            }
        }
    }

    Optional<Metric> find(String code) {
        return Optional.ofNullable(metrics.get(code));
    }

    Metric require(String code) {
        return find(code).orElseThrow(() -> new DomainException.NotFound("Metric", code));
    }

    Collection<Metric> all() {
        return metrics.values();
    }

    /** Seeds missing metadata rows from code; never overwrites administrator edits. */
    @Override
    public void run(ApplicationArguments args) {
        for (Metric m : metrics.values()) {
            jdbc.update("""
                    INSERT INTO analytics_metric_meta (code, labels, descriptions, dashboards, updated_at)
                    VALUES (?, ?::jsonb, ?::jsonb, ?::text[], now()) ON CONFLICT (code) DO NOTHING""",
                    m.def().code(), Json.write(m.def().label().toMap()), Json.write(m.def().description().toMap()),
                    "{" + String.join(",", Dashboards.placementOf(m.def().code())) + "}");
        }
    }

    Meta meta(String code) {
        List<Meta> rows = jdbc.query("SELECT labels::text, descriptions::text, defaults::text, k_threshold, dashboards, hidden, version "
                + "FROM analytics_metric_meta WHERE code = ?", (rs, i) -> {
            java.sql.Array arr = rs.getArray(5);
            List<String> dash = arr == null ? List.of() : List.of((String[]) arr.getArray());
            Integer k = rs.getObject(4) == null ? null : rs.getInt(4);
            return new Meta(text(rs.getString(1)), text(rs.getString(2)), Json.read(rs.getString(3), MAP), k, dash,
                    rs.getBoolean(6), rs.getLong(7));
        }, code);
        if (rows.isEmpty()) {
            Metric m = require(code);
            return new Meta(m.def().label(), m.def().description(), Map.of(), null, Dashboards.placementOf(code), false, 0);
        }
        return rows.getFirst();
    }

    @SuppressWarnings("unchecked")
    private static LocalizedText text(String json) {
        Map<String, String> m = Json.read(json, Map.class);
        return LocalizedText.fromMap(m);
    }
}
