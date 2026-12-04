package net.rdlultra.analytics.internal;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.stream.Collectors;

/**
 * SQL core of every work (publication) metric — the counting contract of istatistik.md §2.1–2.4
 * lives here and nowhere else.
 *
 * <pre>
 * fa = contributing author rows: eligible works (approved, not retracted, not removed at source),
 *      work-set rule (E1: author in period; E2: institution address; E3: career), scope (ltree &lt;@),
 *      filters; whole counting keeps only each author's primary membership row.
 * g  = (dimension values, work_id, share): one row per work per group. Whole counting counts rows of g
 *      (a work once per group, once at every aggregation level); fractional counting sums share =
 *      Σ 1/n × FTE share of the in-scope internal authors.
 * </pre>
 * Every card and its drill list are produced from the same fa/g statements (§2.11).
 */
final class WorkQueries {

    enum YearMode { PUB_YEAR, NONE, UNKNOWN_YEAR }

    /** Base population of a work metric. */
    record WorkScope(String base, boolean journalOnly, YearMode yearMode, boolean forceWhole) {

        static final WorkScope ELIGIBLE = new WorkScope("w.eligible", false, YearMode.PUB_YEAR, false);

        WorkScope journal() {
            return new WorkScope(base, true, yearMode, forceWhole);
        }

        WorkScope years(YearMode m) {
            return new WorkScope(base, journalOnly, m, forceWhole);
        }

        WorkScope whole() {
            return new WorkScope(base, journalOnly, yearMode, true);
        }
    }

    private WorkQueries() {
    }

    static boolean fractional(Ctx c, WorkScope ws) {
        return c.o().fractional() && !ws.forceWhole();
    }

    static String pathExpr(Ctx c) {
        boolean current = "current".equals(c.o().attribution());
        String set = c.o().set() == null ? "E1" : c.o().set();
        return switch (set) {
            case "E3" -> "a.cur_unit_path";
            case "E2" -> current ? "a.cur_unit_path" : "CASE WHEN a.in_period THEN a.unit_path END";
            default -> current ? "a.cur_unit_path" : "a.unit_path";
        };
    }

    /**
     * Work columns carried on every authorship row of f_work_author (V23): the {@code w} alias of the work core maps
     * them to the f_work column names, so scope conditions and filters written against {@code w.<column>} read one
     * table. A condition that needs another work column (e.g. the title) falls back to joining f_work.
     */
    static final List<String> CARRIED_WORK_COLUMNS = List.of("year", "pub_type", "journal_article", "language", "oa_status",
            "oa_open", "eligible", "retracted", "removed_at_source", "has_internal_author", "venue_key", "best_index",
            "author_count", "fwci", "citation_percentile", "sdgs", "e2", "address_known", "is_public", "keywords", "countries");

    /** Values a metric statement may carry from the work core into g ({@code g.x_<name>}): fa column {@code w_<name>}. */
    static final java.util.Set<String> CARRY = java.util.Set.of("year", "pub_type", "journal_article", "language", "oa_status",
            "oa_open", "venue_key", "best_index", "author_count", "fwci", "citation_percentile", "sdgs", "e2", "address_known",
            "is_public", "keywords", "countries", "cit", "win3", "ys", "quartile", "qx");

    private static final java.util.regex.Pattern W_REF = java.util.regex.Pattern.compile("\\bw\\.([a-z_][a-z0-9_]*)");
    private static final java.util.regex.Pattern W2_REF = java.util.regex.Pattern.compile("\\bw2\\.([a-z_][a-z0-9_]*)");
    private static final java.util.regex.Pattern G_CARRY = java.util.regex.Pattern.compile("\\bg\\.x_([a-z0-9_]+)");

    /** Column suffix of a citation / quartile source code (validated against the option sets before). */
    private static String suffix(String source) {
        if (!Sql.isCode(source)) {
            throw new IllegalArgumentException("source");
        }
        return source.toLowerCase(java.util.Locale.ROOT);
    }

    /** Citations of the selected source carried on the authorship row (NULL = the work is not in the source). */
    static String citationColumn(Ctx c) {
        if (!QuerySpec.CITATION_SOURCES.contains(c.o().citationSource())) {
            throw new IllegalArgumentException("citation source");
        }
        return "a.c_" + suffix(c.o().citationSource());
    }

