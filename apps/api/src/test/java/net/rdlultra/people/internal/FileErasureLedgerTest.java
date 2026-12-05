package net.rdlultra.people.internal;

import net.rdlultra.people.ErasureLedger;
import net.rdlultra.shared.crypto.MasterKey;
import net.rdlultra.shared.domain.DomainException;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.DisabledOnOs;
import org.junit.jupiter.api.condition.OS;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.mock.env.MockEnvironment;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.SecureRandom;
import java.time.Clock;
import java.util.ArrayList;
import java.util.Base64;
import java.util.Collections;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/** KVKK erasure ledger file format: hash chain, tamper detection, no personal data. */
class FileErasureLedgerTest {

    @TempDir
    Path dir;

    private static MasterKey newKey() {
        byte[] k = new byte[32];
        new SecureRandom().nextBytes(k);
        return MasterKey.of(Base64.getEncoder().encodeToString(k), new MockEnvironment());
    }

    private final MasterKey key = newKey();

    private FileErasureLedger ledger() {
        return new FileErasureLedger(dir.toString(), key, Clock.systemUTC());
    }

    private Path file() {
        return dir.resolve(FileErasureLedger.FILE);
    }

    private List<String> lines() throws Exception {
        return new ArrayList<>(Files.readAllLines(file(), StandardCharsets.UTF_8));
    }

    private void write(List<String> lines) throws Exception {
        Files.writeString(file(), String.join("\n", lines) + "\n", StandardCharsets.UTF_8);
    }

    /** Six entries: three erasures, the second one aborted. */
    private List<UUID> seed(FileErasureLedger l) {
        UUID a = UUID.randomUUID();
        UUID b = UUID.randomUUID();
        UUID c = UUID.randomUUID();
        l.append(FileErasureLedger.Op.INTENT, a);
        l.append(FileErasureLedger.Op.COMMITTED, a);
        l.append(FileErasureLedger.Op.INTENT, b);
        l.append(FileErasureLedger.Op.ABORTED, b);
        l.append(FileErasureLedger.Op.INTENT, c);
        l.append(FileErasureLedger.Op.COMMITTED, c);
        return List.of(a, b, c);
    }

    @Test
    void appendsAndVerifiesTheChain() throws Exception {
        FileErasureLedger l = ledger();
        assertThat(l.status().entries()).isZero();
        assertThat(l.status().verified()).isTrue();
        assertThat(l.status().available()).isTrue();
        List<UUID> ids = seed(l);

        ErasureLedger.Status s = l.status();
        assertThat(s.problem()).isNull();
        assertThat(s.verified()).isTrue();
        assertThat(s.entries()).isEqualTo(6);
        assertThat(s.erasures()).isEqualTo(2);
        assertThat(s.lastEntryAt()).isNotNull();
        assertThat(l.committedSubjects()).containsExactly(ids.get(0), ids.get(2));
        assertThat(l.unresolvedIntents()).isEmpty();

        // a fresh instance (restart) verifies the whole file and continues the chain
        FileErasureLedger again = ledger();
        assertThat(again.status().verified()).isTrue();
        UUID d = UUID.randomUUID();
        again.append(FileErasureLedger.Op.INTENT, d);
        assertThat(again.unresolvedIntents()).extracting(FileErasureLedger.Entry::personId).containsExactly(d);
        assertThat(ledger().status().problem()).isNull();
        assertThat(lines()).hasSize(7);
        assertThat(lines().getFirst()).contains("\"seq\":1").contains("\"prev\":\"genesis\"")
                .contains("\"subject\":\"person:" + ids.get(0) + "\"");
    }

    @Test
    void containsOnlyOpaqueIdsAndTimestamps() throws Exception {
        seed(ledger());
        for (String line : lines()) {
            assertThat(line).matches("\\{\"seq\":\\d+,\"ts\":\"[0-9TZ:.\\-]+\",\"op\":\"(intent|committed|aborted)\","
                    + "\"subject\":\"person:[0-9a-f\\-]{36}\",\"prev\":\"[A-Za-z0-9_\\-]+\",\"kid\":\"[A-Za-z0-9_\\-]{8}\","
                    + "\"mac\":\"[A-Za-z0-9_\\-]{43}\"}");
        }
    }

