package net.rdlultra.analytics.internal;

import net.rdlultra.access.Permission;
import net.rdlultra.analytics.internal.Metric.DataClass;
import net.rdlultra.audit.AuditEntry;
import net.rdlultra.audit.AuditLog;
import net.rdlultra.shared.domain.DomainException;
import net.rdlultra.shared.json.Json;
import net.rdlultra.shared.security.UltraPrincipal;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

import java.time.Clock;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.UUID;

/**
 * The single entry point of every statistic (istatistik.md §3.3). Scope comes from the session, not
 * from the request; client filters can only narrow it. Data class, named level, out-of-scope
 * comparison (K21) and S2 suppression are enforced here, before and after the metric formula runs.
 */
@Service
class QueryEngine {

    enum Mode { QUERY, DRILL, EXPORT }

    /** Client request (same object for query, drill and export). */
    record Request(String metric, Map<String, Object> filters, List<String> groupBy, Map<String, Object> options,
                   Integer page, Integer size) {
    }

    /** A request after validation and enforcement. */
    record Prepared(Metric metric, QuerySpec spec, StatsAccess.Caller caller, Ctx ctx, boolean outOfScope,
                    MetricRegistry.Meta meta, String period) {
    }

    private final MetricRegistry registry;
    private final AnalyticsSettings settings;
    private final StatsAccess access;
    private final DataVersions versions;
    private final Labeler labeler;
    private final ResultCache cache;
    private final AuditLog audit;
    private final JdbcTemplate jdbc;
    private final Clock clock;
    private final org.springframework.transaction.support.TransactionTemplate tx;
    private final String workMem;
    private final boolean jit;

    QueryEngine(MetricRegistry registry, AnalyticsSettings settings, StatsAccess access, DataVersions versions,
                Labeler labeler, ResultCache cache, AuditLog audit, JdbcTemplate jdbc, Clock clock,
                org.springframework.transaction.PlatformTransactionManager transactions,
                @org.springframework.beans.factory.annotation.Value("${app.analytics.query-work-mem:64MB}") String workMem,
                @org.springframework.beans.factory.annotation.Value("${app.analytics.query-jit:false}") boolean jit) {
        if (!workMem.matches("^[1-9][0-9]{0,5}(kB|MB|GB)$")) {
            throw new IllegalArgumentException("app.analytics.query-work-mem: " + workMem);
        }
        this.tx = new org.springframework.transaction.support.TransactionTemplate(transactions);
        this.tx.setReadOnly(true);
        this.workMem = workMem;
        this.jit = jit;
        this.registry = registry;
        this.settings = settings;
        this.access = access;
        this.versions = versions;
        this.labeler = labeler;
        this.cache = cache;
        this.audit = audit;
        this.jdbc = jdbc;
        this.clock = clock;
    }

    // ------------------------------------------------------------------ enforcement

    static boolean classAllowedSomewhere(StatsAccess.Caller caller, Metric.Def def) {
        return switch (def.cls()) {
            case S0 -> caller.has(Permission.STATS_VIEW);
            case S1 -> caller.has(Permission.STATS_CLASS_S1) && (!def.budget() || caller.has(Permission.STATS_BUDGET));
            case S2 -> caller.has(Permission.STATS_CLASS_S2);
            case S3 -> false;
        };
    }

