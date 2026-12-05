package net.rdlultra.ops.internal;

import net.javacrumbs.shedlock.spring.annotation.SchedulerLock;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/** Quarterly restore drill and nightly offsite copy as system jobs (O4). One replica at a time. */
@Component
class BackupScheduler {

    private static final Logger log = LoggerFactory.getLogger(BackupScheduler.class);
    private final BackupOpsService backupOps;

    BackupScheduler(BackupOpsService backupOps) {
        this.backupOps = backupOps;
    }

    @Scheduled(fixedDelayString = "${app.ops.backup-schedule-interval:PT15M}", initialDelayString = "${app.ops.backup-schedule-initial-delay:PT2M}")
    @SchedulerLock(name = "ops-backup-schedule", lockAtMostFor = "PT10M")
    public void run() {
        try {
            backupOps.scheduledJobs();
        } catch (RuntimeException e) {
            log.warn("backup scheduler run failed: {}", e.toString());
        }
    }
}
