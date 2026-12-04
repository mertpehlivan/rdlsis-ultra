package net.rdlultra.scholarly.internal;

import net.rdlultra.audit.AuditEntry;
import net.rdlultra.audit.AuditLog;
import net.rdlultra.people.PeopleAuthorization;
import net.rdlultra.people.PersonDirectory;
import net.rdlultra.records.CoreKind;
import net.rdlultra.records.ExtraDataStore;
import net.rdlultra.records.FormSchema;
import net.rdlultra.records.RecordForms;
import net.rdlultra.scholarly.ScholarlyEvents;
import net.rdlultra.shared.domain.DomainException;
import net.rdlultra.shared.json.Json;
import net.rdlultra.shared.text.Slugs;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Pageable;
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

@Service
@Transactional(readOnly = true)
class PublicationService implements ExtraDataStore {

    private static final TypeReference<LinkedHashMap<String, Object>> MAP = new TypeReference<>() {
    };

    private final org.springframework.jdbc.core.JdbcTemplate jdbc;
    private final PublicationRepository publications;
    private final PublicationIdentifierRepository identifiers;
    private final PublicationContributorRepository contributors;
    private final PublicationRelationRepository relations;
    private final RecordForms forms;
    private final PersonDirectory people;
    private final PeopleAuthorization peopleAuth;
    private final net.rdlultra.people.PeopleIntegration peopleIds;
    private final net.rdlultra.shared.records.JoinRequests joins;
    private final AuditLog audit;
    private final ApplicationEventPublisher events;
    private final Clock clock;

    PublicationService(PublicationRepository publications, PublicationIdentifierRepository identifiers,
                       PublicationContributorRepository contributors, PublicationRelationRepository relations,
                       RecordForms forms, PersonDirectory people, PeopleAuthorization peopleAuth, AuditLog audit,
                       ApplicationEventPublisher events, Clock clock, org.springframework.jdbc.core.JdbcTemplate jdbc,
                       net.rdlultra.people.PeopleIntegration peopleIds, net.rdlultra.shared.records.JoinRequests joins) {
        this.jdbc = jdbc;
        this.peopleIds = peopleIds;
        this.joins = joins;
        this.publications = publications;
        this.identifiers = identifiers;
        this.contributors = contributors;
        this.relations = relations;
        this.forms = forms;
        this.people = people;
        this.peopleAuth = peopleAuth;
        this.audit = audit;
        this.events = events;
        this.clock = clock;
    }

    /**
     * Thrown when the DOI (or another unique identifier) already belongs to a publication. H1: the existing work's
     * ids are disclosed only when the caller may read it; otherwise the client offers "ask to join" by identifier.
     */
    static class DuplicatePublication extends DomainException {
        final UUID existingId;
        final String existingPublicId;
        final String scheme;
        final String value;

        DuplicatePublication(UUID existingId, String existingPublicId, String scheme, String value) {
            super("duplicate_publication", "A publication with this identifier already exists");
            this.existingId = existingId;
            this.existingPublicId = existingPublicId;
            this.scheme = scheme;
            this.value = value;
        }
    }

    /** Outcome of a claim: linked at once (name/ORCID match) or a pending join request. */
    record ClaimOutcome(String status, UUID requestId, String matchedBy) {
    }

    // ---------------------------------------------------------------- queries

    Page<Publication> forPerson(UUID personId, Pageable pageable) {
        requireActFor(personId);
        return publications.findByPerson(personId, pageable);
    }

    Publication load(UUID id) {
        return publications.findById(id).filter(p -> !p.isDeleted())
                .orElseThrow(() -> new DomainException.NotFound("Publication", id));
    }

    String personName(UUID personId) {
        return people.find(personId).map(PersonDirectory.PersonSummary::displayName).orElse("—");
    }

    /** M1: a work is read through a person's list only when the person is linked to it. */
    Publication loadFor(UUID personId, UUID id) {
        requireActFor(personId);
        Publication p = load(id);
        if (contributors.findByPublication(id).stream().noneMatch(c -> personId.equals(c.personId))) {
            throw new DomainException.NotFound("Publication", id);
        }
        return p;
    }

