package net.rdlultra.ops.internal;

import net.javacrumbs.shedlock.spring.annotation.SchedulerLock;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/**
 * O7: the daily hardening audit (system job), the pick-up of finished audits (panel, schedule, `ultra audit`) and the
 * notification of break-glass actions the root CLI recorded. One replica at a time.
 */
@Component
class HardeningScheduler {

    private static final Logger log = LoggerFactory.getLogger(HardeningScheduler.class);
    private final HardeningService hardening;

    HardeningScheduler(HardeningService hardening) {
        this.hardening = hardening;
    }

    @Scheduled(cron = "${app.ops.hardening-cron:0 40 4 * * *}")
    @SchedulerLock(name = "ops-hardening-daily", lockAtMostFor = "PT10M")
    public void daily() {
        try {
            hardening.scheduledRun();
        } catch (RuntimeException e) {
            log.warn("daily hardening audit could not be started: {}", e.toString());
        }
    }

    @Scheduled(fixedDelayString = "${app.ops.hardening-poll-interval:PT5M}", initialDelayString = "${app.ops.hardening-poll-initial-delay:PT1M}")
    @SchedulerLock(name = "ops-hardening-poll", lockAtMostFor = "PT4M")
    public void poll() {
        try {
            hardening.poll();
        } catch (RuntimeException e) {
            log.warn("hardening result pick-up failed: {}", e.toString());
        }
    }

    @Scheduled(fixedDelayString = "${app.ops.break-glass-interval:PT1M}", initialDelayString = "${app.ops.break-glass-initial-delay:PT20S}")
    @SchedulerLock(name = "ops-break-glass", lockAtMostFor = "PT1M")
    public void breakGlass() {
        try {
            int n = hardening.notifyBreakGlass();
            if (n > 0) {
                log.warn("{} break-glass action(s) of the host CLI notified to the operators", n);
            }
        } catch (RuntimeException e) {
            log.warn("break-glass notification failed: {}", e.toString());
        }
    }
}