    /** Quartile bucket of the selected quartile source from the carried columns (same rule as {@link #quartileExpr}). */
    static String carriedQuartile(Ctx c) {
        if (!QuerySpec.QUARTILE_SOURCES.contains(c.o().quartileSource())) {
            throw new IllegalArgumentException("quartile source");
        }
        String q = "a.q_" + suffix(c.o().quartileSource());
        String qx = "a.qx_" + suffix(c.o().quartileSource());
        String excluded = c.o().official()
                ? "((" + qx + " & 2) = 2" + (c.settings.officialProxyYear() ? "" : " OR (" + qx + " & 1) = 1") + ")" : "false";
        return "coalesce(CASE WHEN " + q + " IS NULL THEN NULL WHEN " + excluded + " THEN 'PROXY_EXCLUDED' ELSE " + q
                + " END, 'NOT_IN_SOURCE')";
    }

    static void fa(Sql s, Ctx c, WorkScope ws) {
        String path = pathExpr(c);
        String set = c.o().set() == null ? "E1" : c.o().set();
        boolean yearly = QuerySpec.YEARLY_SOURCES.contains(c.o().citationSource());
        String src = suffix(c.o().citationSource());
        Sql where = new Sql().add(" WHERE " + ws.base());
        switch (set) {
            case "E1" -> where.add(" AND a.in_period");
            case "E2" -> where.add(" AND w.e2");
            default -> {
            }
        }
        if (c.publicOnly) {
            where.add(" AND w.is_public");
        }
        if (ws.journalOnly()) {
            where.add(" AND w.journal_article");
        }
        var f = c.f();
        if (ws.yearMode() == YearMode.PUB_YEAR && f.hasYear()) {
            where.add(" AND w.year BETWEEN ? AND ?", f.yearFrom(), f.yearTo());
        } else if (ws.yearMode() == YearMode.UNKNOWN_YEAR) {
            where.add(" AND w.year IS NULL");
        }
        if (!f.types().isEmpty()) {
            where.in("w.pub_type", f.types());
        }
        if (!f.languages().isEmpty()) {
            where.in("coalesce(w.language, 'UNKNOWN')", f.languages());
        }
        if (!f.oa().isEmpty()) {
            where.in("coalesce(w.oa_status, 'UNKNOWN')", f.oa());
        }
        if (!f.indexes().isEmpty()) {
            where.add(" AND EXISTS (SELECT 1 FROM " + c.t("work_index") + " xi2 WHERE xi2.work_id = a.work_id");
            where.in("xi2.index_code", f.indexes());
            where.add(")");
        }
        if (!f.quartiles().isEmpty()) {
            where.in(carriedQuartile(c), f.quartiles());
        }
        if (!f.sdgs().isEmpty()) {
            where.add(" AND w.sdgs && ARRAY[" + f.sdgs().stream().map(String::valueOf).collect(Collectors.joining(","))
                    + "]::smallint[]");
        }
        if (!f.titles().isEmpty()) {
            where.in("coalesce(a.title_code, 'NONE')", f.titles());
        }
        if (!f.positions().isEmpty()) {
            where.in("coalesce(a.staff_position, 'NONE')", f.positions());
        }
        if (f.person() != null) {
            where.add(" AND a.person_id = ?", f.person());
        }
        where.add(c.scope.condition(path));
        if (!fractional(c, ws)) {
            where.add(" AND a.is_primary");
        }
        // the work columns the conditions need: carried on the authorship row, or (rarely) the f_work row
        java.util.Set<String> used = new java.util.HashSet<>();
        var m = W_REF.matcher(where.toString());
        while (m.find()) {
            used.add(m.group(1));
        }
        used.remove("work_id");
        String from;
        if (CARRIED_WORK_COLUMNS.containsAll(used)) {
            StringBuilder w = new StringBuilder("(SELECT a.work_id");
            for (String col : CARRIED_WORK_COLUMNS) {
                w.append(", a.w_").append(col).append(" AS ").append(col);
            }
            from = c.t("work_author") + " a CROSS JOIN LATERAL " + w + ") w";
        } else {
            from = c.t("work_author") + " a JOIN " + c.t("work") + " w ON w.work_id = a.work_id";
        }
        s.add("fa AS (SELECT a.work_id, a.person_id, " + path + " AS path, a.is_primary, "
                + "(a.author_share * a.fte_share) AS share, a.title_code, a.staff_position, a.is_first, a.is_last, "
                + "a.is_corresponding, a.w_year, a.w_pub_type, a.w_language, a.w_oa_status, a.w_venue_key, a.w_best_index, "
                + "a.w_sdgs, a.w_keywords, a.w_countries, a.w_journal_article, a.w_oa_open, a.w_author_count, a.w_fwci, "
                + "a.w_citation_percentile, a.w_e2, a.w_address_known, a.w_is_public, "
                + citationColumn(c) + " AS w_cit, "
                + (yearly ? "a.win3_" + src : "NULL::int") + " AS w_win3, "
                + (yearly ? "a.ys_" + src : "false") + " AS w_ys, "
                + carriedQuartile(c) + " AS w_quartile, a.qx_" + suffix(c.o().quartileSource()) + " AS w_qx"
                + " FROM " + from);
        s.add(where.toString(), where.params());
        s.add(")");
    }