    /**
     * May the current user read the work? PUBLIC and INSTITUTION works are readable by every signed-in member;
     * PRIVATE ones only by (people acting for) a linked contributor.
     */
    boolean canRead(Publication p) {
        if (p.visibility != Publication.Visibility.PRIVATE) {
            return true;
        }
        return contributors.findByPublication(p.getId()).stream()
                .anyMatch(c -> c.personId != null && peopleAuth.canActFor(c.personId));
    }

    List<PublicationContributor> contributorsOf(UUID id) {
        return contributors.findByPublication(id);
    }

    List<PublicationIdentifier> identifiersOf(UUID id) {
        return identifiers.findByPublication(id);
    }

    List<PublicationRelation> relationsOf(UUID id) {
        return relations.findInvolving(id);
    }

    /** Form-shaped data (field key → value) for editing, rebuilt from core columns + extra. */
    Map<String, Object> formData(Publication p) {
        Map<String, Object> core = coreValues(p);
        Map<String, Object> extra = Json.read(p.extra, MAP);
        Map<String, Object> out = new LinkedHashMap<>();
        forms.published(p.recordTypeCode).map(RecordForms.PublishedForm::schema).ifPresent(schema -> {
            for (FormSchema.FieldDef f : schema.fields()) {
                Object v = f.core() != null ? core.get(f.core()) : extra.get(f.key());
                if (v != null) {
                    out.put(f.key(), v);
                }
            }
        });
        return out;
    }

    // ---------------------------------------------------------------- commands

    @Transactional
    Publication create(UUID personId, String recordTypeCode, Map<String, Object> data) {
        requireActFor(personId);
        RecordForms.ValidationResult v = validated(recordTypeCode, data);
        Publication p = new Publication(recordTypeCode);
        applyScalars(p, v);
        p.extra = Json.write(v.extra());
        p.schemaVersion = v.schemaVersion();
        publications.saveAndFlush(p);
        applyRelations(p, v, personId);
        p.extra = Json.write(v.extra());
        p.schemaVersion = v.schemaVersion();
        applyRetraction(p, v);
        p.fieldProvenance = Json.write(provenance(v.core().keySet(), Map.of(), personId));
        refreshSearch(p);
        audit.record(AuditEntry.of("publication.create", "Publication", p.getId()).withSubject(personId)
                .withChanges(Map.of("type", p.publicationType, "doi", String.valueOf(v.core().get("doi")))));
        events.publishEvent(new ScholarlyEvents.PublicationChanged(p.getId()));
        return p;
    }

    @Transactional
    Publication update(UUID personId, UUID id, long version, Map<String, Object> data) {
        requireActFor(personId);
        Publication p = load(id);
        requireContributor(p, personId);
        if (p.getVersion() != version) {
            throw new DomainException.Conflict("stale_version", "The record was changed by someone else");
        }
        RecordForms.ValidationResult v = validated(p.recordTypeCode, data);
        Map<String, Object> before = coreValues(p);
        applyScalars(p, v);
        applyRelations(p, v, personId);
        p.extra = Json.write(v.extra());
        p.schemaVersion = v.schemaVersion();
        applyRetraction(p, v);
        Map<String, Object> changed = new LinkedHashMap<>();
        v.core().forEach((k, val) -> {
            if (!Objects.equals(normalizeForCompare(before.get(k)), normalizeForCompare(val))) {
                changed.put(k, List.of(String.valueOf(before.get(k)), String.valueOf(val)));
            }
        });
        Map<String, String> prov = new HashMap<>(Json.read(p.fieldProvenance, new TypeReference<HashMap<String, String>>() {
        }));
        p.fieldProvenance = Json.write(provenance(changed.keySet(), prov, personId));
        refreshSearch(p);
        audit.record(AuditEntry.of("publication.update", "Publication", id).withSubject(personId)
                .withChanges(changed).withReason(peopleAuth.isOnBehalf(personId) ? "on behalf of person" : null));
        events.publishEvent(new ScholarlyEvents.PublicationChanged(id));
        return p;
    }

