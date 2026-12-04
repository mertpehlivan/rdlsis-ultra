package net.rdlultra.analytics.internal;

import net.rdlultra.shared.domain.DomainException;
import net.rdlultra.shared.domain.LocalizedText;

import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * A metric of the registry (istatistik.md §3.2). The formula is code (testable, no SQL from
 * clients); presentation metadata is seeded from {@link Def} and editable by administrators.
 */
interface Metric {

    enum DataClass { S0, S1, S2, S3 }

    enum ValueUnit { WORKS, PERSONS, CITATIONS, MONEY, RATIO, RECORDS, HOURS, INDEX, MIXED }

    /**
     * Declaration of a metric.
     *
     * @param families  data-version families the metric reads (cache key)
     * @param budget    needs stats.class.s1.budget in addition to S1
     * @param set       work set E1/E2/E3 (null = not a work metric)
     * @param dims      whitelisted groupBy dimensions
     * @param forced    dimensions always applied
     * @param filters   whitelisted filter keys (others are rejected for this metric)
     * @param sensitive S2 dimension subject to k-suppression (null = none)
     * @param coverage  what the metric depends on being known (shown with the coverage ratio)
     */
    record Def(String code, Set<String> families, DataClass cls, boolean budget, ValueUnit unit, String set,
               List<String> dims, List<String> forced, Set<String> filters, LocalizedText label,
               LocalizedText description, boolean drill, String sensitive, String coverage) {
    }

    record Result(List<Map<String, Object>> rows, Map<String, Object> meta) {
    }

    record Drill(List<Map<String, Object>> rows, long total, String valueKey) {
    }

    Def def();

    Result compute(Ctx c);

    default Drill drill(Ctx c) {
        throw new DomainException.Invalid("drill_not_supported", def().code());
    }
}
