package net.rdlultra.migrate;

import net.rdlultra.migrate.extract.Extractor;
import net.rdlultra.migrate.migrate.Mapping;
import net.rdlultra.migrate.migrate.Migrator;
import net.rdlultra.migrate.report.DiffReport;
import net.rdlultra.migrate.source.SourceData;

import java.nio.file.Path;
import java.sql.Connection;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * rdl-sis → RDL Ultra migration tool.
 *
 * <pre>
 *   extract --anonymise   pseudonymised rdl-sis dataset (SQL) for Ultra development
 *   plan                  dry run against the Ultra target (rolled back) + report
 *   migrate               idempotent, resumable migration into the Ultra target + report
 *   report                difference report for the current target state
 * </pre>
 *
 * Connections: RDLSIS_JDBC_URL/USER/PASSWORD (opened read-only), ULTRA_JDBC_URL/USER/PASSWORD.
 */
public final class Main {

    private Main() {
    }

    public static void main(String[] args) throws Exception {
        if (args.length == 0 || args[0].equals("help") || args[0].equals("--help")) {
            usage();
            return;
        }
        int code;
        try {
            code = run(args[0], Settings.from(args, System.getenv()));
        } catch (IllegalArgumentException | IllegalStateException e) {
            System.err.println("error: " + e.getMessage());
            code = e instanceof IllegalStateException ? 2 : 1;
        }
        System.exit(code);
    }

    public static int run(String command, Settings s) throws Exception {
        switch (command) {
            case "extract" -> {
                Extractor.Stats st = Extractor.run(s);
                System.out.println("wrote " + st.file().toAbsolutePath());
                st.counts().forEach((t, n) -> System.out.printf("  %-30s %d%n", t, n));
                return 0;
            }
            case "plan", "migrate" -> {
                Migrator.Result r = Migrator.run(s, command.equals("plan"));
                if (!r.blocking().isEmpty()) {
                    System.out.println("BLOCKING:");
                    r.blocking().forEach(b -> System.out.println("  - " + b));
                    return 2;
                }
                print(r.counts(), r.issues(), r.report());
                System.out.println("report: " + r.outDir().toAbsolutePath());
                return 0;
            }
            case "report" -> {
                try (Connection src = Db.openSourceReadOnly(s); Connection tgt = Db.openTarget(s)) {
                    SourceData data = SourceData.read(src);
                    DiffReport rep = new DiffReport(data, tgt, new Mapping(s.mappingOverrides)).compute();
                    List<Issues.Issue> issues = storedIssues(tgt);
                    Path out = s.outDir.resolve("report");
                    rep.write(out, issues, Map.of(), "Report on the current target state (issues from the latest run of each phase).");
                    tgt.rollback();
                    print(Map.of(), null, rep.rows());
                    System.out.println("report: " + out.toAbsolutePath());
                }
                return 0;
            }
            default -> {
                usage();
                return 1;
            }
        }
    }

    static List<Issues.Issue> storedIssues(Connection tgt) throws java.sql.SQLException {
        List<Issues.Issue> out = new ArrayList<>();
        if (!Db.tableExists(tgt, "migration_map") && Db.count(tgt,
                "select count(*) from information_schema.tables where table_schema = 'migrate_rdlsis' and table_name = 'issue'") == 0) {
            return out;
        }
        for (Map<String, Object> r : Db.rows(tgt, "select * from migrate_rdlsis.issue order by phase, entity, old_id")) {
            out.add(new Issues.Issue((String) r.get("phase"), (String) r.get("entity"), (String) r.get("old_id"), (String) r.get("field"),
                    (String) r.get("code"), Issues.Severity.valueOf((String) r.get("severity")), (String) r.get("raw_value"),
                    (String) r.get("detail")));
        }
        return out;
    }

    private static void print(Map<String, Map<String, Integer>> counts, Issues issues, List<DiffReport.Row> rows) {
        counts.forEach((p, m) -> {
            System.out.println("[" + p + "]");
            m.forEach((k, v) -> System.out.printf("  %-40s %d%n", k, v));
        });
        if (issues != null) {
            System.out.println("issues:");
            for (Issues.Severity sev : Issues.Severity.values()) {
                System.out.printf("  %-12s %d%n", sev, issues.count(sev));
            }
        }
        long unexplained = rows.stream().filter(r -> r.rdl() - r.ultra() - r.reasons().values().stream().mapToLong(Long::longValue).sum() != 0).count();
        System.out.println("report rows: " + rows.size() + (unexplained == 0 ? " (all differences explained)" : " — UNEXPLAINED: " + unexplained));
    }

    private static void usage() {
        System.out.println("""
                migrate-rdlsis <command> [options]

                commands:
                  extract --anonymise     pseudonymised rdl-sis dataset → out/extract/rdlsis-anon.sql (needs ANON_SALT)
                  plan                    dry run into the Ultra target (single transaction, rolled back) → out/plan/
                  migrate                 idempotent, resumable migration → out/migrate/
                  report                  difference report for the current target → out/report/

                connections (environment or --flag):
                  RDLSIS_JDBC_URL / RDLSIS_JDBC_USER / RDLSIS_JDBC_PASSWORD   (--source-url/--source-user/--source-password)
                  ULTRA_JDBC_URL  / ULTRA_JDBC_USER  / ULTRA_JDBC_PASSWORD    (--target-url/--target-user/--target-password)

                options:
                  --catalog <dir>          Ultra catalog directory (default ../../catalog, env ULTRA_CATALOG_DIR)
                  --out <dir>              output directory (default ./out)
                  --locale tr|en|az        original language of migrated free text (default tr)
                  --passwords keep|invite  keep = migrate bcrypt hashes of users who set a password (default)
                  --migration-date <date>  effective date of unit merges (default today)
                  --mapping <file.json>    institution overrides for the mapping tables
                  --baseline-skew-hours 24
                """);
    }
}
