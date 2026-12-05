package net.rdlultra.ops.internal;

import net.rdlultra.Fixtures;
import net.rdlultra.IntegrationTest;
import net.rdlultra.TestClient;
import net.rdlultra.audit.AuditEntry;
import net.rdlultra.audit.AuditLog;
import net.rdlultra.people.ErasureLedger;
import net.rdlultra.platform.AppSettings;
import net.rdlultra.platform.AppSettingsAdmin;
import net.rdlultra.shared.crypto.Aead;
import net.rdlultra.shared.crypto.KekParticipant;
import net.rdlultra.shared.crypto.MasterKey;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.ApplicationContext;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;

import java.lang.reflect.Method;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.SecureRandom;
import java.time.Duration;
import java.time.Instant;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.stream.Stream;

import static net.rdlultra.TestClient.json;
import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * O6 acceptance (API side of the KEK rotation, with the key files the agent writes): every sealed value is re-sealed
 * (counts per purpose), the erasure ledger is re-chained, the old KEK is retired into the history. Afterwards audit
 * payloads of living persons are readable and those of erased persons are not, SMTP/MAW secrets and MFA still work,
 * tokens signed before the rotation verify, and a pre-rotation backup restores: its values open with the retired key,
 * the sweep re-seals them, and the ledger (outside the backup) re-applies the erasure.
 */
@IntegrationTest
class KekRotationAcceptanceTest {

    static final Path KEK_DIR;
    static final Path LEDGER_DIR;
    static final byte[] K1 = random();
    static final byte[] K2 = random();

    static {
        try {
            KEK_DIR = Files.createTempDirectory("rdlultra-kek-test");
            LEDGER_DIR = Files.createTempDirectory("rdlultra-kek-ledger-test");
            Files.writeString(KEK_DIR.resolve(MasterKey.FILE_CURRENT), b64(K1) + "\n");
        } catch (java.io.IOException e) {
            throw new IllegalStateException(e);
        }
    }

    @DynamicPropertySource
    static void kek(DynamicPropertyRegistry r) {
        r.add("app.security.kek-dir", KEK_DIR::toString);
        r.add("app.erasure-ledger.dir", LEDGER_DIR::toString);
        // the test drives re-sealing and the sweep itself
        r.add("app.ops.kek-sweep-initial-delay", () -> "PT6H");
        r.add("app.ops.kek-driver-initial-delay", () -> "PT6H");
    }

    @Autowired
    MockMvc mvc;
    @Autowired
    JdbcTemplate jdbc;
    @Autowired
    MasterKey masterKey;
    @Autowired
    SecretOpsService secretOps;
    @Autowired
    List<KekParticipant> participants;
    @Autowired
    AuditLog auditLog;
    @Autowired
    ErasureLedger ledger;
    @Autowired
    AppSettings appSettings;
    @Autowired
    AppSettingsAdmin appSettingsAdmin;
    @Autowired
    ApplicationContext context;

    static byte[] random() {
        byte[] k = new byte[32];
        new SecureRandom().nextBytes(k);
        return k;
    }

    static String b64(byte[] b) {
        return Base64.getEncoder().encodeToString(b);
    }

    UUID userId(String email) {
        return jdbc.queryForObject("select id from user_account where lower(email) = lower(?)", UUID.class, email);
    }

    byte[] wrappedKey(UUID person) {
        List<byte[]> l = jdbc.queryForList("select wrapped_key from person_data_key where person_id = ?", byte[].class, person);
        return l.isEmpty() ? null : l.getFirst();
    }

    /** The audit payload of the test event of a person as the panel shows it. */
    Map<String, Object> auditView(TestClient admin, UUID person) throws Exception {
        Map<String, Object> page = json(admin.get("/api/v1/admin/audit?action=test.kek.payload&entityId=" + person)
                .andExpect(status().isOk()));
        @SuppressWarnings("unchecked")
        List<Map<String, Object>> items = (List<Map<String, Object>>) page.get("items");
        assertThat(items).hasSize(1);
        return items.getFirst();
    }

    String ledgerText() throws Exception {
        return Files.readString(LEDGER_DIR.resolve("erasure-ledger.jsonl"), StandardCharsets.UTF_8);
    }

    Object replayLedger() throws Exception {
        Object jobs = context.getBean(Class.forName("net.rdlultra.people.internal.ErasureLedgerJobs"));
        Method run = jobs.getClass().getMethod("run", Duration.class);
        run.setAccessible(true);
        return run.invoke(jobs, Duration.ZERO);
    }

