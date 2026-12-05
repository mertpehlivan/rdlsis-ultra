package net.rdlultra.analytics.internal;

import net.javacrumbs.shedlock.spring.annotation.SchedulerLock;
import net.rdlultra.access.Permission;
import net.rdlultra.analytics.AnalyticsEvents;
import net.rdlultra.audit.AuditEntry;
import net.rdlultra.audit.AuditLog;
import net.rdlultra.communication.Mailer;
import net.rdlultra.identity.UserDirectory;
import net.rdlultra.platform.InstitutionInfo;
import net.rdlultra.shared.domain.DomainException;
import net.rdlultra.shared.domain.Ids;
import net.rdlultra.shared.domain.LocalizedText;
import net.rdlultra.shared.domain.Locales;
import net.rdlultra.shared.json.Json;
import net.rdlultra.shared.security.UltraPrincipal;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.security.concurrent.DelegatingSecurityContextExecutorService;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.core.type.TypeReference;

import java.sql.Timestamp;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

/**
 * Report centre (istatistik.md §5). Reports are composed of registry metrics evaluated through the query engine
 * with the caller's own grants (scope, data class, named level, dashboard atoms) and rendered as XLSX (numeric
 * cells + definitions sheet) or institution-branded PDF (tr/en/az). A run waits up to the synchronous budget
 * (default 25 s, §6.4 "< 30 s"); a longer run continues as a background job and the user is notified with a
 * download link. Scheduled subscriptions run with the subscriber's grants (privileged atoms never count:
 * no MFA session) and are e-mailed as a download link (non-essential category "statistics"); the file itself
 * never travels by e-mail. Every run is audited.
 */
@Service
class ReportService {

    private static final Logger log = LoggerFactory.getLogger(ReportService.class);
    private static final TypeReference<LinkedHashMap<String, Object>> MAP = new TypeReference<>() {
    };
    static final int VALID_DAYS = 7;

    record File(String filename, String contentType, byte[] content) {
    }

    /** A run: the file when it finished within the synchronous budget, otherwise only the background job id. */
    record Outcome(UUID jobId, File file) {
    }

    private final QueryEngine engine;
    private final Labeler labeler;
    private final JdbcTemplate jdbc;
    private final InstitutionInfo institution;
    private final UserDirectory users;
    private final Mailer mailer;
    private final AuditLog audit;
    private final ApplicationEventPublisher events;
    private final TransactionTemplate tx;
    private final Clock clock;
    private final Duration syncBudget;
    /** Public base URL: database setting (AppSettings), read at use — environment value only as a first-boot seed. */
    private final net.rdlultra.platform.AppSettings appSettings;
    private final ExecutorService executor = new DelegatingSecurityContextExecutorService(Executors.newVirtualThreadPerTaskExecutor());

    ReportService(QueryEngine engine, Labeler labeler, JdbcTemplate jdbc, InstitutionInfo institution, UserDirectory users,
                  Mailer mailer, AuditLog audit, ApplicationEventPublisher events, TransactionTemplate tx, Clock clock,
                  @Value("${app.reports.sync-budget:PT25S}") Duration syncBudget,
                  net.rdlultra.platform.AppSettings appSettings) {
        this.engine = engine;
        this.labeler = labeler;
        this.jdbc = jdbc;
        this.institution = institution;
        this.users = users;
        this.mailer = mailer;
        this.audit = audit;
        this.events = events;
        this.tx = tx;
        this.clock = clock;
        this.syncBudget = syncBudget;
        this.appSettings = appSettings;
    }

    // ------------------------------------------------------------------ catalogue

    boolean allowed(StatsAccess.Caller caller, UltraPrincipal p, ReportCatalog.Def d) {
        if (d.kind() == ReportCatalog.Kind.CV) {
            return p.personId() != null || (caller.has(Permission.REPORTS_RUN) && caller.has(Permission.STATS_NAMED));
        }
        return caller.has(Permission.STATS_VIEW) && d.requires().stream().allMatch(caller::has);
    }

    List<Map<String, Object>> available(UltraPrincipal p, String locale) {
        StatsAccess.Caller caller = engine.access().resolve(p);
        List<Map<String, Object>> out = new ArrayList<>();
        for (ReportCatalog.Def d : ReportCatalog.ALL) {
            if (!allowed(caller, p, d)) {
                continue;
            }
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("code", d.code());
            m.put("group", d.group());
            m.put("title", d.title().resolve(locale));
            m.put("note", d.note().resolve(locale));
            m.put("frozenPeriodRequired", d.kind() == ReportCatalog.Kind.OFFICIAL_UIDR || d.kind() == ReportCatalog.Kind.OFFICIAL_KIDR);
            m.put("selfOnly", d.kind() == ReportCatalog.Kind.CV && !caller.has(Permission.REPORTS_RUN));
            m.put("formats", List.of("xlsx", "pdf"));
            m.put("kind", kind(d.kind()));
            m.put("scope", scope(caller));
            m.put("parameters", parameters(d, p, caller));
            out.add(m);
        }
        return out;
    }

