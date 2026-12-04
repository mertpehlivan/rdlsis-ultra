package net.rdlultra.communication.internal;

import io.micrometer.core.instrument.Gauge;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.binder.MeterBinder;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

/** Outbox backlog for alerting (rdlultra_mail_outbox_* in Prometheus). Read on scrape; indexed queries. */
@Component
class CommunicationMetrics implements MeterBinder {

    private final JdbcTemplate jdbc;

    CommunicationMetrics(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    @Override
    public void bindTo(MeterRegistry registry) {
        Gauge.builder("rdlultra.mail.outbox.pending", this, m -> m.count("select count(*) from email_message where status = 'PENDING'"))
                .description("E-mails waiting in the outbox").register(registry);
        Gauge.builder("rdlultra.mail.outbox.oldest.pending.age", this, m -> m.count(
                        "select coalesce(extract(epoch from now() - min(created_at)), 0) from email_message where status = 'PENDING'"))
                .description("Age of the oldest pending e-mail").baseUnit("seconds").register(registry);
        Gauge.builder("rdlultra.mail.outbox.failed", this, m -> m.count("select count(*) from email_message where status = 'FAILED'"))
                .description("E-mails that exhausted all delivery attempts").register(registry);
        Gauge.builder("rdlultra.mail.campaign.pending", this, m -> m.count(
                        "select count(*) from email_campaign_recipient where status = 'PENDING'"))
                .description("Campaign recipients not yet handed to the outbox").register(registry);
    }

    private double count(String sql) {
        try {
            Number n = jdbc.queryForObject(sql, Number.class);
            return n == null ? 0 : n.doubleValue();
        } catch (RuntimeException e) {
            return Double.NaN;
        }
    }
}