    Prepared prepare(UltraPrincipal principal, Request req, Mode mode) {
        AnalyticsSettings.Values s = settings.get();
        QuerySpec spec = QuerySpec.parse(req.metric(), req.filters(), req.groupBy(), req.options(), req.page(), req.size(), s);
        Metric metric = registry.require(spec.metric());
        Metric.Def def = metric.def();
        for (String g : spec.groupBy()) {
            if (!def.dims().contains(g)) {
                throw new DomainException.Invalid("dimension_not_allowed", g);
            }
        }
        for (String f : spec.filters().canonical().keySet()) {
            if (!def.filters().contains(f)) {
                throw new DomainException.Invalid("filter_not_allowed", f);
            }
        }
        if (def.set() != null && spec.options().set() == null) {
            spec = new QuerySpec(spec.metric(), spec.filters(), spec.groupBy(), spec.options().withSet(def.set()), spec.page(),
                    spec.size());
        }
        StatsAccess.Caller caller = access.resolve(principal);
        if (!caller.has(Permission.STATS_VIEW)) {
            throw new DomainException.Forbidden("stats_not_permitted", "No statistics permission");
        }
        if (def.cls() == DataClass.S3) {
            throw new DomainException.Forbidden("individual_evaluation", "S3 data is only shown to the person");
        }
        boolean personDim = spec.groupBy().contains("person") || def.forced().contains("person");
        boolean personFilter = spec.filters().person() != null;

        Ctx.Scope scope;
        boolean outOfScope = false;
        UUID unit = spec.filters().unit();
        if (unit != null) {
            String path = access.requirePath(unit);
            if (caller.covers(Permission.STATS_VIEW, path)) {
                scope = new Ctx.Scope(false, List.of(path), path, false, false);
            } else if (def.cls() == DataClass.S0 && caller.has(Permission.STATS_COMPARE_OUT_OF_SCOPE) && mode == Mode.QUERY
                    && !personDim && !personFilter) {
                scope = new Ctx.Scope(false, List.of(path), path, true, false);
                outOfScope = true;
            } else {
                throw new DomainException.Forbidden("out_of_scope", "The unit is outside the caller's statistics scope");
            }
        } else if (caller.institutionWide(Permission.STATS_VIEW)) {
            scope = new Ctx.Scope(true, List.of(), caller.rootPath(), false, false);
        } else {
            List<String> roots = caller.viewRoots();
            scope = new Ctx.Scope(false, roots, roots.size() == 1 ? roots.getFirst() : null, false, false);
        }
        if (def.cls() == DataClass.S1 && !caller.coversScope(Permission.STATS_CLASS_S1, scope)) {
            throw new DomainException.Forbidden("class_s1_required", def.code());
        }
        if (def.budget() && !caller.coversScope(Permission.STATS_BUDGET, scope)) {
            throw new DomainException.Forbidden("budget_class_required", def.code());
        }
        if (def.cls() == DataClass.S2 && (!caller.coversScope(Permission.STATS_CLASS_S2, scope) || personDim || personFilter)) {
            throw new DomainException.Forbidden("class_s2_required", def.code());
        }
        MetricRegistry.Meta meta = registry.meta(def.code());
        // dashboard atoms (roller §7): the metric must sit on a dashboard the caller may open; named rows need the
        // named atom of such a dashboard in addition to stats.level.named over the scope
        List<String> placement = placement(def.code(), meta);
        if (placement.stream().noneMatch(d -> caller.has(Permission.dashboardView(d)))) {
            throw new DomainException.Forbidden("dashboard_not_permitted", def.code());
        }
        boolean dashboardNamed = placement.stream().anyMatch(d -> caller.has(Permission.dashboardNamed(d)));
        boolean named = !outOfScope && dashboardNamed && caller.coversScope(Permission.STATS_NAMED, scope);
        if ((personDim || personFilter) && !named) {
            throw new DomainException.Forbidden("named_level_required", def.code());
        }
        scope = new Ctx.Scope(scope.institution(), scope.paths(), scope.parentPath(), outOfScope, named);

        int k = Math.max(5, Math.max(s.kThreshold(), meta.kThreshold() == null ? 0 : meta.kThreshold()));
        UUID snapshot = spec.options().period() == null ? null : snapshotOf(spec.options().period());
        Ctx ctx = new Ctx(jdbc, new Ctx.Tables(snapshot), spec, scope, s, locale(principal), LocalDate.now(clock), false, k);
        return new Prepared(metric, spec, caller, ctx, outOfScope, meta, spec.options().period());
    }

    /** Dashboards a metric is placed on: code placement plus the administrator-edited placement. */
    static List<String> placement(String code, MetricRegistry.Meta meta) {
        java.util.LinkedHashSet<String> out = new java.util.LinkedHashSet<>(Dashboards.placementOf(code));
        if (meta != null) {
            meta.dashboards().stream().filter(d -> d != null && d.matches("^P(0[1-9]|1[0-9]|20)$")).forEach(out::add);
        }
        return List.copyOf(out);
    }

    /** Dashboards of a metric the caller may open (empty = the metric is not available to the caller). */
    List<String> visibleDashboards(StatsAccess.Caller caller, String code) {
        return placement(code, registry.meta(code)).stream().filter(d -> caller.has(Permission.dashboardView(d))).toList();
    }

    private UUID snapshotOf(String period) {
        List<UUID> ids = jdbc.queryForList("SELECT id FROM analytics_period WHERE code = ? AND status = 'FROZEN'", UUID.class, period);
        if (ids.isEmpty()) {
            throw new DomainException.Conflict("period_not_frozen", period);
        }
        return ids.getFirst();
    }

    private static String locale(UltraPrincipal p) {
        return p == null || p.locale() == null ? "tr" : p.locale();
    }

    // ------------------------------------------------------------------ query

