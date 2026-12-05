package net.rdlultra.shared.crypto;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.mock.env.MockEnvironment;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Arrays;
import java.util.Base64;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/** O6 KEK ring: key-id header, legacy values, next/history files written by the agent, re-seal, MAC grace. */
class MasterKeyTest {

    @TempDir
    Path dir;

    static byte[] key(int b) {
        byte[] k = new byte[32];
        Arrays.fill(k, (byte) b);
        return k;
    }

    static String b64(byte[] k) {
        return Base64.getEncoder().encodeToString(k);
    }

    MasterKey ring(Clock clock) {
        return new MasterKey("", dir.toString(), Duration.ofDays(90), new MockEnvironment(), clock);
    }

    void write(String file, String text) throws Exception {
        Files.writeString(dir.resolve(file), text + "\n", StandardCharsets.UTF_8);
    }

    /** The history file the agent writes (secrets.go kekPromote): every retired key sealed with {@code with}. */
    void history(byte[] with, Map<byte[], Instant> retired) throws Exception {
        StringBuilder entries = new StringBuilder();
        for (Map.Entry<byte[], Instant> e : retired.entrySet()) {
            String kid = MasterKey.kid(e.getKey());
            byte[] sealed = Aead.encrypt(with, e.getKey(), ("rdlultra-kek-history:" + kid).getBytes(StandardCharsets.UTF_8));
            if (!entries.isEmpty()) {
                entries.append(',');
            }
            entries.append("{\"kid\":\"").append(kid).append("\",\"retiredAt\":\"").append(e.getValue())
                    .append("\",\"sealed\":\"").append(b64(sealed)).append("\"}");
        }
        write(MasterKey.FILE_HISTORY, "{\"schema\":\"rdlultra.kek-history/v1\",\"sealedWith\":\"" + MasterKey.kid(with)
                + "\",\"entries\":[" + entries + "]}");
    }

    @Test
    void kidMatchesTheAgent() {
        // agent/internal/ops/secrets_test.go TestKekKidIsStable pins the same vector
        assertThat(MasterKey.kid(key(7))).isEqualTo("71807ae6");
    }

    @Test
    void sealedValuesCarryTheKeyIdAndLegacyValuesStillOpen() {
        MasterKey k = MasterKey.of(b64(key(1)), new MockEnvironment());
        byte[] sealed = k.sealString("gizli", "p");
        assertThat(MasterKey.kidOf(sealed)).isEqualTo(MasterKey.kid(key(1))).isEqualTo(k.sealingKid());
        assertThat(Arrays.copyOf(sealed, 7)).isEqualTo(MasterKey.headerOf(k.sealingKid()));
        assertThat(k.openString(sealed, "p")).isEqualTo("gizli");
        assertThatThrownBy(() -> k.openString(sealed, "other")).isInstanceOf(IllegalStateException.class);
        // a value sealed before O6 (no header): plain nonce || ciphertext
        byte[] legacy = Aead.encrypt(key(1), "eski".getBytes(StandardCharsets.UTF_8), "p".getBytes(StandardCharsets.UTF_8));
        assertThat(k.openString(legacy, "p")).isEqualTo("eski");
        assertThat(k.reseal(legacy, "p")).isNotNull();
        assertThat(k.reseal(sealed, "p")).isNull(); // already sealed with the sealing key
    }

