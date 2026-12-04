package net.rdlultra.analytics;

import java.util.Map;

/**
 * Public API of the analytics module: maintenance of the derived read model
 * (docs/spec/istatistik.md §3.1, docs/spec/analytics-impl.md).
 */
public interface AnalyticsMaintenance {

    /** Recomputes every fact table from the domain tables. */
    void rebuildAll();

    /**
     * Recomputes facts into temporary tables and compares them with the live facts.
     *
     * @param repair re-project drifted aggregates
     */
    ReconcileReport reconcile(boolean repair);

    /** Rows that differ per fact table, and how many aggregates were re-projected. */
    record ReconcileReport(Map<String, Long> drift, long repaired) {

        public long totalDrift() {
            return drift.values().stream().mapToLong(Long::longValue).sum();
        }
    }
}