    /**
     * Parameter descriptor for the run dialog (no hard-coded report codes on the web): {@code periodMode}
     * (RANGE | SINGLE_YEAR | FROZEN_ONLY | NONE), {@code needsPerson} (the run fails with person_required unless a person
     * is chosen — a CV for a caller without a person link), {@code personSelectable} (another person may be chosen)
     * and {@code options} (the other parameters the report reads).
     */
    static Map<String, Object> parameters(ReportCatalog.Def d, UltraPrincipal p, StatsAccess.Caller caller) {
        boolean cv = d.kind() == ReportCatalog.Kind.CV;
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("periodMode", d.periodMode().name());
        m.put("needsPerson", cv && p.personId() == null);
        m.put("personSelectable", cv && caller.has(Permission.REPORTS_RUN) && caller.has(Permission.STATS_NAMED));
        m.put("options", d.options());
        return m;
    }

    /** Report kind for the web (no hard-coded report codes): CV, OFFICIAL or STANDARD. */
    static String kind(ReportCatalog.Kind k) {
        return switch (k) {
            case CV -> "CV";
            case OFFICIAL_UIDR, OFFICIAL_KIDR -> "OFFICIAL";
            case METRICS -> "STANDARD";
        };
    }

    /** Structured scope: {kind: INSTITUTION} or {kind: UNITS, unitIds: [...]} (ltree labels are unit ids). */
    static Map<String, Object> scope(StatsAccess.Caller caller) {
        Map<String, Object> m = new LinkedHashMap<>();
        if (caller.institutionWide(Permission.STATS_VIEW)) {
            m.put("kind", "INSTITUTION");
            m.put("unitIds", List.of());
            return m;
        }
        m.put("kind", "UNITS");
        m.put("unitIds", caller.viewRoots().stream().map(path -> {
            String hex = path.substring(path.lastIndexOf('.') + 1);
            return hex.length() == 32 ? new UUID(Long.parseUnsignedLong(hex.substring(0, 16), 16),
                    Long.parseUnsignedLong(hex.substring(16), 16)).toString() : hex;
        }).toList());
        return m;
    }

    // ------------------------------------------------------------------ running

    Outcome run(UltraPrincipal p, String code, Map<String, Object> rawParams, String format, String locale, boolean async) {
        ReportCatalog.Def def = ReportCatalog.require(code);
        String fmt = format == null ? "xlsx" : format;
        if (!Set.of("xlsx", "pdf").contains(fmt)) {
            throw new DomainException.Invalid("invalid_format", fmt);
        }
        String loc = Locales.normalize(locale == null ? p.locale() : locale);
        ReportCatalog.Params params = ReportCatalog.Params.of(rawParams);
        StatsAccess.Caller caller = engine.access().resolve(p);
        if (!allowed(caller, p, def)) {
            throw new DomainException.Forbidden("report_not_permitted", code);
        }
        UUID job = Ids.newId();
        Instant now = Instant.now(clock);
        jdbc.update("""
                INSERT INTO report_job (id, user_id, report_code, params, format, locale, status, background, created_at, expires_at)
                VALUES (?, ?, ?, ?::jsonb, ?, ?, 'QUEUED', ?, ?, ?)""", job, p.userId(), code, Json.write(params.canonical()), fmt, loc,
                async, Timestamp.from(now), Timestamp.from(now.plus(VALID_DAYS, ChronoUnit.DAYS)));
        Future<File> f = executor.submit(() -> execute(job, p, def, params, fmt, loc));
        if (async) {
            return new Outcome(job, null);
        }
        try {
            return new Outcome(job, f.get(syncBudget.toMillis(), TimeUnit.MILLISECONDS));
        } catch (TimeoutException e) {
            int moved = jdbc.update("UPDATE report_job SET background = true WHERE id = ? AND status IN ('QUEUED', 'RUNNING')", job);
            if (moved == 0) {
                return new Outcome(job, download(p.userId(), job));
            }
            return new Outcome(job, null);
        } catch (ExecutionException e) {
            if (e.getCause() instanceof DomainException de) {
                throw de;
            }
            // unexpected failure: logged in execute(); the client gets a stable code, never internal_error
            throw new DomainException.Failed("report_failed", "The report could not be generated");
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException(e);
        }
    }

