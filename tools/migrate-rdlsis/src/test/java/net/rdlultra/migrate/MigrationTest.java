package net.rdlultra.migrate;

import net.rdlultra.migrate.migrate.Migrator;
import net.rdlultra.migrate.report.DiffReport;
import net.rdlultra.migrate.support.TestDbs;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.SQLException;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class MigrationTest {

    static final UUID AYSE = UUID.fromString("11111111-0000-0000-0000-000000000001");
    static final UUID ISMAIL = UUID.fromString("11111111-0000-0000-0000-000000000002");
    static final UUID SULE = UUID.fromString("11111111-0000-0000-0000-000000000003");
    static final UUID ELI = UUID.fromString("11111111-0000-0000-0000-000000000004");
    static final UUID MEHMET = UUID.fromString("11111111-0000-0000-0000-000000000006");
    static final UUID MUH = UUID.fromString("00000000-0000-0000-0000-00000000a002");
    static final UUID MUH_DUP = UUID.fromString("00000000-0000-0000-0000-00000000a003");
    static final UUID ELK = UUID.fromString("00000000-0000-0000-0000-00000000a006");
    static final UUID YZ = UUID.fromString("00000000-0000-0000-0000-00000000a005");

    static TestDbs.Db source;

    @BeforeAll
    static void source() throws Exception {
        source = TestDbs.rdlsisSchema();
        source.exec(Files.readString(Path.of("src/test/resources/fixture/rdlsis-fixture.sql"), StandardCharsets.UTF_8));
    }

    static long count(Connection c, String sql, Object... args) throws SQLException {
        return Db.count(c, sql, args);
    }

    static String one(Connection c, String sql, Object... args) throws SQLException {
        return Db.scalar(c, sql, args);
    }

    @Test
    void migratesPeopleUnitsWorksAndKeepsIdentity(@TempDir Path out) throws Exception {
        TestDbs.Db target = TestDbs.ultra();
        Migrator.Result r = Migrator.run(TestDbs.settings(source, target, out), false);
        assertTrue(r.blocking().isEmpty(), r.blocking().toString());
        try (Connection c = target.open()) {
            // people: UUID kept, MAW join key byte-identical to what rdl-sis sent ("rdl:" + UUID.toString())
            assertEquals("rdl:" + AYSE, one(c, "select maw_external_ref from person where id = ?", AYSE));
            assertEquals("rdl:11111111-0000-0000-0000-000000000004", one(c, "select maw_external_ref from person where id = ?", ELI));
            assertEquals("42", one(c, "select maw_researcher_id from person where id = ?", AYSE));
            assertEquals("Əli", one(c, "select given_name from person where id = ?", ELI));
            assertEquals("eli-hesenov", one(c, "select slug from person where id = ?", ELI));
            assertEquals("ayse-yilmaz-2", one(c, "select slug from person where id = '11111111-0000-0000-0000-000000000007'"));
            assertEquals("LEFT", one(c, "select status from person where id = '11111111-0000-0000-0000-000000000007'"));
            assertEquals(1975L, Long.parseLong(one(c, "select birth_year from person where id = ?", AYSE)));
            assertEquals("female", one(c, "select gender from person where id = ?", AYSE));
            // admin has an account but no person; pending user with yok_id of a profile is skipped
            assertNull(one(c, "select id from person where id = '11111111-0000-0000-0000-000000000005'"));
            assertEquals(1, count(c, "select count(*) from person where given_name = 'Hüseyin' and email is null"));
            assertEquals(1, count(c, "select count(*) from person where given_name = 'Ayşe' and family_name = 'Yılmaz' and email is null"
                    + " and id not in (?, '11111111-0000-0000-0000-000000000007')", AYSE) == 0 ? 1 : 0);

            // accounts: bcrypt kept only where the user really set a password; invitations otherwise
            assertEquals("ACTIVE", one(c, "select status from user_account where id = ?", AYSE));
            assertTrue(one(c, "select password_hash from user_account where id = ?", AYSE).startsWith("{bcrypt}$2a$10$"));
            assertEquals("INVITED", one(c, "select status from user_account where id = ?", MEHMET));
            assertNull(one(c, "select password_hash from user_account where id = ?", MEHMET));
            assertEquals("INVITED", one(c, "select status from user_account where id = ?", SULE));
            assertEquals("SISTEM_YONETICISI", one(c, "select role_code from role_assignment where user_id = '11111111-0000-0000-0000-000000000005'"));

            // units: duplicate merged (end-dated + lineage), children re-parented, ltree path, division type
            assertNotNull(one(c, "select valid_to from org_unit where id = ?", MUH_DUP));
            assertEquals(MUH.toString(), one(c, "select successor_id from unit_lineage where predecessor_id = ? and kind = 'MERGE'", MUH_DUP));
            assertEquals(MUH.toString(), one(c, "select parent_id from org_unit where id = ?", ELK));
            assertEquals("0000000000000000000000000000a001.0000000000000000000000000000a002.0000000000000000000000000000a006",
                    one(c, "select path::text from org_unit where id = ?", ELK));
            assertEquals("core:division", one(c, "select unit_type from org_unit where id = ?", YZ));
            assertEquals("55501", one(c, "select yoksis_id from org_unit where id = '00000000-0000-0000-0000-00000000a004'"));

            // affiliations: unit from users.unit_id, from the merged duplicate, and resolved from profile strings
            assertEquals(MUH.toString(), one(c, "select unit_id from affiliation where person_id = ?", ELI));
            assertEquals(ELK.toString(), one(c, "select unit_id from affiliation where person_id = ?", SULE));
            assertEquals("tr:assistant_professor", one(c, "select staff_position from affiliation where person_id = ?", ELI));
            assertEquals(0, count(c, "select count(*) from affiliation where person_id = ?", MEHMET)); // "Uzman" has no Ultra code
            // dean: appointment + derived role scoped to the faculty
            assertEquals("core:dean", one(c, "select position_code from admin_appointment where person_id = ? limit 1", ISMAIL));
            assertEquals(1, count(c, "select count(*) from role_assignment where user_id = ? and role_code = 'BIRIM_YONETICISI' and scope_unit_id = ? and source = 'APPOINTMENT'",
                    ISMAIL, MUH) >= 1 ? 1 : 0);
            // degree from the education form
            assertEquals("Orta Doğu Teknik Üniversitesi", one(c, "select institution_name from degree where person_id = ?", AYSE));

            // identifiers: normalised, checksum-validated, one owner per value
            assertEquals("0000-0002-1825-0097", one(c, "select value from person_identifier where person_id = ? and scheme = 'orcid'", AYSE));
            assertEquals(0, count(c, "select count(*) from person_identifier where person_id = '11111111-0000-0000-0000-000000000007'"));
            assertEquals(0, count(c, "select count(*) from person_identifier where person_id = ?", SULE)); // bad checksum
            assertEquals("0000-0001-5109-3700", one(c, "select value from person_identifier where person_id = ? and scheme = 'orcid'", ISMAIL));

            // publications: duplicate DOI across researchers → one work, both linked and confirmed
            assertEquals(1, count(c, "select count(*) from publication_identifier where scheme = 'doi' and value = '10.1234/abc.2021.001'"));
            String pub = one(c, "select publication_id from publication_identifier where scheme = 'doi' and value = '10.1234/abc.2021.001'");
            assertEquals(2, count(c, "select count(*) from publication_contributor where publication_id = ?::uuid and person_id in (?, ?) and confirmed",
                    pub, AYSE, ISMAIL));
            assertEquals("WOS:000123456700001", one(c, "select value from publication_identifier where publication_id = ?::uuid and scheme = 'wos'", pub));
            assertEquals("501", one(c, "select maw_publication_id from publication where id = ?::uuid", pub));
            assertEquals("MAW", one(c, "select source from publication where id = ?::uuid", pub));
            assertEquals("10", one(c, "select citations from publication_source_metric where publication_id = ?::uuid and source = 'WOS'", pub));
            assertEquals("Q1", one(c, "select best_quartile from publication_quartile where publication_id = ?::uuid and source = 'SJR'", pub));
            assertEquals("wos:sci_e", one(c, "select index_code from publication_index where publication_id = ?::uuid", pub));
            assertEquals("en", one(c, "select language from publication where id = ?::uuid", pub));
            assertEquals("core:journal_article", one(c, "select record_type_code from publication where id = ?::uuid", pub));
            assertTrue(one(c, "select extra::text from publication where id = ?::uuid", pub).contains("wos:sci_e"));
            // the researcher's edited title differs from the harvested one → MANUAL; untouched venue → MAW
            assertEquals("MANUAL", one(c, "select field_provenance->>'title' from publication where id = ?::uuid", pub));
            assertEquals("MAW", one(c, "select field_provenance->>'venue' from publication where id = ?::uuid", pub));
            // staged-only works of two researchers with the same DOI → one work; co-author link from publication_authors
            String sensors = one(c, "select publication_id from publication_identifier where scheme = 'doi' and value = '10.5555/xyz.2020.77'");
            assertEquals(2, count(c, "select count(*) from publication_contributor where publication_id = ?::uuid and person_id in (?, ?)", sensors, SULE, ELI));
            assertEquals("5", one(c, "select citations from publication_source_metric where publication_id = ?::uuid and source = 'SCOPUS'", sensors));
            // manual conference paper: MANUAL provenance and source
            String conf = one(c, "select id from publication where title->>'tr' = 'Akıllı şebekelerde enerji tahmini'");
            assertEquals("MANUAL", one(c, "select source from publication where id = ?::uuid", conf));
            assertEquals("core:national", one(c, "select scope from publication where id = ?::uuid", conf));
            assertEquals("2022-09-15", one(c, "select publication_date from publication where id = ?::uuid", conf));
            // corrigendum relation and pending candidates not migrated
            assertEquals(1, count(c, "select count(*) from publication_relation where kind = 'CORRECTION_OF' and to_id = ?::uuid", pub));
            // one record type per rdl-sis category: the corrigendum keeps its own form, formerly dropped fields are kept
            assertEquals("core:corrigendum", one(c, "select p.record_type_code from publication p join publication_relation r on r.from_id = p.id"
                    + " where r.kind = 'CORRECTION_OF' and r.to_id = ?::uuid", pub));
            assertTrue(one(c, "select extra::text from publication where id = ?::uuid", pub).contains("Vaswani"));
            assertTrue(one(c, "select extra::text from publication where id = ?::uuid", conf).contains("core:oral"));
            String book = one(c, "select id from publication where title->>'tr' = 'Kimyada Hesaplamalı Yöntemler'");
            assertEquals("core:book", one(c, "select record_type_code from publication where id = ?::uuid", book));
            assertTrue(one(c, "select extra::text from publication where id = ?::uuid", book).contains("Ali Veli"));
            assertEquals("core:grant_contract", one(c, "select record_type_code from cv_record where funder = 'European Commission'"));
            assertEquals(0, count(c, "select count(*) from publication_identifier where value = '10.7777/pending.1'"));
            assertEquals(5, count(c, "select count(*) from publication"));

            // records: shared patent → one record, two inventors; projects; money only when structured
            assertEquals(1, count(c, "select count(*) from cv_record where core_kind = 'INTELLECTUAL_PROPERTY'"));
            assertEquals(2, count(c, "select count(*) from record_participant p join cv_record r on r.id = p.record_id "
                    + "where r.core_kind = 'INTELLECTUAL_PROPERTY' and p.person_id in (?, ?)", AYSE, ISMAIL));
            assertEquals("core:patent", one(c, "select sub_type from cv_record where core_kind = 'INTELLECTUAL_PROPERTY'"));
            assertEquals("core:granted", one(c, "select status_code from cv_record where core_kind = 'INTELLECTUAL_PROPERTY'"));
            assertEquals(4, count(c, "select count(*) from cv_record where core_kind = 'PROJECT'"));
            assertEquals("75000.00 USD", one(c, "select amount || ' ' || currency from cv_record where funder = 'Azerbaijan Science Foundation'"));
            assertEquals("250000.00 EUR", one(c, "select amount || ' ' || currency from cv_record where funder = 'European Commission'"));
            assertEquals("500000.00 TRY", one(c, "select amount || ' ' || currency from cv_record where grant_number = '120E123'"));
            assertNull(one(c, "select amount from cv_record where title->>'tr' = 'Türkçe NLP altyapısı'"));
            assertEquals("core:co_principal_investigator", one(c, "select role_code from cv_record where title->>'tr' = 'Türkçe NLP altyapısı'"));
            assertEquals("tr:tubitak_1001", one(c, "select programme_code from cv_record where title->>'tr' = 'Türkçe NLP altyapısı'"));
            assertEquals("2023-2024", one(c, "select academic_year from cv_record where core_kind = 'TEACHING'"));
            assertEquals("core:fall", one(c, "select semester_code from cv_record where core_kind = 'TEACHING'"));

            // rejection memory, MAW baseline, redirects
            assertEquals(1, count(c, "select count(*) from rejected_match where person_id = ? and wos_ut = 'WOS:000999999900001' and reason = 'NOT_MINE'", AYSE));
            assertEquals(1, count(c, "select count(*) from rejected_match where person_id = ? and doi = '10.9999/rej.1'", AYSE));
            assertEquals(1, count(c, "select count(*) from rejected_match where person_id = ? and doi is null and reason = 'OTHER'", ISMAIL));
            assertEquals("true", one(c, "select baseline_seeded::text from maw_sync_state where person_id = ?", AYSE));
            assertEquals("2026-10-01 09:49:30+00", one(c, "select to_char(watermark at time zone 'UTC', 'YYYY-MM-DD HH24:MI:SS') || '+00' from maw_sync_state where person_id = ?", AYSE));
            assertEquals("true", one(c, "select baseline_seeded::text from maw_sync_state where person_id = ?", SULE));
            assertNull(one(c, "select person_id from maw_sync_state where person_id = ?", MEHMET));
            // A1: locale-less on both sides, one row per legacy path (not one per locale)
            assertEquals("/researchers/eli-hesenov", one(c, "select to_path from url_redirect where from_path = '/researcher/li-h-s-nov'"));
            assertEquals("LEGACY_RDLSIS", one(c, "select reason from url_redirect where from_path = '/researcher/li-h-s-nov'"));
            assertEquals("/researchers/ayse-yilmaz", one(c, "select to_path from url_redirect where from_path = '/researcher/ayse-yilmaz'"));
            assertEquals(0, count(c, "select count(*) from url_redirect where from_path ~ '^/(tr|en|az)(/|$)' or to_path ~ '^/(tr|en|az)(/|$)'"));
            assertEquals("/units/muhendislik-fakultesi", one(c, "select to_path from url_redirect where from_path = '/unit/" + MUH_DUP + "'"));
            assertEquals("/pages/about", one(c, "select to_path from url_redirect where from_path = '/about'"));
            assertNull(one(c, "select to_path from url_redirect where from_path = '/researchers'")); // identical path
            assertEquals(6 + 8 + 1, count(c, "select count(*) from url_redirect where reason = 'LEGACY_RDLSIS'"));
        }

        // nothing silently dropped: unmappables are reported with entity id and raw value
        List<Issues.Issue> issues = r.issues().all();
        assertTrue(has(issues, "22222222-0000-0000-0000-000000000007", "MONEY_NOT_STRUCTURED", "1.500.000 TL"));
        assertTrue(has(issues, "11111111-0000-0000-0000-000000000003", "ORCID_INVALID_OR_CHECKSUM", "0000-0002-1825-0098"));
        assertTrue(has(issues, "11111111-0000-0000-0000-000000000007", "IDENTIFIER_TAKEN", "0000-0002-1825-0097"));
        assertTrue(has(issues, "22222222-0000-0000-0000-000000000015", "NO_ULTRA_TABLE_LANGUAGE_PROFICIENCY", null));
        assertTrue(has(issues, "22222222-0000-0000-0000-000000000014", "K19_INCENTIVE_SCORING_OUT_OF_SCOPE", null));
        assertTrue(has(issues, "22222222-0000-0000-0000-000000000020", "CATEGORY_UNKNOWN", "legacy_misc"));
        // co-editors are a field of the book form now (formerly UNMAPPED)
        assertFalse(has(issues, "22222222-0000-0000-0000-000000000005", "UNMAPPED_FIELD", "Ali Veli"));
        java.util.Set<String> recordEntries = java.util.stream.Stream.of("01", "02", "03", "05", "06", "07", "08", "09", "10", "11", "12", "13", "18", "19")
                .map(n -> "22222222-0000-0000-0000-0000000000" + n).collect(java.util.stream.Collectors.toSet());
        assertFalse(issues.stream().anyMatch(i -> "UNMAPPED_FIELD".equals(i.code()) && recordEntries.contains(i.oldId())),
                "every rdl-sis form field of a record/publication category has a target");
        assertTrue(has(issues, "11111111-0000-0000-0000-000000000006", "STAFF_POSITION_NO_ULTRA_CODE", null));
        assertTrue(has(issues, "11111111-0000-0000-0000-000000000001", "TITLE_CONFERRED_DATE_UNKNOWN", "Prof. Dr."));
        assertTrue(has(issues, "11111111-0000-0000-0000-000000000001", "NO_ULTRA_CONTACT_FIELD", "+90 312 000 0000"));
        assertTrue(has(issues, "88888888-0000-0000-0000-000000000002", "NATIONAL_ID_NOT_MIGRATED", null));
        assertTrue(issues.stream().anyMatch(i -> "REQUIRED_FIELD_MISSING".equals(i.code()) && i.severity() == Issues.Severity.INCOMPLETE));
        assertTrue(issues.stream().anyMatch(i -> "DUPLICATE_UNIT_MERGED".equals(i.code())));
        assertTrue(issues.stream().anyMatch(i -> "PENDING_NOT_MIGRATED".equals(i.code())));

        // the difference report explains every difference
        for (DiffReport.Row row : r.report()) {
            long explained = row.reasons().values().stream().mapToLong(Long::longValue).sum();
            assertEquals(row.rdl() - row.ultra(), explained, "unexplained difference in " + row);
        }
        DiffReport.Row woS = r.report().stream().filter(x -> x.metric().equals("citations.publication") && x.dimension().equals("WOS"))
                .findFirst().orElseThrow();
        assertEquals(19, woS.rdl());
        assertEquals(10, woS.ultra());
        assertTrue(woS.reasons().keySet().stream().anyMatch(k -> k.startsWith("DOUBLE_COUNTING_FIXED")));
        String md = Files.readString(out.resolve("migrate/report.md"));
        assertTrue(md.contains("fark açıklama raporu"));
        assertTrue(md.contains("pub_article"));
        String csv = Files.readString(out.resolve("migrate/issues.csv"));
        assertTrue(csv.contains("MONEY_NOT_STRUCTURED"));
        assertTrue(Files.readString(out.resolve("migrate/coverage.csv")).lines().count() >= 94); // header + 93 categories
        // keep the fixture report as build evidence (target/fixture-report)
        Path keep = Path.of("target/fixture-report");
        Files.createDirectories(keep);
        try (var files = Files.list(out.resolve("migrate"))) {
            for (Path f : files.toList()) {
                Files.copy(f, keep.resolve(f.getFileName()), java.nio.file.StandardCopyOption.REPLACE_EXISTING);
            }
        }
    }

    @Test
    void rerunIsIdempotentAndResumable(@TempDir Path out) throws Exception {
        TestDbs.Db target = TestDbs.ultra();
        Settings s = TestDbs.settings(source, target, out);
        Migrator.run(s, false);
        Map<String, Long> before = tableCounts(target);
        Migrator.Result second = Migrator.run(s, false);
        assertEquals(before, tableCounts(target));
        long writes = second.counts().values().stream().flatMap(m -> m.entrySet().stream())
                .filter(e -> e.getKey().endsWith(".created") || e.getKey().endsWith(".updated")).mapToLong(Map.Entry::getValue).sum();
        assertEquals(0, writes, "second run wrote: " + second.counts());
        try (Connection c = target.open()) {
            assertEquals(2, count(c, "select count(*) from migrate_rdlsis.run where status = 'DONE'"));
            // an edit made in Ultra after migration is never overwritten by a later run
            Db.update(c, "update person set given_name = 'Ayşe Nur', version = 1 where id = ?", AYSE);
            Db.update(c, "delete from migrate_rdlsis.migration_map where entity = 'unit' and old_id = '00000000-0000-0000-0000-00000000a008'");
        }
        source.exec("update researcher_profiles set biography = 'Yeni biyografi' where user_id = '" + AYSE + "'");
        try {
            Migrator.Result third = Migrator.run(s, false);
            try (Connection c = target.open()) {
                assertEquals("Ayşe Nur", one(c, "select given_name from person where id = ?", AYSE));
                assertEquals(1, count(c, "select count(*) from org_unit where id = '00000000-0000-0000-0000-00000000a008'"));
            }
            assertTrue(third.issues().all().stream().anyMatch(i -> "EDITED_IN_ULTRA".equals(i.code()) && AYSE.toString().equals(i.oldId())));
            assertEquals(before, tableCounts(target));
        } finally {
            source.exec("update researcher_profiles set biography = 'Doğal dil işleme üzerine çalışır.' where user_id = '" + AYSE + "'");
        }
    }

    @Test
    void planIsADryRun(@TempDir Path out) throws Exception {
        TestDbs.Db target = TestDbs.ultra();
        Migrator.Result r = Migrator.run(TestDbs.settings(source, target, out), true);
        assertTrue(r.counts().get("people").getOrDefault("person.created", 0) >= 6);
        try (Connection c = target.open()) {
            assertEquals(0, count(c, "select count(*) from person"));
            assertEquals(0, count(c, "select count(*) from information_schema.schemata where schema_name = 'migrate_rdlsis'"));
        }
        assertTrue(Files.exists(out.resolve("plan/report.md")));
        assertTrue(Files.readString(out.resolve("plan/report.md")).contains("DRY RUN"));
    }

    @Test
    void preflightBlocksWithoutCatalogue(@TempDir Path out) throws Exception {
        TestDbs.Db target = TestDbs.ultraWithoutCatalog();
        Settings s = TestDbs.settings(source, target, out);
        assertThrows(IllegalStateException.class, () -> Migrator.run(s, false));
        Migrator.Result plan = Migrator.run(s, true);
        assertFalse(plan.blocking().isEmpty());
    }

    @Test
    void sourceConnectionIsReadOnly(@TempDir Path out) throws Exception {
        Settings s = TestDbs.settings(source, null, out);
        try (Connection c = Db.openSourceReadOnly(s)) {
            SQLException e = assertThrows(SQLException.class, () -> Db.update(c, "update users set first_name = 'x'"));
            assertTrue(e.getMessage().contains("read-only"), e.getMessage());
            c.rollback();
        }
    }

    @Test
    void reportCommandRecomputesFromTarget(@TempDir Path out) throws Exception {
        TestDbs.Db target = TestDbs.ultra();
        Settings s = TestDbs.settings(source, target, out);
        Migrator.run(s, false);
        assertEquals(0, Main.run("report", s));
        String csv = Files.readString(out.resolve("report/metrics.csv"));
        assertFalse(csv.contains("UNEXPLAINED"), csv);
        assertTrue(Files.readString(out.resolve("report/issues.csv")).contains("MONEY_NOT_STRUCTURED"));
    }

    @Test
    @SuppressWarnings("unchecked")
    void everyFixedCodeInTheMappingExistsInUltra() throws Exception {
        TestDbs.Db target = TestDbs.ultra();
        net.rdlultra.migrate.catalog.Catalog catalog = net.rdlultra.migrate.catalog.Catalog.load(TestDbs.ultraCatalog());
        net.rdlultra.migrate.migrate.Mapping mapping = new net.rdlultra.migrate.migrate.Mapping(null);
        try (Connection c = target.open()) {
            net.rdlultra.migrate.catalog.RefData ref = net.rdlultra.migrate.catalog.RefData.fromTarget(c, catalog);
            java.util.List<String> bad = new java.util.ArrayList<>();
            for (String cat : mapping.categoryNames()) {
                Map<String, Object> rule = mapping.category(cat);
                java.util.List<Map<String, Object>> variants = new java.util.ArrayList<>();
                variants.add(rule);
                Json.list(rule.get("routes")).forEach(o -> variants.add(Json.cast(o)));
                for (Map<String, Object> v : variants) {
                    String type = (String) v.get("type");
                    if (type == null) {
                        continue;
                    }
                    var form = catalog.form(type);
                    if (form == null) {
                        bad.add(cat + ": type " + type);
                        continue;
                    }
                    if (v.get("set") instanceof Map<?, ?> set) {
                        ((Map<String, Object>) set).forEach((k, val) -> {
                            var f = form.field(k);
                            if (f != null && "ref".equals(f.type()) && !ref.exists(f.list(), String.valueOf(val))) {
                                bad.add(cat + ": " + k + "=" + val + " not in " + f.list());
                            }
                        });
                    }
                    if (v.get("fields") instanceof Map<?, ?> fields) {
                        ((Map<String, Object>) fields).forEach((oldKey, newKey) -> {
                            if (newKey != null && form.field(newKey.toString().replaceFirst("\\..*$", "")) == null) {
                                bad.add(cat + " → " + type + ": " + oldKey + " → unknown field " + newKey);
                            }
                        });
                    }
                }
            }
            // explicit value crosswalk targets exist too
            mapping.values.forEach((list, m) -> {
                if (m instanceof Map<?, ?> mm) {
                    mm.values().forEach(code -> {
                        if (!ref.exists(list, String.valueOf(code))) {
                            bad.add("value-crosswalk " + list + ": " + code);
                        }
                    });
                }
            });
            assertTrue(bad.isEmpty(), String.join("\n", bad));
        }
    }

    static boolean has(List<Issues.Issue> issues, String oldId, String code, String rawContains) {
        return issues.stream().anyMatch(i -> oldId.equals(i.oldId()) && code.equals(i.code())
                && (rawContains == null || i.raw() != null && i.raw().contains(rawContains)));
    }

    static Map<String, Long> tableCounts(TestDbs.Db db) throws SQLException {
        try (Connection c = db.open()) {
            Map<String, Long> m = new java.util.TreeMap<>();
            for (String t : List.of("person", "user_account", "org_unit", "unit_lineage", "affiliation", "admin_appointment", "degree",
                    "role_assignment", "person_identifier", "publication", "publication_identifier", "publication_contributor",
                    "publication_relation", "publication_source_metric", "cv_record", "record_participant", "rejected_match",
                    "maw_sync_state", "url_redirect", "metric_observation")) {
                m.put(t, count(c, "select count(*) from " + t));
            }
            m.put("map", count(c, "select count(*) from migrate_rdlsis.migration_map"));
            return m;
        }
    }
}
