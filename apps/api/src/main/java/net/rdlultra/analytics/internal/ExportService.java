package net.rdlultra.analytics.internal;

import net.rdlultra.access.Permission;
import net.rdlultra.audit.AuditEntry;
import net.rdlultra.audit.AuditLog;
import net.rdlultra.shared.domain.DomainException;
import net.rdlultra.shared.json.Json;
import net.rdlultra.shared.security.UltraPrincipal;
import org.springframework.stereotype.Service;

import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Exports (istatistik.md §3.3, roller §1.6): same query object as the card; XLSX carries a data sheet
 * and a "Definitions & filters" sheet; every file carries a user + timestamp watermark and every
 * export is audited. Named rows need stats.export.named in addition to the named level.
 */
@Service
class ExportService {

    record File(String filename, String contentType, byte[] content) {
    }

    private final QueryEngine engine;
    private final AuditLog audit;
    private final Clock clock;

    ExportService(QueryEngine engine, AuditLog audit, Clock clock) {
        this.engine = engine;
        this.audit = audit;
        this.clock = clock;
    }

    File export(UltraPrincipal principal, QueryEngine.Request req) {
        QueryEngine.Prepared p = engine.prepare(principal, req, QueryEngine.Mode.EXPORT);
        Ctx c = p.ctx();
        if (!p.caller().coversScope(Permission.STATS_EXPORT, c.scope)) {
            throw new DomainException.Forbidden("export_not_permitted", "stats.export required for the whole scope");
        }
        boolean includeRows = c.o().includeRows();
        if (includeRows && (!c.scope.named() || !p.caller().coversScope(Permission.STATS_EXPORT_NAMED, c.scope)
                || p.metric().def().cls() == Metric.DataClass.S2)) {
            throw new DomainException.Forbidden("named_export_not_permitted", "stats.export.named required");
        }
        Map<String, Object> result = engine.run(p);
        @SuppressWarnings("unchecked")
        List<Map<String, Object>> rows = (List<Map<String, Object>>) result.get("rows");
        @SuppressWarnings("unchecked")
        Map<String, Object> meta = (Map<String, Object>) result.get("meta");
        List<Map<String, Object>> detail = includeRows && p.metric().def().drill() ? engine.drillAll(p) : List.of();
        String watermark = "Exported by " + principal.email() + " at " + Instant.now(clock);

        List<Map<String, Object>> defs = new ArrayList<>();
        @SuppressWarnings("unchecked")
        Map<String, Object> definition = (Map<String, Object>) meta.get("definition");
        add(defs, "watermark", watermark);
        add(defs, "metric", definition.get("code"));
        add(defs, "label", definition.get("label"));
        add(defs, "definition", definition.get("description"));
        add(defs, "set", definition.get("set"));
        add(defs, "dataClass", definition.get("dataClass"));
        add(defs, "counting", meta.get("counting"));
        add(defs, "citationSource", meta.get("citationSource"));
        add(defs, "quartileSource", meta.get("quartileSource"));
        add(defs, "filters", Json.write(meta.get("filters")));
        add(defs, "groupBy", String.join(", ", p.spec().groupBy()));
        add(defs, "scope", meta.get("scope"));
        add(defs, "level", meta.get("level"));
        add(defs, "frozenPeriod", meta.get("frozenPeriod") == null ? "live" : meta.get("frozenPeriod"));
        add(defs, "dataAsOf", meta.get("dataAsOf"));
        add(defs, "dataVersion", Json.write(meta.get("dataVersion")));
        add(defs, "suppressedCells", meta.get("suppressed"));
        add(defs, "rows", rows.size());
        add(defs, "detailRows", detail.size());

        String code = p.metric().def().code();
        String base = code.replace('.', '_') + "_" + Instant.now(clock).toString().replace(":", "").substring(0, 15);
        File file;
        if ("csv".equals(c.o().format())) {
            List<String> header = new ArrayList<>();
            header.add(watermark);
            header.add("metric=" + code + "; set=" + definition.get("set") + "; counting=" + meta.get("counting")
                    + "; filters=" + Json.write(meta.get("filters")) + "; period=" + (p.period() == null ? "live" : p.period()));
            file = new File(base + ".csv", "text/csv; charset=UTF-8",
                    ExportWriter.csv(header, includeRows ? detail : rows));
        } else {
            List<ExportWriter.Sheet> sheets = new ArrayList<>();
            sheets.add(new ExportWriter.Sheet("Data", rows));
            if (includeRows) {
                sheets.add(new ExportWriter.Sheet("Detail", detail));
            }
            sheets.add(new ExportWriter.Sheet("Definitions & filters", defs));
            file = new File(base + ".xlsx", "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet",
                    ExportWriter.xlsx(sheets));
        }
        Map<String, Object> ch = new LinkedHashMap<>();
        ch.put("format", c.o().format());
        ch.put("filters", c.f().canonical());
        ch.put("groupBy", p.spec().groupBy());
        ch.put("rows", rows.size());
        ch.put("detailRows", detail.size());
        ch.put("named", includeRows);
        ch.put("dataClass", p.metric().def().cls().name());
        audit.record(AuditEntry.of("stats.export", "AnalyticsMetric", code).withChanges(ch));
        return file;
    }

    private static void add(List<Map<String, Object>> rows, String key, Object value) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("field", key);
        m.put("value", value == null ? "" : String.valueOf(value));
        rows.add(m);
    }
}