    private File execute(UUID job, UltraPrincipal p, ReportCatalog.Def def, ReportCatalog.Params params, String fmt, String loc) {
        jdbc.update("UPDATE report_job SET status = 'RUNNING' WHERE id = ? AND status = 'QUEUED'", job);
        try {
            ReportDoc doc = build(p, def, params, loc);
            byte[] bytes = "pdf".equals(fmt) ? doc.pdf() : doc.xlsx();
            String name = def.code() + "_" + LocalDate.now(clock) + "." + fmt;
            String type = "pdf".equals(fmt) ? "application/pdf" : "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet";
            tx.executeWithoutResult(s -> {
                Boolean background = jdbc.queryForObject("""
                        UPDATE report_job SET status = 'DONE', filename = ?, content_type = ?, content = ?, finished_at = ?
                        WHERE id = ? RETURNING background""", Boolean.class, name, type, bytes, Timestamp.from(Instant.now(clock)), job);
                audit.record(AuditEntry.of("report.run", "Report", def.code()).withChanges(Map.of("job", job.toString(),
                        "format", fmt, "params", params.canonical(), "bytes", bytes.length)));
                if (Boolean.TRUE.equals(background)) {
                    events.publishEvent(new AnalyticsEvents.ReportReady(p.userId(), job, def.code(), def.title().resolve(loc), VALID_DAYS));
                }
            });
            return new File(name, type, bytes);
        } catch (RuntimeException e) {
            String msg = e instanceof DomainException de ? de.getCode() : e.getClass().getSimpleName();
            jdbc.update("UPDATE report_job SET status = 'FAILED', error = ?, finished_at = ? WHERE id = ?",
                    msg.length() > 1000 ? msg.substring(0, 1000) : msg, Timestamp.from(Instant.now(clock)), job);
            if (!(e instanceof DomainException)) {
                log.warn("Report {} failed", def.code(), e);
            }
            throw e;
        }
    }

    File download(UUID userId, UUID job) {
        List<Map<String, Object>> rows = jdbc.queryForList("""
                SELECT status, filename, content_type, content, expires_at, error FROM report_job WHERE id = ? AND user_id = ?""", job, userId);
        if (rows.isEmpty()) {
            throw new DomainException.NotFound("ReportJob", job);
        }
        Map<String, Object> r = rows.getFirst();
        if (((Timestamp) r.get("expires_at")).toInstant().isBefore(Instant.now(clock))) {
            throw new DomainException.NotFound("ReportJob", job);
        }
        if (!"DONE".equals(r.get("status"))) {
            throw new DomainException.Conflict("report_not_ready", String.valueOf(r.get("status")));
        }
        return new File((String) r.get("filename"), (String) r.get("content_type"), (byte[]) r.get("content"));
    }

    List<Map<String, Object>> jobs(UUID userId) {
        return jdbc.queryForList("""
                SELECT id, report_code AS "reportCode", format, locale, status, background, filename, error, created_at AS "createdAt",
                  finished_at AS "finishedAt", expires_at AS "expiresAt", params::text AS params
                FROM report_job WHERE user_id = ? AND expires_at > now()
                ORDER BY created_at DESC LIMIT 100""", userId).stream().map(r -> {
                    // run parameters (scope unit, period / years, filters) as given — the web shows what was run
                    Map<String, Object> m = new LinkedHashMap<>(r);
                    Object raw = m.get("params");
                    m.put("params", raw == null ? Map.of() : Json.read(raw.toString(), Map.class));
                    return m;
                }).toList();
    }

    @Scheduled(cron = "${app.reports.cleanup-cron:0 20 * * * *}")
    @SchedulerLock(name = "report-cleanup", lockAtMostFor = "PT10M")
    public void cleanup() {
        jdbc.update("DELETE FROM report_job WHERE expires_at < now()");
    }

    // ------------------------------------------------------------------ composition

    ReportDoc build(UltraPrincipal p, ReportCatalog.Def def, ReportCatalog.Params params, String loc) {
        InstitutionInfo.Institution inst = institution.current().orElse(null);
        String instName = inst == null ? "RDL Ultra" : inst.displayName(loc);
        ReportDoc doc = new ReportDoc(def.title().resolve(loc), instName, inst == null ? null : inst.primaryColor(), loc);
        doc.watermark = ReportDoc.t(loc, "Oluşturan: ", "Generated by: ", "Hazırlayan: ") + p.email() + " · "
                + Instant.now(clock).truncatedTo(ChronoUnit.SECONDS);
        doc.header.put(ReportDoc.t(loc, "Rapor kodu", "Report code", "Hesabat kodu"), def.code());
        switch (def.kind()) {
            case CV -> cv(p, params, loc, doc);
            case OFFICIAL_UIDR, OFFICIAL_KIDR -> official(p, def, params, loc, doc);
            default -> metrics(p, def, params, loc, doc);
        }
        doc.header.put(ReportDoc.t(loc, "Not", "Note", "Qeyd"), def.note().resolve(loc));
        return doc;
    }

