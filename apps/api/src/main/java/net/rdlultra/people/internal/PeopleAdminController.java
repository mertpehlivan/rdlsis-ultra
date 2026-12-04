package net.rdlultra.people.internal;

import jakarta.validation.Valid;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import net.rdlultra.identity.UserDirectory;
import net.rdlultra.organization.OrgDirectory;
import net.rdlultra.shared.domain.DomainException;
import net.rdlultra.shared.domain.LocalizedText;
import net.rdlultra.shared.web.PageResponse;
import org.springframework.data.domain.PageRequest;
import org.springframework.http.HttpStatus;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.*;

import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import java.util.UUID;

@RestController
@RequestMapping("/api/v1/admin/people")
class PeopleAdminController {

    private final PeopleService service;
    private final PeopleAccess peopleAccess;
    private final AffiliationRepository affiliations;
    private final AcademicTitleRepository titles;
    private final DegreeRepository degrees;
    private final AppointmentRepository appointments;
    private final PersonIdentifierRepository identifiers;
    private final UserDirectory users;
    private final OrgDirectory org;

    PeopleAdminController(PeopleService service, PeopleAccess peopleAccess, AffiliationRepository affiliations,
                          AcademicTitleRepository titles, DegreeRepository degrees, AppointmentRepository appointments,
                          PersonIdentifierRepository identifiers, UserDirectory users, OrgDirectory org) {
        this.service = service;
        this.peopleAccess = peopleAccess;
        this.affiliations = affiliations;
        this.titles = titles;
        this.degrees = degrees;
        this.appointments = appointments;
        this.identifiers = identifiers;
        this.users = users;
        this.org = org;
    }

    // ------------------------------------------------------------ views

    record PersonRow(UUID id, String publicId, String slug, String givenName, String familyName, String email,
                     String status, boolean publicProfile, Instant lastUserEditAt) {
        static PersonRow of(Person p) {
            return new PersonRow(p.getId(), p.getPublicId(), p.getSlug(), p.getGivenName(), p.getFamilyName(),
                    p.getEmail(), p.getStatus().name(), p.isPublicProfile(), p.getLastUserEditAt());
        }
    }

    record AffiliationOut(UUID id, UUID unitId, String staffPosition, boolean primary, int ftePercent,
                          LocalDate startDate, boolean startDateEstimated, LocalDate endDate, String employmentType,
                          String specialty) {
    }

    record TitleOut(UUID id, String titleCode, LocalDate conferredOn, String field) {
    }

    record DegreeOut(UUID id, String levelCode, String field, String institutionName, String institutionRor,
                     String countryCode, Short year, String thesisTitle, String facultyName, String departmentName,
                     Short startYear, String thesisStatus, String supervisorName) {
        static DegreeOut of(Degree d) {
            return new DegreeOut(d.getId(), d.levelCode, d.field, d.institutionName, d.institutionRor, d.countryCode,
                    d.year, d.thesisTitle, d.facultyName, d.departmentName, d.startYear, d.thesisStatus, d.supervisorName);
        }
    }

    record AppointmentOut(UUID id, String positionCode, UUID unitId, LocalDate startDate, LocalDate endDate,
                          boolean acting) {
    }

    record IdentifierOut(UUID id, String scheme, String value, String verification, String source) {
    }

    record PersonDetail(UUID id, long version, String publicId, String slug, String givenName, String familyName,
                        String patronymic, List<String> nameVariants, String email, String gender, Short birthYear,
                        LocalizedText biography, LocalizedText researchInterests, String status,
                        boolean publicProfile, String mawExternalRef, Long mawResearcherId,
                        PersonCvController.ContactView contact,
                        List<AffiliationOut> affiliations, List<TitleOut> titles, List<DegreeOut> degrees,
                        List<AppointmentOut> appointments, List<IdentifierOut> identifiers,
                        List<PersonCvController.EmploymentView> employment,
                        List<PersonCvController.LanguageView> languageSkills,
                        List<PersonCvController.ResearchAreaView> researchAreas,
                        PersonCvController.VisibilityView visibility,
                        UserDirectory.UserSummary user) {
    }

    // ------------------------------------------------------------ inputs

