package net.rdlultra.activities.internal;

import net.rdlultra.activities.ActivityEvents;
import net.rdlultra.audit.AuditEntry;
import net.rdlultra.audit.AuditLog;
import net.rdlultra.people.PeopleAuthorization;
import net.rdlultra.people.PersonDirectory;
import net.rdlultra.records.CoreKind;
import net.rdlultra.records.ExtraDataStore;
import net.rdlultra.records.FormSchema;
import net.rdlultra.records.RecordForms;
import net.rdlultra.shared.domain.DomainException;
import net.rdlultra.shared.json.Json;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.core.type.TypeReference;

import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import java.util.function.UnaryOperator;

interface CvRecordRepository extends JpaRepository<CvRecord, UUID> {

    @Query(value = """
            select r.* from cv_record r
            where r.deleted_at is null and (:type is null or r.record_type_code = :type)
              and exists (select 1 from record_participant p where p.record_id = r.id and p.person_id = :person)
            order by coalesce(r.period_start, r.event_date, r.application_date, r.academic_year) desc nulls last, r.created_at desc
            """, countQuery = """
            select count(*) from cv_record r
            where r.deleted_at is null and (:type is null or r.record_type_code = :type)
              and exists (select 1 from record_participant p where p.record_id = r.id and p.person_id = :person)
            """, nativeQuery = true)
    Page<CvRecord> findByPerson(@Param("person") UUID personId, @Param("type") String type, Pageable pageable);

    @Query("select r from CvRecord r where lower(r.grantNumber) = lower(:n) and r.coreKind = :k and r.deletedAt is null")
    List<CvRecord> findByGrantNumber(@Param("n") String grantNumber, @Param("k") CoreKind kind);

    @Query("select r from CvRecord r where lower(r.registrationNumber) = lower(:n) and r.deletedAt is null")
    List<CvRecord> findByRegistrationNumber(@Param("n") String number);

    @Query("select count(r) from CvRecord r where r.recordTypeCode = :t and r.schemaVersion < :v and r.deletedAt is null")
    long countBelow(@Param("t") String type, @Param("v") int version);

    @Query("select r from CvRecord r where r.recordTypeCode = :t and r.schemaVersion < :v and r.deletedAt is null")
    List<CvRecord> findBelow(@Param("t") String type, @Param("v") int version, Pageable pageable);
}

interface RecordParticipantRepository extends JpaRepository<RecordParticipant, UUID> {

    @Query("select p from RecordParticipant p where p.recordId = :r order by p.position")
    List<RecordParticipant> findByRecord(@Param("r") UUID recordId);

    @Modifying
    @Query("delete from RecordParticipant p where p.recordId = :r")
    void deleteByRecord(@Param("r") UUID recordId);

    @Query("select distinct p.recordId from RecordParticipant p where p.personId = :person and p.confirmed = true")
    List<UUID> confirmedRecordIds(@Param("person") UUID personId);
}

@Service
@Transactional(readOnly = true)
class CvRecordService implements ExtraDataStore {

    private static final TypeReference<LinkedHashMap<String, Object>> MAP = new TypeReference<>() {
    };

    private final CvRecordRepository records;
    private final RecordParticipantRepository participants;
    private final RecordForms forms;
    private final PersonDirectory people;
    private final PeopleAuthorization peopleAuth;
    private final net.rdlultra.people.PeopleIntegration peopleIds;
    private final net.rdlultra.shared.records.JoinRequests joins;
    private final AuditLog audit;
    private final ApplicationEventPublisher events;
    private final Clock clock;

    CvRecordService(CvRecordRepository records, RecordParticipantRepository participants, RecordForms forms,
                    PersonDirectory people, PeopleAuthorization peopleAuth, AuditLog audit,
                    ApplicationEventPublisher events, Clock clock, net.rdlultra.people.PeopleIntegration peopleIds,
                    net.rdlultra.shared.records.JoinRequests joins) {
        this.peopleIds = peopleIds;
        this.joins = joins;
        this.records = records;
        this.participants = participants;
        this.forms = forms;
        this.people = people;
        this.peopleAuth = peopleAuth;
        this.audit = audit;
        this.events = events;
        this.clock = clock;
    }

    /** Same grant/registration number already recorded: join it instead of duplicating (shared-record model). */
    static class DuplicateRecord extends DomainException {
        final UUID existingId;
        final String existingPublicId;
        /** {@code grant_number} or {@code registration_number}: lets the client "ask to join" by the number. */
        final String scheme;
        final String value;