    private void commonHeader(ReportDoc doc, StatsAccess.Caller caller, ReportCatalog.Params params, String loc,
                              Map<String, Object> firstMeta) {
        String scope;
        if (params.unit() != null) {
            scope = labeler.unitNames(Set.of(params.unit()), loc).getOrDefault(params.unit().toString(), params.unit().toString());
        } else if (caller.institutionWide(Permission.STATS_VIEW)) {
            scope = ReportDoc.t(loc, "Kurumun tamamı", "Whole institution", "Bütün təşkilat");
        } else {
            Set<UUID> ids = new LinkedHashSet<>();
            jdbc.query("SELECT id FROM org_unit WHERE path::text = ANY(?::text[])", rs -> {
                ids.add(rs.getObject(1, UUID.class));
            }, "{" + String.join(",", caller.viewRoots()) + "}");
            scope = String.join(", ", labeler.unitNames(ids, loc).values());
        }
        doc.header.put(ReportDoc.t(loc, "Kapsam", "Scope", "Əhatə"), scope + " " + ReportDoc.t(loc, "(alt birimler dahil)",
                "(sub-units included)", "(alt bölmələr daxil)"));
        String years = params.yearFrom() == null && params.yearTo() == null ? ReportDoc.t(loc, "içinde bulunulan yıl", "current year", "cari il")
                : (params.yearFrom() == null ? params.yearTo() : params.yearFrom()) + "–" + (params.yearTo() == null ? params.yearFrom() : params.yearTo());
        doc.header.put(ReportDoc.t(loc, "Dönem", "Period", "Dövr"), years);
        Map<String, Object> f = new LinkedHashMap<>(params.canonical());
        f.remove("unit");
        doc.header.put(ReportDoc.t(loc, "Filtreler", "Filters", "Filtrlər"), f.isEmpty() ? "—" : Json.write(f));
        if (firstMeta != null) {
            doc.header.put(ReportDoc.t(loc, "Sayım yöntemi", "Counting", "Sayım üsulu"), String.valueOf(firstMeta.get("counting")));
            doc.header.put(ReportDoc.t(loc, "Kaynaklar", "Sources", "Mənbələr"), ReportDoc.t(loc, "atıf: ", "citations: ", "istinad: ")
                    + firstMeta.get("citationSource") + "; " + ReportDoc.t(loc, "çeyreklik: ", "quartiles: ", "kvartil: ") + firstMeta.get("quartileSource"));
            doc.header.put(ReportDoc.t(loc, "Veri tarihi", "Data as of", "Məlumat tarixi"),
                    firstMeta.get("dataAsOf") == null ? "—" : String.valueOf(firstMeta.get("dataAsOf")));
        }
        doc.header.put(ReportDoc.t(loc, "Veri", "Data", "Məlumat"), params.period() == null
                ? ReportDoc.t(loc, "canlı", "live", "canlı")
                : ReportDoc.t(loc, "dondurulmuş dönem: ", "frozen period: ", "dondurulmuş dövr: ") + params.period());
    }

    private void metrics(UltraPrincipal p, ReportCatalog.Def def, ReportCatalog.Params params, String loc, ReportDoc doc) {
        StatsAccess.Caller caller = engine.access().resolve(p);
        Map<String, Object> firstMeta = null;
        Set<String> defined = new LinkedHashSet<>();
        for (ReportCatalog.Part part : def.parts().apply(params)) {
            String title = part.title().resolve(loc);
            try {
                QueryEngine.Prepared prep = engine.prepare(p, new QueryEngine.Request(part.metric(), part.filters(), part.groupBy(),
                        part.options(), 0, 500), QueryEngine.Mode.EXPORT);
                if (!prep.caller().coversScope(Permission.STATS_EXPORT, prep.ctx().scope)) {
                    throw new DomainException.Forbidden("export_not_permitted", part.metric());
                }
                Map<String, Object> result = engine.run(prep);
                @SuppressWarnings("unchecked")
                Map<String, Object> meta = (Map<String, Object>) result.get("meta");
                firstMeta = firstMeta == null ? meta : firstMeta;
                define(doc, defined, meta);
                if (part.named()) {
                    if (!prep.ctx().scope.named() || !prep.caller().coversScope(Permission.STATS_EXPORT_NAMED, prep.ctx().scope)) {
                        doc.sections.add(ReportDoc.Section.table(title, ReportDoc.t(loc, "Adlı liste için yetki gerekir (stats.export.named).",
                                "Named list requires stats.export.named.", "Adlı siyahı üçün səlahiyyət lazımdır."), new LinkedHashMap<>(), List.of()));
                        continue;
                    }
                    List<Map<String, Object>> rows = engine.drillAll(prep);
                    labeler.label(rows, List.of(), loc, QueryEngine.kindOf(part.metric()));
                    doc.sections.add(ReportDoc.Section.table(title, null, columns(rows, loc, null), rows));
                } else {
                    @SuppressWarnings("unchecked")
                    List<Map<String, Object>> rows = (List<Map<String, Object>>) result.get("rows");
                    String note = meta.get("note") == null ? null : String.valueOf(meta.get("note"));
                    if (part.pivotRow() != null) {
                        doc.sections.add(pivot(title, rows, part.pivotRow(), part.pivotColumn(), loc));
                    } else {
                        doc.sections.add(ReportDoc.Section.table(title, note, columns(rows, loc, (String) ((Map<?, ?>) meta.get("definition")).get("label")), rows));
                    }
                }
            } catch (DomainException e) {
                doc.sections.add(ReportDoc.Section.table(title, ReportDoc.t(loc, "Bu bölüm üretilemedi: ", "Section not produced: ",
                        "Bölmə hazırlanmadı: ") + e.getCode(), new LinkedHashMap<>(), List.of()));
            }
        }
        commonHeader(doc, caller, params, loc, firstMeta);
    }