    record PersonInput(@NotBlank @Size(max = 200) String givenName, @NotBlank @Size(max = 200) String familyName,
                       @Size(max = 200) String patronymic, List<@Size(max = 200) String> manualVariants,
                       @Size(max = 320) String email, @Size(max = 16) String gender,
                       @Min(1900) @Max(2100) Short birthYear, LocalizedText biography,
                       LocalizedText researchInterests, Boolean publicProfile,
                       @Size(max = 50) String phone, @Size(max = 200) String office,
                       @Size(max = 500) @jakarta.validation.constraints.Pattern(regexp = "^(https?://\\S+)?$") String website,
                       Boolean contactPublic) {
        PeopleService.PersonData data() {
            return new PeopleService.PersonData(givenName, familyName, patronymic, manualVariants, email, gender,
                    birthYear, biography, researchInterests, publicProfile,
                    new PeopleService.Contact(phone, office, website, Boolean.TRUE.equals(contactPublic)));
        }
    }

    record CreateRequest(@NotNull @Valid PersonInput person, @NotNull UUID unitId, @NotBlank String staffPosition,
                         @NotNull LocalDate startDate) {
    }

    record UpdateRequest(@NotNull Long version, @NotNull @Valid PersonInput person) {
    }

    record ReasonRequest(@NotBlank @Size(max = 1000) String reason) {
    }

    record StatusRequest(@NotNull Person.Status status, @NotBlank String reason) {
    }

    record AffiliationInput(@NotNull UUID unitId, @NotBlank String staffPosition, Boolean primary,
                            @Min(1) @Max(100) Short ftePercent, @NotNull LocalDate startDate, LocalDate endDate,
                            Boolean startDateEstimated, String employmentType, @Size(max = 300) String specialty) {
    }

    record EndRequest(@NotNull LocalDate lastDay) {
    }

    /** conferredOn may be null when the date is unknown (Ş1). */
    record TitleInput(@NotBlank String titleCode, LocalDate conferredOn, @Size(max = 300) String field) {
    }

    record DegreeInput(@NotBlank String levelCode, @Size(max = 300) String field,
                       @Size(max = 300) String institutionName, @Size(max = 64) String institutionRor,
                       @Size(min = 2, max = 2) String countryCode, Short year, @Size(max = 1000) String thesisTitle,
                       @Size(max = 300) String facultyName, @Size(max = 300) String departmentName,
                       @Min(1900) @Max(2200) Short startYear, String thesisStatus, @Size(max = 300) String supervisorName) {
        PeopleService.DegreeExtra extra() {
            return new PeopleService.DegreeExtra(facultyName, departmentName, startYear, thesisStatus, supervisorName);
        }
    }

    record AppointmentInput(@NotBlank String positionCode, @NotNull UUID unitId, @NotNull LocalDate startDate,
                            LocalDate endDate, Boolean acting) {
    }

    record IdentifierInput(@NotBlank String scheme, @NotBlank @Size(max = 200) String value) {
    }

    record InviteRequest(@NotBlank String email, String locale) {
    }

    // ------------------------------------------------------------ endpoints

    @GetMapping
    @PreAuthorize("hasPermission(null, 'people.manage')")
    PageResponse<PersonRow> list(@RequestParam(required = false) String q, @RequestParam(required = false) UUID unitId,
                                 @RequestParam(required = false) String status,
                                 @RequestParam(defaultValue = "0") int page, @RequestParam(defaultValue = "50") int size) {
        List<UUID> scope = peopleAccess.manageableUnits();
        if (unitId != null) {
            List<UUID> sub = org.subtreeIds(unitId);
            scope = scope == null ? sub : sub.stream().filter(scope::contains).toList();
        }
        return PageResponse.of(service.search(q, scope, status, PageRequest.of(page, Math.min(size, 200))), PersonRow::of);
    }

    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    @PreAuthorize("hasPermission(#in.unitId(), 'people.manage')")
    PersonDetail create(@Valid @RequestBody CreateRequest in) {
        Person p = service.create(in.person().data(), in.unitId(), in.staffPosition(), in.startDate());
        return detail(p.getId());
    }

