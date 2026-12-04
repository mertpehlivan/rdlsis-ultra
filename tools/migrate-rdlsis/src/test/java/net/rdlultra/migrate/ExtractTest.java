package net.rdlultra.migrate;

import net.rdlultra.migrate.extract.Extractor;
import net.rdlultra.migrate.migrate.Migrator;
import net.rdlultra.migrate.support.TestDbs;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ExtractTest {

    @Test
    void anonymisedDatasetKeepsStructureAndFeedsTheMigration(@TempDir Path out) throws Exception {
        TestDbs.Db source = TestDbs.rdlsisSchema();
        source.exec(Files.readString(Path.of("src/test/resources/fixture/rdlsis-fixture.sql"), StandardCharsets.UTF_8));
        Settings s = TestDbs.settings(source, null, out);
        s.anonymise = true;
        s.anonSalt = "test-salt-0123456789";
        Extractor.Stats st = Extractor.run(s);
        String sql = Files.readString(st.file(), StandardCharsets.UTF_8);
        // no original personal value survives
        for (String secret : List.of("ayse.yilmaz@ornek.edu.tr", "Həsənov", "+90 312 000 0000", "0000-0002-1825-0097", "57203751801",
                "N9qo8uLOickgx2ZMRZoMyeIjZAgcfl7p92ldGxad68LJZdL17lhWy", "John Smith", "Nesrin Akbulut", "1975-04-23", "ZW5jcnlwdGVk",
                "Aynı isimli başka araştırmacı")) {
            assertFalse(sql.contains(secret), "leaked: " + secret);
        }
        // works, units and ids are kept
        assertTrue(sql.contains("Derin öğrenme ile Türkçe metin sınıflandırma"));
        assertTrue(sql.contains("11111111-0000-0000-0000-000000000004"));

        TestDbs.Db anon = TestDbs.rdlsisSchema();
        anon.exec(sql);
        try (Connection a = anon.open(); Connection o = source.open()) {
            for (Map.Entry<String, Integer> e : st.counts().entrySet()) {
                assertEquals(Db.count(o, "select count(*) from " + e.getKey()), Db.count(a, "select count(*) from " + e.getKey()), e.getKey());
            }
            assertNotEquals("Əli", Db.scalar(a, "select first_name from users where id = '11111111-0000-0000-0000-000000000004'"));
            assertTrue(Db.scalar(a, "select email from users where id = '11111111-0000-0000-0000-000000000001'").endsWith("@example.invalid"));
            // deterministic: the same salt gives the same pseudonym
            String fake = Db.scalar(a, "select first_name || ' ' || last_name from users where id = '11111111-0000-0000-0000-000000000001'");
            Settings again = TestDbs.settings(source, null, out.resolve("again"));
            again.anonymise = true;
            again.anonSalt = "test-salt-0123456789";
            assertTrue(Files.readString(Extractor.run(again).file(), StandardCharsets.UTF_8).contains(fake));
            // co-author name in a form entry follows the colleague's pseudonym
            assertTrue(Db.scalar(a, "select data::text from form_entries where id = '22222222-0000-0000-0000-000000000001'").contains(fake));
            assertEquals(0, Db.count(a, "select count(*) from staged_publications where raw_data is not null"));
            // the ORCID pseudonyms are checksum-valid, so the identifier path of the migration is exercised
            String orcid = Db.scalar(a, "select orcid from researcher_profiles where user_id = '11111111-0000-0000-0000-000000000001'");
            assertTrue(Text.isValidOrcid(orcid), orcid);
        }

        // the anonymised dataset is usable as Ultra dev data
        TestDbs.Db ultra = TestDbs.ultra();
        Migrator.Result r = Migrator.run(TestDbs.settings(anon, ultra, out), false);
        assertTrue(r.blocking().isEmpty());
        try (Connection c = ultra.open()) {
            assertEquals(7, Db.count(c, "select count(*) from person where maw_external_ref like 'rdl:%'"));
            assertEquals("rdl:11111111-0000-0000-0000-000000000004",
                    Db.scalar(c, "select maw_external_ref from person where id = '11111111-0000-0000-0000-000000000004'"));
            assertEquals(5, Db.count(c, "select count(*) from publication"));
        }
    }

    @Test
    void extractRefusesWithoutAnonymisationOrSalt(@TempDir Path out) {
        Settings s = TestDbs.settings(null, null, out);
        s.sourceUrl = "jdbc:postgresql://localhost:1/none";
        assertThrows(IllegalArgumentException.class, () -> Extractor.run(s));
        s.anonymise = true;
        s.anonSalt = "short";
        assertThrows(IllegalArgumentException.class, () -> Extractor.run(s));
    }
}