    @SuppressWarnings("unchecked")
    private static void define(ReportDoc doc, Set<String> defined, Map<String, Object> meta) {
        Map<String, Object> d = (Map<String, Object>) meta.get("definition");
        if (d == null || !defined.add(String.valueOf(d.get("code")))) {
            return;
        }
        Map<String, Object> row = new LinkedHashMap<>();
        row.put("metric", d.get("code"));
        row.put("label", d.get("label"));
        row.put("definition", d.get("description"));
        row.put("set", d.get("set"));
        row.put("dataClass", d.get("dataClass"));
        row.put("unit", d.get("unit"));
        row.put("counting", meta.get("counting"));
        row.put("citationSource", meta.get("citationSource"));
        row.put("quartileSource", meta.get("quartileSource"));
        row.put("filters", Json.write(meta.get("filters")));
        row.put("frozenPeriod", meta.get("frozenPeriod") == null ? "live" : meta.get("frozenPeriod"));
        row.put("dataAsOf", meta.get("dataAsOf"));
        row.put("coverage", meta.get("coverage"));
        doc.definitions.add(row);
    }

    private static final Set<String> HIDDEN = Set.of("work_id", "record_id", "person_id", "unit_id", "public_id", "share", "rates",
            "missingRateYears", "baseCurrency");

    /** Columns of a result: labels instead of codes where a label exists, then the values. */
    static LinkedHashMap<String, String> columns(List<Map<String, Object>> rows, String loc, String valueLabel) {
        LinkedHashMap<String, String> cols = new LinkedHashMap<>();
        Set<String> keys = new LinkedHashSet<>();
        rows.forEach(r -> keys.addAll(r.keySet()));
        for (String k : keys) {
            if (HIDDEN.contains(k) || (keys.contains(k + "Label") && !k.equals("unit"))) {
                continue;
            }
            if (k.equals("unit") && keys.contains("unitLabel")) {
                continue;
            }
            String label = switch (k) {
                case "value" -> valueLabel == null ? ReportDoc.t(loc, "Değer", "Value", "Dəyər") : valueLabel;
                case "unitLabel" -> ReportDoc.t(loc, "Birim", "Unit", "Bölmə");
                case "personLabel", "name" -> ReportDoc.t(loc, "Kişi", "Person", "Şəxs");
                case "title" -> ReportDoc.t(loc, "Başlık / unvan", "Title", "Başlıq");
                case "year" -> ReportDoc.t(loc, "Yıl", "Year", "İl");
                case "coverage" -> ReportDoc.t(loc, "Kapsama", "Coverage", "Əhatə");
                default -> k.endsWith("Label") ? k.substring(0, k.length() - 5) : k;
            };
            cols.put(k, label);
        }
        return cols;
    }

    private static ReportDoc.Section pivot(String title, List<Map<String, Object>> rows, String rowKey, String colKey, String loc) {
        Map<Object, Map<String, Object>> byRow = new LinkedHashMap<>();
        LinkedHashMap<String, String> cols = new LinkedHashMap<>();
        cols.put("__row", ReportDoc.t(loc, "Birim", "Unit", "Bölmə"));
        for (Map<String, Object> r : rows) {
            Object rk = r.get(rowKey) != null ? r.get(rowKey) : r.get("unit");
            String ck = String.valueOf(r.get(colKey) != null ? r.get(colKey) : r.get("type"));
            cols.putIfAbsent("c:" + ck, ck);
            Map<String, Object> m = byRow.computeIfAbsent(rk, k -> {
                Map<String, Object> x = new LinkedHashMap<>();
                x.put("__row", k);
                return x;
            });
            m.put("c:" + ck, r.get("value"));
        }
        return ReportDoc.Section.table(title, null, cols, new ArrayList<>(byRow.values()));
    }

    // ------------------------------------------------------------------ official reports (frozen period only)