    @GetMapping("/{id}")
    @PreAuthorize("@peopleAccess.canManage(#id)")
    PersonDetail get(@PathVariable UUID id) {
        return detail(id);
    }

    @PutMapping("/{id}")
    @PreAuthorize("@peopleAccess.canManage(#id)")
    PersonDetail update(@PathVariable UUID id, @Valid @RequestBody UpdateRequest in) {
        service.update(id, in.version(), in.person().data());
        return detail(id);
    }

    @PostMapping("/{id}/status")
    @PreAuthorize("@peopleAccess.canManage(#id)")
    void status(@PathVariable UUID id, @Valid @RequestBody StatusRequest in) {
        if (in.status() == Person.Status.ERASED) {
            throw new DomainException.Invalid("use_erase_endpoint", "Use /erase for KVKK erasure");
        }
        service.setStatus(id, in.status(), in.reason());
    }

    /** Irreversible KVKK/GDPR erasure; institution-wide privilege only. */
    @PostMapping("/{id}/erase")
    @PreAuthorize("@peopleAccess.isInstitutionWide()")
    void erase(@PathVariable UUID id, @Valid @RequestBody ReasonRequest in) {
        service.erase(id, in.reason());
    }

    @PostMapping("/{id}/affiliations")
    @PreAuthorize("@peopleAccess.canManage(#id) and hasPermission(#in.unitId(), 'people.manage')")
    void addAffiliation(@PathVariable UUID id, @Valid @RequestBody AffiliationInput in) {
        service.addAffiliation(id, in.unitId(), in.staffPosition(), !Boolean.FALSE.equals(in.primary()),
                in.ftePercent() == null ? (short) 100 : in.ftePercent(), in.startDate(), in.endDate(),
                Boolean.TRUE.equals(in.startDateEstimated()), in.employmentType(), in.specialty());
    }

    @PostMapping("/{id}/affiliations/{affiliationId}/end")
    @PreAuthorize("@peopleAccess.canManage(#id)")
    void endAffiliation(@PathVariable UUID id, @PathVariable UUID affiliationId, @Valid @RequestBody EndRequest in) {
        service.endAffiliation(id, affiliationId, in.lastDay());
    }

    @PostMapping("/{id}/titles")
    @PreAuthorize("@peopleAccess.canManage(#id)")
    void addTitle(@PathVariable UUID id, @Valid @RequestBody TitleInput in) {
        service.addTitle(id, in.titleCode(), in.conferredOn(), in.field());
    }

    @DeleteMapping("/{id}/titles/{titleId}")
    @PreAuthorize("@peopleAccess.canManage(#id)")
    void removeTitle(@PathVariable UUID id, @PathVariable UUID titleId) {
        titles.findById(titleId).filter(t -> t.personId.equals(id))
                .ifPresent(t -> service.removePart(t, id, "title.remove"));
    }

    @PostMapping("/{id}/degrees")
    @PreAuthorize("@peopleAccess.canManage(#id)")
    void addDegree(@PathVariable UUID id, @Valid @RequestBody DegreeInput in) {
        service.saveDegree(id, null, in.levelCode(), in.field(), in.institutionName(), in.institutionRor(),
                in.countryCode(), in.year(), in.thesisTitle(), in.extra());
    }

    @PutMapping("/{id}/degrees/{degreeId}")
    @PreAuthorize("@peopleAccess.canManage(#id)")
    void updateDegree(@PathVariable UUID id, @PathVariable UUID degreeId, @Valid @RequestBody DegreeInput in) {
        service.saveDegree(id, degreeId, in.levelCode(), in.field(), in.institutionName(), in.institutionRor(),
                in.countryCode(), in.year(), in.thesisTitle(), in.extra());
    }

    @DeleteMapping("/{id}/degrees/{degreeId}")
    @PreAuthorize("@peopleAccess.canManage(#id)")
    void removeDegree(@PathVariable UUID id, @PathVariable UUID degreeId) {
        degrees.findById(degreeId).filter(d -> d.personId.equals(id))
                .ifPresent(d -> service.removePart(d, id, "degree.remove"));
    }

