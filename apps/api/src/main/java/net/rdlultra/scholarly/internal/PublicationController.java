package net.rdlultra.scholarly.internal;

import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import net.rdlultra.shared.domain.DomainException;
import net.rdlultra.shared.json.Json;
import net.rdlultra.shared.security.CurrentUser;
import net.rdlultra.shared.web.PageResponse;
import org.springframework.data.domain.PageRequest;
import org.springframework.http.HttpStatus;
import org.springframework.http.ProblemDetail;
import org.springframework.web.bind.annotation.*;
import tools.jackson.core.type.TypeReference;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * Publications of a person. The same endpoints serve the researcher (own person id) and managers
 * acting on behalf (vekâleten; authorised and audited in the service). {@code /me/…} is an alias.
 */
@RestController
class PublicationController {

    private static final TypeReference<Map<String, Object>> MAP = new TypeReference<>() {
    };

    private final PublicationService service;

    PublicationController(PublicationService service) {
        this.service = service;
    }

    record ContributorView(int position, String name, UUID personId, String orcid, String role, boolean corresponding,
                           boolean confirmed, String institutionMatch) {
    }

    record IdentifierView(String scheme, String value) {
    }

    record RelationView(UUID fromId, UUID toId, String kind) {
    }

    record PublicationView(UUID id, String publicId, long version, String recordTypeCode, int schemaVersion,
                           String publicationType, Map<String, Object> title, Integer year, String venue,
                           Map<String, Object> data, List<ContributorView> contributors,
                           List<IdentifierView> identifiers, List<RelationView> relations, String visibility,
                           String source, boolean retracted, Map<String, Object> provenance, Instant createdAt,
                           Instant updatedAt) {
    }

    record CreateRequest(@NotBlank String recordTypeCode, @NotNull Map<String, Object> data) {
    }

    record UpdateRequest(@NotNull Long version, @NotNull Map<String, Object> data) {
    }

    record ClaimRequest(int position) {
    }

    record ConfirmRequest(boolean accept) {
    }

    record VisibilityRequest(@NotNull Publication.Visibility visibility) {
    }

    record RelationRequest(@NotNull UUID toId, @NotNull PublicationRelation.Kind kind) {
    }

    // ---------------------------------------------------------------- endpoints

    @GetMapping("/api/v1/me/publications")
    PageResponse<PublicationView> mine(@RequestParam(defaultValue = "0") int page,
                                       @RequestParam(defaultValue = "50") int size) {
        return list(me(), page, size);
    }

    @GetMapping("/api/v1/people/{personId}/publications")
    PageResponse<PublicationView> list(@PathVariable UUID personId, @RequestParam(defaultValue = "0") int page,
                                       @RequestParam(defaultValue = "50") int size) {
        return PageResponse.of(service.forPerson(personId, PageRequest.of(page, Math.min(size, 200))), this::view);
    }

    @GetMapping("/api/v1/people/{personId}/publications/{id}")
    PublicationView get(@PathVariable UUID personId, @PathVariable UUID id) {
        return view(service.loadFor(personId, id)); // M1: only works the person is linked to
    }

    @PostMapping("/api/v1/people/{personId}/publications")
    @ResponseStatus(HttpStatus.CREATED)
    PublicationView create(@PathVariable UUID personId, @Valid @RequestBody CreateRequest in) {
        return view(service.create(personId, in.recordTypeCode(), in.data()));
    }

    @PutMapping("/api/v1/people/{personId}/publications/{id}")
    PublicationView update(@PathVariable UUID personId, @PathVariable UUID id, @Valid @RequestBody UpdateRequest in) {
        return view(service.update(personId, id, in.version(), in.data()));
    }

    @DeleteMapping("/api/v1/people/{personId}/publications/{id}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    void remove(@PathVariable UUID personId, @PathVariable UUID id) {
        service.removeFor(personId, id);
    }

    /**
     * H1: 200 {status: CLAIMED, matchedBy: name|orcid} when the slot matches the person, otherwise
     * 202 {status: PENDING, requestId} — a join request for the confirmed contributors.
     */
    @PostMapping("/api/v1/people/{personId}/publications/{id}/claim")
    org.springframework.http.ResponseEntity<PublicationService.ClaimOutcome> claim(@PathVariable UUID personId,
                                                                                @PathVariable UUID id,
                                                                                @RequestBody ClaimRequest in) {
        PublicationService.ClaimOutcome o = service.claim(personId, id, in.position());
        return org.springframework.http.ResponseEntity.status("PENDING".equals(o.status()) ? HttpStatus.ACCEPTED : HttpStatus.OK)
                .body(o);
    }

    /** Ask to join a work: by id (when readable) or by identifier from a duplicate_publication answer. */
    record JoinRequestInput(UUID publicationId, String scheme, String value, Integer position) {
    }

