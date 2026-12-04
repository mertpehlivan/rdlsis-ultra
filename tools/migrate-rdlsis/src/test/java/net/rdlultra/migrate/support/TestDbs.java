package net.rdlultra.migrate.support;

import net.rdlultra.migrate.Settings;
import org.flywaydb.core.Flyway;
import org.testcontainers.postgresql.PostgreSQLContainer;

import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Two PostgreSQL containers for the whole test JVM: rdl-sis' version (15) as the source and
 * Ultra's (17) as the target. Each test gets fresh databases: the source schema is built from
 * rdl-sis' own Flyway scripts (read from the rdl-sis checkout, never modified), the target schema
 * from Ultra's scripts (filesystem location, apps/api is not built).
 */
public final class TestDbs {

    private static final PostgreSQLContainer SOURCE = new PostgreSQLContainer("postgres:15-alpine");
    private static final PostgreSQLContainer TARGET = new PostgreSQLContainer("postgres:17-alpine");
    private static final AtomicInteger SEQ = new AtomicInteger();

    private static final java.util.logging.Logger FLYWAY_LOG = java.util.logging.Logger.getLogger("org.flywaydb");

    static {
        FLYWAY_LOG.setLevel(java.util.logging.Level.WARNING);
        SOURCE.start();
        TARGET.start();
    }

    private TestDbs() {
    }

    public static Path rdlsisMigrations() {
        return existing(System.getProperty("rdlsis.migrations", "../../../rdl-sis/backend/src/main/resources/db/migration"));
    }

    public static Path ultraMigrations() {
        return existing(System.getProperty("ultra.migrations", "../../apps/api/src/main/resources/db/migration"));
    }

    public static Path ultraCatalog() {
        return existing(System.getProperty("ultra.catalog", "../../catalog"));
    }

    private static Path existing(String p) {
        Path path = Path.of(p).toAbsolutePath().normalize();
        if (!Files.isDirectory(path)) {
            throw new IllegalStateException("missing directory " + path);
        }
        return path;
    }

    public record Db(String url, String user, String password) {
        public Connection open() throws SQLException {
            return DriverManager.getConnection(url, user, password);
        }

        public void exec(String sql) throws SQLException {
            try (Connection c = open(); Statement s = c.createStatement()) {
                s.execute(sql);
            }
        }
    }

    private static Db create(PostgreSQLContainer pg, String prefix) throws SQLException {
        String name = prefix + "_" + SEQ.incrementAndGet();
        try (Connection c = DriverManager.getConnection(pg.getJdbcUrl(), pg.getUsername(), pg.getPassword());
             Statement s = c.createStatement()) {
            s.execute("create database " + name);
        }
        String url = pg.getJdbcUrl().replaceFirst("/[^/?]+(\\?|$)", "/" + name + "$1");
        return new Db(url, pg.getUsername(), pg.getPassword());
    }

    /** Empty database with rdl-sis' schema (V1..V20). */
    public static Db rdlsisSchema() throws SQLException {
        Db db = create(SOURCE, "rdlsis");
        Flyway.configure().dataSource(db.url(), db.user(), db.password())
                .locations("filesystem:" + rdlsisMigrations()).load().migrate();
        return db;
    }

    /** Ultra database: Flyway migrations + default catalogue (TR) + ISO lists, like a freshly set-up Ultra. */
    public static Db ultra() throws Exception {
        Db db = create(TARGET, "ultra");
        Flyway.configure().dataSource(db.url(), db.user(), db.password())
                .locations("filesystem:" + ultraMigrations()).load().migrate();
        try (Connection c = db.open()) {
            CatalogInstall.install(c, ultraCatalog(), "tr");
        }
        return db;
    }

    /** Ultra database with migrations only (no catalogue): preflight must block. */
    public static Db ultraWithoutCatalog() throws SQLException {
        Db db = create(TARGET, "ultra_bare");
        Flyway.configure().dataSource(db.url(), db.user(), db.password())
                .locations("filesystem:" + ultraMigrations()).load().migrate();
        return db;
    }

    public static Settings settings(Db source, Db target, Path out) {
        Settings s = new Settings();
        if (source != null) {
            s.sourceUrl = source.url();
            s.sourceUser = source.user();
            s.sourcePassword = source.password();
        }
        if (target != null) {
            s.targetUrl = target.url();
            s.targetUser = target.user();
            s.targetPassword = target.password();
        }
        s.catalogDir = ultraCatalog();
        s.outDir = out;
        s.migrationDate = java.time.LocalDate.of(2026, 11, 1);
        return s;
    }
}