    static String quartileExpr(Ctx c, String alias) {
        String src = Sql.code(c.o().quartileSource());
        String excluded = c.o().official()
                ? "(xq.future_proxy" + (c.settings.officialProxyYear() ? "" : " OR xq.proxy_year") + ")" : "false";
        return "coalesce((SELECT CASE WHEN " + excluded + " THEN 'PROXY_EXCLUDED' ELSE xq.quartile END FROM "
                + c.t("work_quartile") + " xq WHERE xq.work_id = " + alias + ".work_id AND xq.source = " + src
                + "), 'NOT_IN_SOURCE')";
    }

    /** Bucket of a path below the scope parent: child unit label, DIRECT (attached to the parent) or UNASSIGNED. */
    static String unitBucket(Ctx.Scope scope, String p) {
        if (scope.parentPath() != null) {
            int level = scope.parentPath().split("\\.").length;
            return "CASE WHEN " + p + " IS NULL THEN 'UNASSIGNED' WHEN nlevel(" + p + ") = " + level
                    + " THEN 'DIRECT' ELSE ltree2text(subpath(" + p + ", " + level + ", 1)) END";
        }
        StringBuilder b = new StringBuilder("CASE");
        for (String r : scope.paths()) {
            String label = r.substring(r.lastIndexOf('.') + 1);
            b.append(" WHEN ").append(p).append(" <@ ").append(Sql.ltree(r)).append(" THEN ").append(Sql.code(label));
        }
        return b.append(" ELSE 'UNASSIGNED' END").toString();
    }

    private record DimSql(String expr, String join) {
    }

    private static DimSql dim(Ctx c, String d) {
        return switch (d) {
            case "year" -> new DimSql("w.year::int", "");
            case "type" -> new DimSql("w.pub_type", "");
            case "language" -> new DimSql("coalesce(w.language, 'UNKNOWN')", "");
            case "oa" -> new DimSql("coalesce(w.oa_status, 'UNKNOWN')", "");
            case "venue" -> new DimSql("coalesce(w.venue_key, 'UNKNOWN')", "");
            case "title" -> new DimSql("coalesce(fa.title_code, 'NONE')", "");
            case "position" -> new DimSql("coalesce(fa.staff_position, 'NONE')", "");
            case "person" -> new DimSql("fa.person_id::text", "");
            case "unit" -> new DimSql(unitBucket(c.scope, "fa.path"), "");
            case "index" -> new DimSql("coalesce(xi.index_code, 'NONE')",
                    " LEFT JOIN " + c.t("work_index") + " xi ON xi.work_id = fa.work_id");
            case "bestIndex" -> new DimSql("coalesce(w.best_index, 'NONE')", "");
            case "quartile" -> new DimSql("fa.w_quartile", "");
            case "sdg" -> new DimSql("coalesce(xs.v::text, 'NONE')", " LEFT JOIN LATERAL unnest(w.sdgs) AS xs(v) ON true");
            case "keyword" -> new DimSql("coalesce(xk.v, 'NONE')", " LEFT JOIN LATERAL unnest(w.keywords) AS xk(v) ON true");
            case "country" -> new DimSql("coalesce(xc.v, 'UNKNOWN')", " LEFT JOIN LATERAL unnest(w.countries) AS xc(v) ON true");
            default -> throw new IllegalArgumentException("dimension " + d);
        };
    }

