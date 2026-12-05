package net.rdlultra.people.internal;

import net.javacrumbs.shedlock.spring.annotation.SchedulerLock;
import net.rdlultra.audit.AuditEntry;
import net.rdlultra.audit.AuditLog;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

/**
 * Keeps the database in line with the KVKK erasure ledger, at start-up and every
 * {@code app.erasure-ledger.replay-interval} (one replica at a time, ShedLock):
 * <ol>
 *   <li>reconcile: an {@code intent} older than {@code app.erasure-ledger.reconcile-grace} without outcome gets
 *       {@code committed} when the person is erased in the database, {@code aborted} when the person exists and is not
 *       (a person missing from the database leaves the intent open);</li>
 *   <li>replay: every person with a {@code committed} entry who exists and is not erased (a restore from an older
 *       backup brought the data back) is erased again — audited as a system action, without new ledger entries.</li>
 * </ol>
 */
@Component
class ErasureLedgerJobs {

    private static final Logger log = LoggerFactory.getLogger(ErasureLedgerJobs.class);

    record Result(int committed, int aborted, int reapplied, int failed) {
    }

    private final FileErasureLedger ledger;
    private final PeopleService people;
    private final Duration grace;
    private final Clock clock;
    private final AuditLog audit;
    private final Duration preCopyRetention;

    ErasureLedgerJobs(FileErasureLedger ledger, PeopleService people,
                      @Value("${app.erasure-ledger.reconcile-grace:PT5M}") Duration grace, Clock clock, AuditLog audit,
                      @Value("${app.erasure-ledger.pre-copy-retention:P30D}") Duration preCopyRetention) {
        this.audit = audit;
        this.preCopyRetention = preCopyRetention;
        this.ledger = ledger;
        this.people = people;
        this.grace = grace;
        this.clock = clock;
    }

    @EventListener(ApplicationReadyEvent.class)
    @SchedulerLock(name = "people-erasure-ledger", lockAtMostFor = "PT30M")
    public void onReady() {
        runSafely("start-up");
    }

    @Scheduled(fixedDelayString = "${app.erasure-ledger.replay-interval:PT10M}",
            initialDelayString = "${app.erasure-ledger.replay-interval:PT10M}")
    @SchedulerLock(name = "people-erasure-ledger", lockAtMostFor = "PT30M")
    public void periodic() {
        runSafely("periodic");
    }

    /**
     * O7 retention: the copies a KEK rotation keeps of the previous ledger file are deleted after
     * {@code app.erasure-ledger.pre-copy-retention} (default 30 days; the newest copy always stays), audited.
     */
    @Scheduled(cron = "${app.erasure-ledger.pre-copy-prune-cron:0 20 4 * * *}")
    @SchedulerLock(name = "people-erasure-ledger-prune", lockAtMostFor = "PT10M")
    public void prunePreCopies() {
        try {
            List<String> deleted = ledger.prunePreCopies(preCopyRetention);
            if (!deleted.isEmpty()) {
                audit.record(AuditEntry.of("people.erasure_ledger.copies_pruned", "ErasureLedger", "erasure-ledger")
                        .withChanges(Map.of("deleted", deleted, "retention", preCopyRetention.toString())));
                log.info("KVKK erasure ledger: {} pre-rotation cop(ies) older than {} deleted", deleted.size(),
                        preCopyRetention);
            }
        } catch (RuntimeException e) {
            log.warn("KVKK erasure ledger copy retention failed: {}", e.toString());
        }
    }

    private void runSafely(String trigger) {
        try {
            Result r = run(grace);
            if (r.reapplied() > 0 || r.failed() > 0) {
                log.warn("KVKK erasure ledger ({}): {} erasure(s) re-applied after restore, {} failed", trigger,
                        r.reapplied(), r.failed());
            }
        } catch (RuntimeException e) {
            log.error("KVKK erasure ledger replay ({}) failed", trigger, e);
        }
    }

    /** Full verify, reconcile open intents older than {@code reconcileGrace}, then replay. */
    public synchronized Result run(Duration reconcileGrace) {
        ledger.verifyFully();
        int committed = 0;
        int aborted = 0;
        Instant cutoff = Instant.now(clock).minus(reconcileGrace);
        for (FileErasureLedger.Entry intent : ledger.unresolvedIntents()) {
            UUID id = intent.personId();
            if (ledger.inFlight(id) || intent.at().isAfter(cutoff)) {
                continue;
            }
            Optional<Person.Status> stored = people.storedStatus(id);
            if (stored.isEmpty()) {
                continue;
            }
            if (stored.get() == Person.Status.ERASED) {
                ledger.append(FileErasureLedger.Op.COMMITTED, id);
                committed++;
            } else {
                ledger.append(FileErasureLedger.Op.ABORTED, id);
                aborted++;
            }
        }
        int reapplied = 0;
        int failed = 0;
        List<UUID> pending = people.notErased(ledger.committedSubjects());
        for (UUID id : pending) {
            try {
                if (people.reapplyErasure(id)) {
                    reapplied++;
                }
            } catch (RuntimeException e) {
                failed++;
                log.error("KVKK erasure re-application failed for person:{}", id, e);
            }
        }
        ledger.recordReplay(reapplied, Instant.now(clock));
        return new Result(committed, aborted, reapplied, failed);
    }
}