    /**
     * Appointments grant permissions, so they need role-management rights on the appointment unit (M2) and the
     * derived role may not exceed the caller's own rights there (checked in the service).
     */
    @PostMapping("/{id}/appointments")
    @PreAuthorize("hasPermission(#in.unitId(), 'access.roles.manage')")
    void addAppointment(@PathVariable UUID id, @Valid @RequestBody AppointmentInput in) {
        service.addAppointment(id, in.positionCode(), in.unitId(), in.startDate(), in.endDate(),
                Boolean.TRUE.equals(in.acting()));
    }

    @PostMapping("/{id}/appointments/{appointmentId}/end")
    @PreAuthorize("hasPermission(null, 'access.roles.manage')")
    void endAppointment(@PathVariable UUID id, @PathVariable UUID appointmentId, @Valid @RequestBody EndRequest in) {
        service.endAppointment(id, appointmentId, in.lastDay());
    }

    @PostMapping("/{id}/identifiers")
    @PreAuthorize("@peopleAccess.canManage(#id)")
    void addIdentifier(@PathVariable UUID id, @Valid @RequestBody IdentifierInput in) {
        service.addIdentifier(id, in.scheme(), in.value(), PersonIdentifier.Verification.ADMIN, "admin");
    }

    @DeleteMapping("/{id}/identifiers/{identifierId}")
    @PreAuthorize("@peopleAccess.canManage(#id)")
    void removeIdentifier(@PathVariable UUID id, @PathVariable UUID identifierId) {
        identifiers.findById(identifierId).filter(i -> i.personId.equals(id))
                .ifPresent(i -> service.removePart(i, id, "identifier.remove"));
    }

    // ------------------------------------------------------------ CV parts (Ş3, Ş5) — same service as self-service

    @PostMapping("/{id}/employment")
    @ResponseStatus(HttpStatus.CREATED)
    @PreAuthorize("@peopleAccess.canManage(#id)")
    PersonCvController.EmploymentView addEmployment(@PathVariable UUID id, @Valid @RequestBody PersonCvController.EmploymentInput in) {
        return PersonCvController.EmploymentView.of(service.saveEmployment(id, null, null, in.data(), false));
    }

    @PutMapping("/{id}/employment/{entryId}")
    @PreAuthorize("@peopleAccess.canManage(#id)")
    PersonCvController.EmploymentView updateEmployment(@PathVariable UUID id, @PathVariable UUID entryId,
                                                       @Valid @RequestBody PersonCvController.EmploymentInput in) {
        return PersonCvController.EmploymentView.of(service.saveEmployment(id, entryId, PersonCvController.required(in.version()), in.data(), false));
    }

