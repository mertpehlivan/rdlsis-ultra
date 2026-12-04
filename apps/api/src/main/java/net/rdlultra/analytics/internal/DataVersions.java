package net.rdlultra.analytics.internal;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

import java.time.Instant;
import java.util.HashMap;
import java.util.Map;

/**
 * Data version per metric family (pub, cit, staff, rec, dq). Result cache keys contain the
 * versions of the families a metric reads, so a citation refresh does not invalidate projects.
 */
@Component
class DataVersions {

    private final JdbcTemplate jdbc;

    DataVersions(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    void bump(String... families) {
        for (String f : families) {
            jdbc.update("UPDATE analytics_data_version SET version = version + 1, updated_at = now() WHERE family = ?", f);
        }
    }

    Map<String, Long> current() {
        Map<String, Long> out = new HashMap<>();
        jdbc.query("SELECT family, version FROM analytics_data_version", rs -> {
            out.put(rs.getString(1), rs.getLong(2));
        });
        return out;
    }

    Instant lastUpdate() {
        java.sql.Timestamp t = jdbc.queryForObject("SELECT max(updated_at) FROM analytics_data_version", java.sql.Timestamp.class);
        return t == null ? Instant.EPOCH : t.toInstant();
    }
}