    Map<String, Object> query(UltraPrincipal principal, Request req) {
        Prepared p = prepare(principal, req, Mode.QUERY);
        Map<String, Object> out = cache.get(cacheKey(p, "q"), () -> run(p));
        auditSensitive(p, "stats.query", null);
        return out;
    }

    String cacheKey(Prepared p, String kind) {
        Map<String, Object> k = new LinkedHashMap<>(p.spec().canonical());
        k.put("kind", kind);
        k.put("scope", List.of(p.ctx().scope.institution(), p.ctx().scope.paths(), p.ctx().scope.named(), p.outOfScope()));
        k.put("locale", p.ctx().locale);
        k.put("k", p.ctx().k);
        k.put("meta", p.meta().version());
        k.put("settings", p.ctx().settings);
        k.put("today", p.ctx().today.toString());
        if (p.ctx().tables.snapshot() != null) {
            k.put("snapshot", p.ctx().tables.snapshot().toString());
        } else {
            Map<String, Long> v = versions.current();
            Map<String, Long> mine = new TreeMap<>();
            p.metric().def().families().forEach(f -> mine.put(f, v.getOrDefault(f, 0L)));
            k.put("dv", mine);
        }
        return Json.write(k);
    }

    /**
     * Runs metric statements in one read-only transaction with statement-local planner settings (§6.4): JIT off
     * (compiling the expressions of a ~100 ms aggregate costs more than it saves), no parallel workers, and a larger
     * {@code work_mem} so the
     * hash joins and aggregates of the work core stay in memory ({@code app.analytics.query-work-mem}, default 64MB,
     * reset at commit). Joins an outer transaction when there is one.
     */
    <T> T tuned(java.util.function.Supplier<T> work) {
        return tx.execute(status -> {
            jdbc.execute("SET LOCAL work_mem = '" + workMem + "'");
            if (!jit) {
                jdbc.execute("SET LOCAL jit = off");
            }
            // no intra-query parallelism: the aggregated work core is the inner side of hash joins, which every parallel
            // worker would rebuild in full; dashboards run many small queries concurrently instead
            jdbc.execute("SET LOCAL max_parallel_workers_per_gather = 0");
            return work.get();
        });
    }

    Map<String, Object> run(Prepared p) {
        return tuned(() -> runTuned(p));
    }

    private Map<String, Object> runTuned(Prepared p) {
        Metric.Def def = p.metric().def();
        Ctx c = p.ctx();
        Metric.Result r = p.metric().compute(c);
        List<String> dims = WorkMetrics.dims(c, def);
        List<Map<String, Object>> rows = copy(r.rows());
        int suppressed = 0;
        if (def.sensitive() != null) {
            List<String> cats = "ageBand".equals(def.sensitive()) ? StaffMetrics.AGE_BANDS : List.of("UNKNOWN");
            suppressed = Privacy.suppress(rows, dims, def.sensitive(), cats, c.k);
        }
        labeler.label(rows, dims, c.locale, kindOf(def.code()));
        Map<String, Object> meta = meta(p, r.meta(), suppressed);
        if (Boolean.TRUE.equals(c.o().institutionReference()) && (def.cls() == DataClass.S0 || def.cls() == DataClass.S1)
                && !c.q.groupBy().contains("person")) {
            meta.put("institutionReference", reference(p));
        }
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("rows", rows);
        out.put("meta", meta);
        return out;
    }

    /** Institution-wide aggregate for the reference line (§4.3): same metric and filters, whole institution, no names. */
    private List<Map<String, Object>> reference(Prepared p) {
        Ctx c = p.ctx();
        QuerySpec spec = new QuerySpec(c.q.metric(), c.f().withUnit(null), c.q.groupBy().stream()
                .filter(d -> !d.equals("unit")).toList(), c.o(), 0, c.q.size());
        boolean forcedUnit = p.metric().def().forced().contains("unit");
        String root = p.caller().rootPath();
        // a metric with a forced unit dimension (pub.byUnit, pub.perStaff.byUnit) is evaluated with the institution root
        // as the only bucket, so the reference is the institution-wide aggregate (one value per non-unit group)
        Ctx.Scope inst = forcedUnit && root != null ? new Ctx.Scope(false, List.of(root), null, false, false)
                : new Ctx.Scope(true, List.of(), root, false, false);
        Ctx rc = c.with(spec).with(inst);
        List<Map<String, Object>> rows = copy(p.metric().compute(rc).rows());
        List<String> dims = new ArrayList<>(WorkMetrics.dims(rc, p.metric().def()));
        if (forcedUnit) {
            rows.removeIf(r -> "UNASSIGNED".equals(r.get("unit")));
            rows.forEach(r -> r.remove("unit"));
            dims.remove("unit");
        }
        labeler.label(rows, dims, c.locale, kindOf(p.metric().def().code()));
        return rows;
    }

