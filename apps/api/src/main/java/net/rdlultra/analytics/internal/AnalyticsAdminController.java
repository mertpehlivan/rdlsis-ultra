package net.rdlultra.analytics.internal;

import net.rdlultra.analytics.AnalyticsMaintenance;
import net.rdlultra.audit.AuditEntry;
import net.rdlultra.audit.AuditLog;
import net.rdlultra.shared.domain.DomainException;
import net.rdlultra.shared.domain.LocalizedText;
import net.rdlultra.shared.json.Json;
import net.rdlultra.shared.security.CurrentUser;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/**
 * Administration of the analytics module: metric presentation metadata (never formulas), settings,
 * period freezing (privileged + MFA), RDL Newton configuration, rebuild and reconciliation.
 */
@RestController
@RequestMapping("/api/v1/admin/analytics")
class AnalyticsAdminController {

    record MetaRequest(Map<String, String> labels, Map<String, String> descriptions, Map<String, Object> defaults,
                       Integer kThreshold, List<String> dashboards, Boolean hidden, Long version) {
    }

    record FreezeRequest(String code, Map<String, String> name, Integer yearFrom, Integer yearTo, String reason) {
    }

    record ReasonRequest(String reason) {
    }

    record NewtonRequest(Map<String, Double> weights, Map<String, Double> thresholds, String normalization, Integer windowYears) {
    }

    private static final Set<String> DEFAULT_KEYS = Set.of("citationSource", "quartileSource", "counting", "set");

    record RateRequest(String currency, String baseCurrency, Integer year, java.math.BigDecimal rate, String sourceLabel,
                       java.time.LocalDate rateDate, String note, Long version) {
    }

    private final MetricRegistry registry;
    private final ExchangeRates rates;
    private final MawReconciliation mawReconciliation;
    private final AnalyticsSettings settings;
    private final PeriodService periods;
    private final NewtonService newton;
    private final AnalyticsMaintenance maintenance;
    private final ResultCache cache;
    private final AuditLog audit;
    private final JdbcTemplate jdbc;

    AnalyticsAdminController(MetricRegistry registry, AnalyticsSettings settings, PeriodService periods, NewtonService newton,
                             AnalyticsMaintenance maintenance, ResultCache cache, AuditLog audit, JdbcTemplate jdbc,
                             ExchangeRates rates, MawReconciliation mawReconciliation) {
        this.rates = rates;
        this.mawReconciliation = mawReconciliation;
        this.registry = registry;
        this.settings = settings;
        this.periods = periods;
        this.newton = newton;
        this.maintenance = maintenance;
        this.cache = cache;
        this.audit = audit;
        this.jdbc = jdbc;
    }

    /** All metrics including hidden ones, with their editable presentation (administration list). */
    @GetMapping("/metrics")
    @PreAuthorize("hasPermission('institution', 'platform.settings.manage')")
    List<Map<String, Object>> allMetrics(@RequestParam(required = false) String locale) {
        String loc = locale == null ? CurrentUser.require().locale() : locale;
        List<Map<String, Object>> out = new java.util.ArrayList<>();
        for (Metric m : registry.all()) {
            MetricRegistry.Meta meta = registry.meta(m.def().code());
            Map<String, Object> r = new LinkedHashMap<>();
            r.put("code", m.def().code());
            r.put("label", meta.labels().resolve(loc));
            r.put("labels", meta.labels().toMap());
            r.put("descriptions", meta.descriptions().toMap());
            r.put("dataClass", m.def().cls().name());
            r.put("unit", m.def().unit().name());
            r.put("set", m.def().set());
            r.put("dashboards", QueryEngine.placement(m.def().code(), meta));
            r.put("hidden", meta.hidden());
            r.put("kThreshold", meta.kThreshold());
            r.put("defaults", meta.defaults());
            r.put("version", meta.version());
            out.add(r);
        }
        return out;
    }

    // ------------------------------------------------------------------ exchange rates (istatistik.md §2.9)

    @GetMapping("/exchange-rates")
    @PreAuthorize("hasPermission('institution', 'platform.settings.manage')")
    Map<String, Object> exchangeRates() {
        return Map.of("baseCurrency", settings.get().baseCurrency(), "rates", rates.list());
    }