    @DeleteMapping("/{id}/employment/{entryId}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    @PreAuthorize("@peopleAccess.canManage(#id)")
    void removeEmployment(@PathVariable UUID id, @PathVariable UUID entryId) {
        service.removeEmployment(id, entryId, false);
    }

    @PostMapping("/{id}/languages")
    @ResponseStatus(HttpStatus.CREATED)
    @PreAuthorize("@peopleAccess.canManage(#id)")
    PersonCvController.LanguageView addLanguage(@PathVariable UUID id, @Valid @RequestBody PersonCvController.LanguageInput in) {
        return PersonCvController.LanguageView.of(service.saveLanguage(id, null, null, in.data(), false));
    }

    @PutMapping("/{id}/languages/{entryId}")
    @PreAuthorize("@peopleAccess.canManage(#id)")
    PersonCvController.LanguageView updateLanguage(@PathVariable UUID id, @PathVariable UUID entryId,
                                                   @Valid @RequestBody PersonCvController.LanguageInput in) {
        return PersonCvController.LanguageView.of(service.saveLanguage(id, entryId, PersonCvController.required(in.version()), in.data(), false));
    }

    @DeleteMapping("/{id}/languages/{entryId}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    @PreAuthorize("@peopleAccess.canManage(#id)")
    void removeLanguage(@PathVariable UUID id, @PathVariable UUID entryId) {
        service.removeLanguage(id, entryId, false);
    }

    // ------------------------------------------------------------ T4 research areas & M7 visibility (admin side)

    @PostMapping("/{id}/research-areas")
    @ResponseStatus(HttpStatus.CREATED)
    @PreAuthorize("@peopleAccess.canManage(#id)")
    PersonCvController.ResearchAreaView addResearchArea(@PathVariable UUID id,
                                                        @Valid @RequestBody PersonCvController.ResearchAreaInput in) {
        return PersonCvController.ResearchAreaView.of(service.saveResearchArea(id, null, null, in.data(), false));
    }

    @PutMapping("/{id}/research-areas/{entryId}")
    @PreAuthorize("@peopleAccess.canManage(#id)")
    PersonCvController.ResearchAreaView updateResearchArea(@PathVariable UUID id, @PathVariable UUID entryId,
                                                           @Valid @RequestBody PersonCvController.ResearchAreaInput in) {
        return PersonCvController.ResearchAreaView.of(service.saveResearchArea(id, entryId,
                PersonCvController.required(in.version()), in.data(), false));
    }

    @DeleteMapping("/{id}/research-areas/{entryId}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    @PreAuthorize("@peopleAccess.canManage(#id)")
    void removeResearchArea(@PathVariable UUID id, @PathVariable UUID entryId) {
        service.removeResearchArea(id, entryId, false);
    }

    @PutMapping("/{id}/visibility")
    @PreAuthorize("@peopleAccess.canManage(#id)")
    PersonCvController.VisibilityView visibility(@PathVariable UUID id,
                                                 @Valid @RequestBody PersonCvController.VisibilityInput in) {
        return PersonCvController.VisibilityView.of(service.updateVisibility(id, in.publicProfile(),
                in.employmentPublic(), in.languagesPublic(), in.researchAreasPublic(), false));
    }

    /** Creates (or re-sends) the user account invitation and activates appointment-derived roles. */
    @PostMapping("/{id}/invite")
    @PreAuthorize("@peopleAccess.canManage(#id) and @peopleAccess.canInvite(#id)")
    Map<String, Object> invite(@PathVariable UUID id, @Valid @RequestBody InviteRequest in) {
        Person p = service.load(id);
        var user = users.invite(in.email(), p.displayName(), in.locale() == null ? "tr" : in.locale(), id);
        if (user.personId() == null) {
            users.linkPerson(user.id(), id);
        } else if (!user.personId().equals(id)) {
            throw new DomainException.Conflict("email_linked_to_other_person", in.email());
        }
        service.syncAppointmentRoles(id);
        return Map.of("userId", user.id(), "status", user.status());
    }

    private PersonDetail detail(UUID id) {
        Person p = service.load(id);
        return new PersonDetail(p.getId(), p.getVersion(), p.getPublicId(), p.getSlug(), p.getGivenName(),
                p.getFamilyName(), p.getPatronymic(), p.getNameVariants(), p.getEmail(), p.getGender(),
                p.getBirthYear(), p.getBiography(), p.getResearchInterests(), p.getStatus().name(),
                p.isPublicProfile(), p.getMawExternalRef(), p.getMawResearcherId(), PersonCvController.ContactView.of(p),
                affiliations.findByPerson(id).stream().map(a -> new AffiliationOut(a.getId(), a.unitId,
                        a.staffPosition, a.primary, a.ftePercent, a.startDate, a.startDateEstimated, a.endDate,
                        a.employmentType, a.specialty)).toList(),
                titles.findByPerson(id).stream().map(t -> new TitleOut(t.getId(), t.titleCode, t.conferredOn,
                        t.field)).toList(),
                degrees.findByPerson(id).stream().map(DegreeOut::of).toList(),
                appointments.findByPerson(id).stream().map(a -> new AppointmentOut(a.getId(), a.positionCode,
                        a.unitId, a.startDate, a.endDate, a.acting)).toList(),
                identifiers.findByPerson(id).stream().map(i -> new IdentifierOut(i.getId(), i.scheme, i.value,
                        i.verification.name(), i.source)).toList(),
                service.employmentOf(id).stream().map(PersonCvController.EmploymentView::of).toList(),
                service.languagesOf(id).stream().map(PersonCvController.LanguageView::of).toList(),
                service.researchAreasOf(id).stream().map(PersonCvController.ResearchAreaView::of).toList(),
                PersonCvController.VisibilityView.of(p),
                users.findByPerson(id).orElse(null));
    }
}