    private Map<String, Object> meta(Prepared p, Map<String, Object> extra, int suppressed) {
        Metric.Def def = p.metric().def();
        Ctx c = p.ctx();
        Map<String, Object> m = new LinkedHashMap<>();
        Map<String, Object> d = new LinkedHashMap<>();
        d.put("code", def.code());
        d.put("label", p.meta().labels().resolve(c.locale));
        d.put("description", p.meta().descriptions().resolve(c.locale));
        d.put("set", c.o().set());
        d.put("unit", def.unit().name());
        d.put("dataClass", def.cls().name());
        d.put("dimensions", def.dims());
        if (def.coverage() != null) {
            d.put("coverageOf", def.coverage());
        }
        m.put("definition", d);
        m.put("dataAsOf", c.tables.snapshot() == null ? versions.lastUpdate().toString() : null);
        m.put("counting", c.o().counting());
        m.put("citationSource", c.o().citationSource());
        m.put("quartileSource", c.o().quartileSource());
        m.put("filters", c.f().canonical());
        m.put("suppressed", suppressed);
        m.put("k", def.sensitive() != null || def.cls() == DataClass.S2 ? c.k : null);
        m.put("frozenPeriod", p.period());
        m.put("dataVersion", c.tables.snapshot() == null ? versions.current() : null);
        m.put("level", c.scope.named() ? "A" : "T");
        m.put("outOfScope", p.outOfScope());
        m.put("scope", c.scope.institution() ? "institution" : c.scope.paths().size() + " unit(s)");
        if ("E2".equals(c.o().set()) && def.families().contains("pub")) {
            m.put("coverage", addressCoverage(c));
            m.put("coverageOf", "institution_address");
        }
        m.putAll(extra);
        return m;
    }

    /** E2 coverage: share of the scope's works whose author address information is known. */
    private Object addressCoverage(Ctx c) {
        Ctx e3 = c.with(new QuerySpec(c.q.metric(), c.f(), List.of(), c.o().withSet("E3"), 0, 1));
        List<Map<String, Object>> rows = WorkQueries.aggregate(e3, WorkQueries.WorkScope.ELIGIBLE.whole(), List.of(),
                "count(*) FILTER (WHERE w2.address_known) AS known, count(*) AS works",
                " JOIN " + c.t("work") + " w2 ON w2.work_id = g.work_id");
        return Defs.ratio(rows.getFirst().get("known"), rows.getFirst().get("works"));
    }

    static String kindOf(String code) {
        String prefix = code.substring(0, code.indexOf('.'));
        return switch (prefix) {
            case "prj" -> "PROJECT";
            case "ip" -> "INTELLECTUAL_PROPERTY";
            case "award" -> "AWARD";
            case "sup" -> "SUPERVISION";
            case "teach" -> "TEACHING";
            case "act" -> "ACTIVITY";
            default -> code.equals("sdg.projects") ? "PROJECT" : null;
        };
    }

    // ------------------------------------------------------------------ drill

    Map<String, Object> drill(UltraPrincipal principal, Request req) {
        Prepared p = prepare(principal, req, Mode.DRILL);
        Metric.Def def = p.metric().def();
        if (def.cls() == DataClass.S2) {
            throw new DomainException.Forbidden("aggregated_only", "S2 data has no detail list");
        }
        if (!def.drill()) {
            throw new DomainException.Invalid("drill_not_supported", def.code());
        }
        Ctx c = p.ctx();
        Map<String, Object> out = new LinkedHashMap<>();
        if (!c.scope.named()) {
            // T level: the detail is reduced to the unit breakdown of the same query (no names, no work titles)
            if (!def.dims().contains("unit")) {
                throw new DomainException.Forbidden("named_level_required", def.code());
            }
            List<String> dims = new ArrayList<>(def.forced());
            if (!dims.contains("unit")) {
                dims.add("unit");
            }
            Ctx unitCtx = c.with(new QuerySpec(c.q.metric(), c.f(), dims.stream().filter(x -> !def.forced().contains(x)).toList(),
                    c.o(), 0, c.q.size()));
            List<Map<String, Object>> rows = copy(tuned(() -> p.metric().compute(unitCtx)).rows());
            labeler.label(rows, WorkMetrics.dims(unitCtx, def), c.locale, kindOf(def.code()));
            out.put("level", "UNIT");
            out.put("rows", rows);
            out.put("note", "named rows require stats.level.named in scope");
            return out;
        }
        Metric.Drill d = tuned(() -> p.metric().drill(c));
        out.put("level", "NAMED");
        out.put("rows", d.rows());
        out.put("total", d.total());
        out.put("page", c.q.page());
        out.put("size", c.q.size());
        out.put("valueKey", d.valueKey());
        audit.record(AuditEntry.of("stats.drill", "AnalyticsMetric", def.code())
                .withChanges(Map.of("filters", c.f().canonical(), "rows", d.rows().size(), "page", c.q.page(),
                        "dataClass", def.cls().name())));
        return out;
    }

