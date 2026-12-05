package net.rdlultra.ops.internal;

import net.javacrumbs.shedlock.spring.annotation.SchedulerLock;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/**
 * Keeps the API's job records in step with the agent (the source of truth for job state, agent-protocol §8) and
 * expires four-eyes requests nobody approved within 24 h (K30). One replica at a time.
 */
@Component
class OpsMirror {

    private final OpsService service;

    OpsMirror(OpsService service) {
        this.service = service;
    }

    @Scheduled(fixedDelayString = "${app.ops.mirror-interval:PT15S}", initialDelayString = "PT20S")
    @SchedulerLock(name = "ops-mirror", lockAtMostFor = "PT5M")
    public void sync() {
        service.expireDue();
        if (service.agentConfigured()) {
            service.syncOpen();
            try {
                service.adoptRestores();
            } catch (RuntimeException e) {
                org.slf4j.LoggerFactory.getLogger(OpsMirror.class).debug("ops mirror: restore adoption skipped: {}", e.toString());
            }
        }
    }
}
