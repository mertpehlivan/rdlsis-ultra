package net.rdlultra.scholarly.internal;

import jakarta.validation.Valid;
import jakarta.validation.constraints.NotNull;
import org.springframework.http.ProblemDetail;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;
import java.util.UUID;

/**
 * Source data of a publication (identifiers, citations, quartiles, indexes, FWCI, …): read and correct. Same rules
 * as the publication itself — the person, or a manager acting for them, on works the person is linked to.
 */
@RestController
class PublicationSourceDataController {

    private final PublicationSourceDataService service;

    PublicationSourceDataController(PublicationSourceDataService service) {
        this.service = service;
    }

    /** {@code data}: the complete desired values; {@code revert}: keys to restore to the last MAW value. */
    record UpdateRequest(@NotNull Long version, PublicationSourceDataService.SourceData data, List<String> revert) {
    }

    @GetMapping("/api/v1/people/{personId}/publications/{id}/source-data")
    PublicationSourceDataService.View get(@PathVariable UUID personId, @PathVariable UUID id) {
        return service.view(personId, id);
    }

    @PutMapping("/api/v1/people/{personId}/publications/{id}/source-data")
    PublicationSourceDataService.View update(@PathVariable UUID personId, @PathVariable UUID id,
                                             @Valid @RequestBody UpdateRequest in) {
        return service.update(personId, id, in.version(), in.data(), in.revert());
    }

    /** A corrected identifier that belongs to another work: same answer as the publication form. */
    @ExceptionHandler(PublicationService.DuplicatePublication.class)
    ProblemDetail duplicate(PublicationService.DuplicatePublication e) {
        return PublicationController.duplicateProblem(e);
    }
}
