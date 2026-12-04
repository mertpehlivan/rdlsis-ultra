package net.rdlultra.analytics.internal;

import net.javacrumbs.shedlock.spring.annotation.SchedulerLock;
import net.rdlultra.activities.ActivityEvents;
import net.rdlultra.ingestion.IngestionEvents;
import net.rdlultra.organization.UnitEvents;
import net.rdlultra.people.PeopleEvents;
import net.rdlultra.scholarly.ScholarlyEvents;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.modulith.events.ApplicationModuleListener;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.util.List;
import java.util.Set;

/**
 * Domain events → projector (asynchronous, after commit, at-least-once via the event publication
 * registry). Every handler is idempotent: it re-reads the aggregate.
 */
@Component
class ProjectionListener {

    private static final Logger log = LoggerFactory.getLogger(ProjectionListener.class);

    private final Projector projector;
    private final NewtonService newton;
    private final ResultCache cache;

    ProjectionListener(Projector projector, NewtonService newton, ResultCache cache) {
        this.projector = projector;
        this.newton = newton;
        this.cache = cache;
    }

    @ApplicationModuleListener
    void on(ScholarlyEvents.PublicationChanged e) {
        projector.projectWorks(List.of(e.publicationId()));
    }

    @ApplicationModuleListener
    void on(ScholarlyEvents.PublicationRemoved e) {
        projector.projectWorks(List.of(e.publicationId()));
    }

    @ApplicationModuleListener
    void on(ActivityEvents.RecordChanged e) {
        projector.projectRecords(List.of(e.recordId()));
    }

    @ApplicationModuleListener
    void on(PeopleEvents.PersonChanged e) {
        projector.projectPersons(List.of(e.personId()));
    }

    @ApplicationModuleListener
    void on(PeopleEvents.AffiliationChanged e) {
        projector.projectPersons(List.of(e.personId()));
    }

    @ApplicationModuleListener
    void on(PeopleEvents.PersonErased e) {
        projector.projectPersons(List.of(e.personId()));
    }

    @ApplicationModuleListener
    void on(UnitEvents.UnitChanged e) {
        projector.refreshUnitPaths();
    }

    @ApplicationModuleListener
    void on(UnitEvents.UnitsMerged e) {
        projector.projectPersons(projector.personsOfUnits(Set.of(e.sourceId(), e.targetId())));
    }

    @ApplicationModuleListener
    void on(IngestionEvents.ResearcherWorksSynced e) {
        projector.projectWorks(e.changedPublicationIds());
        projector.projectDataQuality(List.of(e.personId()));
    }

    @ApplicationModuleListener
    void on(IngestionEvents.InboxChanged e) {
        projector.projectDataQuality(List.of(e.personId()));
    }

    /** Nightly projection reconciliation (§3.1, §6.3): recompute, compare, repair and alert. */
    @Scheduled(cron = "${app.analytics.reconcile-cron:0 30 3 * * *}")
    @SchedulerLock(name = "analytics-reconcile", lockAtMostFor = "PT2H")
    void nightlyReconcile() {
        var report = projector.reconcile(true);
        if (report.totalDrift() > 0) {
            log.warn("Analytics reconciliation repaired drift: {}", report.drift());
        }
        cache.clear();
    }

    /** Nightly RDL Newton recomputation with the published configuration (inputs stored with every score). */
    @Scheduled(cron = "${app.analytics.newton-cron:0 15 4 * * *}")
    @SchedulerLock(name = "analytics-newton", lockAtMostFor = "PT1H")
    void nightlyNewton() {
        newton.recomputeAll();
    }
}
