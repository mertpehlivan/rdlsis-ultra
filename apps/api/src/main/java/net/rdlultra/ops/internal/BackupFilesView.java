package net.rdlultra.ops.internal;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.FileVisitResult;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.SimpleFileVisitor;
import java.nio.file.attribute.BasicFileAttributes;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.concurrent.atomic.AtomicLong;
import java.util.stream.Stream;

/**
 * Read-only view of the backup directory written by infra/backup (mounted read-only into the API container):
 * {@code base/<yyyyMMddTHHmmssZ>/} with {@code MANIFEST.sha256} (encrypted artefacts end in {@code .age}, legacy
 * AES-CBC ones in {@code .enc}),
 * {@code base/LATEST}, {@code base/LAST_FAILED} and archived WAL segments in {@code wal/}. The age of the newest
 * WAL segment is the RPO indicator (target ≤ 15 min, archive_timeout = 5 min).
 *
 * <p>Moved from the platform module (F8) into ops: {@code GET /api/v1/admin/ops/backups} returns this view (unchanged
 * top-level fields, so existing clients keep working) merged with the agent's authoritative list (status, manifest
 * authentication, verification) under {@code agent}. It stays as the fallback path of K33 (cron backups, no agent).
 */
@Service
class BackupFilesView {

    static final DateTimeFormatter TS = DateTimeFormatter.ofPattern("yyyyMMdd'T'HHmmss'Z'");
    static final Duration RPO_TARGET = Duration.ofMinutes(15);
    static final Duration BASE_MAX_AGE = Duration.ofHours(26);

    private final String backupDir;
    private final Clock clock;

    BackupFilesView(@Value("${app.ops.backup-dir:}") String backupDir, Clock clock) {
        this.backupDir = backupDir == null ? "" : backupDir.strip();
        this.clock = clock;
    }

    record BaseBackup(String timestamp, Instant takenAt, long sizeBytes, int files, boolean manifestPresent,
                      boolean encrypted, String schemaVersion) {
    }

    record WalStatus(int segments, String newestSegment, Instant newestAt, Long newestAgeSeconds, boolean withinRpo) {
    }

    record Status(boolean configured, boolean readable, String latest, Instant latestAt, Long latestAgeSeconds,
                  boolean lastRunFailed, Instant lastFailedAt, List<BaseBackup> baseBackups, WalStatus wal,
                  long rpoTargetSeconds, List<String> warnings) {
    }

    Status status() {
        if (backupDir.isEmpty()) {
            return new Status(false, false, null, null, null, false, null, List.of(), null, RPO_TARGET.toSeconds(), List.of());
        }
        Path root = Path.of(backupDir);
        Path base = root.resolve("base");
        if (!Files.isDirectory(root) || !Files.isReadable(root) || (Files.exists(base) && (!Files.isDirectory(base)
                || !Files.isReadable(base)))) {
            return new Status(true, false, null, null, null, false, null, List.of(), null, RPO_TARGET.toSeconds(),
                    List.of("backup_dir_unreadable"));
        }
        Instant now = Instant.now(clock);
        if (!Files.exists(base)) {
            // mounted and readable but no backup has run yet: not an access problem
            WalStatus wal = wal(root.resolve("wal"), now);
            List<String> w = new ArrayList<>(List.of("no_base_backup"));
            if (wal == null || wal.newestAt() == null) {
                w.add("no_wal_archive");
            }
            return new Status(true, true, null, null, null, false, null, List.of(), wal, RPO_TARGET.toSeconds(), w);
        }
        List<String> warnings = new ArrayList<>();
        List<BaseBackup> backups = new ArrayList<>();
        try (Stream<Path> dirs = Files.list(base)) {
            for (Path d : dirs.filter(Files::isDirectory).sorted(Comparator.comparing(Path::getFileName).reversed()).toList()) {
                backups.add(describe(d));
            }
        } catch (IOException e) {
            warnings.add("backup_dir_unreadable");
        }
        String latest = readFirstLine(base.resolve("LATEST"));
        Instant latestAt = latest == null ? null : parse(latest);
        Path failed = base.resolve("LAST_FAILED");
        boolean lastFailed = Files.exists(failed);
        Instant failedAt = lastFailed ? modified(failed) : null;
        Long latestAge = latestAt == null ? null : Duration.between(latestAt, now).toSeconds();
        if (lastFailed) {
            warnings.add("last_backup_failed");
        }
        if (latestAt == null) {
            warnings.add("no_base_backup");
        } else if (Duration.between(latestAt, now).compareTo(BASE_MAX_AGE) > 0) {
            warnings.add("base_backup_stale");
        }
        if (latest != null && backups.stream().filter(b -> b.timestamp().equals(latest)).noneMatch(BaseBackup::manifestPresent)) {
            warnings.add("latest_manifest_missing");
        }
        WalStatus wal = wal(root.resolve("wal"), now);
        if (wal == null || wal.newestAt() == null) {
            warnings.add("no_wal_archive");
        } else if (!wal.withinRpo()) {
            warnings.add("wal_archive_stale");
        }
        return new Status(true, true, latest, latestAt, latestAge, lastFailed, failedAt, backups, wal, RPO_TARGET.toSeconds(),
                warnings);
    }