    @PostMapping("/exchange-rates")
    @PreAuthorize("hasPermission('institution', 'platform.settings.manage')")
    Map<String, Object> createRate(@RequestBody RateRequest r) {
        String base = r.baseCurrency() == null ? settings.get().baseCurrency() : r.baseCurrency();
        UUID id = rates.create(r.currency(), base, r.year(), r.rate(), r.sourceLabel(), r.rateDate(), r.note(),
                CurrentUser.id().orElse(null));
        cache.clear();
        return Map.of("id", id);
    }

    @PutMapping("/exchange-rates/{id}")
    @PreAuthorize("hasPermission('institution', 'platform.settings.manage')")
    void updateRate(@PathVariable UUID id, @RequestBody RateRequest r) {
        rates.update(id, r.version(), r.rate(), r.sourceLabel(), r.rateDate(), r.note(), CurrentUser.id().orElse(null));
        cache.clear();
    }

    @org.springframework.web.bind.annotation.DeleteMapping("/exchange-rates/{id}")
    @PreAuthorize("hasPermission('institution', 'platform.settings.manage')")
    void deleteRate(@PathVariable UUID id) {
        rates.delete(id, CurrentUser.id().orElse(null));
        cache.clear();
    }

    // ------------------------------------------------------------------ MAW reconciliation (§6.3)

    @PostMapping("/maw-reconcile")
    @PreAuthorize("hasPermission('institution', 'platform.settings.manage')")
    Map<String, Object> mawReconcile() {
        MawReconciliation.Run r = mawReconciliation.run();
        cache.clear();
        return Map.of("runId", r.id(), "persons", r.persons(), "unexplained", r.unexplained());
    }

    @GetMapping("/maw-reconcile/runs")
    @PreAuthorize("hasPermission('institution', 'platform.settings.manage')")
    List<Map<String, Object>> mawReconcileRuns() {
        return mawReconciliation.runs(20);
    }

    @GetMapping("/metrics/{code}/meta")
    @PreAuthorize("hasPermission('institution', 'platform.settings.manage')")
    Map<String, Object> meta(@PathVariable String code) {
        registry.require(code);
        MetricRegistry.Meta m = registry.meta(code);
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("code", code);
        out.put("labels", m.labels().toMap());
        out.put("descriptions", m.descriptions().toMap());
        out.put("defaults", m.defaults());
        out.put("kThreshold", m.kThreshold());
        out.put("dashboards", m.dashboards());
        out.put("hidden", m.hidden());
        out.put("version", m.version());
        return out;
    }

    /** Presentation only: labels, descriptions, defaults, k (≥ 5), dashboard placement, visibility. */
    @PutMapping("/metrics/{code}/meta")
    @PreAuthorize("hasPermission('institution', 'platform.settings.manage')")
    Map<String, Object> updateMeta(@PathVariable String code, @RequestBody MetaRequest r) {
        registry.require(code);
        MetricRegistry.Meta current = registry.meta(code);
        if (r.version() == null || r.version() != current.version()) {
            throw new DomainException.Conflict("stale_version", "The metadata was changed by someone else");
        }
        if (r.kThreshold() != null && r.kThreshold() < 5) {
            throw new DomainException.Invalid("k_below_minimum", "kThreshold must be at least 5");
        }
        Map<String, Object> defaults = r.defaults() == null ? current.defaults() : r.defaults();
        for (String k : defaults.keySet()) {
            if (!DEFAULT_KEYS.contains(k)) {
                throw new DomainException.Invalid("unknown_default", k);
            }
        }
        LocalizedText labels = r.labels() == null ? current.labels() : LocalizedText.fromMap(r.labels());
        LocalizedText descriptions = r.descriptions() == null ? current.descriptions() : LocalizedText.fromMap(r.descriptions());
        if (labels.isEmpty()) {
            throw new DomainException.Invalid("label_required", "labels");
        }
        List<String> dashboards = r.dashboards() == null ? current.dashboards() : r.dashboards();
        for (String d : dashboards) {
            if (!d.matches("^P\\d{2}$")) {
                throw new DomainException.Invalid("unknown_dashboard", d);
            }
        }
        jdbc.update("""
                UPDATE analytics_metric_meta SET labels = ?::jsonb, descriptions = ?::jsonb, defaults = ?::jsonb, k_threshold = ?,
                  dashboards = ?::text[], hidden = ?, version = version + 1, updated_at = now(), updated_by = ?
                WHERE code = ? AND version = ?""", Json.write(labels.toMap()), Json.write(descriptions.toMap()),
                Json.write(defaults), r.kThreshold() == null ? current.kThreshold() : r.kThreshold(),
                "{" + String.join(",", dashboards) + "}", r.hidden() == null ? current.hidden() : r.hidden(),
                CurrentUser.id().orElse(null), code, current.version());
        audit.record(AuditEntry.of("stats.metric.meta", "AnalyticsMetric", code)
                .withChanges(Map.of("labels", labels.toMap(), "kThreshold", String.valueOf(r.kThreshold()))));
        cache.clear();
        return meta(code);
    }