    @Test
    void detectsAModifiedLine() throws Exception {
        List<UUID> ids = seed(ledger());
        List<String> lines = lines();
        lines.set(2, lines.get(2).replace(ids.get(1).toString(), UUID.randomUUID().toString()));
        write(lines);
        ErasureLedger.Status s = ledger().status();
        assertThat(s.verified()).isFalse();
        assertThat(s.problem()).isEqualTo("invalid mac at entry 3");
    }

    @Test
    void forgedCommittedEntryIsNotReplayed() throws Exception {
        seed(ledger());
        List<String> lines = lines();
        UUID victim = UUID.randomUUID();
        lines.set(5, lines.get(5).replaceAll("person:[0-9a-f\\-]{36}", "person:" + victim));
        write(lines);
        FileErasureLedger l = ledger();
        assertThat(l.status().problem()).isEqualTo("invalid mac at entry 6");
        assertThat(l.committedSubjects()).doesNotContain(victim).hasSize(1);
    }

    @Test
    void detectsADeletedLine() throws Exception {
        seed(ledger());
        List<String> lines = lines();
        lines.remove(2);
        write(lines);
        ErasureLedger.Status s = ledger().status();
        assertThat(s.verified()).isFalse();
        assertThat(s.problem()).isEqualTo("chain broken at entry 4");
    }

    @Test
    void detectsATruncatedTail() throws Exception {
        seed(ledger());
        List<String> lines = lines();
        lines.removeLast();
        write(lines);
        ErasureLedger.Status s = ledger().status();
        assertThat(s.verified()).isFalse();
        assertThat(s.problem()).isEqualTo("ledger truncated: head at entry 6, file ends at entry 5");
    }

    @Test
    void detectsADeletedLedgerFile() throws Exception {
        seed(ledger());
        Files.delete(file());
        assertThat(ledger().status().problem()).isEqualTo("ledger truncated: head at entry 6, file ends at entry 0");
    }

    @Test
    void detectsReorderedLines() throws Exception {
        seed(ledger());
        List<String> lines = lines();
        Collections.swap(lines, 3, 4);
        write(lines);
        ErasureLedger.Status s = ledger().status();
        assertThat(s.verified()).isFalse();
        assertThat(s.problem()).isEqualTo("chain broken at entry 5");
    }

    @Test
    void detectsAnUnreadableLine() throws Exception {
        seed(ledger());
        List<String> lines = lines();
        lines.set(1, "{not json");
        write(lines);
        assertThat(ledger().status().problem()).isEqualTo("unreadable entry at line 2");
    }

    @Test
    void wrongKeyIsReportedAndNothingIsTrusted() throws Exception {
        seed(ledger());
        FileErasureLedger other = new FileErasureLedger(dir.toString(), newKey(), Clock.systemUTC());
        ErasureLedger.Status s = other.status();
        assertThat(s.verified()).isFalse();
        assertThat(s.problem()).startsWith("entry 1 signed with an unknown key (kid ");
        assertThat(other.committedSubjects()).isEmpty();
        assertThat(other.unresolvedIntents()).isEmpty();
    }

    @Test
    void tornTrailingLineIsCutByTheNextWriter() throws Exception {
        seed(ledger());
        Files.writeString(file(), "{\"seq\":7,\"ts\":\"2026-", StandardCharsets.UTF_8,
                java.nio.file.StandardOpenOption.APPEND);
        FileErasureLedger l = ledger();
        // a partial line is not (yet) an entry
        assertThat(l.status().entries()).isEqualTo(6);
        assertThat(l.status().problem()).isNull();
        l.append(FileErasureLedger.Op.INTENT, UUID.randomUUID());
        assertThat(lines()).hasSize(7);
        assertThat(ledger().status().problem()).isNull();
    }

