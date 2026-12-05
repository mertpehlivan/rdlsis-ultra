package net.rdlultra.migrate;

import net.rdlultra.migrate.migrate.Migrator;
import net.rdlultra.migrate.panel.Panel;
import net.rdlultra.migrate.panel.Snapshot;
import net.rdlultra.migrate.source.SourceTables;
import net.rdlultra.migrate.support.TestDbs;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import javax.crypto.Cipher;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.SecretKeySpec;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.SecureRandom;
import java.sql.Connection;
import java.util.Arrays;
import java.util.Base64;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Panel import wizard commands (O9): source checks, encrypted snapshot, plan/migrate from it, code map. */
class PanelTest {

    static final String MEHMET = "11111111-0000-0000-0000-000000000006";

    static TestDbs.Db source;

    @BeforeAll
    static void source() throws Exception {
        source = TestDbs.rdlsisSchema();
        source.exec(Files.readString(Path.of("src/test/resources/fixture/rdlsis-fixture.sql"), StandardCharsets.UTF_8));
        source.exec("insert into system_settings (config_key, config_value) values ('SMTP_CONFIG', "
                + "'{\"host\":\"smtp.example.edu\",\"port\":587,\"username\":\"rdl\",\"password\":\"s3cret-smtp\",\"auth\":true,\"startTls\":true}')");
    }

    static byte[] key() {
        byte[] k = new byte[32];
        new SecureRandom().nextBytes(k);
        return k;
    }

    static Settings panel(TestDbs.Db src, TestDbs.Db target, Path out, byte[] key) {
        Settings s = TestDbs.settings(src, target, out);
        s.secretsStdin = true;
        s.phaseMarkers = true;
        s.snapshotKey = key;
        return s;
    }

    @SuppressWarnings("unchecked")
    static Map<String, Object> result(Path out) throws Exception {
        return (Map<String, Object>) Json.parse(Files.readString(out.resolve("result.json"), StandardCharsets.UTF_8));
    }

    @Test
    @SuppressWarnings("unchecked")
    void checkSourceIsReadOnlyAndSealsSmtpPassword(@TempDir Path out) throws Exception {
        byte[] key = key();
        Settings s = panel(source, null, out, key);
        s.smtp = true;
        assertEquals(0, Panel.run("check-source", s));
        Map<String, Object> r = result(out);
        assertEquals(true, r.get("ok"));
        assertEquals(true, r.get("readOnly"));
        assertEquals(true, r.get("writeRejected"));
        Map<String, Object> schema = (Map<String, Object>) r.get("schema");
        assertEquals("supported", schema.get("status"));
        assertEquals("20", schema.get("max"));
        assertEquals(7, ((Number) ((Map<String, Object>) r.get("counts")).get("users")).intValue());
        // the test container's user is a superuser: reported, not blocking (the session itself is read-only)
        assertTrue(((List<String>) r.get("warnings")).contains("role_superuser"));
        Map<String, Object> smtp = (Map<String, Object>) r.get("smtp");
        assertEquals("smtp.example.edu", smtp.get("host"));
        assertFalse(Files.readString(out.resolve("result.json")).contains("s3cret-smtp"));
        byte[] sealed = Base64.getDecoder().decode((String) smtp.get("passwordSealed"));
        Cipher c = Cipher.getInstance("AES/GCM/NoPadding");
        c.init(Cipher.DECRYPT_MODE, new SecretKeySpec(key, "AES"), new GCMParameterSpec(128, sealed, 0, 12));
        c.updateAAD("rdlultra-import-smtp".getBytes(StandardCharsets.US_ASCII));
        assertEquals("s3cret-smtp", new String(c.doFinal(sealed, 12, sealed.length - 12), StandardCharsets.UTF_8));
        // nothing was written to the source
        try (Connection c2 = source.open()) {
            assertEquals(0, Db.count(c2, "select count(*) from information_schema.tables where table_name = 'migrate_rdlsis_write_probe'"));
        }
    }