        DuplicateRecord(UUID existingId, String existingPublicId, String scheme, String value) {
            super("duplicate_record", "A shared record with this number already exists");
            this.existingId = existingId;
            this.existingPublicId = existingPublicId;
            this.scheme = scheme;
            this.value = value;
        }
    }

    /** Outcome of a claim: linked at once (name/ORCID match) or a pending join request (H1). */
    record ClaimOutcome(String status, UUID requestId, String matchedBy) {
    }

    /** PUBLIC / INSTITUTION records are readable by members; PRIVATE ones only by (people acting for) participants. */
    boolean canRead(CvRecord r) {
        return r.visibility != CvRecord.Visibility.PRIVATE || participants.findByRecord(r.getId()).stream()
                .anyMatch(p -> p.personId != null && peopleAuth.canActFor(p.personId));
    }

    Page<CvRecord> forPerson(UUID personId, String type, Pageable pageable) {
        requireActFor(personId);
        return records.findByPerson(personId, type, pageable);
    }

    CvRecord load(UUID id) {
        return records.findById(id).filter(r -> !r.isDeleted())
                .orElseThrow(() -> new DomainException.NotFound("CvRecord", id));
    }

    List<RecordParticipant> participantsOf(UUID id) {
        return participants.findByRecord(id);
    }

    Map<String, Object> formData(CvRecord r) {
        Map<String, Object> core = CoreMapping.read(r);
        String pf = CoreMapping.participantsField(r.coreKind);
        if (pf != null) {
            core.put(pf, participantsOut(r.getId()));
        }
        Map<String, Object> extra = Json.read(r.extra, MAP);
        Map<String, Object> out = new LinkedHashMap<>();
        forms.published(r.recordTypeCode).map(RecordForms.PublishedForm::schema).ifPresent(schema -> {
            for (FormSchema.FieldDef f : schema.fields()) {
                Object v = f.core() != null ? core.get(f.core()) : extra.get(f.key());
                if (v != null) {
                    out.put(f.key(), v);
                }
            }
        });
        return out;
    }

    @Transactional
    CvRecord create(UUID personId, String typeCode, Map<String, Object> data) {
        requireActFor(personId);
        var type = typeOf(typeCode);
        RecordForms.ValidationResult v = validated(typeCode, data);
        rejectDuplicate(type.coreKind(), v.core(), null);
        CvRecord r = new CvRecord(typeCode, type.coreKind());
        CoreMapping.apply(r, v.core());
        r.extra = Json.write(v.extra());
        r.schemaVersion = v.schemaVersion();
        records.save(r);
        writeParticipants(r, v.core(), personId);
        audit.record(AuditEntry.of("record.create", "CvRecord", r.getId()).withSubject(personId)
                .withChanges(Map.of("type", typeCode)));
        events.publishEvent(new ActivityEvents.RecordChanged(r.getId()));
        return r;
    }

    @Transactional
    CvRecord update(UUID personId, UUID id, long version, Map<String, Object> data) {
        requireActFor(personId);
        CvRecord r = load(id);
        requireParticipant(r, personId);
        if (r.getVersion() != version) {
            throw new DomainException.Conflict("stale_version", "The record was changed by someone else");
        }
        RecordForms.ValidationResult v = validated(r.recordTypeCode, data);
        rejectDuplicate(r.coreKind, v.core(), id);
        Map<String, Object> before = CoreMapping.read(r);
        CoreMapping.apply(r, v.core());
        r.extra = Json.write(v.extra());
        r.schemaVersion = v.schemaVersion();
        writeParticipants(r, v.core(), personId);
        Map<String, Object> after = CoreMapping.read(r);
        Map<String, Object> changed = new LinkedHashMap<>();
        after.forEach((k, val) -> {
            if (!Objects.equals(Json.write(String.valueOf(before.get(k))), Json.write(String.valueOf(val)))) {
                changed.put(k, List.of(String.valueOf(before.get(k)), String.valueOf(val)));
            }
        });
        audit.record(AuditEntry.of("record.update", "CvRecord", id).withSubject(personId).withChanges(changed)
                .withReason(peopleAuth.isOnBehalf(personId) ? "on behalf of person" : null));
        events.publishEvent(new ActivityEvents.RecordChanged(id));
        return r;
    }

    @Transactional
    void removeFor(UUID personId, UUID id) {
        requireActFor(personId);
        CvRecord r = load(id);
        requireParticipant(r, personId);
        List<RecordParticipant> list = participants.findByRecord(id);
        boolean others = list.stream().anyMatch(p -> p.personId != null && !p.personId.equals(personId) && p.confirmed);
        if (others) {
            list.stream().filter(p -> personId.equals(p.personId)).forEach(p -> {
                p.personId = null;
                p.confirmed = false;
            });
            audit.record(AuditEntry.of("record.unlink", "CvRecord", id).withSubject(personId));
        } else {
            r.markDeleted(Instant.now(clock));
            audit.record(AuditEntry.of("record.delete", "CvRecord", id).withSubject(personId));
        }
        events.publishEvent(new ActivityEvents.RecordChanged(id));
    }