    private void official(UltraPrincipal p, ReportCatalog.Def def, ReportCatalog.Params params, String loc, ReportDoc doc) {
        if (params.period() == null) {
            throw new DomainException.Conflict("frozen_period_required", def.code());
        }
        List<Map<String, Object>> period = jdbc.queryForList(
                "SELECT year_from, year_to FROM analytics_period WHERE code = ? AND status = 'FROZEN'", params.period());
        if (period.isEmpty()) {
            throw new DomainException.Conflict("frozen_period_required", params.period());
        }
        Integer y = params.yearTo() != null ? params.yearTo() : period.getFirst().get("year_to") != null
                ? ((Number) period.getFirst().get("year_to")).intValue() : period.getFirst().get("year_from") == null ? null
                : ((Number) period.getFirst().get("year_from")).intValue();
        if (y == null) {
            throw new DomainException.Invalid("report_year_required", "yearTo");
        }
        StatsAccess.Caller caller = engine.access().resolve(p);
        List<Map<String, Object>> rows = new ArrayList<>();
        Map<String, Object> firstMeta = null;
        Set<String> defined = new LinkedHashSet<>();
        for (OfficialIndicators.Indicator ind : OfficialIndicators.of(def.kind())) {
            Map<String, Object> r = new LinkedHashMap<>();
            r.put("code", ind.code());
            r.put("indicator", ReportDoc.t(loc, ind.tr(), ind.en(), ind.az()));
            if (ind.metric() == null) {
                r.put("value", null);
                r.put("source", status(ind.status(), loc));
                r.put("note", ind.note());
                rows.add(r);
                continue;
            }
            Map<String, Object> filters = new HashMap<>(ind.filters());
            if (params.unit() != null) {
                filters.put("unit", params.unit().toString());
            }
            filters.put("year", List.of(y + ind.from(), y + ind.to()));
            Map<String, Object> options = new HashMap<>(ind.options());
            options.put("period", params.period());
            options.put("official", true);
            try {
                QueryEngine.Prepared prep = engine.prepare(p, new QueryEngine.Request(ind.metric(), filters,
                        "year".equals(ind.pickDim()) ? List.of() : List.of(), options, 0, 500), QueryEngine.Mode.EXPORT);
                if (!prep.caller().coversScope(Permission.STATS_EXPORT, prep.ctx().scope)) {
                    throw new DomainException.Forbidden("export_not_permitted", ind.metric());
                }
                Map<String, Object> result = engine.run(prep);
                @SuppressWarnings("unchecked")
                Map<String, Object> meta = (Map<String, Object>) result.get("meta");
                firstMeta = firstMeta == null ? meta : firstMeta;
                define(doc, defined, meta);
                r.put("value", OfficialIndicators.pick(ind, result, y));
                r.put("source", status(ind.status(), loc));
                r.put("metric", ind.metric());
                r.put("years", (y + ind.from()) + (ind.from() == ind.to() ? "" : "–" + (y + ind.to())));
                r.put("set", meta.get("definition") instanceof Map<?, ?> d ? d.get("set") : null);
                r.put("coverage", OfficialIndicators.coverage(result));
                r.put("note", ind.note());
            } catch (DomainException e) {
                r.put("value", null);
                r.put("source", ReportDoc.t(loc, "üretilemedi", "not produced", "hazırlanmadı"));
                r.put("metric", ind.metric());
                r.put("note", e.getCode());
            }
            rows.add(r);
        }
        LinkedHashMap<String, String> cols = new LinkedHashMap<>();
        cols.put("code", ReportDoc.t(loc, "Kod", "Code", "Kod"));
        cols.put("indicator", ReportDoc.t(loc, "Gösterge", "Indicator", "Göstərici"));
        cols.put("value", ReportDoc.t(loc, "Değer", "Value", "Dəyər"));
        cols.put("years", ReportDoc.t(loc, "Yıllar", "Years", "İllər"));
        cols.put("source", ReportDoc.t(loc, "Kaynak", "Source", "Mənbə"));
        cols.put("metric", ReportDoc.t(loc, "Metrik", "Metric", "Metrik"));
        cols.put("set", ReportDoc.t(loc, "Küme", "Set", "Küme"));
        cols.put("coverage", ReportDoc.t(loc, "Kapsama", "Coverage", "Əhatə"));
        cols.put("note", ReportDoc.t(loc, "Not", "Note", "Qeyd"));
        doc.sections.add(ReportDoc.Section.table(def.kind() == ReportCatalog.Kind.OFFICIAL_UIDR ? OfficialIndicators.UIDR_VERSION
                : OfficialIndicators.KIDR_VERSION, null, cols, rows));
        commonHeader(doc, caller, new ReportCatalog.Params(params.unit(), y, y, params.period(), params.counting(),
                params.citationSource(), params.set(), null, null, null), loc, firstMeta);
        doc.header.put(ReportDoc.t(loc, "Şablon", "Template", "Şablon"), def.kind() == ReportCatalog.Kind.OFFICIAL_UIDR
                ? OfficialIndicators.UIDR_VERSION : OfficialIndicators.KIDR_VERSION);
    }

    private static String status(OfficialIndicators.Status s, String loc) {
        return switch (s) {
            case ULTRA -> ReportDoc.t(loc, "Ultra hesabı", "Computed by Ultra", "Ultra hesablaması");
            case MANUAL -> ReportDoc.t(loc, "Elle giriş gerekir", "Manual entry required", "Əl ilə daxil edilməlidir");
            case NOT_AVAILABLE -> ReportDoc.t(loc, "Veri yok", "Not available", "Məlumat yoxdur");
        };
    }

    // ------------------------------------------------------------------ academic CV