    @GetMapping("/settings")
    @PreAuthorize("hasPermission('institution', 'platform.settings.manage')")
    Map<String, Object> getSettings() {
        return settings.asMap();
    }

    @PutMapping("/settings")
    @PreAuthorize("hasPermission('institution', 'platform.settings.manage')")
    Map<String, Object> putSettings(@RequestBody Map<String, Object> changes) {
        settings.update(changes, CurrentUser.id().orElse(null));
        audit.record(AuditEntry.of("stats.settings", "AnalyticsSettings", "institution").withChanges(Map.copyOf(changes)));
        cache.clear();
        return settings.asMap();
    }

    @PostMapping("/periods")
    @PreAuthorize("hasPermission('institution', 'stats.period.freeze')")
    Map<String, Object> freeze(@RequestBody FreezeRequest r) {
        return periods.freeze(r.code(), LocalizedText.fromMap(r.name()), r.yearFrom(), r.yearTo(), r.reason(),
                CurrentUser.id().orElse(null));
    }

    @PostMapping("/periods/{code}/unfreeze")
    @PreAuthorize("hasPermission('institution', 'stats.period.freeze')")
    Map<String, Object> unfreeze(@PathVariable String code, @RequestBody ReasonRequest r) {
        cache.clear();
        return periods.unfreeze(code, r.reason(), CurrentUser.id().orElse(null));
    }

    @GetMapping("/newton/configs")
    @PreAuthorize("hasPermission('institution', 'platform.settings.manage')")
    List<NewtonService.Config> newtonConfigs() {
        return newton.configs();
    }

    @PostMapping("/newton/configs")
    @PreAuthorize("hasPermission('institution', 'platform.settings.manage')")
    NewtonService.Config newtonDraft(@RequestBody NewtonRequest r) {
        return newton.createDraft(r.weights(), r.thresholds(), r.normalization(), r.windowYears(), CurrentUser.id().orElse(null));
    }

    @PostMapping("/newton/configs/{id}/publish")
    @PreAuthorize("hasPermission('institution', 'platform.settings.manage')")
    NewtonService.Config newtonPublish(@PathVariable UUID id) {
        return newton.publish(id, CurrentUser.id().orElse(null));
    }

    @PostMapping("/newton/recompute")
    @PreAuthorize("hasPermission('institution', 'platform.settings.manage')")
    Map<String, Object> newtonRecompute() {
        int n = newton.recomputeAll();
        audit.record(AuditEntry.of("newton.recompute", "NewtonScore", "all").withChanges(Map.of("people", n)));
        return Map.of("people", n);
    }

    @PostMapping("/rebuild")
    @PreAuthorize("hasPermission('institution', 'platform.settings.manage')")
    Map<String, Object> rebuild() {
        maintenance.rebuildAll();
        cache.clear();
        audit.record(AuditEntry.of("analytics.rebuild", "AnalyticsProjection", "all"));
        return Map.of("status", "REBUILT");
    }

    @PostMapping("/reconcile")
    @PreAuthorize("hasPermission('institution', 'platform.settings.manage')")
    AnalyticsMaintenance.ReconcileReport reconcile(@RequestParam(defaultValue = "true") boolean repair) {
        AnalyticsMaintenance.ReconcileReport r = maintenance.reconcile(repair);
        cache.clear();
        return r;
    }
}
