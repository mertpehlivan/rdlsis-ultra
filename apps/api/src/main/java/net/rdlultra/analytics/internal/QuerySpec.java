package net.rdlultra.analytics.internal;

import net.rdlultra.shared.domain.DomainException;

import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.UUID;

/**
 * Parsed and validated analytics query (istatistik.md §3.3). Filter and option keys are a closed
 * whitelist; values are type-checked. Nothing in here can widen the caller's scope: the unit
 * filter is only a request that the engine intersects with the session's grants.
 */
record QuerySpec(String metric, Filters filters, List<String> groupBy, Options options, int page, int size) {

    static final Set<String> FILTER_KEYS = Set.of("year", "unit", "person", "type", "index", "language", "oa", "quartile",
            "sdg", "title", "position", "recordType", "subType", "funderClass", "currency", "semester", "academicYear",
            "scope", "office", "group", "role", "grantor");
    static final Set<String> OPTION_KEYS = Set.of("counting", "set", "citationSource", "quartileSource", "attribution",
            "period", "institutionReference", "limit", "official", "format", "includeRows");
    static final Set<String> CITATION_SOURCES = Set.of("WOS", "WOS_ALL", "SCOPUS", "OPENALEX", "TRDIZIN", "SCHOLAR");
    static final Set<String> YEARLY_SOURCES = Set.of("WOS", "OPENALEX");
    static final Set<String> QUARTILE_SOURCES = Set.of("SJR", "JCR", "SCOPUS_CITESCORE");

    record Filters(Integer yearFrom, Integer yearTo, UUID unit, UUID person, List<String> types, List<String> indexes,
                   List<String> languages, List<String> oa, List<String> quartiles, List<Integer> sdgs,
                   List<String> titles, List<String> positions, List<String> recordTypes, List<String> subTypes,
                   List<String> funderClasses, List<String> currencies, List<String> semesters, String academicYear,
                   List<String> scopes, List<String> offices, List<String> groups, List<String> roles,
                   List<String> grantors) {

        boolean hasYear() {
            return yearFrom != null;
        }

        Filters withUnit(UUID u) {
            return new Filters(yearFrom, yearTo, u, person, types, indexes, languages, oa, quartiles, sdgs, titles,
                    positions, recordTypes, subTypes, funderClasses, currencies, semesters, academicYear, scopes, offices,
                    groups, roles, grantors);
        }

        Filters withPerson(UUID p) {
            return new Filters(yearFrom, yearTo, unit, p, types, indexes, languages, oa, quartiles, sdgs, titles,
                    positions, recordTypes, subTypes, funderClasses, currencies, semesters, academicYear, scopes, offices,
                    groups, roles, grantors);
        }

        Filters withYears(Integer from, Integer to) {
            return new Filters(from, to, unit, person, types, indexes, languages, oa, quartiles, sdgs, titles,
                    positions, recordTypes, subTypes, funderClasses, currencies, semesters, academicYear, scopes, offices,
                    groups, roles, grantors);
        }

        Filters withIndexes(List<String> idx) {
            return new Filters(yearFrom, yearTo, unit, person, types, idx, languages, oa, quartiles, sdgs, titles,
                    positions, recordTypes, subTypes, funderClasses, currencies, semesters, academicYear, scopes, offices,
                    groups, roles, grantors);
        }

        static Filters none() {
            return new Filters(null, null, null, null, List.of(), List.of(), List.of(), List.of(), List.of(), List.of(),
                    List.of(), List.of(), List.of(), List.of(), List.of(), List.of(), List.of(), null, List.of(), List.of(),
                    List.of(), List.of(), List.of());
        }

        /** Canonical, order-independent form used in cache keys and export definitions. */
        Map<String, Object> canonical() {
            Map<String, Object> m = new TreeMap<>();
            if (yearFrom != null) {
                m.put("year", List.of(yearFrom, yearTo));
            }
            put(m, "unit", unit);
            put(m, "person", person);
            put(m, "type", types);
            put(m, "index", indexes);
            put(m, "language", languages);
            put(m, "oa", oa);
            put(m, "quartile", quartiles);
            put(m, "sdg", sdgs);
            put(m, "title", titles);
            put(m, "position", positions);
            put(m, "recordType", recordTypes);
            put(m, "subType", subTypes);
            put(m, "funderClass", funderClasses);
            put(m, "currency", currencies);
            put(m, "semester", semesters);
            put(m, "academicYear", academicYear);
            put(m, "scope", scopes);
            put(m, "office", offices);
            put(m, "group", groups);
            put(m, "role", roles);
            put(m, "grantor", grantors);
            return m;
        }

        private static void put(Map<String, Object> m, String k, Object v) {
            if (v == null || (v instanceof Collection<?> c && c.isEmpty())) {
                return;
            }
            m.put(k, v instanceof Collection<?> c ? c.stream().map(String::valueOf).sorted().toList() : String.valueOf(v));
        }
    }