    @Test
    void rotationThroughFiles() throws Exception {
        byte[] k1 = key(1);
        byte[] k2 = key(2);
        write(MasterKey.FILE_CURRENT, b64(k1));
        MasterKey m = ring(Clock.systemUTC());
        byte[] old = m.sealString("v1", "p");
        String oldMac = m.mac("unsub", "u-1");
        assertThat(m.nextKid()).isNull();
        assertThat(m.keys()).extracting(MasterKey.KeyInfo::role).containsExactly("current");

        // generate: the agent writes the next key; new values are sealed with it, old ones still open
        write(MasterKey.FILE_NEXT, b64(k2));
        m.reload();
        assertThat(m.nextKid()).isEqualTo(MasterKey.kid(k2));
        assertThat(m.sealingKid()).isEqualTo(MasterKey.kid(k2));
        assertThat(m.currentKid()).isEqualTo(MasterKey.kid(k1));
        byte[] resealed = m.reseal(old, "p");
        assertThat(MasterKey.kidOf(resealed)).isEqualTo(MasterKey.kid(k2));
        assertThat(m.openString(resealed, "p")).isEqualTo("v1");
        assertThat(m.macKeys()).hasSize(2);

        // promote: history (sealed with the new key), then current, then the next file goes away
        history(k2, Map.of(k1, Instant.now()));
        write(MasterKey.FILE_CURRENT, b64(k2));
        Files.delete(dir.resolve(MasterKey.FILE_NEXT));
        m.reload();
        assertThat(m.loadProblem()).isNull();
        assertThat(m.currentKid()).isEqualTo(MasterKey.kid(k2));
        assertThat(m.nextKid()).isNull();
        assertThat(m.keys()).extracting(MasterKey.KeyInfo::kid, MasterKey.KeyInfo::role)
                .containsExactly(org.assertj.core.groups.Tuple.tuple(MasterKey.kid(k2), "current"),
                        org.assertj.core.groups.Tuple.tuple(MasterKey.kid(k1), "retired"));
        // a value restored from a pre-rotation backup still opens (retired keys are open-only)
        assertThat(m.openString(old, "p")).isEqualTo("v1");
        assertThat(MasterKey.kidOf(m.reseal(old, "p"))).isEqualTo(MasterKey.kid(k2));
        // tokens in e-mails sent before the rotation verify within the grace window
        assertThat(m.macMatches("unsub", "u-1", oldMac)).isTrue();
        assertThat(m.mac("unsub", "u-1")).isNotEqualTo(oldMac);
        assertThat(m.macKey(MasterKey.kid(k1))).isNotNull();

        // a fresh process (API restart) reads the same ring from the files alone
        MasterKey restarted = ring(Clock.systemUTC());
        assertThat(restarted.openString(old, "p")).isEqualTo("v1");
        assertThat(restarted.openString(resealed, "p")).isEqualTo("v1");
    }

    @Test
    void macGraceEnds() throws Exception {
        byte[] k1 = key(1);
        byte[] k2 = key(2);
        write(MasterKey.FILE_CURRENT, b64(k1));
        String oldMac = ring(Clock.systemUTC()).mac("unsub", "u-1");
        Instant retired = Instant.parse("2026-01-01T00:00:00Z");
        history(k2, Map.of(k1, retired));
        write(MasterKey.FILE_CURRENT, b64(k2));
        assertThat(ring(Clock.fixed(retired.plus(Duration.ofDays(89)), ZoneOffset.UTC)).macMatches("unsub", "u-1", oldMac)).isTrue();
        MasterKey late = ring(Clock.fixed(retired.plus(Duration.ofDays(91)), ZoneOffset.UTC));
        assertThat(late.macMatches("unsub", "u-1", oldMac)).isFalse();
        // the ledger is a record: every ring key stays usable for verification regardless of the grace
        assertThat(late.macKeys()).hasSize(2);
    }

    @Test
    void unknownKeyAndBadFiles() throws Exception {
        byte[] k1 = key(1);
        write(MasterKey.FILE_CURRENT, b64(k1));
        MasterKey m = ring(Clock.systemUTC());
        byte[] foreign = MasterKey.of(b64(key(9)), new MockEnvironment()).sealString("x", "p");
        assertThatThrownBy(() -> m.open(foreign, "p")).isInstanceOf(MasterKey.KeyUnavailableException.class)
                .hasMessageContaining(MasterKey.kid(key(9)));

        // a history sealed with a key that is neither current nor next: the previous ring stays in use
        history(key(5), Map.of(key(4), Instant.now()));
        m.reload();
        assertThat(m.loadProblem()).contains("neither the current nor the next");
        assertThat(m.currentKid()).isEqualTo(MasterKey.kid(k1));
        assertThatThrownBy(() -> ring(Clock.systemUTC())).isInstanceOf(IllegalStateException.class);

        // a broken key file is reported, never silently replaced
        Files.delete(dir.resolve(MasterKey.FILE_HISTORY));
        write(MasterKey.FILE_NEXT, "not-base64!");
        m.reload();
        assertThat(m.loadProblem()).contains("not base64");
        assertThat(m.sealingKid()).isEqualTo(MasterKey.kid(k1));
        assertThat(List.of(m.keys().getFirst().role())).containsExactly("current");
    }
}