    /**
     * Removes the person from the publication. If other confirmed contributors remain, only the
     * link is removed (the work stays in their CVs); otherwise the publication is soft-deleted.
     */
    @Transactional
    void removeFor(UUID personId, UUID id) {
        requireActFor(personId);
        Publication p = load(id);
        requireContributor(p, personId);
        List<PublicationContributor> list = contributors.findByPublication(id);
        boolean othersConfirmed = list.stream().anyMatch(c -> c.personId != null && !c.personId.equals(personId) && c.confirmed);
        if (othersConfirmed) {
            list.stream().filter(c -> personId.equals(c.personId)).forEach(c -> {
                c.personId = null;
                c.confirmed = false;
            });
            audit.record(AuditEntry.of("publication.unlink", "Publication", id).withSubject(personId));
            events.publishEvent(new ScholarlyEvents.PublicationChanged(id));
        } else {
            p.markDeleted(Instant.now(clock));
            identifiers.findByPublication(id).forEach(i -> i.deletedAt = Instant.now(clock));
            audit.record(AuditEntry.of("publication.delete", "Publication", id).withSubject(personId));
            events.publishEvent(new ScholarlyEvents.PublicationRemoved(id));
        }
    }

    /**
     * A co-author adds themself to an existing publication (instead of creating a duplicate). H1: no claims on
     * PRIVATE works (answered as not found); the slot is linked at once only when its name matches one of the
     * person's name variants or its ORCID is the person's ORCID — otherwise a join request goes to the confirmed
     * contributors. Every claim is audited.
     */
    @Transactional
    ClaimOutcome claim(UUID personId, UUID id, int position) {
        requireActFor(personId);
        Publication p = load(id);
        if (p.visibility == Publication.Visibility.PRIVATE) {
            throw new DomainException.NotFound("Publication", id);
        }
        List<PublicationContributor> list = contributors.findByPublication(id);
        if (list.stream().anyMatch(c -> personId.equals(c.personId))) {
            throw new DomainException.Conflict("already_contributor", "Person is already linked");
        }
        PublicationContributor target = list.stream().filter(c -> c.position == position).findFirst()
                .orElseThrow(() -> new DomainException.Invalid("invalid_position", String.valueOf(position)));
        if (target.personId != null) {
            throw new DomainException.Conflict("position_taken", "This author position is linked to another person");
        }
        String matchedBy = matchBasis(personId, target.name, target.orcid);
        if (matchedBy == null) {
            UUID request = joins.open(net.rdlultra.shared.records.JoinRequests.Kind.PUBLICATION, id, personId, position,
                    net.rdlultra.shared.security.CurrentUser.id().orElse(null));
            audit.record(AuditEntry.of("publication.claim_requested", "Publication", id).withSubject(personId)
                    .withChanges(Map.of("position", position, "request", request.toString())));
            events.publishEvent(new ScholarlyEvents.JoinRequested(request, id, personId));
            return new ClaimOutcome("PENDING", request, null);
        }
        target.personId = personId;
        target.confirmed = true;
        audit.record(AuditEntry.of("publication.claim", "Publication", p.getId()).withSubject(personId)
                .withChanges(Map.of("position", position, "matchedBy", matchedBy)));
        events.publishEvent(new ScholarlyEvents.PublicationChanged(id));
        return new ClaimOutcome("CLAIMED", null, matchedBy);
    }

    /**
     * Request to join a work known only by an identifier (after a duplicate_publication answer that did not
     * disclose the work). Always answered the same way; the contributors decide. Works of any visibility accept
     * requests — the request changes nothing until a contributor approves it.
     */
    @Transactional
    ClaimOutcome requestJoin(UUID personId, String scheme, String value, UUID publicationId, Integer position) {
        requireActFor(personId);
        UUID target = publicationId;
        if (target == null) {
            String v = "doi".equals(scheme) ? net.rdlultra.shared.text.Identifiers.normalizeDoi(value).orElse(value) : value;
            target = identifiers.find(scheme, v).map(i -> i.publicationId)
                    .orElseThrow(() -> new DomainException.NotFound("Publication", scheme + ":" + value));
        }
        Publication p = load(target);
        if (contributors.findByPublication(p.getId()).stream().anyMatch(c -> personId.equals(c.personId))) {
            throw new DomainException.Conflict("already_contributor", "Person is already linked");
        }
        UUID request = joins.open(net.rdlultra.shared.records.JoinRequests.Kind.PUBLICATION, p.getId(), personId, position,
                net.rdlultra.shared.security.CurrentUser.id().orElse(null));
        audit.record(AuditEntry.of("publication.join_requested", "Publication", p.getId()).withSubject(personId)
                .withChanges(Map.of("request", request.toString())));
        events.publishEvent(new ScholarlyEvents.JoinRequested(request, p.getId(), personId));
        return new ClaimOutcome("PENDING", request, null);
    }

