package net.rdlultra.ops.internal;

import net.rdlultra.shared.domain.DomainException;
import org.junit.jupiter.api.Test;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/** K30 classification and expiry, reasons, restart allow-list and typed four-eyes parameters. */
class OpsRulesTest {

    @Test
    void fourEyesOperations() {
        assertThat(OpsRules.fourEyes("backup.restore", Map.of("backup", "latest"))).isTrue();
        assertThat(OpsRules.fourEyes("update.rollback", Map.of())).isTrue();
        assertThat(OpsRules.fourEyes("secret.rotate", Map.of("secret", "kek"))).isTrue();
        assertThat(OpsRules.fourEyes("secret.rotate", Map.of("secret", "db"))).isFalse();
        assertThat(OpsRules.fourEyes("backup.run", Map.of())).isFalse();
        assertThat(OpsRules.fourEyes("service.restart", Map.of("service", "api"))).isFalse();
        // the static catalogue agrees with the protocol table
        assertThat(OpsRules.CATALOGUE.stream().filter(OpsRules.Op::fourEyes).map(OpsRules.Op::type))
                .containsExactlyInAnyOrder("backup.restore", "update.rollback", "migration.export", "import.migrate");
        assertThat(OpsRules.fourEyes("migration.export", Map.of())).isTrue();
        assertThat(OpsRules.fourEyes("import.migrate", Map.of("session", "x"))).isTrue();
        assertThat(OpsRules.fourEyes("import.plan", Map.of())).isFalse();
        // conditional four-eyes (agent GET /v1/ops "fourEyesWhen") is consistent with the classification
        for (OpsRules.Op o : OpsRules.CATALOGUE) {
            if (o.fourEyesWhen() == null) {
                assertThat(OpsRules.fourEyes(o.type(), Map.of())).as(o.type()).isEqualTo(o.fourEyes());
                continue;
            }
            String[] kv = o.fourEyesWhen().split("=", 2);
            assertThat(o.fourEyes()).isFalse();
            assertThat(OpsRules.fourEyes(o.type(), Map.of(kv[0], kv[1]))).as(o.type()).isTrue();
            assertThat(OpsRules.fourEyes(o.type(), Map.of(kv[0], "other"))).as(o.type()).isFalse();
        }
        assertThat(OpsRules.CATALOGUE.stream().filter(o -> o.fourEyesWhen() != null).map(o -> o.type() + ":" + o.fourEyesWhen()))
                .containsExactly("secret.rotate:secret=kek");
        assertThat(OpsRules.phase("backup.restore")).isEqualTo("O4");
        assertThat(OpsRules.phase("nope")).isNull();
    }

    @Test
    void approvalExpiresAfter24HoursOnTheClock() {
        Instant requested = Instant.parse("2026-12-04T10:00:00Z");
        Instant expires = OpsRules.expiresAt(requested);
        assertThat(expires).isEqualTo(Instant.parse("2026-12-05T10:00:00Z"));
        Clock at = Clock.fixed(requested, ZoneOffset.UTC);
        assertThat(OpsRules.expired(expires, at)).isFalse();
        assertThat(OpsRules.expired(expires, Clock.offset(at, Duration.ofHours(23).plusMinutes(59)))).isFalse();
        assertThat(OpsRules.expired(expires, Clock.offset(at, Duration.ofHours(24)))).isTrue();
        assertThat(OpsRules.expired(expires, Clock.offset(at, Duration.ofDays(3)))).isTrue();
    }

    @Test
    void reasons() {
        assertThatThrownBy(() -> OpsRules.reason(null, true)).isInstanceOf(DomainException.Invalid.class)
                .hasFieldOrPropertyWithValue("code", "reason_required");
        assertThatThrownBy(() -> OpsRules.reason("  abc ", true)).hasFieldOrPropertyWithValue("code", "reason_required");
        assertThat(OpsRules.reason("  ", false)).isNull();
        assertThat(OpsRules.reason(" Disk dolu, yeniden başlat ", true)).isEqualTo("Disk dolu, yeniden başlat");
        assertThatThrownBy(() -> OpsRules.reason("x".repeat(1001), true)).hasFieldOrPropertyWithValue("code", "reason_too_long");
    }

