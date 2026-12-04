package net.rdlultra.analytics.internal;

import net.rdlultra.platform.InstitutionInfo;
import net.rdlultra.shared.domain.DomainException;
import net.rdlultra.shared.json.Json;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

import java.util.HashMap;
import java.util.Map;
import java.util.UUID;

/** Institution-level analytics settings (default sources, privacy threshold k ≥ 5, coverage limits). */
@Component
class AnalyticsSettings {

    /**
     * @param baseCurrency       currency of converted amounts (§2.9): TRY, or AZN for the AZ profile
     * @param institutionCountry ISO alpha-2 country of the institution (international vs national rules)
     */
    record Values(String citationSource, String quartileSource, int kThreshold, double fwciMinCoverage,
                  boolean officialProxyYear, int staleProfileDays, String baseCurrency, String institutionCountry) {
    }

    private final JdbcTemplate jdbc;
    private final InstitutionInfo institution;

    AnalyticsSettings(JdbcTemplate jdbc, InstitutionInfo institution) {
        this.jdbc = jdbc;
        this.institution = institution;
    }

    Values get() {
        Map<String, Object> m = new HashMap<>();
        jdbc.query("SELECT key, value::text FROM analytics_setting", rs -> {
            m.put(rs.getString(1), Json.read(rs.getString(2), Object.class));
        });
        return new Values(
                String.valueOf(m.getOrDefault("citationSource", "WOS")),
                String.valueOf(m.getOrDefault("quartileSource", "SJR")),
                Math.max(5, num(m.get("kThreshold"), 10).intValue()),
                num(m.get("fwciMinCoverage"), 0.5).doubleValue(),
                !Boolean.FALSE.equals(m.get("officialProxyYear")),
                num(m.get("staleProfileDays"), 365).intValue(),
                baseCurrency(m.get("baseCurrency")),
                country());
    }

    private String baseCurrency(Object configured) {
        if (configured instanceof String s && s.matches("^[A-Z]{3}$")) {
            return s;
        }
        return institution.current().map(i -> "AZ".equals(i.regionProfile()) ? "AZN" : "TRY").orElse("TRY");
    }

    private String country() {
        String c = institution.current().map(InstitutionInfo.Institution::countryCode).orElse(null);
        return c != null && c.matches("^[A-Za-z]{2}$") ? c.toUpperCase(java.util.Locale.ROOT) : "TR";
    }

    Map<String, Object> asMap() {
        Values v = get();
        Map<String, Object> m = new HashMap<>();
        m.put("citationSource", v.citationSource());
        m.put("quartileSource", v.quartileSource());
        m.put("kThreshold", v.kThreshold());
        m.put("fwciMinCoverage", v.fwciMinCoverage());
        m.put("officialProxyYear", v.officialProxyYear());
        m.put("staleProfileDays", v.staleProfileDays());
        m.put("baseCurrency", v.baseCurrency());
        m.put("institutionCountry", v.institutionCountry());
        return m;
    }

    /** Validated update; k may never go below 5 (istatistik.md §2.12). */
    void update(Map<String, Object> changes, UUID actor) {
        for (Map.Entry<String, Object> e : changes.entrySet()) {
            Object v = e.getValue();
            switch (e.getKey()) {
                case "citationSource" -> require(v instanceof String s && QuerySpec.CITATION_SOURCES.contains(s), e.getKey());
                case "quartileSource" -> require(v instanceof String s && QuerySpec.QUARTILE_SOURCES.contains(s), e.getKey());
                case "kThreshold" -> require(v instanceof Number n && n.intValue() >= 5 && n.intValue() <= 100, e.getKey());
                case "fwciMinCoverage" -> require(v instanceof Number n && n.doubleValue() >= 0.5 && n.doubleValue() <= 1, e.getKey());
                case "officialProxyYear" -> require(v instanceof Boolean, e.getKey());
                case "staleProfileDays" -> require(v instanceof Number n && n.intValue() >= 30, e.getKey());
                case "baseCurrency" -> require(v instanceof String s && s.matches("^[A-Z]{3}$"), e.getKey());
                default -> throw new DomainException.Invalid("unknown_setting", e.getKey());
            }
            jdbc.update("""
                    INSERT INTO analytics_setting (key, value, updated_at, updated_by) VALUES (?, ?::jsonb, now(), ?)
                    ON CONFLICT (key) DO UPDATE SET value = excluded.value, updated_at = now(), updated_by = excluded.updated_by""",
                    e.getKey(), Json.write(v), actor);
        }
    }

    private static void require(boolean ok, String key) {
        if (!ok) {
            throw new DomainException.Invalid("invalid_setting", key);
        }
    }

    private static Number num(Object o, Number def) {
        return o instanceof Number n ? n : def;
    }
}