    /** H1: see {@code PublicationService.claim} — same rules for shared records (projects, IP, …). */
    @Transactional
    ClaimOutcome claim(UUID personId, UUID id, int position) {
        requireActFor(personId);
        CvRecord r = load(id);
        if (r.visibility == CvRecord.Visibility.PRIVATE) {
            throw new DomainException.NotFound("CvRecord", id);
        }
        List<RecordParticipant> list = participants.findByRecord(id);
        if (list.stream().anyMatch(p -> personId.equals(p.personId))) {
            throw new DomainException.Conflict("already_participant", "Person is already linked");
        }
        RecordParticipant target = list.stream().filter(p -> p.position == position).findFirst()
                .orElseThrow(() -> new DomainException.Invalid("invalid_position", String.valueOf(position)));
        if (target.personId != null) {
            throw new DomainException.Conflict("position_taken", "This position is linked to another person");
        }
        String matchedBy = matchBasis(personId, target.name, target.orcid);
        if (matchedBy == null) {
            UUID request = joins.open(net.rdlultra.shared.records.JoinRequests.Kind.CV_RECORD, id, personId, position,
                    net.rdlultra.shared.security.CurrentUser.id().orElse(null));
            audit.record(AuditEntry.of("record.claim_requested", "CvRecord", id).withSubject(personId)
                    .withChanges(Map.of("position", position, "request", request.toString())));
            events.publishEvent(new ActivityEvents.JoinRequested(request, id, personId));
            return new ClaimOutcome("PENDING", request, null);
        }
        target.personId = personId;
        target.confirmed = true;
        audit.record(AuditEntry.of("record.claim", "CvRecord", id).withSubject(personId)
                .withChanges(Map.of("position", position, "matchedBy", matchedBy)));
        events.publishEvent(new ActivityEvents.RecordChanged(id));
        return new ClaimOutcome("CLAIMED", null, matchedBy);
    }

    /** Ask to join a record known by id or by its grant / registration number. */
    @Transactional
    ClaimOutcome requestJoin(UUID personId, UUID recordId, String number, Integer position) {
        requireActFor(personId);
        CvRecord r;
        if (recordId != null) {
            r = load(recordId);
        } else {
            List<CvRecord> found = new ArrayList<>(records.findByGrantNumber(number, CoreKind.PROJECT));
            found.addAll(records.findByRegistrationNumber(number));
            r = found.stream().findFirst().orElseThrow(() -> new DomainException.NotFound("CvRecord", number));
        }
        if (participants.findByRecord(r.getId()).stream().anyMatch(p -> personId.equals(p.personId))) {
            throw new DomainException.Conflict("already_participant", "Person is already linked");
        }
        UUID request = joins.open(net.rdlultra.shared.records.JoinRequests.Kind.CV_RECORD, r.getId(), personId, position,
                net.rdlultra.shared.security.CurrentUser.id().orElse(null));
        audit.record(AuditEntry.of("record.join_requested", "CvRecord", r.getId()).withSubject(personId)
                .withChanges(Map.of("request", request.toString())));
        events.publishEvent(new ActivityEvents.JoinRequested(request, r.getId(), personId));
        return new ClaimOutcome("PENDING", request, null);
    }

    List<net.rdlultra.shared.records.JoinRequests.Request> incomingJoinRequests(UUID personId) {
        requireActFor(personId);
        List<UUID> mine = participants.confirmedRecordIds(personId);
        return joins.pendingFor(net.rdlultra.shared.records.JoinRequests.Kind.CV_RECORD, mine);
    }

    List<net.rdlultra.shared.records.JoinRequests.Request> outgoingJoinRequests(UUID personId) {
        requireActFor(personId);
        return joins.byPerson(net.rdlultra.shared.records.JoinRequests.Kind.CV_RECORD, personId);
    }

