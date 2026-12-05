package net.rdlultra.migrate.migrate;

import net.rdlultra.migrate.Db;
import net.rdlultra.migrate.Issues;
import net.rdlultra.migrate.Json;
import net.rdlultra.migrate.Settings;
import net.rdlultra.migrate.Text;
import net.rdlultra.migrate.catalog.Catalog;
import net.rdlultra.migrate.catalog.RefData;
import net.rdlultra.migrate.report.DiffReport;
import net.rdlultra.migrate.source.SourceData;
import net.rdlultra.migrate.target.MapStore;

import java.io.IOException;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * Runs the migration phases in dependency order. {@code plan} executes exactly the same code in a
 * single target transaction that is rolled back at the end (true dry run, real constraint checks).
 */
public final class Migrator {

    public record Result(UUID runId, Issues issues, Map<String, Map<String, Integer>> counts, List<DiffReport.Row> report,
                         List<String> blocking, Path outDir, CodeMap codeMap, List<String[]> coverage, String fingerprint) {
    }

    private static final List<String> PHASES = List.of("preflight", UnitPhase.PHASE, PeoplePhase.PHASE, PublicationPhase.PHASE,
            RecordPhase.PHASE, "rejections", "baseline", "redirects");

    private Migrator() {
    }

    public static Result run(Settings s, boolean plan) throws SQLException, IOException {
        if (s.snapshot != null) {
            // panel (O9): the source was read once into an encrypted snapshot; this process never connects to rdl-sis
            SourceData data = new SourceData(net.rdlultra.migrate.panel.Snapshot.read(s.snapshot, s.snapshotKey));
            try (Connection target = Db.openTarget(s)) {
                return run(s, plan, data, target);
            }
        }
        try (Connection source = Db.openSourceReadOnly(s); Connection target = Db.openTarget(s)) {
            SourceData data = SourceData.read(source);
            return run(s, plan, data, target);
        }
    }

    private static void phase(Settings s, String name) {
        if (s.phaseMarkers) {
            System.out.println("@@phase " + name);
            System.out.flush();
        }
    }

    public static Result run(Settings s, boolean plan, SourceData data, Connection target) throws SQLException, IOException {
        Catalog catalog = Catalog.load(s.catalogDir);
        Mapping mapping = new Mapping(s.mappingOverrides);
        CodeMap codeMap = CodeMap.load(s.codeMapFile);
        Issues issues = new Issues();
        phase(s, "preflight");
        issues.phase("preflight");
        List<String> blocking = preflight(target);
        if (!blocking.isEmpty()) {
            target.rollback();
            if (!plan) {
                throw new IllegalStateException("target not ready: " + String.join("; ", blocking));
            }
            blocking.forEach(b -> issues.add("target", "-", null, "PREFLIGHT_BLOCKING", Issues.Severity.UNMAPPABLE, null, b));
            return new Result(null, issues, Map.of(), List.of(), blocking, null, codeMap, List.of(), data.fingerprint);
        }
        MapStore.ensureSchema(target);
        if (!plan) {
            target.commit();
        }
        UUID runId = Text.uuid7();
        MapStore map = new MapStore(target, runId);
        Map<String, Object> options = new LinkedHashMap<>();
        options.put("locale", s.locale);
        options.put("passwords", s.passwords);
        options.put("migrationDate", s.migrationDate.toString());
        options.put("catalog", s.catalogDir.toAbsolutePath().normalize().toString());
        map.startRun(plan ? "plan" : "migrate", data.fingerprint, options);
        if (!plan) {
            target.commit();
        }
        RefData ref = RefData.fromTarget(target, catalog);
        Ctx ctx = new Ctx(s, data, target, map, issues, catalog, ref, mapping, !plan);
        ctx.codeMap = codeMap;
        try {
            phase(s, UnitPhase.PHASE);
            new UnitPhase(ctx).run();
            phase(s, PeoplePhase.PHASE);
            new PeoplePhase(ctx).run();
            phase(s, PublicationPhase.PHASE);
            new PublicationPhase(ctx).run();
            phase(s, RecordPhase.PHASE);
            new RecordPhase(ctx).run();
            AftercarePhase after = new AftercarePhase(ctx);
            phase(s, "rejections");
            after.rejections();
            phase(s, "baseline");
            after.baseline();
            phase(s, "redirects");
            after.redirects();
            phase(s, "report");
            if (!plan) {
                codeMap.persist(map);
            }
            for (String p : PHASES) {
                map.writeIssues(p, issues.all());
            }
            Db.update(target, """
                    insert into audit_event (id, occurred_at, action, entity_type, entity_id, changes, reason)
                    values (?,?,?,?,?,?::jsonb,?)""", Text.uuid7(), ctx.now, plan ? "migration.rdlsis.plan" : "migration.rdlsis.run",
                    "Migration", runId.toString(), Json.write(ctx.counts), "rdl-sis → Ultra migration (tools/migrate-rdlsis)");
            DiffReport report = new DiffReport(data, target, mapping).compute();
            Path out = s.outDir.resolve(plan ? "plan" : "migrate");
            String header = (plan ? "**DRY RUN (plan)** — nothing was written; the target transaction was rolled back.\n\n" : "")
                    + "Run `" + runId + "` · migration date " + s.migrationDate + " · source fingerprint `" + data.fingerprint + "`";
            report.write(out, issues.all(), ctx.counts, header);
            Map<String, Object> counts = new LinkedHashMap<>(ctx.counts);
            counts.put("issues", issues.summary());
            map.finishRun(plan ? "PLANNED" : "DONE", counts);
            if (plan) {
                target.rollback();
            } else {
                target.commit();
            }
            return new Result(runId, issues, ctx.counts, report.rows(), blocking, out, codeMap, report.coverageRows(), data.fingerprint);
        } catch (SQLException | RuntimeException | IOException e) {
            target.rollback();
            if (!plan) {
                try {
                    map.finishRun("FAILED", Map.of("error", String.valueOf(e.getMessage())));
                    target.commit();
                } catch (SQLException ignored) {
                    target.rollback();
                }
            }
            throw e;
        }
    }

    /** Problems that make a migration pointless (Ultra not migrated / catalogue not installed). */
    static List<String> preflight(Connection target) throws SQLException {
        List<String> out = new ArrayList<>();
        for (String t : List.of("person", "org_unit", "user_account", "publication", "cv_record", "url_redirect", "maw_sync_state",
                "rejected_match", "ref_item", "record_type", "form_definition")) {
            if (!Db.tableExists(target, t)) {
                out.add("table " + t + " missing (run Ultra's Flyway migrations first)");
            }
        }
        if (!out.isEmpty()) {
            return out;
        }
        if (Db.count(target, "select count(*) from ref_item where list_code = 'unit_type'") == 0) {
            out.add("reference data missing (V3 seed)");
        }
        if (Db.count(target, "select count(*) from form_definition where status = 'PUBLISHED'") == 0) {
            out.add("no published record types: install the default catalogue in Ultra first "
                    + "(POST /api/v1/admin/forms/catalog/install?region=TR|AZ)");
        }
        return out;
    }
}