    @Test
    @SuppressWarnings("unchecked")
    void dedicatedReadOnlyRoleHasNoWarnings(@TempDir Path out) throws Exception {
        source.exec("do $$ begin if not exists (select 1 from pg_roles where rolname = 'rdl_ro') then "
                + "create role rdl_ro login password 'ro-pass'; end if; end $$; "
                + "grant usage on schema public to rdl_ro; grant select on all tables in schema public to rdl_ro");
        Settings s = panel(source, null, out, null);
        s.sourceUser = "rdl_ro";
        s.sourcePassword = "ro-pass";
        assertEquals(0, Panel.run("check-source", s));
        Map<String, Object> r = result(out);
        assertEquals(false, ((Map<String, Object>) r.get("role")).get("writePrivileges"));
        assertTrue(((List<String>) r.get("warnings")).isEmpty(), r.get("warnings").toString());
    }

    @Test
    void wrongPasswordAndForeignDatabaseAreReported(@TempDir Path out) throws Exception {
        Settings s = panel(source, null, out, null);
        s.sourcePassword = "wrong";
        assertEquals(2, Panel.run("check-source", s));
        assertEquals("source_auth_failed", ((Map<?, ?>) result(out).get("error")).get("code"));
        assertFalse(Files.readString(out.resolve("result.json")).contains("wrong\""));

        TestDbs.Db empty = TestDbs.ultraWithoutCatalog(); // a PostgreSQL database that is not rdl-sis
        Settings e = panel(empty, null, out, key());
        e.snapshot = out.resolve("snapshot.bin");
        assertEquals(2, Panel.run("snapshot", e));
        Map<String, Object> r = result(out);
        assertEquals("source_check_failed", ((Map<?, ?>) r.get("error")).get("code"));
        assertEquals(List.of("not_rdlsis"), r.get("blocking"));
        assertFalse(Files.exists(out.resolve("snapshot.bin")));
    }

    @Test
    void snapshotRoundTripsTypedValuesAndRejectsWrongKeyOrTampering(@TempDir Path dir) throws Exception {
        byte[] key = key();
        SourceTables live;
        try (Connection c = Db.openSourceReadOnly(TestDbs.settings(source, null, dir))) {
            live = SourceTables.read(c);
        }
        Path f = dir.resolve("snapshot.bin");
        Snapshot.Written w = Snapshot.write(live, f, key);
        assertEquals(Files.size(f), w.bytes());
        assertFalse(new String(Files.readAllBytes(f), StandardCharsets.ISO_8859_1).contains("Yılmaz"));
        SourceTables back = Snapshot.read(f, key);
        assertEquals(live.fingerprint(), back.fingerprint());
        assertEquals(live.counts(), back.counts());
        for (String t : live.tables().keySet()) {
            assertEquals(live.tables().get(t), back.tables().get(t), t);
        }

        Snapshot.SnapshotException wrong = assertThrows(Snapshot.SnapshotException.class, () -> Snapshot.read(f, key()));
        assertEquals("snapshot_key_mismatch", wrong.code());
        byte[] bytes = Files.readAllBytes(f);
        Path cut = dir.resolve("cut.bin");
        Files.write(cut, Arrays.copyOf(bytes, bytes.length - 20));
        assertEquals("snapshot_corrupt", assertThrows(Snapshot.SnapshotException.class, () -> Snapshot.read(cut, key)).code());
        bytes[bytes.length / 2] ^= 1;
        Path flipped = dir.resolve("flipped.bin");
        Files.write(flipped, bytes);
        assertThrows(Snapshot.SnapshotException.class, () -> Snapshot.read(flipped, key));
    }

