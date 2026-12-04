package net.rdlultra.analytics.internal;

import net.rdlultra.access.Permission;
import net.rdlultra.shared.domain.DomainException;
import net.rdlultra.shared.security.CurrentUser;
import net.rdlultra.shared.security.UltraPrincipal;
import org.springframework.http.CacheControl;
import org.springframework.http.ContentDisposition;
import org.springframework.http.HttpHeaders;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * Statistics API (istatistik.md §3.3). Authorization is not decided here: every request goes through
 * the query engine, which derives scope and class rights from the session.
 */
@RestController
class AnalyticsController {

    record TargetRequest(UUID unitId, String metric, Integer year, BigDecimal value, String note, Long version) {
    }

    private final QueryEngine engine;
    private final ExportService export;
    private final TargetService targets;
    private final PeriodService periods;
    private final NewtonService newton;
    private final PersonalStatsService personal;
    private final AnalyticsSettings settings;
    private final ExchangeRates rates;

    AnalyticsController(QueryEngine engine, ExportService export, TargetService targets, PeriodService periods,
                        NewtonService newton, PersonalStatsService personal, AnalyticsSettings settings, ExchangeRates rates) {
        this.rates = rates;
        this.engine = engine;
        this.export = export;
        this.targets = targets;
        this.periods = periods;
        this.newton = newton;
        this.personal = personal;
        this.settings = settings;
    }

    private static UltraPrincipal me() {
        return CurrentUser.require();
    }

    @PostMapping("/api/v1/analytics/query")
    Map<String, Object> query(@RequestBody QueryEngine.Request req) {
        return engine.query(me(), req);
    }

    @PostMapping("/api/v1/analytics/drill")
    Map<String, Object> drill(@RequestBody QueryEngine.Request req) {
        return engine.drill(me(), req);
    }

    @PostMapping("/api/v1/analytics/export")
    ResponseEntity<byte[]> export(@RequestBody QueryEngine.Request req) {
        ExportService.File f = export.export(me(), req);
        return ResponseEntity.ok()
                .header(HttpHeaders.CONTENT_DISPOSITION, ContentDisposition.attachment().filename(f.filename(), StandardCharsets.UTF_8)
                        .build().toString())
                .header(HttpHeaders.CONTENT_TYPE, f.contentType())
                .cacheControl(CacheControl.noStore())
                .body(f.content());
    }

    /** Metric catalogue in the requested locale, limited to metrics the caller may query somewhere. */
    @GetMapping("/api/v1/analytics/metrics")
    List<Map<String, Object>> metrics(@RequestParam(required = false) String locale) {
        UltraPrincipal p = me();
        StatsAccess.Caller caller = engine.access().resolve(p);
        String loc = locale == null ? p.locale() : locale;
        List<Map<String, Object>> out = new ArrayList<>();
        for (Metric m : engine.registry().all()) {
            if (!QueryEngine.classAllowedSomewhere(caller, m.def())) {
                continue;
            }
            MetricRegistry.Meta meta = engine.registry().meta(m.def().code());
            if (meta.hidden()) {
                continue;
            }
            Map<String, Object> r = new LinkedHashMap<>();
            r.put("code", m.def().code());
            r.put("label", meta.labels().resolve(loc));
            r.put("description", meta.descriptions().resolve(loc));
            r.put("dataClass", m.def().cls().name());
            r.put("unit", m.def().unit().name());
            r.put("set", m.def().set());
            r.put("dimensions", m.def().dims());
            r.put("forcedDimensions", m.def().forced());
            r.put("filters", m.def().filters().stream().sorted().toList());
            r.put("drill", m.def().drill());
            r.put("defaults", meta.defaults());
            r.put("dashboards", meta.dashboards());
            r.put("kThreshold", meta.kThreshold());
            out.add(r);
        }
        return out;
    }

    @GetMapping("/api/v1/analytics/dashboards")
    List<Map<String, Object>> dashboards(@RequestParam(required = false) String locale) {
        UltraPrincipal p = me();
        return Dashboards.visible(engine.access().resolve(p), engine.registry(), locale == null ? p.locale() : locale);
    }