    record Options(String counting, String set, String citationSource, String quartileSource, String attribution,
                   String period, boolean institutionReference, Integer limit, boolean official, String format,
                   boolean includeRows) {

        boolean fractional() {
            return "fractional".equals(counting);
        }

        Map<String, Object> canonical() {
            Map<String, Object> m = new TreeMap<>();
            m.put("counting", counting);
            m.put("set", set);
            m.put("citationSource", citationSource);
            m.put("quartileSource", quartileSource);
            m.put("attribution", attribution);
            if (period != null) {
                m.put("period", period);
            }
            if (limit != null) {
                m.put("limit", limit);
            }
            m.put("official", official);
            return m;
        }

        Options withSet(String s) {
            return new Options(counting, s, citationSource, quartileSource, attribution, period, institutionReference, limit,
                    official, format, includeRows);
        }

        Options withCounting(String c) {
            return new Options(c, set, citationSource, quartileSource, attribution, period, institutionReference, limit,
                    official, format, includeRows);
        }
    }

    // ------------------------------------------------------------------ parsing

    static QuerySpec parse(String metric, Map<String, Object> filters, List<String> groupBy, Map<String, Object> options,
                           Integer page, Integer size, AnalyticsSettings.Values settings) {
        if (metric == null || !Sql.isCode(metric)) {
            throw new DomainException.Invalid("invalid_metric", "metric");
        }
        Map<String, Object> f = filters == null ? Map.of() : filters;
        Map<String, Object> o = options == null ? Map.of() : options;
        for (String k : f.keySet()) {
            if (!FILTER_KEYS.contains(k)) {
                throw new DomainException.Invalid("unknown_filter", k);
            }
        }
        for (String k : o.keySet()) {
            if (!OPTION_KEYS.contains(k)) {
                throw new DomainException.Invalid("unknown_option", k);
            }
        }
        Integer yf = null;
        Integer yt = null;
        Object y = f.get("year");
        if (y instanceof Number n) {
            yf = year(n);
            yt = yf;
        } else if (y instanceof List<?> l && !l.isEmpty()) {
            yf = year(l.get(0));
            yt = l.size() > 1 && l.get(1) != null ? year(l.get(1)) : yf;
        } else if (y instanceof Map<?, ?> m) {
            yf = year(m.get("from"));
            yt = m.get("to") == null ? yf : year(m.get("to"));
        } else if (y != null) {
            throw new DomainException.Invalid("invalid_filter", "year");
        }
        if (yf != null && yt < yf) {
            throw new DomainException.Invalid("invalid_filter", "year range");
        }
        Filters parsed = new Filters(yf, yt, uuid(f.get("unit"), "unit"), uuid(f.get("person"), "person"),
                codes(f.get("type"), "type"), codes(f.get("index"), "index"), codes(f.get("language"), "language"),
                codes(f.get("oa"), "oa"), quartiles(f.get("quartile")), sdgs(f.get("sdg")), codes(f.get("title"), "title"),
                codes(f.get("position"), "position"), codes(f.get("recordType"), "recordType"),
                codes(f.get("subType"), "subType"), codes(f.get("funderClass"), "funderClass"),
                currencies(f.get("currency")), codes(f.get("semester"), "semester"), academicYear(f.get("academicYear")),
                codes(f.get("scope"), "scope"), codes(f.get("office"), "office"), codes(f.get("group"), "group"),
                codes(f.get("role"), "role"), codes(f.get("grantor"), "grantor"));

        String counting = str(o.get("counting"), "whole");
        if (!Set.of("whole", "fractional").contains(counting)) {
            throw new DomainException.Invalid("invalid_option", "counting");
        }
        String set = str(o.get("set"), null);
        if (set != null && !Set.of("E1", "E2", "E3").contains(set)) {
            throw new DomainException.Invalid("invalid_option", "set");
        }
        String cs = str(o.get("citationSource"), settings.citationSource());
        if (!CITATION_SOURCES.contains(cs)) {
            throw new DomainException.Invalid("invalid_option", "citationSource");
        }
        String qs = str(o.get("quartileSource"), settings.quartileSource());
        if (!QUARTILE_SOURCES.contains(qs)) {
            throw new DomainException.Invalid("invalid_option", "quartileSource");
        }
        String attribution = str(o.get("attribution"), "period");
        if (!Set.of("period", "current").contains(attribution)) {
            throw new DomainException.Invalid("invalid_option", "attribution");
        }
        String period = str(o.get("period"), null);
        if (period != null && !Sql.isCode(period)) {
            throw new DomainException.Invalid("invalid_option", "period");
        }
        Integer limit = null;
        if (o.get("limit") instanceof Number n) {
            limit = Math.max(1, Math.min(1000, n.intValue()));
        }
        String format = str(o.get("format"), "xlsx");
        if (!Set.of("csv", "xlsx").contains(format)) {
            throw new DomainException.Invalid("invalid_option", "format");
        }
        Options opts = new Options(counting, set, cs, qs, attribution, period,
                Boolean.TRUE.equals(o.get("institutionReference")), limit, Boolean.TRUE.equals(o.get("official")),
                format, Boolean.TRUE.equals(o.get("includeRows")));

        List<String> dims = new ArrayList<>();
        if (groupBy != null) {
            for (String g : groupBy) {
                if (g == null || !Sql.isCode(g)) {
                    throw new DomainException.Invalid("invalid_group_by", String.valueOf(g));
                }
                if (!dims.contains(g)) {
                    dims.add(g);
                }
            }
        }
        if (dims.size() > 3) {
            throw new DomainException.Invalid("invalid_group_by", "at most 3 dimensions");
        }
        int p = page == null ? 0 : Math.max(0, page);
        int s = size == null ? 50 : Math.max(1, Math.min(500, size));
        return new QuerySpec(metric, parsed, List.copyOf(dims), opts, p, s);
    }