    private void cv(UltraPrincipal p, ReportCatalog.Params params, String loc, ReportDoc doc) {
        UUID person = params.person() == null ? p.personId() : params.person();
        if (person == null) {
            throw new DomainException.Invalid("person_required", "person");
        }
        boolean self = person.equals(p.personId());
        if (!self) {
            StatsAccess.Caller caller = engine.access().resolve(p);
            String path = engine.access().personPath(person).orElseThrow(() -> new DomainException.NotFound("Person", person));
            if (!caller.has(Permission.REPORTS_RUN) || !caller.covers(Permission.STATS_NAMED, path)) {
                throw new DomainException.Forbidden("out_of_scope", "The person is outside the caller's named scope");
            }
        }
        AcademicCv.Format format = "yok".equalsIgnoreCase(params.cvFormat()) ? AcademicCv.Format.YOK : AcademicCv.Format.INSTITUTION;
        AcademicCv.Style style = "chicago".equalsIgnoreCase(params.style()) ? AcademicCv.Style.CHICAGO : AcademicCv.Style.APA;
        int now = LocalDate.now(clock).getYear();
        AcademicCv.build(jdbc, person, format, style, loc, doc, metric -> {
            Map<String, Object> filters = new HashMap<>();
            filters.put("person", person.toString());
            if (metric.equals("act.total")) {
                filters.put("year", List.of(1950, now));
            }
            Map<String, Object> options = metric.equals("pub.count") ? Map.of("set", "E3") : Map.of();
            if (self) {
                QuerySpec spec = engine.spec(metric, filters, List.of(), options);
                Ctx ctx = engine.selfContext(person, spec, loc);
                return drillAll(engine.registry().require(metric), ctx);
            }
            QueryEngine.Prepared prep = engine.prepare(p, new QueryEngine.Request(metric, filters, List.of(), options, 0, 500),
                    QueryEngine.Mode.EXPORT);
            return engine.drillAll(prep);
        });
        doc.header.put(ReportDoc.t(loc, "Biçim", "Format", "Format"), format == AcademicCv.Format.YOK
                ? ReportDoc.t(loc, "YÖK akademik özgeçmiş benzeri", "YÖK academic CV-like", "YÖK formatına bənzər")
                : ReportDoc.t(loc, "Kurum formatı", "Institution format", "Təşkilat formatı"));
        doc.header.put(ReportDoc.t(loc, "Eser kümesi", "Work set", "Əsər küməsi"), ReportDoc.t(loc,
                "E3 (kariyer; onaylı, geri çekilmemiş eserler)", "E3 (career; approved, non-retracted works)", "E3 (karyera)"));
        doc.header.put(ReportDoc.t(loc, "Veri", "Data", "Məlumat"), ReportDoc.t(loc, "canlı", "live", "canlı"));
    }

    private static List<Map<String, Object>> drillAll(Metric m, Ctx ctx) {
        List<Map<String, Object>> all = new ArrayList<>();
        for (int page = 0; ; page++) {
            Metric.Drill d = m.drill(ctx.with(new QuerySpec(ctx.q.metric(), ctx.f(), ctx.q.groupBy(), ctx.o(), page, 500)));
            all.addAll(d.rows());
            if (d.rows().size() < 500 || all.size() >= d.total()) {
                return all;
            }
        }
    }

    // ------------------------------------------------------------------ subscriptions (§5 "zamanlanmış raporlar")

    List<Map<String, Object>> subscriptions(UUID userId) {
        return jdbc.queryForList("""
                SELECT id, version, report_code AS "reportCode", params::text AS params, format, locale, frequency, next_run_at AS "nextRunAt",
                  last_run_at AS "lastRunAt", active FROM report_subscription WHERE user_id = ? ORDER BY created_at""", userId).stream().map(r -> {
            Map<String, Object> m = new LinkedHashMap<>(r);
            m.put("params", Json.read((String) r.get("params"), MAP));
            return m;
        }).toList();
    }

    UUID subscribe(UltraPrincipal p, String code, Map<String, Object> rawParams, String format, String locale, String frequency) {
        ReportCatalog.Def def = ReportCatalog.require(code);
        if (!allowed(engine.access().resolve(p), p, def)) {
            throw new DomainException.Forbidden("report_not_permitted", code);
        }
        if (!Set.of("WEEKLY", "MONTHLY").contains(frequency)) {
            throw new DomainException.Invalid("invalid_frequency", String.valueOf(frequency));
        }
        String fmt = format == null ? "xlsx" : format;
        if (!Set.of("xlsx", "pdf").contains(fmt)) {
            throw new DomainException.Invalid("invalid_format", fmt);
        }
        ReportCatalog.Params params = ReportCatalog.Params.of(rawParams);
        UUID id = Ids.newId();
        Instant now = Instant.now(clock);
        jdbc.update("""
                INSERT INTO report_subscription (id, user_id, report_code, params, format, locale, frequency, next_run_at, created_at, updated_at)
                VALUES (?, ?, ?, ?::jsonb, ?, ?, ?, ?, ?, ?)""", id, p.userId(), code, Json.write(params.canonical()), fmt,
                Locales.normalize(locale == null ? p.locale() : locale), frequency, Timestamp.from(next(now, frequency)),
                Timestamp.from(now), Timestamp.from(now));
        audit.record(AuditEntry.of("report.subscribe", "ReportSubscription", id).withChanges(Map.of("report", code,
                "frequency", frequency, "params", params.canonical())));
        return id;
    }