    @Test
    @SuppressWarnings("unchecked")
    void rotationKeepsLivingDataReadableAndErasedDataShredded() throws Exception {
        String k1 = MasterKey.kid(K1);
        String k2 = MasterKey.kid(K2);
        assertThat(masterKey.currentKid()).isEqualTo(k1);
        TestClient admin = TestClient.admin(mvc);

        // ---- data sealed under K1: audit payloads of two persons, SMTP/MAW secrets, an MFA secret, a signed token
        String n = Fixtures.uniq();
        String unit = Fixtures.unit(admin, "core:faculty", Fixtures.rootUnit(admin), "KEK Birimi " + n);
        UUID a = UUID.fromString((String) Fixtures.person(admin, "Aylin", "Yaşayan" + n, unit, "core:professor", Map.of()).get("id"));
        UUID b = UUID.fromString((String) Fixtures.person(admin, "Bora", "Silinen" + n, unit, "core:professor", Map.of()).get("id"));
        auditLog.record(AuditEntry.of("test.kek.payload", "Person", a).withSubject(a).withChanges(Map.of("note", "A-özel-" + n)));
        auditLog.record(AuditEntry.of("test.kek.payload", "Person", b).withSubject(b).withChanges(Map.of("note", "B-özel-" + n)));
        appSettingsAdmin.saveMail(new AppSettingsAdmin.MailInput("smtp.example.edu", 587, "STARTTLS", "posta", "Smtp-Gizli-" + n,
                "noreply@example.edu"), null, "panel", "KEK test");
        appSettingsAdmin.saveMaw(new AppSettingsAdmin.MawInput("https://maw.example.edu", "maw-anahtar-" + n), null, "panel", "KEK test");
        String email = "kek." + n + "@example.edu";
        TestClient user = Fixtures.account(mvc, jdbc, admin,
                (String) Fixtures.person(admin, "Mfa", "Kullanıcı" + n, unit, "core:professor", Map.of()).get("id"), email);
        String token = (String) json(admin.post("/api/v1/admin/users/" + userId(email) + "/mfa-enrolment-token", Map.of())
                .andExpect(status().isOk())).get("token");
        String totpSecret = user.enableMfaWithToken(token);
        String signedBefore = masterKey.mac("email-unsubscribe", "user:" + n);
        assertThat(MasterKey.kidOf(wrappedKey(a))).isEqualTo(k1);

        // ---- the pre-rotation backup (database only: the ledger and the key files live outside it)
        byte[] backupKeyA = wrappedKey(a);
        byte[] backupKeyB = wrappedKey(b);
        Map<String, Object> backupPersonB = jdbc.queryForMap("select given_name, family_name, email, slug from person where id = ?", b);

        // ---- KVKK erasure of B (ledger entries signed with K1)
        admin.post("/api/v1/admin/people/" + b + "/erase", Map.of("reason", "KVKK talebi")).andExpect(status().isOk());
        assertThat(wrappedKey(b)).isNull();
        assertThat(ledger.status().verified()).isTrue();
        String ledgerBefore = ledgerText();

        // ---- generate: the agent stages K2; new values are sealed with it at once
        Files.writeString(KEK_DIR.resolve(MasterKey.FILE_NEXT), b64(K2) + "\n");
        masterKey.reload();
        assertThat(masterKey.sealingKid()).isEqualTo(k2);
        assertThat(masterKey.currentKid()).isEqualTo(k1);

        // ---- reseal (what the driver reports to the agent): counts per purpose, ledger re-chained
        Map<String, Map<String, Long>> counts = secretOps.resealAll();
        assertThat(counts.get("person-data-key").get("resealed")).isGreaterThanOrEqualTo(1); // A (+ others)
        assertThat(counts.get("person-data-key").get("shredded")).isGreaterThanOrEqualTo(1); // B
        assertThat(counts.get("app-setting-mail").get("resealed")).isEqualTo(1);
        assertThat(counts.get("app-setting-maw").get("resealed")).isEqualTo(1);
        assertThat(counts.get("mfa-secret").get("resealed")).isGreaterThanOrEqualTo(1);
        assertThat(counts.values()).allSatisfy(c -> assertThat(c.get("unreadable")).isZero());
        KekParticipant erasureLedger = participants.stream().filter(p -> p.name().equals("erasure-ledger")).findFirst().orElseThrow();
        Map<String, Object> rekey = erasureLedger.rekey();
        assertThat(rekey).containsEntry("rechained", true);
        assertThat(((Number) rekey.get("entries")).longValue()).isGreaterThanOrEqualTo(2);
        assertThat(ledgerText()).isNotEqualTo(ledgerBefore);
        try (Stream<Path> files = Files.list(LEDGER_DIR)) {
            assertThat(files.map(p -> p.getFileName().toString())).anyMatch(f -> f.startsWith("erasure-ledger.jsonl.pre-"));
        }
        // idempotent / resumable: a second pass finds nothing left to do
        Map<String, Map<String, Long>> again = secretOps.resealAll();
        assertThat(again.values()).allSatisfy(c -> assertThat(c.get("resealed")).isZero());
        assertThat(erasureLedger.rekey()).containsEntry("rechained", false);

        // ---- promote: history (sealed with K2) holds K1, K2 becomes current, the next file goes
        byte[] sealedK1 = Aead.encrypt(K2, K1, ("rdlultra-kek-history:" + k1).getBytes(StandardCharsets.UTF_8));
        Files.writeString(KEK_DIR.resolve(MasterKey.FILE_HISTORY), "{\"schema\":\"rdlultra.kek-history/v1\",\"sealedWith\":\"" + k2
                + "\",\"entries\":[{\"kid\":\"" + k1 + "\",\"retiredAt\":\"" + Instant.now() + "\",\"sealed\":\"" + b64(sealedK1) + "\"}]}\n");
        Files.writeString(KEK_DIR.resolve(MasterKey.FILE_CURRENT), b64(K2) + "\n");
        Files.delete(KEK_DIR.resolve(MasterKey.FILE_NEXT));
        masterKey.reload();
        assertThat(masterKey.loadProblem()).isNull();
        assertThat(masterKey.currentKid()).isEqualTo(k2);
        assertThat(masterKey.nextKid()).isNull();
        assertThat(masterKey.keys()).anySatisfy(k -> assertThat(k.kid()).isEqualTo(k1));

        // ---- after the rotation
        assertThat(MasterKey.kidOf(wrappedKey(a))).isEqualTo(k2);
        assertThat((Map<String, Object>) auditView(admin, a).get("changes")).containsEntry("note", "A-özel-" + n);
        Map<String, Object> viewB = auditView(admin, b);
        assertThat(viewB.get("changes")).isNull();
        assertThat(viewB).containsEntry("changesErased", true);
        assertThat(appSettings.mail().password()).isEqualTo("Smtp-Gizli-" + n);
        assertThat(appSettings.maw().apiKey()).isEqualTo("maw-anahtar-" + n);
        byte[] mailRow = jdbc.queryForObject("select secret from app_setting where section = 'mail'", byte[].class);
        assertThat(MasterKey.kidOf(mailRow)).isEqualTo(k2);
        assertThat(masterKey.openString(mailRow, "app-setting-mail")).contains("Smtp-Gizli-" + n);
        assertThat(masterKey.macMatches("email-unsubscribe", "user:" + n, signedBefore)).isTrue();
        assertThat(ledger.status().verified()).isTrue();
        assertThat(ledger.status().problem()).isNull();
        // MFA login with the secret enrolled before the rotation
        TestClient again2 = new TestClient(mvc).login(email, "Akademik-Parola-99");
        again2.verifyMfa(totpSecret);
        again2.get("/api/v1/auth/me").andExpect(jsonPath("$.mfaVerified").value(true));
        Map<String, Object> view = json(admin.get("/api/v1/admin/ops/secrets").andExpect(status().isOk()));
        assertThat((Map<String, Object>) view.get("kek")).containsEntry("currentKid", k2);

        // ---- restore the pre-rotation backup (database): values under K1 and B un-erased
        jdbc.update("update person_data_key set wrapped_key = ?, destroyed_at = null where person_id = ?", backupKeyA, a);
        jdbc.update("update person_data_key set wrapped_key = ?, destroyed_at = null where person_id = ?", backupKeyB, b);
        jdbc.update("update person set given_name = ?, family_name = ?, email = ?, slug = ?, status = 'ACTIVE', deleted_at = null "
                        + "where id = ?", backupPersonB.get("given_name"), backupPersonB.get("family_name"), backupPersonB.get("email"),
                backupPersonB.get("slug"), b);
        // the retired key still opens what the backup holds
        assertThat((Map<String, Object>) auditView(admin, a).get("changes")).containsEntry("note", "A-özel-" + n);
        // the ledger (outside the backup, re-chained under K2) re-applies B's erasure
        String result = String.valueOf(replayLedger());
        assertThat(result).contains("reapplied=1").contains("failed=0");
        assertThat(wrappedKey(b)).isNull();
        assertThat(auditView(admin, b)).containsEntry("changesErased", true);
        assertThat(jdbc.queryForObject("select status from person where id = ?", String.class, b)).isEqualTo("ERASED");
        // the sweep re-seals the restored K1 values under K2
        assertThat(MasterKey.kidOf(wrappedKey(a))).isEqualTo(k1);
        secretOps.sweep();
        assertThat(MasterKey.kidOf(wrappedKey(a))).isEqualTo(k2);
        assertThat((Map<String, Object>) auditView(admin, a).get("changes")).containsEntry("note", "A-özel-" + n);
    }
}
