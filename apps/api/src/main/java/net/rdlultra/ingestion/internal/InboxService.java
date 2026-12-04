package net.rdlultra.ingestion.internal;

import net.rdlultra.shared.json.Rows;

import net.rdlultra.audit.AuditEntry;
import net.rdlultra.audit.AuditLog;
import net.rdlultra.ingestion.IngestionEvents;
import net.rdlultra.people.PeopleAuthorization;
import net.rdlultra.records.RecordForms;
import net.rdlultra.scholarly.PublicationIngest;
import net.rdlultra.shared.domain.DomainException;
import net.rdlultra.shared.domain.Ids;
import net.rdlultra.shared.json.Json;
import net.rdlultra.shared.security.CurrentUser;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.sql.Timestamp;
import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/** Researcher inbox for works proposed by MAW: approve, reject (remembered), approve all; admin batch undo. */
@Service
class InboxService {

    enum RejectReason { NOT_MINE, DUPLICATE, WRONG_DATA, OTHER }

    private final JdbcTemplate jdbc;
    private final PublicationIngest ingest;
    private final RecordForms forms;
    private final PeopleAuthorization peopleAuth;
    private final AuditLog audit;
    private final ApplicationEventPublisher events;
    private final Clock clock;

    InboxService(JdbcTemplate jdbc, PublicationIngest ingest, RecordForms forms, PeopleAuthorization peopleAuth,
                 AuditLog audit, ApplicationEventPublisher events, Clock clock) {
        this.jdbc = jdbc;
        this.ingest = ingest;
        this.forms = forms;
        this.peopleAuth = peopleAuth;
        this.audit = audit;
        this.events = events;
        this.clock = clock;
    }

    record Candidate(UUID id, long mawPublicationId, String status, UUID matchedPublication,
                     PublicationIngest.SourcePublication publication, boolean ownerFlagged, List<String> reasons,
                     Instant createdAt) {
    }

    List<Candidate> list(UUID personId, String status) {
        requireActFor(personId);
        return jdbc.query("""
                select * from ingestion_candidate where person_id = ? and status = ? order by created_at desc limit 500""",
                (rs, i) -> {
                    Map<String, Object> payload = Json.read(rs.getString("payload"), Map.class);
                    return new Candidate((UUID) rs.getObject("id"), rs.getLong("maw_publication_id"), rs.getString("status"),
                            (UUID) rs.getObject("matched_publication"),
                            Json.MAPPER.convertValue(payload.get("publication"), PublicationIngest.SourcePublication.class),
                            Boolean.TRUE.equals(payload.get("ownerFlagged")),
                            Json.read(rs.getString("reasons"), List.class), rs.getTimestamp("created_at").toInstant());
                }, personId, status);
    }

    @Transactional
    UUID approve(UUID personId, UUID candidateId, Integer authorPosition) {
        requireActFor(personId);
        Candidate c = pending(personId, candidateId);
        String type = forms.recordTypeForPublicationType(c.publication().publicationType())
                .orElseThrow(() -> new DomainException.Invalid("no_publication_record_type", c.publication().publicationType()));
        var result = ingest.upsert(personId, type, c.publication());
        if (!result.ownerLinked()) {
            if (authorPosition == null) {
                throw new DomainException.Invalid("author_position_required",
                        "The source did not identify you among the authors; choose your position");
            }
            ingest.linkPerson(result.publicationId(), personId, authorPosition);
        }
        decide(candidateId, "APPLIED", result.publicationId());
        audit.record(AuditEntry.of("inbox.approve", "IngestionCandidate", candidateId).withSubject(personId));
        events.publishEvent(new IngestionEvents.ResearcherWorksSynced(personId, List.of(result.publicationId())));
        return result.publicationId();
    }

    @Transactional
    int approveAll(UUID personId) {
        requireActFor(personId);
        int n = 0;
        for (Candidate c : list(personId, "PENDING")) {
            if (c.ownerFlagged()) {
                approve(personId, c.id(), null);
                n++;
            }
        }
        return n;
    }

    @Transactional
    void reject(UUID personId, UUID candidateId, RejectReason reason, String note) {
        requireActFor(personId);
        Candidate c = pending(personId, candidateId);
        var p = c.publication();
        jdbc.update("""
                insert into rejected_match (id, person_id, maw_publication_id, doi, wos_ut, scopus_eid, title_key, reason, note,
                  created_at, created_by)
                values (?,?,?,?,?,?,?,?,?,?,?)""", Ids.newId(), personId, p.mawPublicationId(), p.doi(), p.wosUt(),
                p.scopusEid(), HarvestService.titleKey(p), reason.name(), note, Timestamp.from(Instant.now(clock)),
                CurrentUser.id().orElse(null));
        decide(candidateId, "REJECTED", null);
        audit.record(AuditEntry.of("inbox.reject", "IngestionCandidate", candidateId).withSubject(personId)
                .withChanges(Map.of("reason", reason.name())));
        events.publishEvent(new IngestionEvents.InboxChanged(personId));
    }

    /** Restores a rejection (the work comes back to the inbox on the next sync). */
    @Transactional
    void forgetRejection(UUID personId, UUID rejectedId) {
        requireActFor(personId);
        jdbc.update("delete from rejected_match where id = ? and person_id = ?", rejectedId, personId);
        audit.record(AuditEntry.of("inbox.unreject", "RejectedMatch", rejectedId).withSubject(personId));
    }

    List<Map<String, Object>> rejected(UUID personId) {
        requireActFor(personId);
        return Rows.camel(jdbc.queryForList(
                "select id, maw_publication_id, doi, title_key, reason, note, created_at from rejected_match where person_id = ? order by created_at desc",
                personId));
    }

    /** Admin: undo every auto-apply of a batch — person links removed, candidates back to PENDING. */
    @Transactional
    int undoBatch(UUID batchId, String reason) {
        List<Map<String, Object>> rows = jdbc.queryForList(
                "select id, person_id, matched_publication from ingestion_candidate where batch_id = ? and status = 'AUTO_APPLIED'", batchId);
        List<UUID> people = new ArrayList<>();
        for (Map<String, Object> r : rows) {
            ingest.unlinkPerson((UUID) r.get("matched_publication"), (UUID) r.get("person_id"));
            jdbc.update("update ingestion_candidate set status = 'PENDING', decided_at = null, batch_id = null, reasons = '[\"batch_undone\"]'::jsonb where id = ?",
                    r.get("id"));
            people.add((UUID) r.get("person_id"));
        }
        audit.record(AuditEntry.of("inbox.batch_undo", "IngestionBatch", batchId)
                .withChanges(Map.of("candidates", rows.size())).withReason(reason));
        return rows.size();
    }

    private Candidate pending(UUID personId, UUID candidateId) {
        return list(personId, "PENDING").stream().filter(c -> c.id().equals(candidateId)).findFirst()
                .orElseThrow(() -> new DomainException.NotFound("IngestionCandidate", candidateId));
    }

    private void decide(UUID candidateId, String status, UUID publicationId) {
        jdbc.update("update ingestion_candidate set status = ?, matched_publication = coalesce(?, matched_publication), decided_at = ?, decided_by = ? where id = ?",
                status, publicationId, Timestamp.from(Instant.now(clock)), CurrentUser.id().orElse(null), candidateId);
    }

    private void requireActFor(UUID personId) {
        if (!peopleAuth.canActFor(personId)) {
            throw new DomainException.Forbidden("forbidden", "Not allowed to act for this person");
        }
    }
}