    @Test
    @SuppressWarnings("unchecked")
    void planFromSnapshotEqualsLivePlanAndCodeMapClosesGaps(@TempDir Path dir) throws Exception {
        byte[] key = key();
        TestDbs.Db target = TestDbs.ultra();
        Path snap = dir.resolve("snapshot.bin");

        Settings sn = panel(source, null, dir.resolve("snap"), key);
        sn.snapshot = snap;
        assertEquals(0, Panel.run("snapshot", sn));
        Map<String, Object> sr = result(dir.resolve("snap"));
        assertNotNull(((Map<String, Object>) sr.get("snapshot")).get("sha256"));

        // plan from the snapshot: no source connection at all
        Settings plan = panel(null, target, dir.resolve("plan"), key);
        plan.snapshot = snap;
        assertEquals(0, Panel.run("plan", plan));
        Map<String, Object> pr = result(dir.resolve("plan"));
        assertEquals(true, pr.get("ok"));
        Map<String, Object> diff = (Map<String, Object>) pr.get("diff");
        assertEquals(0, ((Number) diff.get("unexplained")).intValue());
        List<Map<String, Object>> gaps = (List<Map<String, Object>>) pr.get("codeGaps");
        assertTrue(gaps.stream().anyMatch(g -> "staff_position".equals(g.get("domain")) && "Uzman".equals(g.get("value"))
                && Boolean.FALSE.equals(g.get("decided"))), gaps.toString());

        // the same plan against the live source gives the same counts and difference report
        Migrator.Result livePlan = Migrator.run(TestDbs.settings(source, target, dir.resolve("live")), true);
        assertEquals(Json.parse(Json.write(livePlan.counts())), pr.get("counts"));
        assertEquals(livePlan.report().size(), ((Number) diff.get("total")).intValue());
        try (Connection c = target.open()) {
            assertEquals(0, Db.count(c, "select count(*) from information_schema.schemata where schema_name = 'migrate_rdlsis'"));
        }

        // decisions: Uzman → tr:specialist; everything else left unmapped on purpose
        StringBuilder cm = new StringBuilder("[");
        for (Map<String, Object> g : gaps) {
            boolean uzman = "staff_position".equals(g.get("domain")) && "Uzman".equals(g.get("value"));
            cm.append(cm.length() > 1 ? "," : "").append(Json.write(Map.of("domain", g.get("domain"), "value", g.get("value"),
                    "code", uzman ? "tr:specialist" : "", "skip", !uzman)));
        }
        Path codeMap = dir.resolve("code-map.json");
        Files.writeString(codeMap, cm.append("]").toString());

        Settings replan = panel(null, target, dir.resolve("replan"), key);
        replan.snapshot = snap;
        replan.codeMapFile = codeMap;
        assertEquals(0, Panel.run("plan", replan));
        Map<String, Object> rr = result(dir.resolve("replan"));
        assertTrue(((List<Map<String, Object>>) rr.get("codeGaps")).stream().allMatch(g -> Boolean.TRUE.equals(g.get("decided"))),
                rr.get("codeGaps").toString());
        assertTrue(((Number) rr.get("codeMapApplied")).intValue() >= 1);

        Settings mig = panel(null, target, dir.resolve("migrate"), key);
        mig.snapshot = snap;
        mig.codeMapFile = codeMap;
        assertEquals(0, Panel.run("migrate", mig));
        try (Connection c = target.open()) {
            assertEquals("tr:specialist", Db.scalar(c, "select staff_position from affiliation where person_id = ?::uuid", MEHMET));
            assertEquals("tr:specialist", Db.scalar(c, "select code from migrate_rdlsis.code_map where domain = 'staff_position' and old_value = 'Uzman'"));
            assertEquals("true", Db.scalar(c, "select decided::text from migrate_rdlsis.code_map where domain = 'staff_position' and old_value = 'Uzman'"));
            assertNull(Db.scalar(c, "select count(*) from migrate_rdlsis.code_map where not decided having count(*) > 0"));
        }
        assertEquals(0, ((Number) ((Map<String, Object>) result(dir.resolve("migrate")).get("diff")).get("unexplained")).intValue());
    }

    @Test
    void secretsComeFromStdinObject() {
        Settings s = new Settings();
        byte[] k = key();
        s.applySecrets(Map.of("sourcePassword", "p", "targetPassword", "t", "snapshotKey", Base64.getEncoder().encodeToString(k)));
        assertEquals("p", s.sourcePassword);
        assertEquals("t", s.targetPassword);
        assertTrue(Arrays.equals(k, s.snapshotKey));
        assertThrows(IllegalArgumentException.class, () -> s.applySecrets(Map.of("other", "x")));
        assertThrows(IllegalArgumentException.class, () -> s.applySecrets(Map.of("snapshotKey", Base64.getEncoder().encodeToString(new byte[16]))));
    }
}