    static void g(Sql s, Ctx c, List<String> dims) {
        g(s, c, dims, java.util.Set.of(), c.o().fractional());
    }

    static void g(Sql s, Ctx c, List<String> dims, java.util.Collection<String> carry) {
        g(s, c, dims, carry, c.o().fractional());
    }

    /**
     * g = (dimension values, work_id, share) per group; {@code carry} adds per-work values of the work core as
     * {@code g.x_<name>} (one value per work, so any_value is exact) — metric statements then need no join to the work,
     * citation or quartile facts (§6.4). {@code share} = false (whole counting) leaves g.share NULL: the numeric sum of
     * the author shares is the most expensive part of the grouping and whole counting never reads it.
     */
    static void g(Sql s, Ctx c, List<String> dims, java.util.Collection<String> carry, boolean share) {
        StringBuilder sel = new StringBuilder();
        StringBuilder joins = new StringBuilder();
        for (int i = 0; i < dims.size(); i++) {
            DimSql d = dim(c, dims.get(i));
            sel.append(d.expr()).append(" AS d").append(i).append(", ");
            joins.append(d.join());
        }
        StringBuilder carried = new StringBuilder();
        for (String x : new java.util.TreeSet<>(carry)) {
            if (!CARRY.contains(x)) {
                throw new IllegalArgumentException("carry " + x);
            }
            carried.append(", any_value(fa.w_").append(x).append(") AS x_").append(x);
        }
        // the work columns the dimensions need travel with fa (no second join of the work facts; §6.4)
        s.add(", g AS (SELECT " + sel + "fa.work_id, " + (share ? "sum(fa.share)" : "NULL::numeric") + " AS share" + carried + " FROM fa CROSS JOIN LATERAL (SELECT fa.work_id, "
                + "fa.w_year AS year, fa.w_pub_type AS pub_type, fa.w_language AS language, fa.w_oa_status AS oa_status, "
                + "fa.w_venue_key AS venue_key, fa.w_best_index AS best_index, fa.w_sdgs AS sdgs, fa.w_keywords AS keywords, "
                + "fa.w_countries AS countries) w" + joins + " GROUP BY " + positions(dims.size() + 1) + ")");
    }

    /** Columns of the standard work join ({@code w2}) that g can carry instead of joining f_work. */
    private static final java.util.Set<String> W2_CARRIED = java.util.Set.of("work_id", "year", "pub_type", "journal_article",
            "language", "oa_status", "oa_open", "venue_key", "best_index", "author_count", "fwci", "citation_percentile", "sdgs",
            "e2", "address_known", "is_public", "keywords", "countries");

    /**
     * Join replacing {@code LEFT JOIN work_citation cc ON cc.work_id = g.work_id AND cc.source = <selected source>}:
     * {@code cc.work_id} is NULL when the work is not in the source, {@code cc.citations} its citation count.
     */
    static String citationJoin(String alias) {
        return " CROSS JOIN LATERAL (SELECT CASE WHEN g.x_cit IS NOT NULL THEN g.work_id END AS work_id, g.x_cit AS citations) "
                + alias;
    }

