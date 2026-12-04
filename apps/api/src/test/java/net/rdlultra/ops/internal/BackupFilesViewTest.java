package net.rdlultra.ops.internal;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.FileTime;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;

import static org.assertj.core.api.Assertions.assertThat;

/** Backup status over a directory laid out like infra/backup writes it. */
class BackupFilesViewTest {

    static final Instant NOW = Instant.parse("2026-11-05T10:00:00Z");
    final Clock clock = Clock.fixed(NOW, ZoneOffset.UTC);

    @Test
    void notConfigured() {
        BackupFilesView.Status s = new BackupFilesView("", clock).status();
        assertThat(s.configured()).isFalse();
        assertThat(s.baseBackups()).isEmpty();
    }

    @Test
    void unreadableDirectory(@TempDir Path dir) {
        BackupFilesView.Status s = new BackupFilesView(dir.resolve("missing").toString(), clock).status();
        assertThat(s.configured()).isTrue();
        assertThat(s.readable()).isFalse();
        assertThat(s.warnings()).contains("backup_dir_unreadable");
    }

    @Test
    void mountedButEmptyDirectoryHasNoBaseBackupYet(@TempDir Path dir) {
        BackupFilesView.Status s = new BackupFilesView(dir.toString(), clock).status();
        assertThat(s.configured()).isTrue();
        assertThat(s.readable()).isTrue();
        assertThat(s.warnings()).contains("no_base_backup").doesNotContain("backup_dir_unreadable");
    }

    @Test
    void healthyLayout(@TempDir Path dir) throws Exception {
        Path base = Files.createDirectories(dir.resolve("base"));
        Path older = Files.createDirectories(base.resolve("20261103T023000Z"));
        Files.writeString(older.resolve("rdlultra.dump"), "x".repeat(100));
        Path latest = Files.createDirectories(base.resolve("20261105T023000Z"));
        Files.writeString(latest.resolve("rdlultra.dump.enc"), "y".repeat(300));
        Files.writeString(latest.resolve("schema-version.txt"), "17|publication index source\n");
        Files.writeString(latest.resolve("MANIFEST.sha256"), "abc  ./rdlultra.dump.enc\n");
        Files.writeString(base.resolve("LATEST"), "20261105T023000Z\n");
        Path wal = Files.createDirectories(dir.resolve("wal"));
        Path seg1 = Files.writeString(wal.resolve("000000010000000000000001"), "w");
        Path seg2 = Files.writeString(wal.resolve("000000010000000000000002"), "w");
        Files.setLastModifiedTime(seg1, FileTime.from(NOW.minus(Duration.ofHours(1))));
        Files.setLastModifiedTime(seg2, FileTime.from(NOW.minus(Duration.ofMinutes(4))));

        BackupFilesView.Status s = new BackupFilesView(dir.toString(), clock).status();
        assertThat(s.configured()).isTrue();
        assertThat(s.readable()).isTrue();
        assertThat(s.latest()).isEqualTo("20261105T023000Z");
        assertThat(s.latestAt()).isEqualTo(Instant.parse("2026-11-05T02:30:00Z"));
        assertThat(s.latestAgeSeconds()).isEqualTo(Duration.ofMinutes(450).toSeconds());
        assertThat(s.lastRunFailed()).isFalse();
        assertThat(s.baseBackups()).hasSize(2).first().satisfies(b -> {
            assertThat(b.timestamp()).isEqualTo("20261105T023000Z");
            assertThat(b.manifestPresent()).isTrue();
            assertThat(b.encrypted()).isTrue();
            assertThat(b.files()).isEqualTo(3);
            assertThat(b.schemaVersion()).isEqualTo("17|publication index source");
            assertThat(b.sizeBytes()).isGreaterThanOrEqualTo(300);
        });
        assertThat(s.baseBackups().get(1)).satisfies(b -> {
            assertThat(b.manifestPresent()).isFalse();
            assertThat(b.encrypted()).isFalse();
        });
        assertThat(s.wal().segments()).isEqualTo(2);
        assertThat(s.wal().newestSegment()).isEqualTo("000000010000000000000002");
        assertThat(s.wal().newestAgeSeconds()).isEqualTo(240);
        assertThat(s.wal().withinRpo()).isTrue();
        assertThat(s.warnings()).isEmpty();
    }

    @Test
    void ageBackupWithNestedBaseBackupIsCountedAndEncrypted(@TempDir Path dir) throws Exception {
        Path base = Files.createDirectories(dir.resolve("base"));
        Path b = Files.createDirectories(base.resolve("20261204T132931Z"));
        Path pg = Files.createDirectories(b.resolve("pgdata"));
        Files.writeString(pg.resolve("base.tar.gz.age"), "p".repeat(1000));
        Files.writeString(pg.resolve("pg_wal.tar.gz.age"), "w".repeat(10));
        Files.writeString(b.resolve("rdlultra.dump.age"), "d".repeat(200));
        Files.writeString(b.resolve("MANIFEST.sha256"), "abc  ./rdlultra.dump.age\n");
        Files.writeString(base.resolve("LATEST"), "20261204T132931Z\n");
        BackupFilesView.Status s = new BackupFilesView(dir.toString(),
                Clock.fixed(Instant.parse("2026-12-04T14:00:00Z"), ZoneOffset.UTC)).status();
        BackupFilesView.BaseBackup only = s.baseBackups().getFirst();
        assertThat(only.encrypted()).isTrue();
        assertThat(only.files()).isEqualTo(4);
        assertThat(only.sizeBytes()).isEqualTo(1000 + 10 + 200 + "abc  ./rdlultra.dump.age\n".length());
    }

    @Test
    void failedRunStaleWalAndMissingManifest(@TempDir Path dir) throws Exception {
        Path base = Files.createDirectories(dir.resolve("base"));
        Files.createDirectories(base.resolve("20261101T023000Z"));
        Files.writeString(base.resolve("LATEST"), "20261101T023000Z");
        Files.writeString(base.resolve("LAST_FAILED"), "");
        Path wal = Files.createDirectories(dir.resolve("wal"));
        Path seg = Files.writeString(wal.resolve("000000010000000000000009"), "w");
        Files.setLastModifiedTime(seg, FileTime.from(NOW.minus(Duration.ofMinutes(40))));

        BackupFilesView.Status s = new BackupFilesView(dir.toString(), clock).status();
        assertThat(s.lastRunFailed()).isTrue();
        assertThat(s.wal().withinRpo()).isFalse();
        assertThat(s.warnings()).contains("last_backup_failed", "base_backup_stale", "latest_manifest_missing", "wal_archive_stale");
    }
}