    /** Pending join requests on works where the person is a confirmed contributor. */
    List<net.rdlultra.shared.records.JoinRequests.Request> incomingJoinRequests(UUID personId) {
        requireActFor(personId);
        List<UUID> mine = jdbc.queryForList("""
                select c.publication_id from publication_contributor c join publication p on p.id = c.publication_id
                where c.person_id = ? and c.confirmed and p.deleted_at is null""", UUID.class, personId);
        return joins.pendingFor(net.rdlultra.shared.records.JoinRequests.Kind.PUBLICATION, mine);
    }

    List<net.rdlultra.shared.records.JoinRequests.Request> outgoingJoinRequests(UUID personId) {
        requireActFor(personId);
        return joins.byPerson(net.rdlultra.shared.records.JoinRequests.Kind.PUBLICATION, personId);
    }

    /**
     * Approve or reject a join request: a confirmed contributor of the work (or someone acting for one), or a
     * manager acting for the requester (scoped people.manage). On approval the requester takes the requested
     * unlinked slot ({@code position} may override it) or is appended as a new author.
     */
    @Transactional
    void decideJoin(UUID requestId, boolean approve, Integer position) {
        var r = joins.find(requestId).filter(x -> x.kind() == net.rdlultra.shared.records.JoinRequests.Kind.PUBLICATION)
                .orElseThrow(() -> new DomainException.NotFound("JoinRequest", requestId));
        List<PublicationContributor> list = contributors.findByPublication(r.recordId());
        boolean contributor = list.stream().anyMatch(c -> c.personId != null && c.confirmed && !c.personId.equals(r.personId())
                && peopleAuth.canActFor(c.personId));
        boolean managerForRequester = peopleAuth.canActFor(r.personId()) && peopleAuth.isOnBehalf(r.personId());
        if (!contributor && !managerForRequester) {
            throw new DomainException.Forbidden("forbidden", "Only a confirmed contributor or a manager may decide");
        }
        UUID actor = net.rdlultra.shared.security.CurrentUser.id().orElse(null);
        if (!approve) {
            joins.decide(requestId, "REJECTED", actor);
            audit.record(AuditEntry.of("publication.join_rejected", "Publication", r.recordId()).withSubject(r.personId()));
            return;
        }
        Publication p = load(r.recordId());
        if (list.stream().anyMatch(c -> r.personId().equals(c.personId))) {
            joins.decide(requestId, "APPROVED", actor);
            return;
        }
        Integer slot = position != null ? position : r.position();
        PublicationContributor target = slot == null ? null
                : list.stream().filter(c -> c.position == slot).findFirst().orElse(null);
        if (target != null && target.personId != null) {
            throw new DomainException.Conflict("position_taken", "This author position is linked to another person");
        }
        if (target == null) {
            // Appended author: link it before saving. The id is pre-assigned, so save() merges and returns a
            // managed copy — changes made to the detached instance afterwards would be lost.
            int next = list.stream().mapToInt(c -> c.position).max().orElse(0) + 1;
            PublicationContributor appended = new PublicationContributor(p.getId(), next,
                    people.find(r.personId()).map(PersonDirectory.PersonSummary::displayName).orElse("—"));
            appended.personId = r.personId();
            appended.confirmed = true;
            target = contributors.save(appended);
        } else {
            target.personId = r.personId();
            target.confirmed = true;
        }
        joins.decide(requestId, "APPROVED", actor);
        audit.record(AuditEntry.of("publication.join_approved", "Publication", p.getId()).withSubject(r.personId())
                .withChanges(Map.of("position", target.position, "request", requestId.toString())));
        events.publishEvent(new ScholarlyEvents.PublicationChanged(p.getId()));
    }

    /** "orcid" / "name" when the slot belongs to the person, null otherwise. */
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

