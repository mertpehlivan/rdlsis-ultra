package net.rdlultra.ops.internal;

import net.javacrumbs.shedlock.spring.annotation.SchedulerLock;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/** O8: carries a pre-O8 heartbeat decision into the settings (HeartbeatOpsService#carryOver). One replica at a time. */
@Component
class HeartbeatScheduler {

    private static final Logger log = LoggerFactory.getLogger(HeartbeatScheduler.class);
    private final HeartbeatOpsService heartbeat;

    HeartbeatScheduler(HeartbeatOpsService heartbeat) {
        this.heartbeat = heartbeat;
    }

    @Scheduled(fixedDelayString = "${app.ops.heartbeat-schedule-interval:PT10M}", initialDelayString = "${app.ops.heartbeat-schedule-initial-delay:PT3M}")
    @SchedulerLock(name = "ops-heartbeat-carry-over", lockAtMostFor = "PT5M")
    public void run() {
        try {
            heartbeat.carryOver();
        } catch (RuntimeException e) {
            log.warn("heartbeat carry-over run failed: {}", e.toString());
        }
    }
}