    /** Exchange-rate table (source and date shown with every converted amount). */
    @GetMapping("/api/v1/analytics/exchange-rates")
    Map<String, Object> exchangeRates() {
        requireView();
        return Map.of("baseCurrency", settings.get().baseCurrency(), "rates", rates.list());
    }

    @GetMapping("/api/v1/analytics/settings")
    Map<String, Object> settings() {
        requireView();
        return settings.asMap();
    }

    @GetMapping("/api/v1/analytics/periods")
    List<Map<String, Object>> periods() {
        StatsAccess.Caller caller = engine.access().resolve(me());
        if (!caller.has(Permission.STATS_VIEW) && !caller.has(Permission.STATS_PERIOD_FREEZE)) {
            throw new DomainException.Forbidden("stats_not_permitted", "stats.view or stats.period.freeze required");
        }
        return periods.list();
    }

    @GetMapping("/api/v1/analytics/targets")
    List<Map<String, Object>> targets(@RequestParam(required = false) Integer year) {
        return targets.list(me(), year);
    }

    @PostMapping("/api/v1/analytics/targets")
    Map<String, Object> createTarget(@RequestBody TargetRequest r) {
        if (r.metric() == null || r.year() == null || r.value() == null) {
            throw new DomainException.Invalid("invalid_target", "metric, year and value are required");
        }
        return targets.create(me(), r.unitId(), r.metric(), r.year(), r.value(), r.note());
    }

    @PutMapping("/api/v1/analytics/targets/{id}")
    void updateTarget(@PathVariable UUID id, @RequestBody TargetRequest r) {
        if (r.value() == null || r.version() == null) {
            throw new DomainException.Invalid("invalid_target", "value and version are required");
        }
        targets.update(me(), id, r.version(), r.value(), r.note());
    }

    @DeleteMapping("/api/v1/analytics/targets/{id}")
    void deleteTarget(@PathVariable UUID id) {
        targets.delete(me(), id);
    }

    /** P18: anonymous distribution of RDL Newton scores in the caller's scope (no names, no ranks, k ≥ 10). */
    @GetMapping("/api/v1/analytics/newton/distribution")
    Map<String, Object> newtonDistribution(@RequestParam(required = false) UUID unit) {
        StatsAccess.Caller caller = requireView();
        if (!caller.has(Permission.dashboardView("P18"))) {
            throw new DomainException.Forbidden("dashboard_not_permitted", "P18");
        }
        List<String> paths;
        if (unit != null) {
            String path = engine.access().requirePath(unit);
            if (!caller.covers(Permission.STATS_VIEW, path)) {
                throw new DomainException.Forbidden("out_of_scope", "The unit is outside the caller's statistics scope");
            }
            paths = List.of(path);
        } else {
            paths = caller.institutionWide(Permission.STATS_VIEW) ? null : caller.viewRoots();
        }
        Map<String, Object> d = new LinkedHashMap<>(newton.distribution(paths, settings.get().kThreshold()));
        d.put("notice", Map.of("tr", NewtonService.NOTICE_TR, "en", NewtonService.NOTICE_EN, "az", NewtonService.NOTICE_AZ));
        return d;
    }

    // ------------------------------------------------------------------ self (K) and public (P)

    @GetMapping("/api/v1/me/stats")
    Map<String, Object> myStats(@RequestParam(required = false) String locale) {
        UltraPrincipal p = me();
        if (p.personId() == null) {
            throw new DomainException.NotFound("Person", "current user");
        }
        return personal.mine(p.personId(), locale == null ? p.locale() : locale);
    }

    @GetMapping("/api/v1/public/stats")
    ResponseEntity<Map<String, Object>> publicStats(@RequestParam(defaultValue = "tr") String locale) {
        String loc = List.of("tr", "en", "az").contains(locale) ? locale : "tr";
        return ResponseEntity.ok().cacheControl(CacheControl.maxAge(Duration.ofMinutes(10)).cachePublic())
                .body(personal.publicStats(loc));
    }

    private StatsAccess.Caller requireView() {
        StatsAccess.Caller caller = engine.access().resolve(me());
        if (!caller.has(Permission.STATS_VIEW)) {
            throw new DomainException.Forbidden("stats_not_permitted", "No statistics permission");
        }
        return caller;
    }
}
