package net.rdlultra.analytics.internal;

import net.rdlultra.analytics.internal.Metric.DataClass;
import net.rdlultra.analytics.internal.Metric.ValueUnit;
import net.rdlultra.shared.domain.DomainException;
import net.rdlultra.shared.domain.LocalizedText;

import java.math.BigDecimal;
import java.math.MathContext;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Function;

/** Builder and shared constants for metric declarations. */
final class Defs {

    static final List<String> WORK_DIMS = List.of("year", "unit", "title", "position", "type", "language", "oa", "index",
            "bestIndex", "quartile", "sdg", "venue", "person");
    static final Set<String> WORK_FILTERS = Set.of("year", "unit", "person", "type", "index", "language", "oa", "quartile",
            "sdg", "title", "position");
    static final List<String> STAFF_DIMS = List.of("year", "unit", "title", "position");
    static final Set<String> STAFF_FILTERS = Set.of("year", "unit", "title", "position");
    static final List<String> REC_DIMS = List.of("year", "unit", "type", "subType", "group", "funderClass", "scope",
            "office", "status", "role", "title", "sdg", "currency", "person");
    static final Set<String> REC_FILTERS = Set.of("year", "unit", "person", "recordType", "subType", "funderClass",
            "currency", "scope", "office", "group", "role", "sdg", "title", "grantor");
    static final Set<String> PUB = Set.of("pub");
    static final Set<String> PUB_CIT = Set.of("pub", "cit");
    static final Set<String> PUB_STAFF = Set.of("pub", "staff");
    static final Set<String> STAFF = Set.of("staff");
    static final Set<String> REC = Set.of("rec");
    static final Set<String> REC_STAFF = Set.of("rec", "staff");
    static final Set<String> DQ = Set.of("dq", "pub");

    private Defs() {
    }

    static Builder m(String code) {
        return new Builder(code);
    }

    static LocalizedText t(String tr, String en, String az) {
        return LocalizedText.of(tr, en, az);
    }

    /** A code-defined metric from its declaration and formula. */
    static Metric metric(Metric.Def def, Function<Ctx, Metric.Result> compute, Function<Ctx, Metric.Drill> drill) {
        return new Metric() {
            @Override
            public Def def() {
                return def;
            }

            @Override
            public Result compute(Ctx c) {
                return compute.apply(c);
            }

            @Override
            public Drill drill(Ctx c) {
                if (drill == null) {
                    return Metric.super.drill(c);
                }
                return drill.apply(c);
            }
        };
    }

    static final class Builder {
        private final String code;
        private Set<String> families = PUB;
        private DataClass cls = DataClass.S0;
        private boolean budget;
        private ValueUnit unit = ValueUnit.WORKS;
        private String set;
        private List<String> dims = List.of();
        private List<String> forced = List.of();
        private Set<String> filters = Set.of();
        private LocalizedText label;
        private LocalizedText description;
        private boolean drill;
        private String sensitive;
        private String coverage;

        Builder(String code) {
            this.code = code;
        }

        Builder fam(Set<String> f) {
            families = f;
            return this;
        }

        Builder cls(DataClass c) {
            cls = c;
            return this;
        }

        Builder budget() {
            budget = true;
            return this;
        }

        Builder unit(ValueUnit u) {
            unit = u;
            return this;
        }

        Builder set(String s) {
            set = s;
            return this;
        }

        Builder dims(List<String> d) {
            dims = d;
            return this;
        }

        Builder forced(String... d) {
            forced = List.of(d);
            return this;
        }

        Builder filters(Set<String> f) {
            filters = f;
            return this;
        }

        Builder label(String tr, String en, String az) {
            label = t(tr, en, az);
            return this;
        }

        Builder desc(String tr, String en, String az) {
            description = t(tr, en, az);
            return this;
        }

        Builder drill() {
            drill = true;
            return this;
        }

        Builder sensitive(String dim) {
            sensitive = dim;
            return this;
        }

        Builder coverage(String c) {
            coverage = c;
            return this;
        }

        Metric.Def build() {
            Set<String> allDims = new LinkedHashSet<>(dims);
            allDims.addAll(forced);
            return new Metric.Def(code, families, cls, budget, unit, set, List.copyOf(allDims), forced, filters, label,
                    description == null ? label : description, drill, sensitive, coverage);
        }
    }

    // ------------------------------------------------------------------ value helpers

    static long lng(Object o) {
        return o instanceof Number n ? n.longValue() : 0L;
    }

    static BigDecimal dec(Object o) {
        if (o == null) {
            return BigDecimal.ZERO;
        }
        return o instanceof BigDecimal b ? b : new BigDecimal(o.toString());
    }

    /** a / b with 6 significant decimals; null when the denominator is 0 (never a fake 0%). */
    static BigDecimal ratio(Object a, Object b) {
        BigDecimal den = dec(b);
        if (den.signum() == 0) {
            return null;
        }
        return dec(a).divide(den, new MathContext(12)).setScale(6, java.math.RoundingMode.HALF_UP);
    }

    /** Group rows by all keys except {@code exclude}. */
    static Map<List<Object>, List<Map<String, Object>>> groups(List<Map<String, Object>> rows, List<String> dims,
                                                             String exclude) {
        Map<List<Object>, List<Map<String, Object>>> out = new LinkedHashMap<>();
        for (Map<String, Object> r : rows) {
            List<Object> key = new ArrayList<>();
            for (String d : dims) {
                if (!d.equals(exclude)) {
                    key.add(r.get(d));
                }
            }
            out.computeIfAbsent(key, k -> new ArrayList<>()).add(r);
        }
        return out;
    }

    static void requireYearRange(Ctx c) {
        if (!c.f().hasYear()) {
            throw new DomainException.Invalid("year_range_required", "filters.year");
        }
    }

    static Map<String, Object> meta(Object... kv) {
        Map<String, Object> m = new LinkedHashMap<>();
        for (int i = 0; i < kv.length; i += 2) {
            if (kv[i + 1] != null) {
                m.put((String) kv[i], kv[i + 1]);
            }
        }
        return m;
    }
}
