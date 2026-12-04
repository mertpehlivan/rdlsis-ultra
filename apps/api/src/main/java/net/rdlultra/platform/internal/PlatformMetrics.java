package net.rdlultra.platform.internal;

import io.micrometer.core.instrument.Gauge;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.binder.MeterBinder;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

/** Event publication registry health: undelivered events and dead letters (all listeners). */
@Component
class PlatformMetrics implements MeterBinder {

    private final JdbcTemplate jdbc;

    PlatformMetrics(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    @Override
    public void bindTo(MeterRegistry registry) {
        Gauge.builder("rdlultra.events.incomplete", this,
                        m -> m.value("select count(*) from event_publication where completion_date is null"))
                .description("Event publications not yet completed by their listener").register(registry);
        Gauge.builder("rdlultra.events.dead", this, m -> m.value("select count(*) from event_publication "
                        + "where completion_date is null and coalesce(completion_attempts, 0) >= " + EventMaintenance.MAX_ATTEMPTS))
                .description("Event publications that exhausted their retries").register(registry);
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