    /**
     * Aggregates g per group: {@code select} uses g (work_id, share) and {@code join} may add e.g. the work
     * row (alias w2) or citations (alias c). Rows carry the dimension names as keys. The standard work join
     * ({@code JOIN work w2 ON w2.work_id = g.work_id}) is replaced by carried values when every w2 column used is
     * carried; {@code g.x_<name>} references are carried into g.
     */
    static List<Map<String, Object>> aggregate(Ctx c, WorkScope ws, List<String> dims, String select, String join) {
        String j = join;
        String stdW2 = " JOIN " + c.t("work") + " w2 ON w2.work_id = g.work_id";
        if (join.equals(stdW2)) {
            java.util.Set<String> used = new java.util.TreeSet<>();
            var m = W2_REF.matcher(select);
            while (m.find()) {
                used.add(m.group(1));
            }
            if (W2_CARRIED.containsAll(used)) {
                used.remove("work_id");
                StringBuilder lat = new StringBuilder(" CROSS JOIN LATERAL (SELECT g.work_id");
                for (String col : used) {
                    lat.append(", g.x_").append(col).append(" AS ").append(col);
                }
                j = lat.append(") w2").toString();
            }
        }
        java.util.Set<String> carry = new java.util.TreeSet<>();
        var gm = G_CARRY.matcher(select + " " + j);
        while (gm.find()) {
            carry.add(gm.group(1));
        }
        Sql s = new Sql().add("WITH ");
        fa(s, c, ws);
        g(s, c, dims, carry, fractional(c, ws));
        StringBuilder dsel = new StringBuilder();
        for (int i = 0; i < dims.size(); i++) {
            dsel.append("g.d").append(i).append(", ");
        }
        s.add(" SELECT " + dsel + select + " FROM g" + j);
        if (!dims.isEmpty()) {
            s.add(" GROUP BY " + positions(dims.size()) + " ORDER BY " + positions(dims.size()));
        }
        return rename(c.jdbc.queryForList(s.toString(), s.params()), dims);
    }

    static List<Map<String, Object>> rename(List<Map<String, Object>> rows, List<String> dims) {
        List<Map<String, Object>> out = new ArrayList<>(rows.size());
        for (Map<String, Object> r : rows) {
            Map<String, Object> m = new LinkedHashMap<>();
            for (int i = 0; i < dims.size(); i++) {
                m.put(dims.get(i), r.get("d" + i));
            }
            r.forEach((k, v) -> {
                if (!k.matches("d\\d+")) {
                    m.put(k, v);
                }
            });
            out.add(m);
        }
        return out;
    }

    /** The exact work set behind a card (no grouping): rows sorted by {@code order}, paged. */
    static Metric.Drill drill(Ctx c, WorkScope ws, String extraSelect, String extraJoin, String valueKey, String order,
                              boolean named) {
        Sql base = new Sql().add("WITH ");
        fa(base, c, ws);
        g(base, c, List.of(), java.util.Set.of(), fractional(c, ws));
        Long total = c.jdbc.queryForObject(base + " SELECT count(*) FROM g", Long.class, base.params());
        Sql s = new Sql().add(base.toString(), base.params());
        s.add(" SELECT g.work_id, g.share, w.public_id, w.title, w.year, w.pub_type, w.venue_name" + extraSelect
                + " FROM g JOIN " + c.t("work") + " w ON w.work_id = g.work_id" + extraJoin
                + " ORDER BY " + order + " LIMIT ? OFFSET ?", c.q.size(), c.q.page() * c.q.size());
        List<Map<String, Object>> rows = c.jdbc.queryForList(s.toString(), s.params());
        if (named && !rows.isEmpty()) {
            Map<UUID, String> authors = new HashMap<>();
            List<UUID> ids = rows.stream().map(r -> (UUID) r.get("work_id")).toList();
            c.jdbc.query("SELECT a.work_id, string_agg(DISTINCT btrim(p.given_name || ' ' || p.family_name), '; ') "
                            + "FROM " + c.t("work_author") + " a JOIN person p ON p.id = a.person_id "
                            + "WHERE a.work_id = ANY(?::uuid[]) GROUP BY a.work_id",
                    rs -> {
                        authors.put(rs.getObject(1, UUID.class), rs.getString(2));
                    }, Projector.array(ids));
            rows.forEach(r -> r.put("internalAuthors", authors.get((UUID) r.get("work_id"))));
        }
        if (!fractional(c, ws)) {
            rows.forEach(r -> r.remove("share"));
        }
        return new Metric.Drill(rows, total == null ? 0 : total, valueKey);
    }

    static String positions(int n) {
        StringBuilder b = new StringBuilder();
        for (int i = 1; i <= n; i++) {
            b.append(i == 1 ? "" : ", ").append(i);
        }
        return b.toString();
    }
}
