package net.rdlultra.ops.internal;

import net.javacrumbs.shedlock.spring.annotation.SchedulerLock;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/**
 * O6 schedules (one replica each): the KEK rotation driver (every 10 s; it only talks to the agent while a rotation
 * is open or a next KEK is staged), the re-seal sweep (hourly) and the daily certificate check.
 */
@Component
class CertSecretScheduler {

    private static final Logger log = LoggerFactory.getLogger(CertSecretScheduler.class);
    private final SecretOpsService secrets;
    private final CertOpsService certs;

    CertSecretScheduler(SecretOpsService secrets, CertOpsService certs) {
        this.secrets = secrets;
        this.certs = certs;
    }

    @Scheduled(fixedDelayString = "${app.ops.kek-driver-interval:PT10S}", initialDelayString = "${app.ops.kek-driver-initial-delay:PT30S}")
    @SchedulerLock(name = "ops-kek-driver", lockAtMostFor = "PT2H")
    public void kekDriver() {
        try {
            secrets.drive();
        } catch (RuntimeException e) {
            log.warn("KEK rotation driver failed: {}", e.toString());
        }
    }

    @Scheduled(fixedDelayString = "${app.ops.kek-sweep-interval:PT1H}", initialDelayString = "${app.ops.kek-sweep-initial-delay:PT2M}")
    @SchedulerLock(name = "ops-kek-sweep", lockAtMostFor = "PT2H")
    public void kekSweep() {
        try {
            secrets.sweep();
        } catch (RuntimeException e) {
            log.warn("KEK re-seal sweep failed: {}", e.toString());
        }
    }

    @Scheduled(fixedDelayString = "${app.ops.cert-check-interval:PT1H}", initialDelayString = "${app.ops.cert-check-initial-delay:PT4M}")
    @SchedulerLock(name = "ops-cert-check", lockAtMostFor = "PT10M")
    public void certCheck() {
        try {
            certs.scheduled();
        } catch (RuntimeException e) {
            log.warn("certificate check failed: {}", e.toString());
        }
    }
}