    /** All drill rows of a card (used by exports; the paging loop never truncates silently). */
    List<Map<String, Object>> drillAll(Prepared p) {
        List<Map<String, Object>> all = new ArrayList<>();
        int page = 0;
        while (true) {
            QuerySpec spec = new QuerySpec(p.spec().metric(), p.spec().filters(), p.spec().groupBy(), p.spec().options(), page, 500);
            Metric.Drill d = tuned(() -> p.metric().drill(p.ctx().with(spec)));
            all.addAll(d.rows());
            if (d.rows().size() < 500 || all.size() >= d.total()) {
                return all;
            }
            page++;
        }
    }

    void auditSensitive(Prepared p, String action, Map<String, Object> extra) {
        DataClass cls = p.metric().def().cls();
        if (cls == DataClass.S1 || cls == DataClass.S2) {
            Map<String, Object> ch = new LinkedHashMap<>();
            ch.put("filters", p.ctx().f().canonical());
            ch.put("groupBy", p.spec().groupBy());
            ch.put("dataClass", cls.name());
            if (extra != null) {
                ch.putAll(extra);
            }
            audit.record(AuditEntry.of(action, "AnalyticsMetric", p.metric().def().code()).withChanges(ch));
        }
    }

    // ------------------------------------------------------------------ trusted contexts (self, public)

    /** The person's own statistics (level K): E3 career set, no scope restriction, only their works. */
    Ctx selfContext(UUID personId, QuerySpec spec, String locale) {
        AnalyticsSettings.Values s = settings.get();
        QuerySpec q = new QuerySpec(spec.metric(), spec.filters().withPerson(personId), spec.groupBy(),
                spec.options().set() == null ? spec.options().withSet("E3") : spec.options(), spec.page(), spec.size());
        return new Ctx(jdbc, new Ctx.Tables(null), q, new Ctx.Scope(true, List.of(), access.rootPath().orElse(null), false, true),
                s, locale, LocalDate.now(clock), false, s.kThreshold());
    }

    /** Public statistics (level P): only public and approved records, institution-wide, no names. */
    Ctx publicContext(QuerySpec spec, String locale) {
        AnalyticsSettings.Values s = settings.get();
        return new Ctx(jdbc, new Ctx.Tables(null), spec, new Ctx.Scope(true, List.of(), access.rootPath().orElse(null), false, false),
                s, locale, LocalDate.now(clock), true, s.kThreshold());
    }

    QuerySpec spec(String metric, Map<String, Object> filters, List<String> groupBy, Map<String, Object> options) {
        return QuerySpec.parse(metric, filters, groupBy, options, 0, 50, settings.get());
    }

    Map<String, Object> compute(Ctx c, String code) {
        Metric m = registry.require(code);
        Ctx cc = c;
        if (m.def().set() != null && c.o().set() == null) {
            cc = c.with(new QuerySpec(c.q.metric(), c.f(), c.q.groupBy(), c.o().withSet(m.def().set()), c.q.page(), c.q.size()));
        }
        Ctx fc = cc;
        Metric.Result r = tuned(() -> m.compute(fc));
        List<Map<String, Object>> rows = copy(r.rows());
        labeler.label(rows, WorkMetrics.dims(cc, m.def()), c.locale, kindOf(code));
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("metric", code);
        out.put("label", registry.meta(code).labels().resolve(c.locale));
        out.put("rows", rows);
        out.put("meta", r.meta());
        return out;
    }

    Map<String, Object> cachedPublic(String key, java.util.function.Supplier<Map<String, Object>> s) {
        Map<String, Long> v = versions.current();
        return cache.get("public|" + key + "|" + v + "|" + LocalDate.now(clock), s);
    }

    MetricRegistry registry() {
        return registry;
    }

    StatsAccess access() {
        return access;
    }

    static List<Map<String, Object>> copy(List<Map<String, Object>> rows) {
        List<Map<String, Object>> out = new ArrayList<>(rows.size());
        rows.forEach(r -> out.add(new LinkedHashMap<>(r)));
        return out;
    }
}