    Map<String, Object> canonical() {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("metric", metric);
        m.put("filters", filters.canonical());
        m.put("groupBy", groupBy);
        m.put("options", options.canonical());
        return m;
    }

    private static int year(Object o) {
        if (o instanceof Number n && n.intValue() >= 1900 && n.intValue() <= 2200) {
            return n.intValue();
        }
        if (o instanceof String s && s.matches("^\\d{4}$")) {
            return Integer.parseInt(s);
        }
        throw new DomainException.Invalid("invalid_filter", "year");
    }

    private static UUID uuid(Object o, String key) {
        if (o == null) {
            return null;
        }
        try {
            return UUID.fromString(String.valueOf(o));
        } catch (IllegalArgumentException e) {
            throw new DomainException.Invalid("invalid_filter", key);
        }
    }

    private static List<String> codes(Object o, String key) {
        if (o == null) {
            return List.of();
        }
        List<?> raw = o instanceof List<?> l ? l : List.of(o);
        List<String> out = new ArrayList<>();
        for (Object v : raw) {
            String s = String.valueOf(v);
            if (!Sql.isCode(s)) {
                throw new DomainException.Invalid("invalid_filter", key);
            }
            out.add(s);
        }
        if (out.size() > 200) {
            throw new DomainException.Invalid("invalid_filter", key);
        }
        return List.copyOf(out);
    }

    private static List<String> quartiles(Object o) {
        List<String> q = codes(o, "quartile");
        for (String s : q) {
            if (!Set.of("Q1", "Q2", "Q3", "Q4", "NONE", "UNCLASSIFIED", "NOT_IN_SOURCE", "PROXY_EXCLUDED").contains(s)) {
                throw new DomainException.Invalid("invalid_filter", "quartile");
            }
        }
        return q;
    }

    private static List<Integer> sdgs(Object o) {
        if (o == null) {
            return List.of();
        }
        List<?> raw = o instanceof List<?> l ? l : List.of(o);
        List<Integer> out = new ArrayList<>();
        for (Object v : raw) {
            int n;
            try {
                n = v instanceof Number num ? num.intValue() : Integer.parseInt(String.valueOf(v));
            } catch (NumberFormatException e) {
                throw new DomainException.Invalid("invalid_filter", "sdg");
            }
            if (n < 1 || n > 17) {
                throw new DomainException.Invalid("invalid_filter", "sdg");
            }
            out.add(n);
        }
        return List.copyOf(out);
    }

    private static List<String> currencies(Object o) {
        List<String> c = codes(o, "currency");
        for (String s : c) {
            if (!s.matches("^[A-Z]{3}$")) {
                throw new DomainException.Invalid("invalid_filter", "currency");
            }
        }
        return c;
    }

    private static String academicYear(Object o) {
        if (o == null) {
            return null;
        }
        String s = String.valueOf(o);
        if (!s.matches("^\\d{4}-\\d{4}$")) {
            throw new DomainException.Invalid("invalid_filter", "academicYear");
        }
        return s;
    }

    private static String str(Object o, String def) {
        return o == null ? def : String.valueOf(o);
    }
}