    /** A proposed co-author (linked by someone else) confirms or declines the link. */
    @Transactional
    void confirm(UUID personId, UUID id, boolean accept) {
        requireActFor(personId);
        PublicationContributor c = contributors.findByPublication(id).stream()
                .filter(x -> personId.equals(x.personId)).findFirst()
                .orElseThrow(() -> new DomainException.NotFound("PublicationContributor", id));
        if (accept) {
            c.confirmed = true;
        } else {
            c.personId = null;
            c.confirmed = false;
        }
        audit.record(AuditEntry.of(accept ? "publication.coauthor_confirm" : "publication.coauthor_decline",
                "Publication", id).withSubject(personId));
        events.publishEvent(new ScholarlyEvents.PublicationChanged(id));
    }

    @Transactional
    void setVisibility(UUID personId, UUID id, Publication.Visibility visibility) {
        requireActFor(personId);
        Publication p = load(id);
        requireContributor(p, personId);
        p.visibility = visibility;
        audit.record(AuditEntry.of("publication.visibility", "Publication", id).withSubject(personId)
                .withChanges(Map.of("visibility", visibility.name())));
        events.publishEvent(new ScholarlyEvents.PublicationChanged(id));
    }

    @Transactional
    void relate(UUID personId, UUID fromId, UUID toId, PublicationRelation.Kind kind) {
        requireActFor(personId);
        requireContributor(load(fromId), personId);
        load(toId);
        relations.save(new PublicationRelation(fromId, toId, kind, net.rdlultra.shared.security.CurrentUser.id().orElse(null)));
        audit.record(AuditEntry.of("publication.relate", "Publication", fromId).withSubject(personId)
                .withChanges(Map.of("to", toId.toString(), "kind", kind.name())));
        events.publishEvent(new ScholarlyEvents.PublicationChanged(fromId));
    }

    // ---------------------------------------------------------------- ExtraDataStore (form migrations)

    @Override
    public boolean handles(String recordTypeCode) {
        return forms.type(recordTypeCode).map(t -> t.coreKind() == CoreKind.PUBLICATION).orElse(false);
    }

    @Override
    public long countBelow(String recordTypeCode, int toVersion) {
        return publications.countBelow(recordTypeCode, toVersion);
    }

    @Override
    @Transactional
    public long migrate(String recordTypeCode, int toVersion, UnaryOperator<Map<String, Object>> transform) {
        long n = 0;
        List<Publication> batch;
        while (!(batch = publications.findBelow(recordTypeCode, toVersion, PageRequest.of(0, 500))).isEmpty()) {
            for (Publication p : batch) {
                p.extra = Json.write(transform.apply(Json.read(p.extra, MAP)));
                p.schemaVersion = toVersion;
                n++;
            }
            publications.flush();
        }
        return n;
    }

    // ---------------------------------------------------------------- mapping

    private RecordForms.ValidationResult validated(String recordTypeCode, Map<String, Object> data) {
        var type = forms.type(recordTypeCode).orElseThrow(() -> new DomainException.NotFound("RecordType", recordTypeCode));
        if (type.coreKind() != CoreKind.PUBLICATION) {
            throw new DomainException.Invalid("wrong_record_kind", recordTypeCode);
        }
        RecordForms.ValidationResult v = forms.validate(recordTypeCode, data);
        List<Map<String, String>> errors = new ArrayList<>(v.errors().stream()
                .map(e -> Map.of("path", e.path(), "code", e.code())).toList());
        if (v.core().get("year") instanceof Integer y && v.core().get("publication_date") instanceof String d
                && !d.startsWith(String.valueOf(y))) {
            errors.add(Map.of("path", "year", "code", "year_date_mismatch"));
        }
        if (!errors.isEmpty()) {
            throw new DomainException.ValidationFailed(errors);
        }
        return v;
    }

    /**
     * Catalogue follow-up 2: the form field {@code retracted} (extra) drives {@code publication.is_retracted}, so
     * analytics excludes manually retracted works. A retraction reported by MAW is kept until MAW withdraws it.
     */
    private void applyRetraction(Publication p, RecordForms.ValidationResult v) {
        boolean manual = Boolean.TRUE.equals(v.extra().get("retracted"));
        p.retracted = manual || (p.mawPublicationId != null && p.retracted);
    }