    @Test
    void concurrentAppendsKeepTheChain() throws Exception {
        FileErasureLedger l = ledger();
        FileErasureLedger second = ledger(); // a second instance on the same directory (another replica)
        ExecutorService pool = Executors.newFixedThreadPool(8);
        try {
            List<Future<?>> futures = new ArrayList<>();
            for (int i = 0; i < 40; i++) {
                FileErasureLedger target = i % 2 == 0 ? l : second;
                futures.add(pool.submit(() -> target.append(FileErasureLedger.Op.INTENT, UUID.randomUUID())));
            }
            for (Future<?> f : futures) {
                f.get();
            }
        } finally {
            pool.shutdown();
        }
        ErasureLedger.Status s = ledger().status();
        assertThat(s.problem()).isNull();
        assertThat(s.entries()).isEqualTo(40);
    }

    @Test
    @DisabledOnOs(OS.WINDOWS)
    void unwritableDirectoryFailsTheAppend() throws Exception {
        FileErasureLedger l = ledger();
        seed(l);
        Files.setPosixFilePermissions(dir, java.nio.file.attribute.PosixFilePermissions.fromString("r-x------"));
        Files.setPosixFilePermissions(file(), java.nio.file.attribute.PosixFilePermissions.fromString("r--------"));
        try {
            org.junit.jupiter.api.Assumptions.assumeFalse(Files.isWritable(dir), "running as root");
            assertThatThrownBy(() -> l.append(FileErasureLedger.Op.INTENT, UUID.randomUUID()))
                    .isInstanceOf(DomainException.Failed.class);
            assertThat(l.status().available()).isFalse();
            assertThat(l.status().problem()).isEqualTo("directory not writable");
        } finally {
            Files.setPosixFilePermissions(dir, java.nio.file.attribute.PosixFilePermissions.fromString("rwx------"));
            Files.setPosixFilePermissions(file(), java.nio.file.attribute.PosixFilePermissions.fromString("rw-------"));
        }
    }

    @Test
    void ledgerPathThatIsAFileFailsTheAppend() throws Exception {
        Path notADir = dir.resolve("blocked");
        Files.writeString(notADir, "x");
        FileErasureLedger l = new FileErasureLedger(notADir.toString(), key, Clock.systemUTC());
        assertThat(l.status().available()).isFalse();
        assertThat(l.status().problem()).isEqualTo("directory not writable");
        assertThatThrownBy(() -> l.append(FileErasureLedger.Op.INTENT, UUID.randomUUID()))
                .isInstanceOf(DomainException.Failed.class);
    }

    @Test
    void preRotationCopiesArePrunedAfterRetentionKeepingTheNewest() throws Exception {
        FileErasureLedger l = ledger();
        l.append(FileErasureLedger.Op.INTENT, UUID.randomUUID());
        java.time.Instant now = java.time.Instant.now();
        for (String[] c : new String[][]{{"a-100", "40"}, {"b-200", "35"}, {"c-300", "31"}}) {
            Path p = dir.resolve(FileErasureLedger.FILE + ".pre-" + c[0]);
            Files.writeString(p, "old chain");
            Files.setLastModifiedTime(p, java.nio.file.attribute.FileTime.from(now.minus(java.time.Duration.ofDays(Long.parseLong(c[1])))));
        }
        assertThat(l.preCopies()).extracting(ErasureLedger.PreCopy::name)
                .containsExactly(FileErasureLedger.FILE + ".pre-a-100", FileErasureLedger.FILE + ".pre-b-200", FileErasureLedger.FILE + ".pre-c-300");
        // all three are older than 30 days; the newest one stays
        assertThat(l.prunePreCopies(java.time.Duration.ofDays(30)))
                .containsExactly(FileErasureLedger.FILE + ".pre-a-100", FileErasureLedger.FILE + ".pre-b-200");
        assertThat(l.preCopies()).extracting(ErasureLedger.PreCopy::name).containsExactly(FileErasureLedger.FILE + ".pre-c-300");
        assertThat(Files.exists(dir.resolve(FileErasureLedger.FILE))).isTrue();
        assertThat(l.prunePreCopies(java.time.Duration.ofDays(30))).isEmpty();
    }
}