    record JoinDecision(boolean approve, Integer position) {
    }

    record JoinRequestView(UUID id, java.time.Instant createdAt, UUID publicationId, UUID personId, String personName,
                           Integer position, String status, Map<String, Object> title) {
    }

    @PostMapping("/api/v1/people/{personId}/publications/join-requests")
    @ResponseStatus(HttpStatus.ACCEPTED)
    PublicationService.ClaimOutcome requestJoin(@PathVariable UUID personId, @RequestBody JoinRequestInput in) {
        if (in.publicationId() == null && (in.scheme() == null || in.value() == null)) {
            throw new DomainException.Invalid("identifier_required", "publicationId or scheme+value");
        }
        return service.requestJoin(personId, in.scheme() == null ? null : in.scheme().strip().toLowerCase(java.util.Locale.ROOT),
                in.value(), in.publicationId(), in.position());
    }

    /** incoming = requests on the person's works awaiting a decision; outgoing = the person's own requests. */
    @GetMapping("/api/v1/people/{personId}/publications/join-requests")
    List<JoinRequestView> joinRequests(@PathVariable UUID personId, @RequestParam(defaultValue = "incoming") String direction) {
        var list = "outgoing".equals(direction) ? service.outgoingJoinRequests(personId) : service.incomingJoinRequests(personId);
        return list.stream().map(r -> {
            var p = service.load(r.recordId());
            boolean readable = "incoming".equals(direction) || service.canRead(p);
            return new JoinRequestView(r.id(), r.createdAt(), readable ? r.recordId() : null, r.personId(),
                    service.personName(r.personId()), r.position(), r.status(), readable ? Json.read(p.title, MAP) : null);
        }).toList();
    }

    @PostMapping("/api/v1/publications/join-requests/{requestId}/decision")
    void decideJoin(@PathVariable UUID requestId, @RequestBody JoinDecision in) {
        service.decideJoin(requestId, in.approve(), in.position());
    }

    @PostMapping("/api/v1/people/{personId}/publications/{id}/confirm")
    void confirm(@PathVariable UUID personId, @PathVariable UUID id, @RequestBody ConfirmRequest in) {
        service.confirm(personId, id, in.accept());
    }

    @PutMapping("/api/v1/people/{personId}/publications/{id}/visibility")
    void visibility(@PathVariable UUID personId, @PathVariable UUID id, @Valid @RequestBody VisibilityRequest in) {
        service.setVisibility(personId, id, in.visibility());
    }

    @PostMapping("/api/v1/people/{personId}/publications/{id}/relations")
    void relate(@PathVariable UUID personId, @PathVariable UUID id, @Valid @RequestBody RelationRequest in) {
        service.relate(personId, id, in.toId(), in.kind());
    }

    @ExceptionHandler(PublicationService.DuplicatePublication.class)
    ProblemDetail duplicate(PublicationService.DuplicatePublication e) {
        return duplicateProblem(e);
    }

    static ProblemDetail duplicateProblem(PublicationService.DuplicatePublication e) {
        ProblemDetail pd = ProblemDetail.forStatusAndDetail(HttpStatus.CONFLICT, e.getMessage());
        pd.setTitle("duplicate_publication");
        pd.setProperty("code", "duplicate_publication");
        // H1: ids only for works the caller may read; otherwise "ask to join" by the identifier
        pd.setProperty("existingId", e.existingId);
        pd.setProperty("existingPublicId", e.existingPublicId);
        pd.setProperty("readable", e.existingId != null);
        pd.setProperty("joinable", true);
        pd.setProperty("scheme", e.scheme);
        pd.setProperty("value", e.value);
        return pd;
    }

    // ---------------------------------------------------------------- helpers

    private static UUID me() {
        UUID personId = CurrentUser.require().personId();
        if (personId == null) {
            throw new DomainException.Invalid("no_person_profile", "The account is not linked to a person");
        }
        return personId;
    }

    private PublicationView view(Publication p) {
        return new PublicationView(p.getId(), p.publicId, p.getVersion(), p.recordTypeCode, p.schemaVersion,
                p.publicationType, Json.read(p.title, MAP), p.year == null ? null : p.year.intValue(), p.venueName,
                service.formData(p),
                service.contributorsOf(p.getId()).stream().map(c -> new ContributorView(c.position, c.name, c.personId,
                        c.orcid, c.role, c.corresponding, c.confirmed, c.institutionMatch.name())).toList(),
                service.identifiersOf(p.getId()).stream().map(i -> new IdentifierView(i.scheme, i.value)).toList(),
                service.relationsOf(p.getId()).stream().map(r -> new RelationView(r.fromId, r.toId, r.kind.name())).toList(),
                p.visibility.name(), p.source, p.retracted, Json.read(p.fieldProvenance, MAP), p.getCreatedAt(),
                p.getUpdatedAt());
    }
}
