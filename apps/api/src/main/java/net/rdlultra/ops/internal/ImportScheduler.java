package net.rdlultra.ops.internal;

import net.javacrumbs.shedlock.spring.annotation.SchedulerLock;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/** rdl-sis import (O9): password wipe after the snapshot, approved request → migration job, auto-resume. */
@Component
class ImportScheduler {

    private static final Logger log = LoggerFactory.getLogger(ImportScheduler.class);
    private final ImportService imports;

    ImportScheduler(ImportService imports) {
        this.imports = imports;
    }

    @Scheduled(fixedDelayString = "${app.ops.import-interval:PT20S}", initialDelayString = "${app.ops.import-initial-delay:PT30S}")
    @SchedulerLock(name = "ops-import", lockAtMostFor = "PT5M")
    public void run() {
        try {
            imports.advance();
        } catch (RuntimeException e) {
            log.warn("import scheduler run failed: {}", e.toString());
        }
    }
}
