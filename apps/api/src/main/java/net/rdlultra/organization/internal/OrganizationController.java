package net.rdlultra.organization.internal;

import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import net.rdlultra.shared.domain.LocalizedText;
import org.springframework.http.HttpStatus;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.*;

import java.time.LocalDate;
import java.util.List;
import java.util.UUID;

@RestController
@RequestMapping("/api/v1/org/units")
class OrganizationController {

    private final OrganizationService service;

    OrganizationController(OrganizationService service) {
        this.service = service;
    }

    record UnitView(UUID id, long version, String publicId, String slug, String code, LocalizedText name,
                    LocalizedText shortName, String unitType, UUID parentId, String path, int sortOrder,
                    LocalDate validFrom, LocalDate validTo, String yoksisId, String website, String email) {
        static UnitView of(OrgUnit u) {
            return new UnitView(u.getId(), u.getVersion(), u.getPublicId(), u.getSlug(), u.getCode(), u.getName(),
                    u.getShortName(), u.getUnitType(), u.getParentId(), u.getPath(), u.getSortOrder(),
                    u.getValidFrom(), u.getValidTo(), u.getYoksisId(), u.getWebsite(), u.getEmail());
        }
    }

    record UnitInput(@NotNull LocalizedText name, LocalizedText shortName, @Size(max = 64) String code,
                     int sortOrder, @Size(max = 32) String yoksisId, @Size(max = 255) String website,
                     @Size(max = 320) String email, LocalDate validFrom) {
        OrganizationService.UnitData data() {
            return new OrganizationService.UnitData(name, shortName, code, sortOrder, yoksisId, website, email, validFrom);
        }
    }

    record CreateRequest(@NotBlank String unitType, UUID parentId, @NotNull @Valid UnitInput unit) {
    }

    record UpdateRequest(@NotNull Long version, @NotNull @Valid UnitInput unit) {
    }

    record MoveRequest(@NotNull UUID newParentId, @NotBlank String reason) {
    }

    record DeactivateRequest(@NotNull LocalDate lastDay, @NotBlank String reason) {
    }

    record MergeRequest(@NotNull UUID targetId, @NotNull LocalDate effectiveDate, @NotBlank String note) {
    }

    /** Whole tree (flat, with parentId/path) for any signed-in user; units are not personal data. */
    @GetMapping
    List<UnitView> list() {
        return service.all().stream().map(UnitView::of).toList();
    }

    @GetMapping("/{id}")
    UnitView get(@PathVariable UUID id) {
        return UnitView.of(service.load(id));
    }

    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    @PreAuthorize("#in.parentId() == null ? hasPermission('institution', 'org.units.manage') : hasPermission(#in.parentId(), 'org.units.manage')")
    UnitView create(@Valid @RequestBody CreateRequest in) {
        return UnitView.of(service.create(in.unitType(), in.parentId(), in.unit().data()));
    }

    @PutMapping("/{id}")
    @PreAuthorize("hasPermission(#id, 'org.units.manage')")
    UnitView update(@PathVariable UUID id, @Valid @RequestBody UpdateRequest in) {
        return UnitView.of(service.update(id, in.version(), in.unit().data()));
    }

    @PostMapping("/{id}/move")
    @PreAuthorize("hasPermission(#id, 'org.units.manage') and hasPermission(#in.newParentId(), 'org.units.manage')")
    void move(@PathVariable UUID id, @Valid @RequestBody MoveRequest in) {
        service.move(id, in.newParentId(), in.reason());
    }

    @PostMapping("/{id}/deactivate")
    @PreAuthorize("hasPermission(#id, 'org.units.manage')")
    void deactivate(@PathVariable UUID id, @Valid @RequestBody DeactivateRequest in) {
        service.deactivate(id, in.lastDay(), in.reason());
    }

    @PostMapping("/{id}/merge")
    @PreAuthorize("hasPermission(#id, 'org.units.manage') and hasPermission(#in.targetId(), 'org.units.manage')")
    void merge(@PathVariable UUID id, @Valid @RequestBody MergeRequest in) {
        service.merge(id, in.targetId(), in.effectiveDate(), in.note());
    }

    /** U1: 409 duplicate_unit with the existing unit's id (the panel offers "go to it / merge"). */
    @ExceptionHandler(OrganizationService.DuplicateUnit.class)
    org.springframework.http.ProblemDetail duplicate(OrganizationService.DuplicateUnit e) {
        org.springframework.http.ProblemDetail pd = org.springframework.http.ProblemDetail.forStatusAndDetail(
                HttpStatus.CONFLICT, e.getMessage());
        pd.setTitle("duplicate_unit");
        pd.setProperty("code", "duplicate_unit");
        pd.setProperty("existingId", e.existingId);
        return pd;
    }

    /** Concurrent creations racing past the service check are stopped by the partial unique index. */
    @ExceptionHandler(org.springframework.dao.DataIntegrityViolationException.class)
    org.springframework.http.ProblemDetail integrity(org.springframework.dao.DataIntegrityViolationException e) {
        if (!UnitNameIndex.isNameConflict(e)) {
            throw e;
        }
        org.springframework.http.ProblemDetail pd = org.springframework.http.ProblemDetail.forStatusAndDetail(
                HttpStatus.CONFLICT, "A unit with this name already exists under the same parent");
        pd.setTitle("duplicate_unit");
        pd.setProperty("code", "duplicate_unit");
        return pd;
    }
}