    @Test
    void restartAllowList() {
        for (String s : new String[]{"api", "web", "valkey", "caddy"}) {
            assertThat(OpsRules.restartable(s)).isEqualTo(s);
        }
        for (String s : new String[]{"postgres", "ultra-agent", "socket-proxy", "s3", "backup", "", null}) {
            assertThatThrownBy(() -> OpsRules.restartable(s)).isInstanceOf(OpsRules.NotRestartable.class)
                    .hasFieldOrPropertyWithValue("code", "service_not_restartable");
        }
    }

    @Test
    void fourEyesParametersAreTypedAndClosed() {
        assertThat(OpsRules.fourEyesParams("backup.restore", Map.of("backup", "20261105T023000Z",
                "targetTime", "2026-11-05T02:00:00Z"))).containsEntry("backup", "20261105T023000Z")
                .containsEntry("targetTime", "2026-11-05T02:00:00Z");
        assertThatThrownBy(() -> OpsRules.fourEyesParams("backup.restore", Map.of("backup", "../../etc")))
                .hasFieldOrPropertyWithValue("code", "invalid_backup_id");
        assertThatThrownBy(() -> OpsRules.fourEyesParams("backup.restore", Map.of("backup", "latest", "password", "x")))
                .hasFieldOrPropertyWithValue("code", "invalid_params");
        assertThat(OpsRules.fourEyesParams("update.rollback", null)).isEmpty();
        assertThat(OpsRules.fourEyesParams("update.rollback", Map.of("toVersion", "1.2.3"))).containsEntry("toVersion", "1.2.3");
        assertThatThrownBy(() -> OpsRules.fourEyesParams("update.rollback", Map.of("toVersion", "1.2")))
                .hasFieldOrPropertyWithValue("code", "invalid_version");
        assertThatThrownBy(() -> OpsRules.fourEyesParams("update.rollback", Map.of("mode", "data")))
                .hasFieldOrPropertyWithValue("code", "invalid_params");
        assertThat(OpsRules.rollbackConfirmed("geri al  odtü", "ODTÜ")).isTrue();
        assertThat(OpsRules.rollbackConfirmed("ROLL BACK ODTÜ", "ODTÜ")).isTrue();
        assertThat(OpsRules.rollbackConfirmed("GERİ QAYTAR ODTÜ", "ODTÜ")).isTrue();
        assertThat(OpsRules.rollbackConfirmed("GERİ YÜKLE ODTÜ", "ODTÜ")).isFalse();
        assertThat(OpsRules.rollbackConfirmed("GERİ AL", "ODTÜ")).isFalse();
        assertThat(OpsRules.fourEyesParams("secret.rotate", Map.of("secret", "kek"))).containsEntry("secret", "kek");
        assertThatThrownBy(() -> OpsRules.fourEyesParams("secret.rotate", Map.of("secret", "db")))
                .hasFieldOrPropertyWithValue("code", "not_four_eyes_operation");
        assertThatThrownBy(() -> OpsRules.fourEyesParams("backup.run", Map.of()))
                .hasFieldOrPropertyWithValue("code", "not_four_eyes_operation");
        // import.migrate: only the session; options and code map are taken from the session at submission
        String session = "0195f3a2-7c1e-7b2a-9f00-1234567890ab";
        assertThat(OpsRules.fourEyesParams("import.migrate", Map.of("session", session))).containsExactly(Map.entry("session", session));
        assertThatThrownBy(() -> OpsRules.fourEyesParams("import.migrate", Map.of("session", "../x")))
                .hasFieldOrPropertyWithValue("code", "invalid_params");
        assertThatThrownBy(() -> OpsRules.fourEyesParams("import.migrate", Map.of("session", session, "codeMap", "[]")))
                .hasFieldOrPropertyWithValue("code", "invalid_params");
        assertThat(OpsRules.importConfirmed("içe aktar odtü", "ODTÜ")).isTrue();
        assertThat(OpsRules.importConfirmed("IMPORT ODTÜ", "ODTÜ")).isTrue();
        assertThat(OpsRules.importConfirmed("İDXAL ET ODTÜ", "ODTÜ")).isTrue();
        assertThat(OpsRules.importConfirmed("İÇE AKTAR", "ODTÜ")).isFalse();
    }