    /**
     * Size, file count and encryption of one backup. Subdirectories the API cannot read (pg_basebackup creates
     * {@code pgdata/} 0700 in older backups) are skipped instead of aborting the walk; artefacts encrypted with age
     * end in {@code .age}, legacy AES-CBC ones in {@code .enc}.
     */
    private BaseBackup describe(Path dir) {
        AtomicLong size = new AtomicLong();
        int[] files = {0};
        boolean[] enc = {false};
        try {
            Files.walkFileTree(dir, new SimpleFileVisitor<>() {
                @Override
                public FileVisitResult visitFile(Path f, BasicFileAttributes attrs) {
                    if (attrs.isRegularFile()) {
                        files[0]++;
                        size.addAndGet(attrs.size());
                        String n = f.getFileName().toString();
                        if (n.endsWith(".age") || n.endsWith(".enc")) {
                            enc[0] = true;
                        }
                    }
                    return FileVisitResult.CONTINUE;
                }

                @Override
                public FileVisitResult visitFileFailed(Path f, IOException e) {
                    return FileVisitResult.CONTINUE; // unreadable entry: report what we can see
                }
            });
        } catch (IOException | UncheckedIOException e) {
            // partially readable: report what we saw
        }
        String name = dir.getFileName().toString();
        return new BaseBackup(name, parse(name), size.get(), files[0], Files.isRegularFile(dir.resolve("MANIFEST.sha256")),
                enc[0], readFirstLine(dir.resolve("schema-version.txt")));
    }

    private WalStatus wal(Path wal, Instant now) {
        if (!Files.isDirectory(wal)) {
            return null;
        }
        try (Stream<Path> s = Files.list(wal)) {
            List<Path> segs = s.filter(Files::isRegularFile).toList();
            Path newest = segs.stream().max(Comparator.comparing(BackupFilesView::modified)).orElse(null);
            if (newest == null) {
                return new WalStatus(0, null, null, null, false);
            }
            Instant at = modified(newest);
            long age = Duration.between(at, now).toSeconds();
            return new WalStatus(segs.size(), newest.getFileName().toString(), at, age, age <= RPO_TARGET.toSeconds());
        } catch (IOException e) {
            return null;
        }
    }

    static Instant parse(String ts) {
        try {
            return LocalDateTime.parse(ts.strip(), TS).toInstant(ZoneOffset.UTC);
        } catch (DateTimeParseException e) {
            return null;
        }
    }

    private static String readFirstLine(Path f) {
        try {
            if (!Files.isRegularFile(f)) {
                return null;
            }
            List<String> lines = Files.readAllLines(f, StandardCharsets.UTF_8);
            return lines.isEmpty() || lines.getFirst().isBlank() ? null : lines.getFirst().strip();
        } catch (IOException e) {
            return null;
        }
    }

    private static long sizeOf(Path f) {
        try {
            return Files.size(f);
        } catch (IOException e) {
            return 0;
        }
    }

    private static Instant modified(Path f) {
        try {
            return Files.readAttributes(f, BasicFileAttributes.class).lastModifiedTime().toInstant();
        } catch (IOException e) {
            return Instant.EPOCH;
        }
    }
}