    /** Approve / reject: a confirmed participant (or someone acting for one), or a manager acting for the requester. */
    @Transactional
    void decideJoin(UUID requestId, boolean approve, Integer position) {
        var req = joins.find(requestId).filter(x -> x.kind() == net.rdlultra.shared.records.JoinRequests.Kind.CV_RECORD)
                .orElseThrow(() -> new DomainException.NotFound("JoinRequest", requestId));
        List<RecordParticipant> list = participants.findByRecord(req.recordId());
        boolean participant = list.stream().anyMatch(p -> p.personId != null && p.confirmed
                && !p.personId.equals(req.personId()) && peopleAuth.canActFor(p.personId));
        boolean managerForRequester = peopleAuth.canActFor(req.personId()) && peopleAuth.isOnBehalf(req.personId());
        if (!participant && !managerForRequester) {
            throw new DomainException.Forbidden("forbidden", "Only a confirmed participant or a manager may decide");
        }
        UUID actor = net.rdlultra.shared.security.CurrentUser.id().orElse(null);
        if (!approve) {
            joins.decide(requestId, "REJECTED", actor);
            audit.record(AuditEntry.of("record.join_rejected", "CvRecord", req.recordId()).withSubject(req.personId()));
            return;
        }
        CvRecord r = load(req.recordId());
        if (list.stream().anyMatch(p -> req.personId().equals(p.personId))) {
            joins.decide(requestId, "APPROVED", actor);
            return;
        }
        Integer slot = position != null ? position : req.position();
        RecordParticipant target = slot == null ? null : list.stream().filter(p -> p.position == slot).findFirst().orElse(null);
        if (target != null && target.personId != null) {
            throw new DomainException.Conflict("position_taken", "This position is linked to another person");
        }
        if (target == null) {
            // Appended participant: link it before saving (save() merges a pre-assigned-id entity and returns a
            // managed copy; later changes to the detached instance would be lost).
            int next = list.stream().mapToInt(p -> p.position).max().orElse(0) + 1;
            RecordParticipant appended = new RecordParticipant(r.getId(), next,
                    people.find(req.personId()).map(PersonDirectory.PersonSummary::displayName).orElse("—"));
            appended.personId = req.personId();
            appended.confirmed = true;
            target = participants.save(appended);
        } else {
            target.personId = req.personId();
            target.confirmed = true;
        }
        joins.decide(requestId, "APPROVED", actor);
        audit.record(AuditEntry.of("record.join_approved", "CvRecord", r.getId()).withSubject(req.personId())
                .withChanges(Map.of("position", target.position, "request", requestId.toString())));
        events.publishEvent(new ActivityEvents.RecordChanged(r.getId()));
    }

    String personName(UUID personId) {
        return people.find(personId).map(PersonDirectory.PersonSummary::displayName).orElse("—");
    }

    private String matchBasis(UUID personId, String slotName, String slotOrcid) {
        var person = people.find(personId).orElseThrow(() -> new DomainException.NotFound("Person", personId));
        String orcid = peopleIds.identifiers(personId).get("orcid");
        if (slotOrcid != null && orcid != null && net.rdlultra.shared.records.JoinRequests.matches(null, slotOrcid, List.of(), orcid)) {
            return "orcid";
        }
        List<String> names = new ArrayList<>(person.nameVariants());
        names.add(person.displayName());
        names.add(person.familyName() + ", " + person.givenName());
        return net.rdlultra.shared.records.JoinRequests.matches(slotName, null, names, null) ? "name" : null;
    }

    @Transactional
    void setVisibility(UUID personId, UUID id, CvRecord.Visibility visibility) {
        requireActFor(personId);
        CvRecord r = load(id);
        requireParticipant(r, personId);
        r.visibility = visibility;
        audit.record(AuditEntry.of("record.visibility", "CvRecord", id).withSubject(personId)
                .withChanges(Map.of("visibility", visibility.name())));
        events.publishEvent(new ActivityEvents.RecordChanged(id));
    }

    // ---------------------------------------------------------------- ExtraDataStore

    @Override
    public boolean handles(String recordTypeCode) {
        return forms.type(recordTypeCode).map(t -> t.coreKind() != CoreKind.PUBLICATION).orElse(false);
    }

    @Override
    public long countBelow(String recordTypeCode, int toVersion) {
        return records.countBelow(recordTypeCode, toVersion);
    }

    @Override
    @Transactional
    public long migrate(String recordTypeCode, int toVersion, UnaryOperator<Map<String, Object>> transform) {
        long n = 0;
        List<CvRecord> batch;
        while (!(batch = records.findBelow(recordTypeCode, toVersion, PageRequest.of(0, 500))).isEmpty()) {
            for (CvRecord r : batch) {
                r.extra = Json.write(transform.apply(Json.read(r.extra, MAP)));
                r.schemaVersion = toVersion;
                n++;
            }
            records.flush();
        }
        return n;
    }

    // ---------------------------------------------------------------- helpers