    @Test
    void restoreConfirmation() {
        assertThat(OpsRules.restoreConfirmed("GERİ YÜKLE ODTÜ", "ODTÜ")).isTrue();
        assertThat(OpsRules.restoreConfirmed("  geri   yükle odtü ", "ODTÜ")).isTrue();
        assertThat(OpsRules.restoreConfirmed("RESTORE ODTÜ", "ODTÜ")).isTrue();
        assertThat(OpsRules.restoreConfirmed("BƏRPA ET ODTÜ", "ODTÜ")).isTrue();
        assertThat(OpsRules.restoreConfirmed("GERİ YÜKLE", "ODTÜ")).isFalse();
        assertThat(OpsRules.restoreConfirmed("GERİ YÜKLE İTÜ", "ODTÜ")).isFalse();
        assertThat(OpsRules.restoreConfirmed(null, "ODTÜ")).isFalse();
        assertThat(OpsRules.restoreConfirmed("GERİ YÜKLE", null)).isTrue();
    }

    @Test
    void offsiteTargetRules() {
        var s3 = new OffsiteConfig.S3("https://s3.example.org/", "eu-central-1", "uni-backups", "rdl/prod", true);
        assertThat(OffsiteConfig.target("s3", s3, null, false)).containsEntry("endpoint", "https://s3.example.org")
                .containsEntry("pathStyle", true).doesNotContainKey("host");
        for (String bad : new String[]{"http://s3.example.org", "https://u:p@s3.example.org", "https://s3.example.org/x",
                "https://s3.example.org?a=b", "ftp://s3.example.org"}) {
            assertThatThrownBy(() -> OffsiteConfig.target("s3", new OffsiteConfig.S3(bad, null, "uni-backups", null, null), null, false))
                    .hasFieldOrPropertyWithValue("code", "invalid_offsite_target");
        }
        assertThat(OffsiteConfig.target("s3", new OffsiteConfig.S3("http://minio:9000", null, "b-1", null, null), null, true))
                .containsEntry("endpoint", "http://minio:9000");
        assertThatThrownBy(() -> OffsiteConfig.target("s3", new OffsiteConfig.S3("https://x.org", null, "bucket", "../etc", null), null, false))
                .hasFieldOrPropertyWithValue("code", "invalid_offsite_target");
        String key = "ssh-ed25519 AAAAC3NzaC1lZDI1NTE5AAAAIOMqqnkVzrm0SdG6UOoqKLsabgH5C9okWi0dh2l9GKJl";
        assertThat(OffsiteConfig.target("sftp", null, new OffsiteConfig.Sftp("backup.example.org", null, "rdl", "/srv/rdl", key), false))
                .containsEntry("port", 22).containsEntry("hostKey", key);
        assertThatThrownBy(() -> OffsiteConfig.target("sftp", null, new OffsiteConfig.Sftp("h.org", 22, "rdl", "/p", null), false))
                .hasFieldOrPropertyWithValue("code", "invalid_offsite_target");
        assertThatThrownBy(() -> OffsiteConfig.target("sftp", null, new OffsiteConfig.Sftp("h.org;rm", 22, "rdl", "/p", key), false))
                .hasFieldOrPropertyWithValue("code", "invalid_offsite_target");
        assertThatThrownBy(() -> OffsiteConfig.secrets("s3", new OffsiteConfig.Secrets("AKIA", null, null, null)))
                .hasFieldOrPropertyWithValue("code", "offsite_secrets_required");
        assertThatThrownBy(() -> OffsiteConfig.secrets("sftp", new OffsiteConfig.Secrets(null, null, "has space", null)))
                .hasFieldOrPropertyWithValue("code", "invalid_offsite_target");
        assertThat(OffsiteConfig.secrets("sftp", new OffsiteConfig.Secrets(null, null, null,
                "-----BEGIN OPENSSH PRIVATE KEY-----\nabc\n-----END OPENSSH PRIVATE KEY-----"))).containsOnlyKeys("privateKey");
    }
}
