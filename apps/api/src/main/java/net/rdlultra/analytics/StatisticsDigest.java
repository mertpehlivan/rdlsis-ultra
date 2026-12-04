package net.rdlultra.analytics;

import net.rdlultra.shared.security.UltraPrincipal;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;
import java.util.Optional;

/**
 * Public API: key indicators for periodic statistics bulletins (docs/spec/istatistik-roller-panolar.md §6).
 * Computed through the query engine with the RECIPIENT's own grants and scope, exactly as if the recipient had
 * opened the dashboard (privileged atoms only count in MFA-verified sessions, so a mailing principal never
 * sees S2 data). Empty when the recipient has no statistics permission.
 */
public interface StatisticsDigest {

    Optional<Digest> digestFor(UltraPrincipal recipient, LocalDate asOf);

    /** One indicator: value in the current period and the comparison period (null when not permitted/available). */
    record Kpi(String code, String label, BigDecimal current, BigDecimal previous) {
    }

    /**
     * @param scopeLabel name of the recipient's scope (institution or units), in the recipient's language
     * @param period     human-readable period, e.g. "2026 (01.01–05.11) / 2025"
     */
    record Digest(String scopeLabel, String period, List<Kpi> kpis) {
    }
}
