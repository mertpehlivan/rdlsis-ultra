package net.rdlultra.ops.internal;

import net.javacrumbs.shedlock.spring.annotation.SchedulerLock;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/** Daily update check, updates scheduled into the maintenance window and the optional patch auto-update (O5). */
@Component
class UpdateScheduler {

    private static final Logger log = LoggerFactory.getLogger(UpdateScheduler.class);
    private final UpdateOpsService updateOps;

    UpdateScheduler(UpdateOpsService updateOps) {
        this.updateOps = updateOps;
    }

    @Scheduled(fixedDelayString = "${app.ops.update-schedule-interval:PT5M}", initialDelayString = "${app.ops.update-schedule-initial-delay:PT3M}")
    @SchedulerLock(name = "ops-update-schedule", lockAtMostFor = "PT10M")
    public void run() {
        try {
            updateOps.scheduledJobs();
        } catch (RuntimeException e) {
            log.warn("update scheduler run failed: {}", e.toString());
        }
    }
}
