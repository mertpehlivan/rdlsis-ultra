package net.rdlultra.ingestion.internal;

import net.javacrumbs.shedlock.spring.annotation.SchedulerLock;
import net.rdlultra.people.PeopleEvents;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Configuration;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.modulith.events.ApplicationModuleListener;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.util.List;
import java.util.UUID;

@Configuration
@EnableConfigurationProperties(MawProperties.class)
class IngestionConfig {
}

/**
 * Scheduled MAW work, each on exactly one replica (ShedLock):
 * batched status poll + processing, harvest cadence (scheduled lane) and the weekly full pull
 * that catches what `since` misses (deactivations, quartile recomputes, merges).
 */
@Component
class IngestionJobs {

    private static final Logger log = LoggerFactory.getLogger(IngestionJobs.class);

    private final HarvestService harvest;
    private final MawClient maw;
    private final MawProperties props;
    private final JdbcTemplate jdbc;

    IngestionJobs(HarvestService harvest, MawClient maw, MawProperties props, JdbcTemplate jdbc) {
        this.harvest = harvest;
        this.maw = maw;
        this.props = props;
        this.jdbc = jdbc;
    }

    @Scheduled(fixedDelayString = "${app.maw.poll-interval:PT45S}", initialDelayString = "PT30S")
    @SchedulerLock(name = "maw-poll", lockAtMostFor = "PT10M")
    public void pollAndProcess() {
        if (!maw.configured()) {
            return;
        }
        try {
            harvest.poll();
        } catch (RuntimeException e) {
            log.warn("MAW poll failed: {}", e.getMessage());
        }
        List<UUID> ready = jdbc.queryForList("""
                select id from harvest_request where status = 'FETCHED' and (next_attempt_at is null or next_attempt_at <= now())
                order by priority = 'user' desc, updated_at limit 20""", UUID.class);
        for (UUID id : ready) {
            try {
                harvest.process(id);
            } catch (RuntimeException e) {
                log.warn("MAW processing failed for {}: {}", id, e.getMessage());
                harvest.processFailed(id, e.getMessage());
            }
        }
    }

    /** Harvest cadence (weekdays): oldest-harvested researchers with identifiers, scheduled priority. */
    @Scheduled(cron = "${app.maw.harvest-cron:0 0 17 * * MON-FRI}", zone = "Europe/Istanbul")
    @SchedulerLock(name = "maw-harvest-cadence", lockAtMostFor = "PT1H")
    public void scheduledHarvest() {
        if (!maw.configured()) {
            return;
        }
        List<UUID> due = jdbc.queryForList("""
                select p.id from person p
                left join (select person_id, max(created_at) last from harvest_request group by person_id) h on h.person_id = p.id
                where p.status = 'ACTIVE' and p.deleted_at is null
                  and exists (select 1 from person_identifier i where i.person_id = p.id and i.deleted_at is null
                              and i.scheme in ('orcid','scopus','wos_researcher_id','google_scholar'))
                order by h.last nulls first limit ?""", UUID.class, props.harvestBatch());
        for (UUID pid : due) {
            try {
                harvest.request(pid, "scheduled");
            } catch (RuntimeException e) {
                log.info("Scheduled harvest skipped for {}: {}", pid, e.getMessage());
                if (e instanceof MawClient.Unavailable) {
                    break; // budget exhausted or breaker open: try again next run
                }
            }
        }
    }

    /** Weekly full pull, spread over the week: reset watermark for 1/7 of synced people per day. */
    @Scheduled(cron = "0 30 2 * * *", zone = "Europe/Istanbul")
    @SchedulerLock(name = "maw-full-pull", lockAtMostFor = "PT30M")
    public void weeklyFullPull() {
        int n = jdbc.update("""
                update maw_sync_state set watermark = null
                where (last_full_pull_at is null or last_full_pull_at < now() - interval '7 days')
                  and abs(hashtext(person_id::text)) % 7 = extract(dow from now())::int""");
        if (n > 0) {
            log.info("Weekly full pull scheduled for {} researchers", n);
        }
    }
}

/** KVKK erasure in Ultra → erase the researcher in MAW too (A9). */
@Component
class ErasureListener {

    private static final Logger log = LoggerFactory.getLogger(ErasureListener.class);
    private final MawClient maw;

    ErasureListener(MawClient maw) {
        this.maw = maw;
    }

    @ApplicationModuleListener
    void on(PeopleEvents.PersonErased e) {
        if (e.mawResearcherId() != null && maw.configured()) {
            try {
                maw.erase(e.mawResearcherId());
            } catch (MawClient.MawError err) {
                // idempotent: a re-applied erasure (database restored from an older backup) finds MAW already clean
                if (err.status != 404 && err.status != 410) {
                    throw err;
                }
            }
            log.info("Erased MAW researcher {}", e.mawResearcherId());
        }
    }
}