    private RecordForms.RecordTypeInfo typeOf(String code) {
        var t = forms.type(code).orElseThrow(() -> new DomainException.NotFound("RecordType", code));
        if (t.coreKind() == CoreKind.PUBLICATION) {
            throw new DomainException.Invalid("wrong_record_kind", code);
        }
        return t;
    }

    private RecordForms.ValidationResult validated(String typeCode, Map<String, Object> data) {
        RecordForms.ValidationResult v = forms.validate(typeCode, data);
        if (!v.valid()) {
            throw new DomainException.ValidationFailed(v.errors().stream()
                    .map(e -> Map.of("path", e.path(), "code", e.code())).toList());
        }
        return v;
    }

    private void rejectDuplicate(CoreKind kind, Map<String, Object> core, UUID self) {
        Optional<CvRecord> dup = Optional.empty();
        String scheme = null;
        String value = null;
        if (kind == CoreKind.PROJECT && core.get("grant_number") instanceof String g && !g.isBlank()) {
            dup = records.findByGrantNumber(g, kind).stream().filter(r -> !r.getId().equals(self)).findFirst();
            scheme = "grant_number";
            value = g;
        } else if (kind == CoreKind.INTELLECTUAL_PROPERTY && core.get("registration_number") instanceof String n
                && !n.isBlank()) {
            dup = records.findByRegistrationNumber(n).stream().filter(r -> !r.getId().equals(self)).findFirst();
            scheme = "registration_number";
            value = n;
        }
        if (dup.isPresent()) {
            CvRecord d = dup.get();
            boolean readable = canRead(d); // H1: no ids for records the caller cannot read; the number is the caller's own
            throw new DuplicateRecord(readable ? d.getId() : null, readable ? d.publicId : null, scheme, value);
        }
    }

    @SuppressWarnings("unchecked")
    private void writeParticipants(CvRecord r, Map<String, Object> core, UUID actorPerson) {
        String field = CoreMapping.participantsField(r.coreKind);
        Map<UUID, Boolean> confirmedBefore = new HashMap<>();
        participants.findByRecord(r.getId()).forEach(p -> {
            if (p.personId != null) {
                confirmedBefore.put(p.personId, p.confirmed);
            }
        });
        List<RecordParticipant> rows = new ArrayList<>();
        if (field == null) {
            // single-owner kinds (teaching, supervision, activity): the owner is the only participant
            String name = people.find(actorPerson).map(PersonDirectory.PersonSummary::displayName).orElse("—");
            RecordParticipant p = new RecordParticipant(r.getId(), 1, name);
            p.personId = actorPerson;
            p.confirmed = true;
            rows.add(p);
        } else {
            List<Map<String, Object>> list = (List<Map<String, Object>>) core.get(field);
            boolean actorPresent = false;
            if (list != null) {
                for (Map<String, Object> m : list) {
                    RecordParticipant p = new RecordParticipant(r.getId(), (Integer) m.get("order"), (String) m.get("name"));
                    p.orcid = (String) m.get("orcid");
                    p.role = (String) m.get("role");
                    if (m.get("personId") != null) {
                        UUID pid = UUID.fromString((String) m.get("personId"));
                        people.find(pid).orElseThrow(() -> new DomainException.Invalid("unknown_person", pid.toString()));
                        p.personId = pid;
                        p.confirmed = pid.equals(actorPerson) || confirmedBefore.getOrDefault(pid, false);
                        actorPresent |= pid.equals(actorPerson);
                    }
                    rows.add(p);
                }
            }
            if (!actorPresent) {
                throw new DomainException.ValidationFailed(List.of(Map.of("path", field, "code", "owner_not_in_contributors")));
            }
        }
        participants.deleteByRecord(r.getId());
        participants.flush();
        participants.saveAll(rows);
    }

    private List<Map<String, Object>> participantsOut(UUID recordId) {
        List<Map<String, Object>> out = new ArrayList<>();
        for (RecordParticipant p : participants.findByRecord(recordId)) {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("name", p.name);
            if (p.personId != null) {
                m.put("personId", p.personId.toString());
            }
            if (p.orcid != null) {
                m.put("orcid", p.orcid);
            }
            if (p.role != null) {
                m.put("role", p.role);
            }
            m.put("order", p.position);
            out.add(m);
        }
        return out;
    }

    private void requireActFor(UUID personId) {
        if (!peopleAuth.canActFor(personId)) {
            throw new DomainException.Forbidden("forbidden", "Not allowed to act for this person");
        }
    }

    private void requireParticipant(CvRecord r, UUID personId) {
        if (participants.findByRecord(r.getId()).stream().noneMatch(p -> personId.equals(p.personId))) {
            throw new DomainException.Forbidden("not_a_participant", "The person is not linked to this record");
        }
    }
}