    @SuppressWarnings("unchecked")
    private void applyScalars(Publication p, RecordForms.ValidationResult v) {
        Map<String, Object> c = v.core();
        p.title = Json.write(c.get("title"));
        p.abstractText = c.get("abstract") == null ? null : Json.write(c.get("abstract"));
        p.publicationType = (String) c.getOrDefault("publication_type", "core:other");
        p.publicationDate = (String) c.get("publication_date");
        Object year = c.get("year");
        p.year = year != null ? ((Integer) year).shortValue()
                : p.publicationDate != null ? Short.valueOf(p.publicationDate.substring(0, 4)) : null;
        p.venueName = (String) c.get("venue");
        p.volume = (String) c.get("volume");
        p.issue = (String) c.get("issue");
        p.pages = (String) c.get("pages");
        p.language = (String) c.get("language");
        p.scope = (String) c.get("scope");
        p.peerReviewed = (Boolean) c.get("peer_reviewed");
        p.openAccess = (String) c.get("open_access");
        p.url = (String) c.get("url");
        p.keywords = c.get("keywords") == null ? new String[0] : ((List<String>) c.get("keywords")).toArray(String[]::new);
        p.sdgs = c.get("sdgs") == null ? new Short[0]
                : ((List<Integer>) c.get("sdgs")).stream().map(Integer::shortValue).toArray(Short[]::new);
    }

    @SuppressWarnings("unchecked")
    private void applyRelations(Publication p, RecordForms.ValidationResult v, UUID actorPerson) {
        Map<String, Object> c = v.core();
        setIdentifier(p, "doi", (String) c.get("doi"));
        setIdentifier(p, "isbn", (String) c.get("isbn"));
        setIdentifier(p, "issn", (String) c.get("issn"));
        replaceContributors(p, (List<Map<String, Object>>) c.get("contributors"), actorPerson);
        syncManualIndexes(p, v);
    }

    /**
     * Manual index claims: every non-core REF field of the form bound to the {@code index} list (catalogue key
     * "indexes") is mirrored into publication_index with source MANUAL. MAW rows are never touched here, and a
     * MAW re-sync never removes MANUAL rows (statistics count a work once per index, whatever the source).
     */
    private void syncManualIndexes(Publication p, RecordForms.ValidationResult v) {
        java.util.Set<String> codes = new java.util.LinkedHashSet<>();
        forms.published(p.recordTypeCode).map(RecordForms.PublishedForm::schema).ifPresent(schema -> {
            for (FormSchema.FieldDef f : schema.fields()) {
                if (f.core() == null && f.type() == net.rdlultra.records.FieldType.REF && "index".equals(f.list())) {
                    Object val = v.extra().get(f.key());
                    if (val instanceof java.util.Collection<?> col) {
                        col.forEach(x -> codes.add(String.valueOf(x)));
                    } else if (val instanceof String str && !str.isBlank()) {
                        codes.add(str);
                    }
                }
            }
        });
        jdbc.update("delete from publication_index where publication_id = ? and source = 'MANUAL'", p.getId());
        for (String code : codes) {
            jdbc.update("insert into publication_index (publication_id, index_code, source) values (?, ?, 'MANUAL') on conflict do nothing",
                    p.getId(), code);
        }
    }

    private void setIdentifier(Publication p, String scheme, String value) {
        Optional<PublicationIdentifier> current = identifiers.findByPublication(p.getId()).stream()
                .filter(i -> i.scheme.equals(scheme)).findFirst();
        if (Objects.equals(current.map(i -> i.value).orElse(null), value)) {
            return;
        }
        if (value != null && !"isbn".equals(scheme) && !"issn".equals(scheme)) {
            identifiers.find(scheme, value).filter(i -> !i.publicationId.equals(p.getId())).ifPresent(i -> {
                Publication existing = publications.findById(i.publicationId).orElse(null);
                boolean readable = existing != null && canRead(existing);
                throw new DuplicatePublication(readable ? i.publicationId : null,
                        readable ? existing.publicId : null, scheme, value);
            });
        }
        identifiers.retire(p.getId(), scheme);
        identifiers.flush();
        if (value != null) {
            identifiers.save(new PublicationIdentifier(p.getId(), scheme, value));
        }
    }

