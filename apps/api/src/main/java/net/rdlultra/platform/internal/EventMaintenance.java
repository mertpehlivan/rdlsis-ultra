package net.rdlultra.platform.internal;

import net.javacrumbs.shedlock.spring.annotation.SchedulerLock;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.modulith.events.IncompleteEventPublications;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.time.Duration;

/**
 * Event delivery hygiene (entegrasyon-akislari.md §1). Modulith guarantees at-least-once
 * re-submission only; this job adds periodic retries, a dead-letter cut-off and archive purge.
 * Consumers are state-based/idempotent, so re-delivery is harmless.
 */
@Component
class EventMaintenance {

    private static final Logger log = LoggerFactory.getLogger(EventMaintenance.class);
    static final int MAX_ATTEMPTS = 10;

    private final IncompleteEventPublications incomplete;
    private final JdbcTemplate jdbc;

    EventMaintenance(IncompleteEventPublications incomplete, JdbcTemplate jdbc) {
        this.incomplete = incomplete;
        this.jdbc = jdbc;
    }

    /** Re-submit publications stuck for over 2 minutes that have not reached the attempt limit. */
    @Scheduled(fixedDelayString = "PT1M", initialDelayString = "PT1M")
    @SchedulerLock(name = "event-retry", lockAtMostFor = "PT5M")
    public void retry() {
        incomplete.resubmitIncompletePublications(p -> p.getCompletionAttempts() < MAX_ATTEMPTS
                && p.getPublicationDate().isBefore(java.time.Instant.now().minus(Duration.ofMinutes(2))));
        Integer dead = jdbc.queryForObject(
                "select count(*) from event_publication where completion_date is null and coalesce(completion_attempts,0) >= ?",
                Integer.class, MAX_ATTEMPTS);
        if (dead != null && dead > 0) {
            log.error("{} event publications exceeded {} attempts (dead letters); inspect /api/v1/admin/events", dead, MAX_ATTEMPTS);
        }
    }

    /** Completed publications are archived; keep 30 days for diagnostics. */
    @Scheduled(cron = "0 30 3 * * *")
    @SchedulerLock(name = "event-archive-purge", lockAtMostFor = "PT30M")
    public void purgeArchive() {
        int n = jdbc.update("delete from event_publication_archive where completion_date < now() - interval '30 days'");
        if (n > 0) {
            log.info("Purged {} archived event publications", n);
        }
    }
}
