package net.rdlultra.ingestion.internal;

import org.springframework.jdbc.core.JdbcTemplate;

import java.time.Clock;
import java.time.LocalDate;
import java.util.UUID;

/**
 * Daily auto-apply cap, counted in researchers per day (PLAN §11; the unit was undefined in rdl-sis).
 * The AUTO_APPLIED candidate rows are the counter, so every replica sees the same number.
 */
final class Assessor {

    private final MawProperties props;
    private final JdbcTemplate jdbc;
    private final Clock clock;

    Assessor(MawProperties props, JdbcTemplate jdbc, Clock clock) {
        this.props = props;
        this.jdbc = jdbc;
        this.clock = clock;
    }

    boolean withinDailyCap(UUID personId) {
        Integer researchers = jdbc.queryForObject("""
                select count(distinct person_id) from ingestion_candidate
                where status = 'AUTO_APPLIED' and decided_at >= cast(? as date) and person_id <> ?""",
                Integer.class, LocalDate.now(clock).toString(), personId);
        return researchers == null || researchers < props.autoApplyDailyCap();
    }

    void countAutoApply(UUID personId) {
        // counted through the AUTO_APPLIED rows written by HarvestService
    }
}