    private void replaceContributors(Publication p, List<Map<String, Object>> list, UUID actorPerson) {
        if (list == null || list.isEmpty()) {
            throw new DomainException.ValidationFailed(List.of(Map.of("path", "contributors", "code", "required")));
        }
        Map<UUID, Boolean> previouslyConfirmed = new HashMap<>();
        contributors.findByPublication(p.getId()).forEach(c -> {
            if (c.personId != null) {
                previouslyConfirmed.put(c.personId, c.confirmed);
            }
        });
        boolean actorPresent = false;
        List<PublicationContributor> rows = new ArrayList<>();
        for (Map<String, Object> m : list) {
            PublicationContributor c = new PublicationContributor(p.getId(), (Integer) m.get("order"), (String) m.get("name"));
            c.orcid = (String) m.get("orcid");
            c.role = (String) m.get("role");
            c.corresponding = Boolean.TRUE.equals(m.get("corresponding"));
            if (m.get("personId") != null) {
                UUID pid = UUID.fromString((String) m.get("personId"));
                people.find(pid).orElseThrow(() -> new DomainException.Invalid("unknown_person", pid.toString()));
                c.personId = pid;
                c.confirmed = pid.equals(actorPerson) || previouslyConfirmed.getOrDefault(pid, false);
                actorPresent |= pid.equals(actorPerson);
            }
            rows.add(c);
        }
        if (!actorPresent) {
            throw new DomainException.ValidationFailed(List.of(Map.of("path", "contributors", "code", "owner_not_in_contributors")));
        }
        contributors.deleteByPublication(p.getId());
        contributors.flush();
        contributors.saveAll(rows);
    }

    Map<String, Object> coreValues(Publication p) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("title", Json.read(p.title, MAP));
        if (p.abstractText != null) {
            m.put("abstract", Json.read(p.abstractText, MAP));
        }
        m.put("publication_type", p.publicationType);
        m.put("year", p.year == null ? null : p.year.intValue());
        m.put("publication_date", p.publicationDate);
        m.put("venue", p.venueName);
        m.put("volume", p.volume);
        m.put("issue", p.issue);
        m.put("pages", p.pages);
        m.put("language", p.language);
        m.put("scope", p.scope);
        m.put("peer_reviewed", p.peerReviewed);
        m.put("open_access", p.openAccess);
        m.put("url", p.url);
        m.put("keywords", List.of(p.keywords));
        m.put("sdgs", java.util.Arrays.stream(p.sdgs).map(Short::intValue).toList());
        identifiers.findByPublication(p.getId()).forEach(i -> m.put(i.scheme, i.value));
        List<Map<String, Object>> cs = new ArrayList<>();
        for (PublicationContributor c : contributors.findByPublication(p.getId())) {
            Map<String, Object> cm = new LinkedHashMap<>();
            cm.put("name", c.name);
            if (c.personId != null) {
                cm.put("personId", c.personId.toString());
            }
            if (c.orcid != null) {
                cm.put("orcid", c.orcid);
            }
            if (c.role != null) {
                cm.put("role", c.role);
            }
            if (c.corresponding) {
                cm.put("corresponding", true);
            }
            cm.put("order", c.position);
            cs.add(cm);
        }
        m.put("contributors", cs);
        return m;
    }

    private Map<String, String> provenance(java.util.Set<String> fields, Map<String, String> current, UUID personId) {
        Map<String, String> out = new HashMap<>(current);
        String origin = peopleAuth.isOnBehalf(personId) ? "ADMIN" : "MANUAL";
        fields.forEach(f -> out.put(f, origin));
        return out;
    }

    private void refreshSearch(Publication p) {
        StringBuilder b = new StringBuilder();
        Json.read(p.title, MAP).forEach((k, v) -> {
            if (!"lang".equals(k) && !"translationSource".equals(k)) {
                b.append(v).append(' ');
            }
        });
        contributors.findByPublication(p.getId()).forEach(c -> b.append(c.name).append(' '));
        if (p.venueName != null) {
            b.append(p.venueName);
        }
        p.searchText = Slugs.fold(b.toString());
    }

    private void requireActFor(UUID personId) {
        if (!peopleAuth.canActFor(personId)) {
            throw new DomainException.Forbidden("forbidden", "Not allowed to act for this person");
        }
    }

    private void requireContributor(Publication p, UUID personId) {
        boolean linked = contributors.findByPublication(p.getId()).stream().anyMatch(c -> personId.equals(c.personId));
        if (!linked) {
            throw new DomainException.Forbidden("not_a_contributor", "The person is not a contributor of this work");
        }
    }

    private static Object normalizeForCompare(Object o) {
        return o == null ? null : Json.write(o);
    }
}
