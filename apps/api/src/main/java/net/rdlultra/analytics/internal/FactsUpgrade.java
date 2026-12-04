package net.rdlultra.analytics.internal;

import net.rdlultra.analytics.AnalyticsMaintenance;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.core.annotation.Order;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

/**
 * Fact columns added by a migration are empty for rows projected before it. When the stored fact schema
 * version is older than the code's, the facts are rebuilt once at start-up (the nightly reconciliation
 * would otherwise repair them one drifted aggregate at a time).
 */
@Component
@Order(45)
class FactsUpgrade implements ApplicationRunner {

    static final int FACTS_SCHEMA_VERSION = 3;
    private static final Logger log = LoggerFactory.getLogger(FactsUpgrade.class);

    private final JdbcTemplate jdbc;
    private final AnalyticsMaintenance maintenance;

    FactsUpgrade(JdbcTemplate jdbc, AnalyticsMaintenance maintenance) {
        this.jdbc = jdbc;
        this.maintenance = maintenance;
    }

    @Override
    public void run(ApplicationArguments args) {
        Integer stored = jdbc.queryForList("SELECT (value #>> '{}')::int FROM analytics_setting WHERE key = 'factsSchemaVersion'",
                Integer.class).stream().findFirst().orElse(FACTS_SCHEMA_VERSION);
        if (stored >= FACTS_SCHEMA_VERSION) {
            return;
        }
        log.info("Analytics fact schema {} → {}: rebuilding facts", stored, FACTS_SCHEMA_VERSION);
        maintenance.rebuildAll();
        jdbc.update("UPDATE analytics_setting SET value = ?::jsonb, updated_at = now() WHERE key = 'factsSchemaVersion'",
                String.valueOf(FACTS_SCHEMA_VERSION));
    }
}