    void unsubscribe(UUID userId, UUID id) {
        if (jdbc.update("UPDATE report_subscription SET active = false, updated_at = now() WHERE id = ? AND user_id = ?", id, userId) == 0) {
            throw new DomainException.NotFound("ReportSubscription", id);
        }
        audit.record(AuditEntry.of("report.unsubscribe", "ReportSubscription", id));
    }

    static Instant next(Instant from, String frequency) {
        LocalDate d = from.atZone(ZoneOffset.UTC).toLocalDate();
        LocalDate n = "WEEKLY".equals(frequency) ? d.plusWeeks(1) : d.plusMonths(1).withDayOfMonth(1);
        return n.atTime(6, 0).toInstant(ZoneOffset.UTC);
    }

    @Scheduled(cron = "${app.reports.subscriptions-cron:0 10 6 * * *}")
    @SchedulerLock(name = "report-subscriptions", lockAtMostFor = "PT2H")
    public void scheduledSubscriptions() {
        int n = runDueSubscriptions(Instant.now(clock));
        if (n > 0) {
            log.info("Scheduled reports produced: {}", n);
        }
    }

    /** Runs due subscriptions with the subscriber's own (non-MFA) grants; returns the number of reports e-mailed. */
    int runDueSubscriptions(Instant now) {
        int sent = 0;
        for (Map<String, Object> s : jdbc.queryForList("SELECT * FROM report_subscription WHERE active AND next_run_at <= ?",
                Timestamp.from(now))) {
            UUID id = (UUID) s.get("id");
            UUID userId = (UUID) s.get("user_id");
            String frequency = (String) s.get("frequency");
            jdbc.update("UPDATE report_subscription SET last_run_at = ?, next_run_at = ? WHERE id = ?", Timestamp.from(now),
                    Timestamp.from(next(now, frequency)), id);
            var user = users.find(userId).filter(u -> "ACTIVE".equals(u.status()));
            if (user.isEmpty()) {
                continue;
            }
            var u = user.get();
            String loc = (String) s.get("locale");
            UltraPrincipal principal = new UltraPrincipal(u.id(), u.email(), u.displayName(), loc, u.personId(), false);
            String code = (String) s.get("report_code");
            try {
                Map<String, Object> params = Json.read(String.valueOf(s.get("params")), MAP);
                Outcome o = run(principal, code, params, (String) s.get("format"), loc, true);
                jdbc.update("UPDATE report_job SET subscription_id = ? WHERE id = ?", id, o.jobId());
                waitFor(o.jobId());
                Map<String, Object> job = jdbc.queryForMap("SELECT status, expires_at FROM report_job WHERE id = ?", o.jobId());
                if (!"DONE".equals(job.get("status"))) {
                    continue;
                }
                ReportCatalog.Def def = ReportCatalog.require(code);
                boolean queued = mailer.sendNonEssential(Mailer.CATEGORY_STATISTICS, "report.ready", loc, u.email(), Map.of(
                        "name", u.displayName(), "report", def.title().resolve(loc), "period", periodLabel(params, loc),
                        "expires", ((Timestamp) job.get("expires_at")).toInstant().atZone(ZoneOffset.UTC).toLocalDate().toString(),
                        "link", appSettings.publicBaseUrl() + "/" + loc + "/panel/reports?job=" + o.jobId()));
                sent += queued ? 1 : 0;
            } catch (DomainException e) {
                log.info("Scheduled report {} for {} skipped: {}", code, userId, e.getCode());
            }
        }
        return sent;
    }

    private void waitFor(UUID job) {
        for (int i = 0; i < 1200; i++) {
            String status = jdbc.queryForObject("SELECT status FROM report_job WHERE id = ?", String.class, job);
            if (!"RUNNING".equals(status) && !"QUEUED".equals(status)) {
                return;
            }
            try {
                Thread.sleep(250);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                return;
            }
        }
    }

    private static String periodLabel(Map<String, Object> params, String loc) {
        Object from = params.get("yearFrom");
        Object to = params.get("yearTo");
        if (params.get("period") != null) {
            return String.valueOf(params.get("period"));
        }
        if (from == null && to == null) {
            return ReportDoc.t(loc, "içinde bulunulan yıl", "current year", "cari il");
        }
        return (from == null ? to : from) + "–" + (to == null ? from : to);
    }

    static LocalizedText label(ReportCatalog.Def d) {
        return d.title();
    }
}
