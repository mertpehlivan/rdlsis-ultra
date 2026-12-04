package net.rdlultra.activities.internal;

import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import net.rdlultra.shared.domain.DomainException;
import net.rdlultra.shared.security.CurrentUser;
import net.rdlultra.shared.web.PageResponse;
import org.springframework.data.domain.PageRequest;
import org.springframework.http.HttpStatus;
import org.springframework.http.ProblemDetail;
import org.springframework.web.bind.annotation.*;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/** CV records other than publications; same person-scoped pattern as publications. */
@RestController
class CvRecordController {

    private final CvRecordService service;

    CvRecordController(CvRecordService service) {
        this.service = service;
    }

    record ParticipantView(int position, String name, UUID personId, String orcid, String role, boolean confirmed) {
    }

    record RecordView(UUID id, String publicId, long version, String recordTypeCode, String coreKind,
                      int schemaVersion, Map<String, Object> data, List<ParticipantView> participants,
                      String visibility, String source, Instant createdAt, Instant updatedAt) {
    }

    record CreateRequest(@NotBlank String recordTypeCode, @NotNull Map<String, Object> data) {
    }

    record UpdateRequest(@NotNull Long version, @NotNull Map<String, Object> data) {
    }

    record ClaimRequest(int position) {
    }

    record VisibilityRequest(@NotNull CvRecord.Visibility visibility) {
    }

    @GetMapping("/api/v1/me/records")
    PageResponse<RecordView> mine(@RequestParam(required = false) String type, @RequestParam(defaultValue = "0") int page,
                                  @RequestParam(defaultValue = "50") int size) {
        return list(me(), type, page, size);
    }

    @GetMapping("/api/v1/people/{personId}/records")
    PageResponse<RecordView> list(@PathVariable UUID personId, @RequestParam(required = false) String type,
                                  @RequestParam(defaultValue = "0") int page, @RequestParam(defaultValue = "50") int size) {
        return PageResponse.of(service.forPerson(personId, type, PageRequest.of(page, Math.min(size, 200))), this::view);
    }

    @PostMapping("/api/v1/people/{personId}/records")
    @ResponseStatus(HttpStatus.CREATED)
    RecordView create(@PathVariable UUID personId, @Valid @RequestBody CreateRequest in) {
        return view(service.create(personId, in.recordTypeCode(), in.data()));
    }

    @PutMapping("/api/v1/people/{personId}/records/{id}")
    RecordView update(@PathVariable UUID personId, @PathVariable UUID id, @Valid @RequestBody UpdateRequest in) {
        return view(service.update(personId, id, in.version(), in.data()));
    }

    @DeleteMapping("/api/v1/people/{personId}/records/{id}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    void remove(@PathVariable UUID personId, @PathVariable UUID id) {
        service.removeFor(personId, id);
    }

    /** H1: 200 CLAIMED (name/ORCID match) or 202 PENDING (join request to the confirmed participants). */
    @PostMapping("/api/v1/people/{personId}/records/{id}/claim")
    org.springframework.http.ResponseEntity<CvRecordService.ClaimOutcome> claim(@PathVariable UUID personId,
                                                                             @PathVariable UUID id,
                                                                             @RequestBody ClaimRequest in) {
        CvRecordService.ClaimOutcome o = service.claim(personId, id, in.position());
        return org.springframework.http.ResponseEntity.status("PENDING".equals(o.status()) ? HttpStatus.ACCEPTED : HttpStatus.OK)
                .body(o);
    }

    /** Ask to join a shared record by id (readable) or by grant / registration number (duplicate_record answer). */
    record JoinRequestInput(UUID recordId, String number, Integer position) {
    }

    record JoinDecision(boolean approve, Integer position) {
    }

    record JoinRequestView(UUID id, Instant createdAt, UUID recordId, UUID personId, String personName, Integer position,
                           String status) {
    }

    @PostMapping("/api/v1/people/{personId}/records/join-requests")
    @ResponseStatus(HttpStatus.ACCEPTED)
    CvRecordService.ClaimOutcome requestJoin(@PathVariable UUID personId, @RequestBody JoinRequestInput in) {
        if (in.recordId() == null && (in.number() == null || in.number().isBlank())) {
            throw new DomainException.Invalid("identifier_required", "recordId or number");
        }
        return service.requestJoin(personId, in.recordId(), in.number() == null ? null : in.number().strip(), in.position());
    }

    @GetMapping("/api/v1/people/{personId}/records/join-requests")
    List<JoinRequestView> joinRequests(@PathVariable UUID personId, @RequestParam(defaultValue = "incoming") String direction) {
        var list = "outgoing".equals(direction) ? service.outgoingJoinRequests(personId) : service.incomingJoinRequests(personId);
        return list.stream().map(r -> new JoinRequestView(r.id(), r.createdAt(),
                "incoming".equals(direction) || service.canRead(service.load(r.recordId())) ? r.recordId() : null,
                r.personId(), service.personName(r.personId()), r.position(), r.status())).toList();
    }

    @PostMapping("/api/v1/records/join-requests/{requestId}/decision")
    void decideJoin(@PathVariable UUID requestId, @RequestBody JoinDecision in) {
        service.decideJoin(requestId, in.approve(), in.position());
    }

    @PutMapping("/api/v1/people/{personId}/records/{id}/visibility")
    void visibility(@PathVariable UUID personId, @PathVariable UUID id, @Valid @RequestBody VisibilityRequest in) {
        service.setVisibility(personId, id, in.visibility());
    }

    @ExceptionHandler(CvRecordService.DuplicateRecord.class)
    ProblemDetail duplicate(CvRecordService.DuplicateRecord e) {
        ProblemDetail pd = ProblemDetail.forStatusAndDetail(HttpStatus.CONFLICT, e.getMessage());
        pd.setTitle("duplicate_record");
        pd.setProperty("code", "duplicate_record");
        pd.setProperty("existingId", e.existingId);
        pd.setProperty("existingPublicId", e.existingPublicId);
        pd.setProperty("readable", e.existingId != null);
        pd.setProperty("joinable", true);
        pd.setProperty("scheme", e.scheme);
        pd.setProperty("value", e.value);
        return pd;
    }

    private static UUID me() {
        UUID personId = CurrentUser.require().personId();
        if (personId == null) {
            throw new DomainException.Invalid("no_person_profile", "The account is not linked to a person");
        }
        return personId;
    }

    private RecordView view(CvRecord r) {
        return new RecordView(r.getId(), r.publicId, r.getVersion(), r.recordTypeCode, r.coreKind.name(),
                r.schemaVersion, service.formData(r),
                service.participantsOf(r.getId()).stream().map(p -> new ParticipantView(p.position, p.name, p.personId,
                        p.orcid, p.role, p.confirmed)).toList(),
                r.visibility.name(), r.source, r.getCreatedAt(), r.getUpdatedAt());
    }
}
